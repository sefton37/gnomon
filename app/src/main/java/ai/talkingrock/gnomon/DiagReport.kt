package ai.talkingrock.gnomon

import java.time.Instant

/*
 * The pure half of diagnostics: the trace redactor, the plain-text report and the shorter issue link. Nothing here
 * touches storage, the platform or the network, so the unit tests and the fuzz can drive all of it directly.
 *
 * Redaction is a projection, not a filter. A throwable's text channels (its message, its overridable text methods, its
 * suppressed list) are never read; only the class name and the stack frames are, and each is kept only when it has the
 * shape of compiled code inside a known package. Anything else prints as removed.
 */

const val REPORT_MAX_CHARS = 40_000
const val URL_MAX_CHARS = 3_500
internal const val MAX_CAUSE_DEPTH = 5
internal const val MAX_FRAMES = 40
internal const val MAX_TRACE_BYTES = 6 * 1024
internal const val MAX_REPORT_TRACE_BYTES = 8 * 1024
internal const val MAX_REPORT_EVENTS = 400

/** The last line of every report, and the only line that says what it holds. */
internal const val REPORT_CLOSING_LINE = "This report holds no notification text, chat or memory."

/** The last line of the shorter issue-link body; the one line not copied from the full report. */
const val SHORTENED_NOTE = "Shortened for the link; the full report is in the Share option."

private const val ISSUE_TITLE = "Gnomon problem report"
private const val ISSUE_URL = "https://github.com/sefton37/gnomon/issues/new?title="

val REPORT_SECTIONS = listOf("## Header", "## Health", "## Last crash", "## System exits", "## Recent events")

/** Era ids by registry index; DiagHealthTest keeps this equal to the registry. */
val ERA_NAMES = listOf("phosphor70", "home4", "console8", "field16")

/** Sky phase names by ordinal; DiagHealthTest keeps this equal to the enum. */
val PHASE_NAMES = listOf("NIGHT", "DAWN", "DAY", "DUSK")

fun eraName(index: Int): String = ERA_NAMES.getOrNull(index) ?: "unknown"

fun phaseName(ordinal: Int): String = PHASE_NAMES.getOrNull(ordinal) ?: "unknown"

private val ALLOWED_PREFIXES = listOf(
    "ai.talkingrock.gnomon.", "android.", "androidx.", "java.", "javax.", "kotlin.", "kotlinx.", "dalvik.", "libcore.",
    "com.android.", "sun.",
)
private val CLASS_SHAPE = Regex("[A-Za-z_\$][A-Za-z0-9_\$.<>]*")
private val METHOD_SHAPE = Regex("[A-Za-z_\$<][A-Za-z0-9_\$<>-]*")
private val SOURCE_SHAPE = Regex("[A-Za-z0-9_\$]+(?:[.][A-Za-z0-9_\$]+)*[.](?:kt|java)")

private fun classKept(name: String): Boolean = ALLOWED_PREFIXES.any { name.startsWith(it) } && CLASS_SHAPE.matches(name)

private fun frameText(e: StackTraceElement): String {
    val cls = e.className
    val method = e.methodName
    if (cls == null || method == null || !classKept(cls) || !METHOD_SHAPE.matches(method)) return "[frame removed]"
    val source = e.fileName
    val where = when {
        e.isNativeMethod -> "Native Method"
        source == null -> "Unknown Source"
        !SOURCE_SHAPE.matches(source) -> return "[frame removed]"
        e.lineNumber >= 0 -> source + ":" + e.lineNumber
        else -> source
    }
    return "$cls.$method($where)"
}

/** The text cut at a line boundary so that it holds at most [max] bytes. */
internal fun capBytes(s: String, max: Int): String {
    if (s.toByteArray(Charsets.UTF_8).size <= max) return s
    val out = StringBuilder()
    var bytes = 0
    for (line in s.split('\n')) {
        val b = line.toByteArray(Charsets.UTF_8).size + 1
        if (bytes + b > max) break
        out.append(line).append('\n')
        bytes += b
    }
    return out.toString()
}

