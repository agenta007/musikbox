package app.musikbox.desktop.ui

import kotlin.math.roundToInt
import app.musikbox.audio.Crossfade
import androidx.compose.material3.Slider
import androidx.compose.material3.OutlinedTextField
import app.musikbox.lyrics.LyricsService
import androidx.compose.foundation.VerticalScrollbar
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollbarAdapter
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import app.musikbox.desktop.AppPaths
import app.musikbox.desktop.data.SyncState
import app.musikbox.desktop.player.Mpv
import app.musikbox.ui.components.formatBytes
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.DateFormat
import java.util.Date

private val bitrates = listOf(0 to "Original (no transcoding)", 320 to "320 kbps MP3", 256 to "256 kbps MP3", 192 to "192 kbps MP3", 128 to "128 kbps MP3", 96 to "96 kbps MP3")
private val cacheSizes = listOf(512 to "512 MB", 1024 to "1 GB", 2048 to "2 GB", 4096 to "4 GB", 8192 to "8 GB", 16384 to "16 GB")

@Composable
fun SettingsScreen() {
    val c = LocalContainer.current
    val snackbar = LocalSnackbar.current
    val settings by c.settings.state.collectAsState()
    val sync by c.library.syncState.collectAsState()
    val downloaded by c.downloads.downloaded.collectAsState()
    var downloadBytes by remember { mutableLongStateOf(0L) }
    var cacheBytes by remember { mutableLongStateOf(0L) }
    var tick by remember { mutableIntStateOf(0) }
    var confirmSignOut by remember { mutableStateOf(false) }
    var confirmRemoveDl by remember { mutableStateOf(false) }
    val mpvVersion = remember { Mpv.version() ?: "not found" }
    val listState = rememberLazyListState()

    LaunchedEffect(downloaded.size, tick) {
        withContext(Dispatchers.IO) {
            downloadBytes = c.downloads.bytesUsed()
            cacheBytes = c.streamCache.bytesUsed()
        }
    }

    Box(Modifier.fillMaxSize()) {
        LazyColumn(state = listState, contentPadding = PaddingValues(start = 32.dp, end = 32.dp, top = 28.dp, bottom = 40.dp), modifier = Modifier.fillMaxSize()) {
            item { Text("Settings", style = MaterialTheme.typography.displaySmall, modifier = Modifier.padding(bottom = 20.dp)) }
            item {
                Row(
                    Modifier.widthIn(max = 760.dp).fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(MaterialTheme.colorScheme.surfaceContainerHigh).padding(18.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(Modifier.size(48.dp).clip(CircleShape).background(MaterialTheme.colorScheme.primary), contentAlignment = Alignment.Center) {
                        Text(settings.username?.firstOrNull()?.uppercase() ?: "?", style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.onPrimary)
                    }
                    Spacer(Modifier.width(14.dp))
                    Column(Modifier.weight(1f)) {
                        Text(settings.username.orEmpty(), style = MaterialTheme.typography.titleMedium)
                        Text(settings.serverUrl.orEmpty(), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    OutlinedButton(onClick = { confirmSignOut = true }) { Text("Sign out") }
                }
            }

            item { Section("Library") }
            item {
                SettingRow(
                    "Sync playlists now",
                    when (val s = sync) {
                        SyncState.Running -> "Syncing…"
                        is SyncState.Failed -> "Last attempt failed: ${s.message}"
                        SyncState.Idle -> if (settings.lastSyncAt > 0) "Last synced " + DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(settings.lastSyncAt)) else "Never synced"
                    },
                ) {
                    TextButton(onClick = {
                        c.scope.launch { snackbar.showSnackbar(if (c.library.sync(force = true).isSuccess) "Playlists up to date" else "Sync failed") }
                    }) { Text("Sync") }
                }
            }
            item {
                SettingRow(
                    "New songs in the tracks pool",
                    if (settings.notifyNewSongs) "A notification when songs arrive while musikbox isn't in front"
                    else "Off: they're marked new in the pool, without a notification",
                ) {
                    Switch(settings.notifyNewSongs, { on -> c.settings.update { it.copy(notifyNewSongs = on) } })
                }
            }

            item { Section("Playback") }
            item {
                SettingRow("Streaming quality", "Downloads always keep the original file") {
                    Choice(bitrates, settings.streamBitrate) { v -> c.settings.update { it.copy(streamBitrate = v) } }
                }
            }

            item {
                val eq by c.equalizer.state.collectAsState()
                var showEq by remember { mutableStateOf(false) }
                SettingRow("Equalizer", if (eq.enabled) "On · ${eq.preset}" else "Off: music plays as it was recorded") {
                    TextButton(onClick = { showEq = true }) { Text("Adjust") }
                }
                if (showEq) EqualizerDialog { showEq = false }
            }

            item {
                // Moves locally while dragging; saved when let go.
                var seconds by remember(settings.crossfadeSeconds) { mutableStateOf(settings.crossfadeSeconds.toFloat()) }
                SettingRow(
                    "Crossfade",
                    if (seconds.roundToInt() == 0) "Off: each song plays to its end before the next starts"
                    else "The next song fades in over the last ${Crossfade.label(seconds.roundToInt())} of the one before",
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Slider(
                            value = seconds, onValueChange = { seconds = it },
                            onValueChangeFinished = { c.settings.update { it.copy(crossfadeSeconds = seconds.roundToInt()) } },
                            valueRange = 0f..Crossfade.MAX_SECONDS.toFloat(), steps = Crossfade.MAX_SECONDS - 1,
                            modifier = Modifier.width(220.dp),
                        )
                        Text(
                            if (seconds.roundToInt() == 0) "Off" else "${seconds.roundToInt()} s",
                            style = MaterialTheme.typography.labelLarge, modifier = Modifier.width(44.dp).padding(start = 10.dp),
                        )
                    }
                }
            }

            item { Section("Voice commands") }
            item {
                SettingRow(
                    "Listen when paused",
                    if (settings.listenWhenPaused) "When the music pauses or stops, voice commands switch on, and off again after ${app.musikbox.voice.PauseListening.label(settings.listenMinutes)} without music"
                    else "Off: voice commands are only on when you switch them on",
                ) {
                    Switch(settings.listenWhenPaused, { on -> c.settings.update { it.copy(listenWhenPaused = on) } })
                }
            }
            if (settings.listenWhenPaused) item {
                val pl = app.musikbox.voice.PauseListening
                var minutes by remember(settings.listenMinutes) { mutableStateOf(settings.listenMinutes.toFloat()) }
                SettingRow("Stop listening after", "How long to wait for \u201cplay\u201d after a pause before the microphone closes") {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Slider(
                            value = minutes, onValueChange = { minutes = it },
                            onValueChangeFinished = { c.settings.update { it.copy(listenMinutes = (minutes / 5).roundToInt() * 5) } },
                            valueRange = pl.MIN_MINUTES.toFloat()..pl.MAX_MINUTES.toFloat(),
                            steps = (pl.MAX_MINUTES - pl.MIN_MINUTES) / 5 - 1,
                            modifier = Modifier.width(220.dp),
                        )
                        Text(
                            pl.label((minutes / 5).roundToInt() * 5),
                            style = MaterialTheme.typography.labelLarge, modifier = Modifier.width(76.dp).padding(start = 10.dp),
                        )
                    }
                }
            }
            item {
                var done by remember(settings.numberByPlays) { mutableStateOf<String?>(null) }
                SettingRow(
                    "Number playlists by plays",
                    done ?: if (settings.numberByPlays) "The most played saved playlist is 1, the next 2\u2026 and they move as you listen"
                    else "Off: a playlist keeps its number until you change it",
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        TextButton(onClick = {
                            val n = c.library.numberByPlays()
                            done = if (n == 0) "Already in order: the most played is 1" else "Renumbered $n playlists: the most played is now 1"
                        }) { Text("Renumber now") }
                        Spacer(Modifier.width(8.dp))
                        Switch(settings.numberByPlays, { on -> c.settings.update { it.copy(numberByPlays = on) } })
                    }
                }
            }

            item { Section("Scout") }
            item {
                var url by remember(settings.scoutUrl) { mutableStateOf(settings.scoutUrl) }
                SettingRow(
                    "Scout address",
                    "Scout on your server keeps your devices in step (saved playlists, their numbers, plays) and plays Spotify's radio " +
                        "for a song with the songs your library has. It checks your Navidrome login and doesn't keep it. " +
                        "Empty: devices sync only on the same network, and radios are similar songs from your server.",
                ) {
                    OutlinedTextField(url, { url = it }, singleLine = true, placeholder = { Text("https://music.example.com/scout") }, modifier = Modifier.width(280.dp))
                    TextButton(
                        onClick = { c.settings.update { it.copy(scoutUrl = url.trim()) } },
                        enabled = url.trim() != settings.scoutUrl,
                    ) { Text("Save") }
                }
            }

            item { Section("Lyrics") }
            item {
                SettingRow(
                    "Find missing lyrics online",
                    "Your server is always asked first. When it has none, ask LRCLIB — this sends the artist, title, album and length.",
                ) {
                    Switch(settings.lyricsOnline, { on -> c.settings.update { it.copy(lyricsOnline = on) } })
                }
            }
            item {
                var url by remember(settings.lyricsServer) { mutableStateOf(settings.lyricsServer) }
                SettingRow("LRCLIB server", "lrclib.net or your own instance — LRCLIB is open source") {
                    OutlinedTextField(url, { url = it }, singleLine = true, modifier = Modifier.width(280.dp))
                    TextButton(
                        onClick = { c.settings.update { it.copy(lyricsServer = url.trim().ifBlank { LyricsService.DEFAULT_LRCLIB }) } },
                        enabled = url.trim() != settings.lyricsServer,
                    ) { Text("Save") }
                }
            }
            item {
                SettingRow("Clear lyrics cache", "Look every song up again") {
                    TextButton(onClick = {
                        c.scope.launch {
                            c.lyrics.clearCache()
                            snackbar.showSnackbar("Lyrics cache cleared")
                        }
                    }) { Text("Clear") }
                }
            }

            item { Section("Offline") }
            item {
                DownloadRulesPanel()
            }
            item {
                SettingRow("Downloaded songs", "${downloaded.size} songs · ${formatBytes(downloadBytes)} in ${AppPaths.downloadsDir}") {
                    TextButton(onClick = { confirmRemoveDl = true }, enabled = downloaded.isNotEmpty()) { Text("Remove all", color = MaterialTheme.colorScheme.error) }
                }
            }

            item { Section("Cache") }
            item {
                SettingRow("Streaming cache size", "${formatBytes(cacheBytes)} used · songs you play are kept for instant replay") {
                    Choice(cacheSizes, settings.cacheSizeMb) { v -> c.settings.update { it.copy(cacheSizeMb = v) } }
                }
            }
            item {
                SettingRow("Clear streaming cache", "Downloads are kept") {
                    TextButton(onClick = {
                        c.scope.launch {
                            withContext(Dispatchers.IO) { c.streamCache.clear() }
                            tick++
                            snackbar.showSnackbar("Cache cleared")
                        }
                    }) { Text("Clear") }
                }
            }

            item { Section("Appearance") }
            item {
                SettingRow("Pure black", "True black background for OLED screens") {
                    Switch(settings.pureBlack, { on -> c.settings.update { it.copy(pureBlack = on) } })
                }
            }
            item { RendererSetting(settings.renderer) { r -> c.settings.update { it.copy(renderer = r) } } }

            item { Section("Keyboard") }
            item { ShortcutSettings() }

            item { Section("About") }
            item {
                Text(
                    "musikbox ${AppPaths.version} · $mpvVersion\nA playlist-first client for Navidrome & Subsonic",
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        VerticalScrollbar(rememberScrollbarAdapter(listState), Modifier.align(Alignment.CenterEnd).fillMaxHeight())
    }

    if (confirmRemoveDl) {
        ConfirmDialog("Remove all downloads?", "Every offline song is deleted and all playlists stop downloading. Your playlists stay cached.", "Remove", { confirmRemoveDl = false }) {
            confirmRemoveDl = false
            c.library.removeAllDownloads()
        }
    }
    if (confirmSignOut) {
        ConfirmDialog("Sign out?", "Cached playlists, downloads and the play queue are removed from this computer.", "Sign out", { confirmSignOut = false }) {
            confirmSignOut = false
            c.scope.launch { c.signOut() }
        }
    }
}

/** What the window is drawn with (see [app.musikbox.desktop.Renderer]). Applies on the next start. */
@Composable
private fun RendererSetting(chosen: String, onChoose: (String) -> Unit) {
    val now = LocalAppWindow.current?.let { app.musikbox.desktop.Renderer.describe(it.renderApi) }
    val options = app.musikbox.desktop.Renderer.offered
    val selected = app.musikbox.desktop.Renderer.named(chosen)
    val pending = selected != app.musikbox.desktop.Renderer.atStart
    SettingRow(
        "Drawing",
        listOfNotNull(
            now?.let { "Drawing with $it now" },
            if (pending) "the change applies when musikbox starts again" else "switch if the window flickers or shows glitches",
        ).joinToString(" · ").replaceFirstChar { it.uppercase() },
    ) {
        Choice(options.mapIndexed { i, r -> i to r.label }, options.indexOf(selected).coerceAtLeast(0)) { i -> onChoose(options[i].name) }
    }
}

@Composable
private fun Section(title: String) {
    Text(title.uppercase(), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(top = 28.dp, bottom = 6.dp))
}

@Composable
private fun SettingRow(title: String, subtitle: String, trailing: @Composable () -> Unit) {
    Row(Modifier.widthIn(max = 760.dp).fillMaxWidth().padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Spacer(Modifier.width(16.dp))
        trailing()
    }
}

@Composable
private fun Choice(options: List<Pair<Int, String>>, selected: Int, onSelect: (Int) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        OutlinedButton(onClick = { open = true }) { Text(options.firstOrNull { it.first == selected }?.second ?: "$selected") }
        DropdownMenu(open, { open = false }, shape = RoundedCornerShape(10.dp), containerColor = MaterialTheme.colorScheme.surfaceContainerHighest) {
            options.forEach { (v, label) ->
                DropdownMenuItem(
                    text = { Text(label, color = if (v == selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface) },
                    onClick = { open = false; onSelect(v) },
                )
            }
        }
    }
}

