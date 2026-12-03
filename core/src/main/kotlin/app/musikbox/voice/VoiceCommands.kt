package app.musikbox.voice

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/** What was said, as the player should take it. */
sealed interface VoiceCommand {
    /** "play 3": saved playlist number 3. */
    data class PlayPlaylist(val number: Int) : VoiceCommand
    /** "radio 2": favourite station number 2. */
    data class PlayRadio(val number: Int) : VoiceCommand
    /** "volume 40": 40%. */
    data class Volume(val percent: Int) : VoiceCommand
    /** "stop": pause. */
    data object Stop : VoiceCommand
    /** "start": carry on playing. */
    data object Start : VoiceCommand
    /** "loop": repeat the whole queue (again: off). */
    data object Loop : VoiceCommand
    /** "repeat": repeat this song (again: off). */
    data object Repeat : VoiceCommand
    /** "shuffle": shuffle on (again: off). */
    data object Shuffle : VoiceCommand
    /** "next": the next song, or the next station on the radio. */
    data object Next : VoiceCommand
    /** "back" or "previous": the song before (not back to the start of this one), or the station before. */
    data object Back : VoiceCommand
    /** "exit": stop listening, as the switch on Home does. */
    data object Exit : VoiceCommand
}

/**
 * The phrases the offline recogniser listens for, and how its answers become commands.
 * Each command must end what was said and start after a short pause, so "don't stop me now"
 * in a song or "we played three games" in a conversation doesn't trigger anything.
 */
object VoiceCommands {
    const val MAX_VOLUME = 100

    private val WORDS = mapOf("stop" to VoiceCommand.Stop, "start" to VoiceCommand.Start, "loop" to VoiceCommand.Loop,
        "repeat" to VoiceCommand.Repeat, "shuffle" to VoiceCommand.Shuffle, "exit" to VoiceCommand.Exit,
        "next" to VoiceCommand.Next, "back" to VoiceCommand.Back, "previous" to VoiceCommand.Back)

    /**
     * What the recogniser may hear: "play 1".."play [playlists]", "radio 1".."radio [stations]",
     * "volume 0".."volume 100", the single words, or "[unk]" for anything else.
     */
    fun grammar(playlists: Int, stations: Int = 0): String {
        val phrases = buildList {
            (1..playlists.coerceIn(1, PlaylistNumbers.MAX)).forEach { add("play ${words(it)}") }
            (1..stations.coerceIn(0, PlaylistNumbers.MAX)).forEach { add("radio ${words(it)}") }
            (0..MAX_VOLUME).forEach { add("volume ${words(it)}") }
            addAll(WORDS.keys)
            // Everyday words, so other speech is heard as what it is ("start the car", "don't stop me
            // now") rather than squeezed into a command or dropped.
            addAll(FILLER)
            add("[unk]")
        }
        return phrases.joinToString(",", "[", "]") { "\"$it\"" }
    }

    private data class Word(val text: String, val conf: Double, val start: Double?, val end: Double?)

