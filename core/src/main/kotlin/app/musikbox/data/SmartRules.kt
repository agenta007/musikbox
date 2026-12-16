package app.musikbox.data

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * A smart playlist's rules, as musikbox-server keeps them: every rule given must hold. The
 * server works the songs out each time the playlist is asked for, so it fills itself in.
 */
@Serializable
data class SmartRules(
    /** Came into the library within this many days. */
    val addedWithinDays: Int? = null,
    /** Any of these genres; empty: any genre. */
    val genres: List<String> = emptyList(),
    /** By any of these artists; empty: anyone. */
    val artists: List<String> = emptyList(),
    val played: Played = Played.Any,
    /** Not played for at least this many days (never played counts). */
    val unplayedForDays: Int? = null,
    val starredOnly: Boolean = false,
    /** At least this many stars; 0: any. */
    val minRating: Int = 0,
    val poolOnly: Boolean = false,
    val order: Order = Order.Newest,
    val limit: Int = 100,
) {
    @Serializable
    enum class Played(val label: String) {
        @SerialName("any") Any("Played or not"),
        @SerialName("never") Never("Never played"),
        @SerialName("played") Played("Played before"),
    }

    @Serializable
    enum class Order(val label: String) {
        @SerialName("newest") Newest("Newest first"),
        @SerialName("mostPlayed") MostPlayed("Most played first"),
        @SerialName("longestUnplayed") LongestUnplayed("Longest unheard first"),
        @SerialName("title") Title("By title"),
        @SerialName("artist") Artist("By artist"),
        @SerialName("dailyShuffle") DailyShuffle("Shuffled, new each day"),
    }

    companion object {
        const val PREFIX = "smart-"
        const val MAX_SONGS = 5000

        fun isSmart(playlistId: String?): Boolean = playlistId?.trim()?.startsWith(PREFIX) == true

        /** The editor's choices for "added within" and "not played for", in days (null: any time). */
        val DAY_CHOICES: List<Int?> = listOf(null, 1, 7, 30, 90, 180, 365)
        val LIMIT_CHOICES: List<Int> = listOf(25, 50, 100, 250, 500, 1000)

        fun daysLabel(days: Int?): String = when (days) {
            null -> "Any time"
            1 -> "A day"
            7 -> "A week"
            30 -> "A month"
            90 -> "3 months"
            180 -> "6 months"
            365 -> "A year"
            else -> "$days days"
        }

        /** Ready-made rules to start from. */
        val PRESETS: List<Pair<String, SmartRules>> = listOf(
            "Added this month" to SmartRules(addedWithinDays = 30),
            "Never played" to SmartRules(played = Played.Never, order = Order.DailyShuffle),
            "Most played" to SmartRules(played = Played.Played, order = Order.MostPlayed, limit = 50),
            "Forgotten favourites" to SmartRules(starredOnly = true, unplayedForDays = 90, order = Order.LongestUnplayed, limit = 50),
            "Today's pool mix" to SmartRules(poolOnly = true, order = Order.DailyShuffle, limit = 50),
        )
    }
}
