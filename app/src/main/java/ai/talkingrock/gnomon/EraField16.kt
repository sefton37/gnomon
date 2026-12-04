package ai.talkingrock.gnomon

/**
 * 90s 16-bit: the Field Terminal of the first phase, unchanged. The sky is [skyFrame] itself, so the pixels are
 * byte-identical to the first phase; the 20 colours are the ones that sky can hold.
 */
object EraField16 : Era {
    override val id = "field16"
    override val label = "90s 16-BIT"
    override val years = "1990s"
    override val palette: IntArray = SkyPalette.colors.toIntArray()
    override val depth = depthLine(16, palette.size)
    override val columns = SKY_COLUMNS

    override val tokens: Map<String, Int> = linkedMapOf(
        "bg" to argb(0x140A12), "panel" to argb(0x1F1019), "over" to argb(0x2E1A26), "rule" to argb(0x4A2C40),
        "fg" to argb(0xF6E6CC), "dim" to argb(0xA8949F), "sun" to argb(0xFFC35C), "ember" to argb(0xF06A2C),
        "lav" to argb(0xAAA6DC), "sage" to argb(0x93B07A), "coral" to argb(0xE2503A),
    )

    override val chrome = Chrome(
        border = BorderStyle.SINGLE,
        borderDp = 2,
        title = TitleStyle.INSET_TAB,
        button = ButtonStyle.HARD_SHADOW,
        panelAlpha = 0.86f,
        scanlines = false,
        font = FontTreatment.LED_SQUARES,
        shadow = argb(0x3D2814),
    )

    override fun sky(width: Int, height: Int, minuteOfDay: Int): IntArray = skyFrame(width, height, minuteOfDay)

    // Colour stops per band, top to horizon, all from the existing night, glow and day stops: the era keeps its 20 colours.
    private val NIGHT = SkyPalette.stops(SkyPhase.NIGHT)
    private val GLOW = SkyPalette.stops(SkyPhase.DAWN)
    private val DAY = SkyPalette.stops(SkyPhase.DAY)

    private fun stops(band: SkyBand): IntArray = when (band) {
        SkyBand.NIGHT -> NIGHT
        SkyBand.ASTRONOMICAL -> intArrayOf(NIGHT[1], NIGHT[2], NIGHT[3], GLOW[1])
        SkyBand.NAUTICAL -> intArrayOf(NIGHT[2], NIGHT[3], GLOW[1], GLOW[2])
        SkyBand.CIVIL -> GLOW
        SkyBand.GOLDEN -> intArrayOf(DAY[0], DAY[1], GLOW[3], GLOW[4])
        SkyBand.DAY -> DAY
    }

    /**
     * The real sky: the dithered bands, sun and moon follow [scene]. Every landscape pixel (ridges, ground, foot,
     * cacti) is the first phase's, so the frame differs from [skyFrame] only in the sky.
     */
    override fun skyReal(width: Int, height: Int, scene: SkyScene): IntArray {
        val px = IntArray(width * height)
        val skyEnd = (height * 0.80).toInt().coerceIn(2, height)
        val stops = stops(scene.band)
        val segs = stops.size - 1
        for (y in 0 until skyEnd) {
            val pos = y.toDouble() / (skyEnd - 1).coerceAtLeast(1) * segs
            val seg = pos.toInt().coerceAtMost(segs - 1)
            val t = pos - seg
            for (x in 0 until width) {
                px[y * width + x] = if (t > (ERA_BAYER4[y and 3][x and 3] + 0.5) / 16.0) stops[seg + 1] else stops[seg]
            }
        }
        val r = maxOf(3, width / 14)
        SkyReal.drawSun(px, width, height, skyEnd, scene, r) { _, _ -> SkyPalette.SUN_DISC }
        SkyReal.drawMoon(px, width, height, skyEnd, scene, r) { _, _ -> SkyPalette.MOON_DISC }
        if (SkyReal.starsShown(scene)) {
            val next = lcg(7)
            repeat(width * height / 400 + 8) {
                val x = (next() * width).toInt().coerceIn(0, width - 1)
                val y = (next() * height * 0.5).toInt().coerceIn(0, skyEnd - 1)
                if (px[y * width + x] != SkyPalette.MOON_DISC && px[y * width + x] != SkyPalette.SUN_DISC) px[y * width + x] = SkyPalette.STAR
            }
        }

        val far = ridgeTops(width, height, 0.73, 0.10, 11, 2.4)
        val near = ridgeTops(width, height, 0.80, 0.06, 5, 1.8)
        for (x in 0 until width) {
            for (y in far[x] until height) px[y * width + x] = SkyPalette.RIDGE_FAR
            for (y in near[x] until height) px[y * width + x] = SkyPalette.RIDGE_NEAR
        }
        val groundTop = (height * 0.845).toInt()
        for (y in groundTop until height) for (x in 0 until width) {
            val t = (y - groundTop).toDouble() / (height * 0.05).coerceAtLeast(1.0)
            px[y * width + x] = if (t > (ERA_BAYER4[y and 3][x and 3] + 0.5) / 16.0) SkyPalette.GROUND else SkyPalette.RIDGE_NEAR
        }
        val footTop = (height * 0.95).toInt()
        for (y in footTop until height) for (x in 0 until width) px[y * width + x] = SkyPalette.FOOT
        fun cactus(x: Int, y: Int, h: Int, color: Int) = cactusCells(x, y, h) { xx, yy ->
            if (xx in 0 until width && yy in 0 until height) px[yy * width + xx] = color
        }
        cactus(width * 14 / 100, (height * 0.90).toInt(), maxOf(6, height / 15), SkyPalette.CACTUS)
        cactus(width * 82 / 100, (height * 0.93).toInt(), maxOf(8, height / 11), SkyPalette.CACTUS)
        cactus(width * 52 / 100, (height * 0.88).toInt(), maxOf(4, height / 25), SkyPalette.CACTUS_FAR)
        return px
    }
}
