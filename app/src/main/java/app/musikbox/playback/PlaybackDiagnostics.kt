package app.musikbox.playback

import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.os.Build
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DecoderReuseEvaluation
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.audio.AudioSink
import app.musikbox.nerds.DecodeInfo
import app.musikbox.nerds.NerdRow
import app.musikbox.nerds.OutputInfo
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update

/**
 * What ExoPlayer reports about the audio, for "Data for nerds". The player lives in
 * [PlaybackService], in this process, so the screen reads it here rather than through the
 * media session (which carries none of it).
 */
@OptIn(UnstableApi::class)
class PlaybackDiagnostics(private val context: Context) : AnalyticsListener {
    data class State(
        val input: Format? = null,
        val decoder: String? = null,
        /** The PCM coming out of the decoder, as the equalizer receives it. */
        val decoded: AudioProcessor.AudioFormat? = null,
        val track: AudioSink.AudioTrackConfig? = null,
        val underruns: Int = 0,
        val networkBps: Long? = null,
        val audioSessionId: Int? = null,
    )

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state

    /** Called from the audio chain whenever its input format is set up. */
    fun onDecodedFormat(format: AudioProcessor.AudioFormat) = _state.update { it.copy(decoded = format) }

    override fun onAudioInputFormatChanged(eventTime: AnalyticsListener.EventTime, format: Format, decoderReuseEvaluation: DecoderReuseEvaluation?) =
        _state.update { it.copy(input = format, underruns = 0) }

    override fun onAudioDecoderInitialized(eventTime: AnalyticsListener.EventTime, decoderName: String, initializedTimestampMs: Long, initializationDurationMs: Long) =
        _state.update { it.copy(decoder = decoderName) }

    override fun onAudioTrackInitialized(eventTime: AnalyticsListener.EventTime, audioTrackConfig: AudioSink.AudioTrackConfig) =
        _state.update { it.copy(track = audioTrackConfig) }

    override fun onAudioUnderrun(eventTime: AnalyticsListener.EventTime, bufferSize: Int, bufferSizeMs: Long, elapsedSinceLastFeedMs: Long) =
        _state.update { it.copy(underruns = it.underruns + 1) }

    override fun onBandwidthEstimate(eventTime: AnalyticsListener.EventTime, totalLoadTimeMs: Int, totalBytesLoaded: Long, bitrateEstimate: Long) =
        _state.update { it.copy(networkBps = bitrateEstimate) }

    override fun onAudioSessionIdChanged(eventTime: AnalyticsListener.EventTime, audioSessionId: Int) =
        _state.update { it.copy(audioSessionId = audioSessionId) }

    fun decodeInfo(s: State = state.value): DecodeInfo {
        val f = s.input
        return DecodeInfo(
            codec = f?.let { codecName(it) },
            container = f?.containerMimeType?.let(::mimeName),
            decoder = s.decoder,
            sampleRate = s.decoded?.sampleRate ?: f?.sampleRate?.takeIf { it != Format.NO_VALUE },
            channels = s.decoded?.channelCount ?: f?.channelCount?.takeIf { it != Format.NO_VALUE },
            sampleFormat = s.decoded?.encoding?.let(::encodingName),
            bitrateBps = f?.let { listOf(it.averageBitrate, it.bitrate, it.peakBitrate).firstOrNull { b -> b != Format.NO_VALUE && b > 0 }?.toLong() },
        )
    }

    fun outputInfo(s: State = state.value, effects: List<String>, volumePercent: Int?): OutputInfo {
        val t = s.track
        val audio = context.getSystemService(AudioManager::class.java)
        val mode = when {
            t == null -> null
            t.offload -> "AudioTrack, offloaded to the audio chip"
            t.tunneling -> "AudioTrack, tunneled"
            else -> "AudioTrack"
        }
        val bytesPerFrame = t?.let { bytesPerSample(it.encoding) * Integer.bitCount(it.channelConfig) }
        return OutputInfo(
            backend = mode,
            device = audio?.let(::outputDevice),
            sampleRate = t?.sampleRate,
            channels = t?.channelConfig?.let(Integer::bitCount)?.takeIf { it > 0 },
            sampleFormat = t?.encoding?.let(::encodingName),
            bufferMs = if (t != null && bytesPerFrame != null && bytesPerFrame > 0 && t.sampleRate > 0)
                t.bufferSize.toLong() / bytesPerFrame * 1000 / t.sampleRate else null,
            mixerSampleRate = audio?.getProperty(AudioManager.PROPERTY_OUTPUT_SAMPLE_RATE)?.toIntOrNull(),
            volumePercent = volumePercent,
            effects = effects,
            underruns = s.underruns.takeIf { t != null },
            extra = listOfNotNull(
                s.audioSessionId?.takeIf { it != C.AUDIO_SESSION_ID_UNSET }?.let { NerdRow("Audio session", it.toString()) },
                audio?.getProperty(AudioManager.PROPERTY_OUTPUT_FRAMES_PER_BUFFER)?.let { NerdRow("Mixer buffer", "$it frames") },
            ),
        )
    }

