package app.musikbox.data

import java.util.Locale

/**
 * Saving a song as a file, whole or a part of it (a ringtone, an alarm). Both apps pick the part
 * with a two-handle slider; this holds the rules they share: the range, its labels and the name
 * the file gets.
 */
object SongExport {
    /** The shortest part worth saving. */
    const val MIN_MS = 1_000L

    /** Where the handles start: the whole song. */
    fun fullRange(durationMs: Long): LongRange = 0L..durationMs.coerceAtLeast(MIN_MS)

    /**
     * A range the slider allows: inside the song, at least [MIN_MS] long, snapped to tenths of a
     * second.
     */
    fun clamp(startMs: Long, endMs: Long, durationMs: Long): LongRange {
        val total = durationMs.coerceAtLeast(MIN_MS)
        fun snap(ms: Long) = (ms + 50) / 100 * 100
        var start = snap(startMs).coerceIn(0, total - MIN_MS)
        var end = snap(endMs).coerceIn(start + MIN_MS, total)
        if (end - start < MIN_MS) start = (end - MIN_MS).coerceAtLeast(0)
        return start..end
    }

    /** True when [range] is the whole song, so the original file can be saved as it is. */
    fun isWhole(range: LongRange, durationMs: Long): Boolean = range.first <= 0 && range.last >= durationMs - 100

    /** "1:05.3": a handle's position. */
    fun time(ms: Long): String {
        val tenths = ms.coerceAtLeast(0) / 100
        return String.format(Locale.ROOT, "%d:%02d.%d", tenths / 600, tenths / 10 % 60, tenths % 10)
    }

    /** "0:12.0 – 0:42.0 · 30.0 s". */
    fun label(range: LongRange): String =
        "${time(range.first)} – ${time(range.last)} · ${String.format(Locale.ROOT, "%.1f s", (range.last - range.first) / 1000.0)}"

    /**
     * "Artist - Title.flac", or "Artist - Title (0.12-0.42).m4a" for a part. Characters file
     * systems refuse are replaced, and the name is kept to a sensible length.
     */
    fun fileName(artist: String?, title: String, extension: String, range: LongRange? = null): String {
        val base = listOfNotNull(artist?.takeIf { it.isNotBlank() }, title.ifBlank { "Song" }).joinToString(" - ")
        val part = range?.let { r ->
            fun t(ms: Long) = (ms / 1000).let { s -> "${s / 60}.${String.format(Locale.ROOT, "%02d", s % 60)}" }
            " (${t(r.first)}-${t(r.last)})"
        }.orEmpty()
        val clean = (base.replace(Regex("[\\\\/:*?\"<>|\\p{Cntrl}]"), "_").trim().trimEnd('.').take(120) + part)
        val ext = extension.trimStart('.').lowercase().ifBlank { "mp3" }
        return "$clean.$ext"
    }

    /** The MIME type for a file [extension], for the file pickers and the media library. */
    fun mimeType(extension: String?): String = when (extension?.lowercase()?.trimStart('.')) {
        "mp3" -> "audio/mpeg"
        "flac" -> "audio/flac"
        "ogg", "oga" -> "audio/ogg"
        "opus" -> "audio/opus"
        "m4a", "mp4", "aac", "alac" -> "audio/mp4"
        "wav" -> "audio/wav"
        "wma" -> "audio/x-ms-wma"
        else -> "audio/*"
    }
}
