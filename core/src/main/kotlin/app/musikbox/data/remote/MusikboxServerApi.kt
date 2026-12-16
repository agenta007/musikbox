package app.musikbox.data.remote

import app.musikbox.data.ListeningStats
import app.musikbox.data.SmartRules
import app.musikbox.data.settings.Credentials
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException

/** The server said no: [status] is its HTTP status, the message its words. */
class ServerApiException(val status: Int, message: String) : IOException(message)

/**
 * musikbox-server's own API, the one its dashboard uses: the tracks pool and its smart shuffle,
 * new releases and suggestions to approve, the download queue, links to fetch, the library scan
 * and the server's log. musikbox signs in with the login it already has (the Subsonic token in
 * the query), which the server accepts for its admin accounts, so nothing more is stored.
 */
class MusikboxServerApi(
    private val http: OkHttpClient,
    private val credentials: () -> Credentials?,
) {
    private val json = Json {
        ignoreUnknownKeys = true
        coerceInputValues = true
        explicitNulls = false
    }

    private fun url(path: String, query: List<Pair<String, String>> = emptyList()): HttpUrl {
        val creds = credentials() ?: throw ServerApiException(401, "Not signed in")
        return creds.serverUrl.toHttpUrl().newBuilder()
            .addPathSegments("api/$path")
            .addQueryParameter("u", creds.username)
            .addQueryParameter("t", creds.token)
            .addQueryParameter("s", creds.salt)
            .addQueryParameter("c", "musikbox")
            .apply { query.forEach { (k, v) -> addQueryParameter(k, v) } }
            .build()
    }

    private suspend fun send(request: Request): String = withContext(Dispatchers.IO) {
        http.newCall(request).execute().use { resp ->
            val body = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) {
                val said = runCatching { json.parseToJsonElement(body) as? JsonObject }.getOrNull()
                    ?.get("error")?.jsonPrimitive?.contentOrNull
                throw ServerApiException(resp.code, said ?: "The server answered HTTP ${resp.code}")
            }
            body
        }
    }

    private suspend inline fun <reified T> get(path: String, query: List<Pair<String, String>> = emptyList()): T =
        json.decodeFromString(send(Request.Builder().url(url(path, query)).build()))

    private suspend inline fun <reified T> post(path: String, body: JsonElement = JsonObject(emptyMap())): T {
        val request = Request.Builder()
            .url(url(path))
            // The dashboard's guard against other sites posting to it.
            .header("X-Musikbox", "1")
            .post(body.toString().toRequestBody(JSON))
            .build()
        return json.decodeFromString(send(request))
    }

    suspend fun status(): ServerStatus = get("status")

    /** New releases, suggestions and links, by [statuses] (pending: waiting for a decision). */
    suspend fun items(kind: String? = null, statuses: List<String> = listOf("pending")): List<ServerItem> =
        get("items", listOfNotNull(kind?.let { "kind" to it }, "status" to statuses.joinToString(",")))

    suspend fun tracks(itemId: Long): List<ServerTrack> = get("items/$itemId/tracks")

    /** [action]: approve (download it), skip, or block (skip, and never suggest the artist again). */
    suspend fun decide(itemId: Long, action: String) {
        post<JsonObject>("items/$itemId/decide", buildJsonObject { put("action", action) })
    }

    suspend fun retry(itemId: Long) { post<JsonObject>("items/$itemId/retry") }
    suspend fun forget(itemId: Long) { post<JsonObject>("items/$itemId/forget") }

    suspend fun queue(): ServerQueue = get("queue")

    /** [to]: top, up, down or bottom. */
    suspend fun move(itemId: Long, to: String) {
        post<JsonObject>("queue/move", buildJsonObject { put("id", itemId); put("to", to) })
    }

    /** Look for new releases and suggestions now. */
    suspend fun check() { post<JsonObject>("check") }

    /** Read the music folders again now. */
    suspend fun scan() { post<JsonObject>("scan") }

    /** The server's log lines after [after] (a line's seq). */
    suspend fun log(after: Long = 0): List<LogLine> = get("log", listOf("after" to "$after"))

    /** A YouTube, Bandcamp or SoundCloud link (a song, album or playlist) to download. */
    suspend fun addLink(link: String): LinkAdded = post("links", buildJsonObject { put("url", link) })

    /** The smart shuffle as this account would get it: genre runs and the first songs. */
    suspend fun shufflePreview(): ShufflePreview = get("shuffle/preview")

    /** The pool's smart shuffle for this account: song ids in play order. */
    suspend fun poolShuffle(seed: Long? = null, genre: String? = null): PoolShuffle =
        post("pool/shuffle", signed {
            seed?.let { put("seed", it) }
            genre?.let { put("genre", it) }
        })

    /** Takes songs out of this account's tracks pool (they stay on the server), or ([dropped] false) brings them back. */
    suspend fun dropFromPool(songIds: List<String>, dropped: Boolean = true): Int =
        post<Changed>("pool/drop", signed {
            put("songs", JsonArray(songIds.map { JsonPrimitive(it) }))
            put("dropped", dropped)
        }).changed

    /** The songs this account dropped from the pool, the latest first. */
    suspend fun droppedFromPool(): List<DroppedSong> = post<DroppedSongs>("pool/dropped", signed {}).songs

    /** This account's smart playlists with their rules (their songs come as playlists). */
    suspend fun smartPlaylists(): List<SmartPlaylist> = post<SmartPlaylists>("smart", signed {}).playlists

    /** A new smart playlist ([id] null), or new name and rules for one. */
    suspend fun saveSmartPlaylist(id: String?, name: String, rules: SmartRules): SmartPlaylist =
        post("smart/save", signed {
            id?.let { put("id", it) }
            put("name", name)
            put("rules", json.encodeToJsonElement(SmartRules.serializer(), rules))
        })

    suspend fun deleteSmartPlaylist(id: String) {
        post<JsonObject>("smart/delete", signed { put("id", id) })
    }

    /** What [rules] would pick: how many songs and the first few. */
    suspend fun previewSmartPlaylist(rules: SmartRules): SmartPreview =
        post("smart/preview", signed { put("rules", json.encodeToJsonElement(SmartRules.serializer(), rules)) })

    /** This account's listening over [period]: week, month, year or all. */
    suspend fun stats(period: String): ListeningStats = post("stats", signed { put("period", period) })

    /** A body that signs in as the app's login does (for calls any account may make, not only admins). */
    private fun signed(more: kotlinx.serialization.json.JsonObjectBuilder.() -> Unit): JsonObject {
        val creds = credentials() ?: throw ServerApiException(401, "Not signed in")
        return buildJsonObject {
            put("u", creds.username); put("t", creds.token); put("s", creds.salt)
            more()
        }
    }

    companion object {
        /** What musikbox-server says it is in every Subsonic answer (`type`). */
        const val SERVER_TYPE = "musikbox-server"

        fun isMusikboxServer(type: String?): Boolean = type.equals(SERVER_TYPE, ignoreCase = true)

        private val JSON = "application/json".toMediaType()
    }
}

