package app.musikbox.desktop.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.PlaylistAdd
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.automirrored.rounded.VolumeDown
import androidx.compose.material.icons.automirrored.rounded.VolumeOff
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.Bedtime
import androidx.compose.material.icons.rounded.Devices
import androidx.compose.material.icons.rounded.Radio
import androidx.compose.material.icons.rounded.QueryStats
import androidx.compose.material.icons.rounded.Equalizer
import androidx.compose.material.icons.rounded.CloseFullscreen
import androidx.compose.material.icons.rounded.OpenInFull
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Repeat
import androidx.compose.material.icons.rounded.RepeatOne
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.StarBorder
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.musikbox.desktop.player.Repeat
import app.musikbox.desktop.player.SleepTimer
import app.musikbox.ui.components.formatTrackTime
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@Composable
fun PlayerBar(queueOpen: Boolean, onToggleQueue: () -> Unit) {
    val c = LocalContainer.current
    val nav = LocalNav.current
    val player = c.player
    val state by player.state.collectAsState()
    val position by rememberPlayhead()
    val radio = state.radio
    val station = radio?.station
    // While a station plays, the bar shows it; the song queue waits underneath.
    val song = if (radio != null) null else state.song
    val tint by rememberArtworkColor(station?.logo ?: c.library.coverUrl(song?.coverArt, 300), MaterialTheme.colorScheme.primary)
    var addTarget by remember { mutableStateOf(false) }
    var dragFraction by remember { mutableStateOf<Float?>(null) }

    Column(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceContainerLow)) {
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        Row(Modifier.fillMaxWidth().height(88.dp).padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
            // Now playing
            Row(Modifier.weight(0.3f), verticalAlignment = Alignment.CenterVertically) {
                if (station != null) {
                    StationLogo(station.name, station.logo, Modifier.size(56.dp).clickable { nav.go(Screen.Radio) }.pointerHoverIcon(PointerIcon.Hand))
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f, fill = false)) {
                        Text(
                            station.name, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.clickable { nav.go(Screen.Radio) }.pointerHoverIcon(PointerIcon.Hand),
                        )
                        Text(
                            state.error ?: radio.streamTitle ?: "Live radio · ${radio.title}", style = MaterialTheme.typography.bodySmall,
                            color = if (state.error != null) Palette.Danger else MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1, overflow = TextOverflow.Ellipsis,
                        )
                    }
                    val settings by c.settings.state.collectAsState()
                    FavoriteButton(station.id in settings.radioFavorites, {
                        c.settings.update { it.copy(radioFavorites = app.musikbox.radio.toggledFavorite(it.radioFavorites, station.id)) }
                    }, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                } else if (song != null) {
                    CoverArt(
                        song.coverArt,
                        Modifier.size(56.dp).clickable { nav.go(Screen.NowPlaying) }.pointerHoverIcon(PointerIcon.Hand),
                        sizePx = 160, seed = song.albumId,
                    )
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f, fill = false)) {
                        Text(
                            song.title, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.clickable { nav.go(Screen.NowPlaying) }.pointerHoverIcon(PointerIcon.Hand),
                        )
                        Text(
                            song.artist.orEmpty(), style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        )
                    }
                    StarButton(song.id, song.starred)
                    IconButton(onClick = { addTarget = true }) {
                        Icon(Icons.AutoMirrored.Rounded.PlaylistAdd, "Add to playlist", tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(20.dp))
                    }
                }
            }

            // Transport + seek
            Column(Modifier.weight(0.4f).widthIn(max = 640.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Toggle(Icons.Rounded.Shuffle, "Shuffle", state.shuffle && radio == null, tint) { if (radio == null) player.toggleShuffle() }
                    val hasPrevious = if (radio != null) radio.index > 0 else state.hasPrevious
                    val hasNext = if (radio != null) radio.index < radio.stations.lastIndex else state.hasNext
                    IconButton(onClick = player::previous, enabled = hasPrevious) {
                        Icon(Icons.Rounded.SkipPrevious, if (radio != null) "Previous station" else "Previous", Modifier.size(28.dp))
                    }
                    Box(
                        Modifier.size(42.dp).clip(CircleShape).background(Color.White)
                            .clickable(enabled = song != null || station != null, onClick = player::togglePlay).pointerHoverIcon(PointerIcon.Hand),
                        contentAlignment = Alignment.Center,
                    ) {
                        if (state.buffering) {
                            CircularProgressIndicator(Modifier.size(18.dp), color = Color.Black, strokeWidth = 2.dp)
                        } else {
                            Icon(
                                if (state.isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                                if (state.isPlaying) "Pause" else "Play", tint = Color.Black, modifier = Modifier.size(26.dp),
                            )
                        }
                    }
                    IconButton(onClick = player::next, enabled = hasNext) {
                        Icon(Icons.Rounded.SkipNext, if (radio != null) "Next station" else "Next", Modifier.size(28.dp))
                    }
                    Toggle(
                        if (state.repeat == Repeat.One) Icons.Rounded.RepeatOne else Icons.Rounded.Repeat,
                        "Repeat", state.repeat != Repeat.Off && radio == null, tint,
                    ) { if (radio == null) player.cycleRepeat() }
                }
                if (radio != null) Row(Modifier.height(24.dp), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(7.dp).clip(CircleShape).background(if (state.isPlaying) Palette.Danger else MaterialTheme.colorScheme.onSurfaceVariant))
                    Spacer(Modifier.width(8.dp))
                    Text(
                        "LIVE · Station ${radio.index + 1} of ${radio.stations.size}",
                        style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else Row(verticalAlignment = Alignment.CenterVertically) {
                    val dur = state.durationMs.coerceAtLeast(1)
                    val shownPos = dragFraction?.let { (it * dur).toLong() } ?: position
                    Text(formatTrackTime(shownPos), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.width(52.dp))
                    SeekBar(
                        fraction = position.toFloat() / dur,
                        onSeek = { player.seekTo((it * dur).toLong()) },
                        color = tint,
                        enabled = song != null,
                        onDragFraction = { dragFraction = it },
                        modifier = Modifier.weight(1f),
                    )
                    Text(formatTrackTime(state.durationMs), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.width(52.dp).padding(start = 10.dp))
                }
            }

            // Extras
            Row(Modifier.weight(0.3f), horizontalArrangement = Arrangement.End, verticalAlignment = Alignment.CenterVertically) {
                SleepButton(tint)
                val eq by c.equalizer.state.collectAsState()
                var showEq by remember { mutableStateOf(false) }
                Toggle(Icons.Rounded.Equalizer, if (eq.active) "Equalizer: ${eq.preset}" else "Equalizer", eq.active, tint) { showEq = true }
                if (showEq) EqualizerDialog { showEq = false }
                val snackbar = LocalSnackbar.current
                if (radio == null) Toggle(Icons.Rounded.Radio, "Start radio from this song", false, tint) {
                    song?.let { startRadio(c, snackbar, it, player.position.value) }
                }
                val linkedDevices by c.group.linked.collectAsState()
                var showDevices by remember { mutableStateOf(false) }
                Toggle(Icons.Rounded.Devices, if (linkedDevices.isEmpty()) "Devices" else "Devices: playing on ${linkedDevices.size + 1}", linkedDevices.isNotEmpty(), tint) { showDevices = true }
                if (showDevices) DevicesDialog { showDevices = false }
                var showNerds by remember { mutableStateOf(false) }
                Toggle(Icons.Rounded.QueryStats, "Data for nerds", showNerds, tint) { showNerds = true }
                if (showNerds) NerdsDialog { showNerds = false }
                Toggle(Icons.AutoMirrored.Rounded.QueueMusic, "Queue", queueOpen, tint, onToggleQueue)
                val muted = state.volume == 0
                var lastVolume by remember { mutableStateOf(80) }
                IconButton(onClick = {
                    if (muted) player.setVolume(lastVolume) else { lastVolume = state.volume; player.setVolume(0) }
                }) {
                    Icon(
                        when {
                            muted -> Icons.AutoMirrored.Rounded.VolumeOff
                            state.volume < 50 -> Icons.AutoMirrored.Rounded.VolumeDown
                            else -> Icons.AutoMirrored.Rounded.VolumeUp
                        },
                        "Volume", tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(20.dp),
                    )
                }
                SeekBar(
                    fraction = state.volume / 100f,
                    onSeek = { player.setVolume((it * 100).toInt()) },
                    onDragFraction = { f -> f?.let { player.setVolume((it * 100).toInt()) } },
                    color = tint,
                    modifier = Modifier.width(110.dp),
                )
                val target = if (radio != null) Screen.Radio else Screen.NowPlaying
                val onNowPlaying = nav.current == target
                IconButton(onClick = { if (onNowPlaying) nav.back() else nav.go(target) }, enabled = song != null || station != null) {
                    Icon(
                        if (onNowPlaying) Icons.Rounded.CloseFullscreen else Icons.Rounded.OpenInFull,
                        "Now playing", tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(18.dp),
                    )
                }
            }
        }
    }
    if (addTarget && song != null) AddToPlaylistDialog(listOf(song)) { addTarget = false }
}

