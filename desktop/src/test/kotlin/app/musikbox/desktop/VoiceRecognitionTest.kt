package app.musikbox.desktop

import app.musikbox.voice.VoiceCommands
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.vosk.LibVosk
import org.vosk.LogLevel
import org.vosk.Model
import org.vosk.Recognizer
import java.io.File

/**
 * Runs the real recogniser over recorded commands. Needs the speech model and a folder of
 * 16 kHz mono s16 `.raw` files with a `list.txt` ("n|voice|text"); skipped otherwise:
 * MUSIKBOX_VOSK_MODEL=… MUSIKBOX_VOICE_SAMPLES=… ./gradlew :desktop:test
 */
class VoiceRecognitionTest {
    @Test fun recognisesCommands() {
        val model = System.getenv("MUSIKBOX_VOSK_MODEL")?.let(::File)?.takeIf { it.isDirectory }
        val samples = System.getenv("MUSIKBOX_VOICE_SAMPLES")?.let(::File)?.takeIf { it.isDirectory }
        assumeTrue(model != null && samples != null)
        LibVosk.setLogLevel(LogLevel.WARNINGS)
        Model(model!!.path).use { m ->
            File(samples, "list.txt").readLines().filter { it.isNotBlank() }.forEach { line ->
                val (n, voice, text) = line.split('|')
                Recognizer(m, 16_000f, VoiceCommands.grammar(25, 5)).use { rec ->
                    rec.setWords(true)
                    val results = mutableListOf<String>()
                    File(samples, "t$n.raw").inputStream().use { inp ->
                        val buf = ByteArray(4_000)
                        while (true) {
                            val r = inp.read(buf)
                            if (r < 0) break
                            if (rec.acceptWaveForm(buf, r)) results += rec.result
                        }
                    }
                    results += rec.finalResult
                    val heard = results.mapNotNull { VoiceCommands.parseResult(it) }
                    println("RESULT $voice | $text -> $heard  ${results.map { it.replace("\n", "").replace(Regex("\\s+"), " ") }}")
                }
            }
        }
    }
}
