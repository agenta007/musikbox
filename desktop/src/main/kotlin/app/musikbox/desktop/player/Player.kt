package app.musikbox.desktop.player

import app.musikbox.nerds.DeliveryInfo
import kotlinx.serialization.json.JsonElement
import app.musikbox.audio.Crossfade
import app.musikbox.audio.EqSettings
import app.musikbox.audio.mpvAudioFilter
import app.musikbox.data.remote.SubsonicClient
import app.musikbox.desktop.AppPaths
import app.musikbox.desktop.JsonFile
import app.musikbox.desktop.data.Downloads
import app.musikbox.desktop.data.Library
import app.musikbox.desktop.data.SettingsRepo
import app.musikbox.desktop.data.Song
import app.musikbox.desktop.data.StreamCache
import app.musikbox.radio.RadioStation
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import kotlin.math.min

enum class Repeat { Off, All, One }

data class QItem(val uid: Long, val song: Song)

/** The radio list being tuned through, while a station plays instead of the queue. */
data class RadioState(
    val title: String,
    val categoryKey: String,
    val stations: List<RadioStation>,
    val index: Int,
    /** What the station says is on now (ICY title), when it says. */
    val streamTitle: String? = null,
) {
    val station: RadioStation? get() = stations.getOrNull(index)
}

data class PlayerState(
    val current: QItem? = null,
    val isPlaying: Boolean = false,
    val buffering: Boolean = false,
    val durationMs: Long = 0L,
    /** In play order (respects shuffle). */
    val queue: List<QItem> = emptyList(),
    val pos: Int = -1,
    val shuffle: Boolean = false,
    val repeat: Repeat = Repeat.Off,
    val volume: Int = 80,
    val sourcePlaylistId: String? = null,
    val error: String? = null,
    /** Set while a radio station plays; the song queue waits, paused, until a song is played. */
    val radio: RadioState? = null,
) {
    val song get() = current?.song
    val hasNext get() = queue.isNotEmpty() && (pos < queue.lastIndex || repeat == Repeat.All)
    val hasPrevious get() = current != null
}

sealed interface SleepTimer {
    data class At(val endsAtMs: Long) : SleepTimer
    data object EndOfTrack : SleepTimer
}

@Serializable
private data class QueueSnapshot(
    val songs: List<Song>,
    val order: List<Int>,
    val pos: Int,
    val positionMs: Long,
    val shuffle: Boolean,
    val repeat: Repeat,
    val playlistId: String? = null,
)

/**
 * Owns the play queue and drives [Mpv]. All methods must be called on the UI (Main)
 * dispatcher; mpv events are collected there too, so no locking is needed.
 */