    /**
     * The command in a final recogniser result (Vosk JSON with per-word confidence and timing), or
     * null when it isn't one, a word of it was a guess below [minConfidence], or it ran straight on
     * from other speech (less than [minPause] seconds after the word before).
     */
    fun parseResult(json: String, minConfidence: Double = 0.75, minPause: Double = 0.35): VoiceCommand? {
        val o = runCatching { Json.parseToJsonElement(json).jsonObject }.getOrNull() ?: return null
        val words = (o["result"] as? JsonArray)?.mapNotNull { w ->
            val obj = w as? JsonObject ?: return@mapNotNull null
            val text = obj["word"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
            Word(
                text, obj["conf"]?.jsonPrimitive?.doubleOrNull ?: 1.0,
                obj["start"]?.jsonPrimitive?.doubleOrNull, obj["end"]?.jsonPrimitive?.doubleOrNull,
            )
        } ?: return parse(o["text"]?.jsonPrimitive?.contentOrNull ?: return null)
        val i = commandStart(words.map { it.text }) ?: return null
        val command = words.drop(i)
        if (command.any { it.conf < minConfidence }) return null
        val before = words.getOrNull(i - 1)
        val gap = before?.end?.let { end -> command.first().start?.minus(end) }
        if (gap != null && gap < minPause) return null
        return toCommand(command.map { it.text })
    }

    /** "play twenty one" → PlayPlaylist(21); the command must be the last thing said. */
    fun parse(text: String): VoiceCommand? {
        val t = text.lowercase().split(' ').filter { it.isNotBlank() }
        val i = commandStart(t) ?: return null
        return toCommand(t.drop(i))
    }

    /** Where the last command starts: its first word, followed only by its number if it takes one. */
    private fun commandStart(t: List<String>): Int? {
        val i = t.indexOfLast { it in WORDS || it == "play" || it == "radio" || it == "volume" }
        return i.takeIf { it >= 0 }
    }

    private fun toCommand(t: List<String>): VoiceCommand? {
        val head = t.firstOrNull() ?: return null
        WORDS[head]?.let { return if (t.size == 1) it else null }
        val n = number(t.drop(1)) ?: return null
        return when (head) {
            "play" -> n.takeIf { it >= 1 }?.let { VoiceCommand.PlayPlaylist(it) }
            "radio" -> n.takeIf { it >= 1 }?.let { VoiceCommand.PlayRadio(it) }
            "volume" -> n.takeIf { it in 0..MAX_VOLUME }?.let { VoiceCommand.Volume(it) }
            else -> null
        }
    }

    fun words(n: Int): String = when {
        n == 100 -> "one hundred"
        n < 20 -> ONES[n]
        n % 10 == 0 -> TENS[n / 10]
        else -> "${TENS[n / 10]} ${ONES[n % 10]}"
    }

    private fun number(w: List<String>): Int? {
        if (w == listOf("one", "hundred")) return 100
        if (w.isEmpty() || w.size > 2) return null
        val first = ONES.indexOf(w[0]).takeIf { it >= 0 }
        if (w.size == 1) return first ?: TENS.indexOf(w[0]).takeIf { it >= 2 }?.times(10)
        val tens = TENS.indexOf(w[0]).takeIf { it >= 2 } ?: return null
        val ones = ONES.indexOf(w[1]).takeIf { it in 1..9 } ?: return null
        return tens * 10 + ones
    }

    /** Common English words (none of them a command word) for [grammar]. */
    private val FILLER by lazy {
        """
        a about after again all also always am an and any are around as ask at away back bad be because been before
        being best better big but by call came can car come could day did do does done don't down each even ever every
        feel find first for from get give go going gone good got great had has have he hear her here him his home how
        i i'm if in into is it it's just keep kind know last leave let let's life like listen little live long look
        love made make man many maybe me mean more most much music must my need never new next night no not nothing
        now of off oh okay old on once only or other our out over people please put really right said same say see
        she should show so some something song sound still such sure take talk tell than thank thanks that that's
        the their them then there these they thing think this those through time to today together tonight too turn
        two up us very wait want was way we well went were what when where which while who why will wish with without
        won't world would yeah yes yet you you're your always baby dance heart girl boy hey time high low louder quiet
        exist existing excellent except expect extra exciting excuse exercise exact exactly text sex six
        black pack
        """.trim().split(Regex("\\s+")).distinct().filter { it !in WORDS && it !in SOUNDS_LIKE_A_COMMAND }
    }

    /** Left out of [FILLER]: they sound like a command word or a number, and would win against it in noise. */
    private val SOUNDS_LIKE_A_COMMAND = setOf(
        "play", "radio", "volume", "heart", "i", "i'm", "look", "low", "to", "too", "two", "for", "then", "night", "high",
        "day", "say", "way", "they", "hey", "life", "live", "won't", "one", "once", "ten", "eight", "art", "top",
    )

    private val ONES = listOf(
        "zero", "one", "two", "three", "four", "five", "six", "seven", "eight", "nine", "ten",
        "eleven", "twelve", "thirteen", "fourteen", "fifteen", "sixteen", "seventeen", "eighteen", "nineteen",
    )
    private val TENS = listOf("", "", "twenty", "thirty", "forty", "fifty", "sixty", "seventy", "eighty", "ninety")
}
