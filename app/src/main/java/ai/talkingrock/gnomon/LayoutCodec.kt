package ai.talkingrock.gnomon

/**
 * The stored text of a [HomeLayout]: a version line, then one line per occupied cell. In version 2 an "A" line holds a
 * cell number and one component key, and an "F" line a cell number, a folder name and its keys; a cell with no line is
 * empty. Version 1, which older builds wrote, listed the entries in order with no cell number; it is still read, into
 * cells 0 up in that order, and is never written. Fields are separated by a tab, and the characters that would break a
 * line or a field (percent, tab, newline, carriage return) are written as %XX. It is plain Kotlin on purpose: a
 * round-trip test through the stubbed platform JSON classes would pass without proving anything.
 *
 * Reading never throws. Text of an unknown version, or any text that does not parse line by line, loads as an empty
 * layout; the next write replaces it. A cell number that is taken or outside the grid re-seats that entry in the first
 * empty cell, so a damaged line never costs the person an app.
 */
object LayoutCodec {
    private const val VERSION_LINE = "gnomon-layout 2"
    private const val OLD_VERSION_LINE = "gnomon-layout 1"
    private const val FIELD = '\t'
    private const val LINE = '\n'

    fun encode(layout: HomeLayout): String {
        val out = StringBuilder(VERSION_LINE)
        layout.slots.forEachIndexed { cell, slot ->
            when (slot) {
                is Slot.App -> out.append(LINE).append('A').append(FIELD).append(cell).append(FIELD).append(escape(slot.key))
                is Slot.Folder -> {
                    out.append(LINE).append('F').append(FIELD).append(cell).append(FIELD).append(escape(slot.name))
                    for (k in slot.keys) out.append(FIELD).append(escape(k))
                }
                null -> Unit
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
        return when (lines[0]) {
            VERSION_LINE -> parseCells(lines.drop(1))
            OLD_VERSION_LINE -> parseOrdered(lines.drop(1))
            else -> HomeLayout()
        }
    }

    /** Version 1: one entry per line, in page order. */
    private fun parseOrdered(lines: List<String>): HomeLayout {
        val slots = ArrayList<Slot>()
        for (line in lines) {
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
        return HomeLayout.packed(slots)
    }

    /** Version 2: one entry per line, each with its cell. */
    private fun parseCells(lines: List<String>): HomeLayout {
        val seated = arrayOfNulls<Slot>(GridCells.COUNT)
        val homeless = ArrayList<Slot>()
        for (line in lines) {
            val f = line.split(FIELD)
            val slot: Slot
            val cell: Int
            when (f[0]) {
                "A" -> {
                    if (f.size != 3) return HomeLayout()
                    cell = f[1].toInt()
                    slot = Slot.App(unescape(f[2]))
                }
                "F" -> {
                    if (f.size < 4) return HomeLayout()
                    cell = f[1].toInt()
                    slot = Slot.Folder(unescape(f[2]), f.drop(3).map { unescape(it) })
                }
                else -> return HomeLayout()
            }
            if (GridCells.valid(cell) && seated[cell] == null) seated[cell] = slot else homeless += slot
        }
        // Entries whose cell was taken or outside the grid take the first empty cells, in file order.
        var next = 0
        for (slot in homeless) {
            while (next < GridCells.COUNT && seated[next] != null) next++
            if (next < GridCells.COUNT) seated[next] = slot
        }
        return HomeLayout(seated.toList()).normalized()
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
