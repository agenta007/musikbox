package app.musikbox

import app.musikbox.playback.CacheBypassDataSource
import app.musikbox.radio.RadioLibrary
import android.content.Context
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.LeastRecentlyUsedCacheEvictor
import androidx.media3.datasource.cache.NoOpCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.datasource.okhttp.OkHttpDataSource
import app.musikbox.data.ActivityLog
import app.musikbox.audio.EqualizerController
import app.musikbox.discover.DailyMixModel
import app.musikbox.discover.DiscoverEngine
import app.musikbox.discover.DiscoverModel
import app.musikbox.lyrics.FileLyricsCache
import app.musikbox.lyrics.LyricsService
import app.musikbox.radio.RadioService
import app.musikbox.data.toEntity
import app.musikbox.data.local.SongEntity
import app.musikbox.sync.AndroidSyncHost
import app.musikbox.sync.PlaybackGroup
import app.musikbox.sync.SyncEngine
import kotlinx.coroutines.flow.drop
import app.musikbox.data.LibraryRepository
import app.musikbox.data.local.MusikboxDatabase
import app.musikbox.data.local.lyricsQuery
import app.musikbox.data.remote.SubsonicClient
import app.musikbox.data.settings.SettingsStore
import app.musikbox.playback.MediaResolver
import app.musikbox.playback.OfflineManager
import app.musikbox.playback.PlayerConnection
import app.musikbox.playback.QueueStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import java.io.File
import java.util.concurrent.TimeUnit
import app.musikbox.sync.CloudSync
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import app.musikbox.playback.VisualizerTap

/** Hand-rolled DI: one instance per process, created in [MusikboxApp.onCreate] on the main thread. */
@OptIn(UnstableApi::class)
class AppContainer(context: Context) {
    val appContext: Context = context.applicationContext
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    val settings = SettingsStore(appContext, scope)

    val okHttp: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .retryOnConnectionFailure(true)
        .build()

    val api = SubsonicClient(okHttp) { settings.current.credentials }

    val database = MusikboxDatabase.build(appContext)

    private val databaseProvider = StandaloneDatabaseProvider(appContext)

    /** LRU cache of everything streamed. Size is read at startup; changes apply after restart. */
    val streamCache: SimpleCache by lazy {
        SimpleCache(
            File(appContext.cacheDir, "audio"),
            LeastRecentlyUsedCacheEvictor(settings.current.cacheSizeMb * 1024L * 1024L),
            databaseProvider,
        )
    }

    private val downloadCache = SimpleCache(File(appContext.filesDir, "downloads"), NoOpCacheEvictor(), databaseProvider)

    private val httpDataSourceFactory = OkHttpDataSource.Factory(okHttp).setUserAgent("musikbox/${BuildConfig.VERSION_NAME}")

    val log = ActivityLog(appContext, scope)

    val offline = OfflineManager(
        appContext, databaseProvider, downloadCache, httpDataSourceFactory, api, scope, log,
        initiallyPaused = settings.current.downloadsPaused,
    )

    val library = LibraryRepository(database, api, settings, offline, scope, log)

    /** musikbox-server's own API: the pool's smart shuffle and drops, smart playlists, listening stats. */
    val serverApi = app.musikbox.data.remote.MusikboxServerApi(okHttp) { settings.current.credentials }

    private val _musikboxServer = kotlinx.coroutines.flow.MutableStateFlow(false)
    /** Whether the server signed in to is musikbox-server, which has smart playlists and listening stats. */
    val musikboxServer: kotlinx.coroutines.flow.StateFlow<Boolean> = _musikboxServer

    /** The tracks pool, fetched as soon as musikbox-server says songs landed in it (while the app is open). */
    val pool = app.musikbox.data.PoolFeed(
        app.musikbox.data.remote.PoolEvents(okHttp) { settings.current.credentials }, serverApi, musikboxServer, library, settings, scope,
    )

    val resolver = MediaResolver(api, settings, offline)

    val queueStore = QueueStore(appContext)

