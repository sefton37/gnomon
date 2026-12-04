package ai.talkingrock.gnomon

/**
 * 80s 4-bit: the sixteen colours of the standard intensity-RGB palette (each channel off or 0xAA, plus a 0x55 lift
 * for the bright half, and dark yellow shown as brown). Hard colour bands, with a 2 by 2 checker mix of the two
 * adjacent colours where one band meets the next. Chrome is text-mode: double-line borders, title bars, a blue ground.
 */
object EraHome4 : Era {
    private val BLACK = argb(0x000000)
    private val BLUE = argb(0x0000AA)
    private val GREEN = argb(0x00AA00)
    private val CYAN = argb(0x00AAAA)
    private val RED = argb(0xAA0000)
    private val MAGENTA = argb(0xAA00AA)
    private val BROWN = argb(0xAA5500)
    private val LGREY = argb(0xAAAAAA)
    private val DGREY = argb(0x555555)
    private val LBLUE = argb(0x5555FF)
    private val LGREEN = argb(0x55FF55)
    private val LCYAN = argb(0x55FFFF)
    private val LRED = argb(0xFF5555)
    private val LMAGENTA = argb(0xFF55FF)
    private val YELLOW = argb(0xFFFF55)
    private val WHITE = argb(0xFFFFFF)

    override val id = "home4"
    override val label = "80s 4-BIT"
    override val years = "1980s"
    override val palette: IntArray = intArrayOf(
        BLACK, BLUE, GREEN, CYAN, RED, MAGENTA, BROWN, LGREY, DGREY, LBLUE, LGREEN, LCYAN, LRED, LMAGENTA, YELLOW, WHITE,
    )
    override val depth = depthLine(4, palette.size)
    override val columns = 64

    override val tokens: Map<String, Int> = linkedMapOf(
        "bg" to BLUE, "panel" to BLACK, "over" to DGREY, "rule" to CYAN, "fg" to WHITE, "dim" to LGREY,
        "sun" to YELLOW, "ember" to CYAN, "lav" to LCYAN, "sage" to LGREEN, "coral" to LMAGENTA,
    )

    override val chrome = Chrome(
        border = BorderStyle.DOUBLE,
        borderDp = 2,
        title = TitleStyle.FULL_BAR,
        button = ButtonStyle.FLAT_INVERSE,
        panelAlpha = 1.0f,
        scanlines = false,
        font = FontTreatment.TOUCHING,
        shadow = BLACK,
    )

    private val NIGHT = intArrayOf(BLACK, BLUE)
    private val DAY = intArrayOf(BLUE, LBLUE, CYAN, LCYAN)
    private val GLOW = intArrayOf(BLUE, MAGENTA, LMAGENTA, LRED, YELLOW)

    override fun sky(width: Int, height: Int, minuteOfDay: Int): IntArray {
        val px = IntArray(width * height)
        val phase = skyPhase(minuteOfDay)
        val skyEnd = (height * 0.80).toInt().coerceIn(minOf(2, height), height)
        val bands = when (phase) {
            SkyPhase.NIGHT -> NIGHT
            SkyPhase.DAY -> DAY
            SkyPhase.DAWN, SkyPhase.DUSK -> GLOW
        }

        // Hard bands; the last four rows of a band are a 2 by 2 checker of this band and the next.
        val n = bands.size
        for (y in 0 until skyEnd) {
            val band = (y * n / skyEnd).coerceAtMost(n - 1)
            val bandEnd = ((band + 1) * skyEnd + n - 1) / n
            val mix = band < n - 1 && bandEnd - y <= 4
            for (x in 0 until width) {
                px[y * width + x] = if (mix && ((x / 2) + (y / 2)) % 2 == 0) bands[band + 1] else bands[band]
            }
        }

        val body = skyBody(width, height, minuteOfDay)
        val r = maxOf(3, width / 14)
        if (body.night) {
            fillDisc(px, width, skyEnd, body.cx, body.cy, r, LGREY)
            for (dy in -r..r) for (dx in -r..r) {
                val x = body.cx + dx
                val y = body.cy + dy
                val inDisc = dx * dx + dy * dy <= r * r
                val bite = (dx + r / 3) * (dx + r / 3) + dy * dy <= (r - 1) * (r - 1)
                if (inDisc && !bite && x in 0 until width && y in 0 until skyEnd) px[y * width + x] = WHITE
            }
            val next = lcg(7)
            repeat(width * height / 400 + 8) {
                val x = (next() * width).toInt().coerceIn(0, width - 1)
                val y = (next() * height * 0.5).toInt().coerceIn(0, skyEnd - 1)
                if (px[y * width + x] == BLACK || px[y * width + x] == BLUE) px[y * width + x] = WHITE
            }
        } else {
            fillDisc(px, width, skyEnd, body.cx, body.cy, r, YELLOW)
            fillDisc(px, width, skyEnd, body.cx, body.cy, r - 1, WHITE)
        }

        paintLand(px, width, height, phase)
        return px
    }

