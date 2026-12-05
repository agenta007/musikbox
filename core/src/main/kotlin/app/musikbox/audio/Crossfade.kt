package app.musikbox.audio

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * Crossfade: the next song starts while the one ending fades out. Both apps play the two songs
 * on two players and turn one down as the other comes up; this says when and how loud.
 */
object Crossfade {
    /** The setting goes from 0 (off) to this many seconds. */
    const val MAX_SECONDS = 12

    /** Shorter than this, a fade isn't worth starting (the songs simply follow each other). */
    private const val MIN_MS = 1_000L

    /**
     * How long the fade from a song of [outgoingMs] into one of [incomingMs] lasts with the
     * setting at [seconds]: at most a quarter of either song, so short songs aren't swallowed.
     * Null: no fade (off, or the songs are too short or their lengths unknown).
     */
    fun lengthMs(seconds: Int, outgoingMs: Long, incomingMs: Long): Long? {
        if (seconds <= 0 || outgoingMs <= 0) return null
        var ms = seconds.coerceAtMost(MAX_SECONDS) * 1000L
        ms = minOf(ms, outgoingMs / 4)
        if (incomingMs > 0) ms = minOf(ms, incomingMs / 4)
        return ms.takeIf { it >= MIN_MS }
    }

    /**
     * The two volumes [t] (0..1) of the way through: equal power, so the sum sounds as loud as
     * either song alone instead of dipping in the middle.
     */
    fun gains(t: Double): Gains {
        val x = t.coerceIn(0.0, 1.0) * PI / 2
        return Gains(outgoing = cos(x), incoming = sin(x))
    }

    data class Gains(val outgoing: Double, val incoming: Double)

    /** "Off", "1 second", "6 seconds": the setting as shown. */
    fun label(seconds: Int): String = when {
        seconds <= 0 -> "Off"
        seconds == 1 -> "1 second"
        else -> "$seconds seconds"
    }
}
