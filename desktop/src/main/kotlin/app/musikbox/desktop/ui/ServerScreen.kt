package app.musikbox.desktop.ui

import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollbarAdapter
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowDownward
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Replay
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.VerticalAlignTop
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.musikbox.data.TracksPool
import app.musikbox.data.remote.ServerItem
import app.musikbox.data.remote.UserDto
import app.musikbox.desktop.data.toSong
import app.musikbox.ui.components.songsLabel
import coil3.compose.AsyncImage
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

private enum class ServerTab(val label: String) {
    Overview("Overview"), Approve("To approve"), Downloads("Downloads"), Pool("Tracks pool"), Users("Users"), Log("Log"),
}

/** Something fetched from the server, fetched again by [reload]. */
private class Remote<T> {
    var value by mutableStateOf<T?>(null)
    var error by mutableStateOf<String?>(null)
    var round by mutableIntStateOf(0)
    fun reload() { round++ }
}

@Composable
private fun <T> remote(everyMs: Long? = null, load: suspend () -> T): Remote<T> {
    val r = remember { Remote<T>() }
    LaunchedEffect(r.round) {
        while (true) {
            runCatching { load() }
                .onSuccess { r.value = it; r.error = null }
                .onFailure { r.error = it.message ?: "The server didn't answer" }
            delay(everyMs ?: return@LaunchedEffect)
        }
    }
    return r
}

/**
 * Runs [block] on the server, then [after]; says what the block returned when that's text, else
 * [done], or the server's error.
 */
@Composable
private fun rememberAct(): (done: String?, after: () -> Unit, block: suspend () -> Any?) -> Unit {
    val scope = rememberCoroutineScope()
    val snackbar = LocalSnackbar.current
    val server = LocalContainer.current.server
    return { done, after, block ->
        scope.launch {
            runCatching { block() }
                .onSuccess { said -> after(); server.refreshNow(); ((said as? String) ?: done)?.let { snackbar.showSnackbar(it) } }
                .onFailure { snackbar.showSnackbar(it.message ?: "The server didn't answer") }
        }
    }
}

@Composable
fun ServerScreen() {
    val c = LocalContainer.current
    val access by c.server.state.collectAsState()
    val settings by c.settings.state.collectAsState()
    var tab by remember { mutableStateOf(ServerTab.Overview) }

    Column(Modifier.fillMaxSize().padding(start = 32.dp, end = 32.dp, top = 28.dp)) {
        Text("Server", style = MaterialTheme.typography.displaySmall)
        Text(
            if (access.canManage) "musikbox-server ${access.version.orEmpty()} at ${settings.serverUrl.orEmpty()}, as ${settings.username.orEmpty()}"
            else "This section is for admins of a musikbox-server.",
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 4.dp, bottom = 16.dp),
        )
        if (!access.canManage) return@Column
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ServerTab.entries.forEach { t ->
                FilterChip(
                    selected = tab == t, onClick = { tab = t },
                    label = { Text(if (t == ServerTab.Approve && access.pending > 0) "${t.label} ${access.pending}" else t.label) },
                    shape = RoundedCornerShape(50), border = null,
                    colors = FilterChipDefaults.filterChipColors(
                        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                        selectedContainerColor = MaterialTheme.colorScheme.primary,
                        selectedLabelColor = MaterialTheme.colorScheme.onPrimary,
                    ),
                )
            }
        }
        Spacer(Modifier.height(12.dp))
        Box(Modifier.weight(1f).fillMaxWidth()) {
            when (tab) {
                ServerTab.Overview -> OverviewTab(onOpen = { tab = it })
                ServerTab.Approve -> ApproveTab()
                ServerTab.Downloads -> DownloadsTab()
                ServerTab.Pool -> PoolTab()
                ServerTab.Users -> UsersTab()
                ServerTab.Log -> LogTab()
            }
        }
    }
}

/** A scrolling column with the app's scrollbar. */
@Composable
private fun Scrolling(content: LazyListScope.() -> Unit) {
    val state = rememberLazyListState()
    Box(Modifier.fillMaxSize()) {
        LazyColumn(state = state, contentPadding = PaddingValues(top = 8.dp, bottom = 40.dp), modifier = Modifier.fillMaxSize(), content = content)
        VerticalScrollbar(rememberScrollbarAdapter(state), Modifier.align(Alignment.CenterEnd).fillMaxHeight())
    }
}

