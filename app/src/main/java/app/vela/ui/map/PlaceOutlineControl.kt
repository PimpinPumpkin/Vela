package app.vela.ui.map

import androidx.compose.runtime.snapshotFlow
import app.vela.core.data.footprint.AreaFitBounds
import app.vela.core.data.footprint.AreaHint
import app.vela.core.data.footprint.Footprint
import app.vela.core.data.footprint.FootprintBounds
import app.vela.core.data.footprint.FootprintRemote
import app.vela.core.data.footprint.FootprintRules
import app.vela.core.data.footprint.GoogleBuilding
import app.vela.core.data.footprint.HighlightKind
import app.vela.core.data.footprint.PlaceFootprint
import app.vela.core.model.LatLng
import app.vela.core.model.LatLngBounds
import app.vela.core.model.Place
import app.vela.ui.PlaceOutline
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** What decides the outline: the open place with the parts of it that say what it is. */
internal data class OutlinePlace(val id: String, val name: String, val at: LatLng, val category: String?, val areaType: String?, val viewport: LatLngBounds?) {
    val kind: HighlightKind get() = FootprintRules.kindOf(category, areaType)
    val hint: AreaHint get() = FootprintRules.hintOf(category, areaType)
}

/** The place whose outline belongs on the map, or null: with a route up its line is what counts, and
 *  a drive keeps only the building it goes to. A point (a dropped pin, a coordinate) is no place. */
internal fun outlinePlaceOf(state: MapUiState): OutlinePlace? {
    val p = state.selected ?: return null
    if (p.id.startsWith("pin:") || p.id.startsWith("shape:") || p.locationHidden) return null
    if (state.directionsOpen && !state.navigating || state.transitNav != null || state.streetView != null) return null
    val o = OutlinePlace(p.id, p.name, p.location, p.category, p.areaType, p.viewport)
    if (o.kind == HighlightKind.NONE || state.navigating && o.kind != HighlightKind.BUILDING) return null
    return o
}

/** The lowest zoom each kind is framed at: a city or a neighborhood never as a dot in its own
 *  municipality, a street never from far above. */
internal fun outlineMinZoom(kind: HighlightKind, hint: AreaHint): Double = when {
    kind == HighlightKind.STREET -> 10.5
    hint == AreaHint.CITY -> 9.5
    hint == AreaHint.NEIGHBORHOOD -> 11.5
    else -> 0.0
}

/** The box the camera frames an outline by: the main body of a country, a region or a city, whose far
 *  islands and territories are drawn and not framed. */
internal fun outlineBox(outline: Footprint, hint: AreaHint, at: LatLng): LatLngBounds? {
    val rings = outline.fills.flatten() + outline.lines
    return when (hint) {
        AreaHint.COUNTRY -> AreaFitBounds.countryOf(rings, at)
        AreaHint.REGION, AreaHint.CITY -> AreaFitBounds.areaOf(rings, at)
        else -> FootprintBounds.of(rings)
    }
}

/**
 * Keeps [PlaceOutline.shown] on the open place's outline. An area or a street is framed by it as well,
 * unless the place's reply gave its own box, which the map opened on; that box gives way only when it is
 * much wider than the land. Never after the map was moved by hand.
 */
internal class PlaceOutlineControl(
    private val scope: CoroutineScope,
    private val state: StateFlow<MapUiState>,
    /** Moves the map onto this box: a box, the place's point, the lowest zoom. */
    private val frame: (id: String, box: LatLngBounds, point: LatLng, minZoom: Double) -> Unit,
    /** The area with this id is outlined, so its pin goes; null for none. */
    private val outlinedArea: (id: String?) -> Unit,
) {
    private val resolver = PlaceFootprint()

    /** Uptime of the last pan by hand. */
    @Volatile var pannedAtMs = 0L

    /** The open place and when it opened: its category can come later and find the outline again. */
    private var openId: String? = null
    private var openedAtMs = 0L

    fun start() {
        FootprintRemote.log = { line -> android.util.Log.d(TAG, line) }
        scope.launch {
            combine(state, snapshotFlow { PlaceOutline.on.value }) { s, on -> if (on) outlinePlaceOf(s) else null }
                .distinctUntilChanged()
                .collectLatest { p ->
                    if (p?.id != openId) { openId = p?.id; openedAtMs = android.os.SystemClock.uptimeMillis() }
                    if (p == null || PlaceOutline.shown.value?.id != p.id) clear()
                    if (p != null) show(p)
                }
        }
    }

    private fun clear() {
        if (PlaceOutline.shown.value == null) return
        PlaceOutline.shown.value = null
        outlinedArea(null)
    }

    private suspend fun show(p: OutlinePlace) {
        val key = "${p.name}|${p.kind}|${p.hint}|${p.at.lat}|${p.at.lng}"
        var out = resolver.resolve(key, p.name, p.category, p.areaType, p.at)
        // A tile the shape runs into did not load: nothing is drawn yet, and it is asked again. Closing the place ends this.
        var tries = 0
        while (out.footprint == null && PlaceFootprint.tileMissing(out.reason) && tries < TILE_TRIES) {
            delay(TILE_RETRY_MS * ++tries)
            out = resolver.resolve(key, p.name, p.category, p.areaType, p.at)
        }
        android.util.Log.d(TAG, "${out.kind} ${out.reason} in ${out.ms} ms")
        val fp = out.footprint ?: return clear()
        PlaceOutline.shown.value = PlaceOutline.Shown(p.id, fp)
        if (FootprintRules.isAdminArea(p.category, p.areaType)) outlinedArea(p.id)
        if (fp.kind == HighlightKind.BUILDING) return googlesBuilding(p)
        if (pannedAtMs > openedAtMs) return
        val box = withContext(Dispatchers.Default) { outlineBox(fp, p.hint, p.at) } ?: return
        val own = p.viewport
        val wide = p.hint == AreaHint.COUNTRY || p.hint == AreaHint.REGION
        if (own != null && !(wide && AreaFitBounds.tighter(box, own))) return
        if (pannedAtMs <= openedAtMs) frame(p.id, box, p.at, outlineMinZoom(fp.kind, p.hint))
    }

    /** The open data says to tint a building; where Google's own tiles are on the phone, the building is theirs: the shapes of one id, which
     *  is what Google fills (its wings are one building or several by its data, not by shared walls). The tiles may still be on their way
     *  while the camera flies there, so they are looked for a few times; closing the place ends this. */
    private suspend fun googlesBuilding(p: OutlinePlace) {
        for (n in 1..TILE_TRIES) {
            val own = withContext(Dispatchers.IO) { GoogleBuilding.at(GoogleAreas.buildingTiles(p.at.lat, p.at.lng), p.at) }
            if (own != null) {
                PlaceOutline.shown.value = PlaceOutline.Shown(p.id, own)
                android.util.Log.d(TAG, "google building pieces=${own.fills.size} m2=${own.m2.toLong()}")
                return
            }
            delay(TILE_RETRY_MS * n)
        }
    }

    private companion object {
        const val TAG = "VelaOutline"
        const val TILE_TRIES = 3
        const val TILE_RETRY_MS = 1_500L
    }
}

/** The view an area opens on when its reply gave a box, or null. */
internal fun viewportFrame(p: Place, screenWdp: Double, screenHdp: Double): app.vela.core.search.OpenFarName.Frame? {
    val box = p.viewport ?: return null
    if (!FootprintRules.isAdminArea(p.category, p.areaType)) return null
    return app.vela.core.search.OpenFarName.frameBox(box, p.location, 0.0, screenWdp, screenHdp)
}
