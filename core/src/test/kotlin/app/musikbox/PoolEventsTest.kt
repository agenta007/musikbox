package app.musikbox

import app.musikbox.data.TracksPool
import app.musikbox.data.remote.PoolEvents
import app.musikbox.data.settings.Credentials
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetSocketAddress
import java.time.ZoneOffset
import java.util.concurrent.atomic.AtomicInteger

/** The pool events: the stream, as musikbox-server sends it, and what the apps make of the pool. */
class PoolEventsTest {
    private var server: HttpServer? = null

    @After fun tearDown() { server?.stop(0) }

    /** A stub musikbox-server: [respond] gets the connection's number and writes the answer. */
    private fun serve(respond: (Int, com.sun.net.httpserver.HttpExchange) -> Unit): PoolEvents {
        val count = AtomicInteger()
        val s = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        s.createContext("/api/pool/events") { ex -> respond(count.incrementAndGet(), ex) }
        s.executor = java.util.concurrent.Executors.newCachedThreadPool()
        s.start()
        server = s
        val creds = Credentials("http://127.0.0.1:${s.address.port}", "ann", "abc123", "0123456789abcdef0123456789abcdef")
        return PoolEvents(OkHttpClient()) { creds }
    }

    private fun com.sun.net.httpserver.HttpExchange.events(vararg frames: String) {
        responseHeaders.add("Content-Type", "text/event-stream")
        sendResponseHeaders(200, 0)
        responseBody.use { out -> frames.forEach { out.write(it.toByteArray()); out.flush(); Thread.sleep(30) } }
    }

    @Test fun eventsAreReadAcrossLines() {
        val r = PoolEvents.EventReader()
        assertNull(r.line(": keep-alive"))
        assertNull(r.line(""))
        assertNull(r.line("event: pool"))
        assertNull(r.line("data: {\"a\":"))
        assertNull(r.line("data:1}"))
        assertEquals("pool" to "{\"a\":\n1}", r.line(""))
        assertNull(r.line("data: x"))
        assertEquals("message" to "x", r.line(""))
    }

    @Test fun marksArriveAndTheStreamIsOpenedAgainWhenItDrops() = runBlocking {
        val events = serve { n, ex ->
            when (n) {
                // The server restarts after the first stream: the app comes back and catches up.
                1 -> ex.events(": hi\n\n", "event: pool\ndata: {\"mark\":\"a1\",\"songs\":3,\"newest\":1700000000}\n\n")
                else -> ex.events("event: pool\ndata: {\"mark\":\"b2\",\"songs\":4,\"newest\":1700000100}\n\n", ": keep-alive\n\n")
            }
        }
        val seen = mutableListOf<PoolEvents.PoolMark>()
        val second = CompletableDeferred<Unit>()
        val job = launch {
            events.follow { mark ->
                seen += mark
                if (seen.size == 2) second.complete(Unit)
            }
        }
        withTimeout(10_000) { second.await() }
        assertEquals(PoolEvents.Link.Live, events.link.value)
        job.cancel()
        job.join()
        assertEquals(listOf("a1" to 3, "b2" to 4), seen.map { it.mark to it.songs })
        assertEquals(PoolEvents.Link.Off, events.link.value)
    }

    @Test fun aServerWithoutPoolEventsIsLeftAlone() = runBlocking {
        val asked = AtomicInteger()
        val events = serve { _, ex -> asked.incrementAndGet(); ex.sendResponseHeaders(404, -1); ex.close() }
        withTimeout(5_000) { events.follow { error("no events expected") } }
        assertEquals(PoolEvents.Link.Unsupported, events.link.value)
        assertEquals(1, asked.get())
    }

    @Test fun aRefusedLoginStopsFollowing() = runBlocking {
        val events = serve { _, ex -> ex.sendResponseHeaders(401, -1); ex.close() }
        withTimeout(5_000) { events.follow { error("no events expected") } }
        assertEquals(PoolEvents.Link.Off, events.link.value)
    }