    /** Where Android sends media right now: what's plugged in or paired wins over the speaker. */
    private fun outputDevice(audio: AudioManager): String? {
        val devices = if (Build.VERSION.SDK_INT >= 33) {
            val attrs = android.media.AudioAttributes.Builder()
                .setUsage(android.media.AudioAttributes.USAGE_MEDIA)
                .setContentType(android.media.AudioAttributes.CONTENT_TYPE_MUSIC)
                .build()
            audio.getAudioDevicesForAttributes(attrs).mapNotNull { a ->
                audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS).firstOrNull { it.type == a.type && it.address == a.address }
            }.ifEmpty { null }
        } else null
        val outputs = devices ?: audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS).sortedBy { priority(it.type) }
        val d = outputs.firstOrNull { priority(it.type) < Int.MAX_VALUE } ?: return null
        val kind = typeName(d.type)
        val name = d.productName?.toString()?.takeIf { it.isNotBlank() && it != Build.MODEL }
        val rates = d.sampleRates.takeIf { it.isNotEmpty() }?.let { r -> " (supports ${r.min() / 1000}–${r.max() / 1000} kHz)" }.orEmpty()
        return (if (name != null) "$kind: $name" else kind) + rates
    }

    private fun priority(type: Int): Int = when (type) {
        AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, 26 /* BLE headset */, 27 /* BLE speaker */ -> 0
        AudioDeviceInfo.TYPE_USB_HEADSET, AudioDeviceInfo.TYPE_USB_DEVICE, AudioDeviceInfo.TYPE_USB_ACCESSORY -> 1
        AudioDeviceInfo.TYPE_WIRED_HEADPHONES, AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_LINE_ANALOG -> 2
        AudioDeviceInfo.TYPE_HDMI, AudioDeviceInfo.TYPE_LINE_DIGITAL -> 3
        AudioDeviceInfo.TYPE_BUILTIN_SPEAKER -> 4
        else -> Int.MAX_VALUE
    }

    private fun typeName(type: Int): String = when (type) {
        AudioDeviceInfo.TYPE_BLUETOOTH_A2DP -> "Bluetooth"
        26, 27 -> "Bluetooth LE Audio"
        AudioDeviceInfo.TYPE_USB_HEADSET, AudioDeviceInfo.TYPE_USB_DEVICE, AudioDeviceInfo.TYPE_USB_ACCESSORY -> "USB"
        AudioDeviceInfo.TYPE_WIRED_HEADPHONES -> "Wired headphones"
        AudioDeviceInfo.TYPE_WIRED_HEADSET -> "Wired headset"
        AudioDeviceInfo.TYPE_LINE_ANALOG -> "Line out"
        AudioDeviceInfo.TYPE_HDMI -> "HDMI"
        AudioDeviceInfo.TYPE_LINE_DIGITAL -> "Digital out"
        AudioDeviceInfo.TYPE_BUILTIN_SPEAKER -> "Phone speaker"
        else -> "Device type $type"
    }

    companion object {
        fun codecName(f: Format): String? {
            val mime = f.sampleMimeType ?: return null
            val name = mimeName(mime)
            return if (f.codecs != null && f.codecs != mime) "$name (${f.codecs})" else name
        }

        fun mimeName(mime: String): String = when (mime) {
            MimeTypes.AUDIO_FLAC -> "FLAC"
            MimeTypes.AUDIO_MPEG -> "MP3"
            MimeTypes.AUDIO_AAC -> "AAC"
            MimeTypes.AUDIO_OPUS -> "Opus"
            MimeTypes.AUDIO_VORBIS -> "Vorbis"
            MimeTypes.AUDIO_ALAC -> "ALAC"
            MimeTypes.AUDIO_RAW -> "PCM"
            MimeTypes.AUDIO_WAV -> "WAV"
            MimeTypes.AUDIO_AC3 -> "Dolby Digital"
            MimeTypes.AUDIO_E_AC3 -> "Dolby Digital Plus"
            MimeTypes.AUDIO_OGG -> "Ogg"
            MimeTypes.AUDIO_MP4 -> "MP4"
            MimeTypes.APPLICATION_M3U8 -> "HLS"
            MimeTypes.AUDIO_MATROSKA -> "Matroska"
            else -> mime
        }

        fun encodingName(encoding: Int): String = when (encoding) {
            C.ENCODING_PCM_8BIT -> "8-bit integer"
            C.ENCODING_PCM_16BIT, C.ENCODING_PCM_16BIT_BIG_ENDIAN -> "16-bit integer"
            C.ENCODING_PCM_24BIT, C.ENCODING_PCM_24BIT_BIG_ENDIAN -> "24-bit integer"
            C.ENCODING_PCM_32BIT, C.ENCODING_PCM_32BIT_BIG_ENDIAN -> "32-bit integer"
            C.ENCODING_PCM_FLOAT -> "32-bit float"
            AudioFormat.ENCODING_AC3 -> "Dolby Digital (passthrough)"
            AudioFormat.ENCODING_E_AC3 -> "Dolby Digital Plus (passthrough)"
            AudioFormat.ENCODING_MP3 -> "MP3 (offloaded)"
            else -> "Encoding $encoding"
        }

        private fun bytesPerSample(encoding: Int): Int = when (encoding) {
            C.ENCODING_PCM_8BIT -> 1
            C.ENCODING_PCM_16BIT, C.ENCODING_PCM_16BIT_BIG_ENDIAN -> 2
            C.ENCODING_PCM_24BIT, C.ENCODING_PCM_24BIT_BIG_ENDIAN -> 3
            C.ENCODING_PCM_32BIT, C.ENCODING_PCM_32BIT_BIG_ENDIAN, C.ENCODING_PCM_FLOAT -> 4
            else -> 0
        }
    }
}
