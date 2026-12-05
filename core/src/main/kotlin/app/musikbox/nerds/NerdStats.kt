package app.musikbox.nerds

import app.musikbox.audio.EqSettings
import app.musikbox.data.remote.SongDto
import app.musikbox.radio.RadioStation
import java.util.Locale

/**
 * "Data for nerds": everything known about the audio that is playing, from the file on the
 * server to what reaches the speakers. Both apps fill in what their player reports and show
 * the same sections, in the same words.
 */
data class NerdRow(val label: String, val value: String)

data class NerdSection(val title: String, val rows: List<NerdRow>)

/** Where the bytes come from and how they travel. */
data class DeliveryInfo(
    val origin: Origin,
    /** The kbps the server transcodes to; 0 = the original file, untouched. */
    val transcodeKbps: Int = 0,
    /** How much of the song is in the stream cache on this device, 0..1; null when unknown. */
    val cachedFraction: Float? = null,
    /** Audio downloaded ahead of the playhead. */
    val bufferedAheadMs: Long? = null,
    /** The player's estimate of the connection's speed, bits/s. */
    val networkBps: Long? = null,
    /** The bitrate of the audio as it is being decoded right now, bits/s. */
    val liveBitrateBps: Long? = null,
    /** The server or station host (never the full URL, which carries the login token). */
    val host: String? = null,
) {
    enum class Origin { Downloaded, StreamCache, Server, Radio }
}

/** What the decoder makes of the stream. */
data class DecodeInfo(
    val codec: String? = null,
    val container: String? = null,
    val decoder: String? = null,
    val sampleRate: Int? = null,
    val channels: Int? = null,
    val sampleFormat: String? = null,
    val bitrateBps: Long? = null,
)

/** What leaves the app for the sound system. */
data class OutputInfo(
    /** The audio API, e.g. "AudioTrack" or mpv's "pipewire". */
    val backend: String? = null,
    val device: String? = null,
    val sampleRate: Int? = null,
    val channels: Int? = null,
    val sampleFormat: String? = null,
    val bufferMs: Long? = null,
    /** The rate the system mixer runs at; differing from [sampleRate] means it resamples. */
    val mixerSampleRate: Int? = null,
    val volumePercent: Int? = null,
    /** Processing applied before output, e.g. "Equalizer: Rock". Empty = none. */
    val effects: List<String> = emptyList(),
    /** Times the output ran dry since the song started (a glitch or gap each time). */
    val underruns: Int? = null,
    /** Extra lines particular to one platform, e.g. the audio session id. */
    val extra: List<NerdRow> = emptyList(),
)

/** The sections to show; a section or row with nothing known is left out. */
fun nerdSections(
    file: SongDto?,
    station: RadioStation?,
    delivery: DeliveryInfo?,
    decode: DecodeInfo?,
    output: OutputInfo?,
    /** The whole album's size on the server, once looked up. */
    albumSize: app.musikbox.data.SizeTotal? = null,
): List<NerdSection> = listOfNotNull(
    file?.let { fileSection(it, albumSize) },
    station?.let(::stationSection),
    delivery?.let(::deliverySection),
    decode?.let(::decodeSection),
    output?.let { outputSection(it, decode?.sampleRate) },
).filter { it.rows.isNotEmpty() }

/** Every section as plain text, for the clipboard. */
fun List<NerdSection>.toText(): String = joinToString("\n\n") { s ->
    s.title + "\n" + s.rows.joinToString("\n") { "  ${it.label}: ${it.value}" }
}

private class Rows {
    val list = mutableListOf<NerdRow>()
    operator fun String.minus(value: String?) { if (!value.isNullOrBlank()) list += NerdRow(this, value) }
}

private fun section(title: String, build: Rows.() -> Unit) = NerdSection(title, Rows().apply(build).list)

