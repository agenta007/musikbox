package app.musikbox.desktop

import app.musikbox.data.remote.SubsonicClient
import app.musikbox.desktop.data.Downloads
import app.musikbox.desktop.sync.DesktopSyncHost
import app.musikbox.audio.EqualizerController
import app.musikbox.discover.DailyMixModel
import app.musikbox.discover.DiscoverEngine
import app.musikbox.discover.DiscoverModel
import app.musikbox.sync.PlaybackGroup
import app.musikbox.sync.SyncEngine
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import app.musikbox.desktop.data.Library
import app.musikbox.desktop.data.SettingsRepo
import app.musikbox.desktop.data.StreamCache
import app.musikbox.desktop.player.Mpris
import app.musikbox.desktop.player.Mpv
import app.musikbox.desktop.player.Player
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import java.io.File
import java.util.concurrent.TimeUnit
import app.musikbox.sync.CloudSync
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import app.musikbox.desktop.player.TrackPcm
import app.musikbox.desktop.player.ScreenLock
import app.musikbox.desktop.data.lyricsQuery
import app.musikbox.lyrics.FileLyricsCache
import app.musikbox.lyrics.LyricsService
import app.musikbox.radio.RadioService
import app.musikbox.desktop.data.Song
import app.musikbox.desktop.data.toSong

/** Hand-rolled DI for the desktop app; mirrors the Android AppContainer. */
class DesktopContainer {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    val settings = SettingsRepo()

    val okHttp: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .retryOnConnectionFailure(true)
        .build()

    val api = SubsonicClient(okHttp) { settings.current.credentials }
    /** musikbox-server's own controls, when signed in to one as its admin. */
    val server = app.musikbox.desktop.data.ServerAccess(
        api, app.musikbox.data.remote.MusikboxServerApi(okHttp) { settings.current.credentials }, settings, scope,
    )
    val downloads = Downloads(AppPaths.downloadsDir, api, okHttp, scope)
    val streamCache = StreamCache(AppPaths.audioCacheDir, { settings.current.cacheSizeMb * 1024L * 1024L }, okHttp, scope)
    val exporter = app.musikbox.desktop.player.SongExporter(api, downloads, streamCache, okHttp)
    val library = Library(api, settings, downloads, scope)
    /** The tracks pool, fetched as soon as musikbox-server says songs landed in it. */
    val pool = app.musikbox.desktop.data.PoolFeed(
        app.musikbox.data.remote.PoolEvents(okHttp) { settings.current.credentials }, server.api,
        server.state.map { it.musikboxServer }.stateIn(scope, SharingStarted.Eagerly, false), library, settings, scope,
    )
    val mpv = Mpv()
    val equalizer = EqualizerController(settings.current.equalizer, scope) { eq ->
        withContext(Dispatchers.IO) { settings.update { it.copy(equalizer = eq) } }
    }
    val player = Player(mpv, api, settings, library, downloads, streamCache, scope, equalizer.state)
    val trackPcm = TrackPcm(api, downloads, streamCache, settings, scope)

    /** The bundled internet radio stations, loaded the first time they are needed. */
    val radioStations = app.musikbox.radio.RadioLibrary(scope)
    var mpris: Mpris? = null
        private set
    val screenLock = ScreenLock()
    val notifier = app.musikbox.desktop.player.Notifier()
    /** Whether the window is in front (Main follows its focus); notifications are for when it isn't. */
    @Volatile var windowFocused = false

    val discover = DiscoverModel(DiscoverEngine(api), scope)
    /** Album sizes for Discover and Data for nerds, fetched as albums are shown. */
    val albumSizes = app.musikbox.data.AlbumSizes(scope) { api.getAlbum(it) }
    val dailyMixes = DailyMixModel(api, File(AppPaths.data, "daily-mixes.json"), scope, onPicked = { cloud.requestSync() })
    val lyrics = LyricsService(
        api, okHttp, FileLyricsCache(AppPaths.lyricsDir),
        lrclibUrl = { settings.current.takeIf { it.lyricsOnline }?.lyricsServer },
        userAgent = "musikbox/${AppPaths.version} (https://github.com/agenta007/musikbox)",
    )
    /** Song radio: Spotify's through scout when it's set up, else the server's similar songs. */
    val radio = RadioService(okHttp, api, { settings.current.credentials }, { settings.current.scoutUrl })

    /**
     * Play [seed], then its radio. With [fromPositionMs], the seed is the song playing now and
     * carries on from there. Returns the line to show.
     */
    suspend fun startRadio(seed: Song, fromPositionMs: Long? = null): String =
        radio.radio(seed.id, seed.artist, seed.title, seed.durationSec).fold(
            onSuccess = { r ->
                val queue = listOf(seed) + r.songs.map { it.toSong() }
                if (fromPositionMs != null) player.resumeQueue(queue, 0, fromPositionMs, null)
                else player.playSongs(queue, 0, shuffle = false)
                r.message
            },
            onFailure = { it.message ?: "Couldn't start a radio" },
        )

    /** Voice commands: "play 3". */
    val voice = app.musikbox.desktop.player.VoiceControl(settings, library, player, radioStations, okHttp, scope)