@Composable
private fun Problem(text: String, onRetry: (() -> Unit)? = null) {
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(MaterialTheme.colorScheme.error.copy(alpha = 0.12f)).padding(14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Rounded.WarningAmber, null, tint = MaterialTheme.colorScheme.error)
        Spacer(Modifier.width(12.dp))
        Text(text, Modifier.weight(1f))
        onRetry?.let { TextButton(onClick = it) { Text("Try again") } }
    }
}

@Composable
private fun Loading() {
    Box(Modifier.fillMaxWidth().padding(top = 40.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
}

@Composable
private fun Muted(text: String, modifier: Modifier = Modifier) {
    Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = modifier)
}

private val clock = DateTimeFormatter.ofPattern("HH:mm:ss")
private val day = DateTimeFormatter.ofPattern("d MMM yyyy")

/** "4 min ago", or the date for anything older than a day. */
private fun since(epochSec: Long): String {
    val ms = System.currentTimeMillis() - epochSec * 1000
    return if (ms < 86_400_000) ago(ms) else Instant.ofEpochSecond(epochSec).atZone(ZoneId.systemDefault()).format(day)
}

// ---- overview

@Composable
private fun OverviewTab(onOpen: (ServerTab) -> Unit) {
    val c = LocalContainer.current
    val status = remote(everyMs = 15_000) { c.server.api.status() }
    val act = rememberAct()
    var link by remember { mutableStateOf("") }
    val s = status.value
    Scrolling {
        status.error?.let { e -> item { Problem(e, status::reload); Spacer(Modifier.height(12.dp)) } }
        if (s == null) { if (status.error == null) item { Loading() }; return@Scrolling }
        s.error?.let { item { Problem("The server's last problem: $it"); Spacer(Modifier.height(12.dp)) } }
        item {
            val releases = s.count("release", "pending")
            val suggestions = s.count("suggestion", "pending")
            OverviewLine(
                when {
                    releases + suggestions == 0 -> "Nothing is waiting for you."
                    else -> listOfNotNull(
                        "$releases new release${if (releases == 1) "" else "s"}".takeIf { releases > 0 },
                        "$suggestions suggestion${if (suggestions == 1) "" else "s"}".takeIf { suggestions > 0 },
                    ).joinToString(" and ") + " waiting for you."
                },
                "Review", enabled = releases + suggestions > 0,
            ) { onOpen(ServerTab.Approve) }
            OverviewLine(
                if (s.queue == 0) "No downloads in the queue." else "${s.queue} download${if (s.queue == 1) "" else "s"} in the queue.",
                "Open", enabled = true,
            ) { onOpen(ServerTab.Downloads) }
            OverviewLine(
                s.scan?.let { "The library has ${"%,d".format(it.files)} files, read ${since(it.at)}." } ?: "The library hasn't been read yet.",
                "Read the folders now", enabled = true,
            ) { act("Reading the music folders…", status::reload) { c.server.api.scan() } }
            OverviewLine(
                buildString {
                    append("Following ${s.artists.total} artists")
                    s.lastReleases?.takeIf { it > 0 }?.let { append(", new releases checked ${since(it)}") }
                    append(".")
                },
                "Look for new music now", enabled = true,
            ) { act("Looking for new releases and suggestions…", status::reload) { c.server.api.check() } }
            s.freeGb?.let { free ->
                val low = s.minFreeGb != null && free <= s.minFreeGb!!
                Text(
                    if (low) "Only $free GB free: downloads wait until there's more than ${s.minFreeGb} GB."
                    else "$free GB free for downloads.",
                    color = if (low) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(vertical = 10.dp),
                )
            }
        }
        item {
            Spacer(Modifier.height(18.dp))
            SectionTitle("Download a link")
            Muted("A YouTube, Bandcamp or SoundCloud song, album or playlist. It goes into the tracks pool.", Modifier.padding(top = 2.dp, bottom = 10.dp))
            val send = {
                val url = link.trim()
                if (url.isNotEmpty()) act(null, { link = "" }) {
                    val added = c.server.api.addLink(url)
                    "Downloading ${added.name.ifBlank { "the link" }}: ${songsLabel(added.tracks)}"
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Row(
                    Modifier.widthIn(max = 560.dp).weight(1f, fill = false).fillMaxWidth().height(40.dp).clip(RoundedCornerShape(10.dp))
                        .background(MaterialTheme.colorScheme.surfaceContainerHigh).padding(horizontal = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(Icons.Rounded.Link, null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Box(Modifier.weight(1f)) {
                        if (link.isEmpty()) Muted("https://…")
                        BasicTextField(
                            link, { link = it }, singleLine = true,
                            textStyle = MaterialTheme.typography.bodyMedium.copy(color = MaterialTheme.colorScheme.onSurface),
                            cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Go),
                            keyboardActions = KeyboardActions(onGo = { send() }),
                            modifier = Modifier.fillMaxWidth().tracksTextFocus(),
                        )
                    }
                }
                Spacer(Modifier.width(10.dp))
                Button(onClick = send, enabled = link.isNotBlank()) { Text("Download") }
            }
        }
    }
}

@Composable
private fun OverviewLine(text: String, action: String, enabled: Boolean, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(text, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
        TextButton(onClick = onClick, enabled = enabled) { Text(action) }
    }
}

// ---- releases and suggestions to approve

@Composable
private fun ApproveTab() {
    val c = LocalContainer.current
    val items = remote { c.server.api.items(statuses = listOf("pending")) }
    val act = rememberAct()
    var kind by remember { mutableStateOf<String?>(null) }
    val all = items.value
    Scrolling {
        items.error?.let { e -> item { Problem(e, items::reload) } }
        if (all == null) { if (items.error == null) item { Loading() }; return@Scrolling }
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(bottom = 8.dp)) {
                listOf(null to "All ${all.size}", "release" to "New releases", "suggestion" to "Suggestions").forEach { (k, label) ->
                    FilterChip(
                        selected = kind == k, onClick = { kind = k }, label = { Text(label) }, shape = RoundedCornerShape(50),
                        colors = FilterChipDefaults.filterChipColors(selectedContainerColor = MaterialTheme.colorScheme.primaryContainer),
                    )
                }
            }
        }
        val shown = all.filter { kind == null || it.kind == kind }
        if (shown.isEmpty()) item {
            Muted(
                "Nothing is waiting. New releases from the artists on the server, and suggestions from what you listen to, show up here.",
                Modifier.padding(vertical = 20.dp),
            )
        }
        items(shown, key = { it.id }) { item ->
            ItemRow(item) {
                Button(onClick = { act("Downloading ${item.title}", items::reload) { c.server.api.decide(item.id, "approve") } }) { Text("Download") }
                TextButton(onClick = { act(null, items::reload) { c.server.api.decide(item.id, "skip") } }) { Text("Skip") }
                if (item.kind == "suggestion") {
                    TextButton(onClick = { act("${item.artist} won't be suggested again", items::reload) { c.server.api.decide(item.id, "block") } }) {
                        Text("Not this artist")
                    }
                }
            }
        }
    }
}

@Composable
private fun ItemRow(item: ServerItem, details: String? = null, progress: Float? = null, actions: @Composable () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(56.dp).clip(RoundedCornerShape(8.dp)).background(placeholderBrush(item.artist + item.title))) {
            item.cover?.let { AsyncImage(model = it, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize()) }
        }
        Spacer(Modifier.width(16.dp))
        Column(Modifier.weight(1f)) {
            Text(item.title, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                listOfNotNull(item.artist, item.releaseType, item.date?.take(10)).joinToString(" · "),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1,
            )
            (details ?: item.reason)?.let {
                Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
            item.error?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error, maxLines = 2) }
            progress?.let {
                LinearProgressIndicator(
                    progress = { it },
                    modifier = Modifier.padding(top = 6.dp).fillMaxWidth(0.6f).height(3.dp).clip(RoundedCornerShape(2.dp)),
                    drawStopIndicator = {},
                )
            }
        }
        Spacer(Modifier.width(12.dp))
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) { actions() }
    }
}

