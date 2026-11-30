package ai.talkingrock.gnomon

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/** The smallest a tap target may be, in each direction. Only the hit area grows; the drawn look stays as it was. */
private val MIN_TARGET = 48.dp

/** A label the pixel font cannot draw is set in the system font at this many font units per pixel-font row. */
private const val FALLBACK_EM_PER_ROW = 1.2f

/**
 * Outlines a surface in the current era's border style: one line, two lines with a gap, or one thick line.
 * A single or thick line is drawn over the edge and the content keeps its own padding; the double line also pushes the
 * content inside the inner line.
 */
@Composable
fun Modifier.eraBorder(color: Color): Modifier {
    val chrome = Theme.current.chrome
    val w = chrome.borderDp.dp
    return when (chrome.border) {
        BorderStyle.SINGLE, BorderStyle.CHUNKY -> this.border(w, color)
        BorderStyle.DOUBLE -> this.border(w, color).padding(w * 2).border(w, color).padding(w)
    }
}

/**
 * Pixel text drawn from [PixelFont] cell by cell. How a lit cell is painted is the era's font treatment: LED squares
 * (with [led] each lit cell is a small square with a gap around it; otherwise cells touch), round dots, touching
 * cells, or cells doubled wide. [cell] is the size of one font cell.
 *
 * A label with any character the font lacks ([PixelFont.canDraw] is false) is drawn whole in the system font, in the
 * same colour and at a matching size; it is never skipped and never half pixels. [description] is what a screen reader
 * says (default: the text itself, which is natural case in the resources); null marks the text as decorative, for
 * a label inside a button that already carries the description.
 */
@Composable
fun PixelText(
    text: String,
    cell: Dp,
    color: Color,
    modifier: Modifier = Modifier,
    shadow: Color? = null,
    led: Boolean = false,
    description: String? = text,
) {
    if (!PixelFont.canDraw(text)) {
        SystemLabel(text, cell, color, modifier, shadow, description)
        return
    }
    val font = Theme.current.chrome.font
    val cols = PixelFont.widthCells(text)
    Canvas(
        modifier
            .size(cell * cols, cell * PixelFont.GLYPH_H)
            .then(if (description != null) Modifier.semantics { contentDescription = description } else Modifier),
    ) {
        val c = cell.toPx()
        val lit = if (led) c * 0.84f else c
        val inset = (c - lit) / 2f
        fun paint(dx: Float, dy: Float, col: Color) {
            text.forEachIndexed { i, ch ->
                val g = PixelFont.glyph(ch) ?: return@forEachIndexed
                val x0 = i * (PixelFont.GLYPH_W + 1)
                for (row in 0 until PixelFont.GLYPH_H) for (colIdx in 0 until PixelFont.GLYPH_W) {
                    if (g[row][colIdx] != '#') continue
                    val left = (x0 + colIdx) * c + dx
                    val top = row * c + dy
                    when (font) {
                        FontTreatment.LED_SQUARES -> drawRect(col, Offset(left + inset, top + inset), Size(lit, lit))
                        FontTreatment.TOUCHING -> drawRect(col, Offset(left, top), Size(c, c))
                        FontTreatment.BOLD_DOUBLED -> drawRect(col, Offset(left, top), Size(c * 1.45f, c))
                        FontTreatment.DOT_MATRIX -> {
                            // An LED dot is two overlapping rectangles, a cross with cut corners. A true circle per cell
                            // (or round-capped points) doubled the first-frame cost on the emulator; rectangles do not.
                            // Small label text (a few pixels a cell) is one inset square per dot: a cross is not visible there.
                            if (led) {
                                val long = c * 0.9f
                                val short = long * 0.62f
                                val mid = (c - long) / 2f
                                val side = (c - short) / 2f
                                drawRect(col, Offset(left + mid, top + side), Size(long, short))
                                drawRect(col, Offset(left + side, top + mid), Size(short, long))
                            } else {
                                val dot = c * 0.86f
                                drawRect(col, Offset(left + (c - dot) / 2f, top + (c - dot) / 2f), Size(dot, dot))
                            }
                        }
                    }
                }
            }
        }
        if (shadow != null) paint(c * 0.6f, c * 0.6f, shadow)
        paint(0f, 0f, color)
    }
}

