package ai.talkingrock.gnomon.reach

/**
 * What the mirror says about a day of reach: counts and durations, as a plain sentence. It reports what happened and never
 * what it thinks of it: no judgement, no goal, no streak, no comparison, and no exclamation.
 */
object ReachCopy {
    fun line(label: String, visits: Int, foregroundMs: Long): String =
        "$label: $visits ${if (visits == 1) "visit" else "visits"}, ${duration(foregroundMs)} on screen."

    fun empty(): String = "Nothing was counted for this day."

    internal fun duration(ms: Long): String {
        val totalSec = (ms / 1000).coerceAtLeast(0)
        val min = totalSec / 60
        return when {
            totalSec < 60 -> "$totalSec s"
            min < 60 -> "$min min"
            else -> "${min / 60} h ${min % 60} min"
        }
    }
}
