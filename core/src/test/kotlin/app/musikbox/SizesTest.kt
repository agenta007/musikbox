package app.musikbox

import app.musikbox.data.AlbumSizes
import app.musikbox.data.SizeTotal
import app.musikbox.data.playlistSize
import app.musikbox.data.remote.AlbumDto
import app.musikbox.data.remote.SongDto
import app.musikbox.data.sizeTotal
import app.musikbox.nerds.nerdSections
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger

class SizesTest {
    private val mb = 1024L * 1024

    @Test fun addsUpAndLabels() {
        assertEquals(SizeTotal(30 * mb, true), sizeTotal(listOf(10 * mb, 20 * mb)))
        assertEquals("30.0 MB", sizeTotal(listOf(10 * mb, 20 * mb))!!.label)
        assertEquals("1.5 GB", sizeTotal(listOf(1024 * mb, 512 * mb))!!.label)
    }

    @Test fun unknownSizesMakeItAMinimum() {
        val t = sizeTotal(listOf(10 * mb, null, 0))!!
        assertEquals(SizeTotal(10 * mb, false), t)
        assertEquals("10.0 MB+", t.label)
        assertNull(sizeTotal(listOf(null, null)))
        assertNull(sizeTotal(emptyList()))
    }

    @Test fun playlistWithSongsNotFetchedYetIsIncomplete() {
        assertEquals(SizeTotal(20 * mb, true), playlistSize(listOf(10 * mb, 10 * mb), songCount = 2))
        assertEquals(SizeTotal(20 * mb, false), playlistSize(listOf(10 * mb, 10 * mb), songCount = 5))
        assertNull(playlistSize(emptyList(), songCount = 5))
    }

    private fun album(id: String, vararg sizes: Long?) =
        AlbumDto(id, "Album $id", song = sizes.mapIndexed { i, s -> SongDto("$id-$i", size = s) } + SongDto("$id-dir", isDir = true))

    @Test fun albumSizesAreFetchedOnceAndKept() = runBlocking {
        val calls = AtomicInteger()
        val sizes = AlbumSizes(CoroutineScope(SupervisorJob() + Dispatchers.Default)) { id -> calls.incrementAndGet(); album(id, 5 * mb, 7 * mb) }
        repeat(5) { sizes.request("a1") }
        val got = withTimeout(5_000) { sizes.sizes.first { "a1" in it } }
        assertEquals(SizeTotal(12 * mb, true), got["a1"])
        sizes.request("a1")
        assertEquals(1, calls.get())
    }

    @Test fun failedLookupIsRetriedLater() = runBlocking {
        val calls = AtomicInteger()
        val firstDone = CompletableDeferred<Unit>()
        val sizes = AlbumSizes(CoroutineScope(SupervisorJob() + Dispatchers.Default)) { id ->
            if (calls.incrementAndGet() == 1) { firstDone.complete(Unit); throw IOException("offline") }
            album(id, 3 * mb)
        }
        sizes.request("a2")
        firstDone.await()
        // The failed attempt clears itself; poll until a new request is taken.
        val got = withTimeout(5_000) {
            while ("a2" !in sizes.sizes.value) { sizes.request("a2"); kotlinx.coroutines.delay(20) }
            sizes.sizes.value
        }
        assertEquals(SizeTotal(3 * mb, true), got["a2"])
    }

    @Test fun nerdsShowTheAlbumSize() {
        val file = nerdSections(SongDto("s", size = 8 * mb), null, null, null, null, albumSize = SizeTotal(120 * mb, true)).single()
        val rows = file.rows.associate { it.label to it.value }
        assertEquals("120 MB", rows["Album size"])
        val none = nerdSections(SongDto("s", size = 8 * mb), null, null, null, null).single()
        assertNull(none.rows.firstOrNull { it.label == "Album size" })
    }
}
