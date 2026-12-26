package app.musikbox.desktop.data

import app.musikbox.audio.EqSettings
import app.musikbox.data.settings.Credentials
import app.musikbox.desktop.AppPaths
import app.musikbox.desktop.JsonFile
import app.musikbox.lyrics.LyricsService
import app.musikbox.radio.RadioFavorites
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.serialization.Serializable

@Serializable
data class DesktopSettings(
    val serverUrl: String? = null,
    val username: String? = null,
    val salt: String? = null,
    /** Salted Subsonic token — the password itself is never stored. */
    val token: String? = null,
    val streamBitrate: Int = 0,
    val autoDownloadAll: Boolean = false,
    val autoDownloadSaved: Boolean = false,
    val autoDownloadLiked: Boolean = false,
    val visualizerStyle: String = "Bars",
    /** Ask an LRCLIB server when Navidrome has no lyrics for a song. Off: nothing leaves the user's server. */
    val lyricsOnline: Boolean = false,
    val lyricsServer: String = LyricsService.DEFAULT_LRCLIB,
    /** Scout on the user's server, for song radio from Spotify. Empty: the server's similar songs. */
    val scoutUrl: String = "",
    /** How the Home playlist list is ordered: a [app.musikbox.data.PlaylistSort] name. */
    val playlistSort: String = "Name",
    val playlistSortReversed: Boolean = false,
    /** Favourite radio stations' ids, in the order they were added (follows [radioPrefs]). */
    val radioFavorites: List<String> = emptyList(),
    /** Favourite stations with when and their numbers for "radio 3"; synced (see RadioFavorites). */
    val radioPrefs: Map<String, app.musikbox.sync.PrefRecord> = emptyMap(),
    /** The radio list last opened ([app.musikbox.radio.RadioCategory] key). */
    val radioCategory: String? = null,
    /** The radio country last opened, listed first; null: the computer's country. */
    val radioCountry: String? = null,
    /** Now Playing shows lyrics instead of the queue. */
    val showLyrics: Boolean = false,
    val pureBlack: Boolean = false,
    /** What the window is drawn with ([app.musikbox.desktop.Renderer]); read once at start. */
    val renderer: String = "Automatic",
    /** Listen for "play 3" (the saved playlist with that number). */
    val voiceCommands: Boolean = false,
    /** Voice commands switch on when the music pauses or stops (see [app.musikbox.voice.PauseListening]). */
    val listenWhenPaused: Boolean = true,
    /** ...and off again after this many minutes without music. */
    val listenMinutes: Int = app.musikbox.voice.PauseListening.DEFAULT_MINUTES,
    /** Saved playlists are numbered by plays, the most played 1, and kept so as songs are played. */
    val numberByPlays: Boolean = false,
    /** Seconds the next song overlaps the end of the one before; 0 = off (see [app.musikbox.audio.Crossfade]). */
    val crossfadeSeconds: Int = 0,
    /** The folder songs were last exported to; null: the Music folder. */
    val exportDir: String? = null,
    /** Keyboard shortcuts by action name; null or a missing action: the defaults (see [app.musikbox.desktop.ui.Shortcuts]). */
    val shortcuts: Map<String, List<app.musikbox.shortcuts.KeyCombo>>? = null,
    val cacheSizeMb: Int = 2048,
    val lastSyncAt: Long = 0L,
    /** When the newest song in the tracks pool came, as of the last look at it (epoch ms); 0 = never looked. */
    val poolSeenAt: Long = 0L,
    /** The pool as the server last described it (its pool events), once its songs were fetched. */
    val poolMark: String? = null,
    /** A desktop notification when songs land in the tracks pool while the window isn't in front. */
    val notifyNewSongs: Boolean = true,
    /** Songs dropped from the tracks pool (musikbox-server keeps the list too; see [app.musikbox.data.PoolDrops]). */
    val poolDropped: Set<String> = emptySet(),
    /** Songs that came into the pool after this (epoch ms) are to sort, until kept or dropped; 0 until the pool is first known. */
    val poolSortSince: Long = 0L,
    val volume: Int = 80,
    val windowWidth: Int = 1320,
    val windowHeight: Int = 860,
    // ---- Device sync ----
    val deviceId: String? = null,
    val deviceName: String? = null,
    /** Hex PBKDF2 key derived from the password at sign-in; shared by the account's devices. */
    val syncKey: String? = null,
    val syncEnabled: Boolean = true,
    val shareDownloadList: Boolean = false,
    val manualPeers: List<String> = emptyList(),
    /** This computer's equalizer. Not synced: the right sound depends on the speakers or headphones. */
    val equalizer: EqSettings = EqSettings(),
) {
    val credentials: Credentials?
        get() = if (serverUrl != null && username != null && salt != null && token != null) {
            Credentials(serverUrl, username, salt, token)
        } else null
}

class SettingsRepo {
    private val store = JsonFile(AppPaths.settingsFile, DesktopSettings.serializer(), private = true)
    private val _state = MutableStateFlow((store.load() ?: DesktopSettings()).let { s ->
        // Older versions kept only the list: give it records (and numbers) once.
        if (s.radioPrefs.isEmpty() && s.radioFavorites.isNotEmpty()) {
            val r = RadioFavorites.fixed(RadioFavorites.fromList(s.radioFavorites), System.currentTimeMillis())
            s.copy(radioPrefs = r, radioFavorites = RadioFavorites.list(r))
        } else s
    })
    val state: StateFlow<DesktopSettings> = _state.asStateFlow()
    val current: DesktopSettings get() = _state.value

    fun update(transform: (DesktopSettings) -> DesktopSettings) {
        _state.update(transform)
        store.saveBlocking(_state.value)
    }

    /** Change the favourite stations; numbers are fixed up and the list follows. */
    fun updateRadio(block: (Map<String, app.musikbox.sync.PrefRecord>) -> Map<String, app.musikbox.sync.PrefRecord>) = update {
        val r = RadioFavorites.fixed(block(it.radioPrefs), System.currentTimeMillis())
        it.copy(radioPrefs = r, radioFavorites = RadioFavorites.list(r))
    }

    fun toggleRadioFavorite(id: String) = updateRadio { RadioFavorites.toggled(it, id, System.currentTimeMillis()) }

    fun renumberRadio(id: String, n: Int) = updateRadio { RadioFavorites.renumbered(it, id, n, System.currentTimeMillis()) }

    fun signIn(c: Credentials) = update {
        it.copy(serverUrl = c.serverUrl, username = c.username, salt = c.salt, token = c.token)
    }

    fun signOut() = update {
        it.copy(serverUrl = null, username = null, salt = null, token = null, lastSyncAt = 0, syncKey = null, poolSeenAt = 0, poolMark = null, poolDropped = emptySet(), poolSortSince = 0)
    }
}
