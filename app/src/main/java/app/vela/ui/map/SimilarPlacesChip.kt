package app.vela.ui.map

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.vela.R
import app.vela.core.model.Place
import app.vela.ui.dpadHighlight
import app.vela.ui.theme.isAppInDarkTheme

/** A sight Google offers no alternatives for. */
private val NO_CHIP = listOf("tourist attraction", "landmark", "monument", "tower")
private val COFFEE = Regex("""\b(coffee|caf[e\u00e9]|espresso)""")
private val HOTEL = Regex("""\b(hotel|motel|inn|lodging|resort|hostel)\b""")
/** A country, a state, a city or a neighborhood: by Google's type, or by a category that is only that word. */
private val AREA_TYPE = Regex("locality|administrative_area|neighborhood|colloquial|postal_town|us_state|\\bcountry\\b")
private val AREA_CATEGORY = Regex("^(country|continent|state|province|region|county|city|town|village|neighbou?rhood)( (in|of) .*)?$")

/** The words of the chip under the search bar for [place], or null when it has none: no category, an area, or such a sight. */
internal fun similarChipLabel(place: Place): Int? {
    val category = place.category?.trim()?.lowercase().orEmpty()
    if (category.isEmpty() || NO_CHIP.any { it in category }) return null
    if (AREA_CATEGORY.matches(category) || AREA_TYPE.containsMatchIn(place.placeType.orEmpty().lowercase()) || app.vela.core.search.OpenFarName.isArea(place.osmKind)) return null
    return when {
        COFFEE.containsMatchIn(category) -> R.string.place_see_nearby_coffee
        HOTEL.containsMatchIn(category) -> R.string.place_see_nearby_hotels
        else -> R.string.place_see_similar
    }
}

/**
 * "See similar places" centered under the search bar while a place is open (Google words it "See nearby coffee shops" for a coffee shop and
 * "See nearby hotels" for a hotel). A tap searches the place's category around it. Not over a stop's departures, the directions or a drive.
 */
@Composable
internal fun SimilarPlacesChip(state: MapUiState, vm: MapViewModel, searchOpen: Boolean) {
    val place = state.selected ?: return
    if (searchOpen || state.directionsOpen || state.navigating || state.replaying || state.stopDepartures != null || state.stopDeparturesLoading) return
    val label = similarChipLabel(place) ?: return
    val dark = isAppInDarkTheme()
    Box(Modifier.fillMaxWidth().padding(top = 13.dp), contentAlignment = Alignment.Center) {
        Surface(
            onClick = vm::searchSimilar,
            shape = CircleShape,
            color = if (dark) Color(0xFF393939) else MaterialTheme.colorScheme.surfaceContainerLowest,
            contentColor = if (dark) Color(0xFFE3E3E3) else MaterialTheme.colorScheme.onSurface,
            shadowElevation = if (dark) 2.dp else 3.dp,
            modifier = Modifier.height(32.dp).dpadHighlight(CircleShape),
        ) {
            Box(Modifier.padding(horizontal = 12.dp), contentAlignment = Alignment.Center) {
                Text(stringResource(label), style = MaterialTheme.typography.labelLarge)
            }
        }
    }
}
