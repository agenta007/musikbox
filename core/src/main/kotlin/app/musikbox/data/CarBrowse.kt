package app.musikbox.data

/**
 * What a car's screen (Android Auto) can browse: four tabs (Liked, the tracks pool, saved
 * playlists, all playlists), playlists under them, and their songs. Kept free of Android so it
 * can be tested; the playback service turns [Node]s into media items.
 *
 * Ids say where something is, so a song picked in a car plays with the rest of its playlist:
 * `pl|<playlist>` is a playlist, `s|<playlist>|<song>` a song in one.
 */
object CarBrowse {
    const val ROOT = "root"
    const val LIKED = "liked"
    const val POOL = "pool"
    const val SAVED = "saved"
    const val PLAYLISTS = "playlists"
    /** A playable item at the top of the pool: its smart shuffle. */
    const val POOL_SHUFFLE = "pool-shuffle"

    /** Cars list at most this many songs in a folder; more is slow to scroll and to send. */
    const val MAX_SONGS = 500

    /** Something on the car's screen: a folder to open or a song to play. */
    data class Node(
        val id: String,
        val title: String,
        val subtitle: String? = null,
        val playable: Boolean,
        val browsable: Boolean,
        /** Subsonic cover art id. */
        val coverArt: String? = null,
        /** For songs: the song's own id. */
        val songId: String? = null,
    )

    /** What an id points at. */
    sealed interface Target {
        data object Root : Target
        data class Tab(val id: String) : Target
        data class Playlist(val id: String) : Target
        data class Song(val playlistId: String, val songId: String) : Target
        data object PoolShuffle : Target
        data object Unknown : Target
    }

    fun playlistId(id: String) = "pl|$id"
    fun songId(playlistId: String, songId: String) = "s|$playlistId|$songId"

    fun parse(id: String): Target = when {
        id == ROOT -> Target.Root
        id in TABS -> Target.Tab(id)
        id == POOL_SHUFFLE -> Target.PoolShuffle
        id.startsWith("pl|") -> id.removePrefix("pl|").takeIf { it.isNotEmpty() }?.let { Target.Playlist(it) } ?: Target.Unknown
        id.startsWith("s|") -> {
            val rest = id.removePrefix("s|")
            val bar = rest.indexOf('|')
            if (bar <= 0 || bar == rest.lastIndex) Target.Unknown else Target.Song(rest.substring(0, bar), rest.substring(bar + 1))
        }
        else -> Target.Unknown
    }

    private val TABS = setOf(LIKED, POOL, SAVED, PLAYLISTS)

    /** The tabs, in order; the pool's only when the server has one. */
    fun tabs(hasPool: Boolean): List<Node> = listOfNotNull(
        Node(LIKED, "Liked", playable = false, browsable = true),
        Node(POOL, "Tracks pool", playable = false, browsable = true).takeIf { hasPool },
        Node(SAVED, "Saved", playable = false, browsable = true),
        Node(PLAYLISTS, "Playlists", playable = false, browsable = true),
    )

    /** A playlist as a folder: its name, and how many songs. */
    fun playlist(id: String, name: String, songCount: Int, coverArt: String?): Node =
        Node(playlistId(id), name, if (songCount == 1) "1 song" else "$songCount songs", playable = false, browsable = true, coverArt = coverArt)

    /** A playlist's songs, as many as a car takes. */
    fun songs(playlistId: String, songs: List<SongLike>): List<Node> =
        songs.take(MAX_SONGS).map { s ->
            Node(songId(playlistId, s.id), s.title, s.artist, playable = true, browsable = false, coverArt = s.coverArt, songId = s.id)
        }

    /** The pool's folder: its shuffle first, then its songs newest first. */
    fun pool(poolId: String, songs: List<SongLike>, smartShuffle: Boolean): List<Node> =
        listOf(Node(POOL_SHUFFLE, if (smartShuffle) "Smart shuffle" else "Shuffle", "The whole pool", playable = true, browsable = false)) +
            songs(poolId, songs)

    /** Where a song picked in a playlist starts: its place among the playlist's songs (0 if it's gone). */
    fun startIndex(songs: List<String>, songId: String): Int = songs.indexOf(songId).coerceAtLeast(0)

    /** The little a song needs to show in a car. */
    data class SongLike(val id: String, val title: String, val artist: String?, val coverArt: String?)
}
