package app.musikbox.playback

import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.audio.TeeAudioProcessor
import androidx.media3.exoplayer.source.ShuffleOrder
import androidx.media3.session.MediaSession
import app.musikbox.audio.Crossfade
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.nio.ByteBuffer

/**
 * Crossfade with two ExoPlayers. Near the end of a song the other player takes the queue at the
 * next song, silent, and becomes the session's player (notification, lock screen, the app's own
 * controls); the old one plays the last seconds of its song on its own while one turns down and
 * the other up, then stops and waits for the next fade. Each song plays from start to end on one
 * player, so nothing is cut or repeated at the handover.
 */
@OptIn(UnstableApi::class)
class Crossfader(
    private val session: MediaSession,
    private var spare: ExoPlayer,
    private val audioAttributes: AudioAttributes,
    /** The setting, in seconds; 0 = off. */
    private val seconds: () -> Int,
    /** True when the song must end as it is (the sleep timer stops after it). */
    private val mustEnd: () -> Boolean,
    /** Called with (old, new) when the session's player changes. */
    private val onSwap: (ExoPlayer, ExoPlayer) -> Unit,
    private val scope: CoroutineScope,
) {
    private var fade: Job? = null
    private var fadingOut: ExoPlayer? = null

    val active: ExoPlayer get() = session.player as ExoPlayer

    /** Watches the playing song and starts fades; runs until [scope] ends. */
    fun start() = scope.launch {
        while (isActive) {
            tick()
            delay(200)
        }
    }

    private fun tick() {
        val s = seconds()
        if (s <= 0 || fade != null) return
        val p = active
        if (!p.isPlaying || p.repeatMode == Player.REPEAT_MODE_ONE || !p.hasNextMediaItem() || mustEnd()) return
        if (isRadioId(p.currentMediaItem?.mediaId)) return
        val duration = p.duration.takeIf { it != C.TIME_UNSET && it > 0 } ?: return
        val next = p.getMediaItemAt(p.nextMediaItemIndex)
        if (isRadioId(next.mediaId)) return
        val length = Crossfade.lengthMs(s, duration, next.mediaMetadata.durationMs ?: 0L) ?: return
        val left = duration - p.currentPosition
        if (left > length || left < 300) return
        crossfade(p, left)
    }

    private fun crossfade(out: ExoPlayer, leftMs: Long) {
        val inc = spare
        val nextIndex = out.nextMediaItemIndex
        val items: List<MediaItem> = (0 until out.mediaItemCount).map(out::getMediaItemAt)
        inc.setMediaItems(items, nextIndex, 0L)
        inc.repeatMode = out.repeatMode
        inc.shuffleModeEnabled = out.shuffleModeEnabled
        if (out.shuffleModeEnabled) inc.setShuffleOrder(ShuffleOrder.DefaultShuffleOrder(playOrder(out), System.nanoTime()))
        inc.volume = 0f
        inc.playWhenReady = true
        inc.prepare()

        // The old player finishes this one song only: no moving on to the next by itself.
        val current = out.currentMediaItemIndex
        if (current < out.mediaItemCount - 1) out.removeMediaItems(current + 1, out.mediaItemCount)
        if (current > 0) out.removeMediaItems(0, current)
        out.repeatMode = Player.REPEAT_MODE_OFF

        // Audio focus goes with the session: the old player lets go first, or taking it would pause it.
        out.setAudioAttributes(audioAttributes, false)
        inc.setAudioAttributes(audioAttributes, true)
        session.player = inc
        onSwap(out, inc)
        spare = out
        fadingOut = out

        val endsAt = System.currentTimeMillis() + leftMs
        val pausedMidFade = object : Player.Listener {
            override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                if (!playWhenReady) cancel()
            }
        }
        inc.addListener(pausedMidFade)
        fade = scope.launch {
            try {
                // A streamed song can take a moment to start; the old one plays on meanwhile.
                withTimeoutOrNull(3_000) { while (!inc.isPlaying) delay(20) }
                val from = System.currentTimeMillis()
                val length = (endsAt - from).coerceAtLeast(500)
                while (true) {
                    val t = (System.currentTimeMillis() - from).toDouble() / length
                    val g = Crossfade.gains(t)
                    out.volume = g.outgoing.toFloat()
                    inc.volume = g.incoming.toFloat()
                    if (t >= 1) break
                    delay(40)
                }
                // Let the old song reach its end, so it counts as played (the scrobbler sees it end).
                withTimeoutOrNull(2_000) { while (out.playbackState != Player.STATE_ENDED) delay(50) }
            } finally {
                inc.removeListener(pausedMidFade)
                finish(out, inc)
            }
        }
    }

    /** Ends a fade at once: the old song stops, the new one is at full volume. */
    fun cancel() {
        fade?.cancel()
    }

    private fun finish(out: ExoPlayer, inc: ExoPlayer) {
        out.stop()
        out.clearMediaItems()
        out.volume = 1f
        inc.volume = 1f
        if (fadingOut === out) fadingOut = null
        fade = null
    }

    fun release() {
        fade?.cancel()
        spare.release()
    }

    /** The order the songs play in with shuffle on, as window indices. */
    private fun playOrder(p: Player): IntArray {
        val timeline = p.currentTimeline
        val order = ArrayList<Int>(timeline.windowCount)
        var i = timeline.getFirstWindowIndex(true)
        while (i != C.INDEX_UNSET && order.size < timeline.windowCount) {
            order += i
            i = timeline.getNextWindowIndex(i, Player.REPEAT_MODE_OFF, true)
        }
        return order.toIntArray()
    }
}

/**
 * The visualizer's feed from one of the two players: only the session's player gets through,
 * so the fading-out song doesn't mix into the picture.
 */
@OptIn(UnstableApi::class)
class TapGate(private val tap: VisualizerTap) : TeeAudioProcessor.AudioBufferSink {
    private var format: Triple<Int, Int, Int>? = null

    @Volatile var open = false
        set(value) {
            field = value
            // The tap learns this player's format, which it may have missed while closed.
            if (value) format?.let { (rate, ch, enc) -> tap.flush(rate, ch, enc) }
        }

    override fun flush(sampleRateHz: Int, channelCount: Int, encoding: Int) {
        format = Triple(sampleRateHz, channelCount, encoding)
        if (open) tap.flush(sampleRateHz, channelCount, encoding)
    }

    override fun handleBuffer(buffer: ByteBuffer) {
        if (open) tap.handleBuffer(buffer)
    }
}