    /** Ridges, ground, foreground and cacti; the far ridge colour follows the light. */
    private fun paintLand(px: IntArray, width: Int, height: Int, phase: SkyPhase) {
        val farColour = when (phase) {
            SkyPhase.DAY -> BROWN
            SkyPhase.DAWN, SkyPhase.DUSK -> RED
            SkyPhase.NIGHT -> DGREY
        }
        val far = ridgeTops(width, height, 0.73, 0.10, 11, 2.4)
        val near = ridgeTops(width, height, 0.80, 0.06, 5, 1.8)
        for (x in 0 until width) {
            for (y in far[x] until height) px[y * width + x] = farColour
            for (y in near[x] until height) px[y * width + x] = GREEN
        }
        val groundTop = (height * 0.845).toInt()
        for (y in groundTop until height) for (x in 0 until width) {
            px[y * width + x] = if (y - groundTop < 4 && ((x / 2) + (y / 2)) % 2 == 0) GREEN else DGREY
        }
        val footTop = (height * 0.95).toInt()
        for (y in footTop until height) for (x in 0 until width) px[y * width + x] = BLACK

        fun cactus(x: Int, y: Int, h: Int, color: Int) = cactusCells(x, y, h) { xx, yy ->
            if (xx in 0 until width && yy in 0 until height) px[yy * width + xx] = color
        }
        cactus(width * 14 / 100, (height * 0.90).toInt(), maxOf(6, height / 15), LGREEN)
        cactus(width * 82 / 100, (height * 0.93).toInt(), maxOf(8, height / 11), LGREEN)
        cactus(width * 52 / 100, (height * 0.88).toInt(), maxOf(4, height / 25), GREEN)
    }

    // Colour stops per band, top to horizon, from the 16 standard colours.
    private fun stops(band: SkyBand): IntArray = when (band) {
        SkyBand.NIGHT -> NIGHT
        SkyBand.ASTRONOMICAL -> intArrayOf(BLACK, BLUE, MAGENTA)
        SkyBand.NAUTICAL -> intArrayOf(BLUE, MAGENTA, LMAGENTA)
        SkyBand.CIVIL -> GLOW
        SkyBand.GOLDEN -> intArrayOf(BLUE, LBLUE, LRED, YELLOW)
        SkyBand.DAY -> DAY
    }

    /** The real sky: hard colour bands by solar elevation, a yellow sun with a white core, the lit pixels of the moon in white. */
    override fun skyReal(width: Int, height: Int, scene: SkyScene): IntArray {
        val px = IntArray(width * height)
        val skyEnd = (height * 0.80).toInt().coerceIn(minOf(2, height), height)
        val bands = stops(scene.band)
        val n = bands.size
        for (y in 0 until skyEnd) {
            val band = (y * n / skyEnd).coerceAtMost(n - 1)
            val bandEnd = ((band + 1) * skyEnd + n - 1) / n
            val mix = band < n - 1 && bandEnd - y <= 4
            for (x in 0 until width) {
                px[y * width + x] = if (mix && ((x / 2) + (y / 2)) % 2 == 0) bands[band + 1] else bands[band]
            }
        }
        val r = maxOf(3, width / 14)
        SkyReal.drawSun(px, width, height, skyEnd, scene, r) { dx, dy -> if (dx * dx + dy * dy <= (r - 1) * (r - 1)) WHITE else YELLOW }
        SkyReal.drawMoon(px, width, height, skyEnd, scene, r) { _, _ -> WHITE }
        if (SkyReal.starsShown(scene)) {
            val next = lcg(7)
            repeat(width * height / 400 + 8) {
                val x = (next() * width).toInt().coerceIn(0, width - 1)
                val y = (next() * height * 0.5).toInt().coerceIn(0, skyEnd - 1)
                if (px[y * width + x] == BLACK || px[y * width + x] == BLUE) px[y * width + x] = WHITE
            }
        }
        paintLand(px, width, height, SkyReal.phaseOf(scene.band))
        return px
    }
}
