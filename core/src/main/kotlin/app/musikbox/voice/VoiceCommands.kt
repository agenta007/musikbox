package app.musikbox.voice

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * "Hey musikbox, play three": the phrases the offline recogniser listens for, and how its
 * answers become a playlist number. The recogniser only knows English dictionary words, so
 * the app's name is spelled "music box" — which is how it's said anyway.
 */
object VoiceCommands {
    const val WAKE = "hey music box"

    /** What the recogniser may hear: every command for 1..[max], or "[unk]" for anything else. */
    fun grammar(max: Int): String {
        val top = max.coerceIn(1, PlaylistNumbers.MAX)
        val phrases = (1..top).flatMap { n -> val w = words(n); listOf("$WAKE play $w", "music box play $w") }
        return (phrases + "[unk]").joinToString(",", "[", "]") { "\"$it\"" }
    }

    /**
     * The number in a final recogniser result (Vosk JSON with per-word confidence), or null
     * when it isn't a command or any word was a guess below [minConfidence].
     */
    fun parseResult(json: String, minConfidence: Double = 0.75): Int? {
        val o = runCatching { Json.parseToJsonElement(json).jsonObject }.getOrNull() ?: return null
        val text = o["text"]?.jsonPrimitive?.contentOrNull ?: return null
        val n = parse(text) ?: return null
        val confs = (o["result"] as? JsonArray)?.mapNotNull {
            (it as? JsonObject)?.get("conf")?.jsonPrimitive?.doubleOrNull
        }.orEmpty()
        return n.takeIf { confs.all { c -> c >= minConfidence } }
    }

    /** "hey music box play twenty one" → 21. */
    fun parse(text: String): Int? {
        val t = text.lowercase().split(' ').filter { it.isNotBlank() }
        val i = t.windowed(3).indexOfFirst { it == listOf("music", "box", "play") }
        if (i < 0) return null
        return number(t.drop(i + 3))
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
