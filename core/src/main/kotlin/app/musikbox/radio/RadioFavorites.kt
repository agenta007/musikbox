package app.musikbox.radio

import app.musikbox.sync.PrefRecord
import app.musikbox.voice.PlaylistNumbers

/**
 * Favourite radio stations, by station id: whether it's a favourite and since when, and its
 * number for "radio 3" — the same record a saved playlist has, so they sync and number the
 * same way (last writer wins per field; the first to hold a number keeps it).
 */
object RadioFavorites {
    /** The favourites in the order they were added. */
    fun list(records: Map<String, PrefRecord>): List<String> =
        records.filterValues { it.favorite }.entries.sortedWith(compareBy({ it.value.favoriteAt }, { it.key })).map { it.key }

    /** Records for the plain list older versions kept, in its order. */
    fun fromList(ids: List<String>): Map<String, PrefRecord> =
        ids.withIndex().associate { (i, id) -> id to PrefRecord(favorite = true, favoriteAt = i + 1L) }

    /** [id] made a favourite, or no longer one, then renumbered. */
    fun toggled(records: Map<String, PrefRecord>, id: String, now: Long): Map<String, PrefRecord> {
        val old = records[id] ?: PrefRecord()
        return fixed(records + (id to old.copy(favorite = !old.favorite, favoriteAt = now)), now)
    }

    /** Every favourite with a unique number, and none for the others. */
    fun fixed(records: Map<String, PrefRecord>, now: Long): Map<String, PrefRecord> =
        records + PlaylistNumbers.numberFixes(records, records.keys, now)

    /** Give [id] the number [n]; the station that had it takes [id]'s old one. */
    fun renumbered(records: Map<String, PrefRecord>, id: String, n: Int, now: Long): Map<String, PrefRecord> =
        fixed(records + PlaylistNumbers.renumber(records, id, n, now), now)

    fun number(records: Map<String, PrefRecord>, id: String): Int? = records[id]?.takeIf { it.favorite && it.number > 0 }?.number

    fun numbered(records: Map<String, PrefRecord>, n: Int): String? = records.entries.firstOrNull { it.value.favorite && it.value.number == n }?.key

    fun highest(records: Map<String, PrefRecord>): Int = records.values.filter { it.favorite }.maxOfOrNull { it.number } ?: 0
}
