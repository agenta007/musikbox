package app.musikbox

import app.musikbox.data.remote.SubsonicClient
import app.musikbox.sync.CloudSync
import app.musikbox.sync.NowPlayingInfo
import app.musikbox.sync.PrefRecord
import app.musikbox.sync.StoredDoc
import app.musikbox.sync.SyncDocStore
import app.musikbox.sync.SyncHost
import app.musikbox.voice.PlaylistNumbers
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Devices syncing through scout's store (here in memory, with scout's version check). */
class CloudSyncTest {
    /** Scout's `/api/sync` for one user: a save based on an old version is refused. */
    class MemoryStore : SyncDocStore {
        var text: String? = null
        var version = 0L
        var saves = 0
        private val lock = Any()
        override suspend fun read() = synchronized(lock) { StoredDoc(text, version) }
        override suspend fun write(text: String, version: Long): Long? = synchronized(lock) {
            if (version != this.version) return null
            this.text = text; this.version++; saves++
            this.version
        }
    }

    class Device(override val deviceName: String) : SyncHost {
        override val deviceId = deviceName
        override val platform = "test"
        override val appVersion = "t"
        var key: ByteArray? = null
        var prefs = mapOf<String, PrefRecord>()
        var share = false
        var radio = mapOf<String, PrefRecord>()
        override suspend fun localRadio() = radio
        override suspend fun applyRadio(changes: Map<String, PrefRecord>) { radio = radio + changes }
        override fun syncKey() = key
        override fun adoptSyncKey(key: ByteArray) { this.key = key }
        override fun shareDownloadList() = share
        override fun manualPeers() = emptyList<String>()
        override suspend fun localPrefs() = prefs
        override suspend fun applyPrefs(changes: Map<String, PrefRecord>) { prefs = prefs + changes }
        override suspend fun nowPlaying(): NowPlayingInfo? = null
        override suspend fun pausePlayback() {}
        override suspend fun remoteCommand(command: app.musikbox.sync.RemoteCommand) = Unit
        override fun log(message: String) { println("[$deviceName] $message") }
    }

    private val store = MemoryStore()
    private val api = SubsonicClient(OkHttpClient()) { null }
    private fun cloud(d: Device, legacy: List<String> = emptyList(), s: SyncDocStore? = store) =
        CloudSync(api, d, CoroutineScope(SupervisorJob() + Dispatchers.IO), { "admin" }, store = { s }, legacyDocs = { legacy })

    @Test fun devicesConvergeThroughScout() = runBlocking {
        val phone = Device("phone").apply { prefs = mapOf("plA" to PrefRecord(favorite = true, favoriteAt = 1000)) }
        val desktop = Device("desktop").apply {
            prefs = mapOf("plB" to PrefRecord(favorite = true, favoriteAt = 2000), "plA" to PrefRecord(lastPlayedAt = 5000))
        }
        cloud(phone).syncNow().getOrThrow()
        cloud(desktop).syncNow().getOrThrow()
        cloud(phone).syncNow().getOrThrow()
        assertEquals(desktop.prefs, phone.prefs)
        assertTrue(phone.prefs["plB"]!!.favorite)
        assertEquals(5000L, phone.prefs["plA"]!!.lastPlayedAt)
        assertNotNull(phone.key)
        assertArrayEquals("both devices share the stored key", phone.key, desktop.key)

        desktop.prefs = desktop.prefs + ("plB" to PrefRecord(favorite = false, favoriteAt = 3000))
        cloud(desktop).syncNow().getOrThrow()
        cloud(phone).syncNow().getOrThrow()
        assertFalse(phone.prefs["plB"]!!.favorite)

        val saves = store.saves
        cloud(phone).syncNow().getOrThrow()
        assertEquals("nothing changed, nothing saved", saves, store.saves)
    }

    @Test fun simultaneousSavesLoseNothing() = runBlocking {
        val devices = (1..6).map { i -> Device("d$i").apply { prefs = mapOf("p$i" to PrefRecord(favorite = true, favoriteAt = i * 10L)) } }
        devices.map { d -> async(Dispatchers.IO) { cloud(d).syncNow().getOrThrow() } }.awaitAll()
        devices.forEach { cloud(it).syncNow().getOrThrow() }
        val expected = (1..6).map { "p$it" }.toSet()
        devices.forEach { assertEquals(it.deviceName, expected, it.prefs.filterValues { r -> r.favorite }.keys) }
        assertEquals(1, devices.map { it.key!!.toList() }.distinct().size)
    }

    @Test fun unsharedDownloadListIsNotClobbered() = runBlocking {
        val sharer = Device("sharer").apply { share = true; prefs = mapOf("p" to PrefRecord(offline = true, offlineAt = 100)) }
        val private = Device("private").apply { prefs = mapOf("p" to PrefRecord(offline = false, offlineAt = 999)) }
        cloud(sharer).syncNow().getOrThrow()
        cloud(private).syncNow().getOrThrow()
        assertFalse(private.prefs["p"]!!.offline)
        val other = Device("other-sharer").apply { share = true }
        cloud(other).syncNow().getOrThrow()
        assertTrue("sharer's download list survives a non-sharing device", other.prefs["p"]!!.offline)
    }