@Serializable
data class ServerStatus(
    /** Counts by kind (release, suggestion, link), then by status. */
    val items: Map<String, Map<String, Int>> = emptyMap(),
    val queue: Int = 0,
    val artists: ArtistCounts = ArtistCounts(),
    val lastReleases: Long? = null,
    val lastSuggestions: Long? = null,
    val error: String? = null,
    val freeGb: Double? = null,
    val minFreeGb: Double? = null,
    val scan: ScanSummary? = null,
    val torrents: Boolean = false,
    val pool: String = "",
    val version: String = "",
) {
    fun count(kind: String, status: String): Int = items[kind]?.get(status) ?: 0
    val pending: Int get() = items.values.sumOf { it["pending"] ?: 0 }
}

@Serializable
data class ArtistCounts(val total: Int = 0, val matched: Int = 0, val unmatched: Int = 0)

@Serializable
data class ScanSummary(val files: Long = 0, val read: Long = 0, val removed: Long = 0, val seconds: Double = 0.0, val at: Long = 0)

/** A new release, a suggestion or a link: something to download, or downloaded. */
@Serializable
data class ServerItem(
    val id: Long,
    val kind: String = "",
    val artist: String = "",
    val title: String = "",
    @SerialName("type") val releaseType: String? = null,
    val date: String? = null,
    /** Why it was suggested. */
    val reason: String? = null,
    val cover: String? = null,
    val link: String? = null,
    val status: String = "",
    val error: String? = null,
    val created: Long = 0,
    @SerialName("decided_by") val decidedBy: String? = null,
    @SerialName("tracks_total") val tracksTotal: Int = 0,
    @SerialName("tracks_done") val tracksDone: Int = 0,
)

@Serializable
data class ServerTrack(
    val disc: Int = 1,
    val number: Int = 0,
    val title: String = "",
    val artist: String = "",
    val seconds: Double? = null,
    val status: String = "",
    val error: String? = null,
)

@Serializable
data class ServerQueue(val queue: List<ServerItem> = emptyList(), val history: List<ServerItem> = emptyList())

@Serializable
data class LogLine(val seq: Long, val at: Long = 0, val level: String = "", val source: String = "", val text: String = "")

@Serializable
data class LinkAdded(val id: Long = 0, val name: String = "", val tracks: Int = 0)

@Serializable
data class ShufflePreview(val total: Int = 0, val runs: List<PreviewRun> = emptyList(), val first: List<PreviewSong> = emptyList())

@Serializable
data class PreviewRun(val name: String = "", val family: String = "", val start: Int = 0, val len: Int = 0)

@Serializable
data class PreviewSong(
    val title: String = "",
    val artist: String = "",
    val genre: String = "",
    val plays: Int = 0,
    val starred: Boolean = false,
)

@Serializable
data class Changed(val changed: Int = 0)

@Serializable
data class DroppedSong(val id: String, val at: Long = 0)

@Serializable
data class DroppedSongs(val songs: List<DroppedSong> = emptyList())

@Serializable
data class SmartPlaylist(
    val id: String,
    val name: String = "",
    val rules: SmartRules = SmartRules(),
    /** The rules in words: "Jazz · added in the last 30 days · newest first, up to 100". */
    val description: String = "",
    val created: Long = 0,
    val changed: Long = 0,
)

@Serializable
data class SmartPlaylists(val playlists: List<SmartPlaylist> = emptyList())

@Serializable
data class SmartPreview(val count: Int = 0, val description: String = "", val songs: List<SmartPreviewSong> = emptyList())

@Serializable
data class SmartPreviewSong(val id: String = "", val title: String = "", val artist: String = "", val coverArt: String? = null)

@Serializable
data class PoolShuffle(val playlist: String? = null, val songs: List<String> = emptyList(), val seed: Long = 0)
