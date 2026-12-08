package app.musikbox.playback

import android.content.ContentValues
import android.content.Context
import android.media.RingtoneManager
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import android.provider.Settings
import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.audio.SonicAudioProcessor
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.transformer.Composition
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.Effects
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.Transformer
import app.musikbox.data.SongExport
import app.musikbox.data.local.SongEntity
import app.musikbox.data.remote.SubsonicClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * Saves a song as a file (whole or a part), or makes it the ringtone or alarm sound.
 * The whole song is the original file, byte for byte; a part is cut and encoded as AAC (.m4a),
 * which every phone plays as a ringtone.
 */
@OptIn(UnstableApi::class)
class SongExporter(
    private val context: Context,
    private val api: SubsonicClient,
    /** Downloads → streaming cache → network, as for playback. */
    private val dataSource: () -> DataSource.Factory,
) {
    enum class Sound(val label: String, val ringtoneType: Int, val folder: String) {
        Ringtone("ringtone", RingtoneManager.TYPE_RINGTONE, Environment.DIRECTORY_RINGTONES),
        Alarm("alarm", RingtoneManager.TYPE_ALARM, Environment.DIRECTORY_ALARMS),
    }

    /** A finished file and what to call it. */
    data class Output(val file: File, val name: String, val mimeType: String)

    private val dir get() = File(context.cacheDir, "export").apply { mkdirs() }

    /** The original file in the app's cache: from the downloads, the streaming cache or the server. */
    suspend fun original(song: SongEntity): File = withContext(Dispatchers.IO) {
        val target = File(dir, song.id.replace(Regex("[^A-Za-z0-9_-]"), "_") + "." + (song.suffix ?: "audio"))
        if (target.isFile && target.length() > 0) return@withContext target
        dir.listFiles()?.forEach { it.delete() }  // one song at a time is plenty
        val url = api.streamUrl(song.id, 0) ?: throw IOException("Not signed in")
        val source = dataSource().createDataSource()
        val part = File(dir, target.name + ".part")
        try {
            source.open(DataSpec.Builder().setUri(url).setKey(cacheKeyFor(song.id, 0)).build())
            part.outputStream().use { out ->
                val buf = ByteArray(64 * 1024)
                while (true) {
                    val n = source.read(buf, 0, buf.size)
                    if (n < 0) break
                    out.write(buf, 0, n)
                }
            }
        } finally {
            source.close()
        }
        if (!part.renameTo(target)) throw IOException("Couldn't store the song")
        target
    }

    /** The whole song as it is, or [range] cut from it. */
    suspend fun render(song: SongEntity, range: LongRange): Output {
        val src = original(song)
        if (SongExport.isWhole(range, song.durationSec * 1000L)) {
            val ext = song.suffix?.takeIf { it.isNotBlank() } ?: src.extension
            return Output(src, SongExport.fileName(song.artist, song.title, ext), SongExport.mimeType(ext))
        }
        val out = File(dir, "part.m4a")
        cut(src, range, out)
        return Output(out, SongExport.fileName(song.artist, song.title, "m4a", range), "audio/mp4")
    }

    /** Media3 Transformer: decode [range], resample to 44.1 kHz (ringtone-friendly), encode AAC. */
    private suspend fun cut(src: File, range: LongRange, out: File) = withContext(Dispatchers.Main) {
        out.delete()
        suspendCancellableCoroutine { cont ->
            val transformer = Transformer.Builder(context)
                .setAudioMimeType(MimeTypes.AUDIO_AAC)
                .addListener(object : Transformer.Listener {
                    override fun onCompleted(composition: Composition, exportResult: ExportResult) {
                        if (cont.isActive) cont.resume(Unit)
                    }

                    override fun onError(composition: Composition, exportResult: ExportResult, exportException: ExportException) {
                        out.delete()
                        if (cont.isActive) cont.resumeWithException(IOException("Couldn't cut the part: ${exportException.message}", exportException))
                    }
                })
                .build()
            val item = MediaItem.Builder()
                .setUri(Uri.fromFile(src))
                .setClippingConfiguration(
                    MediaItem.ClippingConfiguration.Builder()
                        .setStartPositionMs(range.first)
                        .setEndPositionMs(range.last)
                        .build(),
                )
                .build()
            val resample = SonicAudioProcessor().apply { setOutputSampleRateHz(44_100) }
            val edited = EditedMediaItem.Builder(item)
                .setRemoveVideo(true)
                .setEffects(Effects(listOf(resample), emptyList()))
                .build()
            transformer.start(edited, out.path)
            cont.invokeOnCancellation { transformer.cancel(); out.delete() }
        }
    }

    /** Copies [output] to a file the person picked (Storage Access Framework). */
    suspend fun saveTo(output: Output, target: Uri) = withContext(Dispatchers.IO) {
        val stream = context.contentResolver.openOutputStream(target, "wt") ?: throw IOException("Couldn't open the file")
        stream.use { out -> output.file.inputStream().use { it.copyTo(out) } }
    }

    /** May the app change the phone's ringtone and alarm sound? (Android asks once, in Settings.) */
    fun canSetSounds(): Boolean = Settings.System.canWrite(context)

    /**
     * Adds [output] to the phone's sounds (Ringtones/ or Alarms/) and makes it the default
     * [sound]. A sound of the same name saved before is replaced.
     */
    suspend fun setAs(output: Output, sound: Sound): Uri = withContext(Dispatchers.IO) {
        val resolver = context.contentResolver
        val collection = MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        val folder = sound.folder + "/"
        // Only the app's own files are visible here, so this can only remove what musikbox saved.
        resolver.delete(
            collection,
            "${MediaStore.Audio.Media.DISPLAY_NAME} = ? AND ${MediaStore.Audio.Media.RELATIVE_PATH} = ?",
            arrayOf(output.name, folder),
        )
        val values = ContentValues().apply {
            put(MediaStore.Audio.Media.DISPLAY_NAME, output.name)
            put(MediaStore.Audio.Media.MIME_TYPE, output.mimeType)
            put(MediaStore.Audio.Media.TITLE, output.name.substringBeforeLast('.'))
            put(MediaStore.Audio.Media.RELATIVE_PATH, folder)
            put(MediaStore.Audio.Media.IS_MUSIC, 0)
            put(if (sound == Sound.Ringtone) MediaStore.Audio.Media.IS_RINGTONE else MediaStore.Audio.Media.IS_ALARM, 1)
            put(MediaStore.Audio.Media.IS_PENDING, 1)
        }
        val uri = resolver.insert(collection, values) ?: throw IOException("Couldn't add the sound to the phone")
        try {
            resolver.openOutputStream(uri, "w")!!.use { out -> output.file.inputStream().use { it.copyTo(out) } }
            resolver.update(uri, ContentValues().apply { put(MediaStore.Audio.Media.IS_PENDING, 0) }, null, null)
        } catch (e: Exception) {
            resolver.delete(uri, null, null)
            throw e
        }
        RingtoneManager.setActualDefaultRingtoneUri(context, sound.ringtoneType, uri)
        uri
    }
}