    val syncHost = DesktopSyncHost(settings, library, player)
    val sync = SyncEngine(syncHost, okHttp, scope)
    /** Devices following this one: the same music, kept in step. */
    val group = PlaybackGroup(sync.sender, scope)
    /** Saved playlists / recents / download list through the server's private `.musikbox` playlist. */
    val cloud: CloudSync = CloudSync(
        api, syncHost, scope, { settings.current.credentials?.username }, onKeyChanged = { sync.syncNow() }, mixGenres = dailyMixes,
        store = {
            val creds = settings.current.credentials
            val url = app.musikbox.sync.ScoutSyncStore.apiUrl(settings.current.scoutUrl, "sync")
            if (creds != null && url != null) app.musikbox.sync.ScoutSyncStore(okHttp, url, creds) else null
        },
    )
    private var likedLoop: Job? = null

    fun startSync() {
        sync.start()
        cloud.start()
        likedLoop?.cancel()
        likedLoop = scope.launch {
            while (true) {
                delay(2 * 60_000L)
                if (settings.current.credentials != null) library.syncLiked()
            }
        }
    }

    fun stopSync() {
        likedLoop?.cancel()
        cloud.stop()
        sync.stop()
    }

    /** Window regained focus: catch up with changes made on other devices. */
    fun onForeground() {
        if (settings.current.credentials == null || !settings.current.syncEnabled) return
        cloud.requestSync(300)
        sync.requestSync(300)
        scope.launch { library.syncLiked() }
    }

    /** Call on the UI thread once the window exists. */
    fun start(onRaise: () -> Unit, onQuit: () -> Unit): Result<Unit> {
        val playerResult = player.start()
        // Both talk to the D-Bus session bus, which only Linux desktops have.
        if (!AppPaths.isWindows) {
            mpris = Mpris(player, library, scope, onRaise, onQuit, onShufflePool = { scope.launch { pool.playShuffled(player) } }).also { it.start() }
            screenLock.start()
            notifier.start()
            pool.onArrivals = { songs ->
                System.err.println("[dbg] onArrivals ${songs.size} notify=${settings.current.notifyNewSongs} focused=$windowFocused")
                if (settings.current.notifyNewSongs && !windowFocused) {
                    app.musikbox.data.TracksPool.arrivalNotice(songs.map { it.artist to it.title })?.let { (title, body) ->
                        notifier.show("pool", title, body) { scope.launch { onRaise(); pool.openRequests.emit(Unit) } }
                    }
                }
            }
        }
        downloads.onQueued = { songs -> scope.launch { songs.forEach { lyrics.prefetch(it.lyricsQuery()) } } }
        if (settings.current.syncEnabled) startSync()
        // Any local favourite / play / download-list change is pushed to the other devices.
        scope.launch { library.prefsFlow.drop(1).collect { sync.requestSync(); cloud.requestSync() } }
        // Favourite stations sync through scout too.
        scope.launch { settings.state.map { it.radioPrefs }.distinctUntilChanged().drop(1).collect { cloud.requestSync() } }
        // Sync goes through scout: a new scout address syncs straight away.
        scope.launch {
            settings.state.map { it.scoutUrl.trim() }.distinctUntilChanged().drop(1).collect {
                if (settings.current.syncEnabled) cloud.requestSync(0)
            }
        }
        // Every saved playlist gets a number for voice commands, whichever device saved it.
        scope.launch {
            kotlinx.coroutines.flow.combine(library.prefsFlow, library.playlists) { _, _ -> }.collect { library.fixNumbers() }
        }
        voice.start()
        // Paused or stopped: listen for "play 3", and stop listening if nothing plays for a while.
        app.musikbox.voice.PauseListening.watch(
            scope, player.state.map { it.isPlaying }, settings.state.map { it.voiceCommands },
            enabled = { settings.current.listenWhenPaused && settings.current.credentials != null },
            minutes = { settings.current.listenMinutes },
            turnOn = { if (!settings.current.voiceCommands) voice.setEnabled(true) },
            turnOff = { if (settings.current.voiceCommands) voice.setEnabled(false) },
        )
        // Numbered by plays: switching it on renumbers straight away.
        scope.launch {
            settings.state.map { it.numberByPlays }.distinctUntilChanged().drop(1).collect { if (it) library.numberByPlays() }
        }
        feedGroup()
        return playerResult
    }

    /** Keeps devices playing the same music in step (see [PlaybackGroup]). Fed only while one is linked. */
    private fun feedGroup() {
        scope.launch { player.state.collect { if (group.linked.value.isNotEmpty()) group.onLocal(syncHost.nowPlaying()) } }
        scope.launch {
            while (true) {
                delay(1_000)  // catches seeks, which don't change the player state
                if (group.linked.value.isNotEmpty()) group.onLocal(syncHost.nowPlaying())
            }
        }
    }

    fun shutdown() {
        stopSync()
        voice.stop()
        player.shutdown()
        mpris?.stop()
        screenLock.stop()
        notifier.stop()
    }

    suspend fun signOut() {
        player.clear()
        library.removeAllDownloads()
        withContext(Dispatchers.IO) { streamCache.clear() }
        library.clear()
        discover.clear()
        dailyMixes.clear()
        pool.drops.clear()
        settings.signOut()
    }
}
