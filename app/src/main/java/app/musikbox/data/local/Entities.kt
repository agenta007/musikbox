package app.musikbox.data.local

import androidx.room.ColumnInfo
import androidx.room.Embedded
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import app.musikbox.lyrics.LyricsQuery
import kotlinx.serialization.Serializable

@Entity(tableName = "playlists")
data class PlaylistEntity(
    @PrimaryKey val id: String,
    val name: String,
    val comment: String?,
    val owner: String?,
    val isPublic: Boolean,
    val songCount: Int,
    val durationSec: Long,
    val coverArt: String?,
    val created: String?,
    val changed: String?,
    /** The server's `changed` stamp at the moment tracks were last cached; null = never cached. */
    val tracksSyncedChanged: String?,
    /** Its songs' play counts on the server, summed when tracks were last cached; null = not yet. */
    val serverPlays: Long? = null,
)

/** Local-only state the Subsonic API has no notion of. Survives server re-syncs. */
@Entity(tableName = "playlist_prefs")
data class PlaylistPrefs(
    @PrimaryKey val playlistId: String,
    val isFavorite: Boolean = false,
    val favoritedAt: Long? = null,
    val lastPlayedAt: Long? = null,
    val offline: Boolean = false,
    /** When [isFavorite] / [offline] last changed — for last-writer-wins sync between devices. */
    @ColumnInfo(defaultValue = "0") val favoriteChangedAt: Long = 0,
    @ColumnInfo(defaultValue = "0") val offlineChangedAt: Long = 0,
    /** Songs played from it on this device since its tracks were last synced (see playlistPlays). */
    @ColumnInfo(defaultValue = "0") val localPlays: Int = 0,
    /** Its number for voice commands while saved (see [app.musikbox.voice.PlaylistNumbers]); 0 = none. */
    @ColumnInfo(defaultValue = "0") val number: Int = 0,
    @ColumnInfo(defaultValue = "0") val numberChangedAt: Long = 0,
)

@Serializable
@Entity(tableName = "songs")
data class SongEntity(
    @PrimaryKey val id: String,
    val title: String,
    val artist: String?,
    val album: String?,
    val albumId: String?,
    val artistId: String?,
    val coverArt: String?,
    val track: Int?,
    val discNumber: Int?,
    val year: Int?,
    val genre: String?,
    val durationSec: Int,
    val bitRate: Int?,
    val suffix: String?,
    val sizeBytes: Long?,
    val starred: Boolean,
    /** When it came into the server's library (ISO 8601), for the tracks pool's newest first. */
    val created: String? = null,
)

fun SongEntity.lyricsQuery() = LyricsQuery(id, title, artist, album, durationSec)

@Entity(
    tableName = "playlist_tracks",
    primaryKeys = ["playlistId", "position"],
    indices = [Index("songId")],
)
data class PlaylistTrackEntity(
    val playlistId: String,
    val position: Int,
    val songId: String,
)

/**
 * A playlist's songs' file sizes added up (only songs whose size is known) and how many those
 * are. Stored with its tracks: adding them up for every playlist on every read was slow.
 */
@Entity(tableName = "playlist_sizes")
data class PlaylistSizeEntity(
    @PrimaryKey val playlistId: String,
    val knownBytes: Long,
    val knownCount: Int,
)

data class PlaylistItem(
    @Embedded val playlist: PlaylistEntity,
    val isFavorite: Boolean,
    val favoritedAt: Long? = null,
    val lastPlayedAt: Long?,
    val offline: Boolean,
    val localPlays: Int = 0,
    val numberRaw: Int = 0,
    val sizeKnownBytes: Long = 0,
    val sizeKnownCount: Int = 0,
) {
    val id get() = playlist.id
    /** Its songs' file sizes added up; null until its songs are fetched. */
    val size: app.musikbox.data.SizeTotal?
        get() = app.musikbox.data.SizeTotal(sizeKnownBytes, sizeKnownCount >= playlist.songCount).takeIf { sizeKnownCount > 0 }
    /** "Play [number]" plays it; null unless saved. */
    val number: Int? get() = numberRaw.takeIf { it > 0 && isFavorite }
    val name get() = playlist.name
    /** For "Most played". */
    val plays get() = app.musikbox.data.playlistPlays(playlist.serverPlays, localPlays)
    val playsText: String? get() = app.musikbox.data.playCountText(playlist.serverPlays, localPlays)
}

data class PlaylistTrack(
    @Embedded val song: SongEntity,
    val position: Int,
)

/** Slim (playlist, song) row for computing download progress without loading full songs. */
data class TrackRef(
    val playlistId: String,
    val songId: String,
    val sizeBytes: Long?,
)
