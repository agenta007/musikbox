package app.musikbox

import app.musikbox.audio.Crossfade
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CrossfadeTest {
    @Test fun lengthFollowsTheSettingUpToAQuarterOfEitherSong() {
        assertEquals(6_000L, Crossfade.lengthMs(6, 240_000, 200_000))
        assertEquals(12_000L, Crossfade.lengthMs(30, 240_000, 200_000)) // capped at the maximum
        assertEquals(10_000L, Crossfade.lengthMs(12, 40_000, 200_000)) // short song ending
        assertEquals(5_000L, Crossfade.lengthMs(12, 200_000, 20_000)) // short song coming
        assertEquals(12_000L, Crossfade.lengthMs(12, 200_000, 0)) // next song's length unknown
    }

    @Test fun noFadeWhenOffOrTooShort() {
        assertNull(Crossfade.lengthMs(0, 240_000, 240_000))
        assertNull(Crossfade.lengthMs(6, 0, 240_000))
        assertNull(Crossfade.lengthMs(6, 3_000, 240_000))
    }

    @Test fun equalPowerCurve() {
        val start = Crossfade.gains(0.0)
        assertEquals(1.0, start.outgoing, 1e-9); assertEquals(0.0, start.incoming, 1e-9)
        val mid = Crossfade.gains(0.5)
        assertEquals(mid.outgoing, mid.incoming, 1e-9)
        // Power stays constant all the way through.
        for (t in listOf(0.1, 0.3, 0.5, 0.8)) Crossfade.gains(t).let { assertEquals(1.0, it.outgoing * it.outgoing + it.incoming * it.incoming, 1e-9) }
        val end = Crossfade.gains(1.5)
        assertEquals(0.0, end.outgoing, 1e-9); assertEquals(1.0, end.incoming, 1e-9)
    }

    @Test fun labels() {
        assertEquals("Off", Crossfade.label(0))
        assertEquals("1 second", Crossfade.label(1))
        assertEquals("8 seconds", Crossfade.label(8))
    }
}