/**
 * A stack trace with no free text: class names and frames only, the cause chain to [MAX_CAUSE_DEPTH] levels, at most
 * [MAX_FRAMES] frames and [MAX_TRACE_BYTES] bytes. Never reads a message, a text method or the suppressed list.
 */
fun redactTrace(t: Throwable): String {
    val out = StringBuilder()
    val seen = ArrayList<Throwable>()
    var cur: Throwable? = t
    var depth = 0
    var frames = 0
    while (cur != null && depth < MAX_CAUSE_DEPTH && seen.none { it === cur }) {
        seen.add(cur)
        try {
            val name = cur.javaClass.name
            out.append(if (depth == 0) "" else "Caused by: ").append(if (classKept(name)) name else "[class removed]").append('\n')
            for (el in cur.stackTrace) {
                if (frames >= MAX_FRAMES) break
                out.append("    at ").append(frameText(el)).append('\n')
                frames++
            }
        } catch (_: Throwable) {
            break
        }
        cur = try {
            cur.cause
        } catch (_: Throwable) {
            null
        }
        depth++
    }
    return capBytes(out.toString(), MAX_TRACE_BYTES)
}

/** Number of frame lines in a redacted trace. */
internal fun frameCount(trace: String): Int = trace.lines().count { it.startsWith("    at ") }

/** Plain characters only, at most [max]: letters, digits, space, dot, underscore and hyphen. */
fun safeText(s: String?, max: Int = 40): String =
    (s ?: "").filter { it in 'A'..'Z' || it in 'a'..'z' || it in '0'..'9' || it == ' ' || it == '.' || it == '_' || it == '-' }.take(max)

/** The platform's exit reason numbers, as plain words. */
object ExitReasons {
    fun label(reason: Int): String = when (reason) {
        1 -> "exited by itself"
        2 -> "signaled"
        3 -> "low memory"
        4 -> "crash"
        5 -> "native crash"
        6 -> "not responding"
        7 -> "failed to start"
        8 -> "permission change"
        9 -> "excessive resource use"
        10 -> "stopped by the user"
        11 -> "stopped by the user"
        12 -> "dependency died"
        13 -> "other"
        14 -> "frozen"
        else -> "unknown"
    }

    /** The reasons a person would call a fault: low memory, crash, native crash, not responding, signaled. */
    fun isTrouble(reason: Int): Boolean = reason in 2..6
}

/** One logged event as four numbers. */
data class EventRow(val epochSeconds: Long, val code: Int, val a: Long, val b: Long)

/**
 * Everything the report is built from. The only text it can carry is the app version, the Android version, the device
 * model and an already-redacted trace; every other field is a number or a flag.
 */
data class ReportInput(
    val appVersion: String,
    val appVersionCode: Long,
    val androidVersion: String,
    val apiLevel: Int,
    val deviceModel: String,
    val eraIndex: Int,
    val phaseOrdinal: Int,
    val accessEnabled: Boolean,
    val listenerBound: Boolean,
    val homeRoleHeld: Boolean,
    val modelInstalled: Boolean,
    val modelLoaded: Boolean,
    val modelTokensPerSecondTenths: Int,
    val filesBytes: Long,
    val databasesBytes: Long,
    val cacheBytes: Long,
    val diagBytes: Long,
    val exitHistoryAvailable: Boolean,
    val crashSeconds: Long,
    val trace: String,
    val events: List<EventRow>,
)

private fun clampInt(v: Long): Int = if (v < Int.MIN_VALUE) Int.MIN_VALUE else if (v > Int.MAX_VALUE) Int.MAX_VALUE else v.toInt()

private fun yesNo(b: Boolean) = if (b) "yes" else "no"

internal fun time(seconds: Long): String = try {
    Instant.ofEpochSecond(seconds).toString()
} catch (_: RuntimeException) {
    "unknown time"
}

