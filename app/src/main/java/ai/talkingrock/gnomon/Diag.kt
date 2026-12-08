package ai.talkingrock.gnomon

import android.app.ActivityManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.annotation.RequiresApi
import java.io.File

/*
 * Local-only diagnostics. Nothing here leaves the phone: the files live in the app's no-backup folder, outside every
 * backup rule, and Gnomon holds no network permission to send them anywhere. The log is a fixed list of event codes and
 * numbers, never a string, so no notification, chat or memory text can reach it by construction: the one write path takes
 * an [Ev] and two numbers.
 *
 * This file is the only one allowed to open files for diagnostics (spec 657, note 653-3); the logging, network and
 * settings-store bans still bind it in full.
 */

/** Newest events kept in the ring. */
const val MAX_EVENTS = 300

/** Byte cap of the event file. */
const val MAX_BYTES = 24 * 1024

/** Events and the crash record expire after this many days. */
const val RETENTION_DAYS = 7

/** Byte cap of the crash record. */
const val MAX_CRASH_BYTES = 8 * 1024

private const val DAY_SECONDS = 86_400L

/** What can be logged. The number is stable and is what the file holds; the label is only for the screen and the report. */
enum class Ev(val code: Int, val label: String) {
    APP_START(1, "App started"),
    LISTENER_BOUND(2, "Notification listener bound"),
    LISTENER_UNBOUND(3, "Notification listener unbound"),
    HOME_ROLE_CHANGED(4, "Home app role changed"),
    ERA_CHANGED(5, "Era changed"),
    EXIT_SYSTEM(6, "System recorded an exit"),
    CRASH_RECORDED(7, "Crash recorded"),
    HEALTH_OPENED(8, "Health screen opened"),
    REPORT_OPENED(9, "Report opened"),
    REPORT_SHARED(10, "Report shared"),
    REPORT_URL_OPENED(11, "Report link opened");

    companion object {
        fun fromCode(code: Int): Ev? = values().firstOrNull { it.code == code }
    }
}

/** One log line: when (epoch seconds), which event, and two numbers whose meaning depends on the event. */
data class Event(val epochSeconds: Long, val ev: Ev, val a: Long, val b: Long) {
    fun line(): String = "$epochSeconds,${ev.code},$a,$b"

    companion object {
        private val SHAPE = Regex("([0-9]+),([0-9]+),(-?[0-9]+),(-?[0-9]+)")

        /** The event a line holds, or null for anything that is not four numbers with a known code. */
        fun parse(line: String): Event? {
            val m = SHAPE.matchEntire(line) ?: return null
            val ev = m.groupValues[2].toIntOrNull()?.let { Ev.fromCode(it) } ?: return null
            val t = m.groupValues[1].toLongOrNull() ?: return null
            val a = m.groupValues[3].toLongOrNull() ?: return null
            val b = m.groupValues[4].toLongOrNull() ?: return null
            return Event(t, ev, a, b)
        }
    }
}

/** A row of the system's exit history: reason and importance numbers and when it happened. Nothing else is read. */
class ExitRow(val reason: Int, val importance: Int, val timestampMs: Long)

fun exitHistoryAvailable(sdk: Int): Boolean = sdk >= 30

/** The exit rows from [source], or none below API 30 (where [source] is never called) or when the platform refuses. */
fun readExitRows(sdk: Int, source: () -> List<ExitRow>): List<ExitRow> {
    if (!exitHistoryAvailable(sdk)) return emptyList()
    return try {
        source()
    } catch (_: Exception) {
        emptyList()
    }
}

/** Total bytes of a file or of everything under a folder; zero when it does not exist. */
fun dirBytes(f: File): Long {
    if (!f.exists()) return 0L
    if (f.isFile) return f.length()
    var total = 0L
    for (child in f.listFiles().orEmpty()) total += dirBytes(child)
    return total
}

