package app.musikbox

import app.musikbox.data.LIKED_PLAYLIST_ID
import app.musikbox.data.TracksPool
import app.musikbox.sync.PrefRecord
import app.musikbox.voice.PauseListening
import app.musikbox.voice.PlaylistNumbers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class PauseListeningTest {
    private class Mic {
        val state = MutableStateFlow(false)
        val on get() = state.value
        var ons = 0
        var offs = 0
    }

    private fun kotlinx.coroutines.test.TestScope.setup(enabled: Boolean = true, minutes: Int = 30): Pair<MutableStateFlow<Boolean>, Mic> {
        val playing = MutableStateFlow(false)
        val mic = Mic()
        PauseListening.watch(backgroundScope, playing, mic.state, { enabled }, { minutes }, { mic.state.value = true; mic.ons++ }, { mic.state.value = false; mic.offs++ })
        runCurrent()
        return playing to mic
    }

    @Test fun pauseTurnsListeningOnAndItTurnsOffAfterTheSetTime() = runTest {
        val (playing, mic) = setup()
        assertFalse("nothing played yet: no pause", mic.on)
        playing.value = true; runCurrent()
        playing.value = false; runCurrent()
        assertTrue(mic.on)
        advanceTimeBy(29 * 60_000L); runCurrent()
        assertTrue(mic.on)
        advanceTimeBy(60_000L + 1); runCurrent()
        assertFalse(mic.on)
        assertEquals(1, mic.offs)
    }

    @Test fun playingAgainCancelsTheCountdown() = runTest {
        val (playing, mic) = setup(minutes = 10)
        playing.value = true; runCurrent()
        playing.value = false; runCurrent()
        advanceTimeBy(9 * 60_000L)
        playing.value = true; runCurrent()   // "play 3"
        advanceTimeBy(60 * 60_000L); runCurrent()
        assertTrue("still listening while music plays", mic.on)
        assertEquals(0, mic.offs)
        // The next pause starts a fresh countdown.
        playing.value = false; runCurrent()
        advanceTimeBy(10 * 60_000L + 1); runCurrent()
        assertFalse(mic.on)
    }

    @Test fun switchedOffInSettingsDoesNothing() = runTest {
        val (playing, mic) = setup(enabled = false)
        playing.value = true; runCurrent()
        playing.value = false; runCurrent()
        advanceTimeBy(3 * 60 * 60_000L); runCurrent()
        assertEquals(0, mic.ons)
        assertEquals(0, mic.offs)
    }

    @Test fun listeningSwitchedOnByHandWhilePausedAlsoTimesOut() = runTest {
        val (_, mic) = setup(minutes = 15)
        mic.state.value = true; runCurrent()     // the switch, or still on from last time
        advanceTimeBy(15 * 60_000L + 1); runCurrent()
        assertFalse(mic.on)
        assertEquals(0, mic.ons)
    }

    private fun saved(number: Int, at: Long = 0) = PrefRecord(favorite = true, favoriteAt = at, number = number, numberAt = 1)

    @Test fun mostPlayedPlaylistIsNumberOne() {
        val records = mapOf(
            "a" to saved(1), "b" to saved(2), "c" to saved(3), "d" to saved(4),
            "unsaved" to PrefRecord(favorite = false), LIKED_PLAYLIST_ID to PrefRecord(favorite = true),
            "elsewhere" to saved(5),
        )
        val plays = mapOf("a" to 3L, "b" to 40L, "c" to 12L, "d" to 12L, "unsaved" to 999L, LIKED_PLAYLIST_ID to 999L)
        val out = PlaylistNumbers.byPlays(records, plays, now = 100)
        val numbers = (records + out).filterValues { it.number > 0 }.mapValues { it.value.number }
        // b (40) → 1; c and d tie on 12, c had the lower number → 2, 3; a → 4; unknown here → last.
        assertEquals(mapOf("b" to 1, "c" to 2, "d" to 3, "a" to 4, "elsewhere" to 5), numbers)
        assertEquals(setOf("a", "b", "c", "d"), out.keys)  // "elsewhere" kept 5: not rewritten
        assertTrue(out.values.all { it.numberAt == 100L })
        // Running it again changes nothing, and the numbers pass the usual checks.
        assertTrue(PlaylistNumbers.byPlays(records + out, plays, 200).isEmpty())
        assertTrue(PlaylistNumbers.numberFixes(records + out, plays.keys + "elsewhere", 300).isEmpty())
    }

    @Test fun tracksPoolIsFoundByName() {
        assertTrue(TracksPool.matches("tracks_pool"))
        assertTrue(TracksPool.matches("Tracks Pool "))
        assertFalse(TracksPool.matches("tracks_spotify"))
        assertEquals("tracks_pool", TracksPool.find(listOf("Gym", "tracks_pool", "x")) { it })
        assertNull(TracksPool.find(listOf("Gym")) { it })
    }
}
