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

/** Logical sky width of the default era in pixels. The screen scales it by a whole number, so blocks stay square. */
const val SKY_COLUMNS = 90

/**
 * Finished frames, shared by every screen: a frame is drawn only when the era, the size, the place, the date or the
 * ten-minute step changes.
 */
private val frames = EraFrameCache()

/**
 * The current era's sky on a low-resolution canvas, scaled up with nearest-neighbour filtering (no smoothing, so every
 * logical pixel stays a hard-edged square). An era with scanlines gets them baked into the cached bitmap.
 */
@Composable
fun SkyCanvas(minuteOfDay: Int, modifier: Modifier = Modifier.fillMaxSize()) {
    val era = Theme.current
    // The place and the instant are read here, at the boundary, and handed to the frame cache as arguments: with a place
    // the sky is the real sun and moon, without one it is the clock-mapped fallback.
    val place = SkyPlace.current
    val nowMs = System.currentTimeMillis()
    val zoneOffsetMs = java.util.TimeZone.getDefault().getOffset(nowMs)
    val moment = SkyMoment(nowMs, Math.floorDiv(nowMs + zoneOffsetMs, 86_400_000L), minuteOfDay)
    BoxWithConstraints(modifier) {
        val density = LocalDensity.current
        val wPx = with(density) { maxWidth.roundToPx() }
        val hPx = with(density) { maxHeight.roundToPx() }
        val grid = skyGrid(era, wPx, hPx)
        val cols = grid.cols
        val rows = grid.rows
        val cell = grid.cell
        val bitmapRows = if (era.chrome.scanlines) rows * 2 else rows
        val image = remember(era.id, cols, rows, era.frameKey(minuteOfDay), place?.key, moment.localDay) {
            val frame = frames.frame(era, cols, rows, moment, place)
            val pixels = if (era.chrome.scanlines) bakeScanlines(frame, cols, rows) else frame
            Bitmap.createBitmap(pixels, cols, bitmapRows, Bitmap.Config.ARGB_8888).asImageBitmap()
        }
        Canvas(Modifier.fillMaxSize()) {
            drawImage(
                image,
                srcOffset = IntOffset.Zero,
                srcSize = IntSize(cols, bitmapRows),
                dstOffset = IntOffset.Zero,
                dstSize = IntSize(cols * cell, rows * cell),
                filterQuality = FilterQuality.None,
            )
        }
    }
}