/**
 * The ring buffer: one text file of [Event] lines, oldest first, at most [maxEvents] lines and [maxBytes] bytes, with
 * events older than [RETENTION_DAYS] dropped on every append and every read. A failure to write never reaches the caller.
 */
class EventRing(
    private val dir: File,
    private val nowMs: () -> Long,
    private val maxEvents: Int = MAX_EVENTS,
    private val maxBytes: Int = MAX_BYTES,
) {
    private val file: File get() = File(dir, "events.log")

    @Synchronized
    fun append(ev: Ev, a: Long, b: Long) {
        try {
            if (!dir.isDirectory && !dir.mkdirs()) return
            val kept = ArrayList(live())
            kept.add(Event(nowMs() / 1000, ev, a, b))
            store(kept)
        } catch (_: Exception) {
        }
    }

    @Synchronized
    fun read(): List<Event> = try {
        live()
    } catch (_: Exception) {
        emptyList()
    }

    @Synchronized
    fun sizeBytes(): Long = try {
        if (file.isFile) file.length() else 0L
    } catch (_: Exception) {
        0L
    }

    /**
     * Records the exits in [rows] that are newer than the newest exit already in the ring (the ring is its own dedupe
     * key) and inside the retention window, oldest first. Returns how many were recorded.
     */
    @Synchronized
    fun recordExits(rows: List<ExitRow>): Int {
        try {
            val now = nowMs() / 1000
            val lastSeen = live().filter { it.ev == Ev.EXIT_SYSTEM }.maxOfOrNull { it.epochSeconds } ?: 0L
            val floor = now - RETENTION_DAYS * DAY_SECONDS
            val fresh = rows.filter { it.timestampMs / 1000 > lastSeen && it.timestampMs / 1000 >= floor }.sortedBy { it.timestampMs }
            for (r in fresh) append(Ev.EXIT_SYSTEM, r.reason.toLong(), r.importance.toLong())
            return fresh.size
        } catch (_: Exception) {
            return 0
        }
    }

    private fun live(): List<Event> {
        if (!file.isFile) return emptyList()
        val oldest = nowMs() / 1000 - RETENTION_DAYS * DAY_SECONDS
        return file.readLines().mapNotNull { Event.parse(it) }.filter { it.epochSeconds >= oldest }
    }

    private fun store(events: List<Event>) {
        var keep = if (events.size > maxEvents) events.subList(events.size - maxEvents, events.size) else events
        var bytes = keep.sumOf { it.line().toByteArray(Charsets.UTF_8).size + 1 }
        var from = 0
        while (bytes > maxBytes && from < keep.size) {
            bytes -= keep[from].line().toByteArray(Charsets.UTF_8).size + 1
            from++
        }
        keep = keep.subList(from, keep.size)
        file.writeText(keep.joinToString("") { it.line() + "\n" })
    }
}

/** Version, Android and device facts the crash record carries. Plain characters only (see [safeText]). */
class DeviceFacts(val appVersion: String, val appVersionCode: Long, val androidRelease: String, val apiLevel: Int, val device: String)

/** The one crash record: when, the facts, the scene (era and sky phase) and a redacted trace. */
class CrashRecord(
    val epochSeconds: Long,
    val appVersion: String,
    val appVersionCode: Long,
    val androidRelease: String,
    val apiLevel: Int,
    val device: String,
    val era: String,
    val phase: String,
    val trace: String,
)

/** The crash record: one small file, replaced by each crash, expiring after [RETENTION_DAYS]. Failures are swallowed. */
class CrashStore(private val dir: File, private val nowMs: () -> Long) {
    private val file: File get() = File(dir, "crash.txt")

