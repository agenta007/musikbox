package app.musikbox.data

/**
 * The playlist of scout's tracks pool, the one folder every download goes into (gen_playlists.py
 * names each folder's playlist after the folder). Both apps keep a fixed link to it at the top
 * of the playlists, whatever the sort.
 */
object TracksPool {
    const val NAME = "tracks_pool"

    fun matches(name: String): Boolean = name.trim().replace(' ', '_').equals(NAME, ignoreCase = true)

    /** The pool playlist among [playlists], or null when the server has none. */
    fun <T> find(playlists: Iterable<T>, name: (T) -> String): T? = playlists.firstOrNull { matches(name(it)) }
}
