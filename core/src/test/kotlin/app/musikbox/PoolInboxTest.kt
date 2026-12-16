package app.musikbox

import app.musikbox.data.ListeningStats
import app.musikbox.data.PoolDrops
import app.musikbox.data.PoolInbox
import app.musikbox.data.SmartRules
import app.musikbox.data.TracksPool
import app.musikbox.data.remote.MusikboxServerApi
import app.musikbox.data.remote.SubsonicClient
import app.musikbox.data.settings.Credentials
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

class PoolInboxTest {
    private data class S(val id: String, val at: Long?)

    @Test fun toSortIsWhatCameSinceAndWasntKeptOrDropped() {
        val songs = listOf(S("old", 100), S("kept", 300), S("dropped", 400), S("fresh", 500), S("undated", null))
        fun sort(since: Long) = PoolInbox.toSort(songs, { it.id }, { it.at }, kept = setOf("kept"), dropped = setOf("dropped"), since = since).map { it.id }
        assertEquals(listOf("fresh"), sort(200))
        // Before sorting began there's nothing to sort.
        assertEquals(emptyList<String>(), sort(0))
        // The first time, what's there counts as sorted; after, it stays where it was.
        assertEquals(500L, PoolInbox.startAfterSync(0, songs.map { it.at }))
        assertEquals(200L, PoolInbox.startAfterSync(200, songs.map { it.at }))
    }

    @Test fun onlyOrdinaryPlaylistsKeepSongs() {
        assertTrue(PoolInbox.keeps("p1", "Road trip", poolId = "pool"))
        assertFalse(PoolInbox.keeps("pool", "tracks_pool", poolId = "pool"))
        assertFalse(PoolInbox.keeps("x", "Tracks Pool", poolId = null))
        assertFalse(PoolInbox.keeps("smart-abc", "Added this month", poolId = "pool"))
    }

    @Test fun dropsStayHereWhenTheServerKeepsNone() = runBlocking {
        var kept = setOf("a")
        val drops = PoolDrops(MusikboxServerApi(OkHttpClient()) { null }, { false }, kept) { kept = it }
        assertEquals(PoolDrops.Outcome.HereOnly, drops.set(listOf("b", "c"), dropped = true))
        assertEquals(setOf("a", "b", "c"), kept)
        assertEquals(PoolDrops.Outcome.HereOnly, drops.set(listOf("a"), dropped = false))
        assertEquals(setOf("b", "c"), kept)
        assertEquals(kept, drops.dropped.value)
        assertFalse(drops.refresh())
        assertEquals(setOf("b", "c"), kept)
    }

    @Test fun rulesTravelAsTheServerWritesThem() {
        val json = Json { ignoreUnknownKeys = true; explicitNulls = false }
        val rules = SmartRules(addedWithinDays = 30, played = SmartRules.Played.Never, order = SmartRules.Order.DailyShuffle)
        val text = json.encodeToString(SmartRules.serializer(), rules)
        assertTrue(text, "\"addedWithinDays\":30" in text && "\"played\":\"never\"" in text && "\"order\":\"dailyShuffle\"" in text)
        // Defaults left out: the server fills them in.
        assertFalse(text, "limit" in text)
        val back = json.decodeFromString(SmartRules.serializer(), """{"addedWithinDays":null,"genres":["Jazz"],"played":"any","unplayedForDays":90,"starredOnly":true,"minRating":0,"poolOnly":false,"order":"longestUnplayed","limit":50}""")
        assertEquals(SmartRules(genres = listOf("Jazz"), unplayedForDays = 90, starredOnly = true, order = SmartRules.Order.LongestUnplayed, limit = 50), back)
        assertTrue(SmartRules.isSmart("smart-1f2e"))
        assertFalse(SmartRules.isSmart("pool"))
        assertEquals("A month", SmartRules.daysLabel(30))
    }

    @Test fun statsSayTimeAndKeepChartsReadable() {
        assertEquals("45 min", ListeningStats.timeLabel(45))
        assertEquals("2 h", ListeningStats.timeLabel(120))
        assertEquals("3 h 20 min", ListeningStats.timeLabel(200))
        assertEquals("1 play", ListeningStats.playsLabel(1))
        val days = (1..30).map { ListeningStats.StatsBucket("d$it") }
        val labels = ListeningStats.sparseLabels(days)
        assertEquals("d30", labels.last())
        assertTrue(labels.count { it.isNotEmpty() } <= 8)
        assertEquals(listOf("a", "b"), ListeningStats.sparseLabels(listOf(ListeningStats.StatsBucket("a"), ListeningStats.StatsBucket("b"))))
    }

    /** Against a scratch musikbox-server: MB_TEST_SERVER=http://127.0.0.1:4600 with guest / listen1. */
    @Test fun againstMusikboxServer() = runBlocking {
        val server = System.getenv("MB_TEST_SERVER")
        assumeTrue(server != null)
        val http = OkHttpClient()
        val guest = Credentials.create(server!!, "guest", "listen1")
        val subsonic = SubsonicClient(http) { guest }
        assumeTrue(MusikboxServerApi.isMusikboxServer(subsonic.ping(guest).type))
        val api = MusikboxServerApi(http) { guest }
        val pool = TracksPool.find(subsonic.getPlaylists()) { it.name } ?: return@runBlocking
        val first = subsonic.getPlaylist(pool.id).entry.firstOrNull() ?: return@runBlocking
        val drops = PoolDrops(api, { true }, emptySet()) {}
        assertEquals(PoolDrops.Outcome.Everywhere, drops.set(listOf(first.id), dropped = true))
        assertTrue(first.id !in subsonic.getPlaylist(pool.id).entry.map { it.id })
        // Another device learns of it.
        val other = PoolDrops(api, { true }, emptySet()) {}
        assertTrue(other.refresh())
        assertEquals(setOf(first.id), other.dropped.value)
        drops.set(listOf(first.id), dropped = false)
        assertTrue(first.id in subsonic.getPlaylist(pool.id).entry.map { it.id })

        val preview = api.previewSmartPlaylist(SmartRules(limit = 3))
        assertTrue(preview.count in 1..3)
        val saved = api.saveSmartPlaylist(null, "Core test", SmartRules(order = SmartRules.Order.Title, limit = 3))
        assertTrue(SmartRules.isSmart(saved.id))
        val asPlaylist = subsonic.getPlaylists().first { it.id == saved.id }
        assertEquals(preview.count, asPlaylist.songCount)
        assertEquals(saved.id, api.smartPlaylists().first { it.name == "Core test" }.id)
        api.deleteSmartPlaylist(saved.id)
        assertTrue(api.smartPlaylists().none { it.id == saved.id })

        subsonic.scrobble(first.id, true)
        val stats = api.stats("week")
        assertTrue(stats.plays >= 1)
        assertEquals(7, stats.buckets.size)
    }
}