// ---- the download queue

@Composable
private fun DownloadsTab() {
    val c = LocalContainer.current
    val queue = remote(everyMs = 5_000) { c.server.api.queue() }
    val act = rememberAct()
    val q = queue.value
    Scrolling {
        queue.error?.let { e -> item { Problem(e, queue::reload) } }
        if (q == null) { if (queue.error == null) item { Loading() }; return@Scrolling }
        item { SectionTitle("In the queue") }
        if (q.queue.isEmpty()) item { Muted("Nothing is downloading.", Modifier.padding(vertical = 10.dp)) }
        itemsIndexed(q.queue, key = { _, it -> "q${it.id}" }) { i, item ->
            val total = item.tracksTotal
            ItemRow(
                item,
                details = when {
                    item.status == "fetching" && total > 0 -> "Downloading · ${item.tracksDone} of ${songsLabel(total)}"
                    item.status == "fetching" -> "Downloading"
                    else -> "Waiting"
                },
                progress = if (item.status == "fetching" && total > 0) item.tracksDone / total.toFloat() else null,
            ) {
                if (i > 0) {
                    IconButton(onClick = { act(null, queue::reload) { c.server.api.move(item.id, "top") } }) { Icon(Icons.Rounded.VerticalAlignTop, "Move to the top") }
                    IconButton(onClick = { act(null, queue::reload) { c.server.api.move(item.id, "up") } }) { Icon(Icons.Rounded.ArrowUpward, "Move up") }
                }
                if (i < q.queue.lastIndex) {
                    IconButton(onClick = { act(null, queue::reload) { c.server.api.move(item.id, "down") } }) { Icon(Icons.Rounded.ArrowDownward, "Move down") }
                }
            }
        }
        item { Spacer(Modifier.height(18.dp)); SectionTitle("Finished") }
        if (q.history.isEmpty()) item { Muted("Nothing has been downloaded yet.", Modifier.padding(vertical = 10.dp)) }
        items(q.history, key = { "h${it.id}" }) { item ->
            ItemRow(
                item,
                details = when (item.status) {
                    "done" -> "Downloaded ${songsLabel(item.tracksDone)}"
                    "partial" -> "${item.tracksDone} of ${songsLabel(item.tracksTotal)} downloaded"
                    else -> "Didn't download"
                },
            ) {
                if (item.status != "done") {
                    IconButton(onClick = { act("Trying ${item.title} again", queue::reload) { c.server.api.retry(item.id) } }) { Icon(Icons.Rounded.Replay, "Try again") }
                }
                IconButton(onClick = { act(null, queue::reload) { c.server.api.forget(item.id) } }) { Icon(Icons.Rounded.Close, "Remove from the list") }
            }
        }
    }
}