private fun fileSection(s: SongDto, albumSize: app.musikbox.data.SizeTotal?) = section("File on the server") {
    "Format" - listOfNotNull(s.suffix?.uppercase(Locale.ROOT), s.contentType?.let { "($it)" }).joinToString(" ").ifBlank { null }
    "Sample rate" - NerdFormat.sampleRate(s.samplingRate)
    "Bit depth" - s.bitDepth?.takeIf { it > 0 }?.let { "$it-bit" }
    "Channels" - NerdFormat.channels(s.channelCount)
    "Bitrate" - s.bitRate?.takeIf { it > 0 }?.let { NerdFormat.kbps(it * 1000L) }
    "Size" - NerdFormat.bytes(s.size)
    "Album size" - albumSize?.label
    "Length" - s.duration.takeIf { it > 0 }?.let { NerdFormat.duration(it * 1000L) }
    s.replayGain?.let { g ->
        "Track gain" - NerdFormat.gain(g.trackGain, g.trackPeak)
        "Album gain" - NerdFormat.gain(g.albumGain, g.albumPeak)
    }
    "BPM" - s.bpm?.takeIf { it > 0 }?.toString()
    "Path" - s.path
    "Song ID" - s.id
}

private fun stationSection(st: RadioStation) = section("Station") {
    "Name" - st.name
    "Listed as" - st.quality.ifBlank { null }
    "Stream type" - if (st.hls) "HLS playlist (.m3u8)" else "Icecast / Shoutcast"
    "Station ID" - st.id
}

private fun deliverySection(d: DeliveryInfo) = section("Stream") {
    "Source" - when (d.origin) {
        DeliveryInfo.Origin.Downloaded -> "Downloaded to this device"
        DeliveryInfo.Origin.StreamCache -> "Stream cache on this device"
        DeliveryInfo.Origin.Server -> "Streamed from the server"
        DeliveryInfo.Origin.Radio -> "Live from the station"
    }
    if (d.origin != DeliveryInfo.Origin.Radio) {
        "Quality" - if (d.transcodeKbps > 0) "Transcoded by the server to MP3, ${d.transcodeKbps} kbps" else "Original file, untouched"
    }
    "Host" - d.host
    "Cached here" - d.cachedFraction?.let { NerdFormat.percent(it) }
    "Buffered ahead" - d.bufferedAheadMs?.let { NerdFormat.seconds(it) }
    "Connection" - d.networkBps?.takeIf { it > 0 }?.let { NerdFormat.speed(it) }
    "Live bitrate" - d.liveBitrateBps?.takeIf { it > 0 }?.let { NerdFormat.kbps(it) }
}

private fun decodeSection(d: DecodeInfo) = section("Decoding") {
    "Codec" - d.codec
    "Container" - d.container
    "Decoder" - d.decoder
    "Sample rate" - NerdFormat.sampleRate(d.sampleRate)
    "Channels" - NerdFormat.channels(d.channels)
    "Decoded to" - d.sampleFormat
    "Bitrate" - d.bitrateBps?.takeIf { it > 0 }?.let { NerdFormat.kbps(it) }
}

private fun outputSection(o: OutputInfo, decodedRate: Int?) = section("Output") {
    "Audio system" - o.backend
    "Device" - o.device
    "Sample rate" - NerdFormat.sampleRate(o.sampleRate)?.let { out ->
        val from = decodedRate?.takeIf { it > 0 && o.sampleRate != null && it != o.sampleRate }
        if (from != null) "$out (resampled from ${NerdFormat.sampleRate(from)})" else out
    }
    "Mixer rate" - NerdFormat.sampleRate(o.mixerSampleRate)
    "Channels" - NerdFormat.channels(o.channels)
    "Sample format" - o.sampleFormat
    "Buffer" - o.bufferMs?.takeIf { it > 0 }?.let { "$it ms" }
    "Volume" - o.volumePercent?.let { "$it%" }
    "Effects" - (o.effects.joinToString(", ").ifBlank { "None" })
    "Underruns" - o.underruns?.toString()
    o.extra.forEach { it.label - it.value }
}

