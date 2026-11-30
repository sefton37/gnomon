package ai.talkingrock.gnomon

import java.util.Locale
import kotlin.math.exp
import kotlin.math.ln

/** What the person has taught or the history has shown about someone: not an inner circle, marked, or learned. */
enum class InnerTag { NONE, MARKED, LEARNED }

/** One notification's verdict: whether it needs the person, why, and where it sorts. Holds no text. */
data class Decision(
    val item: NotifInfo,
    val score: Double,
    val surface: Boolean,
    val reason: Reason,
    /** 2 for a notification the person pinned or an inner circle member, 1 for one that only scored above the bar. */
    val tier: Int,
    val order: Double,
)

enum class EntryKind { ALWAYS_SHOW, INNER_CIRCLE, NOT_IMPORTANT }

/** One line of "what Gnomon learned": a pin or a taught channel, by identifiers only (never a name). */
data class LearnedEntry(val kind: EntryKind, val pkg: String, val channel: String, val person: String?, val count: Int)

data class LearnedSummary(val entries: List<LearnedEntry>) {
    fun isEmpty(): Boolean = entries.isEmpty()
}

/** The on-device tallies the learned screen shows. */
data class Counters(val shown: Int, val opened: Int, val taught: Int)

/** A rating and the evidence behind it. [n] is weighted evidence, [events] counts matches played. */
class Bucket(
    var rating: Double = Elo.REFERENCE,
    var n: Double = 0.0,
    var events: Int = 0,
    var pos: Int = 0,
    var neg: Int = 0,
    var opens: Int = 0,
    var seen: Int = 0,
    var lastDay: Long = 0,
    val latencyMin: MutableList<Int> = mutableListOf(),
)

/** Everything the learner keeps. Keys are package, channel id and a salted person hash; values are numbers. */
class LearnerState(var salt: ByteArray) {
    val apps = linkedMapOf<String, Bucket>()
    val channels = linkedMapOf<String, Bucket>()
    val persons = linkedMapOf<String, Bucket>()
    val alwaysPins = linkedSetOf<String>()
    val innerPins = linkedSetOf<String>()
    var shown = 0
    var opened = 0
    var taught = 0
}

/**
 * The learner: an on-device, pointwise Elo with hierarchical shrinkage per app, channel and person, started from
 * structural priors. Ported design from Lithium (see [Elo]); not ported: pairwise battles, text and contacts.
 *
 * A rating is read as a shift of the structural prior in log-odds, `GAIN * (rating - 1200) * ln(10) / 400`. The shift is
 * shrunk with Lithium's formula: an app's shift toward zero (K0), a channel's toward its app's (K1), a person's toward
 * its channel's (K2). With no evidence the prior stands; with a lot, the person's own history does.
 */
