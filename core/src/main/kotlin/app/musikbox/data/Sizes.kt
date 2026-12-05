package app.musikbox.data

import app.musikbox.data.remote.AlbumDto
import app.musikbox.ui.components.formatBytes
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

/**
 * The size of a playlist or an album on the server: the files' sizes added up. [complete] is
 * false when the server didn't report the size of some songs; [bytes] then counts the rest.
 */
data class SizeTotal(val bytes: Long, val complete: Boolean) {
    /** "54.2 MB", or "54.2 MB+" when some songs' sizes are unknown. */
    val label: String get() = formatBytes(bytes) + if (complete) "" else "+"
}

/** The total of [sizes] (one per song, null = unknown); null when no size is known at all. */
fun sizeTotal(sizes: Iterable<Long?>): SizeTotal? {
    var bytes = 0L
    var known = 0
    var unknown = 0
    for (s in sizes) if (s != null && s > 0) { bytes += s; known++ } else unknown++
    return if (known == 0) null else SizeTotal(bytes, unknown == 0)
}

/**
 * A playlist's size from the songs this device knows ([sizes]); short of [songCount] songs (not
 * all fetched yet) it is marked incomplete.
 */
fun playlistSize(sizes: List<Long?>, songCount: Int): SizeTotal? =
    sizeTotal(sizes)?.let { if (sizes.size < songCount) it.copy(complete = false) else it }

/** An album's size, from its songs. */
fun AlbumDto.sizeTotal(): SizeTotal? = sizeTotal(song.filterNot { it.isDir }.map { it.size })

/**
 * Album sizes, looked up on demand: Subsonic's album lists don't carry sizes, so each album's
 * songs are fetched once ([load], i.e. getAlbum) and the total kept for the rest of the session.
 */
class AlbumSizes(
    private val scope: CoroutineScope,
    private val load: suspend (albumId: String) -> AlbumDto,
) {
    private val _sizes = MutableStateFlow<Map<String, SizeTotal>>(emptyMap())
    /** albumId → size, for the albums looked up so far. */
    val sizes: StateFlow<Map<String, SizeTotal>> = _sizes.asStateFlow()

    private val pending = mutableSetOf<String>()
    /** Albums whose songs carry no sizes: not asked again. */
    private val failed = mutableSetOf<String>()
    private val limit = Semaphore(4)

    /** Looks up [albumId]'s size unless it's known, on its way, or has no sizes on the server. */
    fun request(albumId: String?) {
        if (albumId.isNullOrBlank() || albumId in _sizes.value) return
        synchronized(pending) { if (albumId in failed || !pending.add(albumId)) return }
        scope.launch {
            try {
                val size = limit.withPermit { load(albumId) }.sizeTotal()
                if (size != null) _sizes.update { it + (albumId to size) }
                else synchronized(pending) { failed += albumId }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Offline or the server hiccupped: asked again the next time the album is shown.
            } finally {
                synchronized(pending) { pending -= albumId }
            }
        }
    }
}
