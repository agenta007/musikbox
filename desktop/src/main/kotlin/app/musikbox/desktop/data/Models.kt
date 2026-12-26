package app.musikbox.desktop.data

import app.musikbox.data.remote.PlaylistDto
import app.musikbox.data.remote.SongDto
import app.musikbox.lyrics.LyricsQuery
import kotlinx.serialization.Serializable

@Serializable
data class Song(
    val id: String,
    val title: String,
    val artist: String? = null,
    val album: String? = null,
    val albumId: String? = null,
    val artistId: String? = null,
    val coverArt: String? = null,
    val track: Int? = null,
    val discNumber: Int? = null,
    val year: Int? = null,
    val genre: String? = null,
    val durationSec: Int = 0,
    val bitRate: Int? = null,
    val suffix: String? = null,
    val sizeBytes: Long? = null,
    val starred: Boolean = false,
    /** When it came into the server's library (ISO 8601), for the tracks pool's newest first. */
    val created: String? = null,
)

fun Song.lyricsQuery() = LyricsQuery(id, title, artist, album, durationSec)

@Serializable
data class Playlist(
    val id: String,
    val name: String,
    val comment: String? = null,
    val owner: String? = null,
    val isPublic: Boolean = false,
    val songCount: Int = 0,
    val durationSec: Long = 0,
    val coverArt: String? = null,
    val created: String? = null,
    val changed: String? = null,
    /** Server `changed` stamp when [trackIds] were last fetched; null = never. */
    val tracksSyncedChanged: String? = null,
    val trackIds: List<String> = emptyList(),
    /** Its songs' play counts on the server, summed when [trackIds] were last fetched; null = not yet. */
    val serverPlays: Long? = null,
    /**
     * Its songs' file sizes added up (the ones whose size is known) and how many those are,
     * worked out when [trackIds] are stored ([withSize]); null = not yet.
     */
    val knownBytes: Long? = null,
    val knownCount: Int = 0,
)

/** This playlist with its songs' sizes added up from [songs]. */
fun Playlist.withSize(songs: Map<String, Song>): Playlist {
    var bytes = 0L
    var known = 0
    for (id in trackIds) {
        val size = songs[id]?.sizeBytes
        if (size != null && size > 0) { bytes += size; known++ }
    }
    return copy(knownBytes = bytes, knownCount = known)
}

/**
 * Its size as stored with its songs: null when no song's size is known; incomplete when some
 * aren't, or when fewer songs than [Playlist.songCount] are fetched.
 */
val Playlist.storedSize: app.musikbox.data.SizeTotal?
    get() = knownBytes?.takeIf { knownCount > 0 }?.let { app.musikbox.data.SizeTotal(it, knownCount == trackIds.size && trackIds.size >= songCount) }

/** Local-only state Subsonic has no notion of. */
@Serializable
data class Prefs(
    val isFavorite: Boolean = false,
    val favoritedAt: Long? = null,
    val lastPlayedAt: Long? = null,
    val offline: Boolean = false,
    /** When [isFavorite] / [offline] last changed — for last-writer-wins sync between devices. */
    val favoriteChangedAt: Long = 0,
    val offlineChangedAt: Long = 0,
    /** Songs played from it on this computer since its tracks were last fetched (see playlistPlays). */
    val localPlays: Int = 0,
    /** Its number for voice commands while saved (see [app.musikbox.voice.PlaylistNumbers]); 0 = none. */
    val number: Int = 0,
    val numberChangedAt: Long = 0,
)

@Serializable
data class LibraryData(
    val playlists: Map<String, Playlist> = emptyMap(),
    val songs: Map<String, Song> = emptyMap(),
    val prefs: Map<String, Prefs> = emptyMap(),
) {
    /** Sizes for playlists stored before they were kept with them. */
    fun withSizes(): LibraryData =
        if (playlists.values.none { it.knownBytes == null && it.trackIds.isNotEmpty() }) this
        else copy(playlists = playlists.mapValues { (_, p) -> if (p.knownBytes == null && p.trackIds.isNotEmpty()) p.withSize(songs) else p })
}

data class PlaylistItem(
    val playlist: Playlist,
    val prefs: Prefs,
    /** Its songs' file sizes added up; null until its songs are fetched. */
    val size: app.musikbox.data.SizeTotal? = null,
) {
    val id get() = playlist.id
    val name get() = playlist.name
    val isFavorite get() = prefs.isFavorite
    val offline get() = prefs.offline
    val lastPlayedAt get() = prefs.lastPlayedAt
    /** "Play [number]" plays it; null unless saved. */
    val number: Int? get() = prefs.number.takeIf { it > 0 && prefs.isFavorite }
    /** For "Most played". */
    val plays get() = app.musikbox.data.playlistPlays(playlist.serverPlays, prefs.localPlays)
    val playsText: String? get() = app.musikbox.data.playCountText(playlist.serverPlays, prefs.localPlays)
}

fun SongDto.toSong() = Song(
    id = id, title = title, artist = artist, album = album, albumId = albumId, artistId = artistId,
    coverArt = coverArt, track = track, discNumber = discNumber, year = year, genre = genre,
    durationSec = duration, bitRate = bitRate, suffix = suffix, sizeBytes = size, starred = starred != null,
    created = created,
)

fun PlaylistDto.toPlaylist(tracksSyncedChanged: String?, trackIds: List<String>, serverPlays: Long? = null) = Playlist(
    id = id, name = name, comment = comment, owner = owner, isPublic = public, songCount = songCount,
    durationSec = duration, coverArt = coverArt, created = created, changed = changed,
    tracksSyncedChanged = tracksSyncedChanged, trackIds = trackIds, serverPlays = serverPlays,
)