    @Test fun theOldPlaylistIsCarriedOverOnce() = runBlocking {
        val old = """{"v":1,"key":"${"ab".repeat(32)}","prefs":{"gym":{"favorite":true,"favoriteAt":50,"number":4,"numberAt":60}}}"""
        val phone = Device("phone").apply { prefs = mapOf("road" to PrefRecord(favorite = true, favoriteAt = 70)) }
        cloud(phone, legacy = listOf(old)).syncNow().getOrThrow()
        assertEquals(4, phone.prefs.getValue("gym").number)
        assertEquals("ab".repeat(32), phone.key!!.joinToString("") { "%02x".format(it) })
        assertTrue(store.text!!.contains("\"gym\""))
        // Once scout has the doc, the old playlist is no longer read.
        val desktop = Device("desktop")
        var read = false
        CloudSync(api, desktop, CoroutineScope(Dispatchers.IO), { "admin" }, store = { store }, legacyDocs = { read = true; emptyList() })
            .syncNow().getOrThrow()
        assertFalse(read)
        assertTrue(desktop.prefs.getValue("road").favorite)
    }

    @Test fun anUnreadableOldPlaylistSavesNothing() = runBlocking {
        val phone = Device("phone").apply { prefs = mapOf("road" to PrefRecord(favorite = true, favoriteAt = 70)) }
        val r = CloudSync(api, phone, CoroutineScope(Dispatchers.IO), { "admin" }, store = { store }, legacyDocs = { error("server down") }).syncNow()
        assertTrue(r.isFailure)
        assertEquals(0L, store.version)
    }

    @Test fun withoutScoutItSaysSo() = runBlocking {
        val c = cloud(Device("phone"), s = null)
        assertTrue(c.syncNow().isFailure)
        assertTrue(c.status.value.needsScout)
    }

    /** Like the apps: after every change or sync, hand out numbers to saved playlists. */
    private fun Device.fixNumbers(now: Long) { prefs = prefs + PlaylistNumbers.numberFixes(prefs, prefs.keys, now) }
    private fun Device.numbers() = prefs.filterValues { it.favorite && it.number > 0 }.mapValues { it.value.number }
    private suspend fun Device.sync(now: Long) { cloud(this).syncNow().getOrThrow(); fixNumbers(now) }

    @Test fun playlistNumbersSyncBetweenDevices() = runBlocking {
        val phone = Device("phone")
        val desktop = Device("desktop")
        phone.prefs = mapOf("gym" to PrefRecord(favorite = true, favoriteAt = 100), "road" to PrefRecord(favorite = true, favoriteAt = 200))
        phone.fixNumbers(300)
        phone.sync(310); desktop.sync(320)
        assertEquals(mapOf("gym" to 1, "road" to 2), desktop.numbers())

        desktop.prefs = desktop.prefs + PlaylistNumbers.renumber(desktop.prefs, "road", 1, now = 400)
        desktop.sync(410); phone.sync(420)
        assertEquals(mapOf("road" to 1, "gym" to 2), phone.numbers())

        phone.prefs = phone.prefs + ("quiet" to PrefRecord(favorite = true, favoriteAt = 500)); phone.fixNumbers(510)
        desktop.prefs = desktop.prefs + ("party" to PrefRecord(favorite = true, favoriteAt = 505)); desktop.fixNumbers(520)
        repeat(2) { phone.sync(600L + it); desktop.sync(610L + it) }
        phone.sync(700)
        assertEquals(desktop.numbers(), phone.numbers())
        assertEquals(3, phone.numbers()["quiet"])
        assertEquals(4, phone.numbers()["party"])

        phone.prefs = phone.prefs + ("gym" to phone.prefs.getValue("gym").copy(favorite = false, favoriteAt = 800)); phone.fixNumbers(810)
        phone.sync(820); desktop.sync(830)
        assertEquals(mapOf("road" to 1, "quiet" to 3, "party" to 4), desktop.numbers())
    }

    @Test fun aBigDocumentIsFine() = runBlocking {
        // What gave HTTP 414 in a URL: hundreds of playlists' records.
        val phone = Device("phone").apply {
            prefs = (1..600).associate { "playlist$it" to PrefRecord(favorite = it % 3 == 0, favoriteAt = it.toLong(), lastPlayedAt = 1_700_000_000_000 + it) }
        }
        cloud(phone).syncNow().getOrThrow()
        assertTrue(store.text!!.length > 30_000)
        val desktop = Device("desktop")
        cloud(desktop).syncNow().getOrThrow()
        assertEquals(phone.prefs, desktop.prefs)
    }

    @Test fun radioFavouritesSyncWithTheirNumbers() = runBlocking {
        val phone = Device("phone").apply { radio = app.musikbox.radio.RadioFavorites.fixed(app.musikbox.radio.RadioFavorites.fromList(listOf("bbc", "fip")), 10) }
        val desktop = Device("desktop")
        cloud(phone).syncNow().getOrThrow(); cloud(desktop).syncNow().getOrThrow()
        assertEquals(listOf("bbc", "fip"), app.musikbox.radio.RadioFavorites.list(desktop.radio))
        assertEquals(2, app.musikbox.radio.RadioFavorites.number(desktop.radio, "fip"))
        desktop.radio = app.musikbox.radio.RadioFavorites.renumbered(app.musikbox.radio.RadioFavorites.toggled(desktop.radio, "kexp", 20), "kexp", 1, 30)
        cloud(desktop).syncNow().getOrThrow(); cloud(phone).syncNow().getOrThrow()
        assertEquals(mapOf("kexp" to 1, "fip" to 2, "bbc" to 3), phone.radio.filterValues { it.favorite }.mapValues { it.value.number })
    }
}
