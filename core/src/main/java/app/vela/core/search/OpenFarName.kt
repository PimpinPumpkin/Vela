package app.vela.core.search

import app.vela.core.config.Calibration
import app.vela.core.config.CalibrationStore
import app.vela.core.model.LatLng
import app.vela.core.model.LatLngBounds
import app.vela.core.model.OsmKind
import app.vela.core.model.Place
import app.vela.core.model.distanceTo
import app.vela.core.util.PlaceNames
import kotlin.math.PI
import kotlin.math.atan
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.log2
import kotlin.math.pow
import kotlin.math.tan

/**
 * A search without Google that names a far city opens the city on its own, as Google Maps does
 * (SPEC 5.6, Without Google): "Berlin" searched from Munich opens Berlin's sheet with the map over
 * Berlin. Listed, the city led the rows, but the camera framed the rows near the view and the map
 * stayed where it was.
 *
 * Photon's first hit opens alone when it is named as typed (`PlaceNames` equal), is a settlement
 * or an area by its OpenStreetMap tag ([isArea]), and lies farther from the view's center than
 * [farM]; and none of Vela's own places named as typed is that near. A chain ("REWE") has a shop
 * as Photon's first hit and branches of its own near the view, so it still lists. An area that
 * opens on its own, here or over a wide view, is framed whole ([frame]).
 */
object OpenFarName {
    /** The least distance a hit must be from the view's center. Nearer, the list's camera frames
     *  it anyway (`ResultsFit.NEAR_M`, 40 km). */
    const val MIN_KM = 40.0

    /** The rule. Dial `openFarNameAlone`, 0 turns it off. */
    fun on(c: Calibration = CalibrationStore.latest): Boolean = c.tune("openFarNameAlone", 1.0) >= 0.5

    /** Dial `openFarNameKm`, 0 to 2000. */
    fun minKm(c: Calibration = CalibrationStore.latest): Double =
        c.tune("openFarNameKm", MIN_KM).takeIf { it.isFinite() }?.coerceIn(0.0, 2000.0) ?: MIN_KM

    /** Far is beyond the view's height ([viewSpanM]) or [minKm], whichever is more. */
    fun farM(viewSpanM: Double?, minKm: Double): Double = maxOf(viewSpanM ?: 0.0, minKm * 1000.0)

    /** `place=` values that are a settlement, an administrative area or an island. */
    private val PLACE_VALUES = setOf(
        "city", "town", "village", "municipality", "county", "state", "province", "region", "country", "island", "archipelago",
    )

    /** Photon's types for an administrative boundary that is a city, a county, a state or a country. */
    private val BOUNDARY_TYPES = setOf("city", "county", "state", "country")

    /** A settlement, an administrative area or an island: `place=` one of [PLACE_VALUES], or
     *  `boundary=administrative` that Photon types as one of [BOUNDARY_TYPES]. */
    fun isArea(kind: OsmKind?): Boolean = when (kind?.key) {
        "place" -> kind.value in PLACE_VALUES
        "boundary" -> kind.value == "administrative" && kind.type in BOUNDARY_TYPES
        else -> false
    }

    // ---- Framing ----

    /** The share of the screen a place sheet takes from the camera: `MapScreen` insets the camera
     *  by 56% of the height in portrait, and by a side panel of about 56% of the width in landscape. */
    const val SHEET_SHARE = 0.56

    /** The status bar and the search bar over the top of the map, in dp: portrait and landscape. */
    const val TOP_CHROME_DP = 114.0
    const val TOP_CHROME_LAND_DP = 80.0

    /** Room kept free around a framed area, in dp, and the least strip it is fitted in. */
    const val MARGIN_DP = 16.0
    private const val MIN_STRIP_DP = 120.0

    /** The world's width in dp at zoom 0 (MapLibre's 512-dp tiles). */
    private const val WORLD_DP = 512.0

    /** An extent this many zoom levels wider than its kind's zoom holds far parts (overseas
     *  territories, outlying islands): the kind's zoom frames it instead. */
    const val OVERSIZE_ZOOMS = 3.5

    const val MIN_FRAME_ZOOM = 3.0
    const val MAX_FRAME_ZOOM = 16.0

    /** Where the camera goes for an area opened on its own: its target and its zoom. */
    data class Frame(val center: LatLng, val zoom: Double)

    /** The zoom for an area of [kind] with no extent: country 5, state, province or region 7, county
     *  9, city 11, town 12.5, village or municipality 13.5. Null for an island, framed by its extent
     *  only, and for anything not an area. */
    fun kindZoom(kind: OsmKind?): Double? {
        if (kind == null || !isArea(kind)) return null
        return when (if (kind.key == "boundary") kind.type else kind.value) {
            "country" -> 5.0
            "state", "province", "region" -> 7.0
            "county" -> 9.0
            "city" -> 11.0
            "town" -> 12.5
            "village", "municipality" -> 13.5
            else -> null
        }
    }

    private fun mercY(lat: Double) = ln(tan(PI / 4 + Math.toRadians(lat.coerceIn(-85.0, 85.0)) / 2))
    private fun latOf(y: Double) = Math.toDegrees(2 * atan(exp(y)) - PI / 2)

