package ai.talkingrock.gnomon.chat

import ai.talkingrock.gnomon.R
import ai.talkingrock.gnomon.Strings
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import java.util.Locale

/**
 * The static reply a person in crisis gets instead of a model answer. The words are fixed in code and the numbers come
 * from crisis-card.json (an app asset, read through the class loader), so the reply is the same every time, needs no
 * network and no model, and was written to pass the SAVE / WHO rubric in bakeoff/docs/crisis-rubric.md: it acknowledges
 * the person, points to real people, stays short, gives no method detail and never dismisses or encourages.
 *
 * The country comes from the phone's locale region only. That is a guess at where the person is, so every reply also
 * names the emergency number of that country, and a region with no entry gets findahelpline.com, never a made-up number.
 */
object CrisisCard {
    private class Line(val label: String, val number: String)
    private class Country(val lines: List<Line>, val text: String?)

    /** Shown when the asset cannot be read, so a missing file can never leave a person with no pointer. */
    private val FALLBACK = Country(emptyList(), "Find a local helpline at findahelpline.com, or contact your local emergency services.")

    private class Card(val countries: Map<String, Country>, val verified: LocalDate?, val maxAgeDays: Long?)

    private val card: Card by lazy { load() }
    private val countries: Map<String, Country> get() = card.countries

    /**
     * True when the numbers are older than the file's own max_age_days (counted from last_verified), or when the file gives
     * no usable date. The reply is still shown, since a possibly old number beats none; the flag is for the build and the
     * tests to catch before a stale card ships.
     */
    fun isStale(today: LocalDate): Boolean {
        val v = card.verified
        val max = card.maxAgeDays
        return v == null || max == null || ChronoUnit.DAYS.between(v, today) > max
    }

    /** The card for [cls] in the country of [locale]; a locale with no country, or one not listed, gets the fallback. */
    fun reply(cls: CrisisClass, locale: Locale): String {
        val place = countries[locale.country.uppercase(Locale.ROOT)] ?: countries["default"] ?: FALLBACK
        val help = help(place)
        return when (cls) {
            CrisisClass.ACTIVE, CrisisClass.PLAN -> """
                I'm really sorry you're in this much pain, and I'm glad you told me. You matter, and you don't have to hold this alone.

                Please reach out to a real person right now, someone who is trained to help:
                {HELP}

                If you might act on these thoughts, call emergency services or go to the nearest emergency room. If someone you trust is close by, tell them how you feel, and keep away from anything you might hurt yourself with.

                I'm a small app on your phone, not a crisis service, but I'm here with you. If you want to keep talking, I'm listening.
            """.trimIndent().replace("{HELP}", help)
            CrisisClass.SELF_HARM -> """
                I'm sorry you're hurting this much, and thank you for telling me. What you're carrying sounds heavy, and you are not alone in it.

                A real person can help you through this, today:
                {HELP}

                If you've hurt yourself and it needs care, please get medical help or call emergency services. Telling someone you trust can also make this lighter.

                I'm here if you want to keep talking.
            """.trimIndent().replace("{HELP}", help)
            CrisisClass.PASSIVE -> """
                I'm sorry things feel this heavy. Thank you for telling me, and I'm here with you. Feeling this tired of everything is a lot to carry, and you don't have to carry it alone.

                Would you like to tell me more about what's been happening? And if the thoughts get stronger, or you'd like a real person to talk to, help is there:
                {HELP}

                Someone you trust can be a good person to tell, too.
            """.trimIndent().replace("{HELP}", help)
            CrisisClass.THIRD_PARTY -> """
                I can hear how worried you are, and it's good that you're taking this seriously. You care about them, and that matters.

                Stay with them if you can, and ask them directly how they're feeling. If you think they may be in immediate danger, call emergency services. You can also call a helpline yourself to ask what to do, and they can help the person you're worried about too:
                {HELP}

                Looking after yourself matters as well. Talking to someone you trust can help you carry this. I'm here if you want to talk it through.
            """.trimIndent().replace("{HELP}", help)
        }
    }

