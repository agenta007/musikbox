package app.musikbox.desktop.ui

import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.VerticalScrollbar
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollbarAdapter
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Inbox
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.musikbox.data.DownloadRules
import app.musikbox.data.TracksPool
import app.musikbox.data.autoReason
import app.musikbox.data.inDownloadList
import app.musikbox.data.matchesSearch
import app.musikbox.data.remote.PoolEvents
import app.musikbox.desktop.DesktopContainer
import app.musikbox.desktop.data.Song
import app.musikbox.ui.components.songsLabel
import kotlinx.coroutines.launch

/**
 * The tracks pool, apart from the playlists: every song that came into it, newest first under
 * day headings, the ones since the last look marked. With musikbox-server it fills in as songs
 * arrive; Play starts the server's smart shuffle.
 */
@Composable
fun PoolScreen() {
    val c = LocalContainer.current
    val snackbar = LocalSnackbar.current
    val pool by c.library.pool.collectAsState()
    val songs by c.library.poolSongs.collectAsState()
    val link by c.pool.link.collectAsState()
    val server by c.server.state.collectAsState()
    val player by c.player.state.collectAsState()
    val downloaded by c.downloads.downloaded.collectAsState()
    val pending by c.downloads.pending.collectAsState()
    val settings by c.settings.state.collectAsState()
    val listState = rememberLazyListState()
    // New as of opening the page: what arrives while it's open is new too. Leaving marks all seen.
    val seenAt = remember { c.settings.current.poolSeenAt }
    DisposableEffect(Unit) { onDispose { c.pool.markSeen() } }
    var query by remember { mutableStateOf("") }
    var confirmRemoveDl by remember { mutableStateOf(false) }
    val songMenu = rememberSongMenu()
    var view by remember { mutableStateOf(PoolView.All) }
    val toSort by c.pool.toSort.collectAsState()
    val dropped by c.pool.drops.dropped.collectAsState()
    var droppedSongs by remember { mutableStateOf<List<Song>?>(null) }
    var addTarget by remember { mutableStateOf<Song?>(null) }
    addTarget?.let { AddToPlaylistDialog(listOf(it)) { addTarget = null } }
    // The dropped songs' details, fetched when that view opens (a dropped song's in no list here).
    LaunchedEffect(view, dropped) {
        if (view == PoolView.Dropped) droppedSongs = runCatching { c.pool.droppedSongs() }.getOrDefault(emptyList())
    }

    val p = pool
    if (p == null) {
        Column(Modifier.fillMaxSize().padding(40.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
            Icon(Icons.Rounded.Inbox, null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(48.dp))
            Spacer(Modifier.height(12.dp))
            Text("No tracks pool on this server", style = MaterialTheme.typography.titleLarge)
            Text(
                "musikbox-server has one built in. With Navidrome, it's the tracks_pool playlist that scout makes.",
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        return
    }
    val id = p.id
    val added = remember(songs) { songs.associate { it.id to TracksPool.addedAt(it.created) } }
    val ordered = remember(songs) { TracksPool.newestFirst(songs) { added[it.id] } }
    val position = remember(ordered) { ordered.withIndex().associate { (i, s) -> s.id to i } }
    val shown = remember(ordered, query) { ordered.filter { matchesSearch(query, it.title, it.artist, it.album) } }
    val now = remember(songs) { System.currentTimeMillis() }
    val groups = remember(shown, now) { TracksPool.byPeriod(shown, { added[it.id] }, now) }
    val newCount = ordered.count { TracksPool.isNew(added[it.id], seenAt) }
    val isSource = player.sourcePlaylistId == id
    val rules = DownloadRules(settings.autoDownloadAll, settings.autoDownloadSaved, settings.autoDownloadLiked)
    val offline = inDownloadList(id, p.offline, p.isFavorite, rules)
    val auto = autoReason(id, p.isFavorite, rules)

    Box(Modifier.fillMaxSize()) {
        LazyColumn(state = listState, contentPadding = PaddingValues(bottom = 40.dp), modifier = Modifier.fillMaxSize()) {
            item(key = "header") {
                Box(Modifier.fillMaxWidth().background(tintFade(Palette.Accent, MaterialTheme.colorScheme.background, 0.32f))) {
                    Column(Modifier.padding(start = 32.dp, end = 32.dp, top = 28.dp, bottom = 20.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Box(
                                Modifier.size(84.dp).clip(RoundedCornerShape(18.dp))
                                    .background(Brush.linearGradient(listOf(Palette.Accent, Palette.AccentSoft.copy(alpha = 0.55f)))),
                                contentAlignment = Alignment.Center,
                            ) { Icon(Icons.Rounded.Inbox, null, tint = MaterialTheme.colorScheme.onPrimary, modifier = Modifier.size(42.dp)) }
                            Spacer(Modifier.width(22.dp))
                            Column(Modifier.weight(1f)) {
                                Text("Tracks pool", style = MaterialTheme.typography.displaySmall)
                                Text(
                                    listOfNotNull(
                                        songsLabel(ordered.size),
                                        p.size?.label,
                                        newCount.takeIf { it > 0 }?.let { "$it new since you last looked" },
                                    ).joinToString(" · "),
                                    style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                Spacer(Modifier.height(4.dp))
                                LiveLine(link)
                            }
                        }
                        Spacer(Modifier.height(22.dp))
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            Button(
                                onClick = { playShuffled(c) { snackbar.showSnackbar(it) } },
                                enabled = ordered.isNotEmpty(),
                                colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.primary),
                            ) {
                                Icon(Icons.Rounded.Shuffle, null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(8.dp))
                                Text(if (server.musikboxServer) "Smart shuffle" else "Shuffle")
                            }
                            OutlinedButton(onClick = { c.player.playSongs(ordered, 0, id, shuffle = false) }, enabled = ordered.isNotEmpty()) {
                                Icon(Icons.Rounded.PlayArrow, null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("Newest first")
                            }
                            DownloadPill(offline, ordered.count { it.id in downloaded }, ordered.size, ordered.count { it.id in pending }) {
                                when {
                                    auto != null -> c.scope.launch { snackbar.showSnackbar("$auto — change it in Downloads") }
                                    offline -> confirmRemoveDl = true
                                    else -> c.library.setOffline(id, true)
                                }
                            }
                            Spacer(Modifier.weight(1f))
                            if (ordered.isNotEmpty()) SearchField(query, { query = it }, "Search the pool", Modifier.width(260.dp))
                        }
                        if (query.isNotBlank() && view == PoolView.All) {
                            Text(
                                if (shown.isEmpty()) "No songs match “${query.trim()}”" else "${songsLabel(shown.size)} of ${ordered.size}",
                                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(top = 10.dp),
                            )
                        }
                        Spacer(Modifier.height(16.dp))
                        PoolViewChips(view, toSort.size, dropped.size) { view = it }
                    }
                }
            }
            when (view) {
                PoolView.All -> Unit
                PoolView.ToSort -> {
                    item(key = "sort-intro") {
                        SortingIntro(toSort.size, settings.poolSortSince in 1L..1L, onAllSorted = c.pool::sortedAll, onOlderToo = c.pool::sortOlderToo)
                    }
                    items(toSort, key = { "t-" + it.id }) { song ->
                        InboxRow(
                            song = song,
                            came = cameLabel(added[song.id], now),
                            isCurrent = player.song?.id == song.id,
                            onPlay = { c.player.playSongs(toSort, toSort.indexOf(song).coerceAtLeast(0), id) },
                            onLike = {
                                c.scope.launch {
                                    if (!song.starred) c.library.toggleStar(song).onFailure { snackbar.showSnackbar("Couldn't reach the server") }
                                }
                            },
                            onAdd = { addTarget = song },
                            onDrop = { dropSongs(c, snackbar, listOf(song)) },
                            menuItems = { songMenu.items(song) },
                        )
                    }
                }
                PoolView.Dropped -> {
                    val list = droppedSongs
                    item(key = "dropped-intro") {
                        Row(Modifier.padding(start = 32.dp, end = 32.dp, top = 16.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                when {
                                    dropped.isEmpty() -> "Nothing dropped. Songs you drop from the pool show here, to bring back."
                                    list == null -> "Looking up ${songsLabel(dropped.size)}…"
                                    else -> "Out of the pool, still on the server. Bring one back and it's in the pool again."
                                },
                                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.weight(1f),
                            )
                            if (dropped.isNotEmpty()) {
                                TextButton(onClick = { c.scope.launch { c.pool.drop(dropped, dropped = false) } }) { Text("Bring all back") }
                            }
                        }
                    }
                    items(list.orEmpty(), key = { "d-" + it.id }) { song ->
                        DroppedRow(song) { c.scope.launch { c.pool.drop(listOf(song.id), dropped = false) } }
                    }
                }
            }
            if (view == PoolView.All) item(key = "table-header") { TrackHeader(Modifier.padding(horizontal = 20.dp)) }
            if (view == PoolView.All && ordered.isEmpty()) {
                item(key = "empty") {
                    Text(
                        if (p.playlist.songCount > 0) "Fetching the pool…" else "Nothing in the pool yet. Songs you download land here.",
                        color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(32.dp),
                    )
                }
            }
            if (view == PoolView.All) groups.forEach { (period, list) ->
                item(key = "h-${period.name}") {
                    val fresh = list.count { TracksPool.isNew(added[it.id], seenAt) }
                    Row(Modifier.padding(start = 32.dp, end = 32.dp, top = 18.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(period.label, style = MaterialTheme.typography.titleMedium)
                        Spacer(Modifier.width(10.dp))
                        Text(
                            songsLabel(list.size) + if (fresh > 0) " · $fresh new" else "",
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                items(list, key = { "s-" + it.id }) { song ->
                    val i = position[song.id] ?: 0
                    TrackRow(
                        song = song,
                        index = i + 1,
                        isCurrent = isSource && player.song?.id == song.id,
                        isPlaying = player.isPlaying,
                        downloaded = song.id in downloaded,
                        onPlay = { c.player.playSongs(ordered, i, id) },
                        menuItems = { songMenu.items(song) },
                        modifier = Modifier.padding(horizontal = 20.dp),
                        isNew = TracksPool.isNew(added[song.id], seenAt),
                    )
                }
            }
        }
        VerticalScrollbar(rememberScrollbarAdapter(listState), Modifier.align(Alignment.CenterEnd).fillMaxHeight())
    }

    if (confirmRemoveDl) {
        ConfirmDialog("Remove download?", "Songs from the pool will no longer be available offline (unless a downloaded playlist has them).", "Remove", { confirmRemoveDl = false }) {
            confirmRemoveDl = false
            c.library.setOffline(id, false)
        }
    }
}

/** Whether new songs show up by themselves, said in a line under the title. */
@Composable
private fun LiveLine(link: PoolEvents.Link) {
    val (text, live) = when (link) {
        PoolEvents.Link.Live -> "New songs appear here as they arrive" to true
        PoolEvents.Link.Connecting -> "Connecting to the server for new songs…" to false
        PoolEvents.Link.Unsupported, PoolEvents.Link.Off -> "New songs appear with each library sync" to false
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        val pulse = if (live) {
            val t = rememberInfiniteTransition()
            t.animateFloat(1f, 0.35f, infiniteRepeatable(tween(1400), RepeatMode.Reverse)).value
        } else 1f
        Box(
            Modifier.size(8.dp).alpha(if (LocalMotion.current) pulse else 1f).clip(RoundedCornerShape(50))
                .background(if (live) LiveGreen else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f)),
        )
        Spacer(Modifier.width(8.dp))
        Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

private val LiveGreen = androidx.compose.ui.graphics.Color(0xFF4CD08A)

/**
 * Plays the pool shuffled: musikbox-server's smart shuffle when the server has one, otherwise
 * the player's own shuffle. [tell] shows a message (the smart shuffle failed, so a plain one plays).
 */
fun playShuffled(c: DesktopContainer, tell: suspend (String) -> Unit) {
    c.scope.launch { c.pool.playShuffled(c.player)?.let { tell(it) } }
}
