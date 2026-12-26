package app.vela.ui.map

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PointF
import android.graphics.RectF
import android.graphics.Typeface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import app.vela.core.indoor.ConnectorKind
import app.vela.core.indoor.IndoorFill
import app.vela.core.indoor.IndoorFloors
import app.vela.core.indoor.IndoorShapes
import app.vela.core.indoor.IndoorVenue
import app.vela.core.indoor.Room
import app.vela.core.indoor.RoomFill
import app.vela.core.indoor.RoomKind
import app.vela.core.model.LatLng
import app.vela.core.model.Place
import kotlin.math.max
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import androidx.lifecycle.repeatOnLifecycle
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.Style
import org.maplibre.android.style.expressions.Expression
import org.maplibre.android.style.layers.CircleLayer
import org.maplibre.android.style.layers.FillLayer
import org.maplibre.android.style.layers.Layer
import org.maplibre.android.style.layers.LineLayer
import org.maplibre.android.style.layers.Property
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.layers.SymbolLayer
import org.maplibre.android.style.layers.TransitionOptions
import org.maplibre.android.style.sources.GeoJsonSource

/**
 * Indoor maps, the map side (SPEC 6.4a): one GeoJSON source per venue holding every floor, ten layers above the basemap's buildings
 * and below its labels, and a floor change that is one filter swap: nothing is fetched or rebuilt. Rooms are filled by use
 * ([fillFor]), corridors lighter than the floor, walls a darker line that thickens with zoom. The slab is the floor itself, nearly
 * opaque over the footprint, so the building under it is dimmed. Show and hide are a 200 ms fade. A venue with no mapped interior
 * draws nothing.
 */
internal object IndoorLayer {
    /** Zoom from which the interior draws (deep zoom inside a mapped venue). */
    const val MIN_ZOOM = 17.5

    /** Zoom from which common areas and platforms show their names. */
    const val ROOM_LABEL_ZOOM = 18.5f

    /** The slab's opacity: the building under the selected floor shows through, dimmed. */
    const val SLAB_ALPHA = 0.92f

    private const val SRC = "vela-indoor-src"
    private const val L_SLAB = "vela-indoor-slab"
    private const val L_ROOMS = "vela-indoor-rooms"
    private const val L_ROOMLINE = "vela-indoor-roomline"
    private const val L_CORR = "vela-indoor-corr"
    private const val L_OUTLINE = "vela-indoor-outline"
    private const val L_RLABEL = "vela-indoor-roomlabels"
    private const val L_ENT = "vela-indoor-entrances"
    private const val L_CONN = "vela-indoor-connectors"
    private const val L_DOTS = "vela-indoor-dots"
    private const val L_PINS = "vela-indoor-pins"
    private val ALL = listOf(L_SLAB, L_ROOMS, L_ROOMLINE, L_CORR, L_OUTLINE, L_RLABEL, L_ENT, L_CONN, L_DOTS, L_PINS)
    private val LEVELLED = listOf(L_SLAB, L_ROOMS, L_ROOMLINE, L_CORR, L_RLABEL, L_ENT, L_CONN, L_DOTS, L_PINS)
    private const val IMG_ENTRANCE = "vela-indoor-entrance"
    private const val FADE_MS = 200L

    /** A tenant's name stands right or left of its pin, else under or over it. */
    private val LABEL_SLOTS: Array<Any> = arrayOf(
        Property.TEXT_ANCHOR_LEFT, arrayOf(1.1f, -1.0f), Property.TEXT_ANCHOR_RIGHT, arrayOf(-1.1f, -1.0f),
        Property.TEXT_ANCHOR_TOP, arrayOf(0f, 0.35f), Property.TEXT_ANCHOR_BOTTOM, arrayOf(0f, -2.0f),
    )

    /** Colors of one theme as hex strings (the pure builder needs no android Color). */
    internal data class Palette(
        val ground: String, val room: String, val roomUpper: String, val bare: String, val corridor: String,
        val food: String, val toilets: String, val transit: String, val common: String, val other: String, val service: String,
        val wall: String, val outline: String, val halo: String, val ring: String, val labelInk: String, val transitInk: String,
    )

