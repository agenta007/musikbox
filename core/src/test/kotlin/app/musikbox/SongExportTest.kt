package app.musikbox

import app.musikbox.data.SongExport
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SongExportTest {
    @Test fun rangeStaysInsideTheSongAndAtLeastASecond() {
        assertEquals(0L..180_000L, SongExport.fullRange(180_000))
        assertEquals(12_300L..42_000L, SongExport.clamp(12_340, 41_960, 180_000))
        assertEquals(0L..1_000L, SongExport.clamp(-500, 200, 180_000))          // too short: widened
        assertEquals(179_000L..180_000L, SongExport.clamp(179_900, 999_999, 180_000))
    }

    @Test fun wholeSongIsSavedAsItIs() {
        assertTrue(SongExport.isWhole(0L..180_000L, 180_000))
        assertTrue(SongExport.isWhole(0L..179_950L, 180_000))
        assertFalse(SongExport.isWhole(5_000L..180_000L, 180_000))
    }

    @Test fun labelsAndNames() {
        assertEquals("1:05.3", SongExport.time(65_300))
        assertEquals("0:12.0 – 0:42.0 · 30.0 s", SongExport.label(12_000L..42_000L))
        assertEquals("Бели Нощи - Mono.opus", SongExport.fileName("Бели Нощи", "Mono", "opus"))
        assertEquals("AC_DC - Back_In Black (0.12-1.42).m4a", SongExport.fileName("AC/DC", "Back:In Black", "m4a", 12_000L..102_000L))
        assertEquals("Title.mp3", SongExport.fileName(null, "Title", ""))
        assertEquals("audio/flac", SongExport.mimeType("FLAC"))
        assertEquals("audio/*", SongExport.mimeType(null))
    }
}
