package app.vela.ui.place

import android.graphics.Bitmap
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.vela.R
import app.vela.core.model.LatLng
import app.vela.core.model.StreetViewPano
import app.vela.core.model.StreetViewTime
import app.vela.streetview.GroundArrows
import app.vela.ui.SheetPalette
import app.vela.ui.dpadHighlight
import app.vela.ui.icons.Sym
import app.vela.ui.icons.SymOutlined
import app.vela.ui.theme.isAppInAmoled
import app.vela.ui.theme.isAppInDarkTheme
import kotlin.math.roundToInt
import kotlin.math.sqrt

/*
 * What stands around the Street View picture, after Google Maps: the sheet at the foot, the place's own sheet until the
 * first step, its name in the picture, and the split button's arrows. The picture shows 75 degrees from top to bottom,
 * full screen and split alike.
 */

/** Top to bottom of the picture, in degrees, however tall the pane is. */
internal const val SV_FOV_DEG = 75f
/** How the picture opens: a little down, so the arrows on the road stand above the sheet. */
internal const val SV_PITCH_DEG = -10.4f

/** The angle across a pane [aspect] (width over height) that shows [v] degrees top to bottom ([topToBottomDeg] the way back). */
internal fun acrossDeg(v: Float, aspect: Float): Float =
    Math.toDegrees(2.0 * kotlin.math.atan(kotlin.math.tan(Math.toRadians(v / 2.0)) * aspect)).toFloat()

/** The place the viewer was opened from: what its sheet and the name in the picture say, and what the buttons do. */
class StreetViewPlace(
    val id: String,
    val name: String,
    val line: String?,
    val at: LatLng,
    val saved: Boolean,
    /** A picture for the card at the foot: a bitmap or an address. */
    val picture: Any?,
    val onSave: () -> Unit,
    val onDirections: () -> Unit,
    val onStart: (() -> Unit)?,
)

/** The open place, for the viewer to carry along: kept by the view model, so the map screen (at its method limit) passes nothing. */
object StreetViewFrom {
    val place = androidx.compose.runtime.mutableStateOf<StreetViewPlace?>(null)
}

/** A capture's age: (true, whole years) from a year on, else (false, months); null for this month, a date ahead of the clock or none. */
internal fun captureAge(year: Int?, month: Int?, nowYear: Int, nowMonth: Int): Pair<Boolean, Int>? {
    if (year == null || month == null) return null
    val months = (nowYear - year) * 12 + (nowMonth - month)
    return when {
        months >= 12 -> true to months / 12
        months >= 1 -> false to months
        else -> null
    }
}

/** What share sends: Google's own link to the panorama. Another provider's picture has its name in front of the id
 *  ("bing:"; Google's ids hold no colon) and Google cannot open it: the place's coordinates link goes out, or the spot's. */
internal fun streetViewShareLink(panoId: String, lat: Double, lng: Double, place: String? = null, at: LatLng? = null): String =
    if (':' !in panoId) "https://www.google.com/maps/@?api=1&map_action=pano&pano=$panoId&viewpoint=$lat,$lng"
    else app.vela.core.data.MapLinkParser.geoShareLink(at?.lat ?: lat, at?.lng ?: lng, place)

/** A touch on a sheet stays on it: the picture under it must not turn. */
private fun Modifier.keepTouches(): Modifier = pointerInput(Unit) {
    awaitPointerEventScope { while (true) awaitPointerEvent().changes.forEach { it.consume() } }
}

