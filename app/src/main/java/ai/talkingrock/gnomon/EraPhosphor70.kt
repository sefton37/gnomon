package ai.talkingrock.gnomon

/**
 * 70s phosphor: a one-bit green-on-black terminal. The sky frame holds exactly two colours, off and lit, shaded by a
 * 4 by 4 ordered dither. The chrome uses four intensity steps of that one green hue. The screen bakes scanlines into
 * the cached bitmap; the only glow is the text shadow under the LED digits.
 */
object EraPhosphor70 : Era {
    // Four intensity steps of one green hue, darkest first.
    private val STEP0 = argb(0x000A03)
    private val STEP1 = argb(0x00380F)
    private val STEP2 = argb(0x009629)
    private val STEP3 = argb(0x00FF46)

    val OFF = STEP0
    val LIT = STEP3

    override val id = "phosphor70"
    override val label = "70s PHOSPHOR"
    override val years = "1970s"
    override val palette: IntArray = intArrayOf(OFF, LIT)
    override val depth = depthLine(1, palette.size)
    override val columns = 48

    override val tokens: Map<String, Int> = linkedMapOf(
        "bg" to STEP0, "panel" to STEP0, "over" to STEP1, "rule" to STEP2, "fg" to STEP3, "dim" to STEP2,
        "sun" to STEP3, "ember" to STEP3, "lav" to STEP2, "sage" to STEP2, "coral" to STEP3,
    )

    override val chrome = Chrome(
        border = BorderStyle.SINGLE,
        borderDp = 1,
        title = TitleStyle.INVERSE_TAB,
        button = ButtonStyle.FLAT_INVERSE,
        panelAlpha = 1.0f,
        scanlines = true,
        font = FontTreatment.DOT_MATRIX,
        shadow = STEP1,
    )

    override fun sky(width: Int, height: Int, minuteOfDay: Int): IntArray {
        val px = IntArray(width * height) { OFF }
        val phase = skyPhase(minuteOfDay)
        val skyEnd = (height * 0.80).toInt().coerceIn(minOf(2, height), height)

        // Sky: lit density grows toward the horizon (slowly at first, so the top stays clear for the clock), dithered.
        val (top, bottom) = when (phase) {
            SkyPhase.NIGHT -> 0.0 to 0.06
            SkyPhase.DAWN, SkyPhase.DUSK -> 0.05 to 0.70
            SkyPhase.DAY -> 0.02 to 0.30
        }
        for (y in 0 until skyEnd) {
            val t = y.toDouble() / (skyEnd - 1).coerceAtLeast(1)
            val density = top + (bottom - top) * t * t
            for (x in 0 until width) {
                if (density > (ERA_BAYER4[y and 3][x and 3] + 0.5) / 16.0) px[y * width + x] = LIT
            }
        }

        // The sun is a lit disc; the moon is a lit disc with a bite taken out of it.
        val body = skyBody(width, height, minuteOfDay)
        val r = maxOf(3, width / 12)
        fillDisc(px, width, skyEnd, body.cx, body.cy, r, LIT)
        if (body.night) {
            fillDisc(px, width, skyEnd, body.cx + r / 2 + 1, body.cy - r / 3, r * 4 / 5, OFF)
            val next = lcg(7)
            repeat(width * height / 400 + 8) {
                val x = (next() * width).toInt().coerceIn(0, width - 1)
                val y = (next() * height * 0.5).toInt().coerceIn(0, skyEnd - 1)
                if (px[y * width + x] == OFF && (x - body.cx) * (x - body.cx) + (y - body.cy) * (y - body.cy) > r * r * 2) px[y * width + x] = LIT
            }
        }

        paintLand(px, width, height)
        return px
    }

    /** Two ridges, ground speckle, the foreground line and cacti: the same in every sky. */
    private fun paintLand(px: IntArray, width: Int, height: Int) {
        // Two ridges: a lit edge over a sparse fill, then a dark silhouette with its own lit edge.
        val far = ridgeTops(width, height, 0.73, 0.10, 11, 2.4)
        val near = ridgeTops(width, height, 0.80, 0.06, 5, 1.8)
        for (x in 0 until width) {
            for (y in far[x] until height) {
                px[y * width + x] = if (y == far[x] || 0.28 > (ERA_BAYER4[y and 3][x and 3] + 0.5) / 16.0) LIT else OFF
            }
            for (y in near[x] until height) px[y * width + x] = if (y == near[x]) LIT else OFF
        }
        // Ground: sparse speckle, and one lit line where the foreground starts.
        val groundTop = (height * 0.845).toInt()
        for (y in groundTop until height) for (x in 0 until width) {
            if (0.14 > (ERA_BAYER4[(y + 2) and 3][(x + 1) and 3] + 0.5) / 16.0 && (x + y) % 3 == 0) px[y * width + x] = LIT
        }
        val footTop = (height * 0.95).toInt()
        for (x in 0 until width) px[footTop.coerceAtMost(height - 1) * width + x] = LIT

        fun cactus(x: Int, y: Int, h: Int) = cactusCells(x, y, h) { xx, yy ->
            if (xx in 0 until width && yy in 0 until height) px[yy * width + xx] = LIT
        }
        cactus(width * 14 / 100, (height * 0.90).toInt(), maxOf(6, height / 15))
        cactus(width * 82 / 100, (height * 0.93).toInt(), maxOf(8, height / 11))
        cactus(width * 52 / 100, (height * 0.88).toInt(), maxOf(4, height / 25))
    }

    // Lit-dot density at the top and at the horizon, per band: more light low in the sky as the sun nears the horizon.
    private fun density(band: SkyBand): Pair<Double, Double> = when (band) {
        SkyBand.NIGHT -> 0.0 to 0.06
        SkyBand.ASTRONOMICAL -> 0.0 to 0.14
        SkyBand.NAUTICAL -> 0.03 to 0.38
        SkyBand.CIVIL -> 0.05 to 0.70
        SkyBand.GOLDEN -> 0.04 to 0.50
        SkyBand.DAY -> 0.02 to 0.30
    }

    /** The real sky: a lit disc for the sun, only the lit pixels of the moon, dithered bands by solar elevation. */
    override fun skyReal(width: Int, height: Int, scene: SkyScene): IntArray {
        val px = IntArray(width * height) { OFF }
        val skyEnd = (height * 0.80).toInt().coerceIn(minOf(2, height), height)
        val (top, bottom) = density(scene.band)
        for (y in 0 until skyEnd) {
            val t = y.toDouble() / (skyEnd - 1).coerceAtLeast(1)
            val d = top + (bottom - top) * t * t
            for (x in 0 until width) if (d > (ERA_BAYER4[y and 3][x and 3] + 0.5) / 16.0) px[y * width + x] = LIT
        }
        val r = maxOf(3, width / 12)
        SkyReal.drawSun(px, width, height, skyEnd, scene, r) { _, _ -> LIT }
        SkyReal.drawMoon(px, width, height, skyEnd, scene, r) { _, _ -> LIT }
        if (SkyReal.starsShown(scene)) {
            val moonAt = SkyReal.moonCell(width, height, scene)
            val next = lcg(7)
            repeat(width * height / 400 + 8) {
                val x = (next() * width).toInt().coerceIn(0, width - 1)
                val y = (next() * height * 0.5).toInt().coerceIn(0, skyEnd - 1)
                val clear = moonAt == null || (x - moonAt[0]) * (x - moonAt[0]) + (y - moonAt[1]) * (y - moonAt[1]) > r * r * 2
                if (px[y * width + x] == OFF && clear) px[y * width + x] = LIT
            }
        }
        paintLand(px, width, height)
        return px
    }
}