    internal val DARK = Palette(
        ground = "#2f374c", room = "#404968", roomUpper = "#3d4663", bare = "#2b3b65", corridor = "#38415a",
        food = "#5b4a3d", toilets = "#47416a", transit = "#2a5159", common = "#353e56", other = "#3a4157", service = "#38415b",
        wall = "#5c6684", outline = "#000000", halo = "#16181d", ring = "#1b2330", labelInk = "#bdc1c6", transitInk = "#7fd1c7",
    )
    internal val LIGHT = Palette(
        ground = "#f3f4f6", room = "#dfe6f3", roomUpper = "#e3e9f4", bare = "#e6e9ef", corridor = "#fdfdfe",
        food = "#fbe3cc", toilets = "#e8e1f6", transit = "#d3ecee", common = "#eef0f3", other = "#e6e5e1", service = "#d6d9de",
        wall = "#9aa0a6", outline = "#5f6368", halo = "#ffffff", ring = "#ffffff", labelInk = "#5f6368", transitInk = "#00796b",
    )

    // ---- Pure parts (unit tested) ---------------------------------------------------------------

    /** The fill of a room by use; shops on the floor the venue opens on have a color of their own. */
    fun fillFor(fill: RoomFill, openingFloor: Boolean, dark: Boolean): String {
        val p = if (dark) DARK else LIGHT
        return when (fill) {
            RoomFill.SHOP -> if (openingFloor) p.room else p.roomUpper
            RoomFill.FOOD -> p.food
            RoomFill.TOILETS -> p.toilets
            RoomFill.TRANSIT -> p.transit
            RoomFill.COMMON -> p.common
            RoomFill.SERVICE -> p.service
            RoomFill.ROOM -> p.other
        }
    }

    /** A room gets a text label of its own when it is a named common area or platform; a named shop is a pin. */
    fun roomLabeled(r: Room): Boolean = r.name != null && r.kind == RoomKind.COMMON && r.polygon.size >= 3

    /** Whether the camera [center] is over [v] (its outline box, padded so a mall edge or a station's tracks
     *  next to it still count: the padding reaches the distance the venue lookup itself accepts). */
    fun near(v: IndoorVenue, center: LatLng): Boolean {
        if (v.outline.isEmpty()) return false
        val s = v.outline.minOf { it.lat }; val n = v.outline.maxOf { it.lat }
        val w = v.outline.minOf { it.lng }; val e = v.outline.maxOf { it.lng }
        val nearLat = IndoorShapes.NEAR_M / 111_320.0
        val nearLng = nearLat / kotlin.math.cos(Math.toRadians(center.lat)).coerceAtLeast(0.1)
        val padLat = max(max(0.0003, (n - s) * 0.15), nearLat)
        val padLng = max(max(0.0004, (e - w) * 0.15), nearLng)
        return center.lat in (s - padLat)..(n + padLat) && center.lng in (w - padLng)..(e + padLng)
    }

    /** The interior draws: zoomed in, over a venue whose interior rooms or corridors are mapped. */
    fun visible(zoom: Double, v: IndoorVenue?, center: LatLng): Boolean =
        v != null && v.levels.any { it.rooms.isNotEmpty() || it.corridors.isNotEmpty() } && zoom >= MIN_ZOOM && near(v, center)

    /** Blue pins and labels for shops, orange for food and drink; the rest keep their group color. */
    fun inkFor(group: String, dark: Boolean): String = when (group) {
        "food", "cafe" -> if (dark) "#f0b177" else "#c25b00"
        "shop", "default" -> if (dark) "#68b0f0" else "#1a73e8"
        else -> if (dark) "#bdc1c6" else PoiIcons.colorFor(group)
    }

    /** "food" -> the category line the place sheet shows for an indoor tenant. */
    fun categoryLabel(group: String): String = when (group) {
        "food" -> "Restaurant"; "cafe" -> "Cafe"; "shop" -> "Store"; "health" -> "Health"
        "lodging" -> "Hotel"; "fuel" -> "Gas station"; "parking" -> "Parking"; "edu" -> "Education"
        "civic" -> "Services"; "culture" -> "Attraction"; "sport" -> "Sports"; "transit" -> "Transit"
        else -> "Shop"
    }

    /** The place a tapped tenant opens (the existing open-a-place path seeds the sheet from it). */
    fun placeOf(name: String, group: String, lat: Double, lng: Double, levelLabel: String, osmId: String): Place =
        Place(
            id = "indoor:" + osmId.ifBlank { "$name@$lat,$lng" },
            name = name,
            location = LatLng(lat, lng),
            category = categoryLabel(group),
            address = "Level $levelLabel",
        )

