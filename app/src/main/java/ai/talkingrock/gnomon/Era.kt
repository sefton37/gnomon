package ai.talkingrock.gnomon

import kotlin.math.ceil
import kotlin.math.roundToInt

/** How a pane or bar is outlined. */
enum class BorderStyle { SINGLE, DOUBLE, CHUNKY }

/** Where a pane's title sits: a tab inset on the border, the same tab in inverse colours, or a bar across the top. */
enum class TitleStyle { INSET_TAB, INVERSE_TAB, FULL_BAR }

/** A button either casts a hard shadow, is a flat inverse block, or is a block with its own outline. */
enum class ButtonStyle { HARD_SHADOW, FLAT_INVERSE, OUTLINED }

/** How the one drawn-in-repo pixel font is painted: LED squares, round dots, touching cells or doubled-wide cells. */
enum class FontTreatment { LED_SQUARES, DOT_MATRIX, TOUCHING, BOLD_DOUBLED }

/** Everything an era says about chrome. No text lives here: the only words an era owns are on [Era]. */
class Chrome(
    val border: BorderStyle,
    val borderDp: Int,
    val title: TitleStyle,
    val button: ButtonStyle,
    val panelAlpha: Float,
    val scanlines: Boolean,
    val font: FontTreatment,
    val shadow: Int,
)

/**
 * A computing era: a palette, a sky renderer and the chrome the screens wear. An era is data plus pure functions;
 * nothing here reads the clock or a random source, so the same arguments always give the same pixels.
 */
interface Era {
    /** Stable storage key. Never renamed once shipped. */
    val id: String
    val label: String
    val years: String

    /** The depth line shown in the picker, built from the palette so the number is true. */
    val depth: String

    /** Every colour a sky frame can hold. */
    val palette: IntArray

    /** Logical sky width in pixels; the screen scales it by a whole number. */
    val columns: Int

    /** The eleven Theme colours. */
    val tokens: Map<String, Int>
    val chrome: Chrome

    /** Cache key of the sky for this minute of the day: a ten-minute step, so a day holds at most 144 frames. */
    fun frameKey(minuteOfDay: Int): Int = minuteOfDay.coerceIn(0, 1439) / 10 * 10

    /** One sky frame, [width] by [height] ARGB ints, for the time of day. */
    fun sky(width: Int, height: Int, minuteOfDay: Int): IntArray

    /**
     * One sky frame for a real sun and moon: the sky bands, the sun disc and the lit part of the moon follow [scene],
     * drawn in this era's palette and style. The landscape is the era's own.
     */
    fun skyReal(width: Int, height: Int, scene: SkyScene): IntArray
}

object Eras {
    /** The picker order: oldest first. */
    val all: List<Era> = listOf(EraPhosphor70, EraHome4, EraConsole8, EraField16)

    val default: Era get() = EraField16

    /** The era for a stored id. A pure function of that one string; anything unknown is the default. */
    fun resolve(storedId: String?): Era = all.firstOrNull { it.id == storedId } ?: default
}

internal fun depthLine(bits: Int, colours: Int): String = "$bits-bit, $colours colours"

internal fun argb(hex: Int): Int = 0xFF000000.toInt() or hex

/** The logical grid for a screen: whole-number cell size, and enough columns and rows to cover the screen. */
class SkyGrid(val cell: Int, val cols: Int, val rows: Int)

fun skyGrid(era: Era, widthPx: Int, heightPx: Int): SkyGrid {
    val cell = (widthPx / era.columns.toFloat()).roundToInt().coerceAtLeast(1)
    return SkyGrid(cell, ceil(widthPx / cell.toFloat()).toInt(), ceil(heightPx / cell.toFloat()).toInt())
}

/**
 * A small least-recently-used cache of finished frames. [builds] counts how many frames were actually drawn and
 * [astroRuns] how many of them ran the astronomy: the sun and moon are computed on a cache miss and nowhere else.
 */
class EraFrameCache(private val capacity: Int = 3) {
    private data class Key(val era: String, val width: Int, val height: Int, val step: Int, val place: String?, val day: Long)