// ---- the tracks pool

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PoolTab() {
    val c = LocalContainer.current
    val nav = LocalNav.current
    val preview = remote { c.server.api.shufflePreview() }
    val playlists by c.library.playlists.collectAsState()
    val pool = TracksPool.find(playlists) { it.name }
    val act = rememberAct()
    val p = preview.value
    Scrolling {
        preview.error?.let { e -> item { Problem(e, preview::reload) } }
        if (p == null) { if (preview.error == null) item { Loading() }; return@Scrolling }
        item {
            Text(
                "${songsLabel(p.total)} in the pool. The smart shuffle plays them in genre runs, keeps an artist from coming back " +
                    "too soon, and mixes in songs you haven't heard.",
                style = MaterialTheme.typography.bodyLarge, modifier = Modifier.widthIn(max = 720.dp),
            )
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.padding(vertical = 14.dp)) {
                Button(
                    onClick = {
                        act(null, {}) {
                            val shuffled = c.server.api.poolShuffle()
                            val id = shuffled.playlist ?: pool?.id ?: error("The server has no pool playlist")
                            val songs = c.library.tracksNow(id).ifEmpty { c.api.getPlaylist(id).entry.map { it.toSong() } }
                            val byId = songs.associateBy { it.id }
                            c.player.playSongs(shuffled.songs.mapNotNull { byId[it] }, 0, id, shuffle = false)
                        }
                    },
                    enabled = p.total > 0, colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.primary),
                ) {
                    Icon(Icons.Rounded.PlayArrow, null); Spacer(Modifier.width(6.dp)); Text("Play the smart shuffle")
                }
                pool?.let { OutlinedButton(onClick = { nav.go(Screen.Playlist(it.id)) }) { Text("Open the pool") } }
                IconButton(onClick = preview::reload) { Icon(Icons.Rounded.Refresh, "Shuffle again") }
            }
        }
        if (p.runs.isNotEmpty()) item {
            SectionTitle("How it starts")
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 10.dp, bottom = 16.dp)) {
                p.runs.forEach { r ->
                    Row(
                        Modifier.clip(RoundedCornerShape(50)).background(familyColor(r.family).copy(alpha = 0.22f)).padding(horizontal = 12.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(Modifier.size(8.dp).clip(RoundedCornerShape(50)).background(familyColor(r.family)))
                        Spacer(Modifier.width(8.dp))
                        Text("${r.name} · ${r.len}", style = MaterialTheme.typography.labelLarge)
                    }
                }
            }
        }
        itemsIndexed(p.first) { i, s ->
            Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("${i + 1}", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.width(36.dp))
                Box(Modifier.size(8.dp).clip(RoundedCornerShape(50)).background(familyColor(p.runs.firstOrNull { i >= it.start && i < it.start + it.len }?.family.orEmpty())))
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(s.title, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text("${s.artist} · ${s.genre}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
                }
                if (s.starred) Icon(Icons.Rounded.Star, "Liked", tint = LikedGold, modifier = Modifier.size(16.dp))
                Text(
                    if (s.plays == 0) "new" else "${s.plays} play${if (s.plays == 1) "" else "s"}",
                    style = MaterialTheme.typography.bodySmall,
                    color = if (s.plays == 0) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.width(72.dp).padding(start = 12.dp),
                )
            }
        }
    }
}