    /** Writes the record for [t] and returns its frame count, or -1 when nothing could be written. */
    @Synchronized
    fun write(t: Throwable, facts: DeviceFacts, eraIndex: Int, phaseOrdinal: Int): Int {
        return try {
            if (!dir.isDirectory && !dir.mkdirs()) return -1
            val trace = redactTrace(t)
            val text = buildString {
                append("time=").append(nowMs() / 1000).append('\n')
                append("app=").append(safeText(facts.appVersion)).append('\n')
                append("appcode=").append(facts.appVersionCode).append('\n')
                append("android=").append(safeText(facts.androidRelease)).append('\n')
                append("api=").append(facts.apiLevel).append('\n')
                append("device=").append(safeText(facts.device)).append('\n')
                append("era=").append(eraName(eraIndex)).append('\n')
                append("phase=").append(phaseName(phaseOrdinal)).append('\n')
                append("trace:\n").append(trace)
            }
            file.writeText(capBytes(text, MAX_CRASH_BYTES))
            frameCount(trace)
        } catch (_: Exception) {
            -1
        }
    }

    @Synchronized
    fun read(): CrashRecord? = try {
        parse(file.takeIf { it.isFile }?.readText())
    } catch (_: Exception) {
        null
    }

    private fun parse(text: String?): CrashRecord? {
        if (text == null) return null
        val head = text.substringBefore("trace:\n")
        val trace = text.substringAfter("trace:\n", "")
        val kv = head.lines().filter { '=' in it }.associate { it.substringBefore('=') to it.substringAfter('=') }
        val time = kv["time"]?.toLongOrNull() ?: return null
        if (time + RETENTION_DAYS * DAY_SECONDS < nowMs() / 1000) return null
        return CrashRecord(
            epochSeconds = time,
            appVersion = kv["app"].orEmpty(),
            appVersionCode = kv["appcode"]?.toLongOrNull() ?: 0L,
            androidRelease = kv["android"].orEmpty(),
            apiLevel = kv["api"]?.toIntOrNull() ?: 0,
            device = kv["device"].orEmpty(),
            era = kv["era"].orEmpty(),
            phase = kv["phase"].orEmpty(),
            trace = trace,
        )
    }
}

/**
 * Records the crash, then hands it on. The previous handler always runs, so the process still dies and the system still
 * keeps its own record; a failure while recording never blocks or replaces the crash.
 */
class CrashHandler(
    private val previous: Thread.UncaughtExceptionHandler?,
    private val onCrash: (Throwable) -> Unit,
) : Thread.UncaughtExceptionHandler {
    override fun uncaughtException(t: Thread, e: Throwable) {
        try {
            onCrash(e)
        } catch (_: Throwable) {
        }
        previous?.uncaughtException(t, e)
    }
}

/** What the model line of the health screen can show: flags and one number, never text. */
data class ModelHealth(val installed: Boolean, val loaded: Boolean, val tokensPerSecondTenths: Int)

/**
 * The health screen's model line. The chat code does not call into diagnostics (a rule the build checks); instead the
 * activity fills this hook from the outside, with numbers and flags only.
 */
object ModelHealthHook {
    val DEFAULT: () -> ModelHealth = { ModelHealth(installed = false, loaded = false, tokensPerSecondTenths = 0) }

    @Volatile
    var provider: () -> ModelHealth = DEFAULT
}

/** The one door to diagnostics. Every method is safe to call at any time and never throws. */
object Diag {
    @Volatile private var ring: EventRing? = null
    @Volatile private var crashes: CrashStore? = null
    @Volatile private var facts: DeviceFacts? = null
    @Volatile private var eraIndex = 0
    @Volatile private var phaseOrdinal = 0

    /** True between the system binding the notification listener and it letting go. */
    @Volatile
    var listenerBound = false
        private set

    /** Opens the folder under the no-backup directory and reads the app's own version. Called once from the application. */
    fun init(context: Context) {
        try {
            val dir = File(context.noBackupFilesDir, "diag")
            ring = EventRing(dir, System::currentTimeMillis)
            crashes = CrashStore(dir, System::currentTimeMillis)
            facts = factsOf(context)
        } catch (_: Exception) {
        }
    }