/** One event in words, from the fixed tables only. */
fun describeEvent(e: EventRow): String {
    val ev = Ev.fromCode(e.code) ?: return "Unknown event " + e.code
    val detail = when (ev) {
        Ev.HOME_ROLE_CHANGED -> if (e.a == 1L) "held" else "not held"
        Ev.ERA_CHANGED -> eraName(clampInt(e.a))
        Ev.EXIT_SYSTEM -> ExitReasons.label(clampInt(e.a)) + " (importance " + e.b + ")"
        Ev.CRASH_RECORDED -> e.a.toString() + " frames"
        else -> null
    }
    return if (detail == null) ev.label else ev.label + ": " + detail
}

internal fun eventLine(e: EventRow) = time(e.epochSeconds) + "  " + describeEvent(e)

private fun modelWords(i: ReportInput): String = when {
    !i.modelInstalled -> "not installed"
    !i.modelLoaded -> "installed, not loaded"
    i.modelTokensPerSecondTenths > 0 -> "loaded, " + (i.modelTokensPerSecondTenths / 10) + "." + (i.modelTokensPerSecondTenths % 10) + " tokens a second"
    else -> "loaded"
}

/**
 * The class and the first frame of the innermost cause in a redacted trace. The platform wraps an exception thrown in a
 * receiver or a service in a RuntimeException of its own; the fault is the cause at the bottom of the chain.
 */
internal fun rootCause(trace: String): Pair<String, String> {
    val lines = trace.lines()
    val at = lines.indexOfLast { it.isNotBlank() && !it.startsWith("    at ") }
    if (at < 0) return "" to ""
    val frame = lines.drop(at + 1).firstOrNull { it.startsWith("    at ") }?.trim()?.removePrefix("at ").orEmpty()
    return lines[at].removePrefix("Caused by: ") to frame
}

/** The newest [count] events in words, newest first, one per line; empty when there are none. */
internal fun recentEventsText(events: List<EventRow>, count: Int): String =
    events.takeLast(count).asReversed().joinToString(separator = "\n") { eventLine(it) }

/** The full report as plain text: five sections and a closing line, at most [REPORT_MAX_CHARS] characters. */
fun buildReport(i: ReportInput): String {
    val fixed = StringBuilder()
    fixed.append("Gnomon problem report\n\n")
    fixed.append(REPORT_SECTIONS[0]).append('\n')
    fixed.append("App: ").append(safeText(i.appVersion)).append(" (").append(i.appVersionCode).append(")\n")
    fixed.append("Android: ").append(safeText(i.androidVersion)).append(" (API ").append(i.apiLevel).append(")\n")
    fixed.append("Device: ").append(safeText(i.deviceModel)).append('\n')
    fixed.append("Era: ").append(eraName(i.eraIndex)).append('\n')
    fixed.append("Sky phase: ").append(phaseName(i.phaseOrdinal)).append("\n\n")

    fixed.append(REPORT_SECTIONS[1]).append('\n')
    fixed.append("Notification access enabled in settings: ").append(yesNo(i.accessEnabled)).append('\n')
    fixed.append("Notification listener bound by the system: ").append(yesNo(i.listenerBound)).append('\n')
    fixed.append("Home app role held: ").append(yesNo(i.homeRoleHeld)).append('\n')
    fixed.append("Chat model: ").append(modelWords(i)).append('\n')
    fixed.append("Storage in bytes: files ").append(i.filesBytes).append(", databases ").append(i.databasesBytes)
        .append(", cache ").append(i.cacheBytes).append(", diagnostics ").append(i.diagBytes).append("\n\n")

    fixed.append(REPORT_SECTIONS[2]).append('\n')
    if (i.crashSeconds <= 0L) {
        fixed.append("No crash recorded.\n\n")
    } else {
        fixed.append("Time: ").append(time(i.crashSeconds)).append('\n')
        val trace = capBytes(i.trace, MAX_REPORT_TRACE_BYTES).trimEnd('\n')
        fixed.append(if (trace.isBlank()) "Trace not included: too long.\n" else trace + "\n").append('\n')
    }

    fixed.append(REPORT_SECTIONS[3]).append('\n')
    if (!i.exitHistoryAvailable) {
        fixed.append("System exit history needs Android 11 or newer; Gnomon's own crash record still works.\n")
    } else {
        val exits = i.events.filter { it.code == Ev.EXIT_SYSTEM.code }.takeLast(10)
        if (exits.isEmpty()) fixed.append("No system exits recorded.\n") else exits.forEach { fixed.append(eventLine(it)).append('\n') }
    }
    fixed.append('\n').append(REPORT_SECTIONS[4]).append('\n')

    val tail = "\n$REPORT_CLOSING_LINE\n"
    val room = REPORT_MAX_CHARS - fixed.length - tail.length
    val lines = ArrayList<String>()
    var used = 0
    for (e in i.events.takeLast(MAX_REPORT_EVENTS).asReversed()) {
        val line = eventLine(e)
        if (used + line.length + 1 > room) break
        lines.add(line)
        used += line.length + 1
    }
    lines.reverse()
    if (lines.isEmpty()) fixed.append("No events recorded.\n") else lines.forEach { fixed.append(it).append('\n') }
    fixed.append(tail)
    val text = fixed.toString()
    // Only reachable if a fixed part ever outgrew the cap; the closing line still ends the report.
    return if (text.length <= REPORT_MAX_CHARS) text else text.take(REPORT_MAX_CHARS - tail.length) + tail
}

