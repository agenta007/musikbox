package app.musikbox.data

import kotlinx.serialization.Serializable

/** One listener's listening over a period, as musikbox-server works it out from their plays. */
@Serializable
data class ListeningStats(
    val period: String = "month",
    /** Where the period starts (Unix seconds; 0 for all along). */
    val since: Long = 0,
    /** When the server began keeping a play history; plays before then count only in "all". */
    val historySince: Long? = null,
    val plays: Long = 0,
    val songs: Int = 0,
    val artists: Int = 0,
    val minutes: Long = 0,
    val topSongs: List<TopSong> = emptyList(),
    val topArtists: List<TopArtist> = emptyList(),
    val topGenres: List<TopGenre> = emptyList(),
    val buckets: List<StatsBucket> = emptyList(),
) {
    @Serializable
    data class TopSong(
        val id: String,
        val title: String = "",
        val artist: String = "",
        val album: String = "",
        val coverArt: String? = null,
        val duration: Int = 0,
        val plays: Long = 0,
    )

    @Serializable
    data class TopArtist(val id: String, val name: String = "", val coverArt: String? = null, val plays: Long = 0)

    @Serializable
    data class TopGenre(val name: String = "", val plays: Long = 0)

    /** Plays in a day (over a week or month) or a month (over a year or all along). */
    @Serializable
    data class StatsBucket(val label: String = "", val start: Long = 0, val plays: Long = 0)

    /** The periods asked for, with their names. */
    enum class Period(val key: String, val label: String) {
        Week("week", "Week"),
        Month("month", "Month"),
        Year("year", "Year"),
        All("all", "All time"),
    }

    companion object {
        /** "3 h 20 min", "45 min". */
        fun timeLabel(minutes: Long): String = when {
            minutes < 60 -> "$minutes min"
            minutes % 60 == 0L -> "${minutes / 60} h"
            else -> "${minutes / 60} h ${minutes % 60} min"
        }

        /** "1 play", "12 plays". */
        fun playsLabel(plays: Long): String = if (plays == 1L) "1 play" else "$plays plays"

        /**
         * Labels for a bar chart's buckets that won't crowd: all of them when there are few, else
         * every so many (always the last), blanks between.
         */
        fun sparseLabels(buckets: List<StatsBucket>, most: Int = 8): List<String> {
            if (buckets.size <= most) return buckets.map { it.label }
            val step = (buckets.size + most - 1) / most
            val last = buckets.lastIndex
            return buckets.mapIndexed { i, b -> if ((last - i) % step == 0) b.label else "" }
        }
    }
}
