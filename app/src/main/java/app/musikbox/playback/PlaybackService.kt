package app.musikbox.playback

import android.app.PendingIntent
import android.content.Intent
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.session.DefaultMediaNotificationProvider
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import app.musikbox.AppContainer
import app.musikbox.MusikboxApp
import app.musikbox.R
import app.musikbox.ui.MainActivity
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.guava.future
import android.content.Context
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.audio.TeeAudioProcessor

@OptIn(UnstableApi::class)
class PlaybackService : MediaSessionService() {

    private var session: MediaSession? = null
    private var crossfader: Crossfader? = null

    private val musicAttributes = AudioAttributes.Builder()
        .setUsage(C.USAGE_MEDIA)
        .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
        .build()

    private class Built(val player: ExoPlayer, val gate: TapGate)

    /**
     * A player with the equalizer and the visualizer's tap. There are two, for crossfades
     * ([Crossfader]); only the one with [handleFocus] holds audio focus at first.
     */
    private fun buildPlayer(container: AppContainer, handleFocus: Boolean): Built {
        val gate = TapGate(container.visualizerTap)
        // The equalizer first, then a tee, so the visualizer sees exactly what plays (no mic permission).
        val renderers = object : DefaultRenderersFactory(this) {
            override fun buildAudioSink(
                context: Context,
                enableFloatOutput: Boolean,
                enableAudioTrackPlaybackParams: Boolean,
            ): AudioSink = DefaultAudioSink.Builder(context)
                .setEnableFloatOutput(enableFloatOutput)
                .setEnableAudioTrackPlaybackParams(enableAudioTrackPlaybackParams)
                .setAudioProcessors(
                    arrayOf(
                        EqualizerProcessor(container.diagnostics::onDecodedFormat) { container.equalizer.state.value },
                        TeeAudioProcessor(gate),
                    ),
                )
                .build()
        }
        val player = ExoPlayer.Builder(this, renderers)
            .setMediaSourceFactory(DefaultMediaSourceFactory(container.playbackDataSourceFactory()))
            .setAudioAttributes(musicAttributes, handleFocus)
            .setHandleAudioBecomingNoisy(true)
            .setWakeMode(C.WAKE_MODE_NETWORK)
            .build()
        player.addListener(Scrobbler(player, container.api, scope) { container.library.countPlay(it) })
        player.addListener(SkipUnplayable(player))
        return Built(player, gate)
    }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    override fun onCreate() {
        super.onCreate()
        val container = (application as MusikboxApp).container

        val first = buildPlayer(container, handleFocus = true)
        val second = buildPlayer(container, handleFocus = false)
        first.gate.open = true
        first.player.addAnalyticsListener(container.diagnostics)
        val gates = mapOf(first.player to first.gate, second.player to second.gate)

        val activityIntent = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )

        val session = MediaSession.Builder(this, first.player)
            .setCallback(SessionCallback(container))
            .setSessionActivity(activityIntent)
            .build()
        this.session = session

        crossfader = Crossfader(
            session, second.player, musicAttributes,
            seconds = { container.settings.current.crossfadeSeconds },
            mustEnd = { container.player.sleepTimer.value == SleepTimer.EndOfTrack },
            onSwap = { old, new ->
                gates[old]?.open = false
                gates[new]?.open = true
                old.removeAnalyticsListener(container.diagnostics)
                new.addAnalyticsListener(container.diagnostics)
            },
            scope = scope,
        ).also { it.start() }

        setMediaNotificationProvider(
            DefaultMediaNotificationProvider.Builder(this).build()
                .apply { setSmallIcon(R.drawable.ic_notification) },
        )
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = session

    override fun onTaskRemoved(rootIntent: Intent?) {
        val player = session?.player
        if (player == null || !player.playWhenReady || player.mediaItemCount == 0 ||
            player.playbackState == Player.STATE_ENDED
        ) {
            stopSelf()
        }
    }

    override fun onDestroy() {
        crossfader?.release()
        crossfader = null
        session?.run {
            player.release()
            release()
        }
        session = null
        scope.cancel()
        super.onDestroy()
    }

    private inner class SessionCallback(private val container: AppContainer) : MediaSession.Callback {
        override fun onAddMediaItems(
            mediaSession: MediaSession,
            controller: MediaSession.ControllerInfo,
            mediaItems: MutableList<MediaItem>,
        ): ListenableFuture<MutableList<MediaItem>> =
            Futures.immediateFuture(mediaItems.map(container.resolver::resolve).toMutableList())

        override fun onPlaybackResumption(
            mediaSession: MediaSession,
            controller: MediaSession.ControllerInfo,
        ): ListenableFuture<MediaSession.MediaItemsWithStartPosition> = scope.future {
            val snap = container.queueStore.load() ?: throw UnsupportedOperationException("Nothing to resume")
            val items = snap.songs.map {
                container.resolver.resolve(it.toMediaItem(container.library.coverUrl(it.coverArt), snap.playlistId))
            }
            MediaSession.MediaItemsWithStartPosition(items, snap.index.coerceIn(0, items.lastIndex), snap.positionMs)
        }
    }

    /** When a track can't be played (e.g. offline and not cached), move on instead of stalling. */
    private class SkipUnplayable(private val player: Player) : Player.Listener {
        private var consecutiveErrors = 0

        override fun onPlayerError(error: PlaybackException) {
            // A silent radio station stays chosen: the radio screen says so, and swiping moves on.
            if (isRadioId(player.currentMediaItem?.mediaId)) return
            if (consecutiveErrors++ < MAX_SKIPS && player.hasNextMediaItem()) {
                player.seekToNextMediaItem()
                player.prepare()
                player.play()
            }
        }

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            if (isPlaying) consecutiveErrors = 0
        }

        companion object { const val MAX_SKIPS = 10 }
    }
}
