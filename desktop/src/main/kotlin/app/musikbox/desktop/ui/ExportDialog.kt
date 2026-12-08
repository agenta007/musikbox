package app.musikbox.desktop.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RangeSlider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.musikbox.data.SongExport
import app.musikbox.desktop.data.Song
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.File
import javax.swing.JFileChooser
import javax.swing.filechooser.FileNameExtensionFilter

/**
 * Export / trim: the two handles pick the part (all of it to begin with), ▶ plays that part,
 * and Save writes it to a file: the original file when it's the whole song.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ExportDialog(song: Song, onDismiss: () -> Unit) {
    val c = LocalContainer.current
    val scope = rememberCoroutineScope()
    val duration = song.durationSec * 1000L
    var range by remember { mutableStateOf(SongExport.fullRange(duration)) }
    var previewing by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf<String?>(null) }
    var message by remember { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf(false) }
    val whole = SongExport.isWhole(range, duration)

    DisposableEffect(Unit) { onDispose { c.exporter.stopPreview() } }
    // The preview ends by itself at the end handle.
    LaunchedEffect(previewing) {
        while (previewing) {
            delay(200)
            if (!c.exporter.previewing) previewing = false
        }
    }

    fun preview() {
        if (previewing) { c.exporter.stopPreview(); previewing = false; return }
        scope.launch {
            busy = "Getting the song…"
            runCatching { c.exporter.source(song) }
                .onSuccess { file ->
                    c.player.pause()
                    c.exporter.startPreview(file, range, c.player.state.value.volume)
                    previewing = true
                }
                .onFailure { message = it.message ?: "Couldn't get the song"; error = true }
            busy = null
        }
    }

    fun save() {
        c.exporter.stopPreview(); previewing = false
        val ext = song.suffix?.takeIf { it.isNotBlank() } ?: "mp3"
        val name = SongExport.fileName(song.artist, song.title, ext, range.takeUnless { whole })
        val folder = c.settings.current.exportDir?.let(::File)?.takeIf { it.isDirectory } ?: musicFolder()
        val chooser = JFileChooser(folder).apply {
            dialogTitle = "Save “${song.title}”"
            selectedFile = File(folder, name)
            fileFilter = FileNameExtensionFilter("${ext.uppercase()} audio", ext)
        }
        if (chooser.showSaveDialog(null) != JFileChooser.APPROVE_OPTION) return
        val target = chooser.selectedFile.let { if (it.extension.isEmpty()) File(it.path + ".$ext") else it }
        c.settings.update { it.copy(exportDir = target.parent) }
        scope.launch {
            busy = if (whole) "Saving…" else "Cutting the part…"
            message = null
            runCatching { c.exporter.export(song, range, target) }
                .onSuccess { message = "Saved to ${target.path}"; error = false }
                .onFailure { message = it.message ?: "Couldn't save"; error = true }
            busy = null
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        title = { Text("Export “${song.title}”") },
        text = {
            Column(Modifier.widthIn(min = 420.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    "Drag the handles to keep only a part, or save the whole song as it is.",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                RangeSlider(
                    value = range.first.toFloat()..range.last.toFloat(),
                    onValueChange = { r ->
                        range = SongExport.clamp(r.start.toLong(), r.endInclusive.toLong(), duration)
                        if (previewing) { c.exporter.stopPreview(); previewing = false }
                    },
                    valueRange = 0f..duration.coerceAtLeast(SongExport.MIN_MS).toFloat(),
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    OutlinedButton(onClick = ::preview, enabled = busy == null) {
                        Icon(if (previewing) Icons.Rounded.Stop else Icons.Rounded.PlayArrow, null, Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(if (previewing) "Stop" else "Play part")
                    }
                    Spacer(Modifier.width(14.dp))
                    Text(
                        if (whole) "Whole song · ${SongExport.time(duration)}" else SongExport.label(range),
                        style = MaterialTheme.typography.labelLarge,
                    )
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
        confirmButton = {
            TextButton(onClick = ::save, enabled = busy == null) { Text(if (whole) "Save file…" else "Save part…") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Close") } },
    )
}

/** The user's Music folder (XDG_MUSIC_DIR), else the home folder. */
private fun musicFolder(): File {
    val home = File(System.getProperty("user.home"))
    val xdg = runCatching {
        File(System.getenv("XDG_CONFIG_HOME") ?: "$home/.config", "user-dirs.dirs").readLines()
            .firstOrNull { it.startsWith("XDG_MUSIC_DIR=") }
            ?.substringAfter('=')?.trim('"')?.replace("\$HOME", home.path)
    }.getOrNull()
    return listOfNotNull(xdg?.let(::File), File(home, "Music")).firstOrNull { it.isDirectory } ?: home
}