/** The sheet at the foot of the picture: the spot's name and share, then the capture's age with "See more dates", or the row of dates. */
@Composable
internal fun StreetViewSheet(
    pano: StreetViewPano,
    shownYear: Int?,
    shownMonth: Int?,
    datesOpen: Boolean,
    onDates: (Boolean) -> Unit,
    onTimeTravel: (StreetViewTime) -> Unit,
    onShare: () -> Unit,
    picture: Bitmap?,
    yawDeg: () -> Float,
    linkModifier: Modifier,
    modifier: Modifier,
) {
    val dark = isAppInDarkTheme()
    val hasTime = pano.history.size > 1
    SheetFace(modifier.animateContentSize(tween(85))) {
        Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(
                pano.addressLabel?.takeIf { it.isNotBlank() } ?: stringResource(R.string.place_street_view),
                style = MaterialTheme.typography.titleLarge, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f),
            )
            SheetCircle(SymOutlined.Share, stringResource(R.string.place_share), dark, onClick = onShare)
            if (datesOpen) SheetCircle(Sym.Close, stringResource(R.string.place_close), dark) { onDates(false) }
        }
        if (datesOpen && hasTime) {
            Box(Modifier.padding(top = 8.dp, bottom = 12.dp)) {
                StreetViewDates(pano, picture, shownYear, shownMonth, yawDeg, onPick = { onDates(false); onTimeTravel(it) }, onBack = { onDates(false) })
            }
        } else {
            val now = java.util.Calendar.getInstance()
            val age = captureAge(shownYear, shownMonth, now.get(java.util.Calendar.YEAR), now.get(java.util.Calendar.MONTH) + 1)
            Row(Modifier.padding(start = 20.dp, bottom = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                val line = MaterialTheme.typography.bodyMedium
                if (age != null) {
                    val res = if (age.first) R.plurals.timeline_age_years else R.plurals.timeline_age_months
                    Text(pluralStringResource(res, age.second, age.second) + if (hasTime) " \u00B7 " else "", style = line, color = SheetPalette.dim(dark))
                }
                if (hasTime) {
                    Row(linkModifier.dpadHighlight(RoundedCornerShape(8.dp)).clickable { onDates(true) }, verticalAlignment = Alignment.CenterVertically) {
                        Text(stringResource(R.string.street_view_dates), style = line, color = MaterialTheme.colorScheme.primary)
                        Icon(Sym.ChevronRight, null, Modifier.padding(start = 3.dp).size(20.dp), tint = SheetPalette.ink(dark))
                    }
                }
            }
        }
    }
}

/** The sheet of the place under the picture until the first step. */
@Composable
internal fun StreetViewPlaceSheet(place: StreetViewPlace, onShare: () -> Unit, onClose: () -> Unit, modifier: Modifier) {
    val dark = isAppInDarkTheme()
    SheetFace(modifier) {
        Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(place.name, style = MaterialTheme.typography.titleLarge, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            SheetCircle(if (place.saved) Sym.Bookmark else SymOutlined.Bookmark, stringResource(if (place.saved) R.string.place_saved else R.string.place_save), dark, onClick = place.onSave)
            SheetCircle(Sym.Close, stringResource(R.string.place_close), dark, onClick = onClose)
        }
        place.line?.takeIf { it.isNotBlank() }?.let {
            Text(it, style = MaterialTheme.typography.bodyMedium, color = SheetPalette.dim(dark), maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(start = 16.dp, end = 16.dp))
        }
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(start = 16.dp, end = 16.dp, top = 10.dp), horizontalArrangement = Arrangement.spacedBy(9.dp)) {
            SheetPill(Sym.Directions, stringResource(R.string.place_directions), true, place.onDirections)
            place.onStart?.let { SheetPill(Sym.Navigation, stringResource(R.string.place_start), false, it) }
            SheetPill(Sym.Share, stringResource(R.string.place_share), false, onShare)
        }
        if (place.picture != null) coil.compose.AsyncImage(
            model = place.picture, contentDescription = null, contentScale = ContentScale.Crop,
            modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp).fillMaxWidth().height(110.dp).clip(RoundedCornerShape(16.dp)),
        )
        Spacer(Modifier.height(12.dp))
    }
}

@Composable
private fun SheetFace(modifier: Modifier, content: @Composable () -> Unit) {
    val dark = isAppInDarkTheme()
    Surface(
        color = SheetPalette.bg(dark, isAppInAmoled()), contentColor = SheetPalette.ink(dark),
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp), modifier = modifier.fillMaxWidth().keepTouches(),
    ) {
        Column(Modifier.navigationBarsPadding()) {
            Box(Modifier.align(Alignment.CenterHorizontally).padding(top = 8.dp).size(32.dp, 4.dp).background(SheetPalette.dim(dark), CircleShape))
            content()
        }
    }
}

