package app.vela.ui.map

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import app.vela.core.data.PaintedRoadRules
import app.vela.core.data.PaintedRoads
import org.maplibre.android.maps.Style
import org.maplibre.android.style.expressions.Expression
import org.maplibre.android.style.layers.FillLayer
import org.maplibre.android.style.layers.Layer
import org.maplibre.android.style.layers.LineLayer
import org.maplibre.android.style.layers.Property
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.layers.SymbolLayer
import org.maplibre.android.style.sources.GeoJsonOptions
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.android.style.sources.VectorSource
import org.maplibre.geojson.Feature
import org.maplibre.geojson.FeatureCollection
import org.maplibre.geojson.LineString
import org.maplibre.geojson.Point

/** What the drive's paint source holds. Its caller looks every second or two and the marks list changes only when new streets came, so the
 *  same list (by identity) in the same theme has nothing to upload. */
internal class DriveUploadGate {
    private var marks: List<PaintedRoads.Mark>? = null
    private var key: String? = null
    fun unchanged(marks: List<PaintedRoads.Mark>, key: String) = marks === this.marks && key == this.key
    fun note(marks: List<PaintedRoads.Mark>, key: String) { this.marks = marks; this.key = key }
    fun reset() { marks = null; key = null }
}

/**
 * Draws the street paint of [PaintedRoads]: crosswalks, lane lines, center lines, a freeway's edge lines, turn arrows and medians. The
 * browse map has it from [ZEBRA_MIN_ZOOM] (crosswalks) and [MIN_ZOOM] (the rest), a drive from [DRIVE_MIN_ZOOM]. Sized in real meters
 * (dp per meter = 2^z / 59960 at 40 degrees, the `widenStreets` rule), so marks stay in their lanes at every zoom. Ground paint lies
 * above the basemap's roads and under its bridges, the paint of a bridge above those, all of it below the route line and every label.
 * With the developer dial at 1 the marks come from the California bake ([BAKED_URL]).
 */
internal object PaintedRoadsLayer {
    private const val SRC = "vela-paint-src"
    private const val BAKED_SRC = "vela-paint-baked"
    val BAKED_URL: String get() = "pmtiles://" + app.vela.core.config.VelaLinks.paintedRoads()
    private const val FILL_SRC = "vela-paint-fill-src"
    private const val IFILL_LAYER = "vela-paint-box"
    private const val ZEBRA_SRC = "vela-paint-zebra-src"
    private const val ZEBRA_LAYER = "vela-paint-zebra"
    private const val DRIVE_SRC = "vela-paint-drive-src"
    private const val DRIVE_ZEBRA = "vela-paint-drive-zebra"
    private const val DRIVE_EDGE = "vela-paint-drive-edge"
    private const val DRIVE_CENTER = "vela-paint-drive-center"
    private const val DRIVE_LANE = "vela-paint-drive-lane"
    private const val DRIVE_ARROW = "vela-paint-drive-arrow"
    const val MIN_ZOOM = 16.5f
    /** Crosswalks start earlier than the lines. */
    const val ZEBRA_MIN_ZOOM = 15.9f
    /** A drive pulls out on the open road, where lane lines and the freeway's edges still show. */
    const val DRIVE_MIN_ZOOM = 14.2f
    /** The start zoom of the drive's crosswalk layer; how close they show is the fade's job. A tilted map loads its far tiles one to three
     *  zooms lower, and a tile under a layer's start zoom has nothing of it: a crossing 700 m ahead would stay bare until the car is near. */
    private const val DRIVE_ZEBRA_TILE_ZOOM = 14f
    private const val DRIVE_ZEBRA_ZOOM = 15.5f
    private const val M_PER_DP_Z0 = 59960.0
    /** Freeway lane dashes: width, dash and gap, meters. */
    private const val FREEWAY_DASH_W_M = 0.12
    private const val FREEWAY_DASH_ON_M = 0.53
    private const val FREEWAY_DASH_OFF_M = 1.50
    /** An arrow's length on the road, meters. */
    private const val ARROW_M = 5.0

    /** Paint is a step off the road's color on the browse map and clear in a drive. */
    private const val DARK_LANE = "#839DB8"
    private const val DARK_CENTER = "#857F47"
    private const val DARK_CROSSING = "#86A0BB"
    private const val LIGHT_PAINT = "#DFE6EE"
    private const val DRIVE_DARK = "#90C2FE"
    private const val DRIVE_DARK_CROSSING = "#B8D8FF"

