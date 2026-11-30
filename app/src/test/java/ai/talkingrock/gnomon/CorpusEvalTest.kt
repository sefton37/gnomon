package ai.talkingrock.gnomon

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.Locale

/**
 * Replays the synthetic corpus (tools/rank_corpus.py) through the real ranker and scores it: precision at 5, promo
 * leakage and the learning curve, against the first-phase ranker as a negative control. The ground-truth tags are read
 * here only; the ranker never sees them.
 */
class CorpusEvalTest {
    private class Ev(val t: Int, val kind: String, val id: String, val f: List<String>)
    private class Check(val t: Int, val tag: String)
    private class Scenario(val name: String, val flags: Set<String>, val steps: List<Any>)

    private class Tally {
        var num = 0
        var den = 0
        var surfaced = 0
        var promo = 0
        var points = 0
        fun p5(): Double = if (den == 0) 0.0 else num.toDouble() / den
        fun leak(): Double = if (surfaced == 0) 0.0 else promo.toDouble() / surfaced
    }

    private class Result(
        val p5Cold: Double, val leak: Double, val curveGain: Double, val baseLeak: Double, val hits: Int, val flood: String,
        val coldLeak: Int, val hintsOffLeak: Int, val opaqueLeak: Int, val after2Leak: Int,
        val peopleSurfaced: Int, val peopleTotal: Int, val held: Int, val peopleAfterTaps: Int,
    )

    private val base = 1_700_000_000_000L

    private fun file(name: String): File =
        listOf("src/test/resources/rank/$name", "app/src/test/resources/rank/$name").map(::File).first { it.isFile }

    private fun shippedHints(): ChannelHints {
        val f = listOf("src/main/res/raw/channel_hints.txt", "app/src/main/res/raw/channel_hints.txt").map(::File).first { it.isFile }
        return ChannelHints.parse(f.readText(Charsets.UTF_8))
    }

    private fun load(seed: Int): List<Scenario> {
        val out = mutableListOf<Scenario>()
        var name = ""
        var flags = emptySet<String>()
        var steps = mutableListOf<Any>()
        fun flush() {
            if (name.isNotEmpty()) out += Scenario(name, flags, steps)
        }
        for (line in file("corpus-$seed.tsv").readLines(Charsets.UTF_8)) {
            if (line.isBlank() || line.startsWith("#")) continue
            val f = line.split("\t")
            when (f[0]) {
                "S" -> {
                    flush()
                    name = f[1]
                    flags = f[2].split(",").filter { it.isNotEmpty() }.toSet()
                    steps = mutableListOf()
                }
                "E" -> steps += Ev(f[1].toInt(), f[2], f[3], f.drop(4))
                "C" -> steps += Check(f[1].toInt(), f[2])
            }
        }
        flush()
        return out
    }

    private fun orDash(s: String): String? = if (s == "-") null else s

    private fun toInfo(e: Ev): NotifInfo {
        val (pkg, channel, category, importance, flags, sender) = e.f
        val fl = flags.takeIf { it != "-" }.orEmpty()
        val conversation = 'c' in fl
        return NotifInfo(
            key = e.id, packageName = pkg, title = e.f[7], text = e.f[8], postTimeMs = base + e.t * 60_000L,
            category = orDash(category), messaging = 'm' in fl, ongoing = 'o' in fl, groupSummary = 'g' in fl,
            media = 'd' in fl, progress = 'p' in fl, importance = importance.toInt(), canReply = 'r' in fl,
            channelId = orDash(channel), conversation = conversation, ambient = 'a' in fl, sentiment = if ('n' in fl) -1 else 0,
            sender = orDash(sender)?.let { PersonKey.sender(it, null, null, conversation) }, contactLinked = 'k' in fl,
        )
    }

    private operator fun <T> List<T>.component6(): T = this[5]

