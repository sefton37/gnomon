package ai.talkingrock.gnomon

import java.util.Locale

/** The 24 hour, Latin-digit form of the clock text: zero padded, with a colon. Machine-facing; the drawn clock goes through TimeText. */
object LedClock {
    fun format(hour: Int, minute: Int): String = "%02d:%02d".format(Locale.ROOT, hour, minute)
}

/** The greeting for the hour: 05:00 to 11:59, 12:00 to 17:59, otherwise evening. */
fun greeting(s: Strings, hour: Int): String = s.text(
    when (hour) {
        in 5..11 -> R.string.greeting_morning
        in 12..17 -> R.string.greeting_afternoon
        else -> R.string.greeting_evening
    },
)

/**
 * The one calm line on the home screen. A fixed template, no model, every word from [Strings]. Without notification
 * access it says plainly that Gnomon cannot see notifications yet; it never claims that nothing needs you when it
 * cannot know. With access and an empty list it gives a definite, timed answer ("Nothing needs you as of 8:31."), the
 * time in the phone's 12 or 24 hour setting and the locale's digits. Otherwise: how many things need you and how many
 * are held back from the list, each count from a plural resource.
 */
fun gnomonLine(
    s: Strings,
    hour: Int,
    minute: Int,
    needsYou: Int,
    heldBack: Int,
    hasAccess: Boolean,
    is24Hour: Boolean,
    locale: Locale,
): String {
    val hello = greeting(s, hour)
    if (!hasAccess) return s.text(R.string.line_no_access, hello)
    if (needsYou == 0) {
        val time = TimeText.lineTime(hour, minute, is24Hour, locale)
        return if (heldBack > 0) {
            s.count(R.plurals.line_all_clear_held, heldBack, hello, time, heldBack)
        } else {
            s.text(R.string.line_all_clear, hello, time)
        }
    }
    return if (heldBack > 0) {
        s.count(R.plurals.line_needs_you_held, needsYou, hello, needsYou, heldBack)
    } else {
        s.count(R.plurals.line_needs_you, needsYou, hello, needsYou)
    }
}
