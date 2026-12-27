package app.vela.ui.map

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import app.vela.core.gtiles.GStreetKind
import app.vela.core.gtiles.GStreets
import app.vela.ui.AppTune
import org.maplibre.android.maps.Style
import org.maplibre.android.style.expressions.Expression
import org.maplibre.android.style.layers.FillLayer
import org.maplibre.android.style.layers.Layer
import org.maplibre.android.style.layers.LineLayer
import org.maplibre.android.style.layers.Property
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.layers.SymbolLayer

/**
 * Google's streets up close (SPEC 6.5): its pavement, sidewalks, crosswalk bars, lane lines, arrows, islands and tracks out of the close tiles ([GStreets]),
 * from map zoom 16, over the basemap's roads and Vela's own street paint. Once they stand and fill the screen those are switched off ([hides]). Not in a
 * drive, not on the black or the classic palette. The layers' names begin with "bridge_": they are the top of the roads, so whatever is put over the last
 * bridge (transit lines, traffic, the route) goes over them. Dial `googleStreets` 0 turns them off.
 */
internal object GoogleStreets {
    const val PFX = "bridge_vela-g-"
    private const val ISLE_IMG = "vela-gstreet-isle"
    private const val WAY_IMG = "vela-gstreet-way"
    /** Google draws its pavement from its zoom 17, the map's 16. */
    private const val FROM_ZOOM = 15.8f
    const val FULL_ZOOM = 16f
    private const val EDGE_DP = 1.7f

    fun enabled(amoled: Boolean) = !amoled && !app.vela.ui.MapColors.classic() && AppTune.on("googleStreets", true)

    private enum class Part(val kinds: List<GStreetKind>) {
        /** Footpaths, under all pavement. [FLIGHT] is the ground of a flight of steps, [STEPS] its dark treads. */
        PATH(listOf(GStreetKind.PATH)), TRAIL(listOf(GStreetKind.TRAIL)), LINK(listOf(GStreetKind.LINK)), FLIGHT(listOf(GStreetKind.STEPS)), STEPS(listOf(GStreetKind.STEPS)),
        WALK(listOf(GStreetKind.WALK, GStreetKind.VERGE, GStreetKind.STRIP)),
        /** Under the pavement, which covers its inner half and every curb that runs on inside another road. */
        EDGE(listOf(GStreetKind.WALK_EDGE, GStreetKind.CURB, GStreetKind.FWY_CURB, GStreetKind.TRUNK_CURB, GStreetKind.LANE_CURB)),
        PAVE(listOf(GStreetKind.LANE, GStreetKind.ROAD, GStreetKind.TRUNK, GStreetKind.FWY)),
        SIDE(listOf(GStreetKind.BIKE, GStreetKind.BUS, GStreetKind.SIDE)),
        ISLE(listOf(GStreetKind.ISLE)),
        MARK(listOf(GStreetKind.BAR)), ARROW(listOf(GStreetKind.ARROW)), STATION(listOf(GStreetKind.STATION)),
        PAINT(listOf(GStreetKind.WHITE, GStreetKind.YELLOW)), FPAINT(listOf(GStreetKind.FWY_WHITE, GStreetKind.FWY_YELLOW)),
        DASH(listOf(GStreetKind.DASH)), FDASH(listOf(GStreetKind.FWY_DASH)),
        TRACK(listOf(GStreetKind.TRACK)), TIE(listOf(GStreetKind.TRACK)), WAY(listOf(GStreetKind.WAY, GStreetKind.FWY_WAY));
        val area: Boolean get() = this >= WALK && this != EDGE && this < PAINT
    }

    /** A layer of what these take the place of: the basemap's roads, its footpaths (the tiles have Google's own, a few meters off) and Vela's own browse
     *  paint and pavement. */
    fun hides(id: String): Boolean = when {
        id.startsWith(PFX) -> false
        id == "vela-trails" -> true
        id.startsWith("vela-paint-") -> !id.startsWith("vela-paint-drive-")
        id.startsWith("vela-pavement") || id.startsWith("vela-rsurf-") -> true
        else -> (id.startsWith("road_") || id.startsWith("bridge_") || id.startsWith("tunnel_")) && "vela" !in id && "rail" !in id && "path" !in id
    }

