package app.musikbox.ui.pool

import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.DownloadDone
import androidx.compose.material.icons.rounded.Inbox
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.musikbox.AppContainer
import app.musikbox.data.TracksPool
import app.musikbox.data.inDownloadList
import app.musikbox.data.matchesSearch
import app.musikbox.data.remote.PoolEvents
import app.musikbox.data.settings.downloadRules
import app.musikbox.ui.LocalAppContainer
import app.musikbox.ui.LocalBottomInset
import app.musikbox.ui.LocalSnackbar
import app.musikbox.ui.components.ConfirmDialog
import app.musikbox.ui.components.SongRow
import app.musikbox.ui.components.rememberSongActions
import app.musikbox.ui.components.songsLabel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * The tracks pool, apart from the playlists: every song that came into it, newest first under
 * day headings, the ones since the last look marked. With musikbox-server it fills in as songs
 * arrive; Shuffle starts the server's smart shuffle.
 */
@Composable
fun PoolScreen(onBack: () -> Unit) {
    val container = LocalAppContainer.current
    val snackbar = LocalSnackbar.current
    val scope = rememberCoroutineScope()
    val pool by container.library.pool.collectAsStateWithLifecycle(null)
    val songs by container.pool.songs.collectAsStateWithLifecycle()
    val link by container.pool.link.collectAsStateWithLifecycle()
    val player by container.player.state.collectAsStateWithLifecycle()
    val downloaded by container.offline.downloaded.collectAsStateWithLifecycle()
    val settings by container.settings.settings.collectAsStateWithLifecycle()
    val bottomInset = LocalBottomInset.current
    val actions = rememberSongActions()
    // New as of opening the page: what arrives while it's open is new too. Leaving marks all seen.
    val seenAt = remember { container.settings.current.poolSeenAt }
    DisposableEffect(Unit) { onDispose { container.pool.markSeen() } }
    var searching by rememberSaveable { mutableStateOf(false) }
    var query by rememberSaveable { mutableStateOf("") }
    var confirmRemoveDl by remember { mutableStateOf(false) }
    var view by rememberSaveable { mutableStateOf(PoolView.All) }
    val toSort by container.pool.toSort.collectAsStateWithLifecycle()
    val dropped by container.pool.drops.dropped.collectAsStateWithLifecycle()
    var droppedSongs by remember { mutableStateOf<List<app.musikbox.data.local.SongEntity>?>(null) }
    var addTarget by remember { mutableStateOf<app.musikbox.data.local.SongEntity?>(null) }
    addTarget?.let { app.musikbox.ui.components.AddToPlaylistSheet(listOf(it)) { addTarget = null } }
    // The dropped songs' details, fetched when that view opens (a dropped song's in no list here).
    LaunchedEffect(view, dropped) {
        if (view == PoolView.Dropped) droppedSongs = runCatching { container.pool.droppedSongs() }.getOrDefault(emptyList())
    }

    val added = remember(songs) { songs.associate { it.id to TracksPool.addedAt(it.created) } }
    val ordered = remember(songs) { TracksPool.newestFirst(songs) { added[it.id] } }
    val position = remember(ordered) { ordered.withIndex().associate { (i, s) -> s.id to i } }
    val shown = remember(ordered, query) { ordered.filter { matchesSearch(query, it.title, it.artist, it.album) } }
    val now = remember(songs) { System.currentTimeMillis() }
    val groups = remember(shown, now) { TracksPool.byPeriod(shown, { added[it.id] }, now) }
    val newCount = ordered.count { TracksPool.isNew(added[it.id], seenAt) }
    val p = pool
    val id = p?.id
    val isSource = id != null && player.sourcePlaylistId == id
    val offline = p != null && inDownloadList(p.id, p.offline, p.isFavorite, settings.downloadRules)
    val onDisk = ordered.count { it.id in downloaded }

    Column(Modifier.fillMaxSize()) {
        Row(Modifier.statusBarsPadding().height(56.dp).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back") }
            Text("Tracks pool", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
            if (ordered.isNotEmpty()) {
                IconButton(onClick = { searching = !searching; if (!searching) query = "" }) {
                    Icon(if (searching) Icons.Rounded.Close else Icons.Rounded.Search, if (searching) "Close search" else "Search the pool")
                }
            }
        }
        if (p == null) {
            Column(Modifier.fillMaxSize().padding(32.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
                Icon(Icons.Rounded.Inbox, null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(48.dp))
                Spacer(Modifier.height(12.dp))
                Text("No tracks pool on this server", style = MaterialTheme.typography.titleMedium)
                Text(
                    "musikbox-server has one built in. With Navidrome, it's the tracks_pool playlist that scout makes.",
                    color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium,
                )
            }
            return@Column
        }
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = bottomInset + 24.dp)) {
            item(key = "header") {
                val accent = MaterialTheme.colorScheme.primary
                Column(
                    Modifier.fillMaxWidth()
                        .background(Brush.verticalGradient(listOf(accent.copy(alpha = 0.22f), MaterialTheme.colorScheme.background)))
                        .padding(start = 20.dp, end = 20.dp, top = 8.dp, bottom = 12.dp),
                ) {
                    Text(
                        listOfNotNull(
                            songsLabel(ordered.size),
                            newCount.takeIf { it > 0 }?.let { "$it new since you last looked" },
                        ).joinToString(" · "),
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(4.dp))
                    LiveLine(link)
                    Spacer(Modifier.height(14.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Button(onClick = { playPoolShuffled(container, scope, snackbar) }, enabled = ordered.isNotEmpty()) {
                            Icon(Icons.Rounded.Shuffle, null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Shuffle")
                        }
                        OutlinedButton(onClick = { container.player.playSongs(ordered, 0, p.id, shuffle = false) }, enabled = ordered.isNotEmpty()) {
                            Icon(Icons.Rounded.PlayArrow, null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Newest first")
                        }
                        IconButton(
                            onClick = {
                                if (offline) confirmRemoveDl = true
                                else scope.launch { container.library.setOffline(p.id, true) }
                            },
                            enabled = ordered.isNotEmpty(),
                        ) {
                            Icon(
                                if (offline && onDisk >= ordered.size) Icons.Rounded.DownloadDone else Icons.Rounded.Download,
                                if (offline) "Downloaded ($onDisk of ${ordered.size}): remove" else "Download the pool",
                                tint = if (offline) accent else MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                    Spacer(Modifier.height(12.dp))
                    PoolViewChips(view, toSort.size, dropped.size) { view = it }
                    if (searching && view == PoolView.All) {
                        OutlinedTextField(
                            query, { query = it }, singleLine = true, placeholder = { Text("Search the pool") },
                            modifier = Modifier.fillMaxWidth().padding(top = 10.dp),
                        )
                        if (query.isNotBlank()) {
                            Text(
                                if (shown.isEmpty()) "No songs match “${query.trim()}”" else "${songsLabel(shown.size)} of ${ordered.size}",
                                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(top = 6.dp),
                            )
                        }
                    }
                }
            }
            when (view) {
                PoolView.All -> Unit
                PoolView.ToSort -> {
                    item(key = "sort-intro") {
                        SortingIntro(toSort.size, settings.poolSortSince == 1L, container.pool::sortedAll, container.pool::sortOlderToo)
                    }
                    items(toSort, key = { "t-" + it.id }) { song ->
                        InboxRow(
                            song = song,
                            came = cameLabel(added[song.id], now),
                            isCurrent = player.song?.id == song.id,
                            onPlay = { container.player.playSongs(toSort, toSort.indexOf(song).coerceAtLeast(0), p.id) },
                            onLike = {
                                scope.launch {
                                    if (!song.starred) container.library.toggleStar(song).onFailure { snackbar.showSnackbar("Couldn't reach the server") }
                                }
                            },
                            onAdd = { addTarget = song },
                            onDrop = { dropSongs(container, scope, snackbar, listOf(song)) },
                        )
                    }
                }
                PoolView.Dropped -> {
                    val list = droppedSongs
                    item(key = "dropped-intro") {
                        Column(Modifier.padding(start = 20.dp, end = 20.dp, top = 12.dp)) {
                            Text(
                                when {
                                    dropped.isEmpty() -> "Nothing dropped. Songs you drop from the pool show here, to bring back."
                                    list == null -> "Looking up ${songsLabel(dropped.size)}…"
                                    else -> "Out of the pool, still on the server. Bring one back and it's in the pool again."
                                },
                                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            if (dropped.isNotEmpty()) {
                                TextButton(onClick = { scope.launch { container.pool.drop(dropped, dropped = false) } }) { Text("Bring all back") }
                            }
                        }
                    }
                    items(list.orEmpty(), key = { "d-" + it.id }) { song ->
                        DroppedRow(song) { scope.launch { container.pool.drop(listOf(song.id), dropped = false) } }
                    }
                }
            }
            if (view == PoolView.All && ordered.isEmpty()) {
                item(key = "empty") {
                    Text(
                        if (p.playlist.songCount > 0) "Fetching the pool…" else "Nothing in the pool yet. Songs you download land here.",
                        color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(24.dp),
                    )
                }
            }
            if (view == PoolView.All) groups.forEach { (period, list) ->
                item(key = "h-${period.name}") {
                    val fresh = list.count { TracksPool.isNew(added[it.id], seenAt) }
                    Row(Modifier.padding(start = 20.dp, end = 20.dp, top = 16.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(period.label, style = MaterialTheme.typography.titleMedium)
                        Spacer(Modifier.width(8.dp))
                        Text(
                            songsLabel(list.size) + if (fresh > 0) " · $fresh new" else "",
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                items(list, key = { "s-" + it.id }) { song ->
                    val i = position[song.id] ?: 0
                    SongRow(
                        song = song,
                        index = i + 1,
                        onClick = { container.player.playSongs(ordered, i, p.id) },
                        actions = actions,
                        isCurrent = isSource && player.song?.id == song.id,
                        isPlaying = player.isPlaying,
                        downloaded = song.id in downloaded,
                        isNew = TracksPool.isNew(added[song.id], seenAt),
                    )
                }
            }
        }
    }

    if (confirmRemoveDl && id != null) {
        ConfirmDialog(
            "Remove downloads?",
            "Songs from the pool will no longer be available offline (unless a downloaded playlist has them).",
            "Remove",
            onDismiss = { confirmRemoveDl = false },
        ) {
            confirmRemoveDl = false
            scope.launch { container.library.setOffline(id, false) }
        }
    }
}

/** Whether new songs show up by themselves, said in a line under the count. */
@Composable
private fun LiveLine(link: PoolEvents.Link) {
    val (text, live) = when (link) {
        PoolEvents.Link.Live -> "New songs appear here as they arrive" to true
        PoolEvents.Link.Connecting -> "Connecting to the server for new songs…" to false
        PoolEvents.Link.Unsupported, PoolEvents.Link.Off -> "New songs appear with each library sync" to false
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        val pulse = if (live) {
            rememberInfiniteTransition(label = "live").animateFloat(1f, 0.35f, infiniteRepeatable(tween(1400), RepeatMode.Reverse), label = "pulse").value
        } else 1f
        Box(
            Modifier.size(8.dp).alpha(pulse).clip(RoundedCornerShape(50))
                .background(if (live) LiveGreen else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f)),
        )
        Spacer(Modifier.width(8.dp))
        Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

private val LiveGreen = Color(0xFF4CD08A)

/**
 * Plays the pool shuffled: musikbox-server's smart shuffle when the server has one, otherwise
 * the player's own shuffle. A failed smart shuffle says so and plays a plain one.
 */
fun playPoolShuffled(container: AppContainer, scope: CoroutineScope, snackbar: SnackbarHostState) {
    scope.launch { container.pool.playShuffled(container.player)?.let { snackbar.showSnackbar(it) } }
}