class Learner(
    private val store: LearnerStore,
    val hints: ChannelHints = ChannelHints.NONE,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private var state: LearnerState = store.load()

    private class Tracked(val features: Features, var opened: Boolean = false, var surfaced: Boolean = false)

    private val tracked = HashMap<String, Tracked>()

    // ---- keys ----------------------------------------------------------------------------------------------

    private fun clean(s: String) = s.replace(SEP, ' ')
    private fun appKey(f: Features) = clean(f.pkg)
    private fun chanKey(f: Features) = clean(f.pkg) + SEP + clean(f.channel)
    private fun personHash(f: Features): String? = f.sender?.let { PersonKey.hash(state.salt, it) }
    private fun personKey(f: Features): String? = personHash(f)?.let { chanKey(f) + SEP + it }
    private fun innerKey(f: Features): String? = personHash(f)?.let { clean(f.pkg) + SEP + it }

    // ---- reading -------------------------------------------------------------------------------------------

    private fun shift(b: Bucket?): Double = if (b == null) 0.0 else GAIN * (b.rating - Elo.REFERENCE) * LN10 / 400.0

    private fun sizeOf(b: Bucket?): Double = b?.n ?: 0.0

    private fun learnedLogit(f: Features): Double {
        val app = Elo.shrink(shift(state.apps[appKey(f)]), sizeOf(state.apps[appKey(f)]), Elo.K0, 0.0)
        val chanB = state.channels[chanKey(f)]
        val channel = Elo.shrink(shift(chanB), sizeOf(chanB), Elo.K1, app)
        val personB = personKey(f)?.let { state.persons[it] } ?: return channel
        return Elo.shrink(shift(personB), sizeOf(personB), Elo.K2, channel)
    }

    private fun logit(p: Double) = ln(p / (1.0 - p))

    private fun sigmoid(x: Double) = 1.0 / (1.0 + exp(-x))

    private fun floodCount(n: NotifInfo, nowMs: Long, peers: List<NotifInfo>): Int {
        val inWindow = { x: NotifInfo -> x.packageName == n.packageName && x.channelId == n.channelId && !isStructural(x) && nowMs - x.postTimeMs <= FLOOD_WINDOW_MS }
        val others = peers.count { it.key != n.key && inWindow(it) }
        return others + 1
    }

    fun personFacts(n: NotifInfo): PersonFacts? {
        val b = personKey(featuresOf(n))?.let { state.persons[it] } ?: return null
        val sorted = b.latencyMin.sorted()
        val median = if (sorted.isEmpty()) null else sorted[sorted.size / 2]
        return PersonFacts(b.opens, b.seen, median)
    }

    fun innerTag(n: NotifInfo): InnerTag {
        val f = featuresOf(n)
        if (innerKey(f)?.let { it in state.innerPins } == true) return InnerTag.MARKED
        return if (personFacts(n)?.learnedInner == true) InnerTag.LEARNED else InnerTag.NONE
    }

    fun appRating(n: NotifInfo): Double = state.apps[appKey(featuresOf(n))]?.rating ?: Elo.REFERENCE

    fun channelRating(n: NotifInfo): Double = state.channels[chanKey(featuresOf(n))]?.rating ?: Elo.REFERENCE

    fun personRating(n: NotifInfo): Double = personKey(featuresOf(n))?.let { state.persons[it]?.rating } ?: Elo.REFERENCE

    fun score(n: NotifInfo, nowMs: Long, peers: List<NotifInfo> = emptyList()): Double = decide(n, nowMs, peers).score

    /** The display rule, in one function: inner circle and Always show first, then the score against the bar. */
    fun decide(n: NotifInfo, nowMs: Long, peers: List<NotifInfo> = emptyList()): Decision {
        val f = featuresOf(n)
        val prior = Priors.of(f, hints, floodCount(n, nowMs, peers))
        val score = sigmoid(logit(prior.value) + learnedLogit(f))
        val ageHours = (nowMs - n.postTimeMs).coerceAtLeast(0L) / 3_600_000.0
        val order = score + (if (n.canReply) 0.05 else 0.0) - minOf(0.3, ageHours * 0.03)
        val tag = innerTag(n)
        val pinned = chanKey(f) in state.alwaysPins
        fun pinnedDecision(code: ReasonCode) = Decision(n, score, true, Reason(code), 2, order)
        return when {
            tag == InnerTag.MARKED -> pinnedDecision(ReasonCode.INNER_MARKED)
            pinned -> pinnedDecision(ReasonCode.ALWAYS_SHOW)
            tag == InnerTag.LEARNED -> pinnedDecision(ReasonCode.INNER_LEARNED)
            score >= SURFACE_BAR -> Decision(n, score, true, Reason(surfaceCode(f, n)), 1, order)
            else -> Decision(n, score, false, Reason(heldCode(f, prior)), 1, order)
        }
    }

    private fun surfaceCode(f: Features, n: NotifInfo): ReasonCode {
        val c = f.category
        return when {
            personFacts(n)?.usuallyOpens == true -> ReasonCode.USUALLY_OPENS
            c == "call" -> ReasonCode.CALL
            c == "alarm" -> ReasonCode.ALARM
            c == "reminder" -> ReasonCode.REMINDER
            f.conversation -> ReasonCode.CONVERSATION
            c == "event" -> ReasonCode.EVENT
            f.sender != null && f.contactLinked -> ReasonCode.SAVED_CONTACT
            f.importance >= 4 -> ReasonCode.URGENT
            else -> ReasonCode.LEARNED_OPENED
        }
    }

    private fun heldCode(f: Features, prior: Prior): ReasonCode {
        val chanB = state.channels[chanKey(f)]
        val personB = personKey(f)?.let { state.persons[it] }
        return when {
            (chanB?.neg ?: 0) > 0 || (personB?.neg ?: 0) > 0 -> ReasonCode.HELD_NOT_IMPORTANT
            f.importance < 3 -> ReasonCode.HELD_LOW_IMPORTANCE
            prior.promoLike -> ReasonCode.HELD_PROMOTIONAL
            prior.floodPenalty > 0.0 -> ReasonCode.HELD_POSTING_A_LOT
            chanB != null && chanB.events > 0 && chanB.rating < Elo.REFERENCE -> ReasonCode.HELD_LEARNED_LOW
            else -> ReasonCode.HELD_UNKNOWN
        }
    }

    /** A decision for every notification that is not structural, in input order. */
    fun decideAll(items: List<NotifInfo>, nowMs: Long): List<Decision> =
        items.filterNot(::isStructural).map { decide(it, nowMs, items) }

    // ---- learning ------------------------------------------------------------------------------------------

    private enum class Kind(val app: Double, val channel: Double, val person: Double) {
        EXPLICIT(Elo.K_IMPLICIT_CHANNEL, Elo.K_EXPLICIT, Elo.K_EXPLICIT),
        OPEN(Elo.K_IMPLICIT_APP, 2 * Elo.K_IMPLICIT_CHANNEL, 2 * Elo.K_IMPLICIT_CHANNEL),
        SWIPE(Elo.K_IMPLICIT_APP, Elo.K_IMPLICIT_CHANNEL, Elo.K_IMPLICIT_CHANNEL),
        EXPIRE(Elo.K_IMPLICIT_APP / 2, Elo.K_IMPLICIT_APP, Elo.K_IMPLICIT_APP),
    }

    private fun play(b: Bucket, actual: Double, k: Double, today: Long) {
        // A bucket's first matches take bigger steps (chess-style provisional rating), so a few taps move it.
        val provisional = k * (1.0 + PROVISIONAL / (1.0 + b.events))
        b.rating = Elo.step(b.rating, actual, provisional)
        b.n += k / EVIDENCE_UNIT
        b.events++
        b.lastDay = today
    }

    private fun learn(f: Features, actual: Double, kind: Kind, explicit: Boolean) {
        val today = clock() / DAY_MS
        val app = state.apps.getOrPut(appKey(f)) { Bucket() }
        val chan = state.channels.getOrPut(chanKey(f)) { Bucket() }
        val person = personKey(f)?.let { state.persons.getOrPut(it) { Bucket() } }
        play(app, actual, kind.app, today)
        play(chan, actual, kind.channel, today)
        if (person != null) play(person, actual, kind.person, today)
        if (explicit) for (b in listOfNotNull(chan, person)) if (actual > 0.5) b.pos++ else b.neg++
    }

    private fun trim(list: MutableList<Int>) {
        while (list.size > LATENCY_KEEP) list.removeAt(0)
    }

    /** Counts an open on the channel and the person, and records how soon after posting it happened. */
    private fun recordOpen(f: Features, postTimeMs: Long, nowMs: Long) {
        val minutes = ((nowMs - postTimeMs) / 60_000L).coerceIn(0L, 1440L).toInt()
        state.channels[chanKey(f)]?.let { it.opens++ }
        personKey(f)?.let { state.persons[it] }?.let {
            it.opens++
            it.latencyMin += minutes
            trim(it.latencyMin)
        }
        state.opened++
    }

    /** The person opened it, in Gnomon or from the shade. */
    @Synchronized
    fun onOpen(n: NotifInfo, nowMs: Long) {
        val f = featuresOf(n)
        val t = tracked[n.key]
        if (t?.opened == true) return
        t?.opened = true
        learn(f, 1.0, Kind.OPEN, explicit = false)
        recordOpen(f, n.postTimeMs, nowMs)
        persist()
    }

    @Synchronized
    fun onSwipe(n: NotifInfo) {
        learn(featuresOf(n), 0.0, Kind.SWIPE, explicit = false)
        persist()
    }

    @Synchronized
    fun onExpire(n: NotifInfo) {
        learn(featuresOf(n), 0.0, Kind.EXPIRE, explicit = false)
        persist()
    }

    /** "Not important": a strong negative for this channel (and person). It also withdraws an Always show pin. */
    @Synchronized
    fun notImportant(n: NotifInfo) {
        val f = featuresOf(n)
        learn(f, 0.0, Kind.EXPLICIT, explicit = true)
        state.alwaysPins -= chanKey(f)
        state.taught++
        persist()
    }

    /** "Always show": a strong positive and a pin on this channel. */
    @Synchronized
    fun alwaysShow(n: NotifInfo) {
        val f = featuresOf(n)
        learn(f, 1.0, Kind.EXPLICIT, explicit = true)
        state.alwaysPins += chanKey(f)
        state.taught++
        persist()
    }

    @Synchronized
    fun markInner(n: NotifInfo) {
        val key = innerKey(featuresOf(n)) ?: return
        state.innerPins += key
        state.taught++
        persist()
    }

    @Synchronized
    fun unmarkInner(n: NotifInfo) {
        val key = innerKey(featuresOf(n)) ?: return
        state.innerPins -= key
        persist()
    }

    /** A removal reported by the system, for a notification the listener saw posted. Unknown keys are ignored. */
    @Synchronized
    fun removed(key: String, reason: Int, nowMs: Long) {
        val t = tracked.remove(key) ?: return
        if (t.opened) return
        val f = t.features
        when (reason) {
            REASON_CLICK -> {
                learn(f, 1.0, Kind.OPEN, explicit = false)
                recordOpen(f, f.postTimeMs, nowMs)
            }
            REASON_CANCEL -> learn(f, 0.0, Kind.SWIPE, explicit = false)
            REASON_TIMEOUT -> learn(f, 0.0, Kind.EXPIRE, explicit = false)
            else -> return
        }
        persist()
    }

    /** Called with the full active list each time it changes: tracks new notifications and drops gone ones. */
    @Synchronized
    fun observePosted(items: List<NotifInfo>, nowMs: Long) {
        tracked.keys.retainAll(items.map { it.key }.toSet())
        for (n in items) {
            if (n.key in tracked || isStructural(n)) continue
            val f = featuresOf(n)
            tracked[n.key] = Tracked(f)
            state.channels.getOrPut(chanKey(f)) { Bucket() }.seen++
            personKey(f)?.let { state.persons.getOrPut(it) { Bucket() }.seen++ }
        }
    }

    /** Counts a notification as shown once, the first time it is on the needs-you list. */
    @Synchronized
    fun noteSurfaced(keys: Collection<String>) {
        var changed = false
        for (k in keys) {
            val t = tracked[k] ?: continue
            if (!t.surfaced) {
                t.surfaced = true
                state.shown++
                changed = true
            }
        }
        if (changed) persist()
    }

    // ---- review, undo, reset -------------------------------------------------------------------------------

    fun counters(): Counters = Counters(state.shown, state.opened, state.taught)

    fun saltHex(): String = state.salt.joinToString("") { "%02x".format(Locale.ROOT, it.toInt() and 0xff) }

    fun saltBytes(): ByteArray = state.salt.copyOf()

    @Synchronized
    fun summary(): LearnedSummary {
        val out = mutableListOf<LearnedEntry>()
        for (k in state.alwaysPins) {
            val (pkg, channel) = k.split(SEP, limit = 2)
            out += LearnedEntry(EntryKind.ALWAYS_SHOW, pkg, channel, null, 1)
        }
        for (k in state.innerPins) {
            val (pkg, hash) = k.split(SEP, limit = 2)
            out += LearnedEntry(EntryKind.INNER_CIRCLE, pkg, "", hash, 1)
        }
        for ((k, b) in state.channels) {
            if (b.neg > 0 && k !in state.alwaysPins) {
                val (pkg, channel) = k.split(SEP, limit = 2)
                out += LearnedEntry(EntryKind.NOT_IMPORTANT, pkg, channel, null, b.neg)
            }
        }
        return LearnedSummary(out)
    }

    /** Takes back one line of what was learned: a pin goes, a taught channel returns to its prior. */
    @Synchronized
    fun undo(e: LearnedEntry) {
        when (e.kind) {
            EntryKind.ALWAYS_SHOW -> state.alwaysPins -= clean(e.pkg) + SEP + clean(e.channel)
            EntryKind.INNER_CIRCLE -> state.innerPins -= clean(e.pkg) + SEP + e.person.orEmpty()
            EntryKind.NOT_IMPORTANT -> {
                val key = clean(e.pkg) + SEP + clean(e.channel)
                state.channels.remove(key)
                state.persons.keys.removeAll { it.startsWith(key + SEP) }
            }
        }
        persist()
    }

    /** Forgets everything, deletes the file and starts a new salt. */
    @Synchronized
    fun reset() {
        tracked.clear()
        store.wipe()
        state = store.load()
    }

    /** Writes the state; called after each change. A store that cannot write keeps working in memory. */
    @Synchronized
    fun persist() {
        store.save(state)
    }

    companion object {
        /** A learner that keeps nothing on disk: the default for tests and the start of a process. */
        fun cold(hints: ChannelHints = ChannelHints.NONE): Learner = Learner(LearnerStore.inMemory(), hints)

        /** Android's removal reasons, as numbers so this class needs no platform import. */
        const val REASON_CLICK = 1
        const val REASON_CANCEL = 2
        const val REASON_TIMEOUT = 19

        private const val SEP = '\u001f'
        private const val DAY_MS = 86_400_000L

        /** How strongly a rating shift moves the prior, in log-odds per natural Elo unit. Tuned on the synthetic corpus. */
        private const val GAIN = 4.0

        /** Extra step for a bucket's first matches. */
        private const val PROVISIONAL = 3.0

        /** One unit of evidence weight is one step of the smallest explicit size. */
        private const val EVIDENCE_UNIT = 8.0
        private const val LATENCY_KEEP = 9
        private val LN10 = ln(10.0)
    }
}
