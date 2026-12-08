package app.musikbox.ui.components

import app.musikbox.ui.tracksTextFocus
import android.Manifest
import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.MicOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.app.ActivityCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.musikbox.data.local.PlaylistItem
import app.musikbox.ui.LocalAppContainer
import app.musikbox.voice.PlaylistNumbers
import app.musikbox.voice.VoiceState
import app.musikbox.voice.label
import kotlinx.coroutines.launch

/** The voice switch on Home: on = listening for "play 3" and the like. */
@Composable
fun VoiceSwitch(modifier: Modifier = Modifier) {
    val container = LocalAppContainer.current
    val context = LocalContext.current
    val settings by container.settings.settings.collectAsStateWithLifecycle()
    val state by container.voice.state.collectAsStateWithLifecycle()
    val on = settings.voiceCommands
    val failed = state is VoiceState.Failed || state == VoiceState.NeedsMicrophone

    val askMic = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) {
            container.scope.launch { container.voice.setEnabled(true) }
        } else {
            val activity = context as? Activity
            // Denied for good: the system won't ask again, so the app's settings are the only way.
            if (activity != null && !ActivityCompat.shouldShowRequestPermissionRationale(activity, Manifest.permission.RECORD_AUDIO)) {
                context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null)))
            }
        }
    }
    fun toggle(want: Boolean) {
        if (want && !container.voice.hasMicrophone) askMic.launch(Manifest.permission.RECORD_AUDIO)
        else container.scope.launch { container.voice.setEnabled(want) }
    }

    Row(
        modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(MaterialTheme.colorScheme.surfaceContainerHigh)
            .clickable { toggle(!on) }.padding(start = 14.dp, end = 12.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(24.dp), contentAlignment = Alignment.Center) {
            if (on && (state is VoiceState.Downloading || state == VoiceState.Starting)) {
                CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
            } else {
                Icon(
                    if (on) Icons.Rounded.Mic else Icons.Rounded.MicOff, null,
                    tint = when {
                        on && failed -> MaterialTheme.colorScheme.error
                        on -> MaterialTheme.colorScheme.primary
                        else -> MaterialTheme.colorScheme.onSurfaceVariant
                    },
                )
            }
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text("Voice commands", style = MaterialTheme.typography.titleSmall)
            Text(
                state.takeIf { on }?.label() ?: "Say \"play 3\" to play saved playlist 3",
                style = MaterialTheme.typography.bodySmall,
                color = if (on && failed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(Modifier.width(12.dp))
        Switch(checked = on, onCheckedChange = ::toggle)
    }
}

/** A saved playlist's number, as said in "play 3". */
@Composable
fun NumberBadge(n: Int, modifier: Modifier = Modifier, size: Dp = 20.dp) {
    Box(
        modifier.defaultMinSize(size, size).clip(RoundedCornerShape(size / 3)).background(MaterialTheme.colorScheme.primary)
            .padding(horizontal = 3.dp).clearAndSetSemantics { contentDescription = "Number $n" },
        contentAlignment = Alignment.Center,
    ) {
        Text(
            n.toString(), color = MaterialTheme.colorScheme.onPrimary, fontWeight = FontWeight.Bold,
            style = MaterialTheme.typography.labelMedium.copy(fontSize = (size.value * 0.55f).sp, fontFeatureSettings = "tnum"),
        )
    }
}

/** Give a saved playlist another number; see [NumberDialog]. */
@Composable
fun RenumberDialog(p: PlaylistItem, onDismiss: () -> Unit) {
    val container = LocalAppContainer.current
    val saved by container.library.saved.collectAsStateWithLifecycle(emptyList())
    NumberDialog(p.name, p.number, { n -> saved.firstOrNull { it.number == n && it.id != p.id }?.name }, "play", onDismiss) { container.scope.launch { container.library.renumber(p.id, it) } }
}

/**
 * Pick the number of a saved playlist or favourite station ([word]: "play" or "radio"). When
 * another one has that number, asks first, naming both, then swaps: it takes [name]'s old number.
 */
@Composable
fun NumberDialog(name: String, current: Int?, holderOf: (Int) -> String?, word: String, onDismiss: () -> Unit, onSave: (Int) -> Unit) {
    // Starts selected, so typing replaces the current number.
    var field by remember { current?.toString().orEmpty().let { mutableStateOf(TextFieldValue(it, TextRange(0, it.length))) } }
    val n = field.text.toIntOrNull()?.takeIf { it in 1..PlaylistNumbers.MAX }
    val holder = n?.let(holderOf)
    var confirmSwap by remember { mutableStateOf<String?>(null) }

    fun save(number: Int) { onSave(number); onDismiss() }

    confirmSwap?.let { other ->
        AlertDialog(
            onDismissRequest = { confirmSwap = null },
            title = { Text("Swap numbers?") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("Number $n already belongs to $other.", color = MaterialTheme.colorScheme.onSurfaceVariant)
                    SwapLine(name, current, n!!)
                    SwapLine(other, n, current)
                }
            },
            confirmButton = { TextButton(onClick = { save(n!!) }) { Text("Swap") } },
            dismissButton = { TextButton(onClick = { confirmSwap = null }) { Text("Back") } },
        )
        return
    }

    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Number for $name") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Say \"$word ${n ?: current ?: 1}\" to play it.", color = MaterialTheme.colorScheme.onSurfaceVariant)
                OutlinedTextField(
                    value = field, onValueChange = { v -> field = v.copy(text = v.text.filter(Char::isDigit).take(2)) }, singleLine = true,
                    label = { Text("Number, 1–${PlaylistNumbers.MAX}") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.focusRequester(focus).tracksTextFocus(),
                )
                if (holder != null) Text(
                    "Number $n belongs to $holder.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    when {
                        n == null -> Unit
                        n == current -> onDismiss()
                        holder != null -> confirmSwap = holder
                        else -> save(n)
                    }
                },
                enabled = n != null,
            ) { Text(if (holder != null) "Swap…" else "Save") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

/** "Gym   12 → 1" */
@Composable
private fun SwapLine(name: String, from: Int?, to: Int?) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(name, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
        Spacer(Modifier.width(12.dp))
        if (from != null) NumberBadge(from) else Text("–", color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text("  →  ", color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (to != null) NumberBadge(to) else Text("next free", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
