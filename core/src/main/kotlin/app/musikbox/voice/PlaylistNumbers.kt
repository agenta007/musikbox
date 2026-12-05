package app.musikbox.voice

import app.musikbox.data.LIKED_PLAYLIST_ID
import app.musikbox.sync.PrefRecord

/**
 * Every saved playlist carries a number, so "play 3" knows what to play.
 * Numbers stay put: a playlist keeps its number until it is unsaved or renumbered by hand,
 * and a newly saved playlist takes the lowest free one. They sync with the other prefs, so
 * the phone and the computer agree.
 *
 * Every device runs [numberFixes] after any change to the prefs. The rules are deterministic
 * (whoever had a number first keeps it), so devices that assigned numbers at the same time
 * converge on the same answer after their next sync.
 */
object PlaylistNumbers {
    const val MAX = 99

    /**
     * Records to write so every saved playlist has a unique number and no unsaved one keeps one.
     * [known] = the playlists this device has; only those get a new number (an unknown saved
     * playlist still holds on to its number).
     */
    fun numberFixes(records: Map<String, PrefRecord>, known: Set<String>, now: Long): Map<String, PrefRecord> {
        val out = mutableMapOf<String, PrefRecord>()
        fun saved(id: String, r: PrefRecord) = r.favorite && id != LIKED_PLAYLIST_ID

        // Unsaved playlists give their number back.
        records.forEach { (id, r) -> if (!saved(id, r) && r.number != 0) out[id] = r.copy(number = 0, numberAt = now) }

        // Clashes: the first to hold the number keeps it.
        val holders = records.filter { (id, r) -> saved(id, r) && r.number in 1..MAX }
        val taken = mutableSetOf<Int>()
        holders.entries
            .sortedWith(compareBy({ it.value.numberAt }, { it.key }))
            .forEach { (id, r) -> if (!taken.add(r.number)) out[id] = r.copy(number = 0, numberAt = now) }

        // Newly saved (or bumped) playlists take the lowest free numbers, oldest saved first.
        records.filter { (id, r) -> saved(id, r) && id in known && (out[id] ?: r).number !in 1..MAX }
            .entries.sortedWith(compareBy({ it.value.favoriteAt }, { it.key }))
            .forEach { (id, r) ->
                val n = (1..MAX).firstOrNull { it !in taken } ?: return@forEach
                taken += n
                out[id] = (out[id] ?: r).copy(number = n, numberAt = now)
            }
        return out
    }

    /**
     * Number the saved playlists by how often they were played: the most played is 1, the next 2
     * and so on. Ties keep their current order. Saved playlists this device doesn't have (no
     * entry in [plays]) come after the rest; past [MAX] a playlist has no number. Returns only
     * the records that change.
     */
    fun byPlays(records: Map<String, PrefRecord>, plays: Map<String, Long>, now: Long): Map<String, PrefRecord> {
        val ranked = records.filter { (id, r) -> r.favorite && id != LIKED_PLAYLIST_ID }.entries.sortedWith(
            compareByDescending<Map.Entry<String, PrefRecord>> { plays[it.key] ?: -1L }
                .thenBy { it.value.number.takeIf { n -> n in 1..MAX } ?: Int.MAX_VALUE }
                .thenBy { it.value.favoriteAt }
                .thenBy { it.key },
        )
        val out = mutableMapOf<String, PrefRecord>()
        ranked.forEachIndexed { i, (id, r) ->
            val n = if (i < MAX) i + 1 else 0
            if (r.number != n) out[id] = r.copy(number = n, numberAt = now)
        }
        return out
    }

    /** Give [id] the number [n]; whoever had it gets [id]'s old number (a swap). */
    fun renumber(records: Map<String, PrefRecord>, id: String, n: Int, now: Long): Map<String, PrefRecord> {
        require(n in 1..MAX) { "number out of range: $n" }
        val mine = records[id] ?: PrefRecord()
        if (mine.number == n) return emptyMap()
        val out = mutableMapOf(id to mine.copy(number = n, numberAt = now))
        records.entries.firstOrNull { (other, r) -> other != id && r.favorite && r.number == n }?.let { (other, r) ->
            out[other] = r.copy(number = mine.number, numberAt = now)
        }
        return out
    }
}