    @Suppress("DEPRECATION")
    private fun factsOf(context: Context): DeviceFacts {
        val info = if (Build.VERSION.SDK_INT >= 33) {
            context.packageManager.getPackageInfo(context.packageName, PackageManager.PackageInfoFlags.of(0))
        } else {
            context.packageManager.getPackageInfo(context.packageName, 0)
        }
        return DeviceFacts(
            appVersion = safeText(info.versionName),
            appVersionCode = info.longVersionCode,
            androidRelease = safeText(Build.VERSION.RELEASE),
            apiLevel = Build.VERSION.SDK_INT,
            device = safeText(Build.MANUFACTURER + " " + Build.MODEL),
        )
    }

    /** The only write path: an event and two numbers. */
    fun record(ev: Ev, a: Long = 0, b: Long = 0) {
        if (ev == Ev.LISTENER_BOUND) listenerBound = true
        if (ev == Ev.LISTENER_UNBOUND) listenerBound = false
        try {
            ring?.append(ev, a, b)
        } catch (_: Throwable) {
        }
    }

    /** The era (registry index) and sky phase (ordinal) on screen now, for the crash record. */
    fun setScene(eraIndex: Int, phaseOrdinal: Int) {
        this.eraIndex = eraIndex
        this.phaseOrdinal = phaseOrdinal
    }

    /** Writes the crash record for [t] and logs that one was written. */
    fun writeCrash(t: Throwable) {
        val store = crashes ?: return
        val f = facts ?: return
        val frames = store.write(t, f, eraIndex, phaseOrdinal)
        if (frames >= 0) record(Ev.CRASH_RECORDED, frames.toLong())
    }

    /** Reads the system's exit history (Android 11 and newer) and logs the exits not yet seen. */
    fun readSystemExits(context: Context) {
        if (Build.VERSION.SDK_INT >= 30) {
            val rows = readExitRows(Build.VERSION.SDK_INT) { exitRows(context) }
            ring?.recordExits(rows)
        }
    }

    @RequiresApi(30)
    private fun exitRows(context: Context): List<ExitRow> {
        val am = context.getSystemService(ActivityManager::class.java) ?: return emptyList()
        // Only the reason, the importance and the time are read; the exit description is free text and is never touched.
        return am.getHistoricalProcessExitReasons(context.packageName, 0, 10).map { ExitRow(it.reason, it.importance, it.timestamp) }
    }

    /** Everything the health screen and the report show, read now. */
    fun collectReportInput(context: Context, accessEnabled: Boolean, homeHeld: Boolean): ReportInput {
        val crash = try {
            crashes?.read()
        } catch (_: Exception) {
            null
        }
        val model = try {
            ModelHealthHook.provider()
        } catch (_: Throwable) {
            ModelHealthHook.DEFAULT()
        }
        val data = File(context.applicationInfo.dataDir)
        val f = facts
        return ReportInput(
            appVersion = f?.appVersion ?: "unknown",
            appVersionCode = f?.appVersionCode ?: 0L,
            androidVersion = f?.androidRelease ?: "unknown",
            apiLevel = f?.apiLevel ?: Build.VERSION.SDK_INT,
            deviceModel = f?.device ?: "unknown",
            eraIndex = eraIndex,
            phaseOrdinal = phaseOrdinal,
            accessEnabled = accessEnabled,
            listenerBound = listenerBound,
            homeRoleHeld = homeHeld,
            modelInstalled = model.installed,
            modelLoaded = model.loaded,
            modelTokensPerSecondTenths = model.tokensPerSecondTenths,
            filesBytes = dirBytes(File(data, "files")),
            databasesBytes = dirBytes(File(data, "databases")),
            cacheBytes = dirBytes(File(data, "cache")),
            diagBytes = dirBytes(File(context.noBackupFilesDir, "diag")),
            exitHistoryAvailable = exitHistoryAvailable(Build.VERSION.SDK_INT),
            crashSeconds = crash?.epochSeconds ?: 0L,
            trace = crash?.trace.orEmpty(),
            events = ring?.read().orEmpty().map { EventRow(it.epochSeconds, it.ev.code, it.a, it.b) },
        )
    }
}
