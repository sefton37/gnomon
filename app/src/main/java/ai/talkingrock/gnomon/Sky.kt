package ai.talkingrock.gnomon

enum class SkyPhase { NIGHT, DAWN, DAY, DUSK }

/** Night before 05:00 and from 21:00, dawn to 09:00, day to 17:00, dusk until 21:00. */
fun skyPhase(minuteOfDay: Int): SkyPhase = when {
    minuteOfDay < 5 * 60 || minuteOfDay >= 21 * 60 -> SkyPhase.NIGHT
    minuteOfDay < 9 * 60 -> SkyPhase.DAWN
    minuteOfDay < 17 * 60 -> SkyPhase.DAY
    else -> SkyPhase.DUSK
}

/** The sky colours: a few stops per phase from the Field Terminal look, plus the ground, sun, moon and stars. */
object SkyPalette {
    private fun rgb(hex: Int): Int = 0xFF000000.toInt() or hex

    private val night = intArrayOf(rgb(0x0B0612), rgb(0x140A1E), rgb(0x24123A), rgb(0x3A1A40))
    private val day = intArrayOf(rgb(0x3B3F8F), rgb(0x6A6FC4), rgb(0xAAA6DC), rgb(0xF6C98C))
    private val glow = intArrayOf(rgb(0x24123A), rgb(0x5A2350), rgb(0xC2452E), rgb(0xF06A2C), rgb(0xFFC35C))

    val RIDGE_FAR = rgb(0x5A2440)
    val RIDGE_NEAR = rgb(0x3A1630)
    val GROUND = rgb(0x241020)
    val FOOT = rgb(0x140A12)
    val CACTUS = rgb(0x1A0B16)
    val CACTUS_FAR = rgb(0x2A1222)
    val SUN_DISC = rgb(0xFFE3A1)
    val MOON_DISC = rgb(0xF6E6CC)
    val STAR = rgb(0xF6E6CC)

    fun stops(phase: SkyPhase): IntArray = when (phase) {
        SkyPhase.NIGHT -> night
        SkyPhase.DAY -> day
        SkyPhase.DAWN, SkyPhase.DUSK -> glow
    }

    /** Every colour a frame can hold. A frame pixel outside this set is a bug. */
    val colors: Set<Int> = buildSet {
        for (p in SkyPhase.values()) addAll(stops(p).toList())
        addAll(listOf(RIDGE_FAR, RIDGE_NEAR, GROUND, FOOT, CACTUS, CACTUS_FAR, SUN_DISC, MOON_DISC, STAR))
    }
}

private val BAYER4 = arrayOf(
    intArrayOf(0, 8, 2, 10),
    intArrayOf(12, 4, 14, 6),
    intArrayOf(3, 11, 1, 9),
    intArrayOf(15, 7, 13, 5),
)

private fun rand(seed: Int): () -> Double {
    var s = seed.toLong()
    return { s = (s * 16807L) % 2147483647L; (s - 1) / 2147483646.0 }
}

/**
 * One dithered sky frame, [width] by [height] logical pixels as ARGB ints, for the time of day.
 * Ordered 4 by 4 dithering between the phase's colour stops, then sun or moon, stars, two ridges, ground and cacti.
 * Deterministic: the same arguments always give the same pixels. The screen scales it up with nearest-neighbour.
 */
