package ai.talkingrock.gnomon.reach

import ai.talkingrock.gnomon.EraSettings
import ai.talkingrock.gnomon.EraStore
import ai.talkingrock.gnomon.KeyProvider
import ai.talkingrock.gnomon.LearnerKeys
import ai.talkingrock.gnomon.SecureStore
import android.app.AppOpsManager
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Process
import android.provider.Settings
import java.io.File
import java.time.ZoneId
import java.util.concurrent.atomic.AtomicBoolean

/**
 * The phone side of reach. Everything is opt-in behind [ReachAccess]; with it off nothing here reads usage or writes a file.
 * The stores are encrypted files in `noBackupFilesDir` (declared in StorageInventory), which the panic wipe sweeps. Every
 * call that changes the stores takes one lock, so a sync cannot write counts back after the person turned reach off.
 */
object ReachDevice {
    private val lock = Any()

    private val syncing = AtomicBoolean(false)

    /** Runs [block] with the reach stores held, so nothing writes them meanwhile. The panic wipe uses it. */
    fun <T> exclusive(block: () -> T): T = synchronized(lock) { block() }

    fun access(context: Context, clock: () -> Long = System::currentTimeMillis): ReachAccess {
        val app = context.applicationContext
        return ReachAccess(EraStore.settingsFor(app), AppOpsProbe(app), reachStore(app), proposalStore(app), clock)
    }

    fun reachStore(context: Context): ReachStore = SecureReachStore(File(context.applicationContext.noBackupFilesDir, "reach_counts"), LearnerKeys())

    fun proposalStore(context: Context): ProposalStore = SecureProposalStore(File(context.applicationContext.noBackupFilesDir, "reach_proposals"), LearnerKeys())

    /** The system page where the person grants or revokes usage access. Gnomon cannot grant it itself. */
    fun usageAccessSettings(): Intent = Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    fun turnOn(context: Context) = synchronized(lock) { access(context).turnOn() }

    /** Off, and the counts and pending suggestions are deleted. */
    fun turnOff(context: Context) = synchronized(lock) { access(context).turnOff() }

    /** The counts for the most recent day that has any, largest time first, as at most [limit] (label, row) pairs. Empty when reach is off. */
    fun latestDay(context: Context, limit: Int = 5): List<Pair<String, ReachDay>> = synchronized(lock) {
        val app = context.applicationContext
        if (!access(app).active()) return emptyList()
        val rows = reachStore(app).load()
        val day = rows.maxOfOrNull { it.dayIndex } ?: return emptyList()
        rows.filter { it.dayIndex == day }.sortedWith(compareBy({ -it.foregroundMs }, { it.packageName })).take(limit)
            .map { labelOf(app, it.packageName) to it }
    }

    /** Pending suggestions still in date, for THE PLAY's staging banner. Empty when reach is off. */
    fun suggestions(context: Context, nowMs: Long = System.currentTimeMillis()): List<Proposal> = synchronized(lock) {
        val app = context.applicationContext
        if (!access(app).active()) emptyList() else QuietDiscovery.visible(proposalStore(app).load(), nowMs)
    }

    /**
     * Saves the suggestions [QuietDiscovery] finds in [contacts] and [events], next to any still pending. This is the call
     * THE PLAY's sources make; it writes nothing unless reach is on. Returns the suggestions in date afterwards.
     */
    fun propose(
        context: Context,
        contacts: List<ContactOpens>,
        events: List<CalendarOccurrence>,
        nowMs: Long = System.currentTimeMillis(),
        zone: ZoneId = ZoneId.systemDefault(),
    ): List<Proposal> = synchronized(lock) {
        val app = context.applicationContext
        if (!access(app).active()) emptyList() else QuietDiscovery.refresh(proposalStore(app), nowMs, contacts, events, zone)
    }

    /** [sync] on its own thread. A sync already running covers this one, so a burst of resumes starts one thread, not many. */
    fun syncAsync(context: Context) {
        if (!syncing.compareAndSet(false, true)) return
        Thread({ try { sync(context) } finally { syncing.set(false) } }, "gnomon-reach").start()
    }

    /**
     * Reads usage events since the last sync and folds them into the counts. Does nothing, and reads nothing, unless
     * [ReachAccess.active]. The read point moves forward only after the counts were written, and stops at the start of
     * any visit that is not finished, so it is read again whole next time. Returns whether it counted.
     */
    fun sync(context: Context, nowMs: Long = System.currentTimeMillis(), zone: ZoneId = ZoneId.systemDefault()): Boolean =
        synchronized(lock) {
            val app = context.applicationContext
            val access = access(app) { nowMs }
            if (!access.active()) return false
            val since = access.cursor() ?: return false
            try {
                val resume = ReachCounter(reachStore(app), zone).ingest(readEvents(app, since, nowMs), nowMs)
                access.markSynced(resume ?: nowMs)
                true
            } catch (_: RuntimeException) {
                false // a failed read or write leaves the read point where it was, so the same events are tried again
            }
        }

