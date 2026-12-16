package app.musikbox.playback

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.widget.RemoteViews
import androidx.core.graphics.drawable.toBitmap
import androidx.media3.common.Player
import app.musikbox.MusikboxApp
import app.musikbox.R
import app.musikbox.ui.MainActivity
import coil.imageLoader
import coil.request.ImageRequest
import coil.request.SuccessResult
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * The home-screen widget: what's playing, play/pause, next, and one tap to shuffle the tracks
 * pool. The playback service tells it what plays ([show]); its buttons come back here.
 */
class NowPlayingWidget : AppWidgetProvider() {

    override fun onUpdate(context: Context, manager: AppWidgetManager, appWidgetIds: IntArray) {
        draw(context, last)
    }

    override fun onReceive(context: Context, intent: Intent) {
        super.onReceive(context, intent)
        val container = (context.applicationContext as MusikboxApp).container
        // Signed out, the buttons open the app instead (see [draw]); an old tap may still come.
        if (intent.action in ACTIONS && container.settings.current.credentials == null) return
        when (intent.action) {
            ACTION_PLAY -> container.player.togglePlayPause()
            ACTION_NEXT -> container.player.next()
            ACTION_SHUFFLE_POOL -> {
                val done = goAsync()
                container.scope.launch {
                    try {
                        container.pool.playShuffled(container.player)
                    } finally {
                        done.finish()
                    }
                }
            }
        }
    }

    /** What the widget shows. */
    data class Shown(val title: String?, val artist: String?, val artwork: Uri?, val playing: Boolean)

    companion object {
        private const val ACTION_PLAY = "app.musikbox.widget.PLAY"
        private const val ACTION_NEXT = "app.musikbox.widget.NEXT"
        private const val ACTION_SHUFFLE_POOL = "app.musikbox.widget.SHUFFLE_POOL"
        private val ACTIONS = setOf(ACTION_PLAY, ACTION_NEXT, ACTION_SHUFFLE_POOL)

        @Volatile private var last = Shown(null, null, null, playing = false)
        @Volatile private var cover: Pair<Uri, Bitmap>? = null
        private var coverJob: Job? = null

        private fun ids(context: Context): IntArray =
            AppWidgetManager.getInstance(context).getAppWidgetIds(ComponentName(context, NowPlayingWidget::class.java))

        /** The player's song and state, shown on every widget (covers are fetched in [scope]). */
        fun show(context: Context, player: Player, scope: CoroutineScope) {
            val meta = player.mediaMetadata
            val shown = Shown(
                title = meta.title?.toString() ?: meta.displayTitle?.toString(),
                artist = meta.artist?.toString() ?: meta.subtitle?.toString(),
                artwork = meta.artworkUri,
                playing = player.isPlaying || (player.playWhenReady && player.playbackState == Player.STATE_BUFFERING),
            )
            if (shown == last) return
            last = shown
            if (ids(context).isEmpty()) return
            draw(context, shown)
            val art = shown.artwork
            if (art != null && cover?.first != art) {
                coverJob?.cancel()
                coverJob = scope.launch {
                    val request = ImageRequest.Builder(context).data(art).size(192).allowHardware(false).build()
                    val bitmap = (context.imageLoader.execute(request) as? SuccessResult)?.drawable?.toBitmap(192, 192) ?: return@launch
                    cover = art to bitmap
                    if (last.artwork == art) draw(context, last)
                }
            }
        }

        /** Draws the widgets again; signed out, they forget the last song. */
        fun refresh(context: Context, signedIn: Boolean) {
            if (!signedIn) {
                last = Shown(null, null, null, playing = false)
                cover = null
            }
            draw(context, last)
        }

        /** Playback stopped for good (the service is going). */
        fun stopped(context: Context) {
            last = last.copy(playing = false)
            if (ids(context).isNotEmpty()) draw(context, last)
        }

        private fun draw(context: Context, shown: Shown) {
            val ids = ids(context)
            if (ids.isEmpty()) return
            val views = RemoteViews(context.packageName, R.layout.widget_now_playing)
            views.setTextViewText(R.id.widget_title, shown.title ?: context.getString(R.string.widget_idle_title))
            views.setTextViewText(R.id.widget_artist, shown.artist ?: context.getString(R.string.widget_idle_artist))
            val bitmap = cover?.takeIf { it.first == shown.artwork }?.second
            if (bitmap != null) views.setImageViewBitmap(R.id.widget_cover, bitmap)
            else views.setImageViewResource(R.id.widget_cover, R.mipmap.ic_launcher)
            views.setImageViewResource(R.id.widget_play, if (shown.playing) R.drawable.ic_widget_pause else R.drawable.ic_widget_play)
            views.setContentDescription(R.id.widget_play, context.getString(if (shown.playing) R.string.widget_pause else R.string.widget_play))
            val open = PendingIntent.getActivity(
                context, 0, Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
            // Signed out there's nothing to play: every button opens the app, to sign in.
            val signedIn = (context.applicationContext as MusikboxApp).container.settings.current.credentials != null
            views.setOnClickPendingIntent(R.id.widget_play, if (signedIn) action(context, ACTION_PLAY) else open)
            views.setOnClickPendingIntent(R.id.widget_next, if (signedIn) action(context, ACTION_NEXT) else open)
            views.setOnClickPendingIntent(R.id.widget_shuffle_pool, if (signedIn) action(context, ACTION_SHUFFLE_POOL) else open)
            views.setOnClickPendingIntent(R.id.widget_cover, open)
            views.setOnClickPendingIntent(R.id.widget_text, open)
            AppWidgetManager.getInstance(context).updateAppWidget(ids, views)
        }

        private fun action(context: Context, name: String): PendingIntent =
            PendingIntent.getBroadcast(
                context, name.hashCode(),
                Intent(context, NowPlayingWidget::class.java).setAction(name),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
    }
}
