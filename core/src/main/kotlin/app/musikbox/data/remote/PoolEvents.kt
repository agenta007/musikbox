package app.musikbox.data.remote

import app.musikbox.data.settings.Credentials
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit

/**
 * musikbox-server's pool events (`GET /api/pool/events`, server-sent events): a [PoolMark] as the
 * stream opens and again whenever the songs in the tracks pool change, so the apps fetch the pool
 * right after a song lands in it instead of at the next sync. Other servers haven't got it:
 * [link] is then [Link.Unsupported] and [follow] returns, until it's called again.
 */
class PoolEvents(http: OkHttpClient, private val credentials: () -> Credentials?) {
    enum class Link {
        /** Not following (signed out, or the login was refused). */
        Off,
        /** Opening the stream, or waiting to open it again after it dropped. */
        Connecting,
        /** The server will say when the pool changes. */
        Live,
        /** The server has no pool events (Navidrome, or an older musikbox-server). */
        Unsupported,
    }

    /** The pool in brief: when [mark] changes, so did its songs. [newest]: Unix seconds. */
    @Serializable
    data class PoolMark(val mark: String, val songs: Int = 0, val newest: Long = 0)

    // The server says something at least every 25 s; a stream silent for longer is gone.
    private val http = http.newBuilder().readTimeout(75, TimeUnit.SECONDS).build()
    private val json = Json { ignoreUnknownKeys = true }

    private val _link = MutableStateFlow(Link.Off)
    val link: StateFlow<Link> = _link.asStateFlow()

    /**
     * Follows the pool while the caller's coroutine runs, calling [onMark] for each event (the
     * first as the stream opens). A dropped stream is opened again, after a longer wait each
     * time it fails. Returns when signed out, the login is refused, or the server has no events.
     */
    suspend fun follow(onMark: suspend (PoolMark) -> Unit) {
        var wait = FIRST_RETRY_MS
        try {
            while (true) {
                val creds = credentials() ?: run { _link.value = Link.Off; return }
                _link.value = Link.Connecting
                try {
                    stream(creds) { mark ->
                        wait = FIRST_RETRY_MS
                        _link.value = Link.Live
                        onMark(mark)
                    }
                } catch (e: ServerApiException) {
                    when (e.status) {
                        404, 405 -> { _link.value = Link.Unsupported; return }
                        401, 403 -> { _link.value = Link.Off; return }
                    }
                } catch (e: java.io.IOException) {
                    // Offline, or the server restarted: try again below.
                }
                _link.value = Link.Connecting
                delay(wait)
                wait = (wait * 2).coerceAtMost(LAST_RETRY_MS)
            }
        } finally {
            if (_link.value == Link.Live || _link.value == Link.Connecting) _link.value = Link.Off
        }
    }

    private suspend fun stream(creds: Credentials, onMark: suspend (PoolMark) -> Unit) = coroutineScope {
        val url = creds.serverUrl.toHttpUrl().newBuilder()
            .addPathSegments("api/pool/events")
            .addQueryParameter("u", creds.username)
            .addQueryParameter("t", creds.token)
            .addQueryParameter("s", creds.salt)
            .addQueryParameter("c", "musikbox")
            .build()
        val call = http.newCall(Request.Builder().url(url).header("Accept", "text/event-stream").build())
        // The read below blocks: cancelling the call is what ends it when the caller stops following.
        val canceller = launch { try { awaitCancellation() } finally { call.cancel() } }
        try {
            withContext(Dispatchers.IO) {
                call.execute().use { resp ->
                    if (!resp.isSuccessful) throw ServerApiException(resp.code, "The server answered HTTP ${resp.code}")
                    val source = resp.body?.source() ?: return@use
                    val events = EventReader()
                    while (true) {
                        val line = source.readUtf8Line() ?: break
                        val (name, data) = events.line(line) ?: continue
                        if (name == "pool") onMark(json.decodeFromString(PoolMark.serializer(), data))
                    }
                }
            }
        } finally {
            canceller.cancel()
        }
    }

    /** Server-sent events, line by line: an event (name, data) at each blank line. */
    class EventReader {
        private var name = ""
        private val data = StringBuilder()

        fun line(line: String): Pair<String, String>? {
            when {
                line.isEmpty() -> {
                    val event = (name.ifEmpty { "message" } to data.toString()).takeIf { data.isNotEmpty() }
                    name = ""
                    data.clear()
                    return event
                }
                line.startsWith(":") -> {}
                line.startsWith("event:") -> name = line.removePrefix("event:").trim()
                line.startsWith("data:") -> {
                    if (data.isNotEmpty()) data.append('\n')
                    data.append(line.removePrefix("data:").removePrefix(" "))
                }
            }
            return null
        }
    }

    companion object {
        const val FIRST_RETRY_MS = 2_000L
        const val LAST_RETRY_MS = 60_000L
    }
}