    private fun labelOf(context: Context, packageName: String): String = try {
        context.packageManager.getApplicationLabel(context.packageManager.getApplicationInfo(packageName, 0)).toString()
    } catch (_: Exception) {
        packageName
    }

    private fun readEvents(context: Context, from: Long, to: Long): List<UsageEvent> {
        val manager = context.getSystemService(Context.USAGE_STATS_SERVICE) as UsageStatsManager
        val raw = manager.queryEvents(from, to)
        val out = mutableListOf<UsageEvent>()
        val e = UsageEvents.Event()
        while (raw.hasNextEvent()) {
            raw.getNextEvent(e)
            val kind = when (e.eventType) {
                UsageEvents.Event.ACTIVITY_RESUMED -> UsageEventKind.FOREGROUND
                UsageEvents.Event.ACTIVITY_PAUSED -> UsageEventKind.BACKGROUND
                else -> continue
            }
            out += UsageEvent(e.packageName, kind, e.timeStamp) // the package and the time; no class, title or content is read
        }
        return out
    }

    private class AppOpsProbe(private val context: Context) : UsageAccessProbe {
        override fun state(): UsageAccess {
            val ops = context.getSystemService(Context.APP_OPS_SERVICE) as? AppOpsManager ?: return UsageAccess.UNKNOWN
            return when (ops.unsafeCheckOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), context.packageName)) {
                AppOpsManager.MODE_ALLOWED -> UsageAccess.GRANTED
                AppOpsManager.MODE_DEFAULT ->
                    if (context.checkCallingOrSelfPermission(android.Manifest.permission.PACKAGE_USAGE_STATS) == PackageManager.PERMISSION_GRANTED) {
                        UsageAccess.GRANTED
                    } else {
                        UsageAccess.DENIED
                    }
                AppOpsManager.MODE_IGNORED, AppOpsManager.MODE_ERRORED -> UsageAccess.DENIED
                else -> UsageAccess.UNKNOWN
            }
        }
    }
}

/** A tab-separated text file sealed by [SecureStore]. A missing or unreadable file is an empty list, never an error. */
private abstract class SealedRows<T>(file: File, keys: KeyProvider, name: String) {
    private val secure = SecureStore(file, keys, name, 1)
    abstract fun parse(cols: List<String>): T?
    abstract fun render(row: T): List<String>

    fun loadRows(): List<T> {
        val text = secure.read()?.toString(Charsets.UTF_8) ?: return emptyList()
        return text.lines().filter { it.isNotEmpty() }.mapNotNull { line ->
            try {
                parse(line.split('\t').map(::unesc))
            } catch (_: RuntimeException) {
                null
            }
        }
    }

    /** Throws when the rows could not be sealed and written, so a caller never moves on as if they were kept. */
    fun saveRows(rows: List<T>) {
        val bytes = rows.joinToString("") { r -> render(r).joinToString("\t", transform = ::esc) + "\n" }.toByteArray(Charsets.UTF_8)
        check(secure.write(bytes)) { "reach store not written" }
    }

    fun clearRows() = secure.wipe()

    private fun esc(s: String) = s.replace("\\", "\\\\").replace("\t", "\\t").replace("\n", "\\n")

    private fun unesc(s: String) = buildString {
        var i = 0
        while (i < s.length) {
            val c = s[i]
            if (c == '\\' && i + 1 < s.length) {
                append(
                    when (s[i + 1]) {
                        't' -> '\t'
                        'n' -> '\n'
                        else -> s[i + 1]
                    },
                )
                i += 2
            } else {
                append(c)
                i++
            }
        }
    }
}

private class SecureReachStore(file: File, keys: KeyProvider) : ReachStore {
    private val rows = object : SealedRows<ReachDay>(file, keys, "reach") {
        override fun parse(cols: List<String>) = ReachDay(cols[0], cols[1].toLong(), cols[2].toInt(), cols[3].toLong())
        override fun render(row: ReachDay) = listOf(row.packageName, row.dayIndex.toString(), row.visits.toString(), row.foregroundMs.toString())
    }

    override fun load() = rows.loadRows()
    override fun save(rows: List<ReachDay>) = this.rows.saveRows(rows)
    override fun clear() = rows.clearRows()
}

private class SecureProposalStore(file: File, keys: KeyProvider) : ProposalStore {
    private val rows = object : SealedRows<Proposal>(file, keys, "reach_proposals") {
        override fun parse(cols: List<String>) =
            Proposal(cols[0], cols[1], cols[2], cols[3], cols[4], cols[5], cols[6].toLong(), cols[7].toLong())

        override fun render(row: Proposal) = with(row) {
            listOf(entityKind, proposedOp, payloadJson, reasonText, sourceRef, trustRung, createdAtMs.toString(), expiresAtMs.toString())
        }
    }

    override fun load() = rows.loadRows()
    override fun save(rows: List<Proposal>) = this.rows.saveRows(rows)
    override fun clear() = rows.clearRows()
}
