package app.musikbox

import app.musikbox.data.CarBrowse
import app.musikbox.data.CarBrowse.Target
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CarBrowseTest {
    private fun song(id: String) = CarBrowse.SongLike(id, "Title $id", "Artist", "al-$id")

    @Test fun idsSayWhereThingsAre() {
        assertEquals(Target.Root, CarBrowse.parse("root"))
        assertEquals(Target.Tab("pool"), CarBrowse.parse("pool"))
        assertEquals(Target.Playlist("p1"), CarBrowse.parse(CarBrowse.playlistId("p1")))
        // Song ids may hold anything after the playlist's, bars included.
        assertEquals(Target.Song("p1", "a|b"), CarBrowse.parse(CarBrowse.songId("p1", "a|b")))
        assertEquals(Target.PoolShuffle, CarBrowse.parse("pool-shuffle"))
        for (bad in listOf("", "pl|", "s|", "s|p1", "s|p1|", "s||x", "nothing")) assertEquals(bad, Target.Unknown, CarBrowse.parse(bad))
    }

    @Test fun theTreeHasFourTabsAndThePoolStartsWithItsShuffle() {
        assertEquals(listOf("liked", "pool", "saved", "playlists"), CarBrowse.tabs(hasPool = true).map { it.id })
        assertEquals(listOf("liked", "saved", "playlists"), CarBrowse.tabs(hasPool = false).map { it.id })
        assertTrue(CarBrowse.tabs(true).all { it.browsable && !it.playable })

        val pool = CarBrowse.pool("pool", listOf(song("a"), song("b")), smartShuffle = true)
        assertEquals(listOf("pool-shuffle", "s|pool|a", "s|pool|b"), pool.map { it.id })
        assertEquals("Smart shuffle", pool[0].title)
        assertTrue(pool.all { it.playable && !it.browsable })
        assertEquals("b", pool[2].songId)

        val p = CarBrowse.playlist("p1", "Road trip", 1, "pl-1")
        assertEquals(Triple("pl|p1", "1 song", true), Triple(p.id, p.subtitle, p.browsable))
        assertFalse(p.playable)
    }

    @Test fun bigPlaylistsAreCutAndPicksStartWhereTheyWere() {
        val many = (1..900).map { song("s$it") }
        assertEquals(CarBrowse.MAX_SONGS, CarBrowse.songs("p", many).size)
        assertEquals(2, CarBrowse.startIndex(listOf("a", "b", "c"), "c"))
        assertEquals(0, CarBrowse.startIndex(listOf("a", "b"), "gone"))
    }
}
