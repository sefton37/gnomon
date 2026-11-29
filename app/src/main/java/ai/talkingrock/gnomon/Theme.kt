package ai.talkingrock.gnomon

/**
 * Field Terminal palette: a plum ground with sun, ember, lavender and sage accents.
 * The tokens are the single source; docs/design-plan.md lists the same hex values.
 */
object Theme {
    private fun rgb(hex: Int): Int = 0xFF000000.toInt() or hex

    val BG = rgb(0x140A12)
    val PANEL = rgb(0x1F1019)
    val OVER = rgb(0x2E1A26)
    val RULE = rgb(0x4A2C40)
    val FG = rgb(0xF6E6CC)
    val DIM = rgb(0xA8949F)
    val SUN = rgb(0xFFC35C)
    val EMBER = rgb(0xF06A2C)
    val LAV = rgb(0xAAA6DC)
    val SAGE = rgb(0x93B07A)
    val CORAL = rgb(0xE2503A)

    val TOKENS: Map<String, Int> = linkedMapOf(
        "bg" to BG, "panel" to PANEL, "over" to OVER, "rule" to RULE, "fg" to FG, "dim" to DIM,
        "sun" to SUN, "ember" to EMBER, "lav" to LAV, "sage" to SAGE, "coral" to CORAL,
    )
}
