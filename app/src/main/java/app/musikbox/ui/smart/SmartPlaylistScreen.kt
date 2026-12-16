package app.musikbox.ui.smart

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.ArrowDropDown
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.musikbox.data.SmartRules
import app.musikbox.data.remote.SmartPreview
import app.musikbox.ui.LocalAppContainer
import app.musikbox.ui.LocalBottomInset
import app.musikbox.ui.LocalSnackbar
import app.musikbox.ui.components.songsLabel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Makes a smart playlist on musikbox-server ([editId] empty), or changes one's name and rules.
 * What the rules pick shows as they're changed. [onSaved] gets the saved playlist's id.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SmartPlaylistScreen(editId: String, onBack: () -> Unit, onSaved: (String) -> Unit) {
    val container = LocalAppContainer.current
    val snackbar = LocalSnackbar.current
    val scope = rememberCoroutineScope()
    val editing = editId.isNotEmpty()
    var name by remember { mutableStateOf("") }
    var rules by remember { mutableStateOf(SmartRules()) }
    var loaded by remember { mutableStateOf(!editing) }
    var genres by remember { mutableStateOf<List<String>>(emptyList()) }
    var preview by remember { mutableStateOf<Result<SmartPreview>?>(null) }
    var saving by remember { mutableStateOf(false) }
    var moreGenre by remember { mutableStateOf("") }
    var artists by remember { mutableStateOf("") }

    LaunchedEffect(editId) {
        if (editing) {
            val found = runCatching { container.serverApi.smartPlaylists().firstOrNull { it.id == editId } }
            if (found.isFailure || found.getOrNull() == null) {
                snackbar.showSnackbar(found.exceptionOrNull()?.let { "Couldn't read its rules: ${it.message}" } ?: "That smart playlist is gone")
                onBack()
                return@LaunchedEffect
            }
            val p = found.getOrThrow()!!
            name = p.name; rules = p.rules; artists = p.rules.artists.joinToString(", ")
            loaded = true
        }
        genres = runCatching { container.api.getGenres().sortedByDescending { it.songCount }.map { it.value }.filter { it.isNotBlank() } }.getOrDefault(emptyList())
    }
    // What the rules pick, asked again a moment after each change.
    LaunchedEffect(rules, loaded) {
        if (!loaded) return@LaunchedEffect
        delay(400)
        preview = runCatching { container.serverApi.previewSmartPlaylist(rules) }
    }

    Column(Modifier.fillMaxSize().imePadding()) {
        Row(Modifier.statusBarsPadding().height(56.dp).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back") }
            Text(if (editing) "Edit smart playlist" else "New smart playlist", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
            Button(
                enabled = loaded && name.isNotBlank() && !saving,
                onClick = {
                    saving = true
                    scope.launch {
                        runCatching { container.serverApi.saveSmartPlaylist(editId.takeIf { editing }, name.trim(), rules) }
                            .onSuccess { saved ->
                                container.library.sync(force = true)
                                onSaved(saved.id)
                            }
                            .onFailure { snackbar.showSnackbar("Couldn't save it: ${it.message}") }
                        saving = false
                    }
                },
                modifier = Modifier.padding(end = 8.dp),
            ) { Text(if (editing) "Save" else "Make") }
        }
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(start = 20.dp, end = 20.dp, bottom = LocalBottomInset.current + 24.dp)) {
            if (!editing) {
                item(key = "presets") {
                    Label("Start from")
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        SmartRules.PRESETS.forEach { (label, preset) ->
                            FilterChip(
                                selected = rules == preset, shape = RoundedCornerShape(50), label = { Text(label) },
                                onClick = {
                                    rules = preset; artists = ""
                                    if (name.isBlank() || SmartRules.PRESETS.any { it.first == name }) name = label
                                },
                            )
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                }
            }
            item(key = "name") {
                OutlinedTextField(name, { name = it.take(100) }, label = { Text("Name") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                Spacer(Modifier.height(12.dp))
                PreviewCard(preview)
                Spacer(Modifier.height(16.dp))
            }
            item(key = "genres") {
                Label("Genres (any of them; none picked: any genre)")
                val shown = (rules.genres + genres.take(20)).distinctBy { it.lowercase() }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    shown.forEach { g ->
                        val on = rules.genres.any { it.equals(g, ignoreCase = true) }
                        FilterChip(
                            selected = on, shape = RoundedCornerShape(50), label = { Text(g) },
                            onClick = { rules = rules.copy(genres = if (on) rules.genres.filterNot { it.equals(g, true) } else rules.genres + g) },
                        )
                    }
                }
                OutlinedTextField(
                    moreGenre, { moreGenre = it }, singleLine = true, placeholder = { Text("Another genre") },
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = {
                        val g = moreGenre.trim()
                        if (g.isNotEmpty() && rules.genres.none { it.equals(g, true) }) rules = rules.copy(genres = rules.genres + g)
                        moreGenre = ""
                    }),
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(12.dp))
                OutlinedTextField(
                    artists,
                    { artists = it; rules = rules.copy(artists = it.split(',').map(String::trim).filter(String::isNotEmpty)) },
                    label = { Text("Artists (comma between; empty: anyone)") }, singleLine = true, modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(16.dp))
            }
            item(key = "when") {
                Choice("Added to the library within", rules.addedWithinDays, SmartRules.DAY_CHOICES, SmartRules::daysLabel) { rules = rules.copy(addedWithinDays = it) }
                Spacer(Modifier.height(8.dp))
                Choice("Not played for", rules.unplayedForDays, SmartRules.DAY_CHOICES, SmartRules::daysLabel) { rules = rules.copy(unplayedForDays = it) }
                Spacer(Modifier.height(12.dp))
                Label("Plays")
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    SmartRules.Played.entries.forEach { p ->
                        FilterChip(selected = rules.played == p, onClick = { rules = rules.copy(played = p) }, label = { Text(p.label) }, shape = RoundedCornerShape(50))
                    }
                }
                Spacer(Modifier.height(8.dp))
                Label("Rating")
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    (0..5).forEach { n ->
                        FilterChip(
                            selected = rules.minRating == n, onClick = { rules = rules.copy(minRating = n) }, shape = RoundedCornerShape(50),
                            label = { Text(if (n == 0) "Any" else "★".repeat(n) + if (n < 5) "+" else "") },
                        )
                    }
                }
                Toggle("Starred songs only", rules.starredOnly) { rules = rules.copy(starredOnly = it) }
                Toggle("Songs in the tracks pool only", rules.poolOnly) { rules = rules.copy(poolOnly = it) }
                Spacer(Modifier.height(8.dp))
                Choice("Order", rules.order, SmartRules.Order.entries, { it.label }) { rules = rules.copy(order = it) }
                Spacer(Modifier.height(8.dp))
                Choice("At most", rules.limit, SmartRules.LIMIT_CHOICES, { "$it songs" }) { rules = rules.copy(limit = it) }
            }
        }
    }
}

@Composable
private fun Label(text: String) {
    Text(text, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(bottom = 4.dp))
}

@Composable
private fun Toggle(text: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(text, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
        Switch(checked, onChange)
    }
}

@Composable
private fun <T> Choice(label: String, value: T, options: List<T>, text: (T) -> String, onPick: (T) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Column {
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
private fun PreviewCard(preview: Result<SmartPreview>?) {
    Surface(color = MaterialTheme.colorScheme.surfaceContainerHigh, shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(14.dp)) {
            when {
                preview == null -> Text("Looking…", color = MaterialTheme.colorScheme.onSurfaceVariant)
                preview.isFailure -> Text("Couldn't ask the server: ${preview.exceptionOrNull()?.message}", color = MaterialTheme.colorScheme.error)
                else -> {
                    val p = preview.getOrThrow()
                    Text(if (p.count == 0) "No songs fit these rules yet" else songsLabel(p.count), style = MaterialTheme.typography.titleSmall)
                    Text(p.description, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    if (p.songs.isNotEmpty()) Spacer(Modifier.height(6.dp))
                    p.songs.take(4).forEach { s ->
                        Text("${s.title} — ${s.artist}", style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
    }
}