@Composable
fun StarButton(songId: String, fallback: Boolean) {
    val c = LocalContainer.current
    val snackbar = LocalSnackbar.current
    val stored by remember(songId) { c.library.song(songId) }.collectAsState(null)
    var override by remember(songId) { mutableStateOf<Boolean?>(null) }
    val starred = override ?: stored?.starred ?: fallback
    IconButton(onClick = {
        val s = (stored ?: c.player.state.value.song ?: return@IconButton).copy(starred = starred)
        override = !starred
        c.scope.launch {
            c.library.toggleStar(s).onFailure { override = starred; snackbar.showSnackbar("Couldn't reach the server") }
        }
    }) {
        Icon(
            if (starred) Icons.Rounded.Star else Icons.Rounded.StarBorder,
            if (starred) "Unstar" else "Star",
            tint = if (starred) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(20.dp),
        )
    }
}

@Composable
private fun Toggle(icon: ImageVector, label: String, active: Boolean, tint: Color, onClick: () -> Unit) {
    IconButton(onClick = onClick) {
        Box(contentAlignment = Alignment.Center) {
            Icon(icon, label, tint = if (active) tint else MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(20.dp))
            if (active) Box(Modifier.align(Alignment.BottomCenter).padding(top = 26.dp).size(4.dp).clip(CircleShape).background(tint))
        }
    }
}

