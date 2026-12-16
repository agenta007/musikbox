package app.musikbox.desktop.ui

import androidx.compose.foundation.TooltipArea
import androidx.compose.foundation.VerticalScrollbar
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.rememberScrollbarAdapter
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.musikbox.data.ListeningStats
import app.musikbox.data.ListeningStats.Period
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** What this account played, from musikbox-server's play history: the most played, and when. */
@Composable
fun StatsScreen() {
    val c = LocalContainer.current
    val nav = LocalNav.current
    val snackbar = LocalSnackbar.current
    val server by c.server.state.collectAsState()
    var period by remember { mutableStateOf(Period.Month) }
    var stats by remember { mutableStateOf<Result<ListeningStats>?>(null) }
    var attempt by remember { mutableStateOf(0) }
    LaunchedEffect(period, server.musikboxServer, attempt) {
        if (!server.musikboxServer) return@LaunchedEffect
        stats = null
        stats = runCatching { c.server.api.stats(period.key) }
    }
    val scroll = rememberScrollState()

    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize().verticalScroll(scroll).padding(start = 32.dp, end = 32.dp, top = 28.dp, bottom = 40.dp)) {
            Text("Listening stats", style = MaterialTheme.typography.displaySmall)
            val since = stats?.getOrNull()?.historySince
            Text(
                when {
                    !server.musikboxServer -> "Listening stats come from musikbox-server, which keeps a history of what's played. This server doesn't."
                    since != null -> "What you played on this server. The history begins ${dateOf(since)}; before that, only all-time counts."
                    else -> "What you played on this server, counted as songs finish."
                },
                color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 4.dp, bottom = 18.dp),
            )
            if (!server.musikboxServer) return@Column
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Period.entries.forEach { p ->
                    FilterChip(
                        selected = period == p, onClick = { period = p }, label = { Text(p.label) },
                        shape = RoundedCornerShape(50), border = null,
                        colors = FilterChipDefaults.filterChipColors(
                            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                            selectedContainerColor = MaterialTheme.colorScheme.primary,
                            selectedLabelColor = MaterialTheme.colorScheme.onPrimary,
                        ),
                    )
                }
            }
            Spacer(Modifier.height(22.dp))
            val s = stats
            when {
                s == null -> Text("Counting…", color = MaterialTheme.colorScheme.onSurfaceVariant)
                s.isFailure -> Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Couldn't get the stats: ${s.exceptionOrNull()?.message}", color = MaterialTheme.colorScheme.error)
                    TextButton(onClick = { attempt++ }) { Text("Try again") }
                }
                else -> StatsBody(
                    s.getOrThrow(), period,
                    onSong = { id ->
                        c.scope.launch {
                            val songs = c.library.songsById(listOf(id))
                            if (songs.isEmpty()) snackbar.showSnackbar("That song isn't on the server any more")
                            else c.player.playSongs(songs, 0, null)
                        }
                    },
                    onArtist = { name -> nav.go(Screen.Search(name)) },
                )
            }
        }
        VerticalScrollbar(rememberScrollbarAdapter(scroll), Modifier.align(Alignment.CenterEnd).fillMaxHeight())
    }
}

private fun dateOf(unixSeconds: Long): String =
    Instant.ofEpochSecond(unixSeconds).atZone(ZoneId.systemDefault()).format(DateTimeFormatter.ofPattern("d MMMM yyyy"))

