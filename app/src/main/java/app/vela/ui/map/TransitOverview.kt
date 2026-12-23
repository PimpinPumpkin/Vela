package app.vela.ui.map

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import app.vela.core.model.LatLng
import app.vela.core.model.TransitItinerary
import app.vela.core.model.TransitMode
import app.vela.core.model.TransitStep
import app.vela.core.model.distanceTo
import org.maplibre.android.maps.Style
import org.maplibre.geojson.Feature
import org.maplibre.geojson.Point

/**
 * What the map shows of the transit list (SPEC 8, Trips): the picked trip in its lines' colors, up to two others in gray, the
 * time of each on its line, a disc at both ends and a badge with the line's number. A trip whose longest ride is one already
 * drawn gets no line of its own: rows with the same train and another bus at its end show that train once.
 */
internal object TransitOverview {
    private const val ROWS = 3
    /** "fill|edge" of the other trips' lines. */
    const val OTHER_COLOR = "#BDC1C6|#959A9F"
    /** A trip's line has a point at least every this much of its length, so a bubble finds a place on a train without stops. */
    private const val PIECES = 120

    fun stops(s: TransitStep): List<LatLng> = (listOf(s.boardStop) + s.intermediateStops + s.alightStop).mapNotNull { it?.location }

    /** The way of a ride as it is drawn; null when only a straight line across the map is known ([TransitShapes]). */
    fun drawnLine(s: TransitStep): List<LatLng>? = TransitShapes.of(s)?.takeIf { it.size >= 2 } ?: stops(s).takeIf(TransitShapes::real)

    fun rideLine(s: TransitStep): List<LatLng> = drawnLine(s) ?: stops(s)

    /** The whole way from door to door, walks straight where their path is not known. */
    fun line(t: TransitItinerary): List<LatLng> {
        val way = ArrayList<LatLng>()
        for (s in t.steps) {
            val leg = if (s.mode == TransitMode.WALK) TransitShapes.of(s) ?: listOfNotNull(s.walkFrom, s.walkTo) else rideLine(s)
            for (p in leg) if (way.lastOrNull() != p) way.add(p)
        }
        val step = meters(way) / PIECES
        if (way.size < 2 || step <= 0) return way
        return way.zipWithNext().flatMap { (a, b) ->
            val n = (a.distanceTo(b) / step).toInt().coerceIn(1, PIECES)
            (0 until n).map { k -> LatLng(a.lat + (b.lat - a.lat) * k / n, a.lng + (b.lng - a.lng) * k / n) }
        } + way.last()
    }

    private fun meters(line: List<LatLng>) = line.zipWithNext { a, b -> a.distanceTo(b) }.sum()

    private fun mainRide(t: TransitItinerary): String? = t.steps.filter { it.line != null }.maxByOrNull { meters(stops(it)) }
        ?.let { it.line!!.name + "@" + it.boardStop?.name.orEmpty() }

    /** The other trips drawn beside [chosen]: their place in [trips] and their way. One with a ride of unknown way is left out. */
    fun others(trips: List<TransitItinerary>, chosen: TransitItinerary): List<Pair<Int, List<LatLng>>> {
        val seen = hashSetOf(mainRide(chosen))
        return trips.take(ROWS).filter { t -> t !== chosen && t.steps.all { it.line == null || drawnLine(it) != null } && mainRide(t)?.let(seen::add) == true }
            .map { t -> trips.indexOfFirst { it === t } to line(t) }.filter { it.second.size >= 2 }.take(ROWS - 1)
    }

    fun bubbles(trips: List<TransitItinerary>, chosen: TransitItinerary, others: List<Pair<Int, List<LatLng>>>): List<RouteBubble> {
        val lines = listOf(trips.indexOfFirst { it === chosen } to line(chosen)) + others
        val at = RouteBubblePoints.of(lines.map { it.second }, picked = 0)
        return lines.mapIndexedNotNull { i, (index, _) ->
            // A gray trip wears its time only when it needs no change.
            if (i > 0 && trips[index].steps.count { it.line != null } != 1) return@mapIndexedNotNull null
            val label = (if (i == 0) chosen else trips[index]).durationText?.takeIf { it.isNotBlank() } ?: return@mapIndexedNotNull null
            RouteBubble(index = index, at = at[i] ?: return@mapIndexedNotNull null, label = label.replace(HOURS, "$1 h"), selected = i == 0)
        }
    }

