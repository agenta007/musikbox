package app.musikbox.desktop.player

import app.musikbox.desktop.AppPaths
import app.musikbox.desktop.data.Library
import app.musikbox.desktop.data.SettingsRepo
import app.musikbox.voice.VoiceCommand
import app.musikbox.voice.VoiceCommands
import app.musikbox.radio.RadioFavorites
import app.musikbox.radio.RadioLibrary
import app.musikbox.voice.VoiceModel
import app.musikbox.voice.VoiceState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import org.vosk.LibVosk
import org.vosk.LogLevel
import org.vosk.Model
import org.vosk.Recognizer
import java.io.File
import java.io.InputStream
import javax.sound.sampled.AudioFormat
import javax.sound.sampled.AudioSystem
import javax.sound.sampled.DataLine
import javax.sound.sampled.TargetDataLine

/**
 * "Play 3": listens to the microphone while switched on and plays the saved
 * playlist with that number. Recognition runs offline (Vosk) and only knows the commands, so
 * nothing else that is said is understood, kept or sent anywhere.
 */
class VoiceControl(
    private val settings: SettingsRepo,
    private val library: Library,
    private val player: Player,
    private val radio: RadioLibrary,
    private val http: OkHttpClient,
    private val scope: CoroutineScope,
) {
    private val _state = MutableStateFlow<VoiceState>(VoiceState.Off)
    val state: StateFlow<VoiceState> = _state.asStateFlow()
    private var job: Job? = null
    private val modelDir = File(AppPaths.data, "speech")

    fun start() { if (settings.current.voiceCommands) listen() }

    fun setEnabled(on: Boolean) {
        settings.update { it.copy(voiceCommands = on) }
        if (on) listen() else stop()
    }

    fun stop() {
        job?.cancel()
        job = null
        _state.value = VoiceState.Off
    }

    private fun listen() {
        if (job?.isActive == true) return
        job = scope.launch(Dispatchers.IO) {
            try {
                if (VoiceModel.installed(modelDir) == null) _state.value = VoiceState.Downloading(0f)
                val dir = VoiceModel.ensure(modelDir, http) { _state.value = VoiceState.Downloading(it) }
                _state.value = VoiceState.Starting
                LibVosk.setLogLevel(LogLevel.WARNINGS)
                Model(dir.path).use { model -> openInput().use { input -> recognise(model, input) } }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                _state.value = VoiceState.Failed(e.message ?: e.javaClass.simpleName)
            }
        }
    }

    private suspend fun recognise(model: Model, input: InputStream) {
        var top = 0 to 0
        var rec: Recognizer? = null
        val buf = ByteArray(4_000) // 125 ms of 16 kHz mono 16-bit
        _state.value = VoiceState.Listening
        try {
            while (scope.isActive && job?.isActive == true) {
                // Only the numbers in use are listened for: fewer look-alikes, fewer false alarms.
                val wanted = (library.saved.value.mapNotNull { it.number }.maxOrNull() ?: 1) to
                    RadioFavorites.highest(settings.current.radioPrefs)
                if (wanted != top || rec == null) {
                    rec?.close()
                    rec = Recognizer(model, SAMPLE_RATE, VoiceCommands.grammar(wanted.first, wanted.second)).apply { setWords(true) }
                    top = wanted
                }
                val n = input.read(buf)
                if (n < 0) break
                if (n == 0 || !rec.acceptWaveForm(buf, n)) continue
                val command = VoiceCommands.parseResult(rec.result) ?: continue
                heard(command)
                rec.reset()
            }
        } finally {
            rec?.close()
        }
    }

    private suspend fun heard(command: VoiceCommand) {
        if (command == VoiceCommand.Exit) {
            // Like the switch: off, and the microphone closed. This cancels the listening loop itself.
            withContext(Dispatchers.Main) { setEnabled(false) }
            return
        }
        val message = withContext(Dispatchers.Main) { perform(command) }
        _state.value = VoiceState.Heard(message)
        scope.launch {
            delay(5_000)
            if (_state.value is VoiceState.Heard) _state.value = VoiceState.Listening
        }
    }

    /** Does what was said; returns what to show. */
    private suspend fun perform(command: VoiceCommand): String = when (command) {
        is VoiceCommand.PlayPlaylist -> library.savedNumbered(command.number)
            ?.also { player.playPlaylist(it.id) }?.let { "Playing ${command.number} · ${it.name}" }
            ?: "No saved playlist has number ${command.number}"
        is VoiceCommand.PlayRadio -> {
            val records = settings.current.radioPrefs
            val id = RadioFavorites.numbered(records, command.number)
            val catalog = id?.let { radio.await() }
            val stations = catalog?.stationsFor(RadioFavorites.list(records)).orEmpty()
            val index = stations.indexOfFirst { it.id == id }
            if (index < 0) "No favourite station has number ${command.number}"
            else {
                player.playRadio("Favourites", "favorites", stations, index)
                "Radio ${command.number} · ${stations[index].name}"
            }
        }
        is VoiceCommand.Volume -> { player.setVolume(command.percent); "Volume ${command.percent}%" }
        VoiceCommand.Stop -> { player.pause(); "Paused" }
        VoiceCommand.Start -> { player.play(); "Playing" }
        VoiceCommand.Loop -> {
            val on = player.state.value.repeat != Repeat.All
            player.setRepeat(if (on) Repeat.All else Repeat.Off)
            if (on) "Looping the queue" else "Loop off"
        }
        VoiceCommand.Repeat -> {
            val on = player.state.value.repeat != Repeat.One
            player.setRepeat(if (on) Repeat.One else Repeat.Off)
            if (on) "Repeating this song" else "Repeat off"
        }
        VoiceCommand.Shuffle -> {
            player.toggleShuffle()
            if (player.state.value.shuffle) "Shuffle on" else "Shuffle off"
        }
        VoiceCommand.Next -> { player.next(); "Next" }
        VoiceCommand.Back -> { player.previousTrack(); "Back" }
        VoiceCommand.Exit -> "Voice commands off"
    }

    /**
     * The microphone, as 16 kHz mono 16-bit PCM. `MUSIKBOX_VOICE_INPUT` swaps in a raw PCM file
     * in that format (played in real time, then silence), for testing without speaking.
     */
    private fun openInput(): InputStream {
        System.getenv("MUSIKBOX_VOICE_INPUT")?.takeIf { it.isNotBlank() }?.let { return PacedFile(File(it)) }
        val format = AudioFormat(SAMPLE_RATE, 16, 1, true, false)
        val info = DataLine.Info(TargetDataLine::class.java, format)
        if (!AudioSystem.isLineSupported(info)) throw IllegalStateException("No microphone found")
        val line = AudioSystem.getLine(info) as TargetDataLine
        line.open(format, 16_000)
        line.start()
        return object : InputStream() {
            override fun read(): Int = throw UnsupportedOperationException()
            override fun read(b: ByteArray, off: Int, len: Int): Int = line.read(b, off, len)
            override fun close() { line.stop(); line.close() }
        }
    }

    private class PacedFile(file: File) : InputStream() {
        private val bytes = file.readBytes()
        private var pos = 0
        override fun read(): Int = throw UnsupportedOperationException()
        override fun read(b: ByteArray, off: Int, len: Int): Int {
            Thread.sleep(len * 1000L / (SAMPLE_RATE.toLong() * 2))
            val n = minOf(len, bytes.size - pos).coerceAtLeast(0)
            System.arraycopy(bytes, pos, b, off, n)
            b.fill(0, off + n, off + len)
            pos += n
            return len
        }
    }

    private companion object {
        const val SAMPLE_RATE = 16_000f
    }
}
