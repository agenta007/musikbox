package app.musikbox.voice

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.media.AudioFormat
import android.media.AudioManager
import androidx.media3.common.Player
import app.musikbox.playback.RadioSession
import app.musikbox.radio.RadioFavorites
import app.musikbox.ui.radio.subtitle
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import app.musikbox.AppContainer
import app.musikbox.MusikboxApp
import app.musikbox.R
import app.musikbox.ui.MainActivity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.vosk.LibVosk
import org.vosk.LogLevel
import org.vosk.Model
import org.vosk.Recognizer
import java.io.File

/**
 * "Play 3": the switch on Home, and what it controls. While on, [VoiceService]
 * keeps the microphone open in the foreground (Android shows its notification and the mic
 * indicator) and plays the saved playlist with the number it hears. Recognition runs on the
 * phone (Vosk) and only knows the commands, so nothing else said is understood, kept or sent.
 */
class VoiceControl(private val context: Context, private val container: () -> AppContainer) {
    internal val _state = MutableStateFlow<VoiceState>(VoiceState.Off)
    val state: StateFlow<VoiceState> = _state.asStateFlow()

    val hasMicrophone: Boolean
        get() = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    suspend fun setEnabled(on: Boolean) {
        container().settings.setVoiceCommands(on)
        if (on) start() else stop()
    }

    /** Starts listening if switched on. Call while the app is on screen: Android only lets the microphone start then. */
    fun start() {
        if (!container().settings.current.voiceCommands) return
        if (!hasMicrophone) { _state.value = VoiceState.NeedsMicrophone; return }
        runCatching { ContextCompat.startForegroundService(context, Intent(context, VoiceService::class.java)) }
            .onFailure {
                // Android keeps the microphone closed for apps in the background (a pause from the
                // notification or a headset); opening the app starts listening.
                _state.value = VoiceState.Failed(
                    if (it is android.app.ForegroundServiceStartNotAllowedException) "Open musikbox to start listening"
                    else "Couldn't start listening: ${it.message}",
                )
            }
    }

    fun stop() {
        context.stopService(Intent(context, VoiceService::class.java))
        _state.value = VoiceState.Off
    }
}

