package app.musikbox

import app.musikbox.data.LIKED_PLAYLIST_ID
import app.musikbox.sync.PrefRecord
import app.musikbox.sync.mergeRecord
import app.musikbox.voice.PlaylistNumbers
import app.musikbox.voice.VoiceCommands
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceTest {
    private fun saved(at: Long, number: Int = 0, numberAt: Long = 0) = PrefRecord(favorite = true, favoriteAt = at, number = number, numberAt = numberAt)

    private fun Map<String, PrefRecord>.fixed(known: Set<String> = keys) = this + PlaylistNumbers.numberFixes(this, known, now = 999)
    private fun Map<String, PrefRecord>.numbers() = filterValues { it.number != 0 }.mapValues { it.value.number }

    @Test fun newlySavedTakeTheLowestFreeNumbersInOrderSaved() {
        val r = mapOf("b" to saved(20), "a" to saved(10), "c" to saved(30, number = 2, numberAt = 5), LIKED_PLAYLIST_ID to saved(1))
        assertEquals(mapOf("a" to 1, "c" to 2, "b" to 3), r.fixed().numbers())
        assertEquals("already consistent", emptyMap<String, PrefRecord>(), PlaylistNumbers.numberFixes(r.fixed(), r.keys, 1000))
    }

    @Test fun unsavingFreesTheNumberWithoutShiftingOthers() {
        val r = mapOf("a" to saved(10, 1, 5), "b" to saved(20, 2, 5), "c" to saved(30, 3, 5))
        val after = (r + ("b" to r.getValue("b").copy(favorite = false, favoriteAt = 40))).fixed()
        assertEquals(mapOf("a" to 1, "c" to 3), after.numbers())
        val resaved = (after + ("d" to saved(50))).fixed()
        assertEquals(2, resaved.getValue("d").number)
    }

    @Test fun clashesFromTwoDevicesResolveTheSameWayEverywhere() {
        // Phone gave 4 to x, computer gave 4 to y, a moment later.
        val merged = mapOf("x" to saved(10, 4, 100), "y" to saved(20, 4, 200), "z" to saved(5, 1, 50))
        val fixed = merged.fixed()
        assertEquals(4, fixed.getValue("x").number)
        assertEquals(2, fixed.getValue("y").number)
    }

    @Test fun unknownPlaylistsKeepTheirNumberButGetNoNewOne() {
        val r = mapOf("here" to saved(10), "elsewhere" to saved(5, 1, 5), "new elsewhere" to saved(1))
        val fixed = r.fixed(known = setOf("here"))
        assertEquals(mapOf("elsewhere" to 1, "here" to 2), fixed.numbers())
    }

    @Test fun renumberSwapsAndSyncs() {
        val r = mapOf("a" to saved(10, 1, 5), "b" to saved(20, 2, 5))
        val ch = PlaylistNumbers.renumber(r, "a", 2, now = 77)
        assertEquals(2, ch.getValue("a").number)
        assertEquals(1, ch.getValue("b").number)
        val other = mergeRecord(r.getValue("a"), ch.getValue("a"), includeOffline = false)
        assertEquals(2, other.number)
        assertEquals(77, other.numberAt)
    }

    @Test fun phrases() {
        assertEquals("twenty one", VoiceCommands.words(21))
        assertEquals("forty", VoiceCommands.words(40))
        assertEquals(3, VoiceCommands.parse("play three"))
        assertEquals(21, VoiceCommands.parse("play twenty one"))
        assertEquals(90, VoiceCommands.parse("[unk] play ninety"))
        assertNull(VoiceCommands.parse("play"))
        assertNull(VoiceCommands.parse("three"))
        assertNull(VoiceCommands.parse("play three [unk]"))
        assertNull(VoiceCommands.parse("play one two three"))
        val g = VoiceCommands.grammar(12)
        assertTrue(g, "\"play twelve\"" in g && "\"[unk]\"" in g && "thirteen" !in g && "music" !in g)
    }

    @Test fun confidentResultsOnly() {
        val sure = """{"result":[{"conf":1.0,"word":"[unk]"},{"conf":0.98,"word":"play"},{"conf":0.9,"word":"seven"}],"text":"[unk] play seven"}"""
        assertEquals(7, VoiceCommands.parseResult(sure))
        assertNull(VoiceCommands.parseResult(sure.replace("0.9,", "0.4,")))
        assertEquals("only play and the number need to be sure", 7, VoiceCommands.parseResult(sure.replace("""1.0,"word":"[unk]"""", """0.2,"word":"[unk]"""")))
        assertNull(VoiceCommands.parseResult("""{"result":[{"conf":1.0,"word":"play"},{"conf":1.0,"word":"two"},{"conf":1.0,"word":"[unk]"}],"text":"play two [unk]"}"""))
        assertNull(VoiceCommands.parseResult("""{"text":""}"""))
        assertNull(VoiceCommands.parseResult("""{"text":"[unk]"}"""))
    }
}
