package app.musikbox.data

import android.Manifest
import android.app.ActivityManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import app.musikbox.R
import app.musikbox.data.local.SongEntity
import app.musikbox.ui.MainActivity
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.receiveAsFlow

/**
 * "3 new songs in the tracks pool": a notification after the background sync finds songs that
 * weren't there before, unless musikbox is on screen (the pool's badge says it there). A tap
 * opens the pool.
 */
object PoolNotifications {
    private const val CHANNEL = "new-songs"
    private const val ID = 4101
    /** Set on the intent that opens musikbox from the notification. */
    const val EXTRA_OPEN = "app.musikbox.open"
    const val OPEN_POOL = "pool"

    private val opens = Channel<Unit>(Channel.CONFLATED)
    /** Someone tapped the notification: the pool should show (taken once). */
    val openRequests: Flow<Unit> = opens.receiveAsFlow()

    /** Called with the intent musikbox was opened (or brought back) with. */
    fun handle(intent: Intent?) {
        if (intent?.getStringExtra(EXTRA_OPEN) == OPEN_POOL) {
            intent.removeExtra(EXTRA_OPEN)
            opens.trySend(Unit)
        }
    }

    /** Songs in the pool now that weren't in [before] and came after the pool was last looked at. */
    fun arrivals(before: Set<String>, after: List<SongEntity>, seenAt: Long): List<SongEntity> =
        if (before.isEmpty()) emptyList()
        else after.filter { it.id !in before && TracksPool.isNew(TracksPool.addedAt(it.created), seenAt) }

    fun show(context: Context, songs: List<SongEntity>) {
        if (songs.isEmpty() || onScreen()) return
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) return
        val (title, body) = TracksPool.arrivalNotice(songs.map { it.artist to it.title }) ?: return
        val nm = context.getSystemService(NotificationManager::class.java) ?: return
        if (nm.getNotificationChannel(CHANNEL) == null) {
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL, "New songs", NotificationManager.IMPORTANCE_DEFAULT).apply {
                    description = "Songs that land in the tracks pool"
                },
            )
        }
        val open = Intent(context, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            .putExtra(EXTRA_OPEN, OPEN_POOL)
        val tap = PendingIntent.getActivity(context, ID, open, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val notification = NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setNumber(songs.size)
            .setContentIntent(tap)
            .setAutoCancel(true)
            .setCategory(NotificationCompat.CATEGORY_RECOMMENDATION)
            .build()
        runCatching { NotificationManagerCompat.from(context).notify(ID, notification) }
    }

    private fun onScreen(): Boolean {
        val state = ActivityManager.RunningAppProcessInfo()
        ActivityManager.getMyMemoryState(state)
        return state.importance == ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND
    }
}