class VoiceService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var job: Job? = null
    private val container get() = (application as MusikboxApp).container
    private val voice get() = container.voice

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            scope.launch { voice.setEnabled(false) }
            return START_NOT_STICKY
        }
        val started = runCatching {
            startForeground(NOTIFICATION_ID, notification("Say \"play 1\""), ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
        }
        if (started.isFailure) {
            voice._state.value = VoiceState.Failed("Open musikbox to start listening")
            stopSelf()
            return START_NOT_STICKY
        }
        if (job?.isActive != true) job = scope.launch(Dispatchers.IO) { run() }
        // Not restarted by the system after being killed: the microphone may only start from the app.
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        scope.cancel()
        if (voice._state.value !is VoiceState.Failed) voice._state.value = VoiceState.Off
        super.onDestroy()
    }

    private suspend fun run() {
        try {
            val base = File(filesDir, "speech")
            if (VoiceModel.installed(base) == null) set(VoiceState.Downloading(0f))
            var lastPct = -1
            val dir = VoiceModel.ensure(base, container.okHttp) { f ->
                voice._state.value = VoiceState.Downloading(f)
                val pct = f?.let { (it * 100).toInt() } ?: -1
                if (pct / 5 != lastPct / 5) { lastPct = pct; notify(VoiceState.Downloading(f).label()!!) }
            }
            set(VoiceState.Starting)
            LibVosk.setLogLevel(LogLevel.WARNINGS)
            Model(dir.path).use { model -> listen(model) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            set(VoiceState.Failed(e.message ?: e.javaClass.simpleName))
            withContext(Dispatchers.Main) { stopSelf() }
        }
    }

    @android.annotation.SuppressLint("MissingPermission") // checked by VoiceControl.start(); a revoked grant throws and lands in run()'s catch
    private suspend fun listen(model: Model) {
        val min = AudioRecord.getMinBufferSize(SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val record = AudioRecord(
            MediaRecorder.AudioSource.VOICE_RECOGNITION, SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT, maxOf(min, SAMPLE_RATE),
        )
        if (record.state != AudioRecord.STATE_INITIALIZED) { record.release(); throw IllegalStateException("The microphone is busy or unavailable") }
        val buf = ShortArray(2_000) // 125 ms
        // Only the numbers in use are listened for: fewer look-alikes, fewer false alarms.
        val highest = container.library.saved.map { s -> s.mapNotNull { it.number }.maxOrNull() ?: 1 }
            .stateIn(scope, SharingStarted.Eagerly, 1)
        var top = 0 to 0
        var rec: Recognizer? = null
        try {
            record.startRecording()
            set(VoiceState.Listening)
            while (scope.isActive) {
                val wanted = highest.value to RadioFavorites.highest(container.settings.current.radioPrefs)
                if (wanted != top || rec == null) {
                    rec?.close()
                    rec = Recognizer(model, SAMPLE_RATE.toFloat(), VoiceCommands.grammar(wanted.first, wanted.second)).apply { setWords(true) }
                    top = wanted
                }
                val n = record.read(buf, 0, buf.size)
                if (n < 0) throw IllegalStateException("The microphone stopped (error $n)")
                if (n == 0 || !rec.acceptWaveForm(buf, n)) continue
                val command = VoiceCommands.parseResult(rec.result) ?: continue
                heard(command)
                rec.reset()
            }
        } finally {
            rec?.close()
            runCatching { record.stop() }
            record.release()
        }
    }

    private suspend fun heard(command: VoiceCommand) {
        if (command == VoiceCommand.Exit) {
            // Like the switch: off, the service and its notification gone, the microphone free.
            withContext(Dispatchers.Main) { voice.setEnabled(false) }
            return
        }
        set(VoiceState.Heard(perform(command)))
        scope.launch {
            delay(5_000)
            if (voice._state.value is VoiceState.Heard) set(VoiceState.Listening)
        }
    }

    /** Does what was said; returns what to show. The media controller is used on the main thread. */
    private suspend fun perform(command: VoiceCommand): String {
        val player = container.player
        return when (command) {
            is VoiceCommand.PlayPlaylist -> {
                val playlist = container.library.savedNumbered(command.number)
                    ?: return "No saved playlist has number ${command.number}"
                withContext(Dispatchers.Main) { player.playPlaylist(playlist.id) }
                "Playing ${command.number} · ${playlist.name}"
            }
            is VoiceCommand.PlayRadio -> {
                val records = container.settings.current.radioPrefs
                val id = RadioFavorites.numbered(records, command.number) ?: return "No favourite station has number ${command.number}"
                val catalog = container.radioStations.await()
                val stations = catalog.stationsFor(RadioFavorites.list(records))
                val index = stations.indexOfFirst { it.id == id }.takeIf { it >= 0 } ?: return "Station ${command.number} isn't in the list any more"
                withContext(Dispatchers.Main) { player.playRadio(RadioSession("Favourites", "favorites", stations), index) { catalog.subtitle(it) } }
                "Radio ${command.number} · ${stations[index].name}"
            }
            is VoiceCommand.Volume -> {
                // The phone's media volume, like its volume buttons.
                val audio = getSystemService(AudioManager::class.java)
                val max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
                audio.setStreamVolume(AudioManager.STREAM_MUSIC, (command.percent * max + 50) / 100, 0)
                "Volume ${command.percent}%"
            }
            VoiceCommand.Stop -> { withContext(Dispatchers.Main) { player.pause() }; "Paused" }
            VoiceCommand.Start -> { withContext(Dispatchers.Main) { player.play() }; "Playing" }
            VoiceCommand.Loop -> {
                val on = player.state.value.repeatMode != Player.REPEAT_MODE_ALL
                withContext(Dispatchers.Main) { player.setRepeatMode(if (on) Player.REPEAT_MODE_ALL else Player.REPEAT_MODE_OFF) }
                if (on) "Looping the queue" else "Loop off"
            }
            VoiceCommand.Repeat -> {
                val on = player.state.value.repeatMode != Player.REPEAT_MODE_ONE
                withContext(Dispatchers.Main) { player.setRepeatMode(if (on) Player.REPEAT_MODE_ONE else Player.REPEAT_MODE_OFF) }
                if (on) "Repeating this song" else "Repeat off"
            }
            VoiceCommand.Shuffle -> {
                val on = !player.state.value.shuffle
                withContext(Dispatchers.Main) { player.setShuffle(on) }
                if (on) "Shuffle on" else "Shuffle off"
            }
            VoiceCommand.Next -> { withContext(Dispatchers.Main) { player.next() }; "Next" }
            VoiceCommand.Back -> { withContext(Dispatchers.Main) { player.previousItem() }; "Back" }
            VoiceCommand.Exit -> "Voice commands off"
        }
    }

    private fun set(s: VoiceState) {
        voice._state.value = s
        s.label()?.let(::notify)
    }

    private fun notify(text: String) {
        getSystemService(NotificationManager::class.java)?.notify(NOTIFICATION_ID, notification(text))
    }

    private fun notification(text: String): Notification {
        val nm = getSystemService(NotificationManager::class.java)
        if (nm?.getNotificationChannel(CHANNEL) == null) {
            nm?.createNotificationChannel(NotificationChannel(CHANNEL, "Voice commands", NotificationManager.IMPORTANCE_LOW).apply {
                description = "Shown while musikbox listens for voice commands"
                setShowBadge(false)
            })
        }
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val stop = PendingIntent.getService(this, 1, Intent(this, VoiceService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE)
        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle("Listening for voice commands")
            .setContentText(text)
            .setContentIntent(open)
            .addAction(0, "Stop listening", stop)
            .setOngoing(true)
            .setSilent(true)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .build()
    }

    private companion object {
        const val SAMPLE_RATE = 16_000
        const val NOTIFICATION_ID = 4_242
        const val CHANNEL = "voice"
        const val ACTION_STOP = "app.musikbox.voice.STOP"
    }
}
