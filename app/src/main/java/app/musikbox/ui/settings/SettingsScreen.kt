package app.musikbox.ui.settings

import app.musikbox.ui.tracksTextFocus
import androidx.compose.material.icons.automirrored.rounded.Sort
import androidx.compose.material.icons.rounded.FormatListNumbered
import androidx.compose.material.icons.rounded.Timer
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.Tune
import kotlin.math.roundToInt
import app.musikbox.audio.Crossfade
import androidx.compose.material3.Slider
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.Logout
import androidx.compose.material.icons.rounded.Contrast
import androidx.compose.material.icons.rounded.DeleteSweep
import androidx.compose.material.icons.rounded.Devices
import androidx.compose.material.icons.rounded.Equalizer
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Keyboard
import androidx.compose.material.icons.rounded.Storage
import androidx.compose.material.icons.rounded.NotificationsActive
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.material.icons.rounded.SdStorage
import androidx.compose.material3.AlertDialog
import androidx.compose.material.icons.rounded.Dns
import androidx.compose.material.icons.rounded.Lyrics
import androidx.compose.material.icons.rounded.Radio
import androidx.compose.material3.OutlinedTextField
import app.musikbox.lyrics.LyricsService
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.musikbox.BuildConfig
import app.musikbox.data.SyncState
import app.musikbox.ui.LocalAppContainer
import app.musikbox.ui.LocalBottomInset
import app.musikbox.ui.LocalSnackbar
import app.musikbox.ui.components.ConfirmDialog
import app.musikbox.ui.components.formatBytes
import kotlinx.coroutines.launch
import java.text.DateFormat
import java.util.Date
import app.musikbox.ui.downloads.DownloadRulesCard

private val bitrates = listOf(0 to "Original", 320 to "320 kbps", 256 to "256 kbps", 192 to "192 kbps", 128 to "128 kbps", 96 to "96 kbps")
private val cacheSizes = listOf(512 to "512 MB", 1024 to "1 GB", 2048 to "2 GB", 4096 to "4 GB", 8192 to "8 GB", 16384 to "16 GB")

