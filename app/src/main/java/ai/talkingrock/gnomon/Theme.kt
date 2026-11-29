package ai.talkingrock.gnomon

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/**
 * The colour tokens of the current era. The default era is the Field Terminal palette: a plum ground with sun, ember,
 * lavender and sage accents. [current] is Compose state, so every screen that reads a token redraws when it changes.
 * The tokens are the single source; docs/design-plan.md lists the Field Terminal hex values.
 */
object Theme {
    private var era: Era by mutableStateOf(Eras.default)

    /** The era the screens are drawn in. Set once at start from the stored choice, then by the picker. */
    var current: Era
        get() = era
        set(value) { era = value }

    private fun token(name: String): Int = era.tokens.getValue(name)

    val BG: Int get() = token("bg")
    val PANEL: Int get() = token("panel")
    val OVER: Int get() = token("over")
    val RULE: Int get() = token("rule")
    val FG: Int get() = token("fg")
    val DIM: Int get() = token("dim")
    val SUN: Int get() = token("sun")
    val EMBER: Int get() = token("ember")
    val LAV: Int get() = token("lav")
    val SAGE: Int get() = token("sage")
    val CORAL: Int get() = token("coral")

    /** The shadow under LED digits and hard-shadow buttons. */
    val SHADOW: Int get() = era.chrome.shadow

    val TOKENS: Map<String, Int> get() = era.tokens
}
