package app.musikbox

import app.musikbox.data.LIKED_PLAYLIST_ID
import app.musikbox.sync.PrefRecord
import app.musikbox.sync.mergeRecord
import app.musikbox.voice.PlaylistNumbers
import app.musikbox.voice.VoiceCommand
import app.musikbox.voice.VoiceCommands
import app.musikbox.radio.RadioFavorites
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
        assertEquals("one hundred", VoiceCommands.words(100))
        assertEquals(VoiceCommand.PlayPlaylist(3), VoiceCommands.parse("play three"))
        assertEquals(VoiceCommand.PlayPlaylist(21), VoiceCommands.parse("play twenty one"))
        assertEquals(VoiceCommand.PlayRadio(2), VoiceCommands.parse("radio two"))
        assertEquals(VoiceCommand.Volume(0), VoiceCommands.parse("volume zero"))
        assertEquals(VoiceCommand.Volume(45), VoiceCommands.parse("volume forty five"))
        assertEquals(VoiceCommand.Volume(100), VoiceCommands.parse("volume one hundred"))
        assertEquals(VoiceCommand.Stop, VoiceCommands.parse("stop"))
        assertEquals(VoiceCommand.Start, VoiceCommands.parse("[unk] start"))
        assertEquals(VoiceCommand.Loop, VoiceCommands.parse("loop"))
        assertEquals(VoiceCommand.Repeat, VoiceCommands.parse("repeat"))
        assertEquals(VoiceCommand.Shuffle, VoiceCommands.parse("shuffle"))
        assertEquals(VoiceCommand.Exit, VoiceCommands.parse("exit"))
        assertEquals(VoiceCommand.Next, VoiceCommands.parse("next"))
        assertEquals(VoiceCommand.Back, VoiceCommands.parse("back"))
        assertEquals(VoiceCommand.Back, VoiceCommands.parse("previous"))
        assertNull(VoiceCommands.parse("exit now"))
        assertNull(VoiceCommands.parse("play"))
        assertNull(VoiceCommands.parse("play zero"))
        assertNull(VoiceCommands.parse("three"))
        assertNull(VoiceCommands.parse("stop [unk]"))
        assertNull(VoiceCommands.parse("play three [unk]"))
        assertNull(VoiceCommands.parse("play one two three"))
        val g = VoiceCommands.grammar(12, 3)
        assertTrue(g, listOf("\"play twelve\"", "\"radio three\"", "\"volume one hundred\"", "\"stop\"", "\"shuffle\"", "\"[unk]\"").all { it in g })
        assertTrue(g, "thirteen" !in g.substringBefore("volume") && "radio four" !in g)
        assertTrue("no radio phrases without favourites", "radio" !in VoiceCommands.grammar(5, 0))
    }

    private fun result(vararg words: Triple<String, Double, Pair<Double, Double>>) =
        """{"result":[""" + words.joinToString(",") { (w, c, t) -> """{"conf":$c,"word":"$w","start":${t.first},"end":${t.second}}""" } +
            """],"text":"${words.joinToString(" ") { it.first }}"}"""

    @Test fun confidentResultsOnly() {
        val sure = result(Triple("[unk]", 1.0, 0.0 to 1.0), Triple("play", 0.98, 1.5 to 1.8), Triple("seven", 0.9, 1.8 to 2.2))
        assertEquals(VoiceCommand.PlayPlaylist(7), VoiceCommands.parseResult(sure))
        assertNull(VoiceCommands.parseResult(sure.replace("0.9,", "0.4,")))
        assertEquals("only the command's words need to be sure", VoiceCommand.PlayPlaylist(7),
            VoiceCommands.parseResult(sure.replace(""""conf":1.0,"word":"[unk]"""", """"conf":0.2,"word":"[unk]"""")))
        assertNull(VoiceCommands.parseResult(result(Triple("play", 1.0, 0.0 to 0.3), Triple("two", 1.0, 0.3 to 0.6), Triple("[unk]", 1.0, 0.7 to 1.0))))
        assertNull(VoiceCommands.parseResult("""{"text":""}"""))
        assertNull(VoiceCommands.parseResult("""{"text":"[unk]"}"""))
    }

    @Test fun aCommandMustFollowAPause() {
        // "don't stop": no pause between the lyric and "stop".
        assertNull(VoiceCommands.parseResult(result(Triple("[unk]", 1.0, 0.0 to 0.42), Triple("stop", 0.97, 0.45 to 0.8))))
        assertEquals(VoiceCommand.Stop, VoiceCommands.parseResult(result(Triple("[unk]", 1.0, 0.0 to 0.42), Triple("stop", 0.97, 0.9 to 1.2))))
        // "come back later" misheard as "come play two", a quarter of a second apart.
        assertNull(VoiceCommands.parseResult(result(Triple("come", 1.0, 0.42 to 0.78), Triple("play", 1.0, 1.02 to 1.29), Triple("two", 1.0, 1.29 to 1.5))))
        assertEquals(VoiceCommand.Stop, VoiceCommands.parseResult(result(Triple("stop", 0.97, 0.3 to 0.6))))
    }

    @Test fun radioFavouritesAreNumberedAndSyncLikePlaylists() {
        val old = RadioFavorites.fromList(listOf("bbc", "fip", "kexp"))
        val fixed = RadioFavorites.fixed(old, now = 10)
        assertEquals(listOf("bbc", "fip", "kexp"), RadioFavorites.list(fixed))
        assertEquals(mapOf("bbc" to 1, "fip" to 2, "kexp" to 3), fixed.mapValues { it.value.number })
        val without = RadioFavorites.toggled(fixed, "fip", now = 20)
        assertEquals(listOf("bbc", "kexp"), RadioFavorites.list(without))
        assertNull(RadioFavorites.number(without, "fip"))
        assertEquals(3, RadioFavorites.number(without, "kexp"))
        val again = RadioFavorites.toggled(without, "nts", now = 30)
        assertEquals(2, RadioFavorites.number(again, "nts"))
        val swapped = RadioFavorites.renumbered(again, "kexp", 1, now = 40)
        assertEquals(1, RadioFavorites.number(swapped, "kexp"))
        assertEquals(3, RadioFavorites.number(swapped, "bbc"))
        assertEquals("kexp", RadioFavorites.numbered(swapped, 1))
        assertEquals(3, RadioFavorites.highest(swapped))
    }
}
