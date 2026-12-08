package app.musikbox.desktop.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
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
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.nativeKeyCode
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.unit.dp
import app.musikbox.shortcuts.KeyCombo
import app.musikbox.shortcuts.ShortcutAction

/** What the dialog is for: a new key for [action], or another key in place of [replacing]. */
private data class Recording(val action: ShortcutAction, val replacing: KeyCombo?)

/**
 * Settings → Keyboard: every action with its keys. Click a key to change it, × to remove it,
 * + to give the action another one.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ShortcutSettings() {
    val c = LocalContainer.current
    val settings by c.settings.state.collectAsState()
    val bindings = Shortcuts.bindings(settings.shortcuts)
    var recording by remember { mutableStateOf<Recording?>(null) }

    fun save(b: Map<ShortcutAction, List<KeyCombo>>) = c.settings.update { it.copy(shortcuts = Shortcuts.toSettings(b)) }

    Column(Modifier.widthIn(max = 760.dp).fillMaxWidth().padding(vertical = 6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                "Click a key to change it, × to remove it, + to add another.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1f),
            )
            if (settings.shortcuts != null) TextButton(onClick = { save(Shortcuts.bindings(null)) }) { Text("Reset to defaults") }
        }
        Shortcuts.actions.forEach { action ->
            Row(Modifier.fillMaxWidth().padding(vertical = 3.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(action.label, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.width(220.dp))
                FlowRow(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    val keys = bindings[action].orEmpty()
                    if (keys.isEmpty()) {
                        Text(
                            "None", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.align(Alignment.CenterVertically).padding(end = 4.dp),
                        )
                    }
                    keys.forEach { combo ->
                        KeyChip(combo, onEdit = { recording = Recording(action, combo) }, onRemove = { save(Shortcuts.remove(bindings, action, combo)) })
                    }
                    IconButton(onClick = { recording = Recording(action, null) }, modifier = Modifier.size(30.dp)) {
                        Icon(Icons.Rounded.Add, "Add a shortcut for ${action.label}", Modifier.size(18.dp))
                    }
                }
            }
        }
        listOf("Esc" to "Closes Now Playing", "Media keys" to "Work system-wide via MPRIS").forEach { (k, v) ->
            Row(Modifier.padding(vertical = 3.dp)) {
                Text(v, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.width(220.dp))
                Text(k, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }

    recording?.let { r ->
        RecordDialog(r, bindings, onDismiss = { recording = null }) { combo ->
            save(Shortcuts.assign(bindings, r.action, combo, r.replacing))
            recording = null
        }
    }
}

@Composable
private fun KeyChip(combo: KeyCombo, onEdit: () -> Unit, onRemove: () -> Unit) {
    Row(
        Modifier.height(30.dp).clip(RoundedCornerShape(8.dp)).background(MaterialTheme.colorScheme.surfaceContainerHigh),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            combo.label, style = MaterialTheme.typography.labelLarge,
            modifier = Modifier.clickable(onClick = onEdit).pointerHoverIcon(PointerIcon.Hand).padding(start = 10.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
        )
        IconButton(onClick = onRemove, modifier = Modifier.size(26.dp)) {
            Icon(Icons.Rounded.Close, "Remove ${combo.label}", Modifier.size(14.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/** Waits for the keys to be pressed; asks before taking a key from another action. */
@Composable
private fun RecordDialog(
    r: Recording,
    bindings: Map<ShortcutAction, List<KeyCombo>>,
    onDismiss: () -> Unit,
    onSave: (KeyCombo) -> Unit,
) {
    var pressed by remember { mutableStateOf<KeyCombo?>(null) }
    val owner = pressed?.let { p -> Shortcuts.find(bindings, p)?.takeIf { it != r.action } }
    val focus = remember { FocusRequester() }
    DisposableEffect(Unit) {
        Shortcuts.recording = true
        onDispose { Shortcuts.recording = false }
    }
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        title = { Text(if (r.replacing != null) "Change ${r.replacing.label}" else "New shortcut") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("For “${r.action.label}”. Press the keys, e.g. Ctrl + L. Esc cancels.", color = MaterialTheme.colorScheme.onSurfaceVariant)
                Box(
                    Modifier.fillMaxWidth().height(56.dp).clip(RoundedCornerShape(10.dp))
                        .background(MaterialTheme.colorScheme.surfaceContainerHighest)
                        .focusRequester(focus).focusable()
                        .onPreviewKeyEvent { e ->
                            if (e.type != KeyEventType.KeyDown) return@onPreviewKeyEvent true
                            when {
                                e.key == Key.Escape -> onDismiss()
                                AwtKeys.isModifier(e.key.nativeKeyCode) -> Unit // wait for the key itself
                                else -> pressed = KeyCombo(e.key.nativeKeyCode, e.isCtrlPressed, e.isShiftPressed, e.isAltPressed, e.isMetaPressed)
                            }
                            true
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    Text(pressed?.label ?: "Waiting for keys…", style = MaterialTheme.typography.titleMedium)
                }
                when {
                    owner != null -> Text(
                        "${pressed!!.label} is the shortcut for “${owner.label}”. Using it here removes it there.",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error,
                    )
                    pressed != null && r.action.whileTyping && !pressed!!.isCommand -> Text(
                        "Without Ctrl, Alt or Super it won't work while typing in a search field.",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { pressed?.let(onSave) }, enabled = pressed != null) {
                Text(if (owner != null) "Use here" else "Save")
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}