/** A steady colour per genre family, as the dashboard's runs. */
private fun familyColor(family: String): Color {
    if (family.isEmpty()) return Color(0xFF6E6E80)
    val hue = ((family.hashCode() % 360) + 360) % 360
    return Color.hsl(hue.toFloat(), 0.55f, 0.58f)
}

// ---- users

@Composable
private fun UsersTab() {
    val c = LocalContainer.current
    val settings by c.settings.state.collectAsState()
    val users = remote { c.api.getUsers() }
    val act = rememberAct()
    var adding by remember { mutableStateOf(false) }
    var passwordFor by remember { mutableStateOf<UserDto?>(null) }
    var removing by remember { mutableStateOf<UserDto?>(null) }
    val me = settings.username.orEmpty()
    val list = users.value
    Scrolling {
        users.error?.let { e -> item { Problem(e, users::reload) } }
        item {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(bottom = 6.dp)) {
                Muted("Accounts sign in to musikbox and other music apps with their name and password.", Modifier.weight(1f))
                Button(onClick = { adding = true }) { Text("Add an account") }
            }
        }
        if (list == null) { if (users.error == null) item { Loading() }; return@Scrolling }
        items(list, key = { it.username }) { u ->
            val self = u.username.equals(me, ignoreCase = true)
            Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(
                    Modifier.size(40.dp).clip(RoundedCornerShape(50)).background(placeholderBrush(u.username)),
                    contentAlignment = Alignment.Center,
                ) { Text(u.username.take(1).uppercase(), style = MaterialTheme.typography.titleMedium) }
                Spacer(Modifier.width(14.dp))
                Column(Modifier.weight(1f)) {
                    Text(if (self) "${u.username} (you)" else u.username, style = MaterialTheme.typography.titleMedium)
                    Text(
                        listOfNotNull(
                            if (u.adminRole) "Admin: runs the server" else "Listens",
                            u.email?.takeIf { it.isNotBlank() },
                        ).joinToString(" · "),
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (!self) {
                    TextButton(onClick = {
                        act(if (u.adminRole) "${u.username} is no longer an admin" else "${u.username} is an admin now", users::reload) {
                            c.api.updateUser(u.username, admin = !u.adminRole)
                        }
                    }) { Text(if (u.adminRole) "Remove admin" else "Make admin") }
                }
                TextButton(onClick = { passwordFor = u }) { Text("New password") }
                if (!self) TextButton(onClick = { removing = u }) { Text("Remove", color = MaterialTheme.colorScheme.error) }
            }
        }
    }
    if (adding) AccountDialog(
        title = "Add an account", withName = true, withAdmin = true, confirm = "Add",
        onDismiss = { adding = false },
    ) { name, password, admin ->
        act("Added $name", { adding = false; users.reload() }) { c.api.createUser(name, password, admin) }
    }
    passwordFor?.let { u ->
        AccountDialog(
            title = "New password for ${u.username}", withName = false, withAdmin = false, confirm = "Change",
            onDismiss = { passwordFor = null },
        ) { _, password, _ ->
            act("${u.username}'s password is changed", { passwordFor = null }) { c.api.updateUser(u.username, password = password) }
        }
    }
    removing?.let { u ->
        AlertDialog(
            onDismissRequest = { removing = null },
            title = { Text("Remove ${u.username}?") },
            text = { Text("Their playlists, likes and play counts on this server are removed too. Their music apps can't sign in any more.") },
            confirmButton = {
                TextButton(onClick = { act("Removed ${u.username}", { removing = null; users.reload() }) { c.api.deleteUser(u.username) } }) {
                    Text("Remove", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = { TextButton(onClick = { removing = null }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun AccountDialog(
    title: String,
    withName: Boolean,
    withAdmin: Boolean,
    confirm: String,
    onDismiss: () -> Unit,
    onConfirm: (name: String, password: String, admin: Boolean) -> Unit,
) {
    var name by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var again by remember { mutableStateOf("") }
    var admin by remember { mutableStateOf(false) }
    val mismatch = again.isNotEmpty() && again != password
    val ready = (!withName || name.isNotBlank()) && password.isNotEmpty() && password == again
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                if (withName) OutlinedTextField(name, { name = it.trim() }, label = { Text("Name") }, singleLine = true, modifier = Modifier.tracksTextFocus())
                OutlinedTextField(
                    password, { password = it }, label = { Text("Password") }, singleLine = true,
                    visualTransformation = PasswordVisualTransformation(), modifier = Modifier.tracksTextFocus(),
                )
                OutlinedTextField(
                    again, { again = it }, label = { Text("The password again") }, singleLine = true, isError = mismatch,
                    supportingText = if (mismatch) ({ Text("The two passwords differ") }) else null,
                    visualTransformation = PasswordVisualTransformation(), modifier = Modifier.tracksTextFocus(),
                )
                if (withAdmin) Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(admin, { admin = it })
                    Text("Admin: may run the server, approve downloads and manage accounts")
                }
            }
        },
        confirmButton = { TextButton(onClick = { onConfirm(name, password, admin) }, enabled = ready) { Text(confirm) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

// ---- the server's log

@Composable
private fun LogTab() {
    val c = LocalContainer.current
    val lines = remember { mutableStateListOf<app.musikbox.data.remote.LogLine>() }
    var error by remember { mutableStateOf<String?>(null) }
    val state = rememberLazyListState()
    LaunchedEffect(Unit) {
        while (true) {
            runCatching { c.server.api.log(lines.lastOrNull()?.seq ?: 0) }
                .onSuccess { new ->
                    error = null
                    if (new.isNotEmpty()) {
                        val atEnd = !state.canScrollForward
                        lines.addAll(new)
                        if (lines.size > 2_000) lines.removeRange(0, lines.size - 2_000)
                        if (atEnd) state.scrollToItem(lines.lastIndex)
                    }
                }
                .onFailure { error = it.message ?: "The server didn't answer" }
            delay(4_000)
        }
    }
    Column(Modifier.fillMaxSize()) {
        error?.let { Problem(it) }
        Box(Modifier.weight(1f).fillMaxWidth().padding(top = 4.dp, bottom = 16.dp).clip(RoundedCornerShape(12.dp)).background(MaterialTheme.colorScheme.surfaceContainerLow)) {
            LazyColumn(state = state, contentPadding = PaddingValues(14.dp), modifier = Modifier.fillMaxSize()) {
                if (lines.isEmpty()) item { Muted("Nothing logged yet.") }
                items(lines, key = { it.seq }) { l ->
                    val color = when (l.level.lowercase()) {
                        "error" -> MaterialTheme.colorScheme.error
                        "warn", "warning" -> Color(0xFFFFC145)
                        else -> MaterialTheme.colorScheme.onSurface
                    }
                    Row(Modifier.padding(vertical = 2.dp)) {
                        Text(
                            Instant.ofEpochSecond(l.at).atZone(ZoneId.systemDefault()).format(clock),
                            style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                            color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.width(76.dp),
                        )
                        Text(
                            // "musikbox::watch" -> "watch"; the server's own lines -> "server".
                            l.source.substringAfterLast("::").replace("musikbox_server", "server"),
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.width(84.dp), maxLines = 1, overflow = TextOverflow.Ellipsis,
                        )
                        Text(l.text, style = MaterialTheme.typography.bodySmall, color = color)
                    }
                }
            }
            VerticalScrollbar(rememberScrollbarAdapter(state), Modifier.align(Alignment.CenterEnd).fillMaxHeight())
        }
    }
}