    private var lastMarks: List<PaintedRoads.Mark>? = null
    private var lastKey: String? = null
    private var boxesUp = false
    /** The marks the crosswalk source was made from, and the source. */
    private var zebraFrom: List<PaintedRoads.Mark>? = null
    private var zebraSrc: GeoJsonSource? = null
    private var zebraKey = 0

    private fun meters(prop: Expression, scale: Double = 1.0): Expression = Expression.interpolate(
        Expression.exponential(2f), Expression.zoom(),
        Expression.stop(14, Expression.product(prop, Expression.literal(scale * Math.pow(2.0, 14.0) / M_PER_DP_Z0))),
        Expression.stop(22, Expression.product(prop, Expression.literal(scale * Math.pow(2.0, 22.0) / M_PER_DP_Z0))),
    )
    /** [M_PER_DP_Z0] holds at 40 degrees; at another latitude a dp is cos(lat) / cos(40) as wide. The browse marks' widths and offsets are divided by
     *  this ratio, so the layers are not made again when the latitude changes. A drive's lanes are fitted to the map's own road width, which has the
     *  same error, and stay as they are. */
    private fun latKOf(marks: List<PaintedRoads.Mark>): Double {
        val p = marks.firstOrNull { it.points.isNotEmpty() }?.points?.first() ?: return 1.0
        return Math.cos(Math.toRadians(p.lat)) / Math.cos(Math.toRadians(40.0))
    }
    private fun metersConst(m: Double): Expression = meters(Expression.literal(m))
    private val thinDrive = Expression.interpolate(Expression.linear(), Expression.zoom(),
        Expression.stop(14.2, 0.85f), Expression.stop(16.0, 1.1f), Expression.stop(18.0, 1.45f), Expression.stop(20.0, 2.4f))
    /** The browse map's lines hardly grow with the zoom. */
    private val thinBrowse = Expression.interpolate(Expression.linear(), Expression.zoom(),
        Expression.stop(17.0, 0.55f), Expression.stop(18.0, 0.77f), Expression.stop(19.0, 0.89f), Expression.stop(21.0, 1.1f))
    private val fadeIn = Expression.interpolate(Expression.linear(), Expression.zoom(),
        Expression.stop(MIN_ZOOM, 0f), Expression.stop(17f, 0.5f), Expression.stop(18f, 1f))
    private val zebraFade = Expression.interpolate(Expression.linear(), Expression.zoom(),
        Expression.stop(ZEBRA_MIN_ZOOM, 0f), Expression.stop(16f, 1f))

    /** [buffer]: how far past its edge a tile holds a mark, 512 of these units a tile. Half the widest deck is 16 of them. */
    private fun geoJson(id: String, buffer: Int = 16) = GeoJsonSource(id, GeoJsonOptions().withMaxZoom(16).withBuffer(buffer).withTolerance(0.1f))

    /** What the sources get for one list of marks: thousands of features, which cost a moving map its frames when made on the main thread. */
    private class Made(val marks: List<PaintedRoads.Mark>, val scale: Double) {
        val lines by lazy { lines(marks) }
        val boxes by lazy { boxes(marks) }
        val bars by lazy { bars(marks, scale) }
    }
    /** The last few, so a pan back and forth makes nothing. */
    @Volatile private var made: List<Made> = emptyList()

    /** The crosswalk layers of the browse map, on the ground and on bridges. */
    val CROSSWALKS = listOf(ZEBRA_LAYER, "$ZEBRA_LAYER-b")

    /** The browse map's paint behind the [StreetVeil], or each layer at its own strength. */
    fun veil(style: Style, on: Boolean) = style.layers.filter { it.id.startsWith("vela-paint-") && !it.id.startsWith("vela-paint-drive-") }.forEach { l ->
        StreetVeil.set(l, on, if (l.id in CROSSWALKS) zebraFade else if (listOf("casing", "surface", "box", "median").any { it in l.id }) null else fadeIn)
    }

    /** Whether the browse map has these marks. */
    fun shows(marks: List<PaintedRoads.Mark>) = marks === lastMarks

    /** Makes what [apply] and [updateZebra] will need, for a drive ([applyDrive]) the crosswalks alone. Any thread but the main one. */
    fun prepare(marks: List<PaintedRoads.Mark>, scale: Double = 1.0, drive: Boolean = false) { madeOf(marks, scale).run { bars; if (!drive) { lines; boxes } } }

    private fun madeOf(marks: List<PaintedRoads.Mark>, scale: Double = 1.0): Made =
        made.firstOrNull { it.marks === marks && it.scale == scale } ?: Made(marks, scale).also { made = (listOf(it) + made).take(3) }