    /** Mixes hex color [a] toward [b] by [t] (0..1); how the dark service fill was derived (#404968 45% toward the ground). */
    internal fun mix(a: String, b: String, t: Double): String {
        fun ch(h: String, i: Int) = h.substring(1 + 2 * i, 3 + 2 * i).toInt(16)
        return "#" + (0..2).joinToString("") { i ->
            "%02x".format((ch(a, i) + (ch(b, i) - ch(a, i)) * t).roundToInt().coerceIn(0, 255))
        }
    }

    private fun esc(s: String): String = buildString(s.length + 2) {
        for (c in s) when {
            c == '"' -> append("\\\""); c == '\\' -> append("\\\\")
            c < ' ' -> append("\\u%04x".format(c.code))
            else -> append(c)
        }
    }

    private fun coord(p: LatLng) = "[${p.lng},${p.lat}]"
    private fun ringJson(r: List<LatLng>): String = (r + r.first()).joinToString(",", "[", "]") { coord(it) }

    /**
     * The whole venue as one GeoJSON FeatureCollection: per floor a `slab` (the footprint, bare color when
     * the floor has no rooms), `room` polygons (rooms and closed corridors, `c` the fill by use), `corrline`
     * paths, `rlabel` points (named common areas and platforms), `poi` points (tenants), `conn` points
     * (connectors) and `ent` points (entrances, on the entrance level or the default floor); plus one
     * level-less `outline` line. `level` is the selector floor ([IndoorFloors]): a fractional technical level
     * draws with the floor it is folded into. [hasIcon] says which `vela-poi-<group>` images the style holds
     * (a cafe without one gets the food pin, any other the default pin).
     */
    fun geoJson(v: IndoorVenue, dark: Boolean, hasIcon: (String) -> Boolean = { true }): String {
        val pal = if (dark) DARK else LIGHT
        val floors = IndoorFloors.of(v)
        val floorOf = HashMap<String, String>()
        for (f in floors) for (m in f.members) floorOf[m] = f.ref
        val labelOf = floors.associate { it.ref to it.label }
        val defRef = IndoorUi.defaultLevel(v)
        val sb = StringBuilder(8192).append("{\"type\":\"FeatureCollection\",\"features\":[")
        var first = true
        fun feat(geom: String, props: String) {
            if (!first) sb.append(',')
            first = false
            sb.append("{\"type\":\"Feature\",\"geometry\":").append(geom).append(",\"properties\":{").append(props).append("}}")
        }
        fun poly(r: List<LatLng>) = "{\"type\":\"Polygon\",\"coordinates\":[${ringJson(r)}]}"
        fun point(p: LatLng) = "{\"type\":\"Point\",\"coordinates\":${coord(p)}}"
        fun s(k: String, value: String) = "\"$k\":\"${esc(value)}\""
        if (v.outline.size >= 3) {
            feat("{\"type\":\"LineString\",\"coordinates\":${ringJson(v.outline)}}", s("kind", "outline"))
        }
        if (v.outline.size >= 3) for (f in floors) {
            val hasRooms = v.levels.any { it.ref in f.members && (it.rooms.isNotEmpty() || it.corridors.any { c -> c.closed }) }
            feat(poly(v.outline), s("kind", "slab") + "," + s("level", f.ref) + "," + s("c", if (hasRooms) pal.ground else pal.bare))
        }
        for (lv in v.levels) {
            val ref = floorOf[lv.ref] ?: lv.ref
            val floorLabel = labelOf[ref] ?: lv.displayName
            // Fills largest first, so a shop inside a concourse area or a corridor draws on top of it.
            val fills = ArrayList<Pair<List<LatLng>, String>>()
            for (cr in lv.corridors) if (cr.closed && cr.path.size >= 3) fills.add(cr.path to pal.corridor)
            for (r in lv.rooms) if (r.polygon.size >= 3) fills.add(r.polygon to fillFor(IndoorFill.of(r), ref == defRef, dark))
            for ((ring, c) in fills.sortedByDescending { IndoorShapes.areaM2(it.first) }) {
                feat(poly(ring), s("kind", "room") + "," + s("level", ref) + "," + s("c", c))
            }
            for (r in lv.rooms) if (roomLabeled(r)) {
                val ink = if (IndoorFill.of(r) == RoomFill.TRANSIT) pal.transitInk else pal.labelInk
                feat(point(IndoorShapes.labelPoint(r.polygon)), s("kind", "rlabel") + "," + s("level", ref) + "," + s("name", r.name!!) + "," + s("ink", ink))
            }
            for (cr in lv.corridors) if (!cr.closed && cr.path.size >= 2) {
                feat("{\"type\":\"LineString\",\"coordinates\":${cr.path.joinToString(",", "[", "]") { coord(it) }}}", s("kind", "corrline") + "," + s("level", ref))
            }
            for (p in lv.pois) {
                val g = p.category
                val icon = if (hasIcon(g)) g else if (g == "cafe" && hasIcon("food")) "food" else "default"
                feat(point(p.point), s("kind", "poi") + "," + s("level", ref) + "," + s("name", p.name) + "," + s("icon", "vela-poi-$icon") +
                    "," + s("group", g) + "," + s("ink", inkFor(g, dark)) + "," + s("lv", floorLabel) + "," + s("oid", p.osmId))
            }
            for (c in lv.connectors) {
                feat(point(c.point), s("kind", "conn") + "," + s("level", ref) + "," + s("icon", connectorImage(c.kind)))
            }
        }
        for (e in v.entrances) {
            val ref = e.level?.let { floorOf[it] } ?: defRef ?: continue
            feat(point(e.point), s("kind", "ent") + "," + s("level", ref) + ",\"bearing\":${e.bearing}")
        }
        return sb.append("]}").toString()
    }

