package app.musikbox

import app.musikbox.CloudSyncTest.Device
import app.musikbox.data.remote.SubsonicClient
import app.musikbox.data.settings.Credentials
import app.musikbox.sync.CloudSync
import app.musikbox.sync.PrefRecord
import app.musikbox.sync.SYNC_PLAYLIST_NAME
import app.musikbox.sync.ScoutSyncStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * Sync against a real Navidrome and a real scout. Runs only with MB_TEST_SERVER=http://127.0.0.1:4599
 * (user admin / password testpass) and, for scout, MB_TEST_SCOUT=http://127.0.0.1:<port>, a scout
 * using that Navidrome with a scratch database.
 */
class CloudSyncServerTest {
    private val server = System.getenv("MB_TEST_SERVER")
    private val scout = System.getenv("MB_TEST_SCOUT")

    @Test fun throughARealScoutAndCarriedOverFromTheOldPlaylist() = runBlocking {
        assumeTrue("set MB_TEST_SERVER and MB_TEST_SCOUT to run", server != null && scout != null)
        val http = OkHttpClient()
        val creds = Credentials.create(server!!, "admin", "testpass")
        val api = SubsonicClient(http) { creds }
        // What an older musikbox left behind.
        api.getPlaylists().filter { it.name == SYNC_PLAYLIST_NAME }.forEach { api.deletePlaylist(it.id) }
        api.createPlaylist(SYNC_PLAYLIST_NAME, emptyList())
        val old = api.getPlaylists().first { it.name == SYNC_PLAYLIST_NAME }
        val oldDoc = """{"v":1,"prefs":{"gym":{"favorite":true,"favoriteAt":50,"number":4,"numberAt":60}}}"""
        api.updatePlaylist(old.id, comment = oldDoc, public = false)

        fun cloud(d: Device) = CloudSync(
            api, d, CoroutineScope(SupervisorJob() + Dispatchers.IO), { "admin" },
            store = { ScoutSyncStore(http, ScoutSyncStore.apiUrl(scout!!, "sync")!!, Credentials.create(server, "admin", "testpass")) },
        )
        val phone = Device("phone").apply {
            prefs = (1..400).associate { "playlist$it" to PrefRecord(favorite = it % 4 == 0, favoriteAt = it.toLong(), lastPlayedAt = 1_700_000_000_000 + it) }
        }
        cloud(phone).syncNow().getOrThrow()
        assertEquals("carried over from the old playlist", 4, phone.prefs.getValue("gym").number)
        val desktop = Device("desktop")
        cloud(desktop).syncNow().getOrThrow()
        assertEquals(phone.prefs, desktop.prefs)
        assertEquals("the old playlist is left alone", oldDoc, api.getPlaylists().first { it.id == old.id }.comment)

        desktop.prefs = desktop.prefs + ("gym" to desktop.prefs.getValue("gym").copy(number = 7, numberAt = 9_000))
        cloud(desktop).syncNow().getOrThrow()
        cloud(phone).syncNow().getOrThrow()
        assertEquals(7, phone.prefs.getValue("gym").number)

        val wrong = CloudSync(api, Device("x"), CoroutineScope(Dispatchers.IO), { "admin" },
            store = { ScoutSyncStore(http, ScoutSyncStore.apiUrl(scout!!, "sync")!!, Credentials.create(server, "admin", "nope")) })
        val r = wrong.syncNow()
        assertTrue(r.isFailure)
        assertTrue(r.exceptionOrNull()!!.message!!, "Wrong username or password" in r.exceptionOrNull()!!.message!!)
        assertNull(wrong.status.value.lastSyncAt.takeIf { it > 0 })
    }
}
