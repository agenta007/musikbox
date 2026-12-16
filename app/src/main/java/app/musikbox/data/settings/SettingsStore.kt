package app.musikbox.data.settings

import android.content.Context
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import app.musikbox.audio.EqSettings
import app.musikbox.data.PlaylistSort
import app.musikbox.lyrics.LyricsService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.runBlocking

private val Context.settingsDataStore by preferencesDataStore(name = "settings")

data class AppSettings(
    val credentials: Credentials? = null,
    /** 0 = original file, otherwise max kbps for transcoded streaming. */
    val streamBitrate: Int = 0,
    val wifiOnlyDownloads: Boolean = true,
    /** User paused all downloads (e.g. after deleting files but keeping the download list). */
    val downloadsPaused: Boolean = false,
    val autoDownloadAll: Boolean = false,
    val autoDownloadSaved: Boolean = false,
    val autoDownloadLiked: Boolean = false,
    val visualizerStyle: String = "Bars",
    /** Ask an LRCLIB server when Navidrome has no lyrics for a song. Off: nothing leaves the user's server. */
    val lyricsOnline: Boolean = false,
    val lyricsServer: String = LyricsService.DEFAULT_LRCLIB,
    /** Scout on the user's server, for song radio from Spotify. Empty: the server's similar songs. */
    val scoutUrl: String = "",
    /** How the Home playlist list is ordered. */
    val playlistSort: PlaylistSort = PlaylistSort.Name,
    val playlistSortReversed: Boolean = false,
    /** Favourite radio stations' ids, in the order they were added. */
    val radioFavorites: List<String> = emptyList(),
    /** Favourite stations with when and their numbers for "radio 3"; synced (see RadioFavorites). */
    val radioPrefs: Map<String, app.musikbox.sync.PrefRecord> = emptyMap(),
    /** The radio list last opened ([app.musikbox.radio.RadioCategory] key). */
    val radioCategory: String? = null,
    /** The radio country last opened, listed first; null: the device's country. */
    val radioCountry: String? = null,
    val pureBlack: Boolean = false,
    /** Listen for "play 3" (the saved playlist with that number). */
    val voiceCommands: Boolean = false,
    /** Seconds the next song overlaps the end of the one before; 0 = off (see [app.musikbox.audio.Crossfade]). */
    val crossfadeSeconds: Int = 0,
    /** Voice commands switch on when the music pauses or stops (see [app.musikbox.voice.PauseListening]). */
    val listenWhenPaused: Boolean = true,
    /** ...and off again after this many minutes without music. */
    val listenMinutes: Int = app.musikbox.voice.PauseListening.DEFAULT_MINUTES,
    /** Saved playlists are numbered by plays, the most played 1, and kept so as songs are played. */
    val numberByPlays: Boolean = false,
    val cacheSizeMb: Int = 2048,
    val lastSyncAt: Long = 0L,
    /** When the newest song in the tracks pool came, as of the last look at it (epoch ms); 0 = never looked. */
    val poolSeenAt: Long = 0L,
    /** The pool as the server last described it (its pool events), once its songs were fetched. */
    val poolMark: String? = null,
    /** Songs dropped from the tracks pool (musikbox-server keeps the list too; see [app.musikbox.data.PoolDrops]). */
    val poolDropped: Set<String> = emptySet(),
    /** Songs that came into the pool after this (epoch ms) are to sort, until kept or dropped; 0 until the pool is first known. */
    val poolSortSince: Long = 0L,
    /** A notification when songs land in the tracks pool (checked with the background sync). */
    val notifyNewSongs: Boolean = true,
    // ---- Device sync ----
    val deviceId: String? = null,
    val deviceName: String? = null,
    /** Hex PBKDF2 key derived from the password at sign-in; shared by the account's devices. */
    val syncKey: String? = null,
    val syncEnabled: Boolean = true,
    val shareDownloadList: Boolean = false,
    val manualPeers: List<String> = emptyList(),
    /** This phone's equalizer. Not synced: the right sound depends on the speakers or headphones. */
    val equalizer: EqSettings = EqSettings(),
    /** Keyboard shortcuts changed in Settings, by action name; null: as they came. Not synced: keys differ per device. */
    val shortcuts: Map<String, List<app.musikbox.shortcuts.KeyCombo>>? = null,
)

class SettingsStore(private val context: Context, scope: CoroutineScope) {

