package ai.talkingrock.gnomon

import java.text.DecimalFormatSymbols
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.chrono.IsoChronology
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeFormatterBuilder
import java.time.format.FormatStyle
import java.util.Date
import java.util.Locale

/**
 * Times and dates as people read them: the phone's 12 or 24 hour setting, the locale's digits and separators and the
 * locale's date order. One formatter feeds the drawn clock, the spoken time and the time inside the calm line, so they
 * never disagree. Anything machine-facing elsewhere is formatted with Locale.ROOT, never through here.
 */
object TimeText {
    /**
     * What the home clock shows. [digits] is drawn in the pixel font and only ever holds characters the font has;
     * [period] is the small day-period mark in 12 hour mode (null in 24 hour mode); [spoken] is the natural time for
     * a screen reader.
     */
    class Clock(val digits: String, val period: String?, val spoken: String)

    // The zero digits of the three native digit systems the pixel font draws: Arabic-Indic, extended Arabic-Indic
    // (Persian, Urdu) and Devanagari. Any other numbering system is drawn with Latin digits.
    private val drawnZeros = charArrayOf('٠', '۰', '०')

    /** The zero digit to draw for [locale]: its own when the font has that system, else a Latin zero. */
    fun drawableZero(locale: Locale): Char {
        val zero = DecimalFormatSymbols.getInstance(locale).zeroDigit
        return if (zero in drawnZeros) zero else '0'
    }

    fun clock(hour: Int, minute: Int, is24Hour: Boolean, locale: Locale): Clock {
        val ascii = if (is24Hour) {
            "%02d:%02d".format(Locale.ROOT, hour, minute)
        } else {
            "%d:%02d".format(Locale.ROOT, hour12(hour), minute)
        }
        val period = if (is24Hour) null else period(hour, locale)
        return Clock(withDigits(ascii, drawableZero(locale)), period, lineTime(hour, minute, is24Hour, locale))
    }

    /**
     * The time as one sentence part: "8:31" or "20:31" in 24 hour mode, "8:31 AM" in 12 hour mode, with the locale's
     * separator (Indonesian writes 8.31) and digits, and the day period where the locale puts it.
     */
    fun lineTime(hour: Int, minute: Int, is24Hour: Boolean, locale: Locale): String {
        val pattern = shortTimePattern(locale)
        val sep = Regex("[hHkK]+([^a-zA-Z']+)m").find(pattern)?.groupValues?.get(1)?.trim()?.firstOrNull() ?: ':'
        val shownHour = if (is24Hour) hour else hour12(hour)
        val time = "%d%c%02d".format(Locale.ROOT, shownHour, sep, minute)
        val text = if (is24Hour) {
            time
        } else {
            val mark = period(hour, locale)
            val markFirst = pattern.indexOf('a').let { a -> a >= 0 && a < pattern.indexOfFirst { it in "hHkK" } }
            if (markFirst) "$mark $time" else "$time $mark"
        }
        return withDigits(text, DecimalFormatSymbols.getInstance(locale).zeroDigit)
    }

    /** The short date for the home screen: weekday, month and day in the locale's own order and names. */
    fun dateLine(date: LocalDate, locale: Locale): String {
        val format = android.icu.text.DateFormat.getInstanceForSkeleton("EEEMMMd", locale)
        // Noon, so a time zone offset inside the format cannot move the calendar day.
        val noon = date.atTime(LocalTime.NOON).atZone(ZoneId.systemDefault()).toInstant()
        return format.format(Date.from(noon))
    }

    private fun hour12(hour: Int): Int = if (hour % 12 == 0) 12 else hour % 12

    private fun period(hour: Int, locale: Locale): String {
        val mark = DateTimeFormatter.ofPattern("a", locale).format(LocalTime.of(hour, 0))
        return mark.ifBlank { if (hour < 12) "AM" else "PM" }
    }

    private fun shortTimePattern(locale: Locale): String =
        DateTimeFormatterBuilder.getLocalizedDateTimePattern(null, FormatStyle.SHORT, IsoChronology.INSTANCE, locale)

    private fun withDigits(ascii: String, zero: Char): String =
        buildString { for (c in ascii) append(if (c in '0'..'9') zero + (c - '0') else c) }
}