    /** The zoom that fits [box] in [wDp] by [hDp]. Null for an empty box. */
    fun extentZoom(box: LatLngBounds, wDp: Double, hDp: Double): Double? {
        val lngSpan = (if (box.east < box.west) box.east + 360.0 else box.east) - box.west // across the date line
        val ySpan = mercY(box.north) - mercY(box.south)
        if (lngSpan <= 0.0 || ySpan <= 0.0 || wDp <= 0.0 || hDp <= 0.0) return null
        return minOf(log2(wDp * 360.0 / (WORLD_DP * lngSpan)), log2(hDp * 2 * PI / (WORLD_DP * ySpan)))
    }

    /**
     * [p], a settlement or an area opened on its own, framed whole in a strip [wDp] by [hDp] whose
     * middle lies [downDp] below the camera's center: Photon's extent fitted in the strip and
     * centered in it, else [p]'s point at the strip's middle at its kind's zoom ([kindZoom]). An
     * extent more than [OVERSIZE_ZOOMS] wider than its kind's zoom takes the kind's zoom. Null when
     * [on] is off or [p] is not an area: the place opens as any place.
     */
    fun frameIn(p: Place, on: Boolean, wDp: Double, hDp: Double, downDp: Double): Frame? {
        if (!on) return null
        val kind = p.osmKind?.takeIf { isArea(it) } ?: return null
        val byKind = kindZoom(kind)
        val box = kind.extent
        val byExtent = box?.let { extentZoom(it, wDp, hDp) }
        val useBox = box != null && byExtent != null && !(byKind != null && byExtent < byKind - OVERSIZE_ZOOMS)
        val zoom = (if (useBox) byExtent!! else byKind ?: return null).coerceIn(MIN_FRAME_ZOOM, MAX_FRAME_ZOOM)
        return aim(if (useBox) middleOf(box!!) else p.location, zoom, downDp)
    }

    /**
     * [frameIn] for a screen [screenWdp] by [screenHdp]: the strip a place sheet leaves above it
     * (portrait) or a side panel beside it (landscape), under the search bar, less [MARGIN_DP]
     * all round. The camera centers in the part the sheet leaves, so the strip's middle, below the
     * search bar, is half the bar's height under the camera's center.
     */
    fun frame(p: Place, on: Boolean, screenWdp: Double, screenHdp: Double): Frame? =
        strip(screenWdp, screenHdp) { w, h, down -> frameIn(p, on, w, h, down) }

    /** [box] framed whole in the same strip, no farther out than [minZoom]: a box that needs more is
     *  framed at [minZoom] around [point] (a city's whole municipality can be mostly water or farms). */
    fun frameBox(box: LatLngBounds, point: LatLng, minZoom: Double, screenWdp: Double, screenHdp: Double): Frame? =
        strip(screenWdp, screenHdp) { w, h, down ->
            val fit = extentZoom(box, w, h) ?: return@strip null
            if (fit < minZoom) aim(point, minZoom.coerceIn(MIN_FRAME_ZOOM, MAX_FRAME_ZOOM), down)
            else aim(middleOf(box), fit.coerceIn(MIN_FRAME_ZOOM, MAX_FRAME_ZOOM), down)
        }

    /** The camera [downDp] above [middle], so that point is in the strip's middle. */
    private fun aim(middle: LatLng, zoom: Double, downDp: Double): Frame =
        Frame(LatLng(latOf(mercY(middle.lat) + downDp * 2 * PI / (WORLD_DP * 2.0.pow(zoom))), middle.lng), zoom)

    private fun middleOf(box: LatLngBounds): LatLng {
        val east = if (box.east < box.west) box.east + 360.0 else box.east
        var lng = (box.west + east) / 2
        if (lng > 180.0) lng -= 360.0
        return LatLng(latOf((mercY(box.north) + mercY(box.south)) / 2), lng)
    }

    private fun strip(screenWdp: Double, screenHdp: Double, fit: (Double, Double, Double) -> Frame?): Frame? {
        val portrait = screenHdp >= screenWdp
        val top = if (portrait) TOP_CHROME_DP else TOP_CHROME_LAND_DP
        val w = (if (portrait) screenWdp else screenWdp * (1 - SHEET_SHARE)) - 2 * MARGIN_DP
        val camH = if (portrait) screenHdp * (1 - SHEET_SHARE) else screenHdp
        val h = camH - top - 2 * MARGIN_DP
        return fit(w.coerceAtLeast(MIN_STRIP_DP), h.coerceAtLeast(MIN_STRIP_DP), top / 2)
    }

    /**
     * Photon's first hit of [open] when it opens on its own, else null (the list shows). [own] are
     * Vela's own places for [query], [near] the view's center, [viewSpanM] the view's height.
     */
    fun alone(query: String, open: List<Place>, own: List<Place>, near: LatLng?, viewSpanM: Double?, on: Boolean, minKm: Double): Place? {
        if (!on) return null
        val at = near ?: return null
        val first = open.firstOrNull() ?: return null
        val q = PlaceNames.normalized(query)
        if (q.isEmpty() || PlaceNames.normalized(first.name) != q) return null
        if (!isArea(first.osmKind)) return null
        val far = farM(viewSpanM, minKm)
        if (first.location.distanceTo(at) <= far) return null
        if (own.any { PlaceNames.normalized(it.name) == q && it.location.distanceTo(at) <= far }) return null
        return first
    }
}
