package ai.talkingrock.gnomon

import android.graphics.Bitmap
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

private const val THUMB_COLS = 40
private const val THUMB_ROWS = 24

/**
 * The era picker: one row per era with a small preview of its sky for the time of day, its name, years and depth.
 * Picking a row switches the whole screen at once, with no restart; the choice is stored by the caller.
 */
@Composable
fun EraScreen(
    current: Era,
    minuteOfDay: Int,
    onPick: (Era) -> Unit,
    onClose: () -> Unit,
    onOpenPlace: () -> Unit = {},
) {
    val strings = rememberStrings()
    Box(Modifier.fillMaxSize().background(Color(Theme.BG)).testTag("era_screen")) {
        Column(
            Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                PixelText(PickerText.title(strings), 3.dp, Color(Theme.SUN))
                PixelButton(PickerText.close(strings), "btn_close_era", onClose, quiet = true)
            }
            // Where the sun and moon are drawn for: the place screen is reached from here, so the drawer stays as it is.
            PixelButton(strings.text(R.string.button_place), "era_place_entry", onOpenPlace, quiet = true)
            PixelText(PickerText.label(strings, current), 2.dp, Color(Theme.FG), Modifier.testTag("era_current"))
            Column(
                Modifier.weight(1f).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                for (era in Eras.all) EraOption(strings, era, era.id == current.id, minuteOfDay, onPick)
            }
        }
    }
}

@Composable
private fun EraOption(strings: Strings, era: Era, selected: Boolean, minuteOfDay: Int, onPick: (Era) -> Unit) {
    val thumb = remember(era.id, era.frameKey(minuteOfDay)) {
        val pixels = era.sky(THUMB_COLS, THUMB_ROWS, era.frameKey(minuteOfDay))
        Bitmap.createBitmap(pixels, THUMB_COLS, THUMB_ROWS, Bitmap.Config.ARGB_8888).asImageBitmap()
    }
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .testTag("era_option_" + era.id)
            .clickable(role = Role.Button) { onPick(era) }
            .semantics { this.selected = selected }
            .background(Color(Theme.PANEL))
            .eraBorder(Color(if (selected) Theme.SUN else Theme.RULE))
            .padding(10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Canvas(Modifier.size(width = 80.dp, height = 48.dp)) {
            drawImage(
                thumb,
                srcOffset = IntOffset.Zero,
                srcSize = IntSize(THUMB_COLS, THUMB_ROWS),
                dstOffset = IntOffset.Zero,
                dstSize = IntSize(size.width.toInt(), size.height.toInt()),
                filterQuality = FilterQuality.None,
            )
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(5.dp)) {
            PixelText(PickerText.label(strings, era), 2.dp, Color(if (selected) Theme.SUN else Theme.FG))
            BasicText(PickerText.yearsAndDepth(strings, era), style = TextStyle(color = Color(Theme.DIM), fontSize = 12.sp, fontFamily = FontFamily.Monospace))
        }
        if (selected) PixelText(">", 3.dp, Color(Theme.SAGE), description = null)
    }
}