/** How "Data for nerds" writes numbers: the same in both apps and any language. */
object NerdFormat {
    /** "44.1 kHz", "48 kHz", "88.2 kHz". */
    fun sampleRate(hz: Int?): String? {
        if (hz == null || hz <= 0) return null
        return if (hz % 1000 == 0) "${hz / 1000} kHz" else String.format(Locale.ROOT, "%.1f kHz", hz / 1000.0)
    }

    fun channels(n: Int?): String? = when {
        n == null || n <= 0 -> null
        n == 1 -> "Mono"
        n == 2 -> "Stereo"
        n == 6 -> "5.1 (6 channels)"
        n == 8 -> "7.1 (8 channels)"
        else -> "$n channels"
    }

    fun kbps(bitsPerSecond: Long): String = String.format(Locale.ROOT, "%,d kbps", (bitsPerSecond + 500) / 1000)

    fun speed(bitsPerSecond: Long): String =
        if (bitsPerSecond >= 1_000_000) String.format(Locale.ROOT, "%.1f Mbit/s", bitsPerSecond / 1e6)
        else String.format(Locale.ROOT, "%d kbit/s", bitsPerSecond / 1000)

    fun bytes(n: Long?): String? = when {
        n == null || n <= 0 -> null
        n >= 1L shl 30 -> String.format(Locale.ROOT, "%.2f GB", n / (1L shl 30).toDouble())
        n >= 1L shl 20 -> String.format(Locale.ROOT, "%.1f MB", n / (1L shl 20).toDouble())
        else -> String.format(Locale.ROOT, "%.0f KB", n / 1024.0)
    }

    fun duration(ms: Long): String {
        val s = ms / 1000
        return if (s >= 3600) String.format(Locale.ROOT, "%d:%02d:%02d", s / 3600, s / 60 % 60, s % 60)
        else String.format(Locale.ROOT, "%d:%02d", s / 60, s % 60)
    }

    fun seconds(ms: Long): String = String.format(Locale.ROOT, "%.1f s", ms.coerceAtLeast(0) / 1000.0)

    fun percent(f: Float): String = "${(f.coerceIn(0f, 1f) * 100).toInt()}%"

    /** "−6.20 dB, peak 0.988"; null when the file has no ReplayGain tag. */
    fun gain(db: Double?, peak: Double?): String? {
        if (db == null && peak == null) return null
        val g = db?.let { String.format(Locale.ROOT, "%+.2f dB", it).replace('-', '−') }
        val p = peak?.takeIf { it > 0 }?.let { String.format(Locale.ROOT, "peak %.3f", it) }
        return listOfNotNull(g, p).joinToString(", ").ifBlank { null }
    }

    /** The equalizer as an effect: "Equalizer: Rock, preamp −3.0 dB"; nothing while it doesn't change the sound. */
    fun equalizer(eq: EqSettings): List<String> {
        if (!eq.active) return emptyList()
        val pre = eq.preampDb.takeIf { it < 0f }?.let { String.format(Locale.ROOT, ", preamp %.1f dB", it).replace('-', '−') }.orEmpty()
        return listOf("Equalizer: ${eq.preset}$pre")
    }

    /** An mpv sample format ("s16", "floatp") in words. */
    fun mpvSampleFormat(f: String?): String? {
        if (f.isNullOrBlank()) return null
        val planar = f.length > 1 && f.endsWith('p') && f != "p"
        val base = if (planar) f.dropLast(1) else f
        val words = when (base) {
            "u8" -> "8-bit integer"
            "s16" -> "16-bit integer"
            "s24" -> "24-bit integer"
            "s32" -> "32-bit integer"
            "s64" -> "64-bit integer"
            "float" -> "32-bit float"
            "double" -> "64-bit float"
            else -> return f
        }
        return if (planar) "$words, planar" else words
    }
}