    /** Replays one scenario; [onCheck] sees the active list, the tags and the learner at every checkpoint. */
    private fun replay(sc: Scenario, learner: Learner, onCheck: (Check, List<NotifInfo>, Map<String, String>) -> Unit) {
        val active = LinkedHashMap<String, NotifInfo>()
        val tags = HashMap<String, String>()
        val ordered = sc.steps.withIndex().sortedWith(compareBy({ stepTime(it.value) }, { it.index })).map { it.value }
        for (s in ordered) {
            if (s is Check) {
                onCheck(s, active.values.toList(), tags)
                continue
            }
            s as Ev
            val now = base + s.t * 60_000L
            when (s.kind) {
                "post" -> {
                    active[s.id] = toInfo(s)
                    tags[s.id] = s.f[6]
                    learner.observePosted(active.values.toList(), now)
                }
                "open" -> active.remove(s.id)?.let { learner.onOpen(it, now); learner.observePosted(active.values.toList(), now) }
                "swipe" -> active.remove(s.id)?.let { learner.onSwipe(it); learner.observePosted(active.values.toList(), now) }
                "expire" -> active.remove(s.id)?.let { learner.onExpire(it); learner.observePosted(active.values.toList(), now) }
                "noimp" -> active[s.id]?.let { learner.notImportant(it) }
                "always" -> active[s.id]?.let { learner.alwaysShow(it) }
                "inner" -> active[s.id]?.let { learner.markInner(it) }
                "gap" -> { active.clear(); learner.observePosted(emptyList(), now) }
            }
        }
    }

    private fun stepTime(s: Any): Int = if (s is Ev) s.t else (s as Check).t

    private fun checkNow(c: Check) = base + c.t * 60_000L

    /** The first-phase ranker, kept here as the negative control: no learning, plain notifications fill the list. */
    private fun firstPhaseTop(active: List<NotifInfo>, now: Long): List<NotifInfo> {
        val quiet = setOf("transport", "progress", "service", "sys", "status", "recommendation", "promo")
        fun eligible(n: NotifInfo) = !n.ongoing && !n.media && !n.progress && !n.groupSummary && n.importance >= 3 && n.category !in quiet
        fun score(n: NotifInfo): Double {
            var s = when {
                n.messaging || n.category == "msg" -> 100.0
                n.category == "call" || n.category == "reminder" || n.category == "alarm" -> 95.0
                n.category == "email" || n.category == "event" -> 60.0
                else -> 40.0
            }
            if (n.canReply) s += 10.0
            s -= minOf(30.0, ((now - n.postTimeMs).coerceAtLeast(0L)) / 3_600_000.0 * 3.0)
            return s
        }
        return active.filter(::eligible).sortedWith(compareByDescending<NotifInfo> { score(it) }.thenBy { it.key }).take(MAX_NEEDS_YOU)
    }

    private fun add(t: Tally, top: List<NotifInfo>, tags: Map<String, String>, active: List<NotifInfo>) {
        val wantedActive = active.count { tags[it.key] == "wanted" && !isStructural(it) }
        if (top.isEmpty() && wantedActive == 0) return
        t.num += top.count { tags[it.key] == "wanted" }
        t.den += minOf(MAX_NEEDS_YOU, maxOf(top.size, wantedActive))
        t.surfaced += top.size
        t.promo += top.count { tags[it.key] == "promo" }
        t.points++
    }

    private fun evaluate(seed: Int): Result {
        val scenarios = load(seed)
        val hints = shippedHints()
        val cold = Tally()
        val base1 = Tally()
        val before = Tally()
        val after = Tally()
        for (sc in scenarios) {
            val learner = Learner.cold(hints)
            replay(sc, learner) { c, active, tags ->
                val now = checkNow(c)
                val top = rankNotifications(active, now, learner).needsYou
                if ("cold" in sc.flags && c.tag == "end") {
                    add(cold, top, tags, active)
                    add(base1, firstPhaseTop(active, now), tags, active)
                }
                if ("learn" in sc.flags && c.tag == "before") add(before, top, tags, active)
                if ("learn" in sc.flags && c.tag == "after") add(after, top, tags, active)
            }
        }
        return flood(scenarios, hints, cold, base1, before, after)
    }

    private class FloodView(val promoSurfaced: Int, val wantedSurfaced: Int, val wantedTotal: Int, val notSurfaced: Int)

