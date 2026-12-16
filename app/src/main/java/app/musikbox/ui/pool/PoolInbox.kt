package app.musikbox.ui.pool

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.PlaylistAdd
import androidx.compose.material.icons.automirrored.rounded.Undo
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.SwipeToDismissBox
import androidx.compose.material3.SwipeToDismissBoxValue
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberSwipeToDismissBoxState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.musikbox.AppContainer
import app.musikbox.data.PoolDrops
import app.musikbox.data.TracksPool
import app.musikbox.data.local.SongEntity
import app.musikbox.ui.components.CoverArt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** The pool page's views: every song, the ones to sort, the ones dropped. */
enum class PoolView(val label: String) { All("All songs"), ToSort("To sort"), Dropped("Dropped") }

@Composable
fun PoolViewChips(view: PoolView, toSort: Int, dropped: Int, onChange: (PoolView) -> Unit) {
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        PoolView.entries.forEach { v ->
            val count = when (v) {
                PoolView.All -> null
                PoolView.ToSort -> toSort.takeIf { it > 0 }
                PoolView.Dropped -> dropped.takeIf { it > 0 }
            }
            FilterChip(
                selected = view == v, onClick = { onChange(v) },
                label = { Text(if (count != null) "${v.label} $count" else v.label) },
                shape = RoundedCornerShape(50),
            )
        }
    }
}

/** What sorting is, and the ways to start over, above the songs to sort. */
@Composable
fun SortingIntro(count: Int, sortingOlder: Boolean, onAllSorted: () -> Unit, onOlderToo: () -> Unit) {
    Column(Modifier.padding(start = 20.dp, end = 20.dp, top = 12.dp)) {
        Text(
            if (count == 0) "All sorted. Songs that come in next wait here until you keep or drop them."
            else "Swipe right to like a song and keep it, left to drop it from the pool (it stays on the server). Or add it to a playlist.",
            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Row {
            if (count > 0) TextButton(onClick = onAllSorted) { Text("Mark all as sorted") }
            if (!sortingOlder) TextButton(onClick = onOlderToo) { Text("Sort older songs too") }
        }
    }
}

/** When a song came into the pool, said briefly. */
fun cameLabel(addedAt: Long?, now: Long): String {
    addedAt ?: return ""
    val time = Instant.ofEpochMilli(addedAt).atZone(ZoneId.systemDefault())
    return when (TracksPool.period(addedAt, now)) {
        TracksPool.Period.Today -> "Today " + time.format(DateTimeFormatter.ofPattern("HH:mm"))
        TracksPool.Period.Yesterday -> "Yesterday"
        else -> time.format(DateTimeFormatter.ofPattern("d MMM"))
    }
}

/** A song to sort: tap plays it; swipe right likes it (kept), left drops it; or the buttons. */
@Composable
fun InboxRow(
    song: SongEntity,
    came: String,
    isCurrent: Boolean,
    onPlay: () -> Unit,
    onLike: () -> Unit,
    onAdd: () -> Unit,
    onDrop: () -> Unit,
) {
    val state = rememberSwipeToDismissBoxState(
        confirmValueChange = { value ->
            when (value) {
                SwipeToDismissBoxValue.StartToEnd -> onLike()
                SwipeToDismissBoxValue.EndToStart -> onDrop()
                SwipeToDismissBoxValue.Settled -> Unit
            }
            // The row leaves by itself once kept or dropped; the swipe springs back meanwhile.
            false
        },
    )
    SwipeToDismissBox(
        state = state,
        backgroundContent = {
            val liking = state.dismissDirection == SwipeToDismissBoxValue.StartToEnd
            Row(
                Modifier.fillMaxSize().background(
                    if (liking) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.errorContainer,
                ).padding(horizontal = 24.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = if (liking) Arrangement.Start else Arrangement.End,
            ) {
                Icon(
                    if (liking) Icons.Rounded.Favorite else Icons.Rounded.Delete, null,
                    tint = if (liking) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onErrorContainer,
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    if (liking) "Like and keep" else "Drop",
                    color = if (liking) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onErrorContainer,
                    style = MaterialTheme.typography.labelLarge,
                )
            }
        },
    ) {
        Row(
            Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.background).clickable(onClick = onPlay)
                .padding(start = 16.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            CoverArt(song.coverArt, Modifier.size(48.dp), sizePx = 120, shape = RoundedCornerShape(6.dp), iconSize = 18.dp, seed = song.albumId)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    song.title, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    fontWeight = if (isCurrent) FontWeight.Bold else FontWeight.Medium,
                    color = if (isCurrent) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    listOfNotNull(song.artist, came.takeIf { it.isNotEmpty() }).joinToString(" · "),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
            }
            IconButton(onClick = onLike) { Icon(Icons.Rounded.FavoriteBorder, "Like (keeps it)") }
            IconButton(onClick = onAdd) { Icon(Icons.AutoMirrored.Rounded.PlaylistAdd, "Add to a playlist (keeps it)") }
            IconButton(onClick = onDrop) { Icon(Icons.Rounded.Close, "Drop from the pool") }
        }
    }
}

/** A dropped song, to bring back. */
@Composable
fun DroppedRow(song: SongEntity, onRestore: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        CoverArt(song.coverArt, Modifier.size(44.dp), sizePx = 120, shape = RoundedCornerShape(6.dp), iconSize = 16.dp, seed = song.albumId)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(song.title, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(song.artist.orEmpty(), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
        }
        OutlinedButton(onClick = onRestore) {
            Icon(Icons.AutoMirrored.Rounded.Undo, null, modifier = Modifier.size(16.dp))
            Spacer(Modifier.width(6.dp))
            Text("Bring back")
        }
    }
}

/** Drops [songs], with Undo on the snackbar, and says if the server didn't hear of it. */
fun dropSongs(container: AppContainer, scope: CoroutineScope, snackbar: SnackbarHostState, songs: List<SongEntity>) {
    if (songs.isEmpty()) return
    scope.launch {
        val ids = songs.map { it.id }
        val outcome = container.pool.drop(ids)
        val what = if (songs.size == 1) "“${songs[0].title}”" else "${songs.size} songs"
        val message = when (outcome) {
            PoolDrops.Outcome.Failed -> "Dropped $what here; the server didn't answer, so your other devices may still have it"
            else -> "Dropped $what from the pool"
        }
        val result = snackbar.showSnackbar(message, actionLabel = "Undo", duration = SnackbarDuration.Long)
        if (result == SnackbarResult.ActionPerformed) container.pool.drop(ids, dropped = false)
    }
}
