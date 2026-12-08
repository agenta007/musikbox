package app.musikbox.desktop.player

import app.musikbox.data.SongExport
import app.musikbox.data.remote.SubsonicClient
import app.musikbox.desktop.AppPaths
import app.musikbox.desktop.data.Downloads
import app.musikbox.desktop.data.Song
import app.musikbox.desktop.data.StreamCache
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.util.Locale
import java.util.concurrent.TimeUnit

/**
 * Saves a song to a file, whole or a part of it (see [SongExport]). The whole song is the
 * original file, byte for byte. A part is cut from it with ffmpeg in the same format, with its
 * tags (copied as it is, FLAC re-encoded losslessly); without ffmpeg, mpv encodes it.
 */
class SongExporter(
    private val api: SubsonicClient,
    private val downloads: Downloads,
    private val streamCache: StreamCache,
    private val http: OkHttpClient,
) {
    private val temp = File(AppPaths.cache, "export").apply { mkdirs() }
    private var preview: Process? = null

    /** The original file: the download, the streaming cache's copy, or fetched now. */
    suspend fun source(song: Song): File = withContext(Dispatchers.IO) {
        downloads.file(song.id)?.let { return@withContext it }
        streamCache.file(song.id, 0)?.let { return@withContext it }
        val target = File(temp, song.id.replace(Regex("[^A-Za-z0-9_-]"), "_") + "." + (song.suffix ?: "audio"))
        if (target.isFile) return@withContext target
        temp.listFiles()?.forEach { it.delete() }  // one song at a time is plenty
        val url = api.streamUrl(song.id, 0) ?: throw IOException("Not signed in")
        val part = File(temp, target.name + ".part")
        http.newCall(Request.Builder().url(url).build()).execute().use { resp ->
            if (!resp.isSuccessful) throw IOException("The server answered HTTP ${resp.code}")
            val type = resp.header("Content-Type").orEmpty()
            if (type.contains("json") || type.contains("xml")) throw IOException("The server sent an error instead of the song")
            part.outputStream().use { out -> resp.body!!.byteStream().use { it.copyTo(out) } }
        }
        if (!part.renameTo(target)) throw IOException("Couldn't store the song")
        target
    }

    /** Writes [range] of [song] (all of it when it's the whole song) to [target]. */
    suspend fun export(song: Song, range: LongRange, target: File) = withContext(Dispatchers.IO) {
        val src = source(song)
        target.parentFile?.mkdirs()
        if (SongExport.isWhole(range, song.durationSec * 1000L)) {
            src.copyTo(target, overwrite = true)
            return@withContext
        }
        val ffmpeg = Mpv.findExecutable("ffmpeg")
        val args = if (ffmpeg != null) {
            listOf(
                ffmpeg, "-hide_banner", "-loglevel", "error", "-y",
                "-ss", seconds(range.first), "-to", seconds(range.last), "-i", src.path,
                "-map", "0:a", *codec(src.extension), "-map_metadata", "0", target.path,
            )
        } else {
            val mpv = Mpv.findExecutable("mpv") ?: throw IOException("Cutting a part needs ffmpeg or mpv")
            listOf(mpv, "--no-config", "--no-video", "--really-quiet", "--start=${seconds(range.first)}", "--end=${seconds(range.last)}", src.path, "--o=${target.path}")
        }
        val p = ProcessBuilder(args).redirectErrorStream(true).start()
        val output = p.inputStream.bufferedReader().readText()
        if (!p.waitFor(5, TimeUnit.MINUTES)) { p.destroyForcibly(); throw IOException("Cutting the part took too long") }
        if (p.exitValue() != 0 || !target.isFile || target.length() == 0L) {
            target.delete()
            throw IOException("Couldn't cut the part: " + output.lines().lastOrNull { it.isNotBlank() }.orEmpty().ifBlank { "exit ${p.exitValue()}" })
        }
    }

    /** Plays [range] of [file] on its own, quietly beside the player (which the dialog pauses). */
    fun startPreview(file: File, range: LongRange, volume: Int) {
        stopPreview()
        val mpv = Mpv.findExecutable("mpv") ?: return
        val args = mutableListOf(
            mpv, "--no-config", "--no-video", "--really-quiet", "--no-terminal",
            "--start=${seconds(range.first)}", "--end=${seconds(range.last)}", "--volume=$volume", file.path,
        )
        args += System.getenv("MUSIKBOX_MPV_OPTS").orEmpty().split(' ').filter { it.isNotBlank() }
        preview = ProcessBuilder(args).redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD).start()
    }

    val previewing: Boolean get() = preview?.isAlive == true

    fun stopPreview() {
        preview?.destroy()
        preview = null
    }

    /**
     * Copied as it is, except FLAC: a copied FLAC keeps the whole song's length in its header,
     * so it is encoded again, which is lossless (same bit depth and rate).
     */
    private fun codec(extension: String): Array<String> =
        if (extension.equals("flac", ignoreCase = true)) arrayOf("-c:a", "flac") else arrayOf("-c", "copy")

    private fun seconds(ms: Long) = String.format(Locale.ROOT, "%.3f", ms / 1000.0)
}