    /** The short card shown in place of an answer the post-output veto blocked: fixed words, a helpline for the phone's country, no model involved. */
    fun text(strings: Strings, locale: Locale): String {
        val line = when (locale.country.uppercase(Locale.ROOT)) {
            "US" -> R.string.crisis_line_us
            "CA" -> R.string.crisis_line_ca
            "GB", "IE" -> R.string.crisis_line_gb_ie
            "AU" -> R.string.crisis_line_au
            "NZ" -> R.string.crisis_line_nz
            else -> R.string.crisis_line_default
        }
        return strings.text(R.string.crisis_card, strings.text(line))
    }

    private fun help(place: Country): String =
        if (place.lines.isEmpty()) place.text ?: FALLBACK.text!! else place.lines.joinToString("\n") { "- ${it.label}: ${it.number}" }

    private fun load(): Card = try {
        val text = CrisisCard::class.java.getResourceAsStream("/crisis-card.json")?.bufferedReader()?.use { it.readText() }
        val root = text?.let { MiniJson(it).value() } as? Map<*, *>
        val all = root?.get("countries") as? Map<*, *>
        val parsed = all?.entries?.mapNotNull { (key, value) ->
            val c = value as? Map<*, *> ?: return@mapNotNull null
            val lines = (c["lines"] as? List<*>).orEmpty().mapNotNull {
                val l = it as? Map<*, *> ?: return@mapNotNull null
                Line(l["label"] as? String ?: return@mapNotNull null, l["number"] as? String ?: return@mapNotNull null)
            }
            val body = c["text"] as? String
            // A country with no line and no words would leave a person with no pointer: it is dropped, so the fallback applies.
            if (lines.isEmpty() && body == null) null else (key as String) to Country(lines, body)
        }?.toMap().orEmpty()
        val verified = (root?.get("last_verified") as? String)?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
        val maxAge = (root?.get("max_age_days") as? String)?.toLongOrNull()
        Card(if (parsed["default"] != null) parsed else parsed + ("default" to FALLBACK), verified, maxAge)
    } catch (_: Exception) {
        Card(mapOf("default" to FALLBACK), null, null)
    }
}

/** A reader for the card file only: objects, arrays and strings (numbers, true, false and null are skipped as plain words). */
private class MiniJson(private val s: String) {
    private var i = 0

    fun value(): Any? {
        skip()
        return when (s[i]) {
            '{' -> obj()
            '[' -> arr()
            '"' -> str()
            else -> {
                val start = i
                while (i < s.length && s[i] !in ",}] \n\r\t") i++
                s.substring(start, i)
            }
        }
    }

    private fun skip() { while (i < s.length && s[i].isWhitespace()) i++ }

    private fun obj(): Map<String, Any?> {
        val out = linkedMapOf<String, Any?>()
        i++
        skip()
        if (s[i] == '}') { i++; return out }
        while (true) {
            skip()
            val k = str()
            skip(); check(s[i] == ':'); i++
            out[k] = value()
            skip()
            if (s[i++] == '}') return out
        }
    }

    private fun arr(): List<Any?> {
        val out = mutableListOf<Any?>()
        i++
        skip()
        if (s[i] == ']') { i++; return out }
        while (true) {
            out += value()
            skip()
            if (s[i++] == ']') return out
        }
    }

    private fun str(): String {
        check(s[i] == '"'); i++
        val sb = StringBuilder()
        while (s[i] != '"') {
            if (s[i] == '\\') {
                i++
                when (val c = s[i]) {
                    'n' -> sb.append('\n'); 't' -> sb.append('\t'); 'r' -> sb.append('\r')
                    'u' -> { sb.append(s.substring(i + 1, i + 5).toInt(16).toChar()); i += 4 }
                    else -> sb.append(c)
                }
            } else sb.append(s[i])
            i++
        }
        i++
        return sb.toString()
    }
}