    fun clear(style: Style) {
        style.layers.map { it.id }.filter { it.startsWith("vela-paint-") && !it.startsWith("vela-paint-drive-") }.forEach { runCatching { style.removeLayer(it) } }
        style.emptyKeepingGeoJson(SRC) // the GeoJSON sources stay (emptied): a removed one may still have a setGeoJson in flight
        style.emptyKeepingGeoJson(FILL_SRC)
        runCatching { style.removeSource(BAKED_SRC) }
        style.emptyKeepingGeoJson(ZEBRA_SRC)
        lastMarks = null; lastKey = null; forgetZebra()
    }

    private fun forgetZebra() { zebraKey = 0; zebraFrom = null; zebraSrc = null }

    /** The crosswalks as polygons, one a bar, made again only when the marks changed: the live ones, or the bake's tiles around the view. [scale]:
     *  of the 3D drive's roads. */
    fun updateZebra(style: Style, scale: Double = 1.0) {
        val src = style.getSourceAs<GeoJsonSource>(ZEBRA_SRC) ?: return
        val baked = style.getSourceAs<VectorSource>(BAKED_SRC)
        if (baked == null) {
            val marks = lastMarks.orEmpty()
            if (zebraFrom === marks && src === zebraSrc) return
            src.setGeoJson(madeOf(marks, scale).bars)
            zebraKey = 0; zebraSrc = src; zebraFrom = marks
            return
        }
        val lines: List<List<Point>> = baked.querySourceFeatures(arrayOf("paint"), Expression.eq(Expression.get("k"), Expression.literal(PaintedRoads.Kind.CROSSWALK.name))).flatMap { f ->
            when (val g = f.geometry()) {
                is LineString -> listOf(g.coordinates())
                is org.maplibre.geojson.MultiLineString -> g.coordinates()
                else -> emptyList()
            }
        }
        val unique = unique(lines)
        val key = unique.sumOf { l -> l[0].longitude().hashCode() * 31 + l.last().latitude().hashCode() } xor unique.size
        val same = key == zebraKey && src === zebraSrc
        zebraKey = key; zebraSrc = src; zebraFrom = null
        if (!same) src.setGeoJson(FeatureCollection.fromFeatures(unique.flatMap { zebraBars(it, false, 1.0) }))
    }

    /** The same walk comes back from two tiles of the bake. */
    private fun unique(lines: List<List<Point>>) = lines.filter { it.size >= 2 }
        .distinctBy { l -> listOf(l[0].longitude(), l[0].latitude(), l.last().longitude(), l.last().latitude()).map { Math.round(it * 1e6) } }

    /** The bars of all crosswalks. Those of a raised street carry `b`: it is drawn over the ground's paint, so they need a layer above it. */
    private fun bars(marks: List<PaintedRoads.Mark>, scale: Double): FeatureCollection {
        val walks = marks.filter { it.kind == PaintedRoads.Kind.CROSSWALK }
        fun line(m: PaintedRoads.Mark) = m.points.map { Point.fromLngLat(it.lng, it.lat) }
        val raised = walks.filter { it.layer >= 1 }.mapTo(HashSet()) { line(it)[0] }
        return FeatureCollection.fromFeatures(unique(walks.map(::line)).flatMap { zebraBars(it, it[0] in raised, scale) })
    }

    /** The bars along one walk, curb to curb ([PaintedRoads.zebraBars]): a line pattern is not scaled to the line's width, so it left dotted edges. */
    private fun zebraBars(line: List<Point>, raised: Boolean, scale: Double): List<Feature> =
        PaintedRoads.zebraBars(line.map { app.vela.core.model.LatLng(it.latitude(), it.longitude()) }, scale, fit = true).map { ring ->
            val pts = ring.map { Point.fromLngLat(it.lng, it.lat) }
            Feature.fromGeometry(org.maplibre.geojson.Polygon.fromLngLats(listOf(pts + pts[0]))).apply { if (raised) addNumberProperty("b", 1) }
        }

