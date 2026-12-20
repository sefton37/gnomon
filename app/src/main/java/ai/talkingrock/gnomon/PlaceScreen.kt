package ai.talkingrock.gnomon

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

// Plain constants for now; the global foundations work moves them to resources. No time of day is shown anywhere here.
private const val TITLE = "PLACE"
private const val NO_PLACE = "No place found for your time zone, so the sky follows the clock."
private const val FROM_ZONE = "estimated from your time zone"
private const val SET_BY_YOU = "set by you"
private const val WIDE_ZONE = "A wide time zone can be an hour or more off. Pick a nearby city to correct it."
private const val USE_ZONE = "USE MY TIME ZONE"
private const val CLOSE = "CLOSE"
private const val SEARCH_HINT = "Search cities"
private const val RESULT_LIMIT = 40
private const val CHEVRON = ">"
private const val CITY_SEPARATOR = ", "

/** What the place screen says is current: the place's name and where it came from, or that there is none. */
fun placeCurrentLine(place: Place?): String = when (place?.source) {
    null -> NO_PLACE
    PlaceSource.ZONE -> place.name + ": " + FROM_ZONE
    PlaceSource.PICKED -> place.name + ": " + SET_BY_YOU
}

/**
 * The place picker: the current place and whether it is estimated or set by you, a search over the bundled city list,
 * and a way back to the time zone. It asks for no permission and sends nothing anywhere.
 */
@Composable
fun PlaceScreen(
    cities: CityTable,
    current: Place?,
    onPick: (Place) -> Unit,
    onUseZone: () -> Unit,
    onClose: () -> Unit,
) {
    var query by remember { mutableStateOf("") }
    val results = remember(query) { cities.search(query, RESULT_LIMIT) }
    Box(Modifier.fillMaxSize().background(Color(Theme.BG)).testTag("place_screen")) {
        Column(
            Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().imePadding().padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                PixelText(TITLE, 3.dp, Color(Theme.SUN))
                PixelButton(CLOSE, "btn_close_place", onClose, quiet = true)
            }
            BasicText(
                placeCurrentLine(current),
                style = TextStyle(color = Color(Theme.FG), fontSize = 14.sp, fontFamily = FontFamily.Monospace),
                modifier = Modifier.testTag("place_current"),
            )
            BasicText(WIDE_ZONE, style = TextStyle(color = Color(Theme.DIM), fontSize = 12.sp, fontFamily = FontFamily.Monospace))
            Row(
                Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .background(Color(Theme.PANEL))
                    .eraBorder(Color(Theme.SUN))
                    .padding(horizontal = 9.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                PixelText(CHEVRON, 2.dp, Color(Theme.SAGE), description = null)
                Box(Modifier.weight(1f)) {
                    if (query.isEmpty()) {
                        BasicText(SEARCH_HINT, style = TextStyle(color = Color(Theme.DIM), fontSize = 14.sp, fontFamily = FontFamily.Monospace))
                    }
                    BasicTextField(
                        value = query,
                        onValueChange = { query = it.take(40) },
                        singleLine = true,
                        textStyle = TextStyle(color = Color(Theme.FG), fontSize = 14.sp, fontFamily = FontFamily.Monospace),
                        cursorBrush = SolidColor(Color(Theme.SUN)),
                        modifier = Modifier.fillMaxWidth().testTag("place_search"),
                    )
                }
            }
            LazyColumn(Modifier.fillMaxWidth().weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                itemsIndexed(results) { index, city ->
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .testTag("place_option_$index")
                            .clickable(role = Role.Button) { onPick(city.toPlace()) }
                            .padding(horizontal = 4.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        BasicText(
                            city.name + CITY_SEPARATOR + city.country,
                            style = TextStyle(color = Color(Theme.FG), fontSize = 15.sp, fontFamily = FontFamily.Monospace),
                        )
                    }
                }
            }
            PixelButton(USE_ZONE, "place_use_zone", onUseZone, quiet = true)
        }
    }
}
