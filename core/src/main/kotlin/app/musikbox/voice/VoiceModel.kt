package app.musikbox.voice

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.zip.ZipInputStream
import kotlin.coroutines.coroutineContext

/** Where voice commands stand, for the switch on the home screen. */
sealed interface VoiceState {
    data object Off : VoiceState
    data object NeedsMicrophone : VoiceState
    /** Fetching the speech model, [fraction] 0..1 (null while the size is unknown). */
    data class Downloading(val fraction: Float?) : VoiceState
    data object Starting : VoiceState
    data object Listening : VoiceState
    /** Just heard "play [number]". */
    data class Heard(val number: Int, val playlist: String?) : VoiceState
    data class Failed(val message: String) : VoiceState
}

/** Short text for the switch's second line. */
fun VoiceState.label(): String? = when (this) {
    VoiceState.Off -> null
    VoiceState.NeedsMicrophone -> "Needs microphone access"
    is VoiceState.Downloading -> "Downloading speech model" + (fraction?.let { " ${(it * 100).toInt()}%" } ?: "…")
    VoiceState.Starting -> "Starting…"
    VoiceState.Listening -> "Say \"hey musikbox, play 1\""
    is VoiceState.Heard -> if (playlist != null) "Playing $number · $playlist" else "No saved playlist has number $number"
    is VoiceState.Failed -> message
}

/**
 * The offline English speech model (Vosk "small en-us", ~40 MB), fetched once the first time
 * voice commands are turned on, and checked against its known hash.
 */
object VoiceModel {
    const val NAME = "vosk-model-small-en-us-0.15"
    const val URL = "https://alphacephei.com/vosk/models/$NAME.zip"
    private const val SHA256 = "30f26242c4eb449f948e42cb302dd7a686cb29a3423a8367f99ff41780942498"
    private const val DONE = ".complete"

    fun installed(baseDir: File): File? = File(baseDir, NAME).takeIf { File(it, DONE).exists() }

    /** The model's folder, downloading and unpacking it first if needed. */
    suspend fun ensure(baseDir: File, http: OkHttpClient, progress: (Float?) -> Unit): File = withContext(Dispatchers.IO) {
        installed(baseDir)?.let { return@withContext it }
        baseDir.mkdirs()
        val zip = File(baseDir, "$NAME.zip.part")
        val digest = MessageDigest.getInstance("SHA-256")
        http.newCall(Request.Builder().url(URL).build()).execute().use { resp ->
            if (!resp.isSuccessful) throw IOException("Speech model download failed: HTTP ${resp.code}")
            val body = resp.body ?: throw IOException("Speech model download failed: empty response")
            val total = body.contentLength().takeIf { it > 0 }
            var done = 0L
            var lastShown = -1
            body.byteStream().use { input ->
                zip.outputStream().use { out ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        coroutineContext.ensureActive()
                        val n = input.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        digest.update(buf, 0, n)
                        done += n
                        val pct = total?.let { (done * 100 / it).toInt() } ?: -1
                        if (pct != lastShown) { lastShown = pct; progress(total?.let { done.toFloat() / it }) }
                    }
                }
            }
        }
        val hash = digest.digest().joinToString("") { "%02x".format(it) }
        if (hash != SHA256) { zip.delete(); throw IOException("Speech model download was corrupted; try again") }

        progress(null)
        val tmp = File(baseDir, "$NAME.tmp").apply { deleteRecursively(); mkdirs() }
        ZipInputStream(zip.inputStream().buffered()).use { z ->
            while (true) {
                val e = z.nextEntry ?: break
                val target = File(tmp, e.name).canonicalFile
                if (!target.path.startsWith(tmp.canonicalPath + File.separator)) throw IOException("Bad entry in speech model: ${e.name}")
                if (e.isDirectory) target.mkdirs() else { target.parentFile.mkdirs(); target.outputStream().use { z.copyTo(it) } }
            }
        }
        zip.delete()
        val dir = File(baseDir, NAME).apply { deleteRecursively() }
        val unpacked = File(tmp, NAME).takeIf { it.isDirectory } ?: tmp
        if (!unpacked.renameTo(dir)) throw IOException("Couldn't install the speech model")
        tmp.deleteRecursively()
        File(dir, DONE).writeText(SHA256)
        dir
    }
}