@Composable
private fun StatsBody(s: ListeningStats, period: Period, onSong: (String) -> Unit, onArtist: (String) -> Unit) {
    if (s.plays == 0L) {
        Text(
            if (period == Period.All) "Nothing played yet. Plays count once a song has played for a while."
            else "Nothing played in this ${period.label.lowercase()}. Plays count once a song has played for a while.",
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        return
    }
    // The totals, in a sentence rather than a row of big numbers.
    Text(
        "${ListeningStats.playsLabel(s.plays)} · ${ListeningStats.timeLabel(s.minutes)} of music · " +
            "${s.songs} different ${if (s.songs == 1) "song" else "songs"} by ${s.artists} ${if (s.artists == 1) "artist" else "artists"}",
        style = MaterialTheme.typography.titleMedium,
    )
    if (s.buckets.isNotEmpty() && s.buckets.any { it.plays > 0 }) {
        Spacer(Modifier.height(18.dp))
        PlaysChart(s.buckets)
    }
    Spacer(Modifier.height(28.dp))
    Row(horizontalArrangement = Arrangement.spacedBy(40.dp)) {
        Column(Modifier.weight(1.3f)) {
            SectionTitle("Most played songs")
            Spacer(Modifier.height(8.dp))
            s.topSongs.forEachIndexed { i, song ->
                Row(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).clickable { onSong(song.id) }.pointerHoverIcon(PointerIcon.Hand)
                        .padding(horizontal = 6.dp, vertical = 5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("${i + 1}", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.End, modifier = Modifier.width(22.dp))
                    Spacer(Modifier.width(12.dp))
                    CoverArt(song.coverArt, Modifier.size(40.dp), sizePx = 120, seed = song.album, iconSize = 16.dp)
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(song.title, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(song.artist, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    Text(ListeningStats.playsLabel(song.plays), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
        Column(Modifier.weight(1f)) {
            SectionTitle("Most played artists")
            Spacer(Modifier.height(8.dp))
            s.topArtists.forEachIndexed { i, a ->
                Row(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).clickable { onArtist(a.name) }.pointerHoverIcon(PointerIcon.Hand)
                        .padding(horizontal = 6.dp, vertical = 5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("${i + 1}", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.End, modifier = Modifier.width(22.dp))
                    Spacer(Modifier.width(12.dp))
                    CoverArt(a.coverArt, Modifier.size(36.dp), sizePx = 100, shape = RoundedCornerShape(50), seed = a.id, iconSize = 14.dp)
                    Spacer(Modifier.width(12.dp))
                    Text(a.name, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                    Text(ListeningStats.playsLabel(a.plays), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            if (s.topGenres.isNotEmpty()) {
                Spacer(Modifier.height(24.dp))
                SectionTitle("Genres")
                Spacer(Modifier.height(10.dp))
                val most = s.topGenres.maxOf { it.plays }.coerceAtLeast(1)
                s.topGenres.forEach { g ->
                    Row(Modifier.padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(g.name, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.width(120.dp))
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

/** Plays per day or month as bars, the count shown on hover. */
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
private fun PlaysChart(buckets: List<ListeningStats.StatsBucket>) {
    val most = buckets.maxOf { it.plays }.coerceAtLeast(1)
    val labels = remember(buckets) { ListeningStats.sparseLabels(buckets) }
    val accent = MaterialTheme.colorScheme.primary
    Column(Modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth().height(150.dp), verticalAlignment = Alignment.Bottom) {
            buckets.forEach { b ->
                TooltipArea(
                    tooltip = {
                        Text(
                            "${b.label}: ${ListeningStats.playsLabel(b.plays)}", style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.inverseOnSurface,
                            modifier = Modifier.clip(RoundedCornerShape(6.dp)).background(MaterialTheme.colorScheme.inverseSurface).padding(horizontal = 8.dp, vertical = 4.dp),
                        )
                    },
                    modifier = Modifier.weight(1f).fillMaxHeight(),
                ) {
                    Box(Modifier.fillMaxSize().padding(horizontal = 2.dp), contentAlignment = Alignment.BottomCenter) {
                        val frac = if (b.plays == 0L) 0.015f else (b.plays.toFloat() / most).coerceAtLeast(0.04f)
                        Box(
                            Modifier.fillMaxWidth().fillMaxHeight(frac).clip(RoundedCornerShape(topStart = 3.dp, topEnd = 3.dp))
                                .background(if (b.plays == 0L) MaterialTheme.colorScheme.surfaceContainerHighest else accent),
                        )
                    }
                }
            }
        }
        Row(Modifier.fillMaxWidth().padding(top = 6.dp)) {
            labels.forEach { l ->
                Text(
                    l, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1, softWrap = false, textAlign = TextAlign.Center, fontWeight = FontWeight.Normal,
                    overflow = TextOverflow.Visible, modifier = Modifier.weight(1f),
                )
            }
        }
    }
}
