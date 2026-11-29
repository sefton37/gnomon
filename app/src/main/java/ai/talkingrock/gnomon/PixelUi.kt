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
 * Pixel text drawn from [PixelFont] cell by cell. With [led] each lit cell is a small square with a gap around it,
 * like an LED matrix; otherwise cells touch. [cell] is the size of one font cell.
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
                    if (g[row][colIdx] == '#') {
                        drawRect(col, Offset((x0 + colIdx) * c + inset + dx, row * c + inset + dy), Size(lit, lit))
                    }
                }
            }
        }
        if (shadow != null) paint(c * 0.6f, c * 0.6f, shadow)
        paint(0f, 0f, color)
    }
}

/** A pane with an inset pixel-font title on its border, as in the tmux-style chrome of the design. */
@Composable
fun Pane(
    title: String,
    modifier: Modifier = Modifier,
    accent: Color = Color(Theme.RULE),
    titleColor: Color = Color(Theme.SUN),
    content: @Composable ColumnScope.() -> Unit,
) {
    Box(modifier.padding(top = 7.dp)) {
        Column(
            Modifier
                .fillMaxWidth()
                .background(Color(Theme.BG).copy(alpha = 0.86f))
                .border(2.dp, accent)
                .padding(start = 10.dp, end = 10.dp, top = 14.dp, bottom = 10.dp),
            content = content,
        )
        Box(
            Modifier
                .offset(x = 8.dp, y = (-7).dp)
                .background(Color(Theme.BG))
                .border(2.dp, accent)
                .padding(horizontal = 5.dp, vertical = 3.dp),
        ) { PixelText(title, 2.dp, titleColor) }
    }
}

/** A small pixel button: sun fill with a hard shadow. Reachable by tag for tests and by description for readers. */
@Composable
fun PixelButton(label: String, tag: String, onClick: () -> Unit, quiet: Boolean = false) {
    val fill = if (quiet) Color(Theme.OVER) else Color(Theme.SUN)
    val ink = if (quiet) Color(Theme.FG) else Color(Theme.BG)
    Box(
        Modifier
            .testTag(tag)
            .clickable(onClick = onClick)
            .drawBehind {
                drawRect(Color(0xFF3D2814), Offset(2.dp.toPx(), 2.dp.toPx()), size)
            }
            .background(fill)
            .padding(horizontal = 8.dp, vertical = 7.dp),
    ) { PixelText(label, 2.dp, ink) }
}