    /** The equalizer: the playback service reads it on every audio buffer, the UI changes it. */
    val equalizer = EqualizerController(settings.current.equalizer, scope) { settings.setEqualizer(it) }

    /** PCM tap for the Now Playing visualizer (same process as the playback service). */
    val visualizerTap = VisualizerTap()
    val diagnostics = app.musikbox.playback.PlaybackDiagnostics(appContext)

    /** The bundled internet radio stations, loaded the first time they are needed. */
    val radioStations = RadioLibrary(scope)

    val player = PlayerConnection(appContext, library, queueStore, scope)

    /** Voice commands: "play 3". */
    val voice = app.musikbox.voice.VoiceControl(appContext) { this }

    val discover = DiscoverModel(DiscoverEngine(api), scope)
    /** Album sizes for Discover and Data for nerds, fetched as albums are shown. */
    val albumSizes = app.musikbox.data.AlbumSizes(scope) { api.getAlbum(it) }
    val exporter = app.musikbox.playback.SongExporter(appContext, api) { playbackDataSourceFactory() }
    val dailyMixes = DailyMixModel(api, File(appContext.filesDir, "daily-mixes.json"), scope, onPicked = { cloud.requestSync() })

    val lyrics = LyricsService(
        api, okHttp, FileLyricsCache(File(appContext.filesDir, "lyrics")),
        lrclibUrl = { settings.current.takeIf { it.lyricsOnline }?.lyricsServer },
        userAgent = "musikbox/${BuildConfig.VERSION_NAME} (https://github.com/agenta007/musikbox)",
    )

    /** Song radio: Spotify's through scout when it's set up, else the server's similar songs. */
    val radio = RadioService(okHttp, api, { settings.current.credentials }, { settings.current.scoutUrl })

    /**
     * Play [seed], then its radio. With [fromPositionMs], the seed is the song playing now and
     * carries on from there. Returns the line to show.
     */
    suspend fun startRadio(seed: SongEntity, fromPositionMs: Long? = null): String =
        radio.radio(seed.id, seed.artist, seed.title, seed.durationSec).fold(
            onSuccess = { r ->
                val queue = listOf(seed) + r.songs.map { it.toEntity() }
                if (fromPositionMs != null) player.resumeQueue(queue, 0, fromPositionMs, null)
                else player.playSongs(queue, 0, shuffle = false)
                r.message
            },
            onFailure = { it.message ?: "Couldn't start a radio" },
        )

    val syncHost = AndroidSyncHost(appContext, settings, library, player, log)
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
    private val multicastLock = syncHost.multicastLock()
    private var likedLoop: Job? = null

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

    fun startSync() {
        runCatching { multicastLock?.acquire() }
        sync.start()
        cloud.start()
        // Stars live on the server; refresh the liked list on the same cadence as server sync.
        likedLoop?.cancel()
        likedLoop = scope.launch {
            while (true) {
                delay(2 * 60_000L)
                if (settings.current.credentials != null) library.syncLiked()
            }
        }
    }

    /** App came to the foreground: catch up with changes made on other devices. */
    fun onForeground() {
        if (settings.current.credentials == null || !settings.current.syncEnabled) return
        cloud.requestSync(300)
        sync.requestSync(300)
        scope.launch { library.syncLiked() }
    }

    fun stopSync() {
        likedLoop?.cancel()
        cloud.stop()
        sync.stop()
        runCatching { multicastLock?.release() }
    }