    /** The layers for what [kinds] holds, made when first needed. [houses]: the ids of Google's house layers, which lie over the streets on the ground. */
    fun install(style: Style, src: String, kinds: Set<String>, houses: List<String>, dark: Boolean, amoled: Boolean, drive: Boolean) {
        if (!enabled(amoled)) return
        val levels = (0..GStreets.STATION_LEVEL).filter { GStreets.levelKind(it) in kinds }
        if (levels.isEmpty()) return
        images(style, dark)
        val order = style.layers.map { it.id }
        var top = order.indexOfLast { it.startsWith("bridge_") && !it.startsWith(PFX) }
        while (top + 1 < order.size && (order[top + 1].startsWith("vela-paint-") || order[top + 1].startsWith("vela-rsurf-") || order[top + 1].startsWith("vela-pavement"))) top++
        if (top < 0) return
        var anchor = order[top]
        var raised = false
        for (v in levels) {
            if (v > 0 && !raised) { raised = true; if (!drive) anchor = raise(style, houses, anchor) } // a raised street lies over the houses
            for (p in Part.entries) {
                if (p.kinds.none { it.name in kinds } || (v == GStreets.STATION_LEVEL) != (p == Part.STATION)) continue
                val id = "$PFX${p.name.lowercase()}-$v"
                if (style.getLayer(id) == null) {
                    val l = layer(id, p, src)
                    val filter = Expression.all(
                        Expression.eq(Expression.get("v"), Expression.literal(v)),
                        Expression.any(*p.kinds.map { Expression.eq(Expression.get("c"), Expression.literal(it.name)) }.toTypedArray()),
                    )
                    when (l) { is FillLayer -> l.setFilter(filter); is LineLayer -> l.setFilter(filter); is SymbolLayer -> l.setFilter(filter) }
                    color(l, p, dark)
                    style.addLayerAbove(l, anchor)
                }
                anchor = id
            }
        }
        if (!raised && !drive) raise(style, houses, anchor)
        paint(style, dark, amoled, drive)
    }

    /** Moves the house layers over [under] where they lie below it; the new top. A layer is moved only when it lies elsewhere: each move lays its tiles out anew. */
    private fun raise(style: Style, houses: List<String>, under: String): String {
        var top = under
        for (id in houses) {
            val order = style.layers.map { it.id }
            val at = order.indexOf(id)
            if (at < 0) continue
            if (at < order.indexOf(top)) {
                val l = style.getLayer(id) ?: continue
                style.removeLayer(l)
                style.addLayerAbove(l, top)
            }
            top = id
        }
        return top
    }

    /** The house layers back under all streets: a drive's streets are Vela's, at estimated widths. */
    fun lower(style: Style, houses: List<String>) {
        val roads = style.layers.firstOrNull { it.id.startsWith("road_") }?.id ?: return
        for (id in houses) {
            val order = style.layers.map { it.id }
            if (order.indexOf(id) <= order.indexOf(roads)) continue
            val l = style.getLayer(id) ?: continue
            style.removeLayer(l)
            style.addLayerBelow(l, roads)
        }
    }

    private fun zoomed(from: Float, full: Float): Expression = Expression.interpolate(Expression.linear(), Expression.zoom(), Expression.stop(from, 0f), Expression.stop(full, 1f))
    private val thin: Expression get() = Expression.interpolate(Expression.linear(), Expression.zoom(),
        Expression.stop(17f, 0.55f), Expression.stop(18f, 0.77f), Expression.stop(19f, 0.89f), Expression.stop(21f, 1.1f))
    /** A freeway's dashes: in line widths, the round caps add one. */
    private val fwyDashes: Expression get() = Expression.step(Expression.zoom(), Expression.literal(arrayOf<Any>(6.3f, 4.1f)),
        Expression.stop(18f, Expression.literal(arrayOf<Any>(7.1f, 11.4f))), Expression.stop(19f, Expression.literal(arrayOf<Any>(8f, 14.4f))))
    /** A flight's treads and the gaps between them: 1 dp at Google's zoom 17, 2 from 18, 4 from 20. */
    private val treads: Expression get() = Expression.step(Expression.zoom(), Expression.literal(arrayOf<Any>(1f, 1f)),
        Expression.stop(17f, Expression.literal(arrayOf<Any>(2f, 2f))), Expression.stop(19f, Expression.literal(arrayOf<Any>(4f, 4f))))

