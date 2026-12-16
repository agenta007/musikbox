package app.musikbox.desktop.data

import app.musikbox.data.PoolDrops
import app.musikbox.data.PoolInbox
import app.musikbox.data.TracksPool
import app.musikbox.data.remote.MusikboxServerApi
import app.musikbox.data.remote.PoolEvents
import app.musikbox.data.remote.ServerApiException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/**
 * The tracks pool, kept up to date: musikbox-server says when songs land in it (see [PoolEvents])
 * and its songs are fetched straight away. Other servers' pools follow the library sync. Counts
 * the songs that came since the pool was last looked at.
 */
class PoolFeed(
    private val events: PoolEvents,
    private val server: MusikboxServerApi,
    /** Whether the server is musikbox-server (it keeps each listener's drops). */
    private val onMusikboxServer: StateFlow<Boolean>,
    private val library: Library,
    private val settings: SettingsRepo,
    private val scope: CoroutineScope,
) {
    /** Songs dropped from the pool: out of it here, and on musikbox-server for all this account's devices. */
    val drops = PoolDrops(server, { onMusikboxServer.value }, settings.current.poolDropped) { d -> settings.update { it.copy(poolDropped = d) } }

    /** Songs that came in since sorting began and are neither kept nor dropped, newest first ([PoolInbox]). */
    val toSort: StateFlow<List<Song>> = combine(
        library.poolSongs, library.keptIds, drops.dropped, settings.state.map { it.poolSortSince }.distinctUntilChanged(),
    ) { songs, kept, dropped, since ->
        TracksPool.newestFirst(PoolInbox.toSort(songs, { it.id }, { TracksPool.addedAt(it.created) }, kept, dropped, since)) { TracksPool.addedAt(it.created) }
    }.flowOn(Dispatchers.Default).stateIn(scope, SharingStarted.Eagerly, emptyList())

    /** Whether the server tells this app when the pool changes. */
    val link: StateFlow<PoolEvents.Link> = events.link

    /** Songs that came since the pool was last looked at. */
    val newCount: StateFlow<Int> = combine(library.poolSongs, settings.state.map { it.poolSeenAt }.distinctUntilChanged()) { songs, seen ->
        TracksPool.newCount(songs.map { TracksPool.addedAt(it.created) }, seen)
    }.flowOn(Dispatchers.Default).stateIn(scope, SharingStarted.Eagerly, 0)

    private var job: Job? = null

    /** Follows the sign-in; safe to call again. */
    fun start() {
        if (job != null) return
        job = scope.launch {
            launch {
                var datesAsked = false
                library.poolSongs.collect { songs ->
                    // Songs kept from before this version have no dates: fetch the pool once to get them.
                    if (songs.isNotEmpty() && songs.all { it.created == null } && !datesAsked) {
                        datesAsked = true
                        library.syncPool()
                        return@collect
                    }
                    // The first time the pool's songs are known, what's there already isn't new.
                    val added = songs.map { TracksPool.addedAt(it.created) }
                    val seen = settings.current.poolSeenAt
                    val after = TracksPool.seenAfterSync(seen, added)
                    if (after != seen) settings.update { it.copy(poolSeenAt = after) }
                    // Sorting begins with what comes next, likewise.
                    val since = settings.current.poolSortSince
                    val start = PoolInbox.startAfterSync(since, added)
                    if (start != since) settings.update { it.copy(poolSortSince = start) }
                }
            }
            // Drops made on other devices, once the server is known to keep them.
            launch { onMusikboxServer.collect { if (it) drops.refresh() } }
            settings.state.map { it.credentials }.distinctUntilChanged().collectLatest { creds ->
                if (creds == null) return@collectLatest
                events.follow { mark ->
                    // The first event as the stream opens says whether anything came while away.
                    System.err.println("[dbg] mark ${mark.mark} saved ${settings.current.poolMark}")
                    if (mark.mark != settings.current.poolMark) {
                        drops.refresh()
                        val before = poolSongsNow().map { it.id }.toSet()
                        library.syncPool().onSuccess {
                            settings.update { it.copy(poolMark = mark.mark) }
                            // Songs that weren't there and came after the last look: someone may want to know.
                            val seen = settings.current.poolSeenAt
                            val arrived = poolSongsNow().filter { it.id !in before && TracksPool.isNew(TracksPool.addedAt(it.created), seen) }
                            System.err.println("[dbg] before ${before.size} after ${poolSongsNow().size} arrived ${arrived.map { it.title }} seen $seen cb ${onArrivals != null}")
                            if (before.isNotEmpty() && arrived.isNotEmpty()) onArrivals?.invoke(arrived)
                        }
                    }
                }
            }
        }
    }

    /** Called with the songs that just came into the pool (see [start]). */
    var onArrivals: ((List<Song>) -> Unit)? = null

    /** Asks the window to show the pool (a notification was clicked). */
    val openRequests = kotlinx.coroutines.flow.MutableSharedFlow<Unit>(extraBufferCapacity = 1)

    /** The pool's songs as they are now (not as [Library.poolSongs] last worked them out). */
    private fun poolSongsNow(): List<Song> {
        val dropped = drops.dropped.value
        return library.pool.value?.id?.let { library.tracksNow(it) }.orEmpty().filter { it.id !in dropped }
    }

    /** Drops [songs] from the pool ([dropped] false: brings them back), saying how it went. */
    suspend fun drop(songs: Collection<String>, dropped: Boolean = true): PoolDrops.Outcome = drops.set(songs, dropped)

    /** Everything to sort counts as sorted: the inbox starts again from the newest song. */
    fun sortedAll() {
        val newest = TracksPool.newest(library.poolSongs.value.map { TracksPool.addedAt(it.created) })
        if (newest > 0) settings.update { it.copy(poolSortSince = newest) }
    }

    /** Older songs, from before sorting began, are to sort too. */
    fun sortOlderToo() = settings.update { it.copy(poolSortSince = 1L) }

    /**
     * Plays the pool: the server's smart shuffle when there's one, else a plain shuffle. A message
     * when the smart one failed and a plain one plays; null otherwise, or with no pool to play.
     */
    suspend fun playShuffled(player: app.musikbox.desktop.player.Player): String? {
        val id = library.pool.value?.id ?: return null
        val all = library.poolSongs.value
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
    suspend fun droppedSongs(): List<Song> = library.songsById(drops.dropped.value.toList().take(500))

    /** The pool was looked at: what's in it now isn't new any more. */
    fun markSeen() {
        val newest = TracksPool.newest(library.poolSongs.value.map { TracksPool.addedAt(it.created) })
        if (newest > settings.current.poolSeenAt) settings.update { it.copy(poolSeenAt = newest) }
    }

    /**
     * The pool in musikbox-server's smart shuffle (genre runs, no artist back too soon, unheard
     * songs mixed in) with its playlist's id; null from other servers, which haven't got one.
     */
    suspend fun smartShuffle(): Pair<List<Song>, String>? {
        val shuffled = try {
            server.poolShuffle()
        } catch (e: ServerApiException) {
            if (e.status == 404 || e.status == 405) return null
            throw e
        }
        val id = shuffled.playlist ?: library.pool.value?.id ?: TracksPool.SERVER_ID
        val byId = library.poolSongs.value.associateBy { it.id }
        return shuffled.songs.mapNotNull { byId[it] }.takeIf { it.isNotEmpty() }?.let { it to id }
    }
}
