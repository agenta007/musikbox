package app.musikbox

import app.musikbox.data.remote.ReplayGainDto
import app.musikbox.data.remote.SongDto
import app.musikbox.nerds.DecodeInfo
import app.musikbox.nerds.DeliveryInfo
import app.musikbox.nerds.NerdFormat
import app.musikbox.nerds.OutputInfo
import app.musikbox.nerds.nerdSections
import app.musikbox.nerds.toText
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NerdStatsTest {
    @Test fun numbers() {
        assertEquals("44.1 kHz", NerdFormat.sampleRate(44_100))
        assertEquals("48 kHz", NerdFormat.sampleRate(48_000))
        assertEquals("88.2 kHz", NerdFormat.sampleRate(88_200))
        assertNull(NerdFormat.sampleRate(0))
        assertEquals("Mono", NerdFormat.channels(1))
        assertEquals("5.1 (6 channels)", NerdFormat.channels(6))
        assertEquals("1,411 kbps", NerdFormat.kbps(1_411_200))
        assertEquals("19.6 MB", NerdFormat.bytes(20_564_240))
        assertEquals("4:05", NerdFormat.duration(245_000))
        assertEquals("1:02:03", NerdFormat.duration(3_723_000))
        assertEquals("−6.20 dB, peak 0.988", NerdFormat.gain(-6.2, 0.988))
        assertEquals("+1.50 dB", NerdFormat.gain(1.5, null))
        assertNull(NerdFormat.gain(null, null))
        assertEquals("16-bit integer", NerdFormat.mpvSampleFormat("s16"))
        assertEquals("32-bit float, planar", NerdFormat.mpvSampleFormat("floatp"))
        assertEquals("weird", NerdFormat.mpvSampleFormat("weird"))
    }

    @Test fun readsNavidromeSongDetails() {
        val json = Json { ignoreUnknownKeys = true }
        val s = json.decodeFromString<SongDto>(
            """{"id":"6BG","title":"With ReplayGain","suffix":"mp3","contentType":"audio/mpeg","bitRate":320,"size":2402499,
              "duration":60,"path":"The Fold/With ReplayGain.mp3","bpm":0,"isrc":[],"channelCount":2,"samplingRate":44100,"bitDepth":0,
              "replayGain":{"trackGain":-6.2,"albumGain":-5.8,"trackPeak":0.988,"albumPeak":0.991}}""",
        )
        assertEquals(44_100, s.samplingRate)
        assertEquals(ReplayGainDto(-6.2, -5.8, 0.988, 0.991), s.replayGain)
        val file = nerdSections(s, null, null, null, null).single()
        val rows = file.rows.associate { it.label to it.value }
        assertEquals("MP3 (audio/mpeg)", rows["Format"])
        assertEquals("320 kbps", rows["Bitrate"])
        assertEquals("−5.80 dB, peak 0.991", rows["Album gain"])
        assertFalse("bit depth 0 means unknown", "Bit depth" in rows)
        assertFalse("bpm 0 means unknown", "BPM" in rows)
    }

    @Test fun showsResamplingAndLeavesOutTheUnknown() {
        val sections = nerdSections(
            file = null, station = null,
            delivery = DeliveryInfo(DeliveryInfo.Origin.Server, transcodeKbps = 192, bufferedAheadMs = 12_340, networkBps = 24_500_000),
            decode = DecodeInfo(codec = "FLAC", sampleRate = 44_100, channels = 2),
            output = OutputInfo(backend = "AudioTrack", sampleRate = 48_000, effects = listOf("Equalizer: Rock")),
        )
        assertEquals(listOf("Stream", "Decoding", "Output"), sections.map { it.title })
        val text = sections.toText()
        assertTrue(text, "Quality: Transcoded by the server to MP3, 192 kbps" in text)
        assertTrue(text, "Buffered ahead: 12.3 s" in text)
        assertTrue(text, "Connection: 24.5 Mbit/s" in text)
        assertTrue(text, "Sample rate: 48 kHz (resampled from 44.1 kHz)" in text)
        assertTrue(text, "Effects: Equalizer: Rock" in text)
        assertFalse(text, "Container" in text)
        assertFalse(text, "Underruns" in text)
    }

    @Test fun sameRateIsNotResampled() {
        val out = nerdSections(null, null, null, DecodeInfo(sampleRate = 48_000), OutputInfo(sampleRate = 48_000)).last()
        assertEquals("48 kHz", out.rows.first { it.label == "Sample rate" }.value)
        assertEquals("None", out.rows.first { it.label == "Effects" }.value)
    }
}
