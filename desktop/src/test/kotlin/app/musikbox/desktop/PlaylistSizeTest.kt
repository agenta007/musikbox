package app.musikbox.desktop

import app.musikbox.data.playlistSize
import app.musikbox.desktop.data.LibraryData
import app.musikbox.desktop.data.Playlist
import app.musikbox.desktop.data.Song
import app.musikbox.desktop.data.storedSize
import app.musikbox.desktop.data.withSize
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

/** A playlist's stored size is what adding up its songs' sizes on every read used to give. */
class PlaylistSizeTest {
    private val mb = 1_000_000L
    private val songs = mapOf(
        "a" to Song("a", "A", sizeBytes = 3 * mb),
        "b" to Song("b", "B", sizeBytes = 5 * mb),
        "unknown" to Song("unknown", "U", sizeBytes = null),
        "zero" to Song("zero", "Z", sizeBytes = 0),
    )

    private fun expected(p: Playlist) = playlistSize(p.trackIds.map { songs[it]?.sizeBytes }, p.songCount)

    @Test
    fun storedSizeMatchesAddingUp() {
        val cases = listOf(
            listOf("a", "b") to 2,
            listOf("a", "b") to 5, // not every song fetched yet
            listOf("a", "a", "b") to 3, // a song twice
            listOf("a", "unknown") to 2,
            listOf("a", "zero", "missing") to 3,
            listOf("unknown", "zero") to 2,
            emptyList<String>() to 4,
        )
        for ((ids, count) in cases) {
            val p = Playlist("p", "P", songCount = count, trackIds = ids).withSize(songs)
            assertEquals("tracks $ids of $count", expected(p), p.storedSize)
        }
    }

    @Test
    fun libraryFromBeforeGetsItsSizesOnce() {
        val old = LibraryData(
            playlists = mapOf(
                "p" to Playlist("p", "P", songCount = 2, trackIds = listOf("a", "b")),
                "new" to Playlist("new", "Not fetched", songCount = 9),
            ),
            songs = songs,
        )
        val filled = old.withSizes()
        assertEquals(app.musikbox.data.SizeTotal(8 * mb, true), filled.playlists.getValue("p").storedSize)
        assertNull(filled.playlists.getValue("new").storedSize)
        assertSame(filled, filled.withSizes())
    }
}
