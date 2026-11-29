package ai.talkingrock.gnomon

import android.graphics.Bitmap
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import kotlin.math.ceil
import kotlin.math.roundToInt

/** Logical sky width in pixels. The screen scales it by a whole number, so blocks stay square and sharp. */
const val SKY_COLUMNS = 90

/**
 * The dithered sky on a low-resolution canvas, scaled up with nearest-neighbour filtering (no smoothing, so every
 * logical pixel stays a hard-edged square).
 */
@Composable
fun SkyCanvas(minuteOfDay: Int, modifier: Modifier = Modifier.fillMaxSize()) {
    BoxWithConstraints(modifier) {
        val density = LocalDensity.current
        val wPx = with(density) { maxWidth.roundToPx() }
        val hPx = with(density) { maxHeight.roundToPx() }
        val cell = (wPx / SKY_COLUMNS.toFloat()).roundToInt().coerceAtLeast(1)
        val cols = ceil(wPx / cell.toFloat()).toInt()
        val rows = ceil(hPx / cell.toFloat()).toInt()
        val image = remember(minuteOfDay, cols, rows) {
            val pixels = skyFrame(cols, rows, minuteOfDay)
            Bitmap.createBitmap(pixels, cols, rows, Bitmap.Config.ARGB_8888).asImageBitmap()
        }
        Canvas(Modifier.fillMaxSize()) {
            drawImage(
                image,
                srcOffset = IntOffset.Zero,
                srcSize = IntSize(cols, rows),
                dstOffset = IntOffset.Zero,
                dstSize = IntSize(cols * cell, rows * cell),
                filterQuality = FilterQuality.None,
            )
        }
    }
}

