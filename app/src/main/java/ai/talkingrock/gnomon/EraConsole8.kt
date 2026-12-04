package ai.talkingrock.gnomon

/**
 * 80s 8-bit: thirty-two hand-chosen colours of our own, and a hard limit of four colours in any 8 by 8 tile. No
 * dither: the sky is flat tile-row bands, the hills and ground are repeating tile patterns, and the sun and moon are
 * small sprites. After the scene is drawn a tile limiter keeps the four most common colours of any tile that holds
 * more, which is what makes the four-colour rule true by construction.
 */
object EraConsole8 : Era {
    private const val TILE = 8

    // Night sky, day sky, dawn and dusk glow.
    private val NA = argb(0x0A0A28)
    private val NB = argb(0x121240)
    private val NC = argb(0x1C1C5C)
    private val ND = argb(0x2A2A7A)
    private val DA = argb(0x3A78E0)
    private val DB = argb(0x5C97EC)
    private val DC = argb(0x84B4F4)
    private val DD = argb(0xB4D2F8)
    private val GA = argb(0x2A1E5C)
    private val GB = argb(0x6A2A74)
    private val GC = argb(0xC0405A)
    private val GD = argb(0xEE7A3A)
    private val GE = argb(0xF8B84A)

    // Sun, moon and star sprites.
    private val SO = argb(0xD86A12)
    private val SB = argb(0xFFD23A)
    private val SH = argb(0xFFF2A8)
    private val MB = argb(0xE8E4D0)
    private val MS = argb(0xA8A4B8)
    private val STAR = argb(0xFFF8E0)

    // Hills (dusk and night, then day), ground, foreground edge and cactus.
    private val HF = argb(0x5A4A7A)
    private val HFT = argb(0x6E5C90)
    private val HN = argb(0x3A2E54)
    private val HNT = argb(0x4A3C68)
    private val DHF = argb(0x8A78B8)
    private val DHFT = argb(0x9C8CC8)
    private val DHN = argb(0x6A5A98)
    private val DHNT = argb(0x7C6CAA)
    private val GRA = argb(0x2A2038)
    private val GRB = argb(0x362A48)
    private val FT = argb(0x161024)
    private val CB = argb(0x1E5A3A)
    private val CH = argb(0x3E9A5E)

    override val id = "console8"
    override val label = "80s 8-BIT"
    override val years = "1980s"
    override val palette: IntArray = intArrayOf(
        NA, NB, NC, ND, DA, DB, DC, DD, GA, GB, GC, GD, GE, SO, SB, SH, MB, MS, STAR,
        HF, HFT, HN, HNT, DHF, DHFT, DHN, DHNT, GRA, GRB, FT, CB, CH,
    )
    override val depth = depthLine(8, palette.size)
    override val columns = 80

    override val tokens: Map<String, Int> = linkedMapOf(
        "bg" to FT, "panel" to GRA, "over" to GRB, "rule" to HF, "fg" to MB, "dim" to MS,
        "sun" to SB, "ember" to DB, "lav" to DC, "sage" to DD, "coral" to GD,
    )

    override val chrome = Chrome(
        border = BorderStyle.CHUNKY,
        borderDp = 4,
        title = TitleStyle.INSET_TAB,
        button = ButtonStyle.OUTLINED,
        panelAlpha = 1.0f,
        scanlines = false,
        font = FontTreatment.BOLD_DOUBLED,
        shadow = GRA,
    )

    private val NIGHT = intArrayOf(NA, NB, NC, ND)
    private val DAY = intArrayOf(DA, DB, DC, DD)
    private val GLOW = intArrayOf(GA, GB, GC, GD, GE)

