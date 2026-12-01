package app.musikbox.sync

import app.musikbox.data.remote.PlaylistDto
import app.musikbox.data.remote.SubsonicClient
import app.musikbox.sync.SyncCrypto.hexToBytes
import app.musikbox.sync.SyncCrypto.toHex
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.IOException
import java.security.SecureRandom

/** Name of the private playlist where older versions kept the account's musikbox state. Hidden in the apps. */
const val SYNC_PLAYLIST_NAME = ".musikbox"

/** A setting synced as one last-writer-wins value: here, the genres picked for the daily mixes. */
interface SyncedMixGenres {
    val mixGenres: List<String>
    val mixGenresAt: Long
    fun adoptMixGenres(genres: List<String>, at: Long)
}

/** The JSON stored in the `.musikbox` playlist's comment. */
@Serializable
data class CloudDoc(
    val v: Int = 1,
    /** Account-wide key for device-to-device requests (hex). */
    val key: String? = null,
    val prefs: Map<String, PrefRecord> = emptyMap(),
    /** The genres picked for the daily mixes, and when they were picked (last writer wins). */
    val mixGenres: List<String> = emptyList(),
    val mixGenresAt: Long = 0,
    /** Favourite radio stations by station id, with their numbers for "radio 3" (see RadioFavorites). */
    val radio: Map<String, PrefRecord> = emptyMap(),
    val updatedAt: Long = 0,
    val updatedBy: String? = null,
)

data class CloudStatus(
    val lastSyncAt: Long = 0,
    val syncing: Boolean = false,
    val error: String? = null,
    /** No scout address set: server sync can't run. */
    val needsScout: Boolean = false,
)

/**
 * Syncs saved playlists (and their numbers), recently played, the daily-mix genres and
 * (optionally) the download list through scout on the user's server, so devices stay in step
 * anywhere, any time — no LAN, no pairing.
 *
 * Scout keeps one JSON document per Navidrome user ([SyncDocStore]). Each pass is: read the
 * doc → merge it into local (per-field last-writer-wins) → merge local into the doc → save it
 * only if it changed, based on the version read. When another device saved in between, scout
 * refuses, and the pass merges the newer doc and tries again, so nothing is lost.
 *
 * Older versions kept the doc in the comment of a private playlist named [SYNC_PLAYLIST_NAME].
 * The first pass that finds scout empty reads it once, so nothing is lost moving over; the
 * playlist is never written again.
 */
