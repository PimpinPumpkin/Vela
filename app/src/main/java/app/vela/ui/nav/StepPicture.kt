package app.vela.ui.nav

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.vela.R
import app.vela.core.model.LatLng
import app.vela.core.model.Maneuver
import app.vela.core.model.ManeuverType
import app.vela.core.model.StreetViewPano
import app.vela.core.model.bearingTo
import app.vela.ui.SheetPalette
import app.vela.ui.dpadHighlight
import app.vela.ui.theme.isAppInDarkTheme

/**
 * A Street View picture on each step of a walk or ride, looking the way the step goes, so a corner is known when you reach it. The
 * panorama is looked up once per place, only for a row that stays on screen, and never with "Load photos" off or on tap, "Use Vela
 * without Google" on, Low data mode, or no connection.
 */
object StepPictures {
    /** The trip shown is on foot or by bike. */
    val shown = mutableStateOf(false)
    /** Set by the view model: the panorama nearest a point. */
    var lookUp: (suspend (LatLng) -> StreetViewPano?)? = null
    /** Set by the view model: opens Street View on a panorama at a point, facing a heading. */
    var open: ((panoId: String, at: LatLng, facing: Double) -> Unit)? = null

    /** A row passing by on a fling asks for nothing. */
    internal const val SETTLE_MS = 300L

    /** A step's picture and the panorama it was cut from; both "" = asked, and there is none here. */
    private val urls = object : LinkedHashMap<String, Pair<String, String>>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Pair<String, String>>?) = size > 300
    }

    internal fun allowed(): Boolean = shown.value && app.vela.ui.LoadPhotos.on.value && !app.vela.ui.PhotosOnTap.on.value &&
        !app.vela.ui.GoogleFree.on.value && !app.vela.core.data.LowDataMode.enabled

    /** The point to a meter and the way to 10 degrees: one step always asks for one picture. */
    internal fun key(at: LatLng, facing: Double): String =
        String.format(java.util.Locale.ROOT, "%.5f,%.5f,%d", at.lat, at.lng, Math.floorMod(Math.round(facing / 10.0).toInt(), 36))

    /** The heading a picture is cut at. */
    private fun cut(facing: Double): Double = Math.floorMod(Math.round(facing / 10.0).toInt(), 36) * 10.0

    internal fun known(key: String): String? = synchronized(urls) { urls[key]?.first }

    /** A tap on the picture: Street View on the same panorama, looking the same way. */
    internal fun tap(at: LatLng, facing: Double) {
        val pano = synchronized(urls) { urls[key(at, facing)]?.second }
        if (!pano.isNullOrEmpty()) open?.invoke(pano, at, cut(facing))
    }

    internal suspend fun url(at: LatLng, facing: Double): String? {
        val key = key(at, facing)
        known(key)?.let { return it.ifEmpty { null } }
        val pano = try { lookUp?.invoke(at) } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Exception) { return null } // no answer is not "none here"
        val url = pano?.let { app.vela.core.config.CalibrationStore.latest.streetViewThumb(it.panoId, cut(facing)) }.orEmpty()
        synchronized(urls) { urls[key] = url to pano?.panoId.orEmpty() }
        return url.ifEmpty { null }
    }
}

/** Which way each of [steps] goes: toward the next one's point. The last keeps the way it is reached by; null with a single step. */
internal fun stepFacing(steps: List<Maneuver>, i: Int): Double? = when {
    i < 0 || i > steps.lastIndex || steps.size < 2 -> null
    i < steps.lastIndex && steps[i].location != steps[i + 1].location -> steps[i].location.bearingTo(steps[i + 1].location)
    i > 0 -> stepFacing(steps, i - 1)
    else -> null
}

/** The picture at a step's end of the row. It takes its room at once, so nothing moves when it arrives; with no picture there it goes. */
@Composable
internal fun StepPicture(m: Maneuver, facing: Double?) {
    if (facing == null || m.type == ManeuverType.DEPART || !StepPictures.allowed()) return
    val key = remember(m.location, facing) { StepPictures.key(m.location, facing) }
    var url by remember(key) { mutableStateOf(StepPictures.known(key)) }
    if (url == "") return
    var near by remember { mutableStateOf(false) }
    val height = LocalView.current.height
    LaunchedEffect(key, near) {
        if (!near || url != null) return@LaunchedEffect
        kotlinx.coroutines.delay(StepPictures.SETTLE_MS)
        url = StepPictures.url(m.location, facing) ?: ""
    }
    val shape = RoundedCornerShape(8.dp)
    Box(
        Modifier.size(width = 72.dp, height = 56.dp).clip(shape).background(SheetPalette.dim(isAppInDarkTheme() || LocalStepsOnDark.current).copy(alpha = 0.18f))
            .onGloballyPositioned { val b = it.boundsInWindow(); near = b.height > 0f && b.top < height }
            // Over the row's own tap: the picture opens Street View, the rest of the row shows the step on the map.
            .then(if (url != null) Modifier.dpadHighlight(shape).clickable { StepPictures.tap(m.location, facing) } else Modifier),
    ) {
        url?.let {
            coil.compose.AsyncImage(model = it, contentDescription = stringResource(R.string.place_street_view), contentScale = ContentScale.Crop, modifier = Modifier.size(width = 72.dp, height = 56.dp), onError = { url = "" })
        }
    }
}
