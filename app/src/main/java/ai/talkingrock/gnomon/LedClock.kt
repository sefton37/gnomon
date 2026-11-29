package ai.talkingrock.gnomon

/** The home clock text: 24 hour, zero padded, with a colon. */
object LedClock {
    fun format(hour: Int, minute: Int): String = "%02d:%02d".format(hour, minute)
}

private val NUMBER_WORDS = listOf(
    "nothing", "one", "two", "three", "four", "five", "six", "seven", "eight", "nine", "ten",
    "eleven", "twelve", "thirteen", "fourteen", "fifteen", "sixteen", "seventeen", "eighteen", "nineteen", "twenty",
)

private fun words(n: Int): String = NUMBER_WORDS.getOrNull(n) ?: n.toString()

/**
 * The one calm line on the home screen. A fixed template, no model. Without notification access it says plainly that
 * Gnomon cannot see notifications yet; it never claims that nothing needs you when it cannot know. With access and an
 * empty list it gives a definite, timed answer ("Nothing needs you as of 8:31."). Otherwise: how many things need you
 * and how many are held back from the list.
 */
fun gnomonLine(hour: Int, minute: Int, needsYou: Int, heldBack: Int, hasAccess: Boolean): String {
    val greeting = when (hour) {
        in 5..11 -> "Good morning"
        in 12..17 -> "Good afternoon"
        else -> "Good evening"
    }
    if (!hasAccess) return "$greeting. Gnomon can't see your notifications yet. It needs notification access."
    val need = when (needsYou) {
        0 -> "Nothing needs you as of %d:%02d".format(hour, minute)
        1 -> "One thing needs you"
        else -> "${words(needsYou).replaceFirstChar { it.uppercase() }} things need you"
    }
    val tail = if (heldBack > 0) "; ${words(heldBack)} held back" else ""
    return "$greeting. $need$tail."
}
