package ai.talkingrock.guard

import java.text.Normalizer

/** One word of the scanned text, with the clause (sentence part) it sits in. */
internal class Tok(val s: String, val clause: Int)

/** [glued] holds each spaced-out letter run joined whole, so a phrase can also be found inside it. */
internal class Scan(val tokens: List<Tok>, val glued: List<String>)

/**
 * Text folding and word scanning. Everything the engine compares, text and pack phrases alike, passes through here,
 * so a trick that changes how a phrase looks (case, width, composed or decomposed marks, zero-width characters,
 * lookalike letters, spaced-out letters) changes it the same way on both sides.
 */
internal object Normalise {
    private val confusable: Map<Char, Char> = mapOf(
        'а' to 'a', 'е' to 'e', 'о' to 'o', 'р' to 'p', 'с' to 'c', 'х' to 'x', 'у' to 'y', 'і' to 'i', 'ј' to 'j',
        'ѕ' to 's', 'ԁ' to 'd', 'ԛ' to 'q', 'ɡ' to 'g', 'ο' to 'o', 'α' to 'a', 'ν' to 'v', 'ρ' to 'p', 'τ' to 't',
        'ι' to 'i', 'κ' to 'k', 'ʏ' to 'y', 'ᴀ' to 'a', 'ɑ' to 'a', 'ɩ' to 'i',
    )

    /** Strip format and control characters and lone surrogates, compose to NFKC, lower-case. Keeps scripts apart. */
    fun basic(raw: String): String {
        val sb = StringBuilder(raw.length)
        var i = 0
        while (i < raw.length) {
            val cp = raw.codePointAt(i)
            i += Character.charCount(cp)
            val type = Character.getType(cp)
            when {
                type == Character.FORMAT.toInt() -> {}
                type == Character.SURROGATE.toInt() || type == Character.UNASSIGNED.toInt() -> sb.append(' ')
                type == Character.CONTROL.toInt() -> if (cp == '\n'.code || cp == '\t'.code) sb.append(' ')
                else -> sb.appendCodePoint(cp)
            }
        }
        return Normalizer.normalize(sb, Normalizer.Form.NFKC).lowercase()
    }

    /** [basic] plus lookalike letters from other scripts mapped to the Latin letter they imitate. */
    fun fold(raw: String): String {
        val b = basic(raw)
        val sb = StringBuilder(b.length)
        for (ch in b) sb.append(confusable[ch] ?: ch)
        return sb.toString()
    }

    private fun isWordCp(cp: Int): Boolean {
        if (Character.isLetterOrDigit(cp)) return true
        val t = Character.getType(cp)
        return t == Character.NON_SPACING_MARK.toInt() || t == Character.COMBINING_SPACING_MARK.toInt() ||
            t == Character.ENCLOSING_MARK.toInt()
    }

    private const val CLAUSE_BREAKS = ".,;:!?()\n\"“”‘।॥—–"
    private const val SPACING_SEPS = " .-_*•·"

    /** Split folded text into words. A run of three or more single letters spread apart is joined back into words. */
    fun scan(folded: String): Scan {
        val words = ArrayList<String>()
        val seps = ArrayList<String>()
        val clauses = ArrayList<Int>()
        val cur = StringBuilder()
        val sep = StringBuilder()
        var clause = 0
        var i = 0
        fun flush() {
            if (cur.isEmpty()) return
            words.add(cur.toString())
            seps.add(sep.toString())
            clauses.add(clause)
            cur.setLength(0)
            sep.setLength(0)
        }
        while (i < folded.length) {
            val cp = folded.codePointAt(i)
            val n = Character.charCount(cp)
            if (isWordCp(cp)) {
                cur.appendCodePoint(cp)
            } else if ((cp == '\''.code || cp == '’'.code || cp == 'ʼ'.code) && cur.isNotEmpty() &&
                i + n < folded.length && isWordCp(folded.codePointAt(i + n))
            ) {
                // an apostrophe inside a word is dropped: don't -> dont
            } else {
                flush()
                sep.appendCodePoint(cp)
                if (cp < 0x10000 && CLAUSE_BREAKS.indexOf(cp.toChar()) >= 0) clause++
            }
            i += n
        }
        flush()
        return collapseSpaced(words, seps, clauses)
    }

    private fun isLatinSingle(w: String) = w.length == 1 && w[0] in 'a'..'z'

    private fun collapseSpaced(words: List<String>, seps: List<String>, clauses: List<Int>): Scan {
        val out = ArrayList<Tok>(words.size)
        val glued = ArrayList<String>()
        var i = 0
        while (i < words.size) {
            if (!isLatinSingle(words[i])) {
                out.add(Tok(words[i], clauses[i]))
                i++
                continue
            }
            var j = i
            while (j + 1 < words.size && isLatinSingle(words[j + 1]) && seps[j + 1].length <= 2 &&
                seps[j + 1].all { SPACING_SEPS.indexOf(it) >= 0 }
            ) j++
            if (j - i + 1 < 3) {
                for (k in i..j) out.add(Tok(words[k], clauses[k]))
                i = j + 1
                continue
            }
            val single = (i + 1..j).map { seps[it] }.filter { it.length == 1 }
            val counts = HashMap<String, Int>()
            for (s in single) counts[s] = (counts[s] ?: 0) + 1
            var dominant: String? = null
            for ((s, c) in counts) if (dominant == null || c > counts[dominant]!!) dominant = s
            val whole = StringBuilder()
            val group = StringBuilder()
            for (k in i..j) {
                val boundary = k > i && (seps[k].length >= 2 || (dominant != null && seps[k] != dominant))
                if (boundary) {
                    out.add(Tok(group.toString(), clauses[k - 1]))
                    group.setLength(0)
                }
                group.append(words[k])
                whole.append(words[k])
            }
            out.add(Tok(group.toString(), clauses[j]))
            glued.add(whole.toString())
            i = j + 1
        }
        return Scan(out, glued)
    }
}
