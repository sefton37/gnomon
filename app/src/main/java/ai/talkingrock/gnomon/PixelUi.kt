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
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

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
 */
@Composable
fun PixelText(
    text: String,
    cell: Dp,
    color: Color,
    modifier: Modifier = Modifier,
    shadow: Color? = null,
    led: Boolean = false,
) {
    val font = Theme.current.chrome.font
    val cols = PixelFont.widthCells(text)
    Canvas(
        modifier
            .size(cell * cols, cell * PixelFont.GLYPH_H)
            .semantics { contentDescription = text },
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
    content: @Composable ColumnScope.() -> Unit,
) {
    val chrome = Theme.current.chrome
    val ground = Color(Theme.BG).copy(alpha = chrome.panelAlpha)
    if (chrome.title == TitleStyle.FULL_BAR) {
        Column(modifier.fillMaxWidth().background(ground).eraBorder(accent)) {
            Box(Modifier.fillMaxWidth().background(titleColor).padding(horizontal = 8.dp, vertical = 3.dp)) {
                PixelText(title, 2.dp, Color(Theme.BG))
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
        Box(
            Modifier
                .offset(x = 8.dp, y = (-7).dp)
                .background(if (inverse) titleColor else Color(Theme.BG))
                .eraBorder(accent)
                // A thicker border than the Field Terminal's 2 dp takes room from the label, so the tab grows with it.
                .padding(horizontal = 5.dp + thick, vertical = 3.dp + thick),
        ) { PixelText(title, 2.dp, if (inverse) Color(Theme.BG) else titleColor) }
    }
}

/**
 * A small pixel button. The Field Terminal casts a hard shadow; the other eras draw a flat inverse block or a block
 * with its own outline. Reachable by tag for tests and by description for readers.
 */
@Composable
fun PixelButton(label: String, tag: String, onClick: () -> Unit, quiet: Boolean = false) {
    val chrome = Theme.current.chrome
    val fill = if (quiet) Color(Theme.OVER) else Color(Theme.SUN)
    val ink = if (quiet) Color(Theme.FG) else Color(Theme.BG)
    val base = Modifier.testTag(tag).clickable(onClick = onClick)
    val styled = when (chrome.button) {
        ButtonStyle.HARD_SHADOW -> base.drawBehind {
            drawRect(Color(Theme.SHADOW), Offset(2.dp.toPx(), 2.dp.toPx()), size)
        }.background(fill)
        ButtonStyle.FLAT_INVERSE -> base.background(fill).border(1.dp, Color(Theme.RULE))
        ButtonStyle.OUTLINED -> base.background(fill).border(3.dp, Color(Theme.RULE))
    }
    Box(styled.padding(horizontal = 8.dp, vertical = 7.dp)) { PixelText(label, 2.dp, ink) }
}
