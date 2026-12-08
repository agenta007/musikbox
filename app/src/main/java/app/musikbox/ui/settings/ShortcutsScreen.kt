package app.musikbox.ui.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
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
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.musikbox.shortcuts.KeyCombo
import app.musikbox.shortcuts.ShortcutAction
import app.musikbox.ui.AndroidKeys
import app.musikbox.ui.LocalAppContainer
import app.musikbox.ui.LocalBottomInset
import app.musikbox.ui.Shortcuts
import app.musikbox.ui.label
import kotlinx.coroutines.launch

/** What the dialog is for: a new key for [action], or another key in place of [replacing]. */
private data class Recording(val action: ShortcutAction, val replacing: KeyCombo?)

/**
 * Settings → Keyboard shortcuts, for a keyboard plugged in or paired: every action with its
 * keys. Tap a key to change it, × to remove it, + to give the action another one.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ShortcutsScreen(onBack: () -> Unit) {
    val container = LocalAppContainer.current
    val settings by container.settings.settings.collectAsStateWithLifecycle()
    val bindings = Shortcuts.bindings(settings.shortcuts)
    var recording by remember { mutableStateOf<Recording?>(null) }

    fun save(b: Map<ShortcutAction, List<KeyCombo>>) =
        container.scope.launch { container.settings.setShortcuts(Shortcuts.toSettings(b)) }

    Column(Modifier.fillMaxSize().statusBarsPadding()) {
        Row(Modifier.fillMaxWidth().height(56.dp).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back") }
            Text("Keyboard shortcuts", style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
            if (settings.shortcuts != null) TextButton(onClick = { save(Shortcuts.bindings(null)) }) { Text("Reset") }
        }
        LazyColumn(contentPadding = PaddingValues(bottom = LocalBottomInset.current + 24.dp)) {
            item {
                Text(
                    "For a keyboard plugged in or paired. Tap a key to change it, × to remove it, + to add another.",
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp),
                )
            }
            items(Shortcuts.actions, key = { it.name }) { action ->
                Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(action.label, style = MaterialTheme.typography.bodyLarge)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        val keys = bindings[action].orEmpty()
                        if (keys.isEmpty()) {
                            Text(
                                "None", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.align(Alignment.CenterVertically).padding(end = 4.dp),
                            )
                        }
                        keys.forEach { combo ->
                            KeyChip(combo, onEdit = { recording = Recording(action, combo) }, onRemove = { save(Shortcuts.remove(bindings, action, combo)) })
                        }
                        IconButton(onClick = { recording = Recording(action, null) }, modifier = Modifier.size(36.dp)) {
                            Icon(Icons.Rounded.Add, "Add a shortcut for ${action.label}", Modifier.size(20.dp))
                        }
                    }
                }
            }
            item {
                Text(
                    "Media keys (play, pause, next) always work, through Android's media controls. While you type in a search " +
                        "field, only shortcuts with Ctrl, Alt or Super for searching and going somewhere work.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 24.dp, vertical = 16.dp),
                )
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
        Modifier.height(36.dp).clip(RoundedCornerShape(10.dp)).background(MaterialTheme.colorScheme.surfaceContainerHigh),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            combo.label, style = MaterialTheme.typography.labelLarge,
            modifier = Modifier.clickable(onClick = onEdit).padding(start = 12.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
        )
        IconButton(onClick = onRemove, modifier = Modifier.size(32.dp)) {
            Icon(Icons.Rounded.Close, "Remove ${combo.label}", Modifier.size(16.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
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
                Text("For “${r.action.label}”. Press the keys on the keyboard, e.g. Ctrl + L. Esc cancels.", color = MaterialTheme.colorScheme.onSurfaceVariant)
                Box(
                    Modifier.fillMaxWidth().height(56.dp).clip(RoundedCornerShape(12.dp))
                        .background(MaterialTheme.colorScheme.surfaceContainerHighest)
                        .focusRequester(focus).focusable()
                        .clickable { runCatching { focus.requestFocus() } }
                        .onPreviewKeyEvent { e ->
                            // The phone's own back key still closes the dialog.
                            if (e.key == Key.Back) return@onPreviewKeyEvent false
                            if (e.type != KeyEventType.KeyDown) return@onPreviewKeyEvent true
                            when {
                                e.key == Key.Escape -> onDismiss()
                                AndroidKeys.isModifier(e.key.nativeKeyCode) -> Unit // wait for the key itself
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
