package ai.talkingrock.gnomon

/**
 * The stored text of a [HomeLayout]: a version line, then one line per slot. "A" lines hold one component key; "F" lines
 * hold a folder name and its keys. Fields are separated by a tab, and the characters that would break a line or a field
 * (percent, tab, newline, carriage return) are written as %XX. It is plain Kotlin on purpose: a round-trip test through
 * the stubbed platform JSON classes would pass without proving anything.
 *
 * Reading never throws. Text of an unknown version, or any text that does not parse line by line, loads as an empty
 * layout; the next write replaces it.
 */
object LayoutCodec {
    private const val VERSION_LINE = "gnomon-layout 1"
    private const val FIELD = '\t'
    private const val LINE = '\n'

    fun encode(layout: HomeLayout): String {
        val out = StringBuilder(VERSION_LINE)
        for (slot in layout.slots) {
            out.append(LINE)
            when (slot) {
                is Slot.App -> out.append('A').append(FIELD).append(escape(slot.key))
                is Slot.Folder -> {
                    out.append('F').append(FIELD).append(escape(slot.name))
                    for (k in slot.keys) out.append(FIELD).append(escape(k))
                }
            }
        }
        return out.toString()
    }

    fun decode(text: String?): HomeLayout = try {
        parse(text)
    } catch (_: RuntimeException) {
        HomeLayout()
    }

    private fun parse(text: String?): HomeLayout {
        if (text.isNullOrEmpty()) return HomeLayout()
        val lines = text.split(LINE)
        if (lines[0] != VERSION_LINE) return HomeLayout()
        val slots = ArrayList<Slot>()
        for (line in lines.drop(1)) {
            val f = line.split(FIELD)
            when (f[0]) {
                "A" -> {
                    if (f.size != 2) return HomeLayout()
                    slots += Slot.App(unescape(f[1]))
                }
                "F" -> {
                    if (f.size < 3) return HomeLayout()
                    slots += Slot.Folder(unescape(f[1]), f.drop(2).map { unescape(it) })
                }
                else -> return HomeLayout()
            }
        }
        return HomeLayout(slots).normalized()
    }

    private fun escape(s: String): String {
        val out = StringBuilder(s.length)
        for (c in s) {
            when (c) {
                '%' -> out.append("%25")
                '\t' -> out.append("%09")
                '\n' -> out.append("%0A")
                '\r' -> out.append("%0D")
                else -> out.append(c)
            }
        }
        return out.toString()
    }

    /** Throws on a malformed escape; [decode] turns that into an empty layout. */
    private fun unescape(s: String): String {
        val out = StringBuilder(s.length)
        var i = 0
        while (i < s.length) {
            val c = s[i]
            if (c == '%') {
                require(i + 3 <= s.length) { "short escape" }
                out.append(s.substring(i + 1, i + 3).toInt(16).toChar())
                i += 3
            } else {
                out.append(c)
                i++
            }
        }
        return out.toString()
    }
}