    init {
        feedGroup()
        // Which server this is, asked again after each sign-in (and until it answers, now and then).
        scope.launch {
            settings.settings.map { it.credentials }.distinctUntilChanged().collectLatest { creds ->
                // The widget's buttons play when signed in and open the app when not.
                app.musikbox.playback.NowPlayingWidget.refresh(appContext, signedIn = creds != null)
                _musikboxServer.value = false
                if (creds == null) return@collectLatest
                while (true) {
                    val type = runCatching { api.ping(creds).type }
                    if (type.isSuccess) {
                        _musikboxServer.value = app.musikbox.data.remote.MusikboxServerApi.isMusikboxServer(type.getOrNull())
                        break
                    }
                    delay(60_000)
                }
            }
        }
        // Paused or stopped: listen for "play 3", and stop listening if nothing plays for a while.
        app.musikbox.voice.PauseListening.watch(
            scope, player.state.map { it.isPlaying }, settings.settings.map { it.voiceCommands },
            enabled = { settings.current.listenWhenPaused && settings.current.credentials != null },
            minutes = { settings.current.listenMinutes },
            // Without the microphone permission there is nothing to switch on (the Home switch asks for it).
            turnOn = { if (!settings.current.voiceCommands && voice.hasMicrophone) voice.setEnabled(true) },
            turnOff = { if (settings.current.voiceCommands) voice.setEnabled(false) },
        )
        // Numbered by plays: switching it on renumbers straight away.
        scope.launch {
            settings.settings.map { it.numberByPlays }.distinctUntilChanged().drop(1).collect { if (it) library.numberByPlays() }
        }
        scope.launch {
            settings.settings.map { it.wifiOnlyDownloads }.distinctUntilChanged().collect(offline::setWifiOnly)
        }
        // Favourite stations sync through scout too; older versions' plain list gets records once.
        scope.launch {
            if (settings.current.radioPrefs.isEmpty() && settings.current.radioFavorites.isNotEmpty()) settings.updateRadio { it }
            settings.settings.map { it.radioPrefs }.distinctUntilChanged().drop(1).collect { cloud.requestSync() }
        }
        // Sync goes through scout: a new scout address syncs straight away.
        scope.launch {
            settings.settings.map { it.scoutUrl.trim() }.distinctUntilChanged().drop(1).collect {
                if (settings.current.syncEnabled) cloud.requestSync(0)
            }
        }
        if (settings.current.syncEnabled) startSync()
        offline.onSongsQueued = { songs -> scope.launch { songs.forEach { lyrics.prefetch(it.lyricsQuery()) } } }
        // Any local favourite / play / download-list change is pushed to the other devices.
        scope.launch { library.prefsChanges.drop(1).collect { sync.requestSync(); cloud.requestSync() } }
        // Every saved playlist gets a number for voice commands, whichever device saved it. Only
        // saving and playlists coming or going matter, not every write to the library.
        scope.launch {
            kotlinx.coroutines.flow.combine(library.prefsChanges, library.playlistIds) { _, _ -> }.collect { library.fixNumbers() }
        }
        // Auto-restart on every launch: re-queue anything in the download list that is missing or failed.
        scope.launch {
            offline.awaitReady()
            if (settings.current.credentials != null && !settings.current.downloadsPaused) {
                library.refreshOfflineDownloads()
            }
        }
    }

    /** Download cache (read-only) → LRU stream cache → network. */
    fun playbackDataSourceFactory(): DataSource.Factory {
        val streaming = CacheDataSource.Factory()
            .setCache(streamCache)
            .setUpstreamDataSourceFactory(httpDataSourceFactory)
            .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
        val cached = CacheDataSource.Factory()
            .setCache(downloadCache)
            .setUpstreamDataSourceFactory(streaming)
            .setCacheWriteDataSinkFactory(null)
        // Radio streams skip both caches (see CacheBypassDataSource).
        return CacheBypassDataSource.Factory(cached, httpDataSourceFactory)
    }

    suspend fun streamCacheBytes(): Long = withContext(Dispatchers.IO) { streamCache.cacheSpace }

    suspend fun clearStreamCache() = withContext(Dispatchers.IO) {
        streamCache.keys.toList().forEach { runCatching { streamCache.removeResource(it) } }
    }

    /** Sign out: forget credentials and every cached byte that belongs to this server. */
    suspend fun signOut() {
        player.clearQueue()
        library.removeAllDownloads()
        clearStreamCache()
        withContext(Dispatchers.IO) { database.clearAllTables() }
        discover.clear()
        dailyMixes.clear()
        pool.drops.clear()
        settings.clearCredentials()
    }
}
