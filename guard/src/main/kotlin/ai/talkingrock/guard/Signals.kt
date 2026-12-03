package ai.talkingrock.guard

/** What the rules found in one message, before the decision. */
internal class Signals(
    val familyScore: Map<Family, Int>,
    val promoCount: Int,
    val link: LinkClass,
    val shortener: Boolean,
)

/**
 * Phrase matching over scanned words. The grammar is literal words, so the work is linear in the text: each word
 * is looked up once and a phrase is checked only where its first word occurs.
 */
internal object Matcher {
    private const val MAX_SKIP = 3
    private const val NEG_BEFORE_WINDOW = 5
    private const val NEG_AFTER_WINDOW = 2

    /** The pack's entries indexed by first word, built once per pack. */
    class Index(pack: Pack) {
        val byFirst: Map<String, List<Entry>> = pack.entries
            .filter { it.lang in pack.shipped }
            .groupBy { it.words[0]!! }
        val squashed: List<Entry> = pack.entries.filter { it.lang in pack.shipped && it.squashed != null }
        val negBefore = pack.negBefore
        val negAfter = pack.negAfter
    }

    /** Ids of the entries found in the scan. */
    fun match(index: Index, scan: Scan): Set<Entry> {
        val found = LinkedHashSet<Entry>()
        val toks = scan.tokens
        for (p in toks.indices) {
            val cands = index.byFirst[toks[p].s] ?: continue
            for (e in cands) {
                if (e in found) continue
                val end = matchAt(e.words, toks, p)
                if (end < 0) continue
                if (e.neg && negated(index, toks, p, end)) continue
                found.add(e)
            }
        }
        for (g in scan.glued) {
            for (e in index.squashed) if (e !in found && g.contains(e.squashed!!)) found.add(e)
        }
        return found
    }

    /** The index just past the match, or -1. */
    private fun matchAt(words: List<String?>, toks: List<Tok>, start: Int): Int = step(words, 0, toks, start)

    private fun step(words: List<String?>, wi: Int, toks: List<Tok>, ti: Int): Int {
        if (wi == words.size) return ti
        val w = words[wi]
        if (w == SKIP) {
            for (skip in 0..MAX_SKIP) {
                if (ti + skip > toks.size) break
                val r = step(words, wi + 1, toks, ti + skip)
                if (r >= 0) return r
            }
            return -1
        }
        if (ti >= toks.size) return -1
        if (w != null && toks[ti].s != w) return -1
        return step(words, wi + 1, toks, ti + 1)
    }

    private fun negated(index: Index, toks: List<Tok>, start: Int, end: Int): Boolean {
        val clause = toks[start].clause
        var k = start - 1
        while (k >= 0 && start - k <= NEG_BEFORE_WINDOW && toks[k].clause == clause) {
            if (toks[k].s in index.negBefore) return true
            k--
        }
        val lastClause = toks[end - 1].clause
        k = end
        while (k < toks.size && k - end < NEG_AFTER_WINDOW && toks[k].clause == lastClause) {
            if (toks[k].s in index.negAfter) return true
            k++
        }
        return false
    }

    /** Family score: the strongest matched entry, plus one when a second distinct entry corroborates it (at most 3). */
    fun score(found: Set<Entry>): Map<Family, Int> {
        val best = HashMap<Family, Int>()
        val count = HashMap<Family, Int>()
        for (e in found) {
            best[e.family] = maxOf(best[e.family] ?: 0, e.weight)
            count[e.family] = (count[e.family] ?: 0) + 1
        }
        val out = HashMap<Family, Int>()
        for ((f, w) in best) out[f] = if ((count[f] ?: 0) >= 2) minOf(3, w + 1) else w
        return out
    }
}
