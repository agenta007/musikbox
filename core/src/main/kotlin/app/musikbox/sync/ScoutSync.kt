package app.musikbox.sync

import app.musikbox.data.settings.Credentials
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException

/** The account's sync document as stored, and its version (0 = nothing saved yet). */
data class StoredDoc(val text: String?, val version: Long)

/** Where the account's sync document lives. */
interface SyncDocStore {
    suspend fun read(): StoredDoc

    /** Saves [text], based on [version]. Null when another device saved first: read again, merge, retry. */
    suspend fun write(text: String, version: Long): Long?
}

/**
 * The sync document on scout (`POST /api/sync`), signed in with the app's own Subsonic token.
 * Scout keeps one document per Navidrome user and refuses a save based on an old version.
 */
class ScoutSyncStore(private val http: OkHttpClient, private val url: String, private val creds: Credentials) : SyncDocStore {
    private val json = Json { ignoreUnknownKeys = true }

    @Serializable
    private data class Answer(val doc: String? = null, val version: Long = 0, val error: String? = null)

    override suspend fun read(): StoredDoc = post(null, 0).let { (_, a) -> StoredDoc(a.doc, a.version) }

    override suspend fun write(text: String, version: Long): Long? {
        val (code, a) = post(text, version)
        return if (code == 409) null else a.version
    }

    private suspend fun post(doc: String?, version: Long): Pair<Int, Answer> = withContext(Dispatchers.IO) {
        val body = buildJsonObject {
            put("u", creds.username); put("t", creds.token); put("s", creds.salt)
            if (doc != null) { put("doc", doc); put("version", version) }
        }.toString().toRequestBody("application/json".toMediaType())
        val request = Request.Builder().url(url).post(body).header("X-Scout", "1").build()
        http.newCall(request).execute().use { resp ->
            val text = resp.body?.string().orEmpty()
            val answer = try {
                json.decodeFromString<Answer>(text)
            } catch (e: SerializationException) {
                null
            } catch (e: IllegalArgumentException) {
                null
            }
            when {
                resp.isSuccessful && answer != null -> resp.code to answer
                resp.code == 409 && answer != null -> resp.code to answer
                else -> throw IOException("scout: " + (answer?.error ?: "answered HTTP ${resp.code}"))
            }
        }
    }

    companion object {
        /** "scout.example.com", "https://x/scout/" -> "https://x/scout/api/[endpoint]". Plain http for LAN addresses. */
        fun apiUrl(raw: String, endpoint: String): String? {
            val trimmed = raw.trim()
            if (trimmed.isEmpty()) return null
            val withScheme = (if ("://" in trimmed) trimmed else "http://$trimmed").trimEnd('/')
            val url = withScheme.toHttpUrlOrNull() ?: return null
            return url.newBuilder().addPathSegments("api/$endpoint").build().toString()
        }
    }
}