    @Test fun cancellingEndsAStreamThatIsWaiting() = runBlocking {
        val opened = CompletableDeferred<Unit>()
        val events = serve { _, ex ->
            ex.responseHeaders.add("Content-Type", "text/event-stream")
            ex.sendResponseHeaders(200, 0)
            ex.responseBody.write("event: pool\ndata: {\"mark\":\"a\"}\n\n".toByteArray()); ex.responseBody.flush()
            runCatching { Thread.sleep(60_000) }
        }
        val job = launch { events.follow { opened.complete(Unit) } }
        withTimeout(5_000) { opened.await() }
        withTimeout(5_000) { job.cancel(); job.join() }
        assertFalse(job.isActive)
    }

    @Test fun thePoolIsFoundByTheServersIdOrItsName() {
        data class P(val id: String, val name: String)
        assertEquals("pool", TracksPool.find(listOf(P("1", "Gym"), P("pool", "Downloads")), { it.id }, { it.name })?.id)
        assertEquals("7", TracksPool.find(listOf(P("1", "Gym"), P("7", "Tracks Pool")), { it.id }, { it.name })?.id)
        assertNull(TracksPool.find(listOf(P("1", "Gym")), { it.id }, { it.name }))
    }

    @Test fun newSongsAreTheOnesAfterTheLastLook() {
        val a = TracksPool.addedAt("2026-12-10T08:00:00Z")!!
        assertEquals(a, TracksPool.addedAt("2026-12-10T10:00:00+02:00"))
        assertEquals(a + 123, TracksPool.addedAt("2026-12-10T08:00:00.123456789Z"))
        assertNull(TracksPool.addedAt("yesterday"))
        assertNull(TracksPool.addedAt(null))
        val added = listOf(a - 1000, a, a + 1000, null)
        // Before the first look nothing is new; the first sync makes everything there seen.
        assertEquals(0, TracksPool.newCount(added, 0))
        val seen = TracksPool.seenAfterSync(0, added)
        assertEquals(a + 1000, seen)
        assertEquals(seen, TracksPool.seenAfterSync(seen, added + (a + 5000)))
        assertEquals(1, TracksPool.newCount(added + (a + 5000), seen))
        assertTrue(TracksPool.isNew(a + 5000, seen))
        assertFalse(TracksPool.isNew(null, seen))
    }

    @Test fun arrivalsAreAnnouncedByName() {
        assertNull(TracksPool.arrivalNotice(emptyList()))
        assertEquals("New in the tracks pool" to "Wren Harbor – First Light", TracksPool.arrivalNotice(listOf("Wren Harbor" to "First Light")))
        assertEquals(
            "2 new songs in the tracks pool" to "A – x and y",
            TracksPool.arrivalNotice(listOf("A" to "x", null to "y")),
        )
        assertEquals(
            "4 new songs in the tracks pool" to "A – x, B – y and 2 more",
            TracksPool.arrivalNotice(listOf("A" to "x", "B" to "y", "C" to "z", "D" to "w")),
        )
    }

    @Test fun songsGoUnderHeadingsNewestFirst() {
        val zone = ZoneOffset.UTC
        // Thursday 2026-12-10, noon.
        val now = TracksPool.addedAt("2026-12-10T12:00:00Z")!!
        val songs = listOf(
            "old" to "2026-10-01T00:00:00Z", "monday" to "2026-12-07T09:00:00Z", "today" to "2026-12-10T01:00:00Z",
            "nodate" to null, "yesterday" to "2026-12-09T23:00:00Z", "december" to "2026-12-02T00:00:00Z",
            "today2" to "2026-12-10T11:00:00Z",
        )
        val groups = TracksPool.byPeriod(songs, { TracksPool.addedAt(it.second) }, now, zone)
        assertEquals(
            listOf(
                TracksPool.Period.Today to listOf("today2", "today"),
                TracksPool.Period.Yesterday to listOf("yesterday"),
                TracksPool.Period.Week to listOf("monday"),
                TracksPool.Period.Month to listOf("december"),
                TracksPool.Period.Earlier to listOf("old", "nodate"),
            ),
            groups.map { (p, list) -> p to list.map { it.first } },
        )
    }
}
