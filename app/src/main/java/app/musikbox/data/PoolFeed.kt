package app.musikbox.data

import app.musikbox.data.local.SongEntity
import app.musikbox.data.remote.MusikboxServerApi
import app.musikbox.data.remote.PoolEvents
import app.musikbox.data.remote.ServerApiException
import app.musikbox.data.settings.SettingsStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/**
 * The tracks pool, kept up to date while the app is open: musikbox-server says when songs land
 * in it (see [PoolEvents]) and its songs are fetched straight away. Other servers' pools follow
 * the library sync. Counts the songs that came since the pool was last looked at.
 */
class PoolFeed(
    private val events: PoolEvents,
    private val server: MusikboxServerApi,
    /** Whether the server is musikbox-server (it keeps each listener's drops). */
    private val onMusikboxServer: StateFlow<Boolean>,
    private val library: LibraryRepository,
    private val settings: SettingsStore,
    private val scope: CoroutineScope,
) {
    /** Songs dropped from the pool: out of it here, and on musikbox-server for all this account's devices. */
    val drops = PoolDrops(server, { onMusikboxServer.value }, settings.current.poolDropped) { d -> scope.launch { settings.setPoolDropped(d) } }

    /** Whether the server tells this app when the pool changes. */
    val link: StateFlow<PoolEvents.Link> = events.link

    val songs: StateFlow<List<SongEntity>> = library.poolSongs.stateIn(scope, SharingStarted.Eagerly, emptyList())

    /** Songs that came in since sorting began and are neither kept nor dropped, newest first ([PoolInbox]). */
    val toSort: StateFlow<List<SongEntity>> = combine(
        songs, library.keptIds, drops.dropped, settings.settings.map { it.poolSortSince }.distinctUntilChanged(),
    ) { songs, kept, dropped, since ->
        TracksPool.newestFirst(PoolInbox.toSort(songs, { it.id }, { TracksPool.addedAt(it.created) }, kept, dropped, since)) { TracksPool.addedAt(it.created) }
    }.flowOn(Dispatchers.Default).stateIn(scope, SharingStarted.Eagerly, emptyList())

    /** Songs that came since the pool was last looked at. */
    val newCount: StateFlow<Int> = combine(songs, settings.settings.map { it.poolSeenAt }.distinctUntilChanged()) { songs, seen ->
        TracksPool.newCount(songs.map { TracksPool.addedAt(it.created) }, seen)
    }.flowOn(Dispatchers.Default).stateIn(scope, SharingStarted.Eagerly, 0)

    init {
        scope.launch {
            var datesAsked = false
            songs.collect { list ->
                // Songs kept from before this version have no dates: fetch the pool once to get them.
                if (list.isNotEmpty() && list.all { it.created == null } && !datesAsked) {
                    datesAsked = true
                    library.syncPool()
                    return@collect
                }
                // The first time the pool's songs are known, what's there already isn't new.
                val added = list.map { TracksPool.addedAt(it.created) }
                val seen = settings.current.poolSeenAt
                val after = TracksPool.seenAfterSync(seen, added)
                if (after != seen) settings.setPoolSeenAt(after)
                // Sorting begins with what comes next, likewise.
                val since = settings.current.poolSortSince
                val start = PoolInbox.startAfterSync(since, added)
                if (start != since) settings.setPoolSortSince(start)
            }
        }
        // Drops made on other devices, once the server is known to keep them.
        scope.launch { onMusikboxServer.collect { if (it) drops.refresh() } }
    }

    /** Drops [ids] from the pool ([dropped] false: brings them back), saying how it went. */
    suspend fun drop(ids: Collection<String>, dropped: Boolean = true): PoolDrops.Outcome = drops.set(ids, dropped)

    /** Everything to sort counts as sorted: the inbox starts again from the newest song. */
    fun sortedAll() {
        val newest = TracksPool.newest(songs.value.map { TracksPool.addedAt(it.created) })
        if (newest > 0) scope.launch { settings.setPoolSortSince(newest) }
    }

    /** Older songs, from before sorting began, are to sort too. */
    fun sortOlderToo() { scope.launch { settings.setPoolSortSince(1L) } }

    /**
     * Plays the pool: the server's smart shuffle when there's one, else a plain shuffle. A message
     * when the smart one failed and a plain one plays; null otherwise, or with no pool to play.
     */
    suspend fun playShuffled(player: app.musikbox.playback.PlayerConnection): String? {
        val id = library.pool.first()?.id ?: return null
        val all = library.poolSongs.first()
        return runCatching { smartShuffle() }.fold(
            onSuccess = { smart ->
                if (smart != null) player.playSongs(smart.first, 0, smart.second, shuffle = false)
                else player.playSongs(all, 0, id, shuffle = true)
                null
            },
            onFailure = {
                player.playSongs(all, 0, id, shuffle = true)
                "No smart shuffle (${it.message ?: "the server didn't answer"}), so a plain one"
            },
        )
    }

    /** The songs dropped, the ones still on the server, for bringing back. */
    suspend fun droppedSongs(): List<SongEntity> = library.songsById(drops.dropped.value.toList().take(500))

    /** Follows the server's pool events until cancelled; call while the app is on screen. */
    suspend fun follow() {
        settings.settings.first { it.credentials != null }
        events.follow { mark ->
            // The first event as the stream opens says whether anything came while away.
            if (mark.mark != settings.current.poolMark) {
                drops.refresh()
                library.syncPool().onSuccess { settings.setPoolMark(mark.mark) }
            }
        }
    }

    /** The pool was looked at: what's in it now isn't new any more. */
    fun markSeen() {
        val newest = TracksPool.newest(songs.value.map { TracksPool.addedAt(it.created) })
        if (newest > settings.current.poolSeenAt) scope.launch { settings.setPoolSeenAt(newest) }
    }

    /**
     * The pool in musikbox-server's smart shuffle (genre runs, no artist back too soon, unheard
     * songs mixed in) with its playlist's id; null from other servers, which haven't got one.
     */
    suspend fun smartShuffle(): Pair<List<SongEntity>, String>? {
        val shuffled = try {
            server.poolShuffle()
        } catch (e: ServerApiException) {
            if (e.status == 404 || e.status == 405) return null
            throw e
        }
        val id = shuffled.playlist ?: library.pool.first()?.id ?: TracksPool.SERVER_ID
        // From the database: right after a cold start (a widget's button, a car) the flow may not have it yet.
        val byId = library.poolSongs.first().associateBy { it.id }
        return shuffled.songs.mapNotNull { byId[it] }.takeIf { it.isNotEmpty() }?.let { it to id }
    }
}