    var builds = 0
        private set
    var astroRuns = 0
        private set
    private val frames = object : LinkedHashMap<Key, IntArray>(8, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Key, IntArray>): Boolean = size > capacity
    }

    /** The clock-mapped sky (the first phase's), used when no place resolves. */
    fun frame(era: Era, width: Int, height: Int, minuteOfDay: Int): IntArray {
        val step = era.frameKey(minuteOfDay)
        val key = Key(era.id, width, height, step, null, 0L)
        frames[key]?.let { return it }
        builds++
        return era.sky(width, height, step).also { frames[key] = it }
    }

    /**
     * The sky for [moment]. With a [place] it is the real sky, keyed by era, size, place, date and the ten-minute step,
     * so a day holds at most 144 frames; without one it is the clock-mapped fallback.
     */
    fun frame(era: Era, width: Int, height: Int, moment: SkyMoment, place: Place?): IntArray {
        if (place == null) return frame(era, width, height, moment.minuteOfDay)
        val step = era.frameKey(moment.minuteOfDay)
        val key = Key(era.id, width, height, step, place.key, moment.localDay)
        frames[key]?.let { return it }
        builds++
        astroRuns++
        // The sun and moon are drawn for the start of the step, so every instant in a step shares one frame.
        val stepStart = moment.utcMillis - (moment.minuteOfDay - step) * 60_000L - Math.floorMod(moment.utcMillis, 60_000L)
        return era.skyReal(width, height, SkyScene.at(place, stepStart)).also { frames[key] = it }
    }
}

/** Each row is drawn twice and the second copy is darker: a baked scanline. Returns [width] by 2 x [height]. */
fun bakeScanlines(frame: IntArray, width: Int, height: Int): IntArray {
    val out = IntArray(width * height * 2)
    for (y in 0 until height) for (x in 0 until width) {
        val c = frame[y * width + x]
        out[(2 * y) * width + x] = c
        out[(2 * y + 1) * width + x] = darken(c)
    }
    return out
}

/** Three fifths of each channel. Black stays black. */
internal fun darken(c: Int): Int {
    val r = ((c shr 16) and 0xFF) * 3 / 5
    val g = ((c shr 8) and 0xFF) * 3 / 5
    val b = (c and 0xFF) * 3 / 5
    return (c and 0xFF000000.toInt()) or (r shl 16) or (g shl 8) or b
}

// ---- shared sky helpers: the P1 time-of-day mapping and scene geometry, used by every era ----

internal val ERA_BAYER4 = arrayOf(
    intArrayOf(0, 8, 2, 10),
    intArrayOf(12, 4, 14, 6),
    intArrayOf(3, 11, 1, 9),
    intArrayOf(15, 7, 13, 5),
)

/** A small deterministic generator in [0, 1): the same seed gives the same sequence. */
internal fun lcg(seed: Int): () -> Double {
    var s = seed.toLong()
    return { s = (s * 16807L) % 2147483647L; (s - 1) / 2147483646.0 }
}

/** Where the sun or moon sits for a time of day: the P1 mapping, the same in every era. */
internal class SkyBody(val cx: Int, val cy: Int, val night: Boolean)

internal fun skyBody(width: Int, height: Int, minuteOfDay: Int): SkyBody {
    val phase = skyPhase(minuteOfDay)
    val frac = ((minuteOfDay - 5 * 60) / (16.0 * 60.0)).coerceIn(0.0, 1.0)
    val night = phase == SkyPhase.NIGHT
    val cx = if (night) (width * (0.25 + 0.5 * (((minuteOfDay + 180) % 1440) / 1440.0))).toInt() else (width * (0.12 + 0.76 * frac)).toInt()
    val cy = when (phase) {
        SkyPhase.NIGHT -> (height * 0.12).toInt()
        SkyPhase.DAY -> (height * 0.17).toInt()
        else -> (height * 0.66).toInt()
    }
    return SkyBody(cx, cy, night)
}

/** The top row of a ridge for every column: a bounded random walk, as in P1. */
internal fun ridgeTops(width: Int, height: Int, base: Double, amp: Double, seed: Int, rough: Double): IntArray {
    val next = lcg(seed)
    var y = base * height
    return IntArray(width) {
        y += (next() - 0.5) * rough
        y = y.coerceIn(base * height - amp * height, base * height + amp * height * 0.3)
        y.toInt().coerceAtLeast(0)
    }
}

/** The P1 cactus outline: [put] is called for every cell of the shape standing at ([x], [y]) with height [h]. */
internal fun cactusCells(x: Int, y: Int, h: Int, put: (Int, Int) -> Unit) {
    for (i in 0 until h) { put(x, y - i); put(x + 1, y - i) }
    for (i in 0..3) put(x - 2, y - h + 3 + i)
    put(x - 1, y - h + 6); put(x - 2, y - h + 6)
    for (i in 0..4) put(x + 3, y - h + 2 + i)
    put(x + 2, y - h + 6)
}

/** Fills the disc of radius [r] around ([cx], [cy]) with [color], clipped to rows above [limit]. */
internal fun fillDisc(px: IntArray, width: Int, limit: Int, cx: Int, cy: Int, r: Int, color: Int) {
    for (dy in -r..r) for (dx in -r..r) {
        val x = cx + dx
        val y = cy + dy
        if (dx * dx + dy * dy <= r * r && x in 0 until width && y in 0 until limit) px[y * width + x] = color
    }
}
