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
import androidx.media3.session.LibraryResult
import androidx.media3.session.MediaLibraryService
import androidx.media3.session.MediaLibraryService.MediaLibrarySession
import androidx.media3.session.MediaSession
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
class PlaybackService : MediaLibraryService() {

    private var session: MediaLibrarySession? = null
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

        val session = MediaLibrarySession.Builder(this, first.player, SessionCallback(container))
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

        // The home-screen widget follows whichever player the session has (they swap in crossfades).
        val widget = object : Player.Listener {
            override fun onEvents(player: Player, events: Player.Events) {
                this@PlaybackService.session?.player?.let { NowPlayingWidget.show(this@PlaybackService, it, scope) }
            }
        }
        first.player.addListener(widget)
        second.player.addListener(widget)

        setMediaNotificationProvider(
            DefaultMediaNotificationProvider.Builder(this).build()
                .apply { setSmallIcon(R.drawable.ic_notification) },
        )
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaLibrarySession? = session

    override fun onTaskRemoved(rootIntent: Intent?) {
        val player = session?.player
        if (player == null || !player.playWhenReady || player.mediaItemCount == 0 ||
            player.playbackState == Player.STATE_ENDED
        ) {
            stopSelf()
        }
    }

    override fun onDestroy() {
        NowPlayingWidget.stopped(this)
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

    /** The app's own controller, plus what a car browses with (see [CarLibrary]). */
    private inner class SessionCallback(private val container: AppContainer) : MediaLibrarySession.Callback {
        private val car = CarLibrary(this@PlaybackService, container)

        override fun onAddMediaItems(
            mediaSession: MediaSession,
            controller: MediaSession.ControllerInfo,
            mediaItems: MutableList<MediaItem>,
        ): ListenableFuture<MutableList<MediaItem>> {
            // A car's picks and voice searches are worked out; the app's own items only need their streams.
            if (mediaItems.none { car.handles(it) }) return Futures.immediateFuture(mediaItems.map(container.resolver::resolve).toMutableList())
            return scope.future { mediaItems.flatMap { if (car.handles(it)) car.expand(it).mediaItems else listOf(container.resolver.resolve(it)) }.toMutableList() }
        }

        override fun onSetMediaItems(
            mediaSession: MediaSession,
            controller: MediaSession.ControllerInfo,
            mediaItems: MutableList<MediaItem>,
            startIndex: Int,
            startPositionMs: Long,
        ): ListenableFuture<MediaSession.MediaItemsWithStartPosition> {
            val single = mediaItems.singleOrNull()
            // One song picked in a car plays with the rest of its playlist.
            if (single != null && car.handles(single)) return scope.future { car.expand(single) }
            return super.onSetMediaItems(mediaSession, controller, mediaItems, startIndex, startPositionMs)
        }

        override fun onGetLibraryRoot(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            params: LibraryParams?,
        ): ListenableFuture<LibraryResult<MediaItem>> =
            if (!car.mayBrowse(browser)) Futures.immediateFuture(LibraryResult.ofError(LibraryResult.RESULT_ERROR_PERMISSION_DENIED))
            else Futures.immediateFuture(LibraryResult.ofItem(car.root(), car.rootParams(params)))

        override fun onGetChildren(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            parentId: String,
            page: Int,
            pageSize: Int,
            params: LibraryParams?,
        ): ListenableFuture<LibraryResult<com.google.common.collect.ImmutableList<MediaItem>>> {
            if (!car.mayBrowse(browser)) return Futures.immediateFuture(LibraryResult.ofError(LibraryResult.RESULT_ERROR_PERMISSION_DENIED))
            return scope.future {
                val all = car.children(parentId) ?: return@future LibraryResult.ofError(LibraryResult.RESULT_ERROR_BAD_VALUE)
                val from = page.coerceAtLeast(0).toLong() * pageSize.coerceAtLeast(1)
                val pageItems = if (from >= all.size) emptyList() else all.subList(from.toInt(), (from + pageSize.coerceAtLeast(1)).coerceAtMost(all.size.toLong()).toInt())
                LibraryResult.ofItemList(pageItems, params)
            }
        }

        override fun onGetItem(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            mediaId: String,
        ): ListenableFuture<LibraryResult<MediaItem>> {
            if (!car.mayBrowse(browser)) return Futures.immediateFuture(LibraryResult.ofError(LibraryResult.RESULT_ERROR_PERMISSION_DENIED))
            return scope.future { car.item(mediaId)?.let { LibraryResult.ofItem(it, null) } ?: LibraryResult.ofError(LibraryResult.RESULT_ERROR_BAD_VALUE) }
        }

        override fun onSearch(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            query: String,
            params: LibraryParams?,
        ): ListenableFuture<LibraryResult<Void>> {
            if (!car.mayBrowse(browser)) return Futures.immediateFuture(LibraryResult.ofError(LibraryResult.RESULT_ERROR_PERMISSION_DENIED))
            return scope.future {
                val found = car.search(query)
                session.notifySearchResultChanged(browser, query, found.size, params)
                LibraryResult.ofVoid()
            }
        }

        override fun onGetSearchResult(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            query: String,
            page: Int,
            pageSize: Int,
            params: LibraryParams?,
        ): ListenableFuture<LibraryResult<com.google.common.collect.ImmutableList<MediaItem>>> {
            if (!car.mayBrowse(browser)) return Futures.immediateFuture(LibraryResult.ofError(LibraryResult.RESULT_ERROR_PERMISSION_DENIED))
            return scope.future {
                val all = car.search(query)
                val from = (page.coerceAtLeast(0) * pageSize.coerceAtLeast(1)).coerceAtMost(all.size)
                LibraryResult.ofItemList(all.subList(from, (from + pageSize.coerceAtLeast(1)).coerceAtMost(all.size)), params)
            }
        }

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