@Composable
fun SettingsScreen(onBack: () -> Unit, onSignedOut: () -> Unit, onOpenDownloads: () -> Unit, onOpenDevices: () -> Unit, onOpenShortcuts: () -> Unit) {
    val container = LocalAppContainer.current
    val snackbar = LocalSnackbar.current
    val settings by container.settings.settings.collectAsStateWithLifecycle()
    val sync by container.library.syncState.collectAsStateWithLifecycle()
    val downloaded by container.offline.downloaded.collectAsStateWithLifecycle()
    val scope = container.scope

    var downloadBytes by remember { mutableLongStateOf(0L) }
    var cacheBytes by remember { mutableLongStateOf(0L) }
    var refreshTick by remember { mutableIntStateOf(0) }
    LaunchedEffect(downloaded.size, refreshTick) {
        downloadBytes = container.offline.bytesUsed()
        cacheBytes = container.streamCacheBytes()
    }

    var pickBitrate by remember { mutableStateOf(false) }
    var showEqualizer by remember { mutableStateOf(false) }
    var pickCache by remember { mutableStateOf(false) }
    var confirmSignOut by remember { mutableStateOf(false) }
    var editLyricsServer by remember { mutableStateOf(false) }
    var editScout by remember { mutableStateOf(false) }

    Column(Modifier.fillMaxSize().statusBarsPadding()) {
        Row(Modifier.fillMaxWidth().height(56.dp).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back") }
            Text("Settings", style = MaterialTheme.typography.titleLarge)
        }
        LazyColumn(contentPadding = PaddingValues(bottom = LocalBottomInset.current + 24.dp)) {
            item {
                val creds = settings.credentials
                Row(
                    Modifier
                        .padding(horizontal = 16.dp, vertical = 8.dp)
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(18.dp))
                        .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                        .padding(16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(
                        Modifier.size(48.dp).clip(CircleShape).background(MaterialTheme.colorScheme.primary),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            creds?.username?.firstOrNull()?.uppercase() ?: "?",
                            style = MaterialTheme.typography.titleLarge,
                            color = MaterialTheme.colorScheme.onPrimary,
                        )
                    }
                    Spacer(Modifier.width(14.dp))
                    Column(Modifier.weight(1f)) {
                        Text(creds?.username.orEmpty(), style = MaterialTheme.typography.titleMedium)
                        Text(
                            creds?.serverUrl.orEmpty(),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    IconButton(onClick = { confirmSignOut = true }) {
                        Icon(Icons.AutoMirrored.Rounded.Logout, "Sign out", tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }

            item { Section("Devices") }
            item {
                val peers by container.sync.peers.collectAsStateWithLifecycle()
                val syncStatus by container.sync.status.collectAsStateWithLifecycle()
                Setting(
                    Icons.Rounded.Devices,
                    "Devices & sync",
                    when {
                        !settings.syncEnabled -> "Off"
                        settings.syncKey == null -> "Needs your password once to turn on"
                        else -> "${peers.count { it.state == app.musikbox.sync.PeerState.Synced }} synced · listening on " +
                            (syncStatus.addresses.firstOrNull()?.let { "${it.ip}:${syncStatus.port}" } ?: "port ${syncStatus.port}")
                    },
                    onClick = onOpenDevices,
                )
            }
            item { Section("Library") }
            item {
                Setting(
                    Icons.Rounded.Sync,
                    "Sync playlists now",
                    when (sync) {
                        SyncState.Running -> "Syncing…"
                        is SyncState.Failed -> "Last attempt failed: ${(sync as SyncState.Failed).message}"
                        SyncState.Idle -> if (settings.lastSyncAt > 0) {
                            "Last synced " + DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(settings.lastSyncAt))
                        } else "Never synced"
                    },
                ) {
                    scope.launch {
                        val r = container.library.sync(force = true)
                        snackbar.showSnackbar(if (r.isSuccess) "Playlists up to date" else "Sync failed")
                    }
                }
            }
            item {
                Toggle(
                    Icons.Rounded.NotificationsActive,
                    "New songs in the tracks pool",
                    "A notification when songs land in it, checked every few hours while musikbox isn't open",
                    settings.notifyNewSongs,
                ) { on -> scope.launch { container.settings.setNotifyNewSongs(on) } }
            }

            item { Section("Playback") }
            item {
                Setting(
                    Icons.Rounded.GraphicEq,
                    "Streaming quality",
                    bitrates.firstOrNull { it.first == settings.streamBitrate }?.second
                        ?.let { if (settings.streamBitrate == 0) "$it — no transcoding" else "$it MP3 (server transcodes)" } ?: "",
                ) { pickBitrate = true }
            }

            item {
                val eq = container.equalizer.state.collectAsStateWithLifecycle().value
                Setting(
                    Icons.Rounded.Equalizer, "Equalizer",
                    if (eq.enabled) "On · ${eq.preset}" else "Off",
                ) { showEqualizer = true }
            }

            item {
                // Moves locally while dragging; saved when let go.
                var seconds by remember(settings.crossfadeSeconds) { mutableStateOf(settings.crossfadeSeconds.toFloat()) }
                val n = seconds.roundToInt()
                Column(Modifier.fillMaxWidth().padding(start = 24.dp, end = 24.dp, top = 10.dp, bottom = 6.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Rounded.Tune, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                        Spacer(Modifier.width(20.dp))
                        Column(Modifier.weight(1f)) {
                            Text("Crossfade", style = MaterialTheme.typography.bodyLarge)
                            Text(
                                if (n == 0) "Off: each song plays to its end before the next starts"
                                else "The next song fades in over the last ${Crossfade.label(n)} of the one before",
                                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Text(if (n == 0) "Off" else "$n s", style = MaterialTheme.typography.labelLarge)
                    }
                    Slider(
                        value = seconds, onValueChange = { seconds = it },
                        onValueChangeFinished = { container.scope.launch { container.settings.setCrossfadeSeconds(seconds.roundToInt()) } },
                        valueRange = 0f..Crossfade.MAX_SECONDS.toFloat(), steps = Crossfade.MAX_SECONDS - 1,
                        modifier = Modifier.padding(start = 44.dp),
                    )
                }
            }

            item { Section("Voice commands") }
            item {
                Toggle(
                    Icons.Rounded.Mic, "Listen when paused",
                    if (settings.listenWhenPaused) "When the music pauses or stops, voice commands switch on, and off again after ${app.musikbox.voice.PauseListening.label(settings.listenMinutes)} without music"
                    else "Off: voice commands are only on when you switch them on",
                    settings.listenWhenPaused,
                ) { on -> container.scope.launch { container.settings.setListenWhenPaused(on) } }
            }
            if (settings.listenWhenPaused) item {
                val pl = app.musikbox.voice.PauseListening
                var minutes by remember(settings.listenMinutes) { mutableStateOf(settings.listenMinutes.toFloat()) }
                val m = (minutes / 5).roundToInt() * 5
                Column(Modifier.fillMaxWidth().padding(start = 24.dp, end = 24.dp, top = 6.dp, bottom = 6.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Rounded.Timer, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                        Spacer(Modifier.width(20.dp))
                        Column(Modifier.weight(1f)) {
                            Text("Stop listening after", style = MaterialTheme.typography.bodyLarge)
                            Text(
                                "How long to wait for \u201cplay\u201d after a pause before the microphone closes",
                                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Text(pl.label(m), style = MaterialTheme.typography.labelLarge)
                    }
                    Slider(
                        value = minutes, onValueChange = { minutes = it },
                        onValueChangeFinished = { container.scope.launch { container.settings.setListenMinutes(m) } },
                        valueRange = pl.MIN_MINUTES.toFloat()..pl.MAX_MINUTES.toFloat(),
                        steps = (pl.MAX_MINUTES - pl.MIN_MINUTES) / 5 - 1,
                        modifier = Modifier.padding(start = 44.dp),
                    )
                }
            }
            item {
                Toggle(
                    Icons.Rounded.FormatListNumbered, "Number playlists by plays",
                    if (settings.numberByPlays) "The most played saved playlist is 1, the next 2\u2026 and they move as you listen"
                    else "Off: a playlist keeps its number until you change it",
                    settings.numberByPlays,
                ) { on -> container.scope.launch { container.settings.setNumberByPlays(on) } }
            }
            item {
                var done by remember { mutableStateOf<String?>(null) }
                Setting(
                    Icons.AutoMirrored.Rounded.Sort, "Renumber by plays now",
                    done ?: "Most played saved playlist becomes 1, the next 2, and so on",
                ) {
                    container.scope.launch {
                        val n = container.library.numberByPlays()
                        done = if (n == 0) "Already in order: the most played is 1" else "Renumbered $n playlists: the most played is now 1"
                    }
                }
            }

            item { Section("Scout") }
            item {
                Setting(
                    Icons.Rounded.Radio, "Scout address",
                    settings.scoutUrl.ifBlank { "Not set: no sync through your server, radios are similar songs" },
                ) { editScout = true }
            }

            item { Section("Lyrics") }
            item {
                Toggle(
                    Icons.Rounded.Lyrics, "Find missing lyrics online",
                    "Your server is always asked first. When it has none, ask LRCLIB — this sends the artist, title, album and length.",
                    settings.lyricsOnline,
                ) { on -> scope.launch { container.settings.setLyricsOnline(on) } }
            }
            item {
                Setting(Icons.Rounded.Dns, "LRCLIB server", "${settings.lyricsServer} · lrclib.net or your own instance") { editLyricsServer = true }
            }
            item {
                Setting(Icons.Rounded.DeleteSweep, "Clear lyrics cache", "Look every song up again") {
                    scope.launch {
                        container.lyrics.clearCache()
                        snackbar.showSnackbar("Lyrics cache cleared")
                    }
                }
            }

            item { Section("Offline") }
            item { DownloadRulesCard(Modifier.padding(horizontal = 16.dp, vertical = 6.dp)) }
            item {
                Toggle(Icons.Rounded.Wifi, "Download on Wi-Fi only", "Pause downloads on mobile data", settings.wifiOnlyDownloads) { on ->
                    scope.launch { container.settings.setWifiOnlyDownloads(on) }
                }
            }
            item {
                Setting(
                    Icons.Rounded.SdStorage,
                    "Manage downloads",
                    "${downloaded.size} songs · ${formatBytes(downloadBytes)} · download list, retries, activity log",
                    onClick = onOpenDownloads,
                )
            }

            item { Section("Cache") }
            item {
                Setting(
                    Icons.Rounded.Storage,
                    "Streaming cache size",
                    "${cacheSizes.firstOrNull { it.first == settings.cacheSizeMb }?.second ?: "${settings.cacheSizeMb} MB"} · " +
                        "${formatBytes(cacheBytes)} used · songs you play are kept for instant replay",
                ) { pickCache = true }
            }
            item {
                Setting(Icons.Rounded.DeleteSweep, "Clear streaming cache", "Downloads are kept") {
                    scope.launch {
                        container.clearStreamCache()
                        refreshTick++
                        snackbar.showSnackbar("Cache cleared")
                    }
                }
            }

            item { Section("Keyboard") }
            item {
                Setting(
                    Icons.Rounded.Keyboard, "Keyboard shortcuts",
                    if (settings.shortcuts != null) "For a keyboard plugged in or paired · your own keys"
                    else "For a keyboard plugged in or paired: Space plays and pauses, Ctrl + L searches a playlist",
                    onOpenShortcuts,
                )
            }

            item { Section("Appearance") }
            item {
                Toggle(Icons.Rounded.Contrast, "Pure black", "True black background for OLED screens", settings.pureBlack) { on ->
                    scope.launch { container.settings.setPureBlack(on) }
                }
            }

            item { Section("About") }
            item {
                Setting(Icons.Rounded.Info, "musikbox ${BuildConfig.VERSION_NAME}", "A playlist-first client for Navidrome & Subsonic", onClick = null)
            }
        }
    }

    if (showEqualizer) app.musikbox.ui.player.EqualizerSheet(onDismiss = { showEqualizer = false })
    if (pickBitrate) {
        ChoiceDialog("Streaming quality", bitrates, settings.streamBitrate, onDismiss = { pickBitrate = false }) {
            pickBitrate = false
            scope.launch { container.settings.setStreamBitrate(it) }
        }
    }
    if (pickCache) {
        ChoiceDialog(
            "Streaming cache size", cacheSizes, settings.cacheSizeMb,
            footnote = "Takes effect the next time the app starts.",
            onDismiss = { pickCache = false },
        ) {
            pickCache = false
            scope.launch { container.settings.setCacheSizeMb(it) }
        }
    }
    if (editLyricsServer) {
        var url by remember { mutableStateOf(settings.lyricsServer) }
        AlertDialog(
            onDismissRequest = { editLyricsServer = false },
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
            title = { Text("LRCLIB server") },
            text = {
                Column {
                    OutlinedTextField(url, { url = it }, singleLine = true, label = { Text("Address") }, modifier = Modifier.fillMaxWidth().tracksTextFocus())
                    Spacer(Modifier.height(8.dp))
                    Text(
                        "LRCLIB is free and open source; you can run your own copy and enter its address here.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    editLyricsServer = false
                    scope.launch { container.settings.setLyricsServer(url.ifBlank { LyricsService.DEFAULT_LRCLIB }) }
                }) { Text("Save") }
            },
            dismissButton = {
                TextButton(onClick = { url = LyricsService.DEFAULT_LRCLIB }) { Text("Reset") }
            },
        )
    }
    if (editScout) {
        var url by remember { mutableStateOf(settings.scoutUrl) }
        AlertDialog(
            onDismissRequest = { editScout = false },
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
            title = { Text("Scout address") },
            text = {
                Column {
                    OutlinedTextField(
                        url, { url = it }, singleLine = true, label = { Text("Address") },
                        placeholder = { Text("https://music.example.com/scout") }, modifier = Modifier.fillMaxWidth().tracksTextFocus(),
                    )
                    Spacer(Modifier.height(8.dp))
                    Text(
                        "Scout on your server keeps your devices in step (saved playlists, their numbers, plays) and plays Spotify's radio " +
                            "for a song with the songs your library has. It checks your Navidrome login and doesn't keep it. " +
                            "Empty: devices sync only on the same network, and radios are similar songs from your server.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    editScout = false
                    scope.launch { container.settings.setScoutUrl(url) }
                }) { Text("Save") }
            },
            dismissButton = { TextButton(onClick = { url = "" }) { Text("Clear") } },
        )
    }
    if (confirmSignOut) {
        ConfirmDialog(
            "Sign out?",
            "Cached playlists, downloads and the play queue are removed from this device.",
            "Sign out",
            onDismiss = { confirmSignOut = false },
        ) {
            confirmSignOut = false
            scope.launch {
                container.signOut()
                onSignedOut()
            }
        }
    }
}

@Composable
private fun Section(title: String) {
    Text(
        title.uppercase(),
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(start = 24.dp, end = 24.dp, top = 24.dp, bottom = 4.dp),
    )
}

@Composable
private fun Setting(icon: ImageVector, title: String, subtitle: String, onClick: (() -> Unit)?) {
    Row(
        Modifier
            .fillMaxWidth()
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
            .padding(horizontal = 24.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.width(20.dp))
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            if (subtitle.isNotEmpty()) {
                Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
private fun Toggle(icon: ImageVector, title: String, subtitle: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .clickable { onChange(!checked) }
            .padding(start = 24.dp, end = 20.dp, top = 10.dp, bottom = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.width(20.dp))
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Spacer(Modifier.width(12.dp))
        Switch(
            checked = checked,
            onCheckedChange = onChange,
            colors = SwitchDefaults.colors(checkedTrackColor = MaterialTheme.colorScheme.primary),
        )
    }
}

@Composable
private fun ChoiceDialog(
    title: String,
    options: List<Pair<Int, String>>,
    selected: Int,
    footnote: String? = null,
    onDismiss: () -> Unit,
    onSelect: (Int) -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        title = { Text(title) },
        text = {
            Column {
                options.forEach { (value, label) ->
                    Row(
                        Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).clickable { onSelect(value) }.padding(vertical = 2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(selected = value == selected, onClick = { onSelect(value) })
                        Text(label, style = MaterialTheme.typography.bodyLarge)
                    }
                }
                footnote?.let {
                    Spacer(Modifier.height(8.dp))
                    Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Close") } },
    )
}