    override fun sky(width: Int, height: Int, minuteOfDay: Int): IntArray {
        val px = IntArray(width * height)
        val phase = skyPhase(minuteOfDay)
        val day = phase == SkyPhase.DAY
        // The sky ends on a tile row so that every band is a whole number of tile rows: flat fills, no mixed tiles.
        val skyEnd = ((height * 0.80).toInt() / TILE * TILE).coerceIn(minOf(height, TILE), height)
        val bands = when (phase) {
            SkyPhase.NIGHT -> NIGHT
            SkyPhase.DAY -> DAY
            SkyPhase.DAWN, SkyPhase.DUSK -> GLOW
        }
        val tileRows = (skyEnd / TILE).coerceAtLeast(1)
        for (y in 0 until skyEnd) {
            val band = (y / TILE * bands.size / tileRows).coerceAtMost(bands.size - 1)
            for (x in 0 until width) px[y * width + x] = bands[band]
        }

        // Sun and moon are 16 by 16 sprites.
        val body = skyBody(width, height, minuteOfDay)
        val r = maxOf(5, width / 13)
        for (dy in -r..r) for (dx in -r..r) {
            val x = body.cx + dx
            val y = body.cy + dy
            val d = dx * dx + dy * dy
            if (d > r * r || x !in 0 until width || y !in 0 until skyEnd) continue
            px[y * width + x] = if (body.night) {
                val crater = (dx + r / 2) * (dx + r / 2) + (dy - r / 3) * (dy - r / 3) <= r * r / 12 ||
                    (dx - r / 3) * (dx - r / 3) + (dy + r / 3) * (dy + r / 3) <= r * r / 20
                if (crater || d > (r - 2) * (r - 2) && dx > 0) MS else MB
            } else if (d > (r - 1) * (r - 1)) SO else if (dx + dy < -r / 2 && d < r * r * 4 / 9) SH else SB
        }
        if (body.night) {
            val next = lcg(7)
            repeat(width * height / 400 + 8) {
                val x = (next() * width).toInt().coerceIn(0, width - 1)
                val y = (next() * height * 0.5).toInt().coerceIn(0, skyEnd - 1)
                if (px[y * width + x] in NIGHT) px[y * width + x] = STAR
            }
        }

        paintLand(px, width, height, day)
        return px
    }

    /** Hills, ground, foreground and cacti as tile patterns, then the four-colour tile limit over the whole frame. */
    private fun paintLand(px: IntArray, width: Int, height: Int, day: Boolean) {
        // Hills: tile patterns over two ridge lines. The far hill carries diagonal rock lines, the near hill dots.
        val far = ridgeTops(width, height, 0.73, 0.10, 11, 2.4)
        val near = ridgeTops(width, height, 0.80, 0.06, 5, 1.8)
        val farBase = if (day) DHF else HF
        val farTex = if (day) DHFT else HFT
        val nearBase = if (day) DHN else HN
        val nearTex = if (day) DHNT else HNT
        for (x in 0 until width) {
            for (y in far[x] until height) px[y * width + x] = if ((x % TILE + y % TILE) % TILE == 0) farTex else farBase
            for (y in near[x] until height) px[y * width + x] = if (x % 4 == 1 && y % 4 == 1) nearTex else nearBase
        }
        // Ground: a checker of 4 by 4 blocks, then a solid foreground edge.
        val groundTop = (height * 0.845).toInt()
        for (y in groundTop until height) for (x in 0 until width) {
            px[y * width + x] = if ((x / 4 + y / 4) % 2 == 0) GRA else GRB
        }
        val footTop = (height * 0.95).toInt()
        for (y in footTop until height) for (x in 0 until width) px[y * width + x] = FT

        fun cactus(x: Int, y: Int, h: Int) = cactusCells(x, y, h) { xx, yy ->
            if (xx in 0 until width && yy in 0 until height) px[yy * width + xx] = if (xx == x) CH else CB
        }
        cactus(width * 14 / 100, (height * 0.90).toInt(), maxOf(6, height / 15))
        cactus(width * 82 / 100, (height * 0.93).toInt(), maxOf(8, height / 11))
        cactus(width * 52 / 100, (height * 0.88).toInt(), maxOf(4, height / 25))

        limitTiles(px, width, height)
    }

