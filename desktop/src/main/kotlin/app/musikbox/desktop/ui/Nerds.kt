package app.musikbox.desktop.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.musikbox.data.remote.SongDto
import app.musikbox.desktop.DesktopContainer
import app.musikbox.desktop.data.Song
import app.musikbox.nerds.DecodeInfo
import app.musikbox.nerds.DeliveryInfo
import app.musikbox.nerds.NerdFormat
import app.musikbox.nerds.NerdRow
import app.musikbox.nerds.NerdSection
import app.musikbox.nerds.OutputInfo
import app.musikbox.nerds.nerdSections
import app.musikbox.nerds.toText
import app.musikbox.radio.RadioStation
import kotlinx.coroutines.delay
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.net.URI

/**
 * "Data for nerds": the playing song's or station's audio from the file on the server to the
 * sound system, as mpv reports it, refreshed every second while open.
 */
@Composable
fun NerdsDialog(onDismiss: () -> Unit) {
    val c = LocalContainer.current
    val state by c.player.state.collectAsState()
    val station = state.radio?.station
    val song = state.song.takeIf { station == null }

    // The server's full record of the file; what the library has stored until it answers.
    val file by produceState(song?.toDto(), song?.id) {
        val id = song?.id ?: return@produceState
        c.albumSizes.request(song.albumId)
        runCatching { c.api.getSong(id) }.onSuccess { value = it; c.albumSizes.request(it.albumId) }
    }
    val sections by produceState(emptyList<NerdSection>(), song?.id, station?.id, file) {
        while (true) {
            value = collect(c, song, station, file)
            delay(1_000)
        }
    }
    val clipboard = LocalClipboardManager.current
    var copied by remember { mutableStateOf(false) }
    LaunchedEffect(copied) { if (copied) { delay(2_000); copied = false } }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        title = {
            Column {
                Text("Data for nerds")
                Text(
                    song?.let { listOfNotNull(it.title, it.artist).joinToString(" — ") } ?: station?.name ?: "Nothing playing",
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
            }
        },
        text = {
            SelectionContainer {
                Column(Modifier.width(520.dp).heightIn(max = 560.dp).verticalScroll(rememberScrollState())) {
                    if (sections.isEmpty()) Text("Play a song or a station to see its details.", color = MaterialTheme.colorScheme.onSurfaceVariant)
                    sections.forEachIndexed { i, s ->
                        if (i > 0) HorizontalDivider(Modifier.padding(vertical = 12.dp), color = MaterialTheme.colorScheme.outlineVariant)
                        Text(s.title, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
                        Spacer(Modifier.height(6.dp))
                        s.rows.forEach { r ->
                            Row(Modifier.fillMaxWidth().padding(vertical = 3.dp), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                                Text(r.label, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.width(150.dp))
                                Text(r.value, style = MaterialTheme.typography.bodyMedium.copy(fontFeatureSettings = "tnum"), modifier = Modifier.weight(1f))
                            }
                        }
                    }
                }
            }
        },
        dismissButton = {
            TextButton(onClick = { clipboard.setText(AnnotatedString(sections.toText())); copied = true }, enabled = sections.isNotEmpty()) {
                Icon(if (copied) Icons.Rounded.Check else Icons.Rounded.ContentCopy, null, Modifier.padding(end = 6.dp))
                Text(if (copied) "Copied" else "Copy all")
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Done") } },
    )
}

private suspend fun collect(c: DesktopContainer, song: Song?, station: RadioStation?, file: SongDto?): List<NerdSection> {
    if (song == null && station == null) return emptyList()
    val p = c.player
    suspend fun prim(name: String) = p.mpvProperty(name) as? JsonPrimitive
    suspend fun str(name: String) = prim(name)?.contentOrNull?.takeIf { it.isNotBlank() }
    suspend fun num(name: String) = prim(name)?.doubleOrNull
    fun JsonObject.int(key: String) = (this[key] as? JsonPrimitive)?.intOrNull
    fun JsonObject.text(key: String) = (this[key] as? JsonPrimitive)?.contentOrNull

    val decoded = p.mpvProperty("audio-params") as? JsonObject
    val out = p.mpvProperty("audio-out-params") as? JsonObject
    val origin = p.origin
    val streaming = origin?.origin == DeliveryInfo.Origin.Server || origin?.origin == DeliveryInfo.Origin.Radio
    val delivery = DeliveryInfo(
        origin = origin?.origin ?: if (station != null) DeliveryInfo.Origin.Radio else DeliveryInfo.Origin.Server,
        transcodeKbps = origin?.transcodeKbps ?: 0,
        bufferedAheadMs = num("demuxer-cache-duration")?.let { (it * 1000).toLong() },
        networkBps = if (streaming) num("cache-speed")?.let { (it * 8).toLong() } else null,
        host = (station?.url ?: c.settings.current.serverUrl)?.let { runCatching { URI(it).host }.getOrNull() },
    )
    val decode = DecodeInfo(
        codec = str("audio-codec") ?: str("audio-codec-name")?.uppercase(),
        container = str("file-format"),
        // mpv decodes with FFmpeg (libavcodec); this is that decoder's name, e.g. "mp3float".
        decoder = str("current-tracks/audio/decoder")?.let { "$it (FFmpeg)" },
        sampleRate = decoded?.int("samplerate"),
        channels = decoded?.int("channel-count"),
        sampleFormat = NerdFormat.mpvSampleFormat(decoded?.text("format")),
        bitrateBps = num("audio-bitrate")?.toLong(),
    )
    val ao = str("current-ao")
    val deviceName = str("audio-device")
    val devices = p.mpvProperty("audio-device-list") as? JsonArray
    val device = devices?.firstNotNullOfOrNull { d ->
        val o = d as? JsonObject ?: return@firstNotNullOfOrNull null
        o["description"]?.jsonPrimitive?.contentOrNull.takeIf { o["name"]?.jsonPrimitive?.contentOrNull == deviceName }
    }?.let { if (deviceName == "auto") "System default" else it } ?: deviceName
    val output = OutputInfo(
        backend = ao?.let(::aoName),
        device = device,
        sampleRate = out?.int("samplerate"),
        channels = out?.int("channel-count"),
        sampleFormat = NerdFormat.mpvSampleFormat(out?.text("format")),
        bufferMs = num("audio-buffer")?.let { (it * 1000).toLong() },
        volumePercent = p.state.value.volume,
        effects = NerdFormat.equalizer(c.equalizer.state.value),
        extra = listOfNotNull(str("mpv-version")?.let { NerdRow("Player", it) }),
    )
    val albumSize = (file?.albumId ?: song?.albumId)?.let { c.albumSizes.sizes.value[it] }
    return nerdSections(file.takeIf { station == null }, station, delivery, decode, output, albumSize)
}

private fun aoName(ao: String): String = when (ao) {
    "pipewire" -> "PipeWire"
    "pulse" -> "PulseAudio"
    "alsa" -> "ALSA"
    "jack" -> "JACK"
    "oss" -> "OSS"
    "sndio" -> "sndio"
    "wasapi" -> "WASAPI"
    "coreaudio" -> "Core Audio"
    else -> ao
}

/** What the library stored, as the server's record, until the server's own answer arrives. */
private fun Song.toDto() = SongDto(
    id = id, title = title, album = album, artist = artist, duration = durationSec,
    bitRate = bitRate, suffix = suffix, size = sizeBytes,
)