@Composable
private fun SleepButton(tint: Color) {
    val player = LocalContainer.current.player
    val timer by player.sleepTimer.collectAsState()
    var open by remember { mutableStateOf(false) }
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(timer) {
        while (timer is SleepTimer.At) { now = System.currentTimeMillis(); delay(1000) }
    }
    Box {
        Row(
            Modifier.clip(RoundedCornerShape(50)).clickable { open = true }.padding(horizontal = 10.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(Icons.Rounded.Bedtime, "Sleep timer", tint = if (timer != null) tint else MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(18.dp))
            when (val t = timer) {
                is SleepTimer.At -> Text(" " + formatTrackTime(t.endsAtMs - now), color = tint, style = MaterialTheme.typography.labelMedium)
                SleepTimer.EndOfTrack -> Text(" end of track", color = tint, style = MaterialTheme.typography.labelMedium)
                null -> Unit
            }
        }
        DropdownMenu(open, { open = false }, shape = RoundedCornerShape(10.dp), containerColor = MaterialTheme.colorScheme.surfaceContainerHighest) {
            listOf(5, 15, 30, 45, 60, 90).forEach { m ->
                DropdownMenuItem(text = { Text("$m minutes") }, onClick = { open = false; player.setSleepTimer(m) })
            }
            DropdownMenuItem(text = { Text("End of track") }, onClick = { open = false; player.sleepAtEndOfTrack() })
            if (timer != null) {
                DropdownMenuItem(text = { Text("Turn off", color = MaterialTheme.colorScheme.error) }, onClick = { open = false; player.cancelSleepTimer() })
            }
        }
    }
}