    private object Keys {
        val server = stringPreferencesKey("server")
        val user = stringPreferencesKey("user")
        val salt = stringPreferencesKey("salt")
        val token = stringPreferencesKey("token")
        val bitrate = intPreferencesKey("stream_bitrate")
        val wifiOnly = booleanPreferencesKey("wifi_only_downloads")
        val downloadsPaused = booleanPreferencesKey("downloads_paused")
        val autoDownload = booleanPreferencesKey("auto_download_all")
        val autoDownloadSaved = booleanPreferencesKey("auto_download_saved")
        val autoDownloadLiked = booleanPreferencesKey("auto_download_liked")
        val visualizer = stringPreferencesKey("visualizer_style")
        val lyricsOnline = booleanPreferencesKey("lyrics_online")
        val lyricsServer = stringPreferencesKey("lyrics_server")
        val scoutUrl = stringPreferencesKey("scout_url")
        val playlistSort = stringPreferencesKey("playlist_sort")
        val playlistSortReversed = booleanPreferencesKey("playlist_sort_reversed")
        val radioFavorites = stringPreferencesKey("radio_favorites")
        val radioPrefs = stringPreferencesKey("radio_prefs")
        val radioCategory = stringPreferencesKey("radio_category")
        val radioCountry = stringPreferencesKey("radio_country")
        val pureBlack = booleanPreferencesKey("pure_black")
        val voiceCommands = booleanPreferencesKey("voice_commands")
        val crossfade = intPreferencesKey("crossfade_seconds")
        val listenWhenPaused = booleanPreferencesKey("listen_when_paused")
        val listenMinutes = intPreferencesKey("listen_minutes")
        val numberByPlays = booleanPreferencesKey("number_by_plays")
        val cacheSize = intPreferencesKey("cache_size_mb")
        val lastSync = longPreferencesKey("last_sync")
        val poolSeenAt = longPreferencesKey("pool_seen_at")
        val poolMark = stringPreferencesKey("pool_mark")
        val poolDropped = stringSetPreferencesKey("pool_dropped")
        val poolSortSince = longPreferencesKey("pool_sort_since")
        val notifyNewSongs = booleanPreferencesKey("notify_new_songs")
        val deviceId = stringPreferencesKey("device_id")
        val deviceName = stringPreferencesKey("device_name")
        val syncKey = stringPreferencesKey("sync_key")
        val syncEnabled = booleanPreferencesKey("sync_enabled")
        val shareDownloads = booleanPreferencesKey("share_download_list")
        val manualPeers = stringSetPreferencesKey("manual_peers")
        val equalizer = stringPreferencesKey("equalizer")
        val shortcuts = stringPreferencesKey("keyboard_shortcuts")
    }

    private val flow = context.settingsDataStore.data.map { it.toSettings() }

    /**
     * Read synchronously once at startup: the playback service, image loader and URL builders
     * all need credentials without suspending. DataStore reads are a few ms.
     */
    val settings: StateFlow<AppSettings> =
        flow.stateIn(scope, SharingStarted.Eagerly, runBlocking { flow.first() })

    val current: AppSettings get() = settings.value

    private fun Preferences.toSettings(): AppSettings {
        val server = this[Keys.server]
        val user = this[Keys.user]
        val salt = this[Keys.salt]
        val token = this[Keys.token]
        val creds = if (server != null && user != null && salt != null && token != null) {
            Credentials(server, user, salt, token)
        } else null
        return AppSettings(
            credentials = creds,
            streamBitrate = this[Keys.bitrate] ?: 0,
            wifiOnlyDownloads = this[Keys.wifiOnly] ?: true,
            downloadsPaused = this[Keys.downloadsPaused] ?: false,
            autoDownloadAll = this[Keys.autoDownload] ?: false,
            autoDownloadSaved = this[Keys.autoDownloadSaved] ?: false,
            autoDownloadLiked = this[Keys.autoDownloadLiked] ?: false,
            visualizerStyle = this[Keys.visualizer] ?: "Bars",
            lyricsOnline = this[Keys.lyricsOnline] ?: false,
            lyricsServer = this[Keys.lyricsServer] ?: LyricsService.DEFAULT_LRCLIB,
            scoutUrl = this[Keys.scoutUrl] ?: "",
            playlistSort = PlaylistSort.parse(this[Keys.playlistSort]),
            playlistSortReversed = this[Keys.playlistSortReversed] ?: false,
            radioFavorites = this[Keys.radioFavorites]?.split('\n')?.filter { it.isNotBlank() }.orEmpty(),
            radioPrefs = this[Keys.radioPrefs]?.let { runCatching { prefsJson.decodeFromString(radioPrefsSerializer, it) }.getOrNull() }.orEmpty(),
            radioCategory = this[Keys.radioCategory],
            radioCountry = this[Keys.radioCountry],
            pureBlack = this[Keys.pureBlack] ?: false,
            voiceCommands = this[Keys.voiceCommands] ?: false,
            crossfadeSeconds = this[Keys.crossfade] ?: 0,
            listenWhenPaused = this[Keys.listenWhenPaused] ?: true,
            listenMinutes = this[Keys.listenMinutes] ?: app.musikbox.voice.PauseListening.DEFAULT_MINUTES,
            numberByPlays = this[Keys.numberByPlays] ?: false,
            cacheSizeMb = this[Keys.cacheSize] ?: 2048,
            lastSyncAt = this[Keys.lastSync] ?: 0L,
            poolSeenAt = this[Keys.poolSeenAt] ?: 0L,
            poolMark = this[Keys.poolMark],
            poolDropped = this[Keys.poolDropped].orEmpty(),
            poolSortSince = this[Keys.poolSortSince] ?: 0L,
            notifyNewSongs = this[Keys.notifyNewSongs] ?: true,
            deviceId = this[Keys.deviceId],
            deviceName = this[Keys.deviceName],
            syncKey = this[Keys.syncKey],
            syncEnabled = this[Keys.syncEnabled] ?: true,
            shareDownloadList = this[Keys.shareDownloads] ?: false,
            manualPeers = this[Keys.manualPeers]?.sorted().orEmpty(),
            equalizer = EqSettings.decode(this[Keys.equalizer]),
            shortcuts = this[Keys.shortcuts]?.let { runCatching { prefsJson.decodeFromString(shortcutsSerializer, it) }.getOrNull() },
        )
    }

