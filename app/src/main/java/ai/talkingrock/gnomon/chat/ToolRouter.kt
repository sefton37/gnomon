package ai.talkingrock.gnomon.chat

import ai.talkingrock.gnomon.R
import ai.talkingrock.gnomon.Strings
import ai.talkingrock.gnomon.TimeText
import java.time.LocalDateTime
import java.util.Locale

/**
 * The only live facts chat may state. Plain values: the clock, the phone's 12 or 24 hour setting, the language and the
 * number the home screen shows for held-back notifications. No notification, title or text can be put in here.
 */
data class ToolFacts(
    val now: LocalDateTime,
    val is24Hour: Boolean,
    val locale: Locale,
    val heldBackCount: Int,
    val hasAccess: Boolean,
)

private val timeAsk = Regex("""\b(what('s| is| was)? the time|what time is it|current time|time (is it )?(now|right now))\b""", RegexOption.IGNORE_CASE)
private val dateAsk = Regex("""\b(what('s| is)? (the )?(date|day)( is it| today)?|today'?s date|what day is (it|today))\b""", RegexOption.IGNORE_CASE)
private val heldAsk = Regex("""\bheld back\b|\bhow many (notifications|things|messages)\b""", RegexOption.IGNORE_CASE)
private val calendarAsk = Regex("""\bcalendar\b|\bagenda\b|\bwhat('s| is) on (today|tomorrow)\b""", RegexOption.IGNORE_CASE)

/**
 * The tool answer for [question], or null when it is not a tool question and the model should answer. Time, date and the
 * held-back count are quoted from [facts]; the calendar cannot be read, and the answer says so. English wording for now;
 * each language adds its own patterns with its translation.
 */
fun routeTool(s: Strings, question: String, facts: ToolFacts): String? = when {
    calendarAsk.containsMatchIn(question) -> s.text(R.string.tool_calendar_cannot_see)
    heldAsk.containsMatchIn(question) ->
        if (facts.hasAccess) s.count(R.plurals.tool_held_back, facts.heldBackCount, facts.heldBackCount)
        else s.text(R.string.tool_held_back_no_access)
    timeAsk.containsMatchIn(question) ->
        s.text(R.string.tool_time, TimeText.lineTime(facts.now.hour, facts.now.minute, facts.is24Hour, facts.locale))
    dateAsk.containsMatchIn(question) -> s.text(R.string.tool_date, TimeText.dateLine(facts.now.toLocalDate(), facts.locale))
    else -> null
}
