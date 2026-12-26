package app.musikbox.data

import app.musikbox.data.local.MusikboxDatabase
import app.musikbox.data.local.PlaylistItem
import app.musikbox.data.local.PlaylistPrefs
import app.musikbox.data.local.PlaylistTrack
import app.musikbox.data.local.SongEntity
import app.musikbox.data.local.TrackRef
import app.musikbox.sync.PrefRecord
import app.musikbox.voice.PlaylistNumbers
import app.musikbox.data.remote.SubsonicClient
import app.musikbox.data.settings.SettingsStore
import app.musikbox.playback.OfflineManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import app.musikbox.data.local.PlaylistEntity
import app.musikbox.data.settings.downloadRules
import app.musikbox.sync.CloudSync
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.shareIn
import kotlinx.coroutines.flow.transform
import kotlinx.coroutines.Dispatchers
import androidx.room.withTransaction

sealed interface SyncState {
    data object Idle : SyncState
    data object Running : SyncState
    data class Failed(val message: String) : SyncState
}

data class SearchResults(
    val playlists: List<PlaylistItem>,
    val songs: List<SongEntity>,
    val fromServer: Boolean,
)

/**
 * Single source of truth for playlists. Every playlist and its full track list is mirrored
 * into Room, so the whole library browses instantly and offline; the server is only asked
 * for playlists whose `changed` stamp moved since the last sync.
 */