    // Colour stops per band, top to horizon, from the era's own night, day and glow colours.
    private fun stops(band: SkyBand): IntArray = when (band) {
        SkyBand.NIGHT -> NIGHT
        SkyBand.ASTRONOMICAL -> intArrayOf(NB, NC, ND, GA)
        SkyBand.NAUTICAL -> intArrayOf(NC, ND, GA, GB)
        SkyBand.CIVIL -> GLOW
        SkyBand.GOLDEN -> intArrayOf(DA, DB, GD, GE)
        SkyBand.DAY -> DAY
    }

    /** The real sky: flat tile-row bands by solar elevation, sun and moon as small sprites (the moon in two colours). */
    override fun skyReal(width: Int, height: Int, scene: SkyScene): IntArray {
        val px = IntArray(width * height)
        val skyEnd = ((height * 0.80).toInt() / TILE * TILE).coerceIn(minOf(height, TILE), height)
        val bands = stops(scene.band)
        val tileRows = (skyEnd / TILE).coerceAtLeast(1)
        for (y in 0 until skyEnd) {
            val band = (y / TILE * bands.size / tileRows).coerceAtMost(bands.size - 1)
            for (x in 0 until width) px[y * width + x] = bands[band]
        }
        val r = maxOf(5, width / 13)
        SkyReal.drawSun(px, width, height, skyEnd, scene, r) { dx, dy ->
            val d = dx * dx + dy * dy
            if (d > (r - 1) * (r - 1)) SO else if (dx + dy < -r / 2 && d < r * r * 4 / 9) SH else SB
        }
        SkyReal.drawMoon(px, width, height, skyEnd, scene, r) { dx, dy ->
            val crater = (dx + r / 2) * (dx + r / 2) + (dy - r / 3) * (dy - r / 3) <= r * r / 12 ||
                (dx - r / 3) * (dx - r / 3) + (dy + r / 3) * (dy + r / 3) <= r * r / 20
            if (crater) MS else MB
        }
        if (SkyReal.starsShown(scene)) {
            val next = lcg(7)
            repeat(width * height / 400 + 8) {
                val x = (next() * width).toInt().coerceIn(0, width - 1)
                val y = (next() * height * 0.5).toInt().coerceIn(0, skyEnd - 1)
                if (px[y * width + x] in bands) px[y * width + x] = STAR
            }
        }
        val band = scene.band
        paintLand(px, width, height, band == SkyBand.DAY || band == SkyBand.GOLDEN)
        return px
    }

    /** Any 8 by 8 tile that holds more than four colours keeps its four most common; the rest become the nearest kept. */
    private fun limitTiles(px: IntArray, width: Int, height: Int) {
        var ty = 0
        while (ty < height) {
            var tx = 0
            while (tx < width) {
                val counts = HashMap<Int, Int>()
                for (y in ty until minOf(height, ty + TILE)) for (x in tx until minOf(width, tx + TILE)) {
                    counts.merge(px[y * width + x], 1, Int::plus)
                }
                if (counts.size > 4) {
                    val kept = counts.entries.sortedWith(compareByDescending<Map.Entry<Int, Int>> { it.value }.thenBy { it.key })
                        .take(4).map { it.key }
                    for (y in ty until minOf(height, ty + TILE)) for (x in tx until minOf(width, tx + TILE)) {
                        val c = px[y * width + x]
                        if (c !in kept) px[y * width + x] = kept.minByOrNull { distance(it, c) }!!
                    }
                }
                tx += TILE
            }
            ty += TILE
        }
    }

    private fun distance(a: Int, b: Int): Int {
        val dr = ((a shr 16) and 0xFF) - ((b shr 16) and 0xFF)
        val dg = ((a shr 8) and 0xFF) - ((b shr 8) and 0xFF)
        val db = (a and 0xFF) - (b and 0xFF)
        return dr * dr + dg * dg + db * db
    }
}