class Player(
    /** The mpv playing now; it swaps with [spare] at each crossfade. */
    private var mpv: Mpv,
    private val api: SubsonicClient,
    private val settings: SettingsRepo,
    private val library: Library,
    private val downloads: Downloads,
    private val cache: StreamCache,
    private val scope: CoroutineScope,
    /** The equalizer. mpv gets it as an audio filter, at start and on every change. */
    private val equalizer: StateFlow<EqSettings> = MutableStateFlow(EqSettings()),
) {
    private var items = listOf<QItem>()
    private var order = listOf<Long>()
    private var pos = -1
    private var nextUid = 1L
    private var shuffle = false
    private var repeat = Repeat.Off
    private var sourcePlaylistId: String? = null

    private var loadedUid: Long? = null
    private var paused = true
    private var idle = true
    private var buffering = false
    private var durationMs = 0L
    private var pendingSeekMs: Long? = null
    private var resumePositionMs = 0L
    private var consecutiveErrors = 0
    private var error: String? = null
    private var lastSavedPosition = 0L

    /** The second mpv: plays the next song while the one ending fades out, then they swap roles. */
    private var spare = Mpv("-2")
    private var fade: Job? = null
    /** The mpv still playing the song before, while [fade] turns it down. */
    private var fadingOut: Mpv? = null
    private var incomingStarted = false
    private var prefetchedUid: Long? = null

    private var radio: RadioState? = null
    /** The station's samples for its live waveform. */
    val radioPcm = RadioPcm()

    private val _state = MutableStateFlow(PlayerState(volume = settings.current.volume))
    val state: StateFlow<PlayerState> = _state.asStateFlow()

    private val _position = MutableStateFlow(0L)
    /** Playback position in ms, in 250 ms steps; kept apart from [state]. */
    val position: StateFlow<Long> = _position.asStateFlow()

    private val _sleep = MutableStateFlow<SleepTimer?>(null)
    val sleepTimer: StateFlow<SleepTimer?> = _sleep.asStateFlow()
    private var sleepJob: Job? = null

    private val queueStore = JsonFile(AppPaths.queueFile, QueueSnapshot.serializer())
    private var saveJob: Job? = null

    /** Called whenever the track changes (MPRIS listens). */
    var onTrackChanged: (() -> Unit)? = null

    fun start(): Result<Unit> {
        val r = startMpv()
        if (r.isFailure) error = r.exceptionOrNull()?.message
        watch(mpv)
        watch(spare)
        // An empty filter list turns the equalizer off; mpv applies changes without a gap.
        scope.launch { equalizer.drop(1).collect { applyFilters() } }
        scope.launch {
            settings.state.map { it.crossfadeSeconds > 0 }.distinctUntilChanged().drop(1).collect { on ->
                applyFilters()
                if (on) startSpare() else spare.stop()
            }
        }
        if (crossfadeOn) startSpare()
        restore()
        publish()
        return r
    }

    private fun startMpv() = mpv.start(settings.current.volume, filters(gain = 1.0))

    /** Only the mpv playing now is listened to; the other one is fading out or waiting. */
    private fun watch(m: Mpv) = scope.launch { m.events.collect { e -> if (m === mpv) onEvent(e) } }

    // ---------------------------------------------------------------- crossfade

    private val crossfadeOn get() = settings.current.crossfadeSeconds > 0

    /**
     * mpv's audio filters: with crossfade on, a volume filter first ([gain], turned by
     * af-command during a fade, apart from the volume the user sets), then the equalizer.
     */
    private fun filters(gain: Double): String? = listOfNotNull(
        if (crossfadeOn) "@fade:volume=volume=${gainText(gain)}" else null,
        mpvAudioFilter(equalizer.value),
    ).joinToString(",").ifEmpty { null }

    private fun gainText(g: Double) = String.format(java.util.Locale.ROOT, "%.3f", g)

    private fun applyFilters() {
        cancelFade()
        if (mpv.isRunning) mpv.setProperty("af", filters(1.0) ?: "")
        if (spare.isRunning) spare.setProperty("af", filters(0.0) ?: "")
    }

    /** Starts the second mpv in the background, so it is ready when a song nears its end. */
    private fun startSpare() {
        val m = spare
        if (m.isRunning) return
        scope.launch(Dispatchers.IO) { m.start(settings.current.volume, filters(0.0)) }
    }

    /** On every playhead update: near the end of a song, fade into the next one. */
    private fun maybeCrossfade(posMs: Long) {
        val seconds = settings.current.crossfadeSeconds
        if (seconds <= 0 || fade != null || radio != null || loadedUid == null || paused || buffering || durationMs <= 0) return
        // "Repeat this song" and "stop after this song" mean the song ends as it is.
        if (repeat == Repeat.One || _sleep.value == SleepTimer.EndOfTrack) return
        val nextPos = when {
            pos < order.lastIndex -> pos + 1
            repeat == Repeat.All && order.isNotEmpty() -> 0
            else -> return
        }
        val next = order.getOrNull(nextPos)?.let { uid -> items.firstOrNull { it.uid == uid } } ?: return
        if (next.uid == loadedUid) return
        val length = Crossfade.lengthMs(seconds, durationMs, next.song.durationSec * 1000L) ?: return
        val left = durationMs - posMs
        if (left <= length + PREFETCH_MS) prefetch(next)
        if (left > length || left < 300) return
        if (!spare.isRunning) { startSpare(); return }
        crossfadeTo(nextPos, next, left)
    }

    /** The next song into the stream cache ahead of time, so it starts at once when the fade begins. */
    private fun prefetch(item: QItem) {
        if (prefetchedUid == item.uid) return
        prefetchedUid = item.uid
        val br = settings.current.streamBitrate
        if (downloads.file(item.song.id) != null || cache.file(item.song.id, br) != null) return
        api.streamUrl(item.song.id, br)?.let { cache.fetch(item.song.id, br, it) }
    }

    private fun crossfadeTo(nextPos: Int, next: QItem, leftMs: Long) {
        val outgoing = mpv
        val incoming = spare
        scrobbleLeaving(auto = true)
        incoming.setProperty("af", filters(0.0) ?: "") // starts silent
        incoming.setProperty("volume", settings.current.volume)
        mpv = incoming
        spare = outgoing
        fadingOut = outgoing
        incomingStarted = false
        loadedUid = null
        pos = nextPos
        load(next, play = true, crossfading = true)
        val endsAt = System.currentTimeMillis() + leftMs
        fade = scope.launch {
            // A streamed song can take a moment to start; the old one plays on meanwhile.
            withTimeoutOrNull(3_000) { while (!incomingStarted) delay(20) }
            val from = System.currentTimeMillis()
            val length = (endsAt - from).coerceAtLeast(500)
            while (true) {
                val t = (System.currentTimeMillis() - from).toDouble() / length
                val g = Crossfade.gains(t)
                outgoing.command("af-command", "fade", "volume", gainText(g.outgoing))
                incoming.command("af-command", "fade", "volume", gainText(g.incoming))
                if (t >= 1) break
                delay(40)
            }
            outgoing.command("stop")
            fadingOut = null
            fade = null
        }
    }

    /** Ends a fade at once (pause, skip, seek…): the old song stops, the new one is at full volume. */
    private fun cancelFade() {
        val out = fadingOut ?: return
        fade?.cancel()
        fade = null
        fadingOut = null
        out.command("stop")
        mpv.command("af-command", "fade", "volume", "1")
    }

    // ---------------------------------------------------------------- mpv events

    /**
     * mpv reports time-pos dozens of times a second and every change redraws the UI, so the
     * published playhead moves in 250 ms steps (the visualizer interpolates in between).
     */
    private fun setPlayhead(ms: Long) {
        val shown = _position.value
        if (ms < shown || ms - shown >= 250) _position.value = ms
    }

    private fun onEvent(e: MpvEvent) {
        when (e) {
            is MpvEvent.Property -> when (e.name) {
                "pause" -> paused = e.value.asBool ?: paused
                "idle-active" -> idle = e.value.asBool ?: idle
                "paused-for-cache" -> buffering = e.value.asBool ?: false
                "duration" -> durationMs = ((e.value.asDouble ?: 0.0) * 1000).toLong()
                "volume" -> e.value.asDouble?.let { v ->
                    val vol = v.toInt()
                    if (vol != _state.value.volume) settings.update { it.copy(volume = vol) }
                }
                "time-pos" -> {
                    e.value.asDouble?.let { val ms = (it * 1000).toLong(); setPlayhead(ms); maybeCrossfade(ms); if (queuedUid == null) lineUpNext() }
                    if (radio == null && kotlin.math.abs(_position.value - lastSavedPosition) > 10_000) scheduleSave()
                    return // hot path: don't republish state
                }
                "metadata/by-key/icy-title" -> radio?.let { r ->
                    val title = (e.value as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() && it != r.station?.name }
                    if (title != r.streamTitle) { radio = r.copy(streamTitle = title); onTrackChanged?.invoke() }
                }
            }
            MpvEvent.FileLoaded -> {
                incomingStarted = true
                consecutiveErrors = 0
                pendingSeekMs?.let { mpv.command("seek", it / 1000.0, "absolute") }
                pendingSeekMs = null
            }
            is MpvEvent.EndFile -> when {
                radio != null -> if (e.reason == "eof" || e.reason == "error") onStationLost(e.reason == "eof")
                e.reason == "eof" -> if (!movedOnByItself()) onTrackEnded()
                e.reason == "error" -> onTrackError(e.error)
            }
            MpvEvent.Died -> {
                loadedUid = null
                paused = true
                idle = true
            }
        }
        publish()
    }

    private fun onStationLost(ended: Boolean) {
        radioPcm.stop()
        paused = true
        error = if (ended) "The station stopped broadcasting" else "The station doesn't answer"
    }

    private fun onTrackEnded() {
        scrobbleLeaving(auto = true)
        loadedUid = null
        if (_sleep.value == SleepTimer.EndOfTrack) {
            _sleep.value = null
            advance(play = false)
            return
        }
        if (repeat == Repeat.One) current()?.let { load(it, play = true) } else advance(play = true)
    }

    private fun onTrackError(message: String?) {
        loadedUid = null
        error = "Couldn't play ${current()?.song?.title ?: "track"}" + (message?.let { ": $it" } ?: "")
        if (consecutiveErrors++ < 10 && hasNextIndex()) advance(play = true) else publish()
    }

    // ---------------------------------------------------------------- queue

    private fun current(): QItem? = order.getOrNull(pos)?.let { uid -> items.firstOrNull { it.uid == uid } }
    private fun hasNextIndex() = order.isNotEmpty() && (pos < order.lastIndex || repeat == Repeat.All)

    private fun newItems(songs: List<Song>) = songs.map { QItem(nextUid++, it) }

    private fun advance(play: Boolean) {
        when {
            pos < order.lastIndex -> pos++
            repeat == Repeat.All && order.isNotEmpty() -> pos = 0
            else -> { // end of queue: rest on the last track, stopped
                loadedUid = null
                paused = true
                _position.value = 0
                resumePositionMs = 0
                publish(); scheduleSave()
                return
            }
        }
        current()?.let { load(it, play) }
    }

    private fun load(item: QItem, play: Boolean, startMs: Long = 0L, crossfading: Boolean = false) {
        if (!crossfading) cancelFade()
        leaveRadio()
        if (!mpv.isRunning) {
            startMpv().onFailure { error = it.message; publish(); return }
        }
        val song = item.song
        val (source, from) = sourceOf(song) ?: run { error = "Not signed in"; publish(); return }
        origin = from
        // "replace" empties mpv's playlist, the song lined up after this one too.
        queuedUid = null
        error = null
        loadedUid = item.uid
        durationMs = song.durationSec * 1000L
        _position.value = startMs
        pendingSeekMs = startMs.takeIf { it > 0 }
        resumePositionMs = 0
        mpv.command("loadfile", source, "replace")
        mpv.setProperty("pause", !play)
        paused = !play
        scrobble(song.id, submission = false)
        publish()
        scheduleSave()
        onTrackChanged?.invoke()
    }

    /** Where a song plays from: its download, the stream cache, or the server (and into the cache). */
    private fun sourceOf(song: Song): Pair<String, Origin>? {
        val br = settings.current.streamBitrate
        downloads.file(song.id)?.let { return it.absolutePath to Origin(DeliveryInfo.Origin.Downloaded, 0) }
        cache.file(song.id, br)?.let { return it.absolutePath to Origin(DeliveryInfo.Origin.StreamCache, br) }
        val url = api.streamUrl(song.id, br) ?: return null
        cache.fetch(song.id, br, url)
        return url to Origin(DeliveryInfo.Origin.Server, br)
    }

    // ---------------------------------------------------------------- gapless

    /**
     * The queue item lined up in mpv's own playlist after the playing song. mpv opens it ahead
     * of time and goes straight on when the song ends, so there's no gap between songs.
     */
    private var queuedUid: Long? = null

    /**
     * What mpv should go on to by itself, with its place in the queue. Nothing with crossfade
     * (it has two mpvs of its own), on the radio, or when the song is to repeat or be the last.
     */
    private fun upcoming(): Pair<Int, QItem>? {
        if (crossfadeOn || radio != null || loadedUid == null || loadedUid != current()?.uid) return null
        if (repeat == Repeat.One || _sleep.value == SleepTimer.EndOfTrack) return null
        val nextPos = when {
            pos < order.lastIndex -> pos + 1
            repeat == Repeat.All && order.isNotEmpty() -> 0
            else -> return null
        }
        val next = order.getOrNull(nextPos)?.let { uid -> items.firstOrNull { it.uid == uid } } ?: return null
        return if (next.uid == loadedUid) null else nextPos to next
    }

    /**
     * Keeps mpv's lined-up song in step with the queue. It's lined up in the last
     * [LINE_UP_MS] of a song (not earlier, so skipping doesn't fetch songs that won't play),
     * and changed or taken back whenever the queue, repeat or sleep timer changes after that.
     */
    private fun lineUpNext() {
        val want = upcoming()?.second
        if (want?.uid == queuedUid) return
        if (queuedUid == null && (want == null || durationMs <= 0 || durationMs - _position.value > LINE_UP_MS)) return
        if (!mpv.isRunning) { queuedUid = null; return }
        // Everything but the playing entry goes: a song lined up before, and songs already played.
        mpv.command("playlist-clear")
        queuedUid = null
        val next = want ?: return
        val (source, _) = sourceOf(next.song) ?: return
        mpv.command("loadfile", source, "append")
        queuedUid = next.uid
    }

    /** mpv went on to the song lined up after the one that ended: the queue follows, nothing is loaded. */
    private fun movedOnByItself(): Boolean {
        val lined = queuedUid ?: return false
        queuedUid = null
        val (nextPos, next) = upcoming() ?: return false
        if (next.uid != lined) return false
        scrobbleLeaving(auto = true)
        pos = nextPos
        loadedUid = next.uid
        origin = sourceOf(next.song)?.second
        error = null
        durationMs = next.song.durationSec * 1000L
        _position.value = 0
        pendingSeekMs = null
        resumePositionMs = 0
        scrobble(next.song.id, submission = false)
        scheduleSave()
        onTrackChanged?.invoke()
        return true
    }

    private fun scrobbleLeaving(auto: Boolean) {
        val item = current() ?: return
        if (loadedUid != item.uid) return
        val duration = item.song.durationSec * 1000L
        val threshold = min(duration / 2, 240_000L)
        if (auto || (duration > 0 && _position.value >= threshold)) {
            scrobble(item.song.id, submission = true)
            sourcePlaylistId?.let(library::countPlay)
        }
    }

    private fun scrobble(id: String, submission: Boolean) {
        scope.launch { runCatching { api.scrobble(id, submission) } }
    }

    // ---------------------------------------------------------------- radio

    /** Tune to [stations]' station [index]; the song queue keeps its place for later. */
    fun playRadio(title: String, categoryKey: String, stations: List<RadioStation>, index: Int) {
        if (stations.isEmpty()) return
        if (radio == null) {
            scrobbleLeaving(auto = false)
            if (loadedUid != null) resumePositionMs = _position.value
            loadedUid = null
        }
        radio = RadioState(title, categoryKey, stations, index.coerceIn(stations.indices))
        tuneRadio()
    }

    /** Another station of the list now playing. */
    fun tuneTo(index: Int) {
        val r = radio ?: return
        if (index !in r.stations.indices) return
        if (index == r.index && !paused && error == null) return
        radio = r.copy(index = index, streamTitle = null)
        tuneRadio()
    }

    private fun tuneRadio() {
        val station = radio?.station ?: return
        cancelFade()
        if (!mpv.isRunning) {
            startMpv().onFailure { error = it.message; publish(); return }
        }
        error = null
        durationMs = 0
        pendingSeekMs = null
        _position.value = 0
        mpv.command("loadfile", station.url, "replace")
        mpv.setProperty("pause", false)
        paused = false
        origin = Origin(DeliveryInfo.Origin.Radio, 0)
        radioPcm.start(station.url)
        publish()
        onTrackChanged?.invoke()
    }

    /** Where the playing song or station comes from, for "Data for nerds". */
    data class Origin(val origin: DeliveryInfo.Origin, val transcodeKbps: Int)

    var origin: Origin? = null
        private set

    /** One of mpv's properties as it is now (for "Data for nerds"); null when mpv doesn't say. */
    suspend fun mpvProperty(name: String): JsonElement? = mpv.get(name)

    private fun leaveRadio() {
        if (radio == null) return
        radio = null
        radioPcm.stop()
        _position.value = resumePositionMs
    }

    // ---------------------------------------------------------------- commands

    /** [shuffle] null keeps the current shuffle mode. */
    fun playSongs(songs: List<Song>, startIndex: Int = 0, playlistId: String? = null, shuffle: Boolean? = null) {
        if (songs.isEmpty()) return
        scrobbleLeaving(auto = false)
        shuffle?.let { this.shuffle = it }
        items = newItems(songs)
        val start = if (shuffle == true) items.indices.random() else startIndex.coerceIn(items.indices)
        order = buildOrder(items[start].uid)
        pos = order.indexOf(items[start].uid)
        sourcePlaylistId = playlistId
        consecutiveErrors = 0
        load(items[start], play = true)
        if (playlistId != null) library.markPlayed(playlistId)
    }

    /** Device handoff: take over another device's queue at its position. */
    fun resumeQueue(songs: List<Song>, index: Int, positionMs: Long, playlistId: String?, play: Boolean = true) {
        if (songs.isEmpty()) return
        scrobbleLeaving(auto = false)
        items = newItems(songs)
        val start = index.coerceIn(items.indices)
        order = buildOrder(items[start].uid)
        pos = order.indexOf(items[start].uid)
        sourcePlaylistId = playlistId
        consecutiveErrors = 0
        load(items[start], play = play, startMs = positionMs)
    }

    fun playPlaylist(id: String, shuffle: Boolean? = null, startIndex: Int = 0) =
        playSongs(library.tracksNow(id), startIndex, id, shuffle)

    /** Double-click on a playlist: plays it from the top, or carries on if it is already the one loaded. */
    fun startPlaylist(id: String) {
        if (sourcePlaylistId == id && current() != null) play() else playPlaylist(id)
    }

    private fun buildOrder(firstUid: Long): List<Long> {
        val uids = items.map { it.uid }
        return if (shuffle) listOf(firstUid) + (uids - firstUid).shuffled() else uids
    }

    fun playNext(song: Song) {
        val item = newItems(listOf(song)).first()
        if (order.isEmpty()) { playSongs(listOf(song)); return }
        val cur = current()
        val at = cur?.let { c -> items.indexOfFirst { it.uid == c.uid } + 1 } ?: items.size
        items = items.toMutableList().apply { add(at, item) }
        order = order.toMutableList().apply { add(pos + 1, item.uid) }
        publish(); scheduleSave()
    }

    fun enqueue(song: Song) {
        val item = newItems(listOf(song)).first()
        if (order.isEmpty()) { playSongs(listOf(song)); return }
        items = items + item
        order = order + item.uid
        publish(); scheduleSave()
    }

    fun togglePlay() {
        cancelFade()
        if (radio != null) {
            if (paused && (idle || error != null)) { tuneRadio(); return }
            paused = !paused
            mpv.setProperty("pause", paused)
            // A live stream resumed after a pause would play the past: tune in afresh instead.
            if (!paused) { tuneRadio(); return }
            publish()
            return
        }
        val cur = current() ?: return
        if (loadedUid == null) {
            load(cur, play = true, startMs = resumePositionMs)
        } else {
            paused = !paused
            mpv.setProperty("pause", paused)
            publish()
            if (paused) scheduleSave()
        }
    }

    fun play() { if ((loadedUid == null && radio == null) || paused) togglePlay() }
    fun pause() { if ((loadedUid != null || radio != null) && !paused) togglePlay() }

    fun stop() {
        cancelFade()
        leaveRadio()
        mpv.command("stop")
        loadedUid = null
        paused = true
        _position.value = 0
        publish()
    }

    fun next() {
        radio?.let { tuneTo(it.index + 1); return }
        if (!hasNextIndex()) return
        scrobbleLeaving(auto = false)
        advance(play = true)
    }

    /** The song (or station) before, even well into this one: what "back" means when said. */
    fun previousTrack() {
        radio?.let { tuneTo(it.index - 1); return }
        if (current() == null) return
        if (pos == 0 && repeat != Repeat.All) { seekTo(0); return }
        scrobbleLeaving(auto = false)
        pos = if (pos > 0) pos - 1 else order.lastIndex
        current()?.let { load(it, play = true) }
    }

    fun previous() {
        radio?.let { tuneTo(it.index - 1); return }
        val cur = current() ?: return
        if (_position.value > 3_000 || pos == 0 && repeat != Repeat.All) {
            if (loadedUid == null) load(cur, play = true) else seekTo(0)
            return
        }
        scrobbleLeaving(auto = false)
        pos = if (pos > 0) pos - 1 else order.lastIndex
        current()?.let { load(it, play = true) }
    }

    fun seekTo(ms: Long) {
        if (radio != null) return // live
        val target = ms.coerceAtLeast(0)
        cancelFade()
        if (loadedUid == null) {
            resumePositionMs = target
            _position.value = target
            return
        }
        mpv.command("seek", target / 1000.0, "absolute")
        _position.value = target
        onTrackChanged?.invoke()
    }

    fun seekBy(deltaMs: Long) = seekTo(_position.value + deltaMs)

    fun skipTo(uid: Long) {
        val i = order.indexOf(uid)
        if (i < 0) return
        scrobbleLeaving(auto = false)
        pos = i
        current()?.let { load(it, play = true) }
    }

    fun remove(uid: Long) {
        val cur = current()
        if (cur?.uid == uid) {
            val wasPlaying = !paused && loadedUid != null
            items = items.filterNot { it.uid == uid }
            order = order.filterNot { it == uid }
            if (order.isEmpty()) { clear(); return }
            pos = pos.coerceAtMost(order.lastIndex)
            current()?.let { load(it, play = wasPlaying) }
        } else {
            items = items.filterNot { it.uid == uid }
            order = order.filterNot { it == uid }
            pos = cur?.let { order.indexOf(it.uid) } ?: -1
            publish(); scheduleSave()
        }
    }

    fun clear() {
        cancelFade()
        leaveRadio()
        mpv.command("stop")
        items = emptyList(); order = emptyList(); pos = -1
        loadedUid = null; paused = true; sourcePlaylistId = null
        _position.value = 0
        publish()
        scope.launch { queueStore.save(null) }
        onTrackChanged?.invoke()
    }

    fun setShuffle(on: Boolean) {
        if (on == shuffle) return
        shuffle = on
        val cur = current()
        if (cur != null) {
            order = buildOrder(cur.uid)
            pos = order.indexOf(cur.uid)
        }
        publish(); scheduleSave()
    }

    fun toggleShuffle() = setShuffle(!shuffle)

    fun setRepeat(r: Repeat) { repeat = r; publish(); scheduleSave() }

    fun cycleRepeat() = setRepeat(
        when (repeat) {
            Repeat.Off -> Repeat.All
            Repeat.All -> Repeat.One
            Repeat.One -> Repeat.Off
        },
    )

    fun setVolume(v: Int) {
        val vol = v.coerceIn(0, 100)
        mpv.setProperty("volume", vol)
        fadingOut?.setProperty("volume", vol)
        settings.update { it.copy(volume = vol) }
        publish()
    }

    fun dismissError() { error = null; publish() }

    // ---------------------------------------------------------------- sleep timer

    fun setSleepTimer(minutes: Int) {
        sleepJob?.cancel()
        _sleep.value = SleepTimer.At(System.currentTimeMillis() + minutes * 60_000L)
        sleepJob = scope.launch {
            delay(minutes * 60_000L)
            pause()
            _sleep.value = null
        }
    }

    fun sleepAtEndOfTrack() { sleepJob?.cancel(); _sleep.value = SleepTimer.EndOfTrack; lineUpNext() }
    fun cancelSleepTimer() { sleepJob?.cancel(); _sleep.value = null; lineUpNext() }

    // ---------------------------------------------------------------- state + persistence

    private fun publish() {
        lineUpNext()
        val byUid = items.associateBy { it.uid }
        _state.value = PlayerState(
            current = current(),
            isPlaying = (loadedUid != null || radio != null) && !paused && !idle,
            buffering = (loadedUid != null || radio != null) && buffering,
            durationMs = if (radio != null) 0L else durationMs.takeIf { it > 0 } ?: ((current()?.song?.durationSec ?: 0) * 1000L),
            queue = order.mapNotNull { byUid[it] },
            pos = pos,
            shuffle = shuffle,
            repeat = repeat,
            volume = settings.current.volume,
            sourcePlaylistId = sourcePlaylistId,
            error = error,
            radio = radio,
        )
    }

    private fun scheduleSave() {
        saveJob?.cancel()
        saveJob = scope.launch {
            delay(1_000)
            lastSavedPosition = _position.value
            val index = items.withIndex().associate { (i, it) -> it.uid to i }
            queueStore.save(
                if (items.isEmpty()) null else QueueSnapshot(
                    songs = items.map { it.song },
                    order = order.mapNotNull { index[it] },
                    pos = pos,
                    positionMs = if (radio != null) resumePositionMs else _position.value,
                    shuffle = shuffle,
                    repeat = repeat,
                    playlistId = sourcePlaylistId,
                ),
            )
        }
    }

    /** Last session's queue comes back paused at the same spot. */
    private fun restore() {
        val snap = queueStore.load() ?: return
        if (snap.songs.isEmpty()) return
        items = newItems(snap.songs)
        order = snap.order.mapNotNull { items.getOrNull(it)?.uid }.ifEmpty { items.map { it.uid } }
        pos = snap.pos.coerceIn(0, order.lastIndex)
        shuffle = snap.shuffle
        repeat = snap.repeat
        sourcePlaylistId = snap.playlistId
        resumePositionMs = snap.positionMs
        _position.value = snap.positionMs
    }

    fun shutdown() {
        saveJob?.cancel()
        val index = items.withIndex().associate { (i, it) -> it.uid to i }
        queueStore.saveBlocking(
            if (items.isEmpty()) null else QueueSnapshot(
                items.map { it.song }, order.mapNotNull { index[it] }, pos,
                if (radio != null) resumePositionMs else _position.value, shuffle, repeat, sourcePlaylistId,
            ),
        )
        radioPcm.stop()
        fade?.cancel()
        mpv.stop()
        spare.stop()
    }

    private companion object {
        /** How long before a fade the next song starts downloading into the stream cache. */
        const val PREFETCH_MS = 20_000L
        /** How long before a song ends the next one is lined up in mpv (see lineUpNext). */
        const val LINE_UP_MS = 30_000L
    }
}
