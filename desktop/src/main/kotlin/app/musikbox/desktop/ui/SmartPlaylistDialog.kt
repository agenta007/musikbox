package app.musikbox.desktop.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowDropDown
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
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
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.musikbox.data.SmartRules
import app.musikbox.data.remote.SmartPlaylist
import app.musikbox.data.remote.SmartPreview
import app.musikbox.ui.components.songsLabel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Makes a smart playlist on musikbox-server, or ([editId]) changes one's name and rules. What
 * the rules pick shows as they're changed. [onSaved] gets the playlist as saved.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SmartPlaylistDialog(editId: String?, onDismiss: () -> Unit, onSaved: (SmartPlaylist) -> Unit) {
    val c = LocalContainer.current
    val snackbar = LocalSnackbar.current
    var name by remember { mutableStateOf("") }
    var rules by remember { mutableStateOf(SmartRules()) }
    var loaded by remember { mutableStateOf(editId == null) }
    var genres by remember { mutableStateOf<List<String>>(emptyList()) }
    var preview by remember { mutableStateOf<Result<SmartPreview>?>(null) }
    var saving by remember { mutableStateOf(false) }
    var moreGenre by remember { mutableStateOf("") }
    var artists by remember { mutableStateOf("") }

    LaunchedEffect(editId) {
        if (editId != null) {
            runCatching { c.server.api.smartPlaylists().firstOrNull { it.id == editId } }
                .onSuccess { found ->
                    if (found == null) { snackbar.showSnackbar("That smart playlist is gone"); onDismiss(); return@LaunchedEffect }
                    name = found.name; rules = found.rules; artists = found.rules.artists.joinToString(", ")
                    loaded = true
                }
                .onFailure { snackbar.showSnackbar("Couldn't read its rules: ${it.message}"); onDismiss(); return@LaunchedEffect }
        }
        genres = runCatching { c.api.getGenres().sortedByDescending { it.songCount }.map { it.value }.filter { it.isNotBlank() } }.getOrDefault(emptyList())
    }
    // What the rules pick, asked again a moment after each change.
    LaunchedEffect(rules, loaded) {
        if (!loaded) return@LaunchedEffect
        delay(350)
        preview = runCatching { c.server.api.previewSmartPlaylist(rules) }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        title = { Text(if (editId == null) "New smart playlist" else "Edit smart playlist") },
        text = {
            Column(Modifier.width(620.dp).heightIn(max = 620.dp).verticalScroll(rememberScrollState())) {
                if (editId == null) {
                    Text("Start from", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        SmartRules.PRESETS.forEach { (label, preset) ->
                            FilterChip(
                                selected = rules == preset, shape = RoundedCornerShape(50),
                                onClick = {
                                    rules = preset; artists = ""
                                    if (name.isBlank() || SmartRules.PRESETS.any { it.first == name }) name = label
                                },
                                label = { Text(label) },
                            )
                        }
                    }
                    Spacer(Modifier.height(12.dp))
                }
                OutlinedTextField(name, { name = it.take(100) }, label = { Text("Name") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                Spacer(Modifier.height(16.dp))

                Label("Genres (any of them; none picked: any genre)")
                val shownGenres = (rules.genres + genres.take(24)).distinctBy { it.lowercase() }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    shownGenres.forEach { g ->
                        val on = rules.genres.any { it.equals(g, ignoreCase = true) }
                        FilterChip(
                            selected = on, shape = RoundedCornerShape(50), label = { Text(g) },
                            onClick = { rules = rules.copy(genres = if (on) rules.genres.filterNot { it.equals(g, true) } else rules.genres + g) },
                        )
                    }
                }
                OutlinedTextField(
                    moreGenre, { moreGenre = it }, singleLine = true, placeholder = { Text("Another genre, then Enter") },
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = {
                        val g = moreGenre.trim()
                        if (g.isNotEmpty() && rules.genres.none { it.equals(g, true) }) rules = rules.copy(genres = rules.genres + g)
                        moreGenre = ""
                    }),
                    modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                )
                Spacer(Modifier.height(12.dp))
                OutlinedTextField(
                    artists,
                    { artists = it; rules = rules.copy(artists = it.split(',').map(String::trim).filter(String::isNotEmpty)) },
                    label = { Text("Artists (comma between; empty: anyone)") }, singleLine = true, modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(16.dp))

                Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                    Choice("Added to the library within", rules.addedWithinDays, SmartRules.DAY_CHOICES, SmartRules::daysLabel, Modifier.weight(1f)) {
                        rules = rules.copy(addedWithinDays = it)
                    }
                    Choice("Not played for", rules.unplayedForDays, SmartRules.DAY_CHOICES, SmartRules::daysLabel, Modifier.weight(1f)) {
                        rules = rules.copy(unplayedForDays = it)
                    }
                }
                Spacer(Modifier.height(12.dp))
                Label("Plays")
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    SmartRules.Played.entries.forEach { p ->
                        FilterChip(selected = rules.played == p, onClick = { rules = rules.copy(played = p) }, label = { Text(p.label) }, shape = RoundedCornerShape(50))
                    }
                }
                Spacer(Modifier.height(8.dp))
                Label("Rating")
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    (0..5).forEach { n ->
                        FilterChip(
                            selected = rules.minRating == n, onClick = { rules = rules.copy(minRating = n) }, shape = RoundedCornerShape(50),
                            label = { Text(if (n == 0) "Any" else "★".repeat(n) + if (n < 5) "+" else "") },
                        )
                    }
                }
                Check("Starred songs only", rules.starredOnly) { rules = rules.copy(starredOnly = it) }
                Check("Songs in the tracks pool only", rules.poolOnly) { rules = rules.copy(poolOnly = it) }
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                    Choice("Order", rules.order, SmartRules.Order.entries, { it.label }, Modifier.weight(1f)) { rules = rules.copy(order = it) }
                    Choice("At most", rules.limit, SmartRules.LIMIT_CHOICES, { "$it songs" }, Modifier.weight(1f)) { rules = rules.copy(limit = it) }
                }
                Spacer(Modifier.height(16.dp))
                PreviewBox(preview)
            }
        },
        confirmButton = {
            TextButton(
                enabled = loaded && name.isNotBlank() && !saving,
                onClick = {
                    saving = true
                    c.scope.launch {
                        runCatching { c.server.api.saveSmartPlaylist(editId, name.trim(), rules) }
                            .onSuccess { saved ->
                                c.library.sync(force = true)
                                onSaved(saved)
                            }
                            .onFailure { snackbar.showSnackbar("Couldn't save it: ${it.message}") }
                        saving = false
                    }
                },
            ) { Text(if (editId == null) "Make playlist" else "Save") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@Composable
private fun Label(text: String) {
    Text(text, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(bottom = 4.dp))
}

@Composable
private fun Check(text: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Checkbox(checked, onChange)
        Text(text, style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
private fun <T> Choice(label: String, value: T, options: List<T>, text: (T) -> String, modifier: Modifier = Modifier, onPick: (T) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Column(modifier) {
        Label(label)
        Box {
            OutlinedButton(onClick = { open = true }, modifier = Modifier.fillMaxWidth()) {
                Text(text(value), modifier = Modifier.weight(1f), maxLines = 1)
                Icon(Icons.Rounded.ArrowDropDown, null)
            }
            DropdownMenu(open, { open = false }) {
                options.forEach { o -> DropdownMenuItem(text = { Text(text(o)) }, onClick = { onPick(o); open = false }) }
            }
        }
    }
}

@Composable
private fun PreviewBox(preview: Result<SmartPreview>?) {
    Surface(color = MaterialTheme.colorScheme.surfaceContainerHighest, shape = RoundedCornerShape(12.dp), modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(14.dp)) {
            when {
                preview == null -> Text("Looking…", color = MaterialTheme.colorScheme.onSurfaceVariant)
                preview.isFailure -> Text("Couldn't ask the server: ${preview.exceptionOrNull()?.message}", color = MaterialTheme.colorScheme.error)
                else -> {
                    val p = preview.getOrThrow()
                    Text(if (p.count == 0) "No songs fit these rules yet" else songsLabel(p.count), style = MaterialTheme.typography.titleSmall)
                    Text(p.description, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    if (p.songs.isNotEmpty()) Spacer(Modifier.height(8.dp))
                    p.songs.take(6).forEach { s ->
                        Text(
                            "${s.title} — ${s.artist}", style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
    }
}
