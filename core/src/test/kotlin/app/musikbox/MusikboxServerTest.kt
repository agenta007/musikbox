package app.musikbox

import app.musikbox.data.TracksPool
import app.musikbox.data.remote.MusikboxServerApi
import app.musikbox.data.remote.ServerApiException
import app.musikbox.data.remote.SubsonicClient
import app.musikbox.data.remote.SubsonicException
import app.musikbox.data.settings.Credentials
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * Against a scratch musikbox-server: MB_TEST_SERVER=http://127.0.0.1:4600 with an admin
 * (admin / testpass) and a listener (guest / listen1).
 */
class MusikboxServerTest {
    private val server: String? = System.getenv("MB_TEST_SERVER")
    private val http = OkHttpClient()

    private fun creds(user: String, pw: String) = Credentials.create(server!!, user, pw)

    private fun isMusikboxServer(): Boolean = runBlocking {
        MusikboxServerApi.isMusikboxServer(SubsonicClient(http) { null }.ping(creds("admin", "testpass")).type)
    }

    @Test fun recognisesTheServer() {
        assertTrue(MusikboxServerApi.isMusikboxServer("musikbox-server"))
        assertFalse(MusikboxServerApi.isMusikboxServer("navidrome"))
        assertFalse(MusikboxServerApi.isMusikboxServer(null))
    }

    @Test fun anAdminRunsTheServerWithTheAppsLogin() = runBlocking {
        assumeTrue(server != null && isMusikboxServer())
        val admin = creds("admin", "testpass")
        val api = MusikboxServerApi(http) { admin }
        val status = api.status()
        assertTrue(status.version.isNotEmpty())
        assertTrue(status.pool.isNotEmpty())
        api.scan()
        api.check()
        assertTrue(api.log().isNotEmpty())
        val queue = api.queue()
        assertTrue(queue.queue.size == status.queue)
        // The pool, shuffled for this account, is the pool playlist's songs.
        val subsonic = SubsonicClient(http) { admin }
        val pool = TracksPool.find(subsonic.getPlaylists()) { it.name }
            ?: return@runBlocking fail("No pool playlist")
        val poolSongs = subsonic.getPlaylist(pool.id).entry.map { it.id }.toSet()
        val shuffled = api.poolShuffle(seed = 7)
        assertEquals(pool.id, shuffled.playlist)
        assertEquals(poolSongs, shuffled.songs.toSet())
        assertEquals(shuffled.songs, api.poolShuffle(seed = 7).songs)
        assertEquals(shuffled.songs.size, api.shufflePreview().total)
        // A link that isn't one: the server's own words come back.
        val bad = runCatching { api.addLink("not a link") }.exceptionOrNull()
        assertTrue("$bad", bad is ServerApiException && bad.status == 400 && !bad.message.isNullOrBlank())
    }

    @Test fun listenersCantRunTheServer() = runBlocking {
        assumeTrue(server != null && isMusikboxServer())
        val guest = creds("guest", "listen1")
        val e = runCatching { MusikboxServerApi(http) { guest }.status() }.exceptionOrNull()
        assertTrue("$e", e is ServerApiException && e.status == 403)
        val wrong = runCatching { MusikboxServerApi(http) { creds("admin", "nope") }.status() }.exceptionOrNull()
        assertTrue("$wrong", wrong is ServerApiException && wrong.status == 401)
        assertFalse(SubsonicClient(http) { guest }.getUser("guest").adminRole)
    }

    @Test fun usersAreManagedThroughSubsonic() = runBlocking {
        assumeTrue(server != null && isMusikboxServer())
        val admin = creds("admin", "testpass")
        val api = SubsonicClient(http) { admin }
        assertTrue(api.getUser("admin").adminRole)
        val name = "app-test-${System.nanoTime() % 100_000}"
        api.createUser(name, "first pass", admin = false)
        try {
            assertTrue(api.getUsers().any { it.username == name && !it.adminRole })
            // Their own login works, and the new password replaces the old.
            SubsonicClient(http) { null }.ping(creds(name, "first pass"))
            api.updateUser(name, admin = true, password = "second pass")
            assertTrue(api.getUser(name).adminRole)
            val old = runCatching { SubsonicClient(http) { null }.ping(creds(name, "first pass")) }.exceptionOrNull()
            assertTrue("$old", old is SubsonicException && old.code == 40)
            SubsonicClient(http) { null }.ping(creds(name, "second pass"))
        } finally {
            api.deleteUser(name)
        }
        assertFalse(api.getUsers().any { it.username == name })
        val status = api.startScan()
        assertTrue(status.scanning || status.count >= 0)
    }
}
