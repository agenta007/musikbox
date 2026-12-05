package app.musikbox.ui.player

import android.content.ClipData
import android.content.ClipboardManager
import android.media.AudioManager
import android.net.Uri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.media3.datasource.cache.ContentMetadata
import app.musikbox.AppContainer
import app.musikbox.data.local.SongEntity
import app.musikbox.data.remote.SongDto
import app.musikbox.nerds.DeliveryInfo
import app.musikbox.nerds.NerdFormat
import app.musikbox.nerds.NerdSection
import app.musikbox.nerds.nerdSections
import app.musikbox.nerds.toText
import app.musikbox.playback.cacheKeyFor
import app.musikbox.radio.RadioStation
import app.musikbox.ui.LocalAppContainer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/**
 * "Data for nerds": the playing song's or station's audio from the file on the server to the
 * output, refreshed every second while open.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NerdsSheet(onDismiss: () -> Unit) {
    val container = LocalAppContainer.current
    val player = container.player
    val state by player.state.collectAsStateWithLifecycle()
    val session by player.radio.collectAsStateWithLifecycle()
    val song = state.song
    val station = state.radioId?.let { id -> session?.stations?.firstOrNull { it.id == id } }

    // The server's full record of the file; what the library has stored until it answers.
    val file by produceState<SongDto?>(song?.toDto(), song?.id) {
        val id = song?.id ?: return@produceState
        container.albumSizes.request(song.albumId)
        container.api.runCatching { getSong(id) }.onSuccess { value = it; container.albumSizes.request(it.albumId) }
    }

    val sections by produceState(emptyList<NerdSection>(), song?.id, station?.id, file) {
        while (true) {
            // The media controller answers on the main thread only; the cache lookup goes to IO.
            val ahead = (player.bufferedMs - player.positionMs).takeIf { it >= 0 }
            value = withContext(Dispatchers.IO) { collect(container, song, station, file, ahead) }
            delay(1_000)
        }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = MaterialTheme.colorScheme.surfaceContainer,
    ) {
        val context = LocalContext.current
        var copied by remember { mutableStateOf(false) }
        LaunchedEffect(copied) { if (copied) { delay(2_000); copied = false } }
        Row(Modifier.fillMaxWidth().padding(start = 24.dp, end = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Data for nerds", style = MaterialTheme.typography.titleLarge)
                Text(
                    song?.let { listOfNotNull(it.title, it.artist).joinToString(" — ") } ?: station?.name ?: "Nothing playing",
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
            }
            IconButton(onClick = {
                context.getSystemService(ClipboardManager::class.java)
                    ?.setPrimaryClip(ClipData.newPlainText("Data for nerds", sections.toText()))
                copied = true
            }, enabled = sections.isNotEmpty()) {
                Icon(if (copied) Icons.Rounded.Check else Icons.Rounded.ContentCopy, if (copied) "Copied" else "Copy all")
            }
        }
        SelectionContainer {
            LazyColumn(contentPadding = PaddingValues(start = 24.dp, end = 24.dp, top = 8.dp, bottom = 32.dp)) {
                sections.forEachIndexed { i, s ->
                    item(key = s.title) {
                        if (i > 0) HorizontalDivider(Modifier.padding(vertical = 12.dp), color = MaterialTheme.colorScheme.outlineVariant)
                        Text(s.title, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
                        Spacer(Modifier.height(6.dp))
                    }
                    items(s.rows, key = { s.title + "/" + it.label }) { r ->
                        Row(Modifier.fillMaxWidth().padding(vertical = 3.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            Text(r.label, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(0.4f))
                            Text(r.value, style = MaterialTheme.typography.bodyMedium.copy(fontFeatureSettings = "tnum"), modifier = Modifier.weight(0.6f))
                        }
                    }
                }
                if (sections.isEmpty()) item { Text("Start a song or a station to see its details.", color = MaterialTheme.colorScheme.onSurfaceVariant) }
            }
        }
    }
}

private fun collect(container: AppContainer, song: SongEntity?, station: RadioStation?, file: SongDto?, bufferedAheadMs: Long?): List<NerdSection> {
    if (song == null && station == null) return emptyList()
    val diag = container.diagnostics.state.value
    val downloaded = song != null && container.offline.isDownloaded(song.id)
    val bitrate = if (downloaded) 0 else container.settings.current.streamBitrate
    val delivery = DeliveryInfo(
        origin = when {
            station != null -> DeliveryInfo.Origin.Radio
            downloaded -> DeliveryInfo.Origin.Downloaded
            else -> DeliveryInfo.Origin.Server
        },
        transcodeKbps = bitrate,
        cachedFraction = if (song != null && !downloaded) cachedFraction(container, cacheKeyFor(song.id, bitrate)) else null,
        bufferedAheadMs = bufferedAheadMs,
        networkBps = diag.networkBps.takeIf { !downloaded },
        host = (station?.url ?: container.settings.current.credentials?.serverUrl)?.let { Uri.parse(it).host },
    )
    val audio = container.appContext.getSystemService(AudioManager::class.java)
    val volume = audio?.let {
        val max = it.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
        if (max > 0) it.getStreamVolume(AudioManager.STREAM_MUSIC) * 100 / max else null
    }
    return nerdSections(
        file = if (station == null) file else null,
        station = station,
        delivery = delivery,
        decode = container.diagnostics.decodeInfo(diag),
        output = container.diagnostics.outputInfo(diag, NerdFormat.equalizer(container.equalizer.state.value), volume),
        albumSize = (file?.albumId ?: song?.albumId)?.let { container.albumSizes.sizes.value[it] },
    )
}

private fun cachedFraction(container: AppContainer, key: String): Float? = runCatching {
    val cache = container.streamCache
    val length = ContentMetadata.getContentLength(cache.getContentMetadata(key))
    if (length <= 0) null else cache.getCachedBytes(key, 0, length).toFloat() / length
}.getOrNull()

/** What the library stored, as the server's record, until the server's own answer arrives. */
private fun SongEntity.toDto() = SongDto(
    id = id, title = title, album = album, artist = artist, duration = durationSec,
    bitRate = bitRate, suffix = suffix, size = sizeBytes,
)