class CloudSync(
    private val api: SubsonicClient,
    private val host: SyncHost,
    private val scope: CoroutineScope,
    /** Username of the signed-in account. */
    private val username: () -> String?,
    private val onKeyChanged: () -> Unit = {},
    private val mixGenres: SyncedMixGenres? = null,
    /** Scout's store for this account; null while no scout address is set. */
    private val store: () -> SyncDocStore?,
    /** The old `.musikbox` playlists' comments, read once when moving to scout. */
    private val legacyDocs: suspend (String) -> List<String> = { me ->
        api.getPlaylists().filter { isSyncPlaylist(it, me) }.sortedBy { it.created ?: "" }.mapNotNull { it.comment }
    },
) {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = false; explicitNulls = false }
    private val mutex = Mutex()
    private val _status = MutableStateFlow(CloudStatus())
    val status: StateFlow<CloudStatus> = _status.asStateFlow()
    private var loop: Job? = null
    private var pending: Job? = null

    fun start(intervalMs: Long = 2 * 60_000L) {
        if (loop?.isActive == true) return
        loop = scope.launch(Dispatchers.IO) {
            while (isActive) {
                syncNow()
                delay(intervalMs)
            }
        }
    }

    fun stop() { loop?.cancel(); pending?.cancel() }

    /** Debounced: call after a local change. */
    fun requestSync(delayMs: Long = 2_500) {
        pending?.cancel()
        pending = scope.launch(Dispatchers.IO) { delay(delayMs); syncNow() }
    }

    suspend fun syncNow(): Result<Unit> = mutex.withLock {
        val me = username() ?: return Result.failure(IllegalStateException("not signed in"))
        val store = store()
        if (store == null) {
            _status.value = CloudStatus(lastSyncAt = _status.value.lastSyncAt, needsScout = true)
            return Result.failure(IllegalStateException("Set the scout address to sync through your server"))
        }
        _status.value = _status.value.copy(syncing = true, needsScout = false)
        val result = runCatching {
            var stored = store.read()
            var saved = false
            for (attempt in 1..MAX_ATTEMPTS) {
                if (pass(me, store, stored)) { saved = true; break }
                // Another device saved first: wait a moment (randomly, so racing devices spread out), take theirs in, go again.
                delay(kotlin.random.Random.nextLong(20, 120L * attempt))
                stored = store.read()
            }
            if (!saved) throw IOException("Other devices kept saving at the same time; trying again later")
        }
        _status.value = CloudStatus(
            lastSyncAt = if (result.isSuccess) System.currentTimeMillis() else _status.value.lastSyncAt,
            syncing = false,
            error = result.exceptionOrNull()?.let { it.message ?: it.javaClass.simpleName },
        )
        result.onFailure { host.log("Server sync failed: ${it.message ?: it.javaClass.simpleName}") }
        result
    }

    /** One read-merge-write. False when scout refused the save because another device saved first. */
    private suspend fun pass(me: String, store: SyncDocStore, stored: StoredDoc): Boolean {
        val onServer = stored.text?.let { parse(it) }
        var doc = onServer ?: CloudDoc()
        if (stored.version == 0L) {
            // Nothing on scout yet: carry over what the old `.musikbox` playlist held. If that can't be
            // read, nothing is saved over it now; the next pass tries again.
            val legacy = legacyDocs(me).mapNotNull { parse(it) }
            legacy.forEach { doc = mergeDocs(doc, it) }
            if (legacy.isNotEmpty()) host.log("Sync moved to scout: carried over the $SYNC_PLAYLIST_NAME playlist's saved playlists and plays")
        }

        // Key: the stored one wins; otherwise publish ours (e.g. one derived at sign-in) or a new one.
        val local = host.syncKey()
        val key = doc.key ?: local?.toHex() ?: newKey()
        if (doc.key == null) doc = doc.copy(key = key)
        if (local == null || local.toHex() != key) {
            host.adoptSyncKey(key.hexToBytes())
            host.log("Device-sync key taken from scout")
            onKeyChanged()
        }

        // Pull.
        val share = host.shareDownloadList()
        val localPrefs = host.localPrefs()
        val changes = mergeChanges(localPrefs, doc.prefs, includeOffline = share)
        if (changes.isNotEmpty()) {
            host.applyPrefs(changes)
            host.log("Server sync: ${changes.size} playlist change${if (changes.size == 1) "" else "s"} received")
        }
        // Push: merge our (outgoing) view into the doc; unshared download-list fields stay as others left them.
        val merged = mergeInto(doc.prefs, outgoing(localPrefs + changes, share))
        // Favourite radio stations: the same, without a download list.
        val localRadio = host.localRadio()
        val radioChanges = mergeChanges(localRadio, doc.radio, includeOffline = false)
        if (radioChanges.isNotEmpty()) {
            host.applyRadio(radioChanges)
            host.log("Server sync: ${radioChanges.size} radio favourite change${if (radioChanges.size == 1) "" else "s"} received")
        }
        var next = doc.copy(prefs = merged, radio = mergeInto(doc.radio, localRadio + radioChanges))
        mixGenres?.let { genres ->
            when {
                doc.mixGenresAt > genres.mixGenresAt -> genres.adoptMixGenres(doc.mixGenres, doc.mixGenresAt)
                doc.mixGenresAt < genres.mixGenresAt -> next = next.copy(mixGenres = genres.mixGenres, mixGenresAt = genres.mixGenresAt)
            }
        }
        // Save only when the content (ignoring who/when) differs from what scout holds.
        if (onServer != null && next.copy(updatedAt = 0, updatedBy = null) == onServer.copy(updatedAt = 0, updatedBy = null)) return true
        val text = json.encodeToString(CloudDoc.serializer(), next.copy(updatedAt = System.currentTimeMillis(), updatedBy = host.deviceName))
        return store.write(text, stored.version) != null
    }

    private fun parse(text: String): CloudDoc? = runCatching { json.decodeFromString(CloudDoc.serializer(), text) }.getOrNull()

    private fun newKey(): String = ByteArray(32).also { SecureRandom().nextBytes(it) }.toHex()

    companion object {
        private const val MAX_ATTEMPTS = 8

        /** The old home of the sync doc; still hidden from the playlist lists. */
        fun isSyncPlaylist(p: PlaylistDto, me: String?): Boolean =
            p.name == SYNC_PLAYLIST_NAME && (me == null || p.owner == null || p.owner.equals(me, ignoreCase = true))

        /** Every field takes its newest value; the doc never loses download-list data it can't see. */
        fun mergeInto(doc: Map<String, PrefRecord>, incoming: Map<String, PrefRecord>): Map<String, PrefRecord> =
            doc + incoming.mapValues { (id, r) -> mergeRecord(doc[id], r, includeOffline = true) }

        fun mergeDocs(a: CloudDoc, b: CloudDoc): CloudDoc = a.copy(
            key = a.key ?: b.key,
            prefs = mergeInto(a.prefs, b.prefs),
            radio = mergeInto(a.radio, b.radio),
            mixGenres = if (b.mixGenresAt > a.mixGenresAt) b.mixGenres else a.mixGenres,
            mixGenresAt = maxOf(a.mixGenresAt, b.mixGenresAt),
        )
    }
}