    private fun connectorImage(k: ConnectorKind) = "vela-indoor-" + k.name.lowercase()

    // ---- Style side -----------------------------------------------------------------------------

    private fun kindIs(kind: String) = Expression.eq(Expression.get("kind"), Expression.literal(kind))
    private fun levelIs(ref: String?) = Expression.eq(Expression.get("level"), Expression.literal(ref ?: ""))
    private fun filterFor(kind: String, ref: String?) = Expression.all(kindIs(kind), levelIs(ref))
    private val FADE = TransitionOptions(FADE_MS, 0)

    /** A linear zoom curve through (zoom, value) stops. */
    private fun byZoom(vararg stops: Pair<Float, Float>): Expression =
        Expression.interpolate(Expression.linear(), Expression.zoom(), *stops.map { Expression.stop(it.first, it.second) }.toTypedArray())

    /** Adds the source and the layers for [json] (idempotent: the previous venue is removed first). */
    fun apply(context: Context, style: Style, json: String, dark: Boolean, level: String?) {
        clear(style)
        PoiIcons.addTo(context, style)
        ensureIcons(style, dark)
        val kept = style.getSourceAs<GeoJsonSource>(SRC)
        if (kept != null) kept.setGeoJson(json) else style.addSource(GeoJsonSource(SRC, json))
        val pal = if (dark) DARK else LIGHT
        val ink = Expression.get("ink")
        val halo = Expression.color(android.graphics.Color.parseColor(pal.halo))
        val layers = listOf<Layer>(
            FillLayer(L_SLAB, SRC).withProperties(
                PropertyFactory.fillColor(Expression.toColor(Expression.get("c"))),
                PropertyFactory.fillOpacity(0f), PropertyFactory.fillAntialias(false),
            ).also { it.setFilter(filterFor("slab", level)) },
            FillLayer(L_ROOMS, SRC).withProperties(
                PropertyFactory.fillColor(Expression.toColor(Expression.get("c"))),
                PropertyFactory.fillOpacity(0f),
            ).also { it.setFilter(filterFor("room", level)) },
            // Walls: a darker line that grows with zoom (hairline at z16, 2 dp at z20).
            LineLayer(L_ROOMLINE, SRC).withProperties(
                PropertyFactory.lineColor(android.graphics.Color.parseColor(pal.wall)),
                PropertyFactory.lineWidth(byZoom(16f to 0.4f, 18f to 0.9f, 19f to 1.3f, 20f to 2f)),
                PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND),
                PropertyFactory.lineOpacity(0f),
            ).also { it.setFilter(filterFor("room", level)) },
            LineLayer(L_CORR, SRC).withProperties(
                PropertyFactory.lineColor(android.graphics.Color.parseColor(pal.corridor)),
                PropertyFactory.lineWidth(byZoom(16f to 2f, 18f to 5f, 20f to 12f)),
                PropertyFactory.lineCap(Property.LINE_CAP_ROUND), PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND),
                PropertyFactory.lineOpacity(0f),
            ).also { it.setFilter(filterFor("corrline", level)) },
            LineLayer(L_OUTLINE, SRC).withProperties(
                PropertyFactory.lineColor(android.graphics.Color.parseColor(pal.outline)),
                PropertyFactory.lineWidth(byZoom(16f to 1.2f, 18f to 1.8f, 20f to 2.6f)),
                PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND),
                PropertyFactory.lineOpacity(0f),
            ).also { it.setFilter(kindIs("outline")) },
            // Names of common areas and platforms, inside the room, from z18.5; collision on, no sort key.
            SymbolLayer(L_RLABEL, SRC).withProperties(
                PropertyFactory.textField(Expression.get("name")), PropertyFactory.textFont(arrayOf("Noto Sans Regular")),
                PropertyFactory.textSize(byZoom(ROOM_LABEL_ZOOM to 11f, 20f to 13f)), PropertyFactory.textMaxWidth(6f),
                PropertyFactory.textColor(Expression.toColor(ink)), PropertyFactory.textHaloColor(halo), PropertyFactory.textHaloWidth(1.2f),
                PropertyFactory.textAllowOverlap(false), PropertyFactory.textPadding(4f),
                PropertyFactory.textOpacity(0f),
            ).also { it.setFilter(filterFor("rlabel", level)); it.minZoom = ROOM_LABEL_ZOOM },
            SymbolLayer(L_ENT, SRC).withProperties(
                PropertyFactory.iconImage(IMG_ENTRANCE), PropertyFactory.iconRotate(Expression.get("bearing")),
                PropertyFactory.iconRotationAlignment(Property.ICON_ROTATION_ALIGNMENT_MAP),
                PropertyFactory.iconAllowOverlap(true), PropertyFactory.iconIgnorePlacement(true),
                PropertyFactory.iconOpacity(0f),
            ).also { it.setFilter(filterFor("ent", level)) },
            SymbolLayer(L_CONN, SRC).withProperties(
                PropertyFactory.iconImage(Expression.get("icon")), PropertyFactory.iconAllowOverlap(false),
                PropertyFactory.iconOpacity(0f),
            ).also { it.setFilter(filterFor("conn", level)) },
            // The dot a tenant keeps when its pin loses the collision: a small blue or orange dot.
            CircleLayer(L_DOTS, SRC).withProperties(
                PropertyFactory.circleColor(Expression.toColor(ink)), PropertyFactory.circleRadius(3.3f),
                PropertyFactory.circleOpacity(0f),
                PropertyFactory.circleStrokeColor(halo), PropertyFactory.circleStrokeWidth(0.8f),
                PropertyFactory.circleStrokeOpacity(0f),
            ).also { it.setFilter(filterFor("poi", level)) },
            SymbolLayer(L_PINS, SRC).withProperties(
                PropertyFactory.iconImage(Expression.get("icon")), PropertyFactory.iconAnchor(Property.ICON_ANCHOR_BOTTOM),
                PropertyFactory.iconAllowOverlap(false), PropertyFactory.iconOptional(false),
                PropertyFactory.textField(Expression.get("name")), PropertyFactory.textFont(arrayOf("Noto Sans Regular")),
                PropertyFactory.textSize(12f), PropertyFactory.textMaxWidth(7f), PropertyFactory.textOptional(true),
                PropertyFactory.textVariableAnchorOffset(LABEL_SLOTS), PropertyFactory.textJustify(Property.TEXT_JUSTIFY_AUTO),
                PropertyFactory.textColor(Expression.toColor(ink)), PropertyFactory.textHaloColor(halo), PropertyFactory.textHaloWidth(1.4f),
                PropertyFactory.iconOpacity(0f),
                PropertyFactory.textOpacity(0f),
            ).also { it.setFilter(filterFor("poi", level)) },
        )
        // Above the basemap's buildings, below its labels: chain each layer on the one before. Above the tint
        // of an open place's building too, where the map has one: the floors are what a tapped tenant is read on.
        var below: String? = listOf("vela-outline-edge", "building-3d", "building").firstOrNull { style.getLayer(it) != null }
        for (l in layers) {
            l.setProperties(PropertyFactory.visibility(Property.NONE))
            fadeOn(l)
            if (below != null) style.addLayerAbove(l, below) else style.addLayer(l)
            below = l.id
        }
    }

    /** The 200 ms opacity transition on every opacity this layer draws with. */
    private fun fadeOn(l: Layer) {
        when (l) {
            is FillLayer -> l.fillOpacityTransition = FADE
            is LineLayer -> l.lineOpacityTransition = FADE
            is CircleLayer -> { l.circleOpacityTransition = FADE; l.circleStrokeOpacityTransition = FADE }
            is SymbolLayer -> { l.iconOpacityTransition = FADE; l.textOpacityTransition = FADE }
        }
    }

    /** Shows floor [ref]: one filter change per layer, no new data. */
    fun setLevel(style: Style, ref: String?) {
        val kinds = mapOf(
            L_SLAB to "slab", L_ROOMS to "room", L_ROOMLINE to "room", L_CORR to "corrline", L_RLABEL to "rlabel",
            L_ENT to "ent", L_CONN to "conn", L_DOTS to "poi", L_PINS to "poi",
        )
        for (id in LEVELLED) {
            val layer = style.getLayer(id) ?: continue
            val f = filterFor(kinds.getValue(id), ref)
            when (layer) {
                is FillLayer -> layer.setFilter(f)
                is LineLayer -> layer.setFilter(f)
                is SymbolLayer -> layer.setFilter(f)
                is CircleLayer -> layer.setFilter(f)
            }
        }
    }

    fun setVisible(style: Style, on: Boolean) {
        val v = PropertyFactory.visibility(if (on) Property.VISIBLE else Property.NONE)
        for (id in ALL) style.getLayer(id)?.setProperties(v)
    }

    /** Fades every layer to [o] (0 or 1) over [FADE_MS]. */
    fun setOpacity(style: Style, o: Float) {
        for (id in ALL) {
            val layer = style.getLayer(id) ?: continue
            when (layer) {
                is FillLayer -> layer.setProperties(PropertyFactory.fillOpacity(if (id == L_SLAB) o * SLAB_ALPHA else o))
                is LineLayer -> layer.setProperties(PropertyFactory.lineOpacity(o))
                is CircleLayer -> layer.setProperties(PropertyFactory.circleOpacity(o), PropertyFactory.circleStrokeOpacity(o))
                is SymbolLayer -> layer.setProperties(PropertyFactory.iconOpacity(o), PropertyFactory.textOpacity(o))
            }
        }
    }

    fun clear(style: Style) {
        for (id in ALL.asReversed()) runCatching { if (style.getLayer(id) != null) style.removeLayer(id) }
        // The source stays, emptied: a removed one may still have a setGeoJson in flight, and apply() uses it again.
        style.getSourceAs<GeoJsonSource>(SRC)?.setGeoJson("{\"type\":\"FeatureCollection\",\"features\":[]}")
    }

    /** The tenant under a finger at [p] (nearest to it), as a place to open; null when none. */
    fun tappedPlace(map: MapLibreMap, p: PointF, radiusPx: Float): Place? {
        val st = map.style ?: return null
        if (st.getLayer(L_PINS) == null || st.getLayer(L_PINS)?.visibility?.value != Property.VISIBLE) return null
        val hits = runCatching {
            map.queryRenderedFeatures(RectF(p.x - radiusPx, p.y - radiusPx, p.x + radiusPx, p.y + radiusPx), L_PINS, L_DOTS)
        }.getOrNull().orEmpty()
        var best: Place? = null
        var bestD = Double.MAX_VALUE
        for (f in hits) {
            val pt = f.geometry() as? org.maplibre.geojson.Point ?: continue
            if (!f.hasProperty("name")) continue
            val name = f.getStringProperty("name")?.takeIf { it.isNotBlank() } ?: continue
            val sp = map.projection.toScreenLocation(org.maplibre.android.geometry.LatLng(pt.latitude(), pt.longitude()))
            // A pin is anchored at its tail, the disc sits above it: measure to the disc.
            val dx = (sp.x - p.x).toDouble(); val dy = (sp.y - p.y).toDouble()
            val d = dx * dx + dy * dy
            if (d < bestD) {
                bestD = d
                best = placeOf(
                    name, f.getStringProperty("group") ?: "default", pt.latitude(), pt.longitude(),
                    f.getStringProperty("lv") ?: "", f.getStringProperty("oid") ?: "",
                )
            }
        }
        return best
    }

    // ---- Images ---------------------------------------------------------------------------------

    private fun dpBitmap(dp: Float, draw: (Canvas) -> Unit): Bitmap {
        val k = 4
        val px = (dp * k).roundToInt()
        val bmp = Bitmap.createBitmap(px, px, Bitmap.Config.ARGB_8888)
        bmp.density = 160 * k // MapLibre reads density / 160 as the pixel ratio: the image is `dp` wide on screen
        val c = Canvas(bmp)
        c.scale(k.toFloat(), k.toFloat())
        draw(c)
        return bmp
    }

    private fun ensureIcons(style: Style, dark: Boolean) {
        val pal = if (dark) DARK else LIGHT
        if (style.getImage(IMG_ENTRANCE) == null) {
            // Dark ring, green triangle pointing OUT of the building (the layer rotates it by the outward bearing).
            style.addImage(IMG_ENTRANCE, dpBitmap(16f) { c ->
                c.drawCircle(8f, 8f, 8f, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = android.graphics.Color.parseColor(pal.ring) })
                c.drawPath(Path().apply { moveTo(8f, 2.8f); lineTo(12.6f, 11.6f); lineTo(3.4f, 11.6f); close() },
                    Paint(Paint.ANTI_ALIAS_FLAG).apply { color = android.graphics.Color.parseColor("#1c8b47") })
            })
        }
        val disc = android.graphics.Color.parseColor(if (dark) "#9aa0a6" else "#5f6368")
        val glyph = android.graphics.Color.parseColor(if (dark) "#202124" else "#ffffff")
        for (k in ConnectorKind.values()) {
            val name = connectorImage(k)
            if (style.getImage(name) != null) continue
            style.addImage(name, dpBitmap(20f) { c ->
                c.drawCircle(10f, 10f, 10f, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = disc })
                val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = glyph }
                val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = glyph; this.style = Paint.Style.STROKE; strokeWidth = 1.8f
                    strokeJoin = Paint.Join.MITER; strokeCap = Paint.Cap.SQUARE
                }
                when (k) {
                    ConnectorKind.ELEVATOR -> {
                        c.drawPath(Path().apply { moveTo(10f, 4.2f); lineTo(13.4f, 9f); lineTo(6.6f, 9f); close() }, fill)
                        c.drawPath(Path().apply { moveTo(10f, 15.8f); lineTo(13.4f, 11f); lineTo(6.6f, 11f); close() }, fill)
                    }
                    ConnectorKind.STAIRS -> c.drawPath(
                        Path().apply { moveTo(5f, 14.5f); lineTo(8f, 14.5f); lineTo(8f, 11.5f); lineTo(11f, 11.5f); lineTo(11f, 8.5f); lineTo(14f, 8.5f); lineTo(14f, 5.5f) }, line)
                    ConnectorKind.ESCALATOR -> {
                        c.drawPath(Path().apply { moveTo(5f, 14.5f); lineTo(8f, 14.5f); lineTo(8f, 11.5f); lineTo(11f, 11.5f); lineTo(11f, 8.5f); lineTo(14f, 8.5f) }, line)
                        c.drawLine(5f, 10.5f, 13f, 4.5f, line)
                    }
                    ConnectorKind.TOILETS -> {
                        val t = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                            color = glyph; typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD); textSize = 8.5f; textAlign = Paint.Align.CENTER
                        }
                        c.drawText("WC", 10f, 13f, t)
                    }
                    ConnectorKind.INFO -> {
                        val t = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                            color = glyph; typeface = Typeface.create(Typeface.SERIF, Typeface.BOLD); textSize = 13f; textAlign = Paint.Align.CENTER
                        }
                        c.drawText("i", 10f, 14.5f, t)
                    }
                }
            })
        }
    }
}

