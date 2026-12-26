package app.vela.ui.place

import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.vela.core.data.PinTitle
import app.vela.core.model.Place

/*
 * What a place sheet shows for the sections it has nothing for yet: gray blocks the size and shape of the rows that are
 * coming, so the listing lands without moving the sheet. The pulse is read in the draw phase only: nothing recomposes
 * while it runs.
 */

/** A dropped pin or a tapped house number: it never gets a rating, tabs or photos, so nothing is held for them. */
internal fun isPointPlace(place: Place): Boolean = place.id.startsWith("pin:") || place.id.startsWith("addr:")

/** The lines under the name have nothing in hand while the lookup runs. */
internal fun detailsSkeletonShown(place: Place, resolving: Boolean): Boolean =
    resolving && place.category.isNullOrBlank() && place.hours.isEmpty()

/** The body has nothing in hand while the lookup runs. */
internal fun bodySkeletonShown(place: Place, resolving: Boolean): Boolean =
    resolving && place.address.isNullOrBlank() && place.phone.isNullOrBlank() &&
        place.website.isNullOrBlank() && place.hours.isEmpty()

/**
 * The sheet's title. A dropped pin with no house at its point is titled with its coordinates, and the road it is on
 * stays in the address line. A name of the person's own, a saved or shared one, is left alone: only [droppedName]
 * (the default) and the address line's own first part give way.
 */
internal fun pinSheetTitle(place: Place, droppedName: String): String {
    if (!place.id.startsWith("pin:") || PinTitle.hasHouseNumber(place.name)) return place.name
    val road = place.address?.substringBefore(',')?.trim()
    return if (place.name == droppedName || place.name == road) PinTitle.formatDms(place.location) else place.name
}

/** The pulse every placeholder of the sheet shares in length and strength. */
@Composable
internal fun rememberPulse(): State<Float> =
    rememberInfiniteTransition(label = "sheetSkeleton").animateFloat(
        initialValue = 0.12f,
        targetValue = 0.32f,
        animationSpec = infiniteRepeatable(tween(750), RepeatMode.Reverse),
        label = "sheetSkeletonAlpha",
    )

/** A block of [base] that follows [pulse] in the draw phase. */
internal fun Modifier.pulsing(base: Color, pulse: State<Float>, shape: Shape): Modifier =
    clip(shape).drawBehind { drawRect(base.copy(alpha = pulse.value)) }

/** The Overview of a place still being looked up: the tab row, then rows with an icon. */
@Composable
internal fun OverviewSkeleton(dim: Color) {
    val pulse = rememberPulse()
    Column(Modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth().height(48.dp), horizontalArrangement = Arrangement.spacedBy(28.dp), verticalAlignment = Alignment.CenterVertically) {
            listOf(72.dp, 60.dp, 56.dp).forEach { Bar(it, dim, pulse) }
        }
        listOf(240.dp, 160.dp, 200.dp, 130.dp).forEach { InfoRow(it, dim, pulse) }
    }
}

/** The two rows a dropped pin or a tapped house number ends with. */
@Composable
internal fun PinSkeleton(dim: Color) {
    val pulse = rememberPulse()
    Column(Modifier.fillMaxWidth()) { listOf(170.dp, 240.dp).forEach { InfoRow(it, dim, pulse) } }
}

/** The height of a row in a card, which is what the address and phone rows are. */
@Composable
private fun InfoRow(width: Dp, dim: Color, pulse: State<Float>) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(top = PlaceLook.ROW_GAP).height(PlaceLook.ROW_MIN), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(PlaceLook.ICON).pulsing(dim, pulse, CircleShape))
        Spacer(Modifier.width(PlaceLook.ICON_GAP))
        Bar(width, dim, pulse)
    }
}

@Composable
private fun Bar(width: Dp, dim: Color, pulse: State<Float>) {
    Box(Modifier.width(width).height(14.dp).pulsing(dim, pulse, CircleShape))
}