class LibraryRepository(
    private val db: MusikboxDatabase,
    private val api: SubsonicClient,
    private val settings: SettingsStore,
    private val offline: OfflineManager,
    private val scope: CoroutineScope,
    private val log: ActivityLog,
) {
    private val playlistDao = db.playlistDao()
    private val trackDao = db.trackDao()
    private val syncMutex = Mutex()

    private val _syncState = MutableStateFlow<SyncState>(SyncState.Idle)
    val syncState: StateFlow<SyncState> = _syncState.asStateFlow()

    private fun poolOf(all: List<PlaylistItem>): PlaylistItem? =
        TracksPool.find(all.filter { it.id != LIKED_PLAYLIST_ID }, { it.id }, { it.playlist.name })

    /** Where [all] is read and shared: not the app's scope, which is the main thread. */
    private val derived = CoroutineScope(scope.coroutineContext + Dispatchers.Default)

    /**
     * Every playlist, liked list included, read once for the whole app: the lists below are
     * cut from it. Each copy of the query re-ran on every library change, and a playlist
     * opened while a sync wrote waited behind all of them.
     */
    private val all: SharedFlow<List<PlaylistItem>> = playlistDao.observeAll().shareIn(derived, SharingStarted.Eagerly, replay = 1)

    /** The tracks pool's playlist; null when the server has none. */
    val pool: Flow<PlaylistItem?> = all.map { poolOf(it) }.distinctUntilChanged()

    /** The pool's songs, in the server's order, without the ones dropped from it ([PoolDrops]). */
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    val poolSongs: Flow<List<SongEntity>> = pool.map { it?.id }.distinctUntilChanged().flatMapLatest { id ->
        if (id == null) flowOf(emptyList())
        else combine(trackDao.observeTracks(id), settings.settings.map { it.poolDropped }.distinctUntilChanged()) { list, dropped ->
            list.map { it.song }.filter { it.id !in dropped }
        }
    }

    /**
     * The pool's songs that are also in a playlist of one's own or liked: kept, as far as
     * sorting the pool goes ([PoolInbox]). Asked of the database for the pool's songs only.
     */
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    val keptIds: Flow<Set<String>> = all.map { list ->
        val pool = poolOf(list)?.id ?: return@map null
        pool to list.filterNot { PoolInbox.keeps(it.id, it.playlist.name, pool) }.map { it.id }
    }.distinctUntilChanged().flatMapLatest { keeping ->
        if (keeping == null) flowOf(emptySet())
        else trackDao.observeAlsoElsewhere(keeping.first, keeping.second).map { it.toHashSet() }
    }.distinctUntilChanged()

    /** These songs, as known here or else asked of the server; ones it no longer has are left out. */
    suspend fun songsById(ids: List<String>): List<SongEntity> = kotlinx.coroutines.coroutineScope {
        val gate = kotlinx.coroutines.sync.Semaphore(6)
        ids.map { id ->
            async {
                trackDao.observeSong(id).first() ?: gate.withPermit { runCatching { api.getSong(id).toEntity() }.getOrNull() }
            }
        }.awaitAll().filterNotNull()
    }

    /** Every server playlist but the liked list and the tracks pool, which have places of their own ([liked], [pool]). */
    val playlists: Flow<List<PlaylistItem>> = all.map(::listed)

    private fun listed(all: List<PlaylistItem>): List<PlaylistItem> {
        val pool = poolOf(all)?.id
        return all.filter { it.id != LIKED_PLAYLIST_ID && it.id != pool }
    }

    /** Which playlists there are (liked list and pool included); changes only when one comes or goes. */
    val playlistIds: Flow<Set<String>> = all.map { list -> list.mapTo(HashSet()) { it.id } }.distinctUntilChanged()

    /** The last 12 played, the pool aside. */
    val recent: Flow<List<PlaylistItem>> = all.map { all ->
        val pool = poolOf(all)?.id
        all.filter { it.lastPlayedAt != null && it.id != pool }.sortedByDescending { it.lastPlayedAt }.take(12)
    }.distinctUntilChanged()
    /** Saved (bookmarked) playlists, the last saved first. */
    val saved: Flow<List<PlaylistItem>> = all.map { all ->
        all.filter { it.isFavorite && it.id != LIKED_PLAYLIST_ID }.sortedByDescending { it.favoritedAt }
    }.distinctUntilChanged()
    /** ⭐ starred songs as a playlist; null until the first sync. */
    val liked: Flow<PlaylistItem?> = all.map { all -> all.firstOrNull { it.id == LIKED_PLAYLIST_ID } }.distinctUntilChanged()

    /**
     * Every playlist's songs, for download progress: one query however many screens show it, read
     * again at most once a second (a sync changes the library many times a second; the last
     * change is always read).
     */
    val trackRefs: Flow<List<TrackRef>> = trackDao.observeTrackRefs()
        .transform { emit(it); kotlinx.coroutines.delay(1_000) }
        .shareIn(derived, SharingStarted.WhileSubscribed(5_000), replay = 1)

    /** Everything kept on the device: chosen playlists plus whatever the download rules cover. */
    val downloadList: Flow<List<PlaylistItem>> =
        combine(all, settings.settings.map { it.downloadRules }.distinctUntilChanged()) { all, rules ->
            all.filter { inDownloadList(it.id, it.offline, it.isFavorite, rules) }
        }

    /** From the shared list: shown at once when the app has read it already. */
    fun playlist(id: String): Flow<PlaylistItem?> = all.map { all -> all.firstOrNull { it.id == id } }.distinctUntilChanged()
    fun tracks(id: String): Flow<List<PlaylistTrack>> = trackDao.observeTracks(id)
    fun song(id: String): Flow<SongEntity?> = trackDao.observeSong(id)
    suspend fun tracksNow(id: String): List<PlaylistTrack> = trackDao.getTracks(id)

    /** Skip if a sync finished within [maxAgeMs] and nothing forces it. */
    fun syncIfStale(maxAgeMs: Long = 5 * 60_000L) {
        if (System.currentTimeMillis() - settings.current.lastSyncAt > maxAgeMs) {
            scope.launch { sync() }
        }
    }

    suspend fun sync(force: Boolean = false): Result<Unit> = syncMutex.withLock {
        if (settings.current.credentials == null) return Result.failure(IllegalStateException("Not signed in"))
        _syncState.value = SyncState.Running
        val result = runCatching {
            val me = settings.current.credentials?.username
            val remote = api.getPlaylists().filterNot { CloudSync.isSyncPlaylist(it, me) }
            val existing = playlistDao.getAll().associateBy { it.id }
            val stale = (existing.keys - remote.map { it.id }.toSet() - LIKED_PLAYLIST_ID).toList()
            if (stale.isNotEmpty()) db.withTransaction {
                playlistDao.delete(stale)
                trackDao.clearTracksFor(stale)
                playlistDao.deletePrefs(stale)
                playlistDao.deleteSizes(stale)
            }
            val entities = remote.map { dto ->
                val old = existing[dto.id]
                val e = dto.toEntity(old?.tracksSyncedChanged, old?.serverPlays)
                // Keep the track-sum duration computed in syncTracks while the playlist is unchanged.
                if (old != null && old.changed == e.changed) e.copy(durationSec = maxOf(e.durationSec, old.durationSec)) else e
            }
            playlistDao.upsert(entities)

            val outdated = entities.filter {
                force || it.tracksSyncedChanged == null || it.tracksSyncedChanged != (it.changed ?: "") || it.serverPlays == null
            }
            val gate = Semaphore(4)
            coroutineScope {
                outdated.map { p -> async { gate.withPermit { syncTracks(p.id) } } }.awaitAll()
            }
            syncLiked().getOrThrow()
            trackDao.pruneOrphanSongs()
            settings.setLastSync(System.currentTimeMillis())
            log.i(
                "Sync OK — ${remote.size} playlists" +
                    (if (outdated.isNotEmpty()) ", refreshed ${outdated.size}" else ", nothing changed") +
                    (if (stale.isNotEmpty()) ", ${stale.size} removed on server" else ""),
            )
        }
        _syncState.value = result.fold(
            onSuccess = { SyncState.Idle },
            onFailure = { SyncState.Failed(it.message ?: "Sync failed") },
        )
        result.onFailure { log.w("Sync failed — ${it.message ?: it.javaClass.simpleName}") }
        if (result.isSuccess) refreshOfflineDownloads()
        result
    }

    /**
     * The pool's songs again, after the server said they changed. Everything, when the pool
     * isn't known yet (it's new, or the first sync hasn't run).
     */
    suspend fun syncPool(): Result<Unit> {
        val id = TracksPool.find(playlistDao.getAll().filter { it.id != LIKED_PLAYLIST_ID }, { it.id }, { it.name })?.id
            ?: return sync()
        return syncMutex.withLock { runCatching { syncTracks(id) } }
            .onSuccess {
                val p = prefs(id)
                if (inDownloadList(id, p.offline, p.isFavorite, settings.current.downloadRules)) reconcileDownloads("new songs in the pool")
            }
            .onFailure { log.w("Pool sync failed — ${it.message ?: it.javaClass.simpleName}") }
    }

    /** Fetches [playlistId]'s songs and stores them in one write, so what shows it is redone once. */
    private suspend fun syncTracks(playlistId: String) {
        val dto = api.getPlaylist(playlistId)
        val songs = dto.entry.filterNot { it.isDir }.map { it.toEntity() }
        // Some servers report a stale or zero playlist duration; the track sum is authoritative.
        val plays = dto.entry.filterNot { it.isDir }.sumOf { it.playCount }
        val entity = dto.toEntity(tracksSyncedChanged = dto.changed ?: "", serverPlays = plays)
        db.withTransaction {
            trackDao.replaceTracks(playlistId, songs)
            playlistDao.upsert(listOf(entity.copy(durationSec = maxOf(entity.durationSec, songs.sumOf { it.durationSec.toLong() }))))
            // The server's counts now include what was played from it here.
            playlistDao.getPrefs(playlistId)?.takeIf { it.localPlays != 0 }?.let { playlistDao.upsertPrefs(it.copy(localPlays = 0)) }
        }
    }

    /** Liked list = the server's ⭐ songs, newest first. Cheap: one request. */
    suspend fun syncLiked(): Result<Unit> = runCatching {
        val starred = api.getStarred2().song.filterNot { it.isDir }
        val songs = starred.sortedByDescending { it.starred ?: "" }.map { it.toEntity() }
        val before = trackDao.getTracks(LIKED_PLAYLIST_ID).map { it.song.id }
        db.withTransaction {
            trackDao.replaceLiked(LIKED_PLAYLIST_ID, songs)
            upsertLikedEntity(songs, serverPlays = starred.sumOf { it.playCount })
            // The server's counts now include what was played from it here.
            playlistDao.getPrefs(LIKED_PLAYLIST_ID)?.takeIf { it.localPlays != 0 }?.let { playlistDao.upsertPrefs(it.copy(localPlays = 0)) }
        }
        if (songs.map { it.id } != before && inDownloadList(LIKED_PLAYLIST_ID, prefs(LIKED_PLAYLIST_ID).offline, false, settings.current.downloadRules)) {
            reconcileDownloads("liked songs changed")
        }
    }

    /** [serverPlays]: the songs' summed server play counts; null keeps the last known total (a local ⭐ toggle). */
    private suspend fun upsertLikedEntity(songs: List<SongEntity>, serverPlays: Long? = null) {
        val plays = serverPlays ?: playlistDao.get(LIKED_PLAYLIST_ID)?.serverPlays
        playlistDao.upsert(
            listOf(
                PlaylistEntity(
                    id = LIKED_PLAYLIST_ID, name = LIKED_PLAYLIST_NAME, comment = null, owner = null, isPublic = false,
                    songCount = songs.size, durationSec = songs.sumOf { it.durationSec.toLong() },
                    coverArt = songs.firstOrNull()?.coverArt, created = null, changed = null, tracksSyncedChanged = "",
                    serverPlays = plays,
                ),
            ),
        )
    }

    private suspend fun downloadListIds(): List<String> {
        val rules = settings.current.downloadRules
        return playlistDao.getAllItems().filter { inDownloadList(it.id, it.offline, it.isFavorite, rules) }.map { it.id }
    }

    private suspend fun downloadListSongs(): List<SongEntity> =
        downloadListIds().takeIf { it.isNotEmpty() }?.let { trackDao.songsInPlaylists(it) }.orEmpty()

    /** Queue songs of the download list that aren't on disk yet and retry failed ones. */
    suspend fun refreshOfflineDownloads() {
        val songs = downloadListSongs()
        if (songs.isNotEmpty()) offline.ensureDownloaded(songs, "download list")
    }

    /**
     * After the list's membership changed (rule switched, playlist saved/unsaved, star toggled):
     * download what's newly needed and delete files nothing needs any more.
     */
    suspend fun reconcileDownloads(reason: String) {
        val needed = downloadListSongs()
        val neededIds = needed.map { it.id }.toSet()
        if (needed.isNotEmpty()) offline.ensureDownloaded(needed, reason)
        val unneeded = offline.downloaded.value - neededIds
        if (unneeded.isNotEmpty()) offline.remove(unneeded, reason)
    }

    suspend fun setDownloadRule(all: Boolean? = null, saved: Boolean? = null, liked: Boolean? = null) {
        all?.let { settings.setAutoDownloadAll(it) }
        saved?.let { settings.setAutoDownloadSaved(it) }
        liked?.let { settings.setAutoDownloadLiked(it) }
        // Settings flow updates asynchronously; wait for it so the rules below are current.
        settings.settings.first { s ->
            (all == null || s.autoDownloadAll == all) && (saved == null || s.autoDownloadSaved == saved) && (liked == null || s.autoDownloadLiked == liked)
        }
        log.i(
            "Download rules: " + listOfNotNull(
                all?.let { "all playlists ${if (it) "on" else "off"}" },
                saved?.let { "saved playlists ${if (it) "on" else "off"}" },
                liked?.let { "liked songs ${if (it) "on" else "off"}" },
            ).joinToString(),
        )
        reconcileDownloads("download rules changed")
    }

    // ---- Download list (one-trigger operations over every playlist kept offline) ----

    suspend fun addToDownloadList(playlistIds: List<String>) {
        val now = System.currentTimeMillis()
        playlistIds.forEach { playlistDao.upsertPrefs(prefs(it).copy(offline = true, offlineChangedAt = now)) }
        val names = playlistIds.mapNotNull { playlistDao.get(it)?.name }
        log.i("Added to download list: ${names.joinToString()}")
        resumeIfPaused()
        offline.ensureDownloaded(trackDao.songsInPlaylists(playlistIds), names.joinToString())
    }

    /** Resume + queue everything missing + retry everything failed. */
    suspend fun downloadAll() {
        resumeIfPaused()
        offline.ensureDownloaded(downloadListSongs(), "download list")
        offline.retryFailed("download all")
    }

    /** Delete every downloaded file and fetch the whole list again. */
    suspend fun redownloadAll() {
        resumeIfPaused()
        offline.redownload(downloadListSongs(), "whole download list")
    }

    suspend fun redownloadPlaylist(playlistId: String) {
        resumeIfPaused()
        val name = playlistDao.get(playlistId)?.name ?: playlistId
        offline.redownload(trackDao.getTracks(playlistId).map { it.song }, name)
    }

    /** Free the space but keep the list; downloads stay paused until "Download all". */
    suspend fun deleteDownloadedFiles() {
        setDownloadsPaused(true)
        offline.removeAll("files deleted, download list kept")
    }

    suspend fun setDownloadsPaused(paused: Boolean) {
        settings.setDownloadsPaused(paused)
        offline.setPaused(paused)
    }

    private suspend fun resumeIfPaused() {
        if (offline.status.value.paused) setDownloadsPaused(false)
    }

    private suspend fun prefs(id: String) = playlistDao.getPrefs(id) ?: PlaylistPrefs(id)

    // ---- Device sync ----

    /** Emits whenever any local-only pref changes (favourite, played, download list). */
    val prefsChanges: Flow<List<PlaylistPrefs>> = playlistDao.observePrefs()

    suspend fun syncRecords(): Map<String, PrefRecord> = playlistDao.allPrefs().associate { p ->
        p.playlistId to PrefRecord(
            favorite = p.isFavorite,
            favoriteAt = maxOf(p.favoriteChangedAt, p.favoritedAt ?: 0),
            lastPlayedAt = p.lastPlayedAt ?: 0,
            offline = p.offline,
            offlineAt = p.offlineChangedAt,
            number = p.number,
            numberAt = p.numberChangedAt,
        )
    }

    /** Give every saved playlist a number and free the unsaved ones' (see [PlaylistNumbers]). */
    suspend fun fixNumbers() = numbersMutex.withLock {
        val known = playlistDao.getAll().map { it.id }.toSet()
        val fixes = PlaylistNumbers.numberFixes(syncRecords(), known, System.currentTimeMillis())
        if (fixes.isNotEmpty()) applyNumbers(fixes)
    }

    /** Saved playlists numbered by plays: the most played is 1. How many numbers changed. */
    suspend fun numberByPlays(): Int = numbersMutex.withLock {
        // Read afresh: the play just counted may not have reached the shared list yet.
        val plays = listed(playlistDao.getAllItems()).associate { it.id to it.plays }
        val changes = PlaylistNumbers.byPlays(syncRecords(), plays, System.currentTimeMillis())
        if (changes.isNotEmpty()) applyNumbers(changes)
        changes.size
    }

    /** "Play [n]" plays [playlistId] from now on; the playlist that had [n] takes its old number. */
    suspend fun renumber(playlistId: String, n: Int) {
        numbersMutex.withLock { applyNumbers(PlaylistNumbers.renumber(syncRecords(), playlistId, n, System.currentTimeMillis())) }
        fixNumbers()
    }

    private suspend fun applyNumbers(records: Map<String, PrefRecord>) {
        val before = playlistDao.allPrefs().associateBy { it.playlistId }
        playlistDao.upsertPrefs(records.map { (id, r) -> (before[id] ?: PlaylistPrefs(id)).copy(number = r.number, numberChangedAt = r.numberAt) })
    }

    private val numbersMutex = Mutex()

    /** The saved playlist voice commands call [n]. */
    suspend fun savedNumbered(n: Int): PlaylistItem? = saved.first().firstOrNull { it.number == n }

    /** Apply records merged from another device (keeping their timestamps), then fix up downloads. */
    suspend fun applySyncedPrefs(changes: Map<String, PrefRecord>) {
        val before = playlistDao.allPrefs().associateBy { it.playlistId }
        playlistDao.upsertPrefs(
            changes.map { (id, r) ->
                val old = before[id] ?: PlaylistPrefs(id)
                old.copy(
                    isFavorite = r.favorite,
                    favoritedAt = if (r.favorite) old.favoritedAt ?: r.favoriteAt else null,
                    favoriteChangedAt = r.favoriteAt,
                    lastPlayedAt = r.lastPlayedAt.takeIf { it > 0 } ?: old.lastPlayedAt,
                    offline = r.offline,
                    offlineChangedAt = r.offlineAt,
                    number = r.number,
                    numberChangedAt = r.numberAt,
                )
            },
        )
        // Saved / download-list changes can change what belongs on disk.
        val membership = changes.any { (id, r) ->
            before[id]?.offline != r.offline || (before[id]?.isFavorite ?: false) != r.favorite
        }
        if (membership) reconcileDownloads("changes from another device")
    }

    /** A song from [playlistId] was played through (a scrobble): it counts towards "Most played". */
    suspend fun countPlay(playlistId: String) {
        if (playlistDao.get(playlistId) == null) return
        val p = prefs(playlistId)
        playlistDao.upsertPrefs(p.copy(localPlays = p.localPlays + 1))
        if (settings.current.numberByPlays) numberByPlays()
    }

    suspend fun markPlayed(playlistId: String) {
        playlistDao.upsertPrefs(prefs(playlistId).copy(lastPlayedAt = System.currentTimeMillis()))
    }

    suspend fun toggleFavorite(playlistId: String) {
        val p = prefs(playlistId)
        val fav = !p.isFavorite
        val now = System.currentTimeMillis()
        playlistDao.upsertPrefs(p.copy(isFavorite = fav, favoritedAt = if (fav) now else null, favoriteChangedAt = now))
        if (settings.current.autoDownloadSaved) reconcileDownloads(if (fav) "playlist saved" else "playlist unsaved")
    }

    suspend fun setOffline(playlistId: String, enabled: Boolean) {
        if (enabled) {
            addToDownloadList(listOf(playlistId))
            return
        }
        playlistDao.upsertPrefs(prefs(playlistId).copy(offline = false, offlineChangedAt = System.currentTimeMillis()))
        val name = playlistDao.get(playlistId)?.name ?: playlistId
        log.i("Removed from download list: $name")
        val songs = trackDao.getTracks(playlistId).map { it.song }
        val stillNeeded = downloadListSongs().map { it.id }.toSet()
        offline.remove(songs.map { it.id }.filter { it !in stillNeeded }, name)
    }

    /** Empty the download list and delete every file. */
    suspend fun removeAllDownloads() {
        playlistDao.clearOffline(System.currentTimeMillis())
        settings.setAutoDownloadAll(false)
        settings.setAutoDownloadSaved(false)
        settings.setAutoDownloadLiked(false)
        settings.setDownloadsPaused(false)
        offline.setPaused(false)
        offline.removeAll("download list cleared")
    }

    /** ⭐ a song: updates the liked list instantly, then the server (reverted if that fails). */
    suspend fun toggleStar(song: SongEntity): Result<Unit> {
        val target = !song.starred
        val likedBefore = trackDao.getTracks(LIKED_PLAYLIST_ID).map { it.song }
        fun likedWith(starred: Boolean) =
            if (starred) listOf(song.copy(starred = true)) + likedBefore.filter { it.id != song.id } else likedBefore.filter { it.id != song.id }
        db.withTransaction {
            trackDao.setStarred(song.id, target)
            likedWith(target).let { trackDao.replaceTracks(LIKED_PLAYLIST_ID, it); upsertLikedEntity(it) }
        }
        return runCatching { if (target) api.star(song.id) else api.unstar(song.id) }
            .onFailure {
                db.withTransaction {
                    trackDao.setStarred(song.id, !target)
                    trackDao.replaceTracks(LIKED_PLAYLIST_ID, likedBefore); upsertLikedEntity(likedBefore)
                }
            }
            .onSuccess {
                if (inDownloadList(LIKED_PLAYLIST_ID, prefs(LIKED_PLAYLIST_ID).offline, false, settings.current.downloadRules)) {
                    reconcileDownloads(if (target) "song liked" else "song unliked")
                }
            }
    }

    suspend fun search(query: String): SearchResults {
        val playlists = playlistDao.search(query)
        return runCatching { api.search(query).map { it.toEntity() } }
            .map { SearchResults(playlists, it, fromServer = true) }
            .getOrElse { SearchResults(playlists, trackDao.searchLocal(query), fromServer = false) }
    }

    // ---- Playlist editing (server first, then re-mirror) ----

    suspend fun createPlaylist(name: String, songIds: List<String>): Result<Unit> = runCatching {
        api.createPlaylist(name, songIds)
    }.onSuccess { sync() }

    suspend fun addToPlaylist(playlistId: String, songIds: List<String>): Result<Unit> = runCatching {
        api.updatePlaylist(playlistId, addSongIds = songIds)
        syncTracks(playlistId)
        val p = prefs(playlistId)
        if (inDownloadList(playlistId, p.offline, p.isFavorite, settings.current.downloadRules)) {
            offline.ensureDownloaded(trackDao.getTracks(playlistId).map { it.song }, "new songs in playlist")
        }
    }

    suspend fun removeFromPlaylist(playlistId: String, position: Int): Result<Unit> = runCatching {
        api.updatePlaylist(playlistId, removeIndexes = listOf(position))
        syncTracks(playlistId)
    }

    suspend fun renamePlaylist(playlistId: String, name: String): Result<Unit> = runCatching {
        api.updatePlaylist(playlistId, name = name)
        syncTracks(playlistId)
    }

    suspend fun deletePlaylist(playlistId: String): Result<Unit> = runCatching {
        setOffline(playlistId, false)
        api.deletePlaylist(playlistId)
        db.withTransaction {
            playlistDao.delete(listOf(playlistId))
            trackDao.clearTracks(playlistId)
            playlistDao.deletePrefs(listOf(playlistId))
            playlistDao.deleteSizes(listOf(playlistId))
        }
    }

    fun coverUrl(coverArt: String?, size: Int = 600) = api.coverArtUrl(coverArt, size)

}