    suspend fun saveCredentials(c: Credentials) = context.settingsDataStore.edit {
        it[Keys.server] = c.serverUrl
        it[Keys.user] = c.username
        it[Keys.salt] = c.salt
        it[Keys.token] = c.token
    }

    suspend fun clearCredentials() = context.settingsDataStore.edit {
        it.remove(Keys.server); it.remove(Keys.user); it.remove(Keys.salt); it.remove(Keys.token)
        it.remove(Keys.lastSync)
        it.remove(Keys.syncKey)
        it.remove(Keys.poolSeenAt); it.remove(Keys.poolMark); it.remove(Keys.poolDropped); it.remove(Keys.poolSortSince)
    }

    suspend fun setDeviceId(v: String) = context.settingsDataStore.edit { it[Keys.deviceId] = v }
    suspend fun setDeviceName(v: String) = context.settingsDataStore.edit { it[Keys.deviceName] = v }
    suspend fun setSyncKey(v: String) = context.settingsDataStore.edit { it[Keys.syncKey] = v }
    suspend fun setSyncEnabled(v: Boolean) = context.settingsDataStore.edit { it[Keys.syncEnabled] = v }
    suspend fun setShareDownloadList(v: Boolean) = context.settingsDataStore.edit { it[Keys.shareDownloads] = v }
    suspend fun setManualPeers(v: List<String>) = context.settingsDataStore.edit { it[Keys.manualPeers] = v.toSet() }
    suspend fun setEqualizer(v: EqSettings) = context.settingsDataStore.edit { it[Keys.equalizer] = v.encode() }
    suspend fun setStreamBitrate(v: Int) = context.settingsDataStore.edit { it[Keys.bitrate] = v }
    suspend fun setWifiOnlyDownloads(v: Boolean) = context.settingsDataStore.edit { it[Keys.wifiOnly] = v }
    suspend fun setDownloadsPaused(v: Boolean) = context.settingsDataStore.edit { it[Keys.downloadsPaused] = v }
    suspend fun setVisualizerStyle(v: String) = context.settingsDataStore.edit { it[Keys.visualizer] = v }
    suspend fun setLyricsOnline(v: Boolean) = context.settingsDataStore.edit { it[Keys.lyricsOnline] = v }
    suspend fun setLyricsServer(v: String) = context.settingsDataStore.edit { it[Keys.lyricsServer] = v.trim() }
    suspend fun setScoutUrl(v: String) = context.settingsDataStore.edit { it[Keys.scoutUrl] = v.trim() }
    /** Change the favourite stations; numbers are fixed up and the list follows. */
    suspend fun updateRadio(block: (Map<String, app.musikbox.sync.PrefRecord>) -> Map<String, app.musikbox.sync.PrefRecord>) =
        context.settingsDataStore.edit { prefs ->
            val now = System.currentTimeMillis()
            val current = prefs[Keys.radioPrefs]?.let { runCatching { prefsJson.decodeFromString(radioPrefsSerializer, it) }.getOrNull() }
                // Older versions kept only the list: give it records (and numbers) once.
                ?: app.musikbox.radio.RadioFavorites.fromList(prefs[Keys.radioFavorites]?.split('\n')?.filter { it.isNotBlank() }.orEmpty())
            val next = app.musikbox.radio.RadioFavorites.fixed(block(current), now)
            prefs[Keys.radioPrefs] = prefsJson.encodeToString(radioPrefsSerializer, next)
            prefs[Keys.radioFavorites] = app.musikbox.radio.RadioFavorites.list(next).joinToString("\n")
        }

