package app.musikbox.data

import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.temporal.ChronoUnit

/**
 * The tracks pool, the one folder every download goes into, as its playlist: musikbox-server's
 * built-in one (id "pool"), or the one gen_playlists.py makes for Navidrome (named after the
 * folder). Both apps show it in a place of its own, apart from the playlists, newest first, with
 * the songs that came since it was last looked at marked new.
 */
object TracksPool {
    const val NAME = "tracks_pool"

    /** musikbox-server's pool playlist, whatever name it's given in the server's settings. */
    const val SERVER_ID = "pool"

    fun matches(name: String): Boolean = name.trim().replace(' ', '_').equals(NAME, ignoreCase = true)

    fun isPool(id: String, name: String): Boolean = id == SERVER_ID || matches(name)

    /** The pool playlist among [playlists] by name only, or null when there's none. */
    fun <T> find(playlists: Iterable<T>, name: (T) -> String): T? = playlists.firstOrNull { matches(name(it)) }

    /** The pool playlist among [playlists], or null when the server has none. */
    fun <T> find(playlists: Iterable<T>, id: (T) -> String, name: (T) -> String): T? =
        playlists.firstOrNull { id(it) == SERVER_ID } ?: playlists.firstOrNull { matches(name(it)) }

    /** When a song came into the library, from its `created` (ISO 8601), in epoch ms; null when unknown. */
    fun addedAt(created: String?): Long? {
        if (created.isNullOrBlank()) return null
        return runCatching { Instant.parse(created).toEpochMilli() }
            .recoverCatching { OffsetDateTime.parse(created).toInstant().toEpochMilli() }
            .getOrNull()
    }

    /** Whether a song added at [addedAt] is new to someone who last looked at the pool at [seenAt]. */
    fun isNew(addedAt: Long?, seenAt: Long): Boolean = seenAt > 0 && addedAt != null && addedAt > seenAt

    fun newCount(added: Iterable<Long?>, seenAt: Long): Int = added.count { isNew(it, seenAt) }

    /** What "seen" moves to once the pool is looked at: when its newest song came. */
    fun newest(added: Iterable<Long?>): Long = added.filterNotNull().maxOrNull() ?: 0L

    /**
     * "Seen" after a sync: unchanged, except the very first time, when everything already there
     * counts as seen (a first look shouldn't call a whole library new).
     */
    fun seenAfterSync(seenAt: Long, added: Iterable<Long?>): Long = if (seenAt > 0) seenAt else newest(added)

    /** Newest first; songs without a date keep their order, after the dated ones. */
    fun <T> newestFirst(songs: List<T>, addedAt: (T) -> Long?): List<T> =
        songs.withIndex().sortedWith(compareByDescending<IndexedValue<T>> { addedAt(it.value) ?: Long.MIN_VALUE }.thenBy { it.index }).map { it.value }

    /**
     * The notification for songs that just came into the pool: a title and a line naming up to
     * [named] of them as "Artist – Title". Songs are (artist, title) pairs; null when none came.
     */
    fun arrivalNotice(songs: List<Pair<String?, String>>, named: Int = 2): Pair<String, String>? {
        if (songs.isEmpty()) return null
        val title = if (songs.size == 1) "New in the tracks pool" else "${songs.size} new songs in the tracks pool"
        val names = songs.take(named).map { (artist, t) -> if (artist.isNullOrBlank()) t else "$artist – $t" }
        val rest = songs.size - names.size
        val body = when {
            rest > 0 -> names.joinToString(", ") + " and $rest more"
            names.size == 2 -> names.joinToString(" and ")
            else -> names.single()
        }
        return title to body
    }

    enum class Period(val label: String) {
        Today("Today"),
        Yesterday("Yesterday"),
        Week("Earlier this week"),
        Month("This month"),
        Earlier("Earlier"),
    }

    /** Which heading a song added at [addedAt] goes under, as of [now], on this device's calendar. */
    fun period(addedAt: Long?, now: Long, zone: ZoneId = ZoneId.systemDefault()): Period {
        if (addedAt == null) return Period.Earlier
        val day = Instant.ofEpochMilli(addedAt).atZone(zone).toLocalDate()
        val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
        val ago = ChronoUnit.DAYS.between(day, today)
        return when {
            ago <= 0 -> Period.Today
            ago == 1L -> Period.Yesterday
            ago < 7 && day >= today.with(java.time.DayOfWeek.MONDAY) -> Period.Week
            day.month == today.month && day.year == today.year -> Period.Month
            else -> Period.Earlier
        }
    }

    /** The songs under their headings, newest first. */
    fun <T> byPeriod(songs: List<T>, addedAt: (T) -> Long?, now: Long, zone: ZoneId = ZoneId.systemDefault()): List<Pair<Period, List<T>>> =
        newestFirst(songs, addedAt).groupBy { period(addedAt(it), now, zone) }.toList().sortedBy { it.first.ordinal }
}
