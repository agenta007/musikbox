package app.musikbox.ui.components

import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.OptIn
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Alarm
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.RingVolume
import androidx.compose.material.icons.rounded.SaveAlt
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RangeSlider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import app.musikbox.data.SongExport
import app.musikbox.data.local.SongEntity
import app.musikbox.playback.SongExporter
import app.musikbox.playback.cacheKeyFor
import app.musikbox.ui.LocalAppContainer
import kotlinx.coroutines.launch

/**
 * Export / ringtone: two handles pick the part (all of it to begin with), ▶ plays that part,
 * then save it as a file or make it the ringtone or the alarm sound.
 */
@OptIn(UnstableApi::class)
@kotlin.OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ExportDialog(song: SongEntity, onDismiss: () -> Unit) {
    val container = LocalAppContainer.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val exporter = container.exporter
    val duration = song.durationSec * 1000L
    var range by remember { mutableStateOf(SongExport.fullRange(duration)) }
    var previewing by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf<String?>(null) }
    var message by remember { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf(false) }
    var needsPermission by remember { mutableStateOf(false) }
    var pending by remember { mutableStateOf<SongExporter.Output?>(null) }
    val whole = SongExport.isWhole(range, duration)

    // The preview: its own little player, so the queue and the notification stay as they are.
    val preview = remember {
        ExoPlayer.Builder(context)
            .setMediaSourceFactory(DefaultMediaSourceFactory(container.playbackDataSourceFactory()))
            .build()
    }
    DisposableEffect(preview) {
        val listener = object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) { previewing = isPlaying }
            override fun onPlaybackStateChanged(state: Int) { if (state == Player.STATE_ENDED) previewing = false }
        }
        preview.addListener(listener)
        onDispose { preview.removeListener(listener); preview.release() }
    }

    fun stopPreview() { preview.stop(); previewing = false }

    fun playPreview() {
        if (previewing) { stopPreview(); return }
        val url = container.api.streamUrl(song.id, 0) ?: return
        container.player.pause()
        preview.setMediaItem(
            MediaItem.Builder().setUri(url).setCustomCacheKey(cacheKeyFor(song.id, 0))
                .setClippingConfiguration(
                    MediaItem.ClippingConfiguration.Builder().setStartPositionMs(range.first).setEndPositionMs(range.last).build(),
                )
                .build(),
        )
        preview.prepare()
        preview.play()
    }

    val saveLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("audio/*")) { uri: Uri? ->
        val out = pending ?: return@rememberLauncherForActivityResult
        pending = null
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            busy = "Saving…"
            runCatching { exporter.saveTo(out, uri) }
                .onSuccess { message = "Saved ${out.name}"; error = false }
                .onFailure { message = it.message ?: "Couldn't save"; error = true }
            busy = null
        }
    }

    /** Renders the part (or takes the whole file), then does [then] with it. */
    fun withOutput(what: String, then: suspend (SongExporter.Output) -> Unit) {
        stopPreview()
        scope.launch {
            busy = if (whole) "Getting the song…" else "Cutting the part…"
            message = null
            runCatching { then(exporter.render(song, range)) }
                .onFailure { message = it.message ?: "Couldn't $what"; error = true }
            busy = null
        }
    }

    fun setAs(sound: SongExporter.Sound) {
        if (!exporter.canSetSounds()) { needsPermission = true; return }
        needsPermission = false
        withOutput("set the ${sound.label}") { out ->
            exporter.setAs(out, sound)
            message = "Your ${sound.label} is now “${out.name.substringBeforeLast('.')}”"
            error = false
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        title = { Text("Export “${song.title}”") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    "Drag the handles to keep only a part, or use the whole song.",
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                RangeSlider(
                    value = range.first.toFloat()..range.last.toFloat(),
                    onValueChange = { r ->
                        range = SongExport.clamp(r.start.toLong(), r.endInclusive.toLong(), duration)
                        if (previewing) stopPreview()
                    },
                    valueRange = 0f..duration.coerceAtLeast(SongExport.MIN_MS).toFloat(),
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    OutlinedButton(onClick = ::playPreview, enabled = busy == null) {
                        Icon(if (previewing) Icons.Rounded.Stop else Icons.Rounded.PlayArrow, null, Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(if (previewing) "Stop" else "Play")
                    }
                    Spacer(Modifier.width(12.dp))
                    Text(
                        if (whole) "Whole song · ${SongExport.time(duration)}" else SongExport.label(range),
                        style = MaterialTheme.typography.labelLarge,
                    )
                }
                ExportButton(Icons.Rounded.SaveAlt, if (whole) "Save to files" else "Save part to files", busy == null) {
                    withOutput("save") { out -> pending = out; saveLauncher.launch(out.name) }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ExportButton(Icons.Rounded.RingVolume, "Ringtone", busy == null, Modifier.weight(1f)) { setAs(SongExporter.Sound.Ringtone) }
                    ExportButton(Icons.Rounded.Alarm, "Alarm", busy == null, Modifier.weight(1f)) { setAs(SongExporter.Sound.Alarm) }
                }
                if (needsPermission) {
                    Text(
                        "To change the ringtone or alarm sound, allow musikbox to modify system settings, then tap again.",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    TextButton(onClick = {
                        context.startActivity(
                            Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS, Uri.parse("package:${context.packageName}"))
                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                        )
                    }) { Text("Open settings") }
                }
                busy?.let {
                    Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                }
                message?.let {
                    Text(it, style = MaterialTheme.typography.bodySmall, color = if (error) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary)
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Close") } },
    )
}

@Composable
private fun ExportButton(icon: ImageVector, label: String, enabled: Boolean, modifier: Modifier = Modifier.fillMaxWidth(), onClick: () -> Unit) {
    FilledTonalButton(onClick = onClick, enabled = enabled, modifier = modifier) {
        Icon(icon, null, Modifier.size(18.dp))
        Spacer(Modifier.width(8.dp))
        Text(label)
    }
}