/** The system-font form of a pixel label: the text measures itself, so a long translation wraps instead of clipping. */
@Composable
private fun SystemLabel(text: String, cell: Dp, color: Color, modifier: Modifier, shadow: Color?, description: String?) {
    val density = LocalDensity.current
    val size = with(density) { (cell * PixelFont.GLYPH_H * FALLBACK_EM_PER_ROW).toSp() }
    val drop = with(density) { (cell * 0.6f).toPx() }
    val style = TextStyle(
        color = color,
        fontSize = size,
        shadow = if (shadow != null) Shadow(shadow, Offset(drop, drop), 0f) else null,
    )
    BasicText(text, modifier.clearAndSetSemantics { if (description != null) contentDescription = description }, style)
}

/**
 * A pane with a pixel-font title, in the current era's chrome: a tab inset on the border (the Field Terminal), the
 * same tab in inverse colours, or a bar across the top.
 */
@Composable
fun Pane(
    title: String,
    modifier: Modifier = Modifier,
    accent: Color = Color(Theme.RULE),
    titleColor: Color = Color(Theme.SUN),
    titleDescription: String = title,
    content: @Composable ColumnScope.() -> Unit,
) {
    val chrome = Theme.current.chrome
    val ground = Color(Theme.BG).copy(alpha = chrome.panelAlpha)
    if (chrome.title == TitleStyle.FULL_BAR) {
        Column(modifier.fillMaxWidth().background(ground).eraBorder(accent)) {
            Box(Modifier.fillMaxWidth().background(titleColor).padding(horizontal = 8.dp, vertical = 3.dp)) {
                PixelText(title, 2.dp, Color(Theme.BG), description = titleDescription)
            }
            Column(Modifier.fillMaxWidth().padding(start = 6.dp, end = 6.dp, top = 8.dp, bottom = 6.dp), content = content)
        }
        return
    }
    val inverse = chrome.title == TitleStyle.INVERSE_TAB
    val thick = (chrome.borderDp - 2).coerceAtLeast(0).dp
    Box(modifier.padding(top = 7.dp)) {
        Column(
            Modifier
                .fillMaxWidth()
                .background(ground)
                .eraBorder(accent)
                .padding(start = 10.dp, end = 10.dp, top = 14.dp + thick * 2, bottom = 10.dp),
            content = content,
        )
        // The tab sits 8 dp in from the start edge, as padding rather than an offset so a long label in a language that
        // expands wraps inside the pane instead of running past its end edge.
        Box(
            Modifier
                .padding(start = 8.dp, end = 8.dp)
                .offset(y = (-7).dp)
                .background(if (inverse) titleColor else Color(Theme.BG))
                .eraBorder(accent)
                // A thicker border than the Field Terminal's 2 dp takes room from the label, so the tab grows with it.
                .padding(horizontal = 5.dp + thick, vertical = 3.dp + thick),
        ) { PixelText(title, 2.dp, if (inverse) Color(Theme.BG) else titleColor, description = titleDescription) }
    }
}

/**
 * A small pixel button. The Field Terminal casts a hard shadow; the other eras draw a flat inverse block or a block
 * with its own outline. Reachable by tag for tests and by description for readers.
 *
 * The tap target is at least 48 dp by 48 dp: the clickable box grows, the drawn button stays its own size and sits in
 * its middle. The button exposes the Button role, and its spoken [description] (default: the label) comes from the
 * clickable box, so the label inside it is not announced a second time.
 */
@Composable
fun PixelButton(label: String, tag: String, onClick: () -> Unit, quiet: Boolean = false, description: String = label) {
    val chrome = Theme.current.chrome
    val fill = if (quiet) Color(Theme.OVER) else Color(Theme.SUN)
    val ink = if (quiet) Color(Theme.FG) else Color(Theme.BG)
    val look = when (chrome.button) {
        ButtonStyle.HARD_SHADOW -> Modifier.drawBehind {
            drawRect(Color(Theme.SHADOW), Offset(2.dp.toPx(), 2.dp.toPx()), size)
        }.background(fill)
        ButtonStyle.FLAT_INVERSE -> Modifier.background(fill).border(1.dp, Color(Theme.RULE))
        ButtonStyle.OUTLINED -> Modifier.background(fill).border(3.dp, Color(Theme.RULE))
    }
    Box(
        Modifier
            .testTag(tag)
            .sizeIn(minWidth = MIN_TARGET, minHeight = MIN_TARGET)
            .clickable(role = Role.Button, onClick = onClick)
            .semantics { contentDescription = description },
        contentAlignment = Alignment.Center,
    ) {
        Box(look.padding(horizontal = 8.dp, vertical = 7.dp)) { PixelText(label, 2.dp, ink, description = null) }
    }
}