/** An action pill: 40 dp tall, an 18 dp glyph. */
@Composable
private fun SheetPill(icon: ImageVector, label: String, strong: Boolean, onClick: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val ink = if (strong) scheme.onPrimary else scheme.onSecondaryContainer
    Row(
        Modifier.height(40.dp).clip(CircleShape).background(if (strong) scheme.primary else scheme.secondaryContainer)
            .dpadHighlight(CircleShape).clickable(onClick = onClick).padding(start = 12.dp, end = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, contentDescription = null, tint = ink, modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(8.dp))
        Text(label, style = MaterialTheme.typography.labelLarge, color = ink, maxLines = 1)
    }
}

/** A 32 dp disc in a 48 dp touch box, the sheet's round actions. */
@Composable
private fun SheetCircle(icon: ImageVector, label: String, dark: Boolean, onClick: () -> Unit) {
    Box(Modifier.size(48.dp).dpadHighlight(CircleShape).clickable(onClick = onClick), contentAlignment = Alignment.Center) {
        Box(Modifier.size(32.dp).background(if (dark) Color(0xFF303030) else Color(0xFFF2F2F2), CircleShape), contentAlignment = Alignment.Center) {
            Icon(icon, contentDescription = label, modifier = Modifier.size(18.dp))
        }
    }
}

/** The place in the picture: its name on a white pill over a red and white pin, a little above the horizon in its direction. */
@Composable
internal fun PlaceBubble(name: String, bearingDeg: Double, yaw: () -> Float, pitch: () -> Float, fov: () -> Float) {
    BoxWithConstraints(Modifier.fillMaxSize().clipToBounds()) {
        val w = constraints.maxWidth.toFloat()
        val h = constraints.maxHeight.toFloat()
        val at = GroundArrows.project(bearingDeg, 2.3, yaw().toDouble(), pitch().toDouble(), fov().toDouble(), w, h) ?: return@BoxWithConstraints
        val up = with(LocalDensity.current) { 41.5.dp.toPx() }
        Column(
            Modifier.layout { m, _ ->
                val c = m.measure(Constraints())
                layout(0, 0) { c.place((at.x - c.width / 2f).roundToInt(), (at.y - up).roundToInt()) }
            },
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Box(Modifier.height(24.dp).background(Color.White, CircleShape).padding(horizontal = 10.dp), contentAlignment = Alignment.Center) {
                Text(name, fontSize = 14.sp, fontWeight = FontWeight.Medium, color = Color.Black, maxLines = 1)
            }
            Spacer(Modifier.height(6.dp))
            Canvas(Modifier.size(23.dp, 27.5.dp)) {
                val r = 11.5.dp.toPx()
                val c = Offset(size.width / 2f, r)
                // The head, and a tail along the two lines that touch it from the tip.
                val sinA = r / (size.height - r)
                val cosA = sqrt(1f - sinA * sinA)
                drawPath(
                    Path().apply { moveTo(c.x, size.height); lineTo(c.x - r * cosA, c.y + r * sinA); lineTo(c.x + r * cosA, c.y + r * sinA); close() },
                    Color(0xFFF1F1F1),
                )
                drawCircle(Color.White, r, c)
                drawCircle(Color(0xFFEA4335), 9.8.dp.toPx(), c)
                drawCircle(Color.White, 4.1.dp.toPx(), c)
            }
        }
    }
}

/** The two arrows of the split button: [inward] = both point at the middle (show the map), else out to the corners (fill the screen). */
internal fun DrawScope.drawSplitArrows(inward: Boolean) {
    val c = Offset(size.width / 2f, size.height / 2f)
    val t = 2.15.dp.toPx()
    val leg = 8.dp.toPx()
    val far = 9.14.dp.toPx()
    for (d in floatArrayOf(1f, -1f)) {
        // The corner of the head; its legs run back from it, away from where the arrow points.
        val corner = if (inward) c else Offset(c.x + d * far, c.y - d * far)
        val back = if (inward) d else -d
        fun bar(dx: Float, dy: Float) = drawRect(
            Color.White, Offset(minOf(corner.x, corner.x + dx), minOf(corner.y, corner.y + dy)), Size(kotlin.math.abs(dx), kotlin.math.abs(dy)),
        )
        bar(back * leg, -back * t)
        bar(back * t, -back * leg)
        val from = Offset(corner.x + back * t / 2f, corner.y - back * t / 2f)
        val to = if (inward) Offset(c.x + d * 9.2.dp.toPx(), c.y - d * 9.2.dp.toPx()) else c
        drawLine(Color.White, from, to, strokeWidth = t)
    }
}
