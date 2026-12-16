package app.musikbox.desktop.ui

import androidx.compose.foundation.ContextMenuArea
import androidx.compose.foundation.ContextMenuItem
import androidx.compose.foundation.background
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.PlaylistAdd
import androidx.compose.material.icons.rounded.Undo
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.foundation.TooltipArea
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.musikbox.data.PoolDrops
import app.musikbox.data.TracksPool
import app.musikbox.desktop.DesktopContainer
import app.musikbox.desktop.data.Song
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** The pool page's views: every song, the ones to sort, the ones dropped. */
enum class PoolView(val label: String) { All("All songs"), ToSort("To sort"), Dropped("Dropped") }

@Composable
fun PoolViewChips(view: PoolView, toSort: Int, dropped: Int, onChange: (PoolView) -> Unit) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        PoolView.entries.forEach { v ->
            val count = when (v) {
                PoolView.All -> null
                PoolView.ToSort -> toSort.takeIf { it > 0 }
                PoolView.Dropped -> dropped.takeIf { it > 0 }
            }
            FilterChip(
                selected = view == v, onClick = { onChange(v) },
                label = { Text(if (count != null) "${v.label} $count" else v.label) },
                shape = RoundedCornerShape(50), border = null,
                colors = FilterChipDefaults.filterChipColors(
                    containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                    selectedContainerColor = MaterialTheme.colorScheme.primary,
                    selectedLabelColor = MaterialTheme.colorScheme.onPrimary,
                ),
            )
        }
    }
}

/** What sorting is, and the ways to start over, above the songs to sort. */
@Composable
fun SortingIntro(count: Int, sortingOlder: Boolean, onAllSorted: () -> Unit, onOlderToo: () -> Unit) {
    Column(Modifier.padding(start = 32.dp, end = 32.dp, top = 16.dp, bottom = 4.dp)) {
        Text(
            if (count == 0) "All sorted. Songs that come in next wait here until you keep or drop them."
            else "Keep a song by liking it or adding it to a playlist. Drop it and it leaves the pool; it stays on the server.",
            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            if (count > 0) TextButton(onClick = onAllSorted) { Text("Mark all as sorted") }
            if (!sortingOlder) TextButton(onClick = onOlderToo) { Text("Sort older songs too") }
        }
    }
}

private val cameFormat = DateTimeFormatter.ofPattern("d MMM, HH:mm")

/** When a song came into the pool, said briefly. */
fun cameLabel(addedAt: Long?, now: Long): String {
    addedAt ?: return ""
    val period = TracksPool.period(addedAt, now)
    val time = Instant.ofEpochMilli(addedAt).atZone(ZoneId.systemDefault())
    return when (period) {
        TracksPool.Period.Today -> "Today, " + time.format(DateTimeFormatter.ofPattern("HH:mm"))
        TracksPool.Period.Yesterday -> "Yesterday, " + time.format(DateTimeFormatter.ofPattern("HH:mm"))
        else -> time.format(cameFormat)
    }
}

/** A song to sort: play it, and keep it (like, add to a playlist) or drop it. */
@Composable
fun InboxRow(
    song: Song,
    came: String,
    isCurrent: Boolean,
    onPlay: () -> Unit,
    onLike: () -> Unit,
    onAdd: () -> Unit,
    onDrop: () -> Unit,
    menuItems: () -> List<ContextMenuItem>,
) {
    val hover = androidx.compose.runtime.remember { MutableInteractionSource() }
    val hovered by hover.collectIsHoveredAsState()
    val accent = MaterialTheme.colorScheme.primary
    ContextMenuArea(items = menuItems) {
        Row(
            Modifier.padding(horizontal = 20.dp).fillMaxWidth().clip(RoundedCornerShape(10.dp))
                .background(if (hovered) MaterialTheme.colorScheme.surfaceContainerHigh else Color.Transparent)
                .hoverable(hover).padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(contentAlignment = Alignment.Center) {
                CoverArt(song.coverArt, Modifier.size(48.dp), sizePx = 120, seed = song.albumId, iconSize = 18.dp)
                if (hovered) {
                    IconButton(onClick = onPlay, modifier = Modifier.size(48.dp).clip(RoundedCornerShape(6.dp)).background(Color.Black.copy(alpha = 0.45f))) {
                        Icon(Icons.Rounded.PlayArrow, "Play", tint = Color.White)
                    }
                }
            }
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    song.title, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    fontWeight = if (isCurrent) FontWeight.Bold else FontWeight.SemiBold,
                    color = if (isCurrent) accent else MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    listOfNotNull(song.artist, song.album).filter { it.isNotBlank() }.joinToString(" — "),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
            }
            Text(came, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = 16.dp))
            SortButton(Icons.Rounded.FavoriteBorder, "Like (keeps it)", onLike)
            SortButton(Icons.Rounded.PlaylistAdd, "Add to a playlist (keeps it)", onAdd)
            SortButton(Icons.Rounded.Close, "Drop from the pool", onDrop)
        }
    }
}

@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
private fun SortButton(icon: ImageVector, label: String, onClick: () -> Unit) {
    TooltipArea(tooltip = { Tip(label) }) {
        IconButton(onClick = onClick, modifier = Modifier.size(40.dp)) { Icon(icon, label, modifier = Modifier.size(20.dp)) }
    }
}

@Composable
private fun Tip(text: String) {
    Text(
        text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.inverseOnSurface,
        modifier = Modifier.clip(RoundedCornerShape(6.dp)).background(MaterialTheme.colorScheme.inverseSurface).padding(horizontal = 8.dp, vertical = 4.dp),
    )
}

/** A dropped song, to bring back. */
@Composable
fun DroppedRow(song: Song, onRestore: () -> Unit) {
    Row(
        Modifier.padding(horizontal = 32.dp, vertical = 6.dp).fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        CoverArt(song.coverArt, Modifier.size(40.dp), sizePx = 120, seed = song.albumId, iconSize = 16.dp)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(song.title, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(song.artist.orEmpty(), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
        }
        OutlinedButton(onClick = onRestore) {
            Icon(Icons.Rounded.Undo, null, modifier = Modifier.size(16.dp))
            Spacer(Modifier.width(6.dp))
            Text("Bring back")
        }
    }
}

/** Drops [songs], with Undo on the snackbar, and says if the server didn't hear of it. */
fun dropSongs(c: DesktopContainer, snackbar: SnackbarHostState, songs: List<Song>) {
    if (songs.isEmpty()) return
    c.scope.launch {
        val ids = songs.map { it.id }
        val outcome = c.pool.drop(ids)
        val what = if (songs.size == 1) "“${songs[0].title}”" else "${songs.size} songs"
        val message = when (outcome) {
            PoolDrops.Outcome.Failed -> "Dropped $what here; the server didn't answer, so your other devices may still have it"
            else -> "Dropped $what from the pool"
        }
        val result = snackbar.showSnackbar(message, actionLabel = "Undo", duration = SnackbarDuration.Long)
        if (result == SnackbarResult.ActionPerformed) c.pool.drop(ids, dropped = false)
    }
}