fun skyFrame(width: Int, height: Int, minuteOfDay: Int): IntArray {
    val px = IntArray(width * height)
    val phase = skyPhase(minuteOfDay)
    val stops = SkyPalette.stops(phase)
    val skyEnd = (height * 0.80).toInt().coerceIn(2, height)

    // Dithered bands from the top stop down to the horizon.
    val segs = stops.size - 1
    for (y in 0 until skyEnd) {
        val pos = y.toDouble() / (skyEnd - 1).coerceAtLeast(1) * segs
        val seg = pos.toInt().coerceAtMost(segs - 1)
        val t = pos - seg
        for (x in 0 until width) {
            val threshold = (BAYER4[y and 3][x and 3] + 0.5) / 16.0
            px[y * width + x] = if (t > threshold) stops[seg + 1] else stops[seg]
        }
    }

    // Sun by day and dusk, moon by night; it travels from the left edge toward the right across the day.
    val frac = ((minuteOfDay - 5 * 60) / (16.0 * 60.0)).coerceIn(0.0, 1.0)
    val night = phase == SkyPhase.NIGHT
    val cx = if (night) (width * (0.25 + 0.5 * (((minuteOfDay + 180) % 1440) / 1440.0))).toInt() else (width * (0.12 + 0.76 * frac)).toInt()
    val cy = when (phase) {
        SkyPhase.NIGHT -> (height * 0.12).toInt()
        SkyPhase.DAY -> (height * 0.17).toInt()
        else -> (height * 0.66).toInt()
    }
    val r = maxOf(3, width / 14)
    val disc = if (night) SkyPalette.MOON_DISC else SkyPalette.SUN_DISC
    for (dy in -r..r) for (dx in -r..r) {
        val x = cx + dx
        val y = cy + dy
        if (dx * dx + dy * dy <= r * r && x in 0 until width && y in 0 until skyEnd) px[y * width + x] = disc
    }
    if (night) {
        val next = rand(7)
        repeat(width * height / 400 + 8) {
            val x = (next() * width).toInt().coerceIn(0, width - 1)
            val y = (next() * height * 0.5).toInt().coerceIn(0, skyEnd - 1)
            if (px[y * width + x] != disc) px[y * width + x] = SkyPalette.STAR
        }
    }

    // Two ridges, a dithered ground edge, the ground, and a few cacti.
    fun ridge(base: Double, amp: Double, color: Int, seed: Int, rough: Double) {
        val next = rand(seed)
        var y = base * height
        for (x in 0 until width) {
            y += (next() - 0.5) * rough
            y = y.coerceIn(base * height - amp * height, base * height + amp * height * 0.3)
            for (yy in y.toInt().coerceAtLeast(0) until height) px[yy * width + x] = color
        }
    }
    ridge(0.73, 0.10, SkyPalette.RIDGE_FAR, 11, 2.4)
    ridge(0.80, 0.06, SkyPalette.RIDGE_NEAR, 5, 1.8)
    val groundTop = (height * 0.845).toInt()
    for (y in groundTop until height) for (x in 0 until width) {
        val threshold = (BAYER4[y and 3][x and 3] + 0.5) / 16.0
        val t = (y - groundTop).toDouble() / (height * 0.05).coerceAtLeast(1.0)
        px[y * width + x] = if (t > threshold) SkyPalette.GROUND else SkyPalette.RIDGE_NEAR
    }
    val footTop = (height * 0.95).toInt()
    for (y in footTop until height) for (x in 0 until width) px[y * width + x] = SkyPalette.FOOT

    fun cactus(x: Int, y: Int, h: Int, color: Int) {
        fun put(xx: Int, yy: Int) { if (xx in 0 until width && yy in 0 until height) px[yy * width + xx] = color }
        for (i in 0 until h) { put(x, y - i); put(x + 1, y - i) }
        for (i in 0..3) put(x - 2, y - h + 3 + i)
        put(x - 1, y - h + 6); put(x - 2, y - h + 6)
        for (i in 0..4) put(x + 3, y - h + 2 + i)
        put(x + 2, y - h + 6)
    }
    cactus(width * 14 / 100, (height * 0.90).toInt(), maxOf(6, height / 15), SkyPalette.CACTUS)
    cactus(width * 82 / 100, (height * 0.93).toInt(), maxOf(8, height / 11), SkyPalette.CACTUS)
    cactus(width * 52 / 100, (height * 0.88).toInt(), maxOf(4, height / 25), SkyPalette.CACTUS_FAR)
    return px
}