    private fun layer(id: String, p: Part, src: String): Layer {
        val shown = zoomed(FROM_ZOOM, FULL_ZOOM)
        val l: Layer = if (p.area) FillLayer(id, src) else if (p == Part.WAY) SymbolLayer(id, src) else LineLayer(id, src)
        l.minZoom = FROM_ZOOM
        if (l is FillLayer) l.setProperties(PropertyFactory.fillSortKey(Expression.get("o")), PropertyFactory.fillAntialias(false))
        when (p) {
            // Hard edges, as Google's are: a smoothed fill grows by a pixel all round, which closed the gaps between the bars and covered the curb line.
            Part.WALK, Part.PAVE, Part.MARK, Part.SIDE, Part.STATION -> l.setProperties(PropertyFactory.fillOpacity(shown))
            Part.ARROW -> l.setProperties(PropertyFactory.fillOpacity(zoomed(16f, 18f)))
            Part.ISLE -> l.setProperties(PropertyFactory.fillPattern(ISLE_IMG), PropertyFactory.fillOpacity(zoomed(16f, 18f)))
            Part.PATH, Part.FLIGHT -> l.setProperties(PropertyFactory.lineWidth(1f), PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND), PropertyFactory.lineOpacity(shown))
            Part.TRAIL, Part.LINK, Part.STEPS -> l.setProperties(PropertyFactory.lineWidth(1f), PropertyFactory.lineOpacity(shown),
                PropertyFactory.lineDasharray(if (p == Part.STEPS) treads else Expression.literal(arrayOf<Any>(if (p == Part.TRAIL) 2f else 3f, 1f))))
            Part.EDGE -> l.setProperties(PropertyFactory.lineWidth(EDGE_DP), PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND), PropertyFactory.lineOpacity(zoomed(16f, 17f)))
            Part.PAINT, Part.FPAINT -> l.setProperties(PropertyFactory.lineWidth(thin), PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND),
                PropertyFactory.lineOpacity(if (p == Part.FPAINT) zoomed(16.2f, 17f) else zoomed(16f, 18f)))
            Part.DASH -> l.setProperties(PropertyFactory.lineWidth(thin), PropertyFactory.lineCap(Property.LINE_CAP_ROUND),
                PropertyFactory.lineDasharray(arrayOf(5f, 9f)), PropertyFactory.lineOpacity(zoomed(17f, 18f)))
            Part.FDASH -> l.setProperties(PropertyFactory.lineWidth(thin), PropertyFactory.lineCap(Property.LINE_CAP_ROUND),
                PropertyFactory.lineDasharray(fwyDashes), PropertyFactory.lineOpacity(zoomed(16.2f, 17f)))
            Part.TRACK -> l.setProperties(PropertyFactory.lineWidth(1.75f), PropertyFactory.lineOpacity(shown))
            Part.TIE -> l.setProperties(PropertyFactory.lineWidth(4f), PropertyFactory.lineDasharray(arrayOf(0.26f, 3.77f)), PropertyFactory.lineOpacity(shown))
            // As the basemap's own arrows: they take no room from a name, and give way to one.
            Part.WAY -> l.setProperties(PropertyFactory.iconImage(match(p.kinds, { Expression.literal("$WAY_IMG-${it.name}") }, Expression.literal(""))),
                PropertyFactory.iconRotate(Expression.get("a")), PropertyFactory.iconRotationAlignment(Property.ICON_ROTATION_ALIGNMENT_MAP),
                PropertyFactory.iconPitchAlignment(Property.ICON_PITCH_ALIGNMENT_MAP), PropertyFactory.iconAllowOverlap(false),
                PropertyFactory.iconIgnorePlacement(true), PropertyFactory.iconOpacity(shown))
        }
        return l
    }

    private fun match(kinds: List<GStreetKind>, of: (GStreetKind) -> Expression, other: Expression): Expression =
        Expression.match(Expression.get("c"), other, *kinds.map { Expression.stop(it.name, of(it)) }.toTypedArray())
    private fun hex(c: String) = Expression.color(Color.parseColor(c))
    private fun station(dark: Boolean, seen: Float) = if (dark) Expression.rgba(133, 73, 73, seen) else Expression.rgba(242, 133, 133, seen)

    /** Google's colors: by night off its screens at zoom 18 to 20, by day the most frequent pixel of its picture tiles under each shape. */
    private fun color(l: Layer, part: Part, dark: Boolean) {
        val clear = Expression.rgba(0, 0, 0, 0f)
        when {
            part == Part.ISLE || part == Part.WAY -> Unit // images
            part == Part.STATION -> l.setProperties(PropertyFactory.fillColor(Expression.switchCase(Expression.eq(Expression.get("o"), Expression.literal(1)), station(dark, 0.8f), station(dark, 0.5f))))
            part == Part.TRACK -> l.setProperties(PropertyFactory.lineColor(if (dark) "#444F6F" else "#DADCE0"))
            part == Part.TIE -> l.setProperties(PropertyFactory.lineColor(if (dark) "#4A5579" else "#BDC1C6"))
            part == Part.PATH -> l.setProperties(PropertyFactory.lineColor(if (dark) "#1B7055" else "#88D3B5"))
            part == Part.TRAIL -> l.setProperties(PropertyFactory.lineColor(if (dark) "#518F6B" else "#75C7AC"))
            part == Part.LINK -> l.setProperties(PropertyFactory.lineColor(if (dark) "#44608B" else "#51C2E1"))
            part == Part.FLIGHT -> l.setProperties(PropertyFactory.lineColor(if (dark) "#44608B" else "#D7D7D7"))
            part == Part.STEPS -> l.setProperties(PropertyFactory.lineColor(if (dark) "#1B2331" else "#FFFFFF"))
            part.area && dark -> l.setProperties(PropertyFactory.fillColor(match(part.kinds, { k -> when (k) {
                GStreetKind.WALK, GStreetKind.VERGE -> hex(DarkGround.LAND)
                GStreetKind.STRIP -> hex("#26354D")
                GStreetKind.TRUNK, GStreetKind.FWY -> hex(DarkGround.HIGHWAY)
                GStreetKind.BIKE, GStreetKind.SIDE -> hex("#3E5B79")
                GStreetKind.BUS -> hex("#38516B")
                GStreetKind.BAR, GStreetKind.ARROW -> hex("#86A0BB")
                else -> hex(DarkGround.STREET)
            } }, clear)))
            part.area -> {
                fun flat(z: Float) = match(part.kinds, { k -> when (k) {
                    GStreetKind.WALK -> hex("#FFFFFF")
                    GStreetKind.VERGE -> hex(LightGround.LAND)
                    GStreetKind.STRIP -> hex("#F1F3F4")
                    GStreetKind.LANE -> hex("#DBE0E8")
                    GStreetKind.FWY -> hex(LightGround.MOTORWAY.last().second)
                    GStreetKind.BIKE -> hex("#81B4B0")
                    GStreetKind.BUS -> hex("#B3A3AE")
                    GStreetKind.SIDE -> hex("#9CADC0")
                    GStreetKind.BAR -> hex("#DFE6EE")
                    GStreetKind.ARROW -> hex("#FFFFFF")
                    else -> Expression.color(Ramps.at(LightGround.STREET, z) or 0xFF000000.toInt())
                } }, clear)
                l.setProperties(PropertyFactory.fillColor(Expression.interpolate(Expression.linear(), Expression.zoom(),
                    *LightGround.STREET.map { (z, _) -> Expression.stop(z, flat(z)) }.toTypedArray())))
            }
            part == Part.EDGE && !dark -> {
                // By day Google's app draws a thin darker line there, darker still from its zoom 19.
                fun at(street: String) = match(part.kinds, { k -> when (k) {
                    GStreetKind.WALK_EDGE -> hex("#F1EFEF"); GStreetKind.CURB -> hex(street); GStreetKind.TRUNK_CURB -> hex("#9CA5B4"); GStreetKind.FWY_CURB -> hex("#6780B0"); else -> clear
                } }, clear)
                l.setProperties(PropertyFactory.lineColor(Expression.step(Expression.zoom(), at("#BDC9D6"), Expression.stop(18f, at("#9CACBD")))))
            }
            part == Part.EDGE -> l.setProperties(PropertyFactory.lineColor(match(part.kinds, { k -> when (k) {
                GStreetKind.WALK_EDGE -> clear
                GStreetKind.LANE_CURB -> hex("#1D2A3A")
                GStreetKind.CURB -> hex(DarkGround.EDGE_STREET)
                GStreetKind.TRUNK_CURB -> hex("#394D60")
                else -> hex("#262F40")
            } }, clear)))
            part == Part.PAINT || part == Part.FPAINT -> l.setProperties(PropertyFactory.lineColor(match(part.kinds, { k ->
                if (k == GStreetKind.YELLOW || k == GStreetKind.FWY_YELLOW) hex(if (dark) "#857F47" else "#FFECB3") else hex(if (dark) "#86A0BB" else "#C1D2E1") }, clear)))
            else -> l.setProperties(PropertyFactory.lineColor(if (!dark) "#FFFFFF" else if (part == Part.FDASH) "#7C8C9C" else "#839DB8"))
        }
    }

    /** The palette changed, or a drive began (its own paint draws there) or ended. */
    fun paint(style: Style, dark: Boolean, amoled: Boolean, drive: Boolean) {
        val mine = style.layers.filter { it.id.startsWith(PFX) }
        if (mine.isEmpty()) return
        images(style, dark)
        val vis = PropertyFactory.visibility(if (!drive && enabled(amoled)) Property.VISIBLE else Property.NONE)
        for (l in mine) {
            val part = Part.entries.firstOrNull { l.id.startsWith("$PFX${it.name.lowercase()}-") } ?: continue
            l.setProperties(vis)
            color(l, part, dark)
        }
    }

    fun stands(style: Style) = style.layers.any { it.id.startsWith(PFX) }

    fun drop(style: Style) { style.layers.filter { it.id.startsWith(PFX) }.forEach { style.removeLayer(it) } }

    private fun images(style: Style, dark: Boolean) {
        val d = android.content.res.Resources.getSystem().displayMetrics.density
        style.addImage(ISLE_IMG, hatch(if (dark) "#26354D" else "#C2D3E3"))
        style.addImage("$WAY_IMG-${GStreetKind.WAY.name}", arrow(d, Color.parseColor(if (dark) "#5D6A7A" else "#8A99AD")))
        style.addImage("$WAY_IMG-${GStreetKind.FWY_WAY.name}", arrow(d, Color.parseColor(if (dark) "#BDC1C6" else "#FFFFFF")))
    }

    /** A one-way arrow, 7 by 12 dp, pointing up before it is turned. */
    private fun arrow(density: Float, color: Int): Bitmap {
        val w = Math.round(7 * density); val h = Math.round(12 * density)
        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        out.density = android.content.res.Resources.getSystem().displayMetrics.densityDpi
        val path = Path().apply {
            moveTo(w / 2f, 0f); lineTo(w.toFloat(), h * 0.42f); lineTo(w * 0.62f, h * 0.42f); lineTo(w * 0.62f, h.toFloat())
            lineTo(w * 0.38f, h.toFloat()); lineTo(w * 0.38f, h * 0.42f); lineTo(0f, h * 0.42f); close()
        }
        Canvas(out).drawPath(path, Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = color })
        return out
    }

    /** Google's hatching: strokes 1 dp wide rising to the right at 45 degrees, 6 dp apart along the row. */
    private fun hatch(stroke: String): Bitmap {
        val density = android.content.res.Resources.getSystem().displayMetrics.density
        val n = if (density % 1f == 0f) 1 else 2
        val w = Math.round(n * 6 * density).coerceAtLeast(4)
        val step = w.toFloat() / n; val half = 0.5f * density
        val c = Color.parseColor(stroke)
        val px = IntArray(w * w)
        for (y in 0 until w) for (x in 0 until w) {
            val at = (x + y + 1) % step // the same along a stroke
            val cover = (half - minOf(at, step - at) * 0.7071f + 0.5f).coerceIn(0f, 1f)
            px[y * w + x] = (Math.round(255 * cover) shl 24) or (c and 0xFFFFFF)
        }
        return Bitmap.createBitmap(px, w, w, Bitmap.Config.ARGB_8888).apply { this.density = android.content.res.Resources.getSystem().displayMetrics.densityDpi }
    }
}
