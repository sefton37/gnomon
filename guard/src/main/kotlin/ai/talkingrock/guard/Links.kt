package ai.talkingrock.guard

internal enum class LinkClass { NONE, SHORTENER, LOOKALIKE_WEAK, LOOKALIKE_STRONG }

/**
 * Links are read by code, not by pattern-pack text: the host name is pulled out of the message, and compared with the
 * pack's brand list by skeleton (lookalike digits and letter pairs folded) and by edit distance.
 */
internal object Links {
    private const val MAX_LINKS = 20
    private val tlds = setOf(
        "com", "net", "org", "info", "xyz", "top", "io", "co", "ke", "id", "bd", "ng", "ly", "me", "link", "click", "live",
        "shop", "site", "online", "app", "ai", "gl", "cc", "to", "tk", "ml", "ga", "cf", "gq", "biz", "us", "uk", "in", "tz",
        "ug", "za", "example", "test", "invalid", "icu", "vip", "club", "work", "support", "help", "page", "ws", "su", "ru",
    )
    private val secondLevel = setOf("co", "com", "org", "net", "ac", "go", "or", "gov", "edu", "sch", "web")

    /** Host names found in [basic] text (confusable folding must NOT have been applied: scripts are compared here). */
    fun hosts(basic: String): List<Pair<String, Boolean>> {
        val out = ArrayList<Pair<String, Boolean>>()
        val pieces = basic.split(' ', '\n', '\t', '<', '>', '"', '\'', '(', ')', '[', ']', ',', ';')
        for (raw in pieces) {
            if (out.size >= MAX_LINKS) break
            val p = raw.trim('.', ':', '!', '?', '*', '_', '-')
            if (p.length < 4 || p.length > 600) continue
            val explicit = p.startsWith("http://") || p.startsWith("https://") || p.startsWith("www.")
            val rest = p.removePrefix("https://").removePrefix("http://")
            val slash = rest.indexOfFirst { it == '/' || it == '?' || it == '#' }
            val authority = if (slash >= 0) rest.substring(0, slash) else rest
            val at = authority.lastIndexOf('@')
            val userinfoDotted = at >= 0 && authority.substring(0, at).contains('.')
            val hostPort = if (at >= 0) authority.substring(at + 1) else authority
            val host = hostPort.substringBefore(':').trim('.')
            if (!plausibleHost(host)) continue
            val tld = host.substringAfterLast('.')
            if (!explicit && slash < 0 && tld !in tlds) continue
            if (!explicit && slash >= 0 && tld !in tlds && tld.length > 6) continue
            out.add(host to userinfoDotted)
        }
        return out
    }

    private fun plausibleHost(h: String): Boolean {
        if (h.length < 4 || h.length > 253 || !h.contains('.')) return false
        val labels = h.split('.')
        if (labels.any { it.isEmpty() || it.length > 63 }) return false
        val tld = labels.last()
        if (tld.length < 2 || !tld.all { Character.isLetter(it.code) || it == '-' || it.isDigit() } || tld.any { it.isDigit() } && !tld.startsWith("xn--")) return false
        return labels.all { l -> l.all { Character.isLetterOrDigit(it.code) || it == '-' } }
    }

    private fun registrable(labels: List<String>): List<String> {
        val n = labels.size
        if (n >= 3 && labels[n - 1].length == 2 && labels[n - 2] in secondLevel) return labels.takeLast(3)
        return labels.takeLast(2)
    }

    /** Skeleton variants of a label: lookalike digits and symbols and letter pairs folded to the letters they imitate. */
    private fun skeletons(label: String): List<String> {
        fun fold(oneAs: Char): String {
            val sb = StringBuilder(label.length)
            for (c in label) {
                sb.append(
                    when (c) {
                        '0' -> 'o'
                        '1' -> oneAs
                        '3' -> 'e'
                        '5' -> 's'
                        '@' -> 'a'
                        '$' -> 's'
                        else -> c
                    },
                )
            }
            return sb.toString().replace("rn", "m").replace("vv", "w")
        }
        return listOf(fold('l'), fold('i'))
    }

    private fun distanceAtMost(a: String, b: String, limit: Int): Boolean {
        if (kotlin.math.abs(a.length - b.length) > limit) return false
        var prev = IntArray(b.length + 1) { it }
        for (i in 1..a.length) {
            val cur = IntArray(b.length + 1)
            cur[0] = i
            for (j in 1..b.length) {
                cur[j] = minOf(prev[j] + 1, cur[j - 1] + 1, prev[j - 1] + if (a[i - 1] == b[j - 1]) 0 else 1)
            }
            prev = cur
        }
        return prev[b.length] <= limit
    }

    private fun scriptsIn(label: String): Int {
        var latin = false
        var other = false
        for (c in label) {
            if (!Character.isLetter(c.code)) continue
            if (c in 'a'..'z') latin = true else other = true
        }
        return (if (latin) 1 else 0) + (if (other) 1 else 0)
    }

    fun classify(host: String, userinfoDotted: Boolean, pack: Pack): LinkClass {
        val labels = host.split('.')
        val reg = registrable(labels)
        val regDomain = reg.joinToString(".")
        for (b in pack.brands) {
            for (d in b.domains) if (host == d || host.endsWith(".$d")) return LinkClass.NONE
        }
        if (host in pack.shorteners || regDomain in pack.shorteners) return LinkClass.SHORTENER
        var best = LinkClass.NONE
        if (userinfoDotted) best = LinkClass.LOOKALIKE_STRONG
        val core = reg.first()
        val prefix = labels.subList(0, labels.size - reg.size)
        for (b in pack.brands) {
            val bl = b.label
            if (core == bl) continue
            val hit = skeletons(core).contains(bl) ||
                (bl.length >= 5 && distanceAtMost(core, bl, if (bl.length >= 9) 2 else 1)) ||
                (bl.length >= 5 && core.contains(bl)) ||
                (core.contains('-') && core.split('-').any { seg -> seg == bl || skeletons(seg).contains(bl) }) ||
                prefix.any { it == bl }
            if (hit) return LinkClass.LOOKALIKE_STRONG
        }
        if (labels.any { it.startsWith("xn--") || scriptsIn(it) > 1 }) best = maxOf(best, LinkClass.LOOKALIKE_WEAK)
        return best
    }
}