/** Percent-encodes the UTF-8 bytes of [s]; letters, digits and - . _ ~ stay as they are. */
fun percentEncode(s: String): String {
    val hex = "0123456789ABCDEF"
    val out = StringBuilder()
    for (b in s.toByteArray(Charsets.UTF_8)) {
        val c = b.toInt() and 0xFF
        val plain = c in 'A'.code..'Z'.code || c in 'a'.code..'z'.code || c in '0'.code..'9'.code ||
            c == '-'.code || c == '.'.code || c == '_'.code || c == '~'.code
        if (plain) out.append(c.toChar()) else out.append('%').append(hex[c shr 4]).append(hex[c and 15])
    }
    return out.toString()
}

/** Lines of [report] under the heading [heading], up to the next heading, blank lines skipped. */
private fun sectionLines(lines: List<String>, heading: String): List<String> {
    val at = lines.indexOf(heading)
    if (at < 0) return emptyList()
    val rest = lines.drop(at + 1)
    return rest.takeWhile { !it.startsWith("## ") }.filter { it.isNotBlank() }
}

/**
 * A prefilled new-issue link on github.com holding a shorter copy of [report]: the header, the top of the crash and the
 * newest events, every line copied unchanged from the report, then [SHORTENED_NOTE]. The whole link is at most
 * [URL_MAX_CHARS] characters; lines are cut at a line boundary.
 */
fun githubIssueUrl(report: String): String {
    val prefix = ISSUE_URL + percentEncode(ISSUE_TITLE) + "&body="
    val budget = URL_MAX_CHARS - prefix.length - percentEncode(SHORTENED_NOTE).length
    val lines = report.lines()
    val picked = ArrayList<String>()
    val header = sectionLines(lines, REPORT_SECTIONS[0])
    val crash = sectionLines(lines, REPORT_SECTIONS[2])
    val events = sectionLines(lines, REPORT_SECTIONS[4])
    if (header.isEmpty() && crash.isEmpty() && events.isEmpty()) {
        picked.addAll(lines.filter { it.isNotBlank() }.take(10))
    } else {
        picked.add(REPORT_SECTIONS[0])
        picked.addAll(header.take(8))
        picked.add(REPORT_SECTIONS[2])
        picked.addAll(crash.take(8))
        picked.add(REPORT_SECTIONS[4])
        picked.addAll(events.takeLast(12))
    }
    val body = StringBuilder()
    var used = 0
    for (line in picked) {
        val cost = percentEncode(line + "\n").length
        if (used + cost > budget) break
        body.append(line).append('\n')
        used += cost
    }
    body.append(SHORTENED_NOTE)
    return prefix + percentEncode(body.toString())
}