    suspend fun toggleRadioFavorite(id: String) = updateRadio { app.musikbox.radio.RadioFavorites.toggled(it, id, System.currentTimeMillis()) }

    suspend fun renumberRadio(id: String, n: Int) = updateRadio { app.musikbox.radio.RadioFavorites.renumbered(it, id, n, System.currentTimeMillis()) }
    suspend fun setRadioCategory(key: String) = context.settingsDataStore.edit {
        it[Keys.radioCategory] = key
        if (key.startsWith("country:")) it[Keys.radioCountry] = key.removePrefix("country:")
    }
    suspend fun setPlaylistSort(sort: PlaylistSort, reversed: Boolean) = context.settingsDataStore.edit {
        it[Keys.playlistSort] = sort.name
        it[Keys.playlistSortReversed] = reversed
    }
    suspend fun setAutoDownloadSaved(v: Boolean) = context.settingsDataStore.edit { it[Keys.autoDownloadSaved] = v }
    suspend fun setAutoDownloadLiked(v: Boolean) = context.settingsDataStore.edit { it[Keys.autoDownloadLiked] = v }
    suspend fun setAutoDownloadAll(v: Boolean) = context.settingsDataStore.edit { it[Keys.autoDownload] = v }
    suspend fun setPureBlack(v: Boolean) = context.settingsDataStore.edit { it[Keys.pureBlack] = v }
    suspend fun setVoiceCommands(v: Boolean) = context.settingsDataStore.edit { it[Keys.voiceCommands] = v }
    suspend fun setListenWhenPaused(v: Boolean) = context.settingsDataStore.edit { it[Keys.listenWhenPaused] = v }
    suspend fun setListenMinutes(v: Int) = context.settingsDataStore.edit {
        it[Keys.listenMinutes] = v.coerceIn(app.musikbox.voice.PauseListening.MIN_MINUTES, app.musikbox.voice.PauseListening.MAX_MINUTES)
    }
    suspend fun setNumberByPlays(v: Boolean) = context.settingsDataStore.edit { it[Keys.numberByPlays] = v }
    suspend fun setCrossfadeSeconds(v: Int) = context.settingsDataStore.edit { it[Keys.crossfade] = v.coerceIn(0, app.musikbox.audio.Crossfade.MAX_SECONDS) }
    suspend fun setShortcuts(v: Map<String, List<app.musikbox.shortcuts.KeyCombo>>?) = context.settingsDataStore.edit {
        if (v == null) it.remove(Keys.shortcuts) else it[Keys.shortcuts] = prefsJson.encodeToString(shortcutsSerializer, v)
    }
    suspend fun setCacheSizeMb(v: Int) = context.settingsDataStore.edit { it[Keys.cacheSize] = v }
    suspend fun setLastSync(v: Long) = context.settingsDataStore.edit { it[Keys.lastSync] = v }
    suspend fun setPoolSeenAt(v: Long) = context.settingsDataStore.edit { it[Keys.poolSeenAt] = v }
    suspend fun setPoolMark(v: String) = context.settingsDataStore.edit { it[Keys.poolMark] = v }
    suspend fun setPoolDropped(v: Set<String>) = context.settingsDataStore.edit { it[Keys.poolDropped] = v }
    suspend fun setPoolSortSince(v: Long) = context.settingsDataStore.edit { it[Keys.poolSortSince] = v }
    suspend fun setNotifyNewSongs(v: Boolean) = context.settingsDataStore.edit { it[Keys.notifyNewSongs] = v }
}

val AppSettings.downloadRules get() = app.musikbox.data.DownloadRules(all = autoDownloadAll, saved = autoDownloadSaved, liked = autoDownloadLiked)

private val prefsJson = kotlinx.serialization.json.Json { ignoreUnknownKeys = true }
private val radioPrefsSerializer = kotlinx.serialization.builtins.MapSerializer(
    kotlinx.serialization.serializer<String>(), app.musikbox.sync.PrefRecord.serializer(),
)
private val shortcutsSerializer = kotlinx.serialization.builtins.MapSerializer(
    kotlinx.serialization.serializer<String>(),
    kotlinx.serialization.builtins.ListSerializer(app.musikbox.shortcuts.KeyCombo.serializer()),
)