/**
 * Keeps the indoor layers and the controller in step with the camera. Two coroutines, no recomposition:
 * a 300 ms camera poll that probes for a venue once the camera has sat still 600 ms at [IndoorLayer.MIN_ZOOM] or closer over a
 * building (never while navigating, never one request on top of another: the controller holds that),
 * and a collector that builds the venue's layers once, swaps floors with a filter and fades in and out.
 */
@Composable
internal fun IndoorMapEffect(
    controller: IndoorController?,
    mapRef: MapLibreMap?,
    styleRef: Style?,
    darkTheme: Boolean,
    navMode: Boolean,
    context: Context,
) {
    if (controller == null) return
    val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(mapRef, navMode, controller) {
        val map = mapRef ?: return@LaunchedEffect
        if (navMode) { controller.setShown(false); return@LaunchedEffect }
        var lastKey = ""
        // The rendered-feature query runs only when probe() would act, and a miss (no building under
        // the center) is asked again after 0.6, 1.2, then every 2.4 s of stillness (tiles landing late).
        var nextQueryMs = 0L
        var missGapMs = 600L
        lifecycle.repeatOnLifecycle(androidx.lifecycle.Lifecycle.State.STARTED) { while (true) {
            val cam = map.cameraPosition
            val t = cam.target
            if (t != null && cam.zoom >= IndoorLayer.MIN_ZOOM) {
                val here = LatLng(t.latitude, t.longitude)
                val key = "%.5f,%.5f,%.1f".format(here.lat, here.lng, cam.zoom)
                val now = System.currentTimeMillis()
                if (key != lastKey) { lastKey = key; nextQueryMs = now + 600L; missGapMs = 600L }
                else if (now >= nextQueryMs && controller.wantsProbe(here.lat, here.lng, now)) {
                    val onBuilding = runCatching {
                        map.queryRenderedFeatures(map.projection.toScreenLocation(t), "building", "building-3d").isNotEmpty()
                    }.getOrDefault(false)
                    if (onBuilding) controller.probe(here.lat, here.lng, now)
                    else { nextQueryMs = now + missGapMs; missGapMs = (missGapMs * 2).coerceAtMost(2_400L) }
                }
                controller.setShown(IndoorLayer.visible(cam.zoom, controller.state.value.venue, here))
            } else {
                controller.setShown(false)
            }
            delay(300)
        } }
    }
    LaunchedEffect(styleRef, darkTheme, controller) {
        val st = styleRef ?: return@LaunchedEffect
        var appliedId: String? = null
        var layersVisible = false
        var poiHiddenFor: String? = null
        try {
            controller.state.collectLatest { ui ->
                val v = ui.venue
                if (ui.drawable && v != null) {
                    if (appliedId != v.id) {
                        // Style.getImage is a MapLibre call: main thread only (off it the call throws).
                        val icons = v.levels.flatMapTo(HashSet()) { lv -> lv.pois.map { it.category } }
                            .filterTo(HashSet()) { g -> runCatching { st.getImage("vela-poi-$g") != null }.getOrDefault(false) }
                        val json = withContext(Dispatchers.Default) { IndoorLayer.geoJson(v, darkTheme) { g -> g in icons } }
                        runCatching { IndoorLayer.apply(context, st, json, darkTheme, ui.level) }
                        appliedId = v.id
                        layersVisible = false
                    }
                    runCatching { IndoorLayer.setLevel(st, ui.level) }
                    // Inside the venue only its tenants show: the basemap's own place icons there step aside
                    // (filters only; they return with the floors, below).
                    if (poiHiddenFor != v.id) { runCatching { setIndoorVenueHidden(st, v.outline) }; poiHiddenFor = v.id }
                    if (!layersVisible) {
                        runCatching { IndoorLayer.setVisible(st, true) }
                        layersVisible = true
                        delay(40) // let the layers render once at opacity 0 so the 200 ms fade has a start
                    }
                    runCatching { IndoorLayer.setOpacity(st, 1f) }
                } else if (appliedId != null) {
                    if (poiHiddenFor != null) { runCatching { setIndoorVenueHidden(st, null) }; poiHiddenFor = null } // the icons fade back in as the floors fade out
                    runCatching { IndoorLayer.setOpacity(st, 0f) }
                    delay(260)
                    runCatching { IndoorLayer.setVisible(st, false) }
                    layersVisible = false
                }
            }
        } finally {
            // The effect ends (style reload, theme change, the map leaving): never leave the POIs hidden behind it.
            if (poiHiddenFor != null) runCatching { setIndoorVenueHidden(st, null) }
        }
    }
}
