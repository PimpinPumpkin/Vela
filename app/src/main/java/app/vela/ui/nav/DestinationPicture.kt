package app.vela.ui.nav

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.vela.R
import app.vela.core.model.LatLng
import app.vela.core.model.bearingTo
import app.vela.core.model.distanceTo
import app.vela.ui.dpadHighlight
import app.vela.ui.icons.Sym

/** The picture looks at the place when the route's end is this close to it; a panorama nearer to it than [AIM_MIN_M] cannot say where "toward it" is. */
internal const val DEST_AIM_MAX_M = 150.0
internal const val AIM_MIN_M = 6.0

/** Which way the destination's picture looks from the route's end: toward the place when it stands beside the end of the line (the route
 *  snaps to a road, the building is next to it), else along the way the route arrives. */
internal fun arrivalFacing(line: List<LatLng>, dest: LatLng?): Double {
    val end = line.lastOrNull() ?: return 0.0
    if (dest != null && end.distanceTo(dest) in 8.0..DEST_AIM_MAX_M) return end.bearingTo(dest)
    val from = line.asReversed().firstOrNull { it != end } ?: return 0.0
    return from.bearingTo(end)
}

/** How far down the picture (0..1) the place's entrance stands, [distanceM] from the camera: the camera is about a meter higher, and the
 *  thumbnail spans about 70 degrees from top to bottom. */
internal fun destDotY(distanceM: Double): Double =
    (0.5 + Math.toDegrees(kotlin.math.atan(1.0 / distanceM.coerceAtLeast(AIM_MIN_M))) / 70.0).coerceIn(0.5, 0.9)

/** The picture to draw: its address, the panorama and heading it was cut from, and where the red dot goes, if the place was aimed at. */
private class DestShot(val url: String, val panoId: String, val facing: Double, val dotY: Double?)

/**
 * The destination's card in the route sheet: its name and the street in front of it, with a red dot on the place when the picture could be
 * aimed at it. A tap on the picture opens Street View on the same panorama. It follows the photo settings, "Use Vela without Google" and
 * Low data mode, and asks only once the card is on screen.
 */
@Composable
internal fun DestinationPicture(name: String, line: List<LatLng>, dest: LatLng?, modifier: Modifier = Modifier) {
    val end = line.lastOrNull() ?: return
    if (name.isBlank() || !app.vela.ui.LoadPhotos.on.value || app.vela.ui.PhotosOnTap.on.value || app.vela.ui.GoogleFree.on.value || app.vela.core.data.LowDataMode.enabled) return
    val aim = dest?.takeIf { end.distanceTo(it) <= DEST_AIM_MAX_M }
    var shot by remember(end, aim) { mutableStateOf<DestShot?>(null) }
    var none by remember(end, aim) { mutableStateOf(false) }
    if (none) return
    var near by remember { mutableStateOf(false) }
    val height = LocalView.current.height
    LaunchedEffect(end, aim, near) {
        if (!near || shot != null) return@LaunchedEffect
        // No answer is not "none here": the card stays without a picture and asks again when it is next shown.
        val pano = try { StepPictures.lookUp?.invoke(end) } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Exception) { return@LaunchedEffect }
        if (pano == null) { none = true; return@LaunchedEffect }
        val at = LatLng(pano.lat, pano.lng)
        val gap = aim?.let { at.distanceTo(it) }?.takeIf { it >= AIM_MIN_M }
        val facing = if (aim != null && gap != null) at.bearingTo(aim) else arrivalFacing(line, dest)
        // The calibrated thumbnail is a small one; the card asks for it at twice the size.
        val url = app.vela.core.config.CalibrationStore.latest.streetViewThumb(pano.panoId, facing).replace("w=408&h=240", "w=816&h=480")
        shot = DestShot(url, pano.panoId, facing, gap?.let(::destDotY))
    }
    val card = RoundedCornerShape(16.dp)
    val picture = RoundedCornerShape(12.dp)
    Column(
        modifier.fillMaxWidth().clip(card).background(MaterialTheme.colorScheme.surfaceVariant)
            .onGloballyPositioned { val b = it.boundsInWindow(); near = b.height > 0f && b.top < height },
    ) {
        Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Sym.Place, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(24.dp))
            Spacer(Modifier.width(16.dp))
            Text(name, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        val s = shot
        // Its room is held from the first frame, so nothing moves when it arrives.
        Box(
            Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 16.dp).aspectRatio(1.657f).clip(picture)
                .background(MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.12f))
                .then(if (s != null) Modifier.dpadHighlight(picture).clickable { StepPictures.open?.invoke(s.panoId, end, s.facing) } else Modifier),
        ) {
            if (s != null) {
                coil.compose.AsyncImage(
                    model = s.url, contentDescription = stringResource(R.string.place_street_view), contentScale = ContentScale.Crop,
                    modifier = Modifier.matchParentSize(), onError = { none = true },
                )
                s.dotY?.let { y ->
                    Canvas(Modifier.matchParentSize()) {
                        val at = Offset(size.width / 2f, size.height * y.toFloat())
                        drawCircle(Color.White, radius = 12.dp.toPx(), center = at)
                        drawCircle(Color(0xFFDC362E), radius = 10.4.dp.toPx(), center = at)
                        drawCircle(Color.White, radius = 3.3.dp.toPx(), center = at)
                    }
                }
            }
        }
    }
}
