package app.musikbox.data

import app.musikbox.data.remote.MusikboxServerApi
import app.musikbox.data.remote.ServerApiException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/**
 * The tracks pool as an inbox: songs that came in are sorted by keeping them (liking one, or
 * putting it in a playlist) or dropping them (out of the pool for good, though not off the
 * server). What's left came in after sorting began and is neither: "to sort".
 */
object PoolInbox {
    /**
     * The songs still to sort, in the order given: they came after [since] (milliseconds; 0 while
     * sorting hasn't begun, when nothing is), and aren't [kept] or [dropped].
     */
    fun <T> toSort(songs: List<T>, id: (T) -> String, addedAt: (T) -> Long?, kept: Set<String>, dropped: Set<String>, since: Long): List<T> {
        if (since <= 0) return emptyList()
        return songs.filter { s ->
            val at = addedAt(s)
            at != null && at > since && id(s) !in kept && id(s) !in dropped
        }
    }

    /**
     * Where sorting begins. The first time the pool's songs are known, the ones already there
     * count as sorted: a first look shouldn't hand someone their whole library to go through.
     */
    fun startAfterSync(since: Long, added: Iterable<Long?>): Long = TracksPool.seenAfterSync(since, added)

    /** Whether songs in this playlist count as kept: not the pool, and not a smart playlist (which picks songs by itself). */
    fun keeps(playlistId: String, name: String, poolId: String?): Boolean =
        playlistId != poolId && !SmartRules.isSmart(playlistId) && !TracksPool.matches(name)
}

/**
 * The songs dropped from the pool, kept on this device ([persist] saves the list) and on
 * musikbox-server when that's the server: there they're each listener's own and reach their
 * other devices. Other servers have no pool of their own to drop from, so the list here is all
 * there is.
 */
class PoolDrops(
    private val server: MusikboxServerApi,
    /** Whether the server is musikbox-server (others have no list to keep in step with). */
    private val onMusikboxServer: () -> Boolean,
    initial: Set<String>,
    private val persist: (Set<String>) -> Unit,
) {
    private val _dropped = MutableStateFlow(initial)
    /** The songs dropped, as of now (changes show before the server has them). */
    val dropped: StateFlow<Set<String>> = _dropped.asStateFlow()

    private fun read(): Set<String> = _dropped.value

    private fun write(songs: Set<String>) {
        _dropped.value = songs
        persist(songs)
    }

    /** Forgets the list (signed out). */
    fun clear() = write(emptySet())

    /** How a drop (or a return) went. */
    enum class Outcome {
        /** The server has it too. */
        Everywhere,
        /** The server has no list of drops: this device's is all there is. */
        HereOnly,
        /** The server couldn't be reached; it's dropped here, and the next sync may undo that. */
        Failed,
    }

    /** Drops [ids] from the pool, or (with [dropped] false) brings them back. */
    suspend fun set(ids: Collection<String>, dropped: Boolean): Outcome {
        if (ids.isEmpty()) return Outcome.Everywhere
        _dropped.update { if (dropped) it + ids else it - ids.toSet() }
        persist(_dropped.value)
        if (!onMusikboxServer()) return Outcome.HereOnly
        return try {
            ids.chunked(1000).forEach { server.dropFromPool(it, dropped) }
            Outcome.Everywhere
        } catch (e: ServerApiException) {
            if (e.status == 404 || e.status == 405) Outcome.HereOnly else Outcome.Failed
        } catch (e: java.io.IOException) {
            Outcome.Failed
        }
    }

    /** Takes the server's list, when it keeps one (drops made on other devices come with it). */
    suspend fun refresh(): Boolean = if (!onMusikboxServer()) false else try {
        val songs = server.droppedFromPool().map { it.id }.toSet()
        if (songs != read()) write(songs)
        true
    } catch (e: ServerApiException) {
        false
    } catch (e: java.io.IOException) {
        false
    }
}
