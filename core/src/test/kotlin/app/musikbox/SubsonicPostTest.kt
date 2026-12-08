package app.musikbox

import app.musikbox.data.remote.SubsonicClient
import app.musikbox.data.settings.Credentials
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import java.io.IOException
import java.net.InetSocketAddress
import java.net.URLDecoder

/** Long requests (hundreds of songs) go as a form POST, so a proxy's URL limit can't refuse them. */
class SubsonicPostTest {
    private data class Seen(val method: String, val query: List<Pair<String, String>>, val form: List<Pair<String, String>>)

    private lateinit var server: HttpServer
    private lateinit var api: SubsonicClient
    private val seen = mutableListOf<Seen>()
    private var status = 200

    private fun pairs(s: String?): List<Pair<String, String>> =
        s.orEmpty().split('&').filter { it.isNotEmpty() }.map {
            val (k, v) = (it.split('=', limit = 2) + "").take(2)
            URLDecoder.decode(k, "UTF-8") to URLDecoder.decode(v, "UTF-8")
        }

    @Before fun setUp() {
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/rest/") { ex ->
            seen += Seen(ex.requestMethod, pairs(ex.requestURI.rawQuery), pairs(ex.requestBody.readBytes().decodeToString()))
            val out = """{"subsonic-response":{"status":"ok","version":"1.16.1"}}""".toByteArray()
            ex.sendResponseHeaders(status, out.size.toLong()); ex.responseBody.use { it.write(out) }
        }
        server.start()
        val creds = Credentials("http://127.0.0.1:${server.address.port}", "ann", "abc123", "0123456789abcdef0123456789abcdef")
        api = SubsonicClient(OkHttpClient()) { creds }
    }

    @After fun tearDown() = server.stop(0)

    private val ids = (1..400).map { "song-%04d-4f0c9a7e2b".format(it) }
    private val auth = listOf("u", "t", "s", "v", "c", "f")

    @Test fun shortRequestIsAGetWithEverythingInTheUrl() = runBlocking {
        api.createPlaylist("Road trip", ids.take(3))
        val r = seen.single()
        assertEquals("GET", r.method)
        assertEquals(auth + "name" + List(3) { "songId" }, r.query.map { it.first })
        assertEquals(ids.take(3), r.query.filter { it.first == "songId" }.map { it.second })
    }

    @Test fun manySongsGoInAFormBody() = runBlocking {
        api.createPlaylist("Everything & more", ids)
        val r = seen.single()
        assertEquals("POST", r.method)
        assertEquals(auth, r.query.map { it.first })
        assertEquals("ann", r.query.first().second)
        assertEquals("name" to "Everything & more", r.form.first())
        assertEquals(ids, r.form.drop(1).filter { it.first == "songId" }.map { it.second })
        assertEquals(401, r.form.size)
    }

    @Test fun addingManySongsKeepsTheirOrder() = runBlocking {
        api.updatePlaylist("pl-1", addSongIds = ids, comment = "ünïcode ♫ " + "x".repeat(3000))
        val r = seen.single()
        assertEquals("POST", r.method)
        assertEquals(listOf("playlistId" to "pl-1"), r.form.take(1))
        assertEquals("ünïcode ♫ " + "x".repeat(3000), r.form.single { it.first == "comment" }.second)
        assertEquals(ids, r.form.filter { it.first == "songIdToAdd" }.map { it.second })
    }

    @Test fun refusedFormSaysSo() = runBlocking {
        status = 405
        val e = runCatching { api.createPlaylist("Big", ids) }.exceptionOrNull()
        assertTrue(e is IOException && "HTTP 405" in e.message!! && "form" in e.message!!)
        status = 414
        val tooLong = runCatching { api.createPlaylist("Small", ids.take(2)) }.exceptionOrNull()
        assertEquals("The request was too long for the server or its proxy (HTTP 414)", tooLong?.message)
    }

    /** Against a real Navidrome: MB_TEST_SERVER=http://127.0.0.1:4599 (admin / testpass). */
    @Test fun navidromeTakesLongRequests() = runBlocking {
        val url = System.getenv("MB_TEST_SERVER")
        assumeTrue("set MB_TEST_SERVER to run", url != null)
        val real = SubsonicClient(OkHttpClient()) { Credentials.create(url!!, "admin", "testpass") }
        val songs = real.search("", 500).map { it.id }
        assumeTrue("the test server has songs", songs.isNotEmpty())
        // Repeats are allowed in a playlist: enough ids for a URL far past nginx's 8 KB.
        val many = List(400) { songs[it % songs.size] }
        val name = "musikbox-post-test-${System.nanoTime()}"
        real.createPlaylist(name, many)
        val created = real.getPlaylists().single { it.name == name }
        try {
            assertEquals(400, real.getPlaylist(created.id).entry.size)
            val comment = "long comment ♫ " + "y".repeat(20_000)
            real.updatePlaylist(created.id, addSongIds = many.take(100), comment = comment)
            val after = real.getPlaylists().single { it.id == created.id }
            assertEquals(comment, after.comment)
            assertEquals(500, real.getPlaylist(created.id).entry.size)
        } finally {
            real.deletePlaylist(created.id)
        }
    }
}
