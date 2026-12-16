package app.musikbox.ui.stats

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.musikbox.data.ListeningStats
import app.musikbox.data.ListeningStats.Period
import app.musikbox.ui.LocalAppContainer
import app.musikbox.ui.LocalBottomInset
import app.musikbox.ui.LocalSnackbar
import app.musikbox.ui.components.CoverArt
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** What this account played, from musikbox-server's play history: the most played, and when. */
@Composable
fun StatsScreen(onBack: () -> Unit, onSearch: (String) -> Unit) {
    val container = LocalAppContainer.current
    val snackbar = LocalSnackbar.current
    val scope = rememberCoroutineScope()
    val onServer by container.musikboxServer.collectAsStateWithLifecycle()
    var period by rememberSaveable { mutableStateOf(Period.Month) }
    var stats by remember { mutableStateOf<Result<ListeningStats>?>(null) }
    var attempt by remember { mutableIntStateOf(0) }
    LaunchedEffect(period, onServer, attempt) {
        if (!onServer) return@LaunchedEffect
        stats = null
        stats = runCatching { container.serverApi.stats(period.key) }
    }

    Column(Modifier.fillMaxSize()) {
        Row(Modifier.statusBarsPadding().height(56.dp).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back") }
            Text("Listening stats", style = MaterialTheme.typography.titleMedium)
        }
        val s = stats?.getOrNull()
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = LocalBottomInset.current + 24.dp)) {
            item(key = "intro") {
                Column(Modifier.padding(horizontal = 20.dp)) {
                    Text(
                        when {
                            !onServer -> "Listening stats come from musikbox-server, which keeps a history of what's played. This server doesn't."
                            s?.historySince != null -> "What you played on this server. The history begins ${dateOf(s.historySince!!)}; before that, only all-time counts."
                            else -> "What you played on this server, counted as songs finish."
                        },
                        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (onServer) {
                        Spacer(Modifier.height(12.dp))
                        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Period.entries.forEach { p ->
                                FilterChip(selected = period == p, onClick = { period = p }, label = { Text(p.label) }, shape = RoundedCornerShape(50))
                            }
                        }
                        Spacer(Modifier.height(16.dp))
                    }
                }
            }
            if (!onServer) return@LazyColumn
            val result = stats
            when {
                result == null -> item(key = "wait") { Text("Counting…", color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = 20.dp)) }
                result.isFailure -> item(key = "error") {
                    Column(Modifier.padding(horizontal = 20.dp)) {
                        Text("Couldn't get the stats: ${result.exceptionOrNull()?.message}", color = MaterialTheme.colorScheme.error)
                        TextButton(onClick = { attempt++ }) { Text("Try again") }
                    }
                }
                s == null || s.plays == 0L -> item(key = "none") {
                    Text(
                        if (period == Period.All) "Nothing played yet. Plays count once a song has played for a while."
                        else "Nothing played in this ${period.label.lowercase()}. Plays count once a song has played for a while.",
                        color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = 20.dp),
                    )
                }
                else -> {
                    item(key = "totals") {
                        Column(Modifier.padding(horizontal = 20.dp)) {
                            Text(
                                "${ListeningStats.playsLabel(s.plays)} · ${ListeningStats.timeLabel(s.minutes)} of music",
                                style = MaterialTheme.typography.titleMedium,
                            )
                            Text(
                                "${s.songs} different ${if (s.songs == 1) "song" else "songs"} by ${s.artists} ${if (s.artists == 1) "artist" else "artists"}",
                                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            if (s.buckets.any { it.plays > 0 }) {
                                Spacer(Modifier.height(16.dp))
                                PlaysChart(s.buckets)
                            }
                        }
                    }
                    item(key = "songs-title") { Title("Most played songs") }
                    itemsIndexed(s.topSongs, key = { _, t -> "s-" + t.id }) { i, song ->
                        Row(
                            Modifier.fillMaxWidth().clickable {
                                scope.launch {
                                    val found = container.library.songsById(listOf(song.id))
                                    if (found.isEmpty()) snackbar.showSnackbar("That song isn't on the server any more")
                                    else container.player.playSongs(found, 0, null, shuffle = false)
                                }
                            }.padding(horizontal = 20.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text("${i + 1}", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.End, modifier = Modifier.width(22.dp))
                            Spacer(Modifier.width(12.dp))
                            CoverArt(song.coverArt, Modifier.size(44.dp), sizePx = 120, shape = RoundedCornerShape(6.dp), iconSize = 16.dp, seed = song.album)
                            Spacer(Modifier.width(12.dp))
                            Column(Modifier.weight(1f)) {
                                Text(song.title, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(song.artist, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                            Text(ListeningStats.playsLabel(song.plays), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                    item(key = "artists-title") { Title("Most played artists") }
                    itemsIndexed(s.topArtists, key = { _, a -> "a-" + a.id }) { i, a ->
                        Row(
                            Modifier.fillMaxWidth().clickable { onSearch(a.name) }.padding(horizontal = 20.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text("${i + 1}", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.End, modifier = Modifier.width(22.dp))
                            Spacer(Modifier.width(12.dp))
                            CoverArt(a.coverArt, Modifier.size(40.dp), sizePx = 100, shape = RoundedCornerShape(50), iconSize = 14.dp, seed = a.id)
                            Spacer(Modifier.width(12.dp))
                            Text(a.name, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                            Text(ListeningStats.playsLabel(a.plays), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                    if (s.topGenres.isNotEmpty()) {
                        item(key = "genres") {
                            Title("Genres")
                            val most = s.topGenres.maxOf { it.plays }.coerceAtLeast(1)
                            Column(Modifier.padding(horizontal = 20.dp)) {
                                s.topGenres.forEach { g ->
                                    Row(Modifier.padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                                        Text(g.name, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.width(110.dp))
                                        Box(Modifier.weight(1f).height(10.dp)) {
                                            Box(
                                                Modifier.fillMaxWidth(g.plays.toFloat() / most).fillMaxHeight().clip(RoundedCornerShape(50))
                                                    .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.75f)),
                                            )
                                        }
                                        Text("${g.plays}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.End, modifier = Modifier.widthIn(min = 36.dp))
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun dateOf(unixSeconds: Long): String =
    Instant.ofEpochSecond(unixSeconds).atZone(ZoneId.systemDefault()).format(DateTimeFormatter.ofPattern("d MMMM yyyy"))

@Composable
private fun Title(text: String) {
    Text(text, style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 24.dp, bottom = 6.dp))
}

/** Plays per day or month as bars; the counts are read out for screen readers. */
@Composable
private fun PlaysChart(buckets: List<ListeningStats.StatsBucket>) {
    val most = buckets.maxOf { it.plays }.coerceAtLeast(1)
    val labels = remember(buckets) { ListeningStats.sparseLabels(buckets, most = 5) }
    val accent = MaterialTheme.colorScheme.primary
    val empty = MaterialTheme.colorScheme.surfaceContainerHighest
    val said = remember(buckets) { buckets.filter { it.plays > 0 }.joinToString(", ") { "${it.label}: ${ListeningStats.playsLabel(it.plays)}" } }
    Column(Modifier.fillMaxWidth().semantics { contentDescription = said }) {
        Row(Modifier.fillMaxWidth().height(120.dp), verticalAlignment = Alignment.Bottom) {
            buckets.forEach { b ->
                Box(Modifier.weight(1f).fillMaxHeight().padding(horizontal = 1.5.dp), contentAlignment = Alignment.BottomCenter) {
                    val frac = if (b.plays == 0L) 0.02f else (b.plays.toFloat() / most).coerceAtLeast(0.05f)
                    Box(
                        Modifier.fillMaxWidth().fillMaxHeight(frac).clip(RoundedCornerShape(topStart = 3.dp, topEnd = 3.dp))
                            .background(if (b.plays == 0L) empty else accent),
                    )
                }
            }
        }
        Row(Modifier.fillMaxWidth().padding(top = 4.dp)) {
            labels.forEach { l ->
                Text(
                    l, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1, softWrap = false, textAlign = TextAlign.Center, overflow = TextOverflow.Visible, modifier = Modifier.weight(1f),
                )
            }
        }
    }
}
