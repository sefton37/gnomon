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
}
