package app.vela.ui

import app.vela.ui.map.emptyKeepingGeoJson
import org.maplibre.android.maps.Style
import org.maplibre.android.style.expressions.Expression
import org.maplibre.android.style.layers.CircleLayer
import org.maplibre.android.style.layers.FillLayer
import org.maplibre.android.style.layers.LineLayer
import org.maplibre.android.style.layers.Property
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.layers.TransitionOptions
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.geojson.Feature
import org.maplibre.geojson.LineString
import org.maplibre.geojson.Point

/**
 * The map-layer half of the Cyber focus style: the dimmed city with the lit corridor, the neon
 * route (glow, core, near-white center), the ghost route behind, and the light packets. Everything
 * is a constant paint on its own source with a stable id ([VehicleIds]); the only per-frame work is
 * one tiny GeoJSON text for the packets (a few hundred bytes into a reused builder), and the
 * route/dim sources change only on the focus's own throttle (VehicleFocus.UPDATE_MS, MIN_MOVE_M).
 * The drawn-on-the-ground parts (brackets, scan ring, grid, pillars, scan line) are the overlay
 * ([CyberFocusOverlay]); the pure rules are in [CyberGeo].
 */
internal object CyberFocus {
    const val CYAN = "#00E5FF"
    private const val DIM_COLOR = "#020611"
    private const val DIM_OPACITY = 0.55f
    private const val DIM_FADE_MS = 500L
    private const val CENTER_COLOR = "#F2FFFF"

    /** The picked vehicle's speed in m/s, smoothed, NaN until the first second of data; read by the card for a vehicle without a motion model. */
    @Volatile var speedMps = Double.NaN

    /** True when the Cyber effects may run: the style is chosen, the app is on screen and not in picture-in-picture. */
    fun allowed(): Boolean = FocusStylePref.cyber.value && AppVisibility.foreground.value && !PipMode.active.value

    private fun g(k: String) = Expression.get(k)
    private fun zoomRange(a: Float, b: Float) =
        Expression.interpolate(Expression.linear(), Expression.zoom(), Expression.stop(11, a), Expression.stop(17, b))

    private fun colorOf(s: String): Int = runCatching { android.graphics.Color.parseColor(s) }.getOrDefault(0xFF00E5FF.toInt())

    // ---- Layers ----

