package app.musikbox.voice

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * "Play three": the phrases the offline recogniser listens for, and how its answers become a
 * playlist number. Only "play" followed by a number counts, and it must end what was said.
 */
object VoiceCommands {
    /** What the recogniser may hear: "play 1".."play [max]", or "[unk]" for anything else. */
    fun grammar(max: Int): String {
        val top = max.coerceIn(1, PlaylistNumbers.MAX)
        return ((1..top).map { "play ${words(it)}" } + "[unk]").joinToString(",", "[", "]") { "\"$it\"" }
    }

    /**
     * The number in a final recogniser result (Vosk JSON with per-word confidence), or null
     * when it isn't a command or "play" or the number was a guess below [minConfidence].
     */
    fun parseResult(json: String, minConfidence: Double = 0.75): Int? {
        val o = runCatching { Json.parseToJsonElement(json).jsonObject }.getOrNull() ?: return null
        val words = (o["result"] as? JsonArray)?.mapNotNull { w ->
            val obj = w as? JsonObject ?: return@mapNotNull null
            val word = obj["word"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
            word to (obj["conf"]?.jsonPrimitive?.doubleOrNull ?: 1.0)
        }
        if (words == null) return parse(o["text"]?.jsonPrimitive?.contentOrNull ?: return null)
        val i = words.indexOfLast { it.first == "play" }
        if (i < 0) return null
        val command = words.drop(i)
        if (command.any { it.second < minConfidence }) return null
        return number(command.drop(1).map { it.first })
    }

    /** "play twenty one" → 21; "play" must be followed by the number and nothing else. */
    fun parse(text: String): Int? {
        val t = text.lowercase().split(' ').filter { it.isNotBlank() }
        val i = t.lastIndexOf("play")
        if (i < 0) return null
        return number(t.drop(i + 1))
    }

    fun words(n: Int): String = when {
        n < 20 -> ONES[n]
        n % 10 == 0 -> TENS[n / 10]
        else -> "${TENS[n / 10]} ${ONES[n % 10]}"
    }

    private fun number(w: List<String>): Int? {
        if (w.isEmpty() || w.size > 2) return null
        val first = ONES.indexOf(w[0]).takeIf { it > 0 }
        if (w.size == 1) return first ?: TENS.indexOf(w[0]).takeIf { it >= 2 }?.times(10)
        val tens = TENS.indexOf(w[0]).takeIf { it >= 2 } ?: return null
        val ones = ONES.indexOf(w[1]).takeIf { it in 1..9 } ?: return null
        return tens * 10 + ones
    }

    private val ONES = listOf(
        "zero", "one", "two", "three", "four", "five", "six", "seven", "eight", "nine", "ten",
        "eleven", "twelve", "thirteen", "fourteen", "fifteen", "sixteen", "seventeen", "eighteen", "nineteen",
    )
    private val TENS = listOf("", "", "twenty", "thirty", "forty", "fifty", "sixty", "seventy", "eighty", "ninety")
}