    private fun floodView(scenarios: List<Scenario>, name: String, tag: String, hints: ChannelHints): FloodView {
        val sc = scenarios.first { it.name == name }
        var view: FloodView? = null
        val learner = Learner.cold(hints)
        replay(sc, learner) { c, active, tags ->
            if (c.tag == tag) {
                val ds = learner.decideAll(active, checkNow(c))
                view = FloodView(
                    promoSurfaced = ds.count { it.surface && tags[it.item.key] == "promo" },
                    wantedSurfaced = ds.count { it.surface && tags[it.item.key] == "wanted" },
                    wantedTotal = ds.count { tags[it.item.key] == "wanted" },
                    notSurfaced = ds.count { !it.surface },
                )
            }
        }
        return view ?: error("no checkpoint '$tag' in $name")
    }

    private fun flood(scenarios: List<Scenario>, hints: ChannelHints, cold: Tally, base1: Tally, before: Tally, after: Tally): Result {
        val end = floodView(scenarios, "black_friday_flood", "end", hints)
        val off = floodView(scenarios, "black_friday_flood", "end", ChannelHints.NONE)
        val opaque = floodView(scenarios, "flood_opaque_ids", "end", hints)
        val taps = floodView(scenarios, "black_friday_flood", "after2taps", hints)
        val size = scenarios.first { it.name == "black_friday_flood" }.steps.count { it is Ev && it.kind == "post" }
        val line = "FLOOD size=%d cold_leak=%d hints_off_leak=%d opaque_ids_leak=%d after2taps_leak=%d people_surfaced=%d/%d held=%d".format(
            Locale.ROOT, size, end.promoSurfaced, off.promoSurfaced, opaque.promoSurfaced, taps.promoSurfaced,
            end.wantedSurfaced, end.wantedTotal, end.notSurfaced,
        )
        return Result(
            p5Cold = cold.p5(), leak = cold.leak(), curveGain = after.p5() - before.p5(), baseLeak = base1.leak(),
            hits = cold.points + before.points + after.points, flood = line,
            coldLeak = end.promoSurfaced, hintsOffLeak = off.promoSurfaced, opaqueLeak = opaque.promoSurfaced,
            after2Leak = taps.promoSurfaced, peopleSurfaced = end.wantedSurfaced, peopleTotal = end.wantedTotal,
            held = end.notSurfaced, peopleAfterTaps = taps.wantedSurfaced,
        )
    }

    private fun summary(r: Result) = "EVAL_SUMMARY p5_cold=%.3f leak=%.3f curve_gain=%.3f base_leak=%.3f hits=%d".format(
        Locale.ROOT, r.p5Cold, r.leak, r.curveGain, r.baseLeak, r.hits,
    )

    private fun assertBars(seed: Int, r: Result) {
        val why = "seed $seed: ${summary(r)}; ${r.flood}"
        assertTrue("p5 $why", r.p5Cold >= 0.80)
        assertTrue("leak $why", r.leak <= 0.05)
        assertTrue("curve $why", r.curveGain >= 0.15)
        assertTrue("the first-phase ranker must leak on this corpus $why", r.baseLeak >= 0.30)
        assertTrue("hits $why", r.hits > 0)
        assertEquals(why, 0, r.coldLeak + r.hintsOffLeak + r.opaqueLeak + r.after2Leak)
        assertEquals(why, r.peopleTotal, r.peopleSurfaced)
        assertEquals(why, r.peopleTotal, r.peopleAfterTaps)
    }

    @Test
    fun evaluatesTheSelectedSeed() {
        val seed = System.getenv("RANK_SEED")?.toIntOrNull() ?: 11
        val r = evaluate(seed)
        // Written before the bars are asserted, so `make rank-score` shows the numbers even when a bar fails.
        val out = File("build/rank").also { it.mkdirs() }
        File(out, "score-$seed.txt").writeText(summary(r) + "\n" + r.flood + "\n")
        assertBars(seed, r)
    }

    @Test
    fun everySeedMeetsTheBars() {
        for (seed in listOf(11, 23, 37, 41, 59)) assertBars(seed, evaluate(seed))
    }
}