    /** Google writes "1 hr 8 min" where the mode tabs and the drives' bubbles say "1 h 8 min". */
    private val HOURS = Regex("(\\d+) hr\\b")

    /** The badge of each ride that takes a good part of the trip, on the middle of its line: a number or a short code, not a name. */
    fun badges(t: TransitItinerary): List<Pair<TransitStep, LatLng>> {
        val all = meters(line(t))
        return t.steps.mapNotNull { s ->
            val way = drawnLine(s).orEmpty()
            if (s.line == null || s.line!!.name.length !in 1..4 || way.size < 2 || meters(way) < all * 0.2) null else s to middle(way)
        }
    }

    private fun middle(way: List<LatLng>): LatLng {
        var left = meters(way) / 2
        for ((a, b) in way.zipWithNext()) {
            val d = a.distanceTo(b)
            if (d >= left && d > 0) return LatLng(a.lat + (b.lat - a.lat) * left / d, a.lng + (b.lng - a.lng) * left / d)
            left -= d
        }
        return way.last()
    }

    /** The preview's own marks on the chosen trip: a disc at both ends, the line badges, and the names of the first and last stop. */
    fun features(style: Style, chosen: TransitItinerary, density: Float): List<Feature> {
        val out = ArrayList<Feature>()
        fun point(kind: String, p: LatLng): Feature = Feature.fromGeometry(Point.fromLngLat(p.lng, p.lat)).also { it.addStringProperty("kind", kind); out.add(it) }
        val way = line(chosen)
        if (way.size >= 2) { point("end", way.first()); point("end", way.last()) }
        for ((s, p) in badges(chosen)) point("badge", p).addStringProperty("icon", badge(style, s.line!!.name, s.line!!.colorHex, s.line!!.textColorHex, density))
        // Where the rider gets on and off, by name (King's Cross St. Pancras, Tower Hill).
        val rides = chosen.steps.filter { it.line != null }
        for (stop in listOfNotNull(rides.firstOrNull()?.boardStop, rides.lastOrNull()?.alightStop)) {
            val p = stop.location ?: continue
            point("transfer", p).addStringProperty("t", stop.name)
        }
        return out
    }

    /** The line's number on its own color: 19 dp high, nearly square corners. */
    private fun badge(style: Style, name: String, colorHex: String?, textHex: String?, d: Float): String {
        fun parse(hex: String?) = hex?.takeIf { it.startsWith("#") }?.let { runCatching { android.graphics.Color.parseColor(it) }.getOrNull() }
        val fill = parse(colorHex) ?: android.graphics.Color.parseColor("#4285F4")
        val ink = parse(textHex) ?: if (android.graphics.Color.luminance(fill) > 0.5f) android.graphics.Color.parseColor("#202124") else android.graphics.Color.WHITE
        val id = "vela-transit-badge-$name-$fill-$ink"
        if (style.getImage(id) != null) return id
        val text = Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
            typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL); textSize = 13.5f * d; color = ink; textAlign = Paint.Align.CENTER
        }
        val h = 18.9f * d
        val w = maxOf(h, text.measureText(name) + 7f * d)
        val bmp = Bitmap.createBitmap(kotlin.math.ceil(w).toInt(), kotlin.math.ceil(h).toInt(), Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        c.drawRoundRect(0f, 0f, w, h, 1.2f * d, 1.2f * d, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = fill })
        c.drawText(name, w / 2, h / 2 - (text.ascent() + text.descent()) / 2, text)
        style.addImage(id, bmp)
        return id
    }
}