    /** Dim, ghost and the three neon layers, bottom to top, each directly under [below]. */
    fun installLines(style: Style, below: String) {
        style.addLayerBelow(
            FillLayer(VehicleIds.CYBER_DIM, VehicleIds.CYBER_DIM_SRC).withProperties(
                PropertyFactory.fillColor(DIM_COLOR),
                PropertyFactory.fillOpacity(0f),
                PropertyFactory.fillAntialias(false),
            ).also { it.fillOpacityTransition = TransitionOptions(DIM_FADE_MS, 0) },
            below,
        )
        fun lineLayer(id: String, part: String, color: Expression, width: Expression, opacity: Expression, round: Boolean = true): LineLayer {
            val l = LineLayer(id, VehicleIds.FOCUS_LINE_SRC).withProperties(
                PropertyFactory.lineColor(color),
                PropertyFactory.lineWidth(width),
                PropertyFactory.lineOpacity(opacity),
                PropertyFactory.lineCap(if (round) Property.LINE_CAP_ROUND else Property.LINE_CAP_BUTT),
                PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND),
            )
            l.setFilter(Expression.eq(g("part"), Expression.literal(part)))
            return l
        }
        val lineColor = Expression.toColor(g("color"))
        // Ghost: dashed, desaturated, each band fading with its distance behind the vehicle.
        style.addLayerBelow(
            lineLayer(VehicleIds.CYBER_GHOST, "behind", Expression.toColor(g("gc")), zoomRange(2.5f, 5f), g("fade"), round = false)
                .also { it.setProperties(PropertyFactory.lineDasharray(arrayOf(1.4f, 2.2f))) },
            below,
        )
        // Neon ahead: wide translucent glow, solid core, thin near-white center.
        style.addLayerBelow(
            lineLayer(VehicleIds.CYBER_GLOW, "ahead", lineColor, zoomRange(14f, 34f), Expression.literal(0.26f))
                .also { it.setProperties(PropertyFactory.lineBlur(5f)) },
            below,
        )
        style.addLayerBelow(lineLayer(VehicleIds.CYBER_CORE, "ahead", lineColor, zoomRange(4f, 9f), Expression.literal(0.95f)), below)
        style.addLayerBelow(
            lineLayer(VehicleIds.CYBER_CENTER, "ahead", Expression.color(colorOf(CENTER_COLOR)), zoomRange(1.3f, 2.8f), Expression.literal(0.95f)),
            below,
        )
    }

    /** The light packets: a soft glow in the line color under a white core, above the stops. */
    fun installPackets(style: Style, color: String, below: String) {
        style.addLayerBelow(
            CircleLayer(VehicleIds.CYBER_PACKET_GLOW, VehicleIds.CYBER_PACKET_SRC).withProperties(
                PropertyFactory.circleColor(Expression.color(colorOf(color))),
                PropertyFactory.circleRadius(zoomRange(6f, 13f)),
                PropertyFactory.circleOpacity(Expression.product(g("a"), Expression.literal(0.55f))),
                PropertyFactory.circleBlur(0.9f),
                PropertyFactory.circlePitchAlignment("viewport"),
            ),
            below,
        )
        style.addLayerBelow(
            CircleLayer(VehicleIds.CYBER_PACKET_CORE, VehicleIds.CYBER_PACKET_SRC).withProperties(
                PropertyFactory.circleColor("#FFFFFF"),
                PropertyFactory.circleRadius(zoomRange(2.4f, 4.6f)),
                PropertyFactory.circleOpacity(g("a")),
                PropertyFactory.circlePitchAlignment("viewport"),
            ),
            below,
        )
    }

    /** Removes every Cyber layer and source from [style] and forgets the frame state. */
    fun clear(style: Style?) {
        if (style != null) {
            for (id in VehicleIds.CYBER_PACKET_LAYERS.asReversed()) runCatching { style.removeLayer(id) }
            for (id in VehicleIds.CYBER_LINE_LAYERS.asReversed()) runCatching { style.removeLayer(id) }
            for (id in listOf(VehicleIds.CYBER_DIM_SRC, VehicleIds.CYBER_PACKET_SRC)) style.emptyKeepingGeoJson(id) // kept: a removed source may still have a setGeoJson in flight
        }
        reset()
    }

    /** Frame state only (no style access). */
    fun reset() {
        pktSrc = null; pktStyle = null; hintM = null; pktEmpty = false
        dimRaised = false; installedMs = 0L
        speedMps = Double.NaN; speedAtMs = 0L; speedLat = Double.NaN; speedLng = Double.NaN
    }

    // ---- Route and dim, on the focus's own throttle ----

    private fun line(part: String, color: String, pts: List<app.vela.core.model.LatLng>): Feature? {
        if (pts.size < 2) return null
        return Feature.fromGeometry(LineString.fromLngLats(pts.map { Point.fromLngLat(it.lng, it.lat) })).apply {
            addStringProperty("part", part)
            addStringProperty("color", color)
        }
    }

    /** The route's features: the whole way ahead, and the way behind in three bands fading with distance (none when the vehicle is off the line). */
    fun lineFeatures(route: VehicleFocus.Route, color: String, distM: Double, onRoute: Boolean): List<Feature> {
        val out = ArrayList<Feature>(4)
        fun slice(a: Double, b: Double) = VehicleFocus.slice(route.pts, route.cumM, route.totalM, a, b)
        line("ahead", color, slice(if (onRoute) distM else 0.0, route.totalM))?.let { out += it }
        if (onRoute) {
            val gc = CyberGeo.desaturate(color, 0.35)
            val b = CyberGeo.GHOST_BANDS_M
            fun band(from: Double, to: Double, fade: Float) {
                line("behind", color, slice(from, to))?.let {
                    it.addNumberProperty("fade", fade)
                    it.addStringProperty("gc", gc)
                    out += it
                }
            }
            band(distM - b[0], distM, CyberGeo.GHOST_FADE[0])
            band(distM - b[1], distM - b[0], CyberGeo.GHOST_FADE[1])
            band(0.0, distM - b[1], CyberGeo.GHOST_FADE[2])
        }
        return out
    }

    private val dimSb = StringBuilder(8 * 1024)

    /** Cuts the corridor around the route ahead out of the dim layer; no corridor (a fold the coarser spacings could not fix) means no dim. */
    fun updateDim(style: Style, route: VehicleFocus.Route, distM: Double, onRoute: Boolean) {
        val ring = CyberGeo.corridor(route.pts, route.cumM, route.totalM, if (onRoute) distM else 0.0)
        style.getSourceAs<GeoJsonSource>(VehicleIds.CYBER_DIM_SRC)?.setGeoJson(CyberGeo.dimJson(dimSb, ring))
    }

    // ---- Per frame: packets, speed, the dim's fade-in ----

    private var pktSrc: GeoJsonSource? = null
    private var pktStyle: Style? = null
    private var hintM: Double? = null
    private var pktEmpty = false
    private var dimRaised = false
    private var installedMs = 0L
    private var speedAtMs = 0L
    private var speedLat = Double.NaN
    private var speedLng = Double.NaN
    private val sb = StringBuilder(640)
    private val ll = DoubleArray(2)

    fun installed(nowMs: Long) { installedMs = nowMs; dimRaised = false; pktSrc = null; pktStyle = null; hintM = null }

    /**
     * One frame (the vehicle loop's own cadence): the light packets advance along the route
     * ahead, the dim fades in on its first frame, the speed estimate takes a sample once a second.
     * Nothing runs in the background or in picture-in-picture.
     */
    fun frame(style: Style, route: VehicleFocus.Route, vLat: Double, vLng: Double, nowMs: Long) {
        if (!AppVisibility.foreground.value || PipMode.active.value) return
        if (!dimRaised && nowMs - installedMs >= 60L) {
            dimRaised = true
            runCatching { (style.getLayer(VehicleIds.CYBER_DIM) as? FillLayer)?.setProperties(PropertyFactory.fillOpacity(DIM_OPACITY)) }
        }
        if (speedLat.isNaN()) { speedLat = vLat; speedLng = vLng; speedAtMs = nowMs }
        else if (nowMs - speedAtMs >= 1_000L) {
            speedMps = CyberGeo.speedMps(speedMps, speedLat, speedLng, vLat, vLng, nowMs - speedAtMs)
            speedLat = vLat; speedLng = vLng; speedAtMs = nowMs
        }
        val src = packetSource(style) ?: return
        val proj = VehicleTrack.projectOntoShape(vLat, vLng, route.pts, route.cumM, hintM)
        if (proj.offM > VehicleFocus.OFF_ROUTE_M) { sendEmpty(src); return }
        hintM = proj.distM
        var nextM: Double? = null
        for (a in route.stopAlongM) if (a > proj.distM + 15.0) { nextM = a - proj.distM; break }
        val span = CyberGeo.packetSpanM(route.totalM - proj.distM, nextM)
        if (span <= 0.0) { sendEmpty(src); return }
        sb.setLength(0)
        sb.append("{\"type\":\"FeatureCollection\",\"features\":[")
        for (i in 0 until CyberGeo.PACKETS) {
            val ph = CyberGeo.packetPhase(nowMs, i)
            VehicleTrack.pointAtDistanceInto(route.pts, route.cumM, route.totalM, proj.distM + ph * span, ll)
            if (i > 0) sb.append(',')
            sb.append("{\"type\":\"Feature\",\"properties\":{\"a\":")
            sb.append(Math.round(CyberGeo.packetAlpha(ph) * 100.0) / 100.0)
            sb.append("},\"geometry\":{\"type\":\"Point\",\"coordinates\":[")
            VehicleJson.appendCoord(sb, ll[1])
            sb.append(',')
            VehicleJson.appendCoord(sb, ll[0])
            sb.append("]}}")
        }
        sb.append("]}")
        src.setGeoJson(sb.toString())
        pktEmpty = false
    }

    private fun packetSource(style: Style): GeoJsonSource? {
        if (pktStyle !== style || pktSrc == null) {
            pktSrc = style.getSourceAs(VehicleIds.CYBER_PACKET_SRC)
            pktStyle = style
        }
        return pktSrc
    }

    private fun sendEmpty(src: GeoJsonSource) {
        if (pktEmpty) return
        src.setGeoJson(VehicleJson.EMPTY)
        pktEmpty = true
    }
}