    /** The paint of a drive: crosswalks, lane lines, the freeway's edges, center lines and an arrow a lane, under the route line. [scale]: the 3D
     *  view draws its roads this much wider, so lines and walks lie as much farther out; arrows and the bars' width stay. */
    fun applyDrive(style: Style, marks: List<PaintedRoads.Mark>, dark: Boolean, scale: Double = 1.0) {
        val key = "drive|$dark|$scale"
        val src = style.getSourceAs<GeoJsonSource>(DRIVE_SRC)
        if (driveGate.unchanged(marks, key) && src != null && src === lastDriveSrc && style.getLayer(DRIVE_LANE) != null) return
        ensureArrowImages(style, if (dark) "-d" else "-l", if (dark) 0xFF9AA7BD.toInt() else 0xFFFFFFFF.toInt())
        val lines = setOf(PaintedRoads.Kind.LANE, PaintedRoads.Kind.CENTER, PaintedRoads.Kind.EDGE)
        val fc = FeatureCollection.fromFeatures(marks.mapNotNull { m ->
            when {
                m.kind in lines -> Feature.fromGeometry(LineString.fromLngLats(m.points.map { Point.fromLngLat(it.lng, it.lat) })).apply {
                    addStringProperty("k", m.kind.name); addNumberProperty("off", m.offsetM); addStringProperty("col", m.color.name)
                }
                m.kind == PaintedRoads.Kind.ARROW && m.icon.isNotEmpty() -> Feature.fromGeometry(Point.fromLngLat(m.points[0].lng, m.points[0].lat)).apply {
                    addStringProperty("icon", m.icon); addNumberProperty("rot", m.rotDeg)
                }
                else -> null
            }
        })
        if (src == null || style.getLayer(DRIVE_LANE) == null) {
            if (src == null) style.addSource(GeoJsonSource(DRIVE_SRC, fc, GeoJsonOptions().withMaxZoom(16).withTolerance(0.1f))) else src.setGeoJson(fc)
            if (style.getSource(ZEBRA_SRC) == null) style.addSource(geoJson(ZEBRA_SRC))
            val white = if (dark) DRIVE_DARK else "#FFFFFF"
            val fade = Expression.interpolate(Expression.linear(), Expression.zoom(), Expression.stop(DRIVE_MIN_ZOOM, 0f), Expression.stop(DRIVE_MIN_ZOOM + 0.6f, 1f))
            val offset = PropertyFactory.lineOffset(meters(Expression.coalesce(Expression.get("off"), Expression.literal(0)), scale))
            fun line(id: String, k: PaintedRoads.Kind, color: Expression) = LineLayer(id, DRIVE_SRC).apply {
                setFilter(Expression.eq(Expression.get("k"), Expression.literal(k.name)))
                setProperties(
                    PropertyFactory.lineColor(color), PropertyFactory.lineWidth(thinDrive), PropertyFactory.lineCap(Property.LINE_CAP_ROUND),
                    PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND), offset, PropertyFactory.lineOpacity(fade),
                )
            }
            val layers = listOf(
                // Hard edges: smoothed ones add a pixel round every bar, which closes the gaps and leaves one pale block a crossing.
                FillLayer(DRIVE_ZEBRA, ZEBRA_SRC).withProperties(
                    PropertyFactory.fillColor(if (dark) DRIVE_DARK_CROSSING else "#FFFFFF"), PropertyFactory.fillAntialias(false),
                    PropertyFactory.fillOpacity(Expression.interpolate(Expression.linear(), Expression.zoom(), Expression.stop(DRIVE_ZEBRA_ZOOM, 0f), Expression.stop(DRIVE_ZEBRA_ZOOM + 0.5f, 1f))),
                ),
                line(DRIVE_EDGE, PaintedRoads.Kind.EDGE, colored("CREAM", if (dark) "#B5A66E" else "#ECE0B6", white)),
                line(DRIVE_CENTER, PaintedRoads.Kind.CENTER, colored("YELLOW", if (dark) "#C9A227" else "#F2C200", white)),
                line(DRIVE_LANE, PaintedRoads.Kind.LANE, Ramps.color(white)).apply { setProperties(PropertyFactory.lineDasharray(arrayOf(5f, 9f))) },
                arrows(DRIVE_ARROW, DRIVE_SRC, Expression.has("icon"), if (dark) "-d" else "-l", fade),
            )
            place(style, layers, MapLayerOrder.bridgePaint(StyleStack(style))) { if (it == DRIVE_ZEBRA) DRIVE_ZEBRA_TILE_ZOOM else DRIVE_MIN_ZOOM }
        } else src.setGeoJson(fc)
        lastMarks = marks
        updateZebra(style, scale)
        driveGate.note(marks, key); lastDriveSrc = style.getSourceAs(DRIVE_SRC)
    }

    private val driveGate = DriveUploadGate()
    private var lastDriveSrc: GeoJsonSource? = null

    fun clearDrive(style: Style) {
        driveGate.reset(); lastDriveSrc = null
        val drawn = style.getLayer(DRIVE_LANE) != null
        for (id in listOf(DRIVE_ZEBRA, DRIVE_ARROW, DRIVE_LANE, DRIVE_CENTER, DRIVE_EDGE)) runCatching { style.removeLayer(id) }
        if (drawn) { style.emptyKeepingGeoJson(DRIVE_SRC); style.emptyKeepingGeoJson(ZEBRA_SRC); lastMarks = null; forgetZebra() }
    }

    /** The mark's color: [hex] where its `col` is [name], else [white]. */
    private fun colored(name: String, hex: String, white: String): Expression =
        Expression.match(Expression.coalesce(Expression.get("col"), Expression.literal("WHITE")), Ramps.color(white), Expression.stop(name, Ramps.color(hex)))

    private fun arrows(id: String, src: String, filter: Expression, suffix: String, opacity: Expression) = SymbolLayer(id, src).apply {
        setFilter(filter)
        setProperties(
            PropertyFactory.iconImage(Expression.concat(Expression.get("icon"), Expression.literal(suffix))),
            PropertyFactory.iconRotate(Expression.coalesce(Expression.get("rot"), Expression.literal(0))),
            PropertyFactory.iconRotationAlignment(Property.ICON_ROTATION_ALIGNMENT_MAP),
            PropertyFactory.iconPitchAlignment(Property.ICON_PITCH_ALIGNMENT_MAP),
            // Paint on the road, not a label: an arrow's box is wider than a lane, so collision dropped every second lane's arrow.
            PropertyFactory.iconAllowOverlap(true),
            PropertyFactory.iconIgnorePlacement(true),
            PropertyFactory.iconSize(arrowSize()),
            PropertyFactory.iconOpacity(opacity),
        )
    }

    private fun place(style: Style, layers: List<Layer>, first: MapLayerOrder.Slot, minZoom: (String) -> Float) {
        var slot = first
        for (l in layers) {
            l.minZoom = minZoom(l.id)
            style.place(l, slot)
            slot = MapLayerOrder.Slot.Above(l.id)
        }
    }

    fun drawn(style: Style): Boolean = lastKey != null && (style.getSource(SRC) != null || style.getSource(BAKED_SRC) != null)

    /** The lane lines, road edges and crossings in the tiles loaded now, for the lane close-up (LaneCloseup3d). */
    fun marks(style: Style): List<Feature> {
        val kinds = listOf(PaintedRoads.Kind.SURFACE, PaintedRoads.Kind.MEDIAN, PaintedRoads.Kind.LANE, PaintedRoads.Kind.CENTER, PaintedRoads.Kind.CROSSWALK, PaintedRoads.Kind.STOP)
        val filter = Expression.`in`(Expression.get("k"), Expression.literal(kinds.map { it.name }.toTypedArray<Any>()))
        return style.getSourceAs<GeoJsonSource>(SRC)?.querySourceFeatures(filter)
            ?: style.getSourceAs<VectorSource>(BAKED_SRC)?.querySourceFeatures(arrayOf("paint"), filter) ?: emptyList()
    }

    /** Dial 1: the California bake, streamed by range request. */
    fun applyBaked(style: Style, dark: Boolean) {
        val key = "baked|$dark"
        if (key == lastKey && style.getSource(BAKED_SRC) != null) return
        clear(style)
        style.addSource(VectorSource(BAKED_SRC, BAKED_URL))
        addLayers(style, BAKED_SRC, "paint", dark)
        lastKey = key
    }

    /** The marks built on the phone for the browse map's view. */
    fun apply(style: Style, marks: List<PaintedRoads.Mark>, dark: Boolean) {
        val key = "live|$dark"
        if (marks === lastMarks && key == lastKey && style.getSource(SRC) != null) return
        val made = madeOf(marks)
        val hasBoxes = made.boxes.features()?.isEmpty() == false
        val fresh = key != lastKey || style.getSource(SRC) == null
        if (fresh) clear(style)
        for ((id, data) in listOf(SRC to made.lines, FILL_SRC to made.boxes)) {
            val held = style.getSourceAs<GeoJsonSource>(id) ?: geoJson(id, if (id == SRC) 32 else 16).also(style::addSource)
            if (id == SRC || fresh || boxesUp || hasBoxes) held.setGeoJson(data)
        }
        boxesUp = hasBoxes
        if (fresh) addLayers(style, SRC, null, dark)
        // A layer with nothing in this view costs its pass all the same.
        val kinds = marks.mapTo(HashSet()) { Triple(it.kind, it.freeway, it.layer >= 1) }
        fun has(k: PaintedRoads.Kind, fw: Boolean?, bridge: Boolean) = kinds.any { it.first == k && (fw == null || it.second == fw) && it.third == bridge }
        for ((sfx, bridge) in listOf("" to false, "-b" to true)) for ((id, k, fw) in KIND_LAYERS) {
            val covered = id == "surface" && !bridge && PavementLayer.drawn // its round ends would stick out of the pavement
            style.getLayer("vela-paint-$id$sfx")?.setProperties(PropertyFactory.visibility(if (has(k, fw, bridge) && !covered) Property.VISIBLE else Property.NONE))
        }
        lastMarks = marks; lastKey = key
    }

    private fun lines(marks: List<PaintedRoads.Mark>): FeatureCollection {
        val latK = latKOf(marks)
        return FeatureCollection.fromFeatures(marks.filter {
            it.kind != PaintedRoads.Kind.INTERSECTION && it.kind != PaintedRoads.Kind.CROSSWALK && (it.kind != PaintedRoads.Kind.ARROW || PaintedRoadRules.browseArrow(it.icon))
        }.map { feature(it, latK) })
    }

    /** A mark as a line or a point with its kind and sizes; [latK] as in [latKOf]. */
    fun feature(m: PaintedRoads.Mark, latK: Double = 1.0): Feature {
        val geom = if (m.kind == PaintedRoads.Kind.ARROW) Point.fromLngLat(m.points[0].lng, m.points[0].lat)
            else LineString.fromLngLats(m.points.map { Point.fromLngLat(it.lng, it.lat) })
        return Feature.fromGeometry(geom).apply {
            addStringProperty("k", m.kind.name)
            addNumberProperty("off", m.offsetM / latK)
            addNumberProperty("w", m.widthM / latK)
            if (m.freeway) addNumberProperty("fw", 1)
            if (m.layer != 0) addNumberProperty("lay", m.layer)
            if (m.kind == PaintedRoads.Kind.CENTER || m.kind == PaintedRoads.Kind.EDGE) addStringProperty("col", m.color.name)
            if (m.icon.isNotEmpty()) { addStringProperty("icon", m.icon); addNumberProperty("rot", m.rotDeg) }
        }
    }

    /** The boxes inside the crossings of divided roads. */
    private fun boxes(marks: List<PaintedRoads.Mark>) =
        FeatureCollection.fromFeatures(marks.filter { it.kind == PaintedRoads.Kind.INTERSECTION && it.points.size >= 3 }.map { m ->
            val pts = m.points.map { Point.fromLngLat(it.lng, it.lat) }
            Feature.fromGeometry(org.maplibre.geojson.Polygon.fromLngLats(listOf(pts + pts[0])))
        })

    /** The line and arrow layers by name: the kind each draws, on freeways (true), off them (false) or both (null). */
    private val KIND_LAYERS: List<Triple<String, PaintedRoads.Kind, Boolean?>> = listOf(
        Triple("casing", PaintedRoads.Kind.CASING, null), Triple("surface", PaintedRoads.Kind.SURFACE, null), Triple("median", PaintedRoads.Kind.MEDIAN, null),
        Triple("lane", PaintedRoads.Kind.LANE, false), Triple("lane-fw", PaintedRoads.Kind.LANE, true), Triple("edge", PaintedRoads.Kind.EDGE, null),
        Triple("center", PaintedRoads.Kind.CENTER, null), Triple("arrow", PaintedRoads.Kind.ARROW, null), Triple("zebra", PaintedRoads.Kind.CROSSWALK, null),
    )

    /** The one road color of a look that has one (Classic, AMOLED); the Modern look's ramp cannot be read back and gives null. */
    fun flatRoad(style: Style): Int? = ((style.getLayer("road_trunk_primary") as? LineLayer)?.lineColor?.takeIf { it.isValue }?.value as? String)
        ?.let { c -> runCatching { org.maplibre.android.utils.ColorUtils.rgbaToColor(c) }.getOrNull() ?: runCatching { android.graphics.Color.parseColor(c) }.getOrNull() }

    /** Shows or hides the paint's own street surface, which the pavement stands in for. */
    fun showSurface(style: Style, on: Boolean) {
        style.getLayer("vela-paint-surface")?.setProperties(PropertyFactory.visibility(if (on) Property.VISIBLE else Property.NONE))
    }

    private fun addLayers(style: Style, src: String, sourceLayer: String?, dark: Boolean) {
        val suffix = if (dark) "-b" else "-l"
        ensureArrowImages(style, suffix, if (dark) android.graphics.Color.parseColor(DARK_LANE) else 0xFFFFFFFF.toInt())
        for (id in listOf(ZEBRA_SRC, FILL_SRC)) if (style.getSource(id) == null) style.addSource(geoJson(id))
        val flat = flatRoad(style)
        fun freeway() = Expression.eq(Expression.coalesce(Expression.get("fw"), Expression.literal(0)), Expression.literal(1))
        val street = if (flat != null) Expression.color(flat) else if (dark) Ramps.color(DarkGround.STREET) else Ramps.expression(LightGround.STREET)
        val surface = when {
            flat != null -> street
            dark -> Expression.switchCase(freeway(), Ramps.color(DarkGround.HIGHWAY), street)
            else -> Ramps.either(LightGround.MOTORWAY, LightGround.STREET) { freeway() }
        }
        val white = if (dark) DARK_LANE else LIGHT_PAINT
        val offset = PropertyFactory.lineOffset(meters(Expression.coalesce(Expression.get("off"), Expression.literal(0))))
        val width = meters(Expression.coalesce(Expression.get("w"), Expression.literal(0)))
        // A bridge (OpenStreetMap's layer 1 and up) has its paint above the basemap's bridges, so a lower road's never shows on it.
        fun layers(sfx: String, bridge: Boolean): List<Layer> {
            val lay = Expression.coalesce(Expression.get("lay"), Expression.literal(0))
            val level = if (bridge) Expression.gte(lay, Expression.literal(1)) else Expression.lt(lay, Expression.literal(1))
            fun of(k: PaintedRoads.Kind, fw: Boolean? = null): Expression {
                val kind = Expression.eq(Expression.get("k"), Expression.literal(k.name))
                return if (fw == null) Expression.all(level, kind) else Expression.all(level, kind, if (fw) freeway() else Expression.not(freeway()))
            }
            fun line(id: String, filter: Expression, color: Expression, w: Expression, round: Boolean = true) = LineLayer("vela-paint-$id$sfx", src).apply {
                sourceLayer?.let { setSourceLayer(it) }
                setFilter(filter)
                setProperties(PropertyFactory.lineColor(color), PropertyFactory.lineWidth(w))
                if (round) setProperties(PropertyFactory.lineCap(Property.LINE_CAP_ROUND), PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND))
            }
            fun LineLayer.paint(dash: Array<Float>? = null) = apply {
                setProperties(offset, PropertyFactory.lineOpacity(fadeIn))
                if (dash != null) setProperties(PropertyFactory.lineDasharray(dash))
            }
            val out = ArrayList<Layer>()
            out += line("casing", of(PaintedRoads.Kind.CASING), Ramps.color(if (dark) DarkGround.EDGE_HIGHWAY else "#6680B0"), width)
            out += line("surface", of(PaintedRoads.Kind.SURFACE), surface, width)
            // The box inside the crossing of two divided roads, which no road line covers.
            if (!bridge) out += FillLayer(IFILL_LAYER, FILL_SRC).withProperties(PropertyFactory.fillColor(street), PropertyFactory.fillAntialias(true))
            out += line("median", of(PaintedRoads.Kind.MEDIAN), Ramps.color(if (dark) DarkGround.LAND else "#E4E8EE"), width)
            out += FillLayer(ZEBRA_LAYER + sfx, ZEBRA_SRC).withFilter(if (bridge) Expression.has("b") else Expression.not(Expression.has("b"))).withProperties(
                PropertyFactory.fillColor(if (dark) DARK_CROSSING else LIGHT_PAINT), PropertyFactory.fillOpacity(zebraFade), PropertyFactory.fillAntialias(true),
            )
            out += line("lane", of(PaintedRoads.Kind.LANE, false), Ramps.color(white), thinBrowse).paint(arrayOf(5.8f, 10.2f)) // in line widths
            out += line("lane-fw", of(PaintedRoads.Kind.LANE, true), Ramps.color(white), metersConst(FREEWAY_DASH_W_M), round = false)
                .paint(arrayOf((FREEWAY_DASH_ON_M / FREEWAY_DASH_W_M).toFloat(), (FREEWAY_DASH_OFF_M / FREEWAY_DASH_W_M).toFloat()))
            out += line("edge", of(PaintedRoads.Kind.EDGE), colored("CREAM", if (dark) DARK_CENTER else "#ECE0B6", white), width, round = false).paint()
            out += line("center", of(PaintedRoads.Kind.CENTER), colored("YELLOW", if (dark) DARK_CENTER else "#F2C200", white), thinBrowse).paint()
            out += arrows("vela-paint-arrow$sfx", src, of(PaintedRoads.Kind.ARROW), suffix, fadeIn).apply { sourceLayer?.let { setSourceLayer(it) } }
            return out
        }
        place(style, layers("", false), MapLayerOrder.streetPaint(StyleStack(style))) { if (it == ZEBRA_LAYER || it == "vela-paint-surface") ZEBRA_MIN_ZOOM else MIN_ZOOM }
        place(style, layers("-b", true), MapLayerOrder.bridgePaint(StyleStack(style))) { MIN_ZOOM }
    }

    // --- Arrow images: white glyphs drawn here, one per combination of left / through / right / U-turn.

    private const val ARROW_PX_H = 96
    private const val ARROW_PX_W = 72

    /** iconSize so the image's height is [ARROW_M] on the road at every zoom. */
    private fun arrowSize(): Expression {
        val density = android.content.res.Resources.getSystem().displayMetrics.density
        val imageDp = ARROW_PX_H / density
        fun at(z: Double) = (ARROW_M * Math.pow(2.0, z) / M_PER_DP_Z0 / imageDp).toFloat()
        return Expression.interpolate(Expression.exponential(2f), Expression.zoom(),
            Expression.stop(14, at(14.0)), Expression.stop(22, at(22.0)))
    }

    private fun ensureArrowImages(style: Style, suffix: String, color: Int) {
        val parts = listOf("uturn", "left", "through", "right")
        for (mask in 1 until 16) {
            val set = parts.filterIndexed { i, _ -> mask and (1 shl i) != 0 }
            val id = "arrow-" + set.joinToString("-") + suffix
            if (style.getImage(id) == null) style.addImage(id, arrowBitmap(set.toSet(), color))
        }
    }

    /** The arrow(s) for one lane in the paint color, pointing UP (the way the lane drives). A plain
     *  bitmap per theme: as an SDF icon the strokes thinned to stems and the heads disappeared. */
    private fun arrowBitmap(parts: Set<String>, color: Int): Bitmap {
        val w = ARROW_PX_W.toFloat(); val h = ARROW_PX_H.toFloat()
        val bmp = Bitmap.createBitmap(ARROW_PX_W, ARROW_PX_H, Bitmap.Config.ARGB_8888)
        // MapLibre scales an image by its bitmap density; pin it to the screen's so arrowSize's math holds.
        bmp.density = android.content.res.Resources.getSystem().displayMetrics.densityDpi
        val c = Canvas(bmp)
        val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = color; style = Paint.Style.STROKE; strokeWidth = w * 0.16f; strokeCap = Paint.Cap.BUTT; strokeJoin = Paint.Join.ROUND }
        val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = color; style = Paint.Style.FILL }
        val cx = w / 2; val base = h * 0.97f; val fork = h * 0.55f
        val head = w * 0.24f
        fun headAt(x: Double, y: Double, angleDeg: Double) {
            val a = Math.toRadians(angleDeg)
            val tip = android.graphics.PointF((x + Math.cos(a) * head).toFloat(), (y + Math.sin(a) * head).toFloat())
            val l = android.graphics.PointF((x + Math.cos(a + 2.4) * head).toFloat(), (y + Math.sin(a + 2.4) * head).toFloat())
            val r = android.graphics.PointF((x + Math.cos(a - 2.4) * head).toFloat(), (y + Math.sin(a - 2.4) * head).toFloat())
            c.drawPath(Path().apply { moveTo(tip.x, tip.y); lineTo(l.x, l.y); lineTo(r.x, r.y); close() }, fill)
        }
        // The stem every arrow shares.
        val stemTop = if ("through" in parts) h * 0.16f else fork
        c.drawLine(cx, base, cx, stemTop, stroke)
        if ("through" in parts) headAt(cx.toDouble(), (h * 0.12f).toDouble(), -90.0)
        if ("left" in parts) {
            val ex = w * 0.16f; val ey = fork - h * 0.16f
            c.drawPath(Path().apply { moveTo(cx, fork + h * 0.06f); quadTo(cx, ey, ex + head * 0.6f, ey) }, stroke)
            headAt((ex + head * 0.2f).toDouble(), ey.toDouble(), 180.0)
        }
        if ("right" in parts) {
            val ex = w * 0.84f; val ey = fork - h * 0.16f
            c.drawPath(Path().apply { moveTo(cx, fork + h * 0.06f); quadTo(cx, ey, ex - head * 0.6f, ey) }, stroke)
            headAt((ex - head * 0.2f).toDouble(), ey.toDouble(), 0.0)
        }
        if ("uturn" in parts) {
            val lx = w * 0.2f
            c.drawPath(Path().apply { moveTo(cx, fork); cubicTo(cx, h * 0.15f, lx, h * 0.15f, lx, fork) ; lineTo(lx, fork + h * 0.12f) }, stroke)
            headAt(lx.toDouble(), (fork + h * 0.16f).toDouble(), 90.0)
        }
        return bmp
    }
}
