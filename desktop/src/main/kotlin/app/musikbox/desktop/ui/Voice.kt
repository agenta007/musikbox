package app.musikbox.desktop.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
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
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.musikbox.desktop.data.PlaylistItem
import app.musikbox.voice.PlaylistNumbers
import app.musikbox.voice.VoiceState
import app.musikbox.voice.label

/** The "Hey musikbox" switch on Home: on = listening for "play 3" and the like. */
@Composable
fun VoiceSwitch(modifier: Modifier = Modifier) {
    val c = LocalContainer.current
    val settings by c.settings.state.collectAsState()
    val state by c.voice.state.collectAsState()
    val on = settings.voiceCommands
    val failed = state is VoiceState.Failed
    Row(
        modifier.clip(RoundedCornerShape(14.dp)).background(MaterialTheme.colorScheme.surfaceContainerHigh)
            .clickable { c.voice.setEnabled(!on) }.padding(start = 14.dp, end = 10.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(24.dp), contentAlignment = Alignment.Center) {
            when {
                state is VoiceState.Downloading || state == VoiceState.Starting -> CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                else -> Icon(
                    if (on) Icons.Rounded.Mic else Icons.Rounded.MicOff, null,
                    tint = when {
                        failed -> MaterialTheme.colorScheme.error
                        on -> MaterialTheme.colorScheme.primary
                        else -> MaterialTheme.colorScheme.onSurfaceVariant
                    },
                )
            }
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.widthIn(max = 260.dp)) {
            Text("Hey musikbox", style = MaterialTheme.typography.titleSmall)
            Text(
                state.label() ?: "Play a saved playlist by its number",
                style = MaterialTheme.typography.bodySmall,
                color = if (failed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(Modifier.width(12.dp))
        Switch(checked = on, onCheckedChange = { c.voice.setEnabled(it) })
    }
}

/** A saved playlist's number, as said in "hey musikbox, play 3". */
@Composable
fun NumberBadge(n: Int, modifier: Modifier = Modifier, size: Dp = 22.dp) {
    Box(
        modifier.defaultMinSize(size, size).clip(RoundedCornerShape(size / 3)).background(MaterialTheme.colorScheme.primary)
            .padding(horizontal = 4.dp).clearAndSetSemantics { contentDescription = "Number $n" },
        contentAlignment = Alignment.Center,
    ) {
        Text(
            n.toString(), color = MaterialTheme.colorScheme.onPrimary, fontWeight = FontWeight.Bold,
            style = MaterialTheme.typography.labelMedium.copy(fontSize = (size.value * 0.55f).sp, fontFeatureSettings = "tnum"),
        )
    }
}

/** Pick a saved playlist's number; whichever playlist had it swaps to this one's old number. */
@Composable
fun RenumberDialog(p: PlaylistItem, onDismiss: () -> Unit) {
    val c = LocalContainer.current
    val saved by c.library.saved.collectAsState()
    // Starts selected, so typing replaces the current number.
    var field by remember { p.number?.toString().orEmpty().let { mutableStateOf(TextFieldValue(it, TextRange(0, it.length))) } }
    val n = field.text.toIntOrNull()?.takeIf { it in 1..PlaylistNumbers.MAX }
    val holder = n?.let { want -> saved.firstOrNull { it.number == want && it.id != p.id } }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        title = { Text("Number for ${p.name}") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Say \"hey musikbox, play ${n ?: p.number ?: 1}\" to play it.", color = MaterialTheme.colorScheme.onSurfaceVariant)
                OutlinedTextField(
                    value = field, onValueChange = { v -> field = v.copy(text = v.text.filter(Char::isDigit).take(2)) }, singleLine = true,
                    label = { Text("Number, 1–${PlaylistNumbers.MAX}") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.focusRequester(focus),
                )
                if (holder != null) Text(
                    "${holder.name} has it now and will get ${p.number ?: "a free number"} instead.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        confirmButton = {
            TextButton(onClick = { n?.let { c.library.renumber(p.id, it) }; onDismiss() }, enabled = n != null) { Text("Save") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}
