package app.vela.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import app.vela.core.model.StopDepartureLine
import app.vela.core.model.StopDepartures
import org.maplibre.android.maps.Style
import org.maplibre.android.style.expressions.Expression
import org.maplibre.android.style.layers.Property
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.layers.SymbolLayer
import org.maplibre.android.style.sources.GeoJsonSource

/**
 * A bubble on the next vehicles of a stop while its page is open: the line and the minutes until it is there.
 *
 * The page hands over its board ([setBoard], cleared when it closes). [LiveVehicles.draw] already evaluates every
 * vehicle's position each pass, so it only [offer]s the position of a vehicle whose trip it knows (one hash put
 * each, and nothing at all while no board is wanted). [frame], at most once a second, matches the board's live
 * departures to those positions, picks the next such vehicle of up to [MAX_ROUTES] routes and writes one tiny
 * GeoJSON source of its own (skipped when the text is unchanged), drawn by one symbol layer; the vehicle sources
 * are never touched. Main thread only.
 */
internal object StopCallouts {
    const val SRC = "vela-stop-callouts-src"
    const val LAYER = "vela-stop-callouts"
    const val MAX_ROUTES = 3
    /** A departure stays this long past its time (the vehicle is at the stop), then the callout goes. */
    const val HIDE_AFTER_S = 20L
    private const val FLUSH_MS = 1_000L
    private const val POS_TTL_MS = 6_000L
    private const val MAX_IMAGES = 24
    private const val EMPTY = "{\"type\":\"FeatureCollection\",\"features\":[]}"

    class Dep(val tripId: String, val epochSec: Long)
    class Route(val key: String, val label: String, val bg: Int, val fg: Int, val deps: List<Dep>)
    class Pick(val route: Route, val dep: Dep, val lat: Double, val lng: Double)

    // ---- pure parts (StopCalloutsTest) ----

    /** A feed's trip id is the board's (feed-prefixed) id's tail. */
    fun sameTrip(planTripId: String, feedTripId: String): Boolean =
        feedTripId.length >= 3 && (planTripId == feedTripId || planTripId.endsWith("_$feedTripId"))

    /**
     * The routes of [board] with a live (realtime) departure that has a trip id and is not past: one per line
     * (both directions share it), the departures soonest first, routes in the order of their soonest.
     */
    fun routesOf(board: StopDepartures?, nowSec: Long, colors: (StopDepartureLine) -> Pair<Int, Int>): List<Route> {
        if (board == null) return emptyList()
        val byKey = LinkedHashMap<String, MutableList<Dep>>()
        val first = HashMap<String, StopDepartureLine>()
        for (line in board.lines) {
            if (line.label == null) continue
            for (d in line.upcoming) {
                val t = d.tripId ?: continue
                val e = d.epochSec ?: continue
                if (!d.realtime || e < nowSec - HIDE_AFTER_S) continue
                byKey.getOrPut(line.label!!) { ArrayList() } += Dep(t, e)
                first.getOrPut(line.label!!) { line }
            }
        }
        return byKey.entries.map { (k, v) ->
            val line = first.getValue(k)
            val (bg, fg) = colors(line)
            Route(k, line.label!!, bg, fg, v.sortedBy { it.epochSec })
        }.sortedBy { it.deps.first().epochSec }
    }

    /** Minutes to a departure at [epochSec], 0 inside the last 30 s; null once the vehicle has passed the stop. */
    fun minutes(epochSec: Long, nowSec: Long): Int? {
        val left = epochSec - nowSec
        return when {
            left < -HIDE_AFTER_S -> null
            left <= 30 -> 0
            else -> Math.max(1L, Math.round(left / 60.0)).toInt()
        }
    }

    /**
     * For each route its soonest departure whose vehicle is known ([find] gives lat, lng for a plan trip id) and not
     * passed; the soonest [MAX_ROUTES] of those. A route with no known vehicle gets none.
     */
    fun choose(routes: List<Route>, nowSec: Long, find: (String) -> DoubleArray?): List<Pick> {
        val out = ArrayList<Pick>()
        for (r in routes) {
            for (d in r.deps) {
                if (minutes(d.epochSec, nowSec) == null) continue
                val p = find(d.tripId) ?: continue
                out += Pick(r, d, p[0], p[1])
                break
            }
        }
        return out.sortedBy { it.dep.epochSec }.take(MAX_ROUTES)
    }

    internal fun json(picks: List<Pick>, nowSec: Long, imageOf: (Pick, Int) -> String): String {
        if (picks.isEmpty()) return EMPTY
        val sb = StringBuilder(160 * picks.size + 48)
        sb.append("{\"type\":\"FeatureCollection\",\"features\":[")
        picks.forEachIndexed { i, p ->
            if (i > 0) sb.append(',')
            val left = minutes(p.dep.epochSec, nowSec) ?: 0
            sb.append("{\"type\":\"Feature\",\"geometry\":{\"type\":\"Point\",\"coordinates\":[")
                .append(String.format(java.util.Locale.US, "%.6f,%.6f", p.lng, p.lat))
                .append("]},\"properties\":{\"img\":\"").append(imageOf(p, left)).append("\"}}")
        }
        return sb.append("]}").toString()
    }

    // ---- state ----

    private class Pos { var lat = 0.0; var lng = 0.0; var seenMs = 0L }

    @Volatile private var routes: List<Route> = emptyList()
    @Volatile var active = false
        private set
    private val positions = HashMap<String, Pos>()
    private var textOf: (Int) -> String = { it.toString() }
    private var lastFlushMs = 0L
    private var sent = EMPTY
    private var installedStyle: Style? = null
    private val added = HashSet<String>()
    private var curNames = HashSet<String>()

    /** The open stop's board (null or without live departures: nothing to draw). */
    fun setBoard(board: StopDepartures?, text: (Int) -> String, colors: (StopDepartureLine) -> Pair<Int, Int>) {
        textOf = text
        routes = routesOf(board, DemoClock.nowSec(), colors)
        active = routes.isNotEmpty()
        if (!active) positions.clear()
        lastFlushMs = 0L
    }

    /** The sheet closed: drop the board and empty the source now (the vehicle loop may not run another pass). */
    fun clear() {
        routes = emptyList(); active = false; positions.clear()
        pushNow(installedStyle, EMPTY)
    }

    /** The vehicles are off the map: so are their bubbles, until they are back. */
    fun hide() {
        positions.clear()
        pushNow(installedStyle, EMPTY)
        installedStyle = null
    }

    /** A vehicle's current position, from [LiveVehicles.draw]; ignored while no board is wanted. */
    fun offer(tripId: String, lat: Double, lng: Double, nowMs: Long) {
        if (!active || tripId.isEmpty()) return
        val p = positions.getOrPut(tripId) { Pos() }
        p.lat = lat; p.lng = lng; p.seenMs = nowMs
    }

    /** At most once a second: re-pick the callouts and write the source when the text changed. */
    fun frame(style: Style, nowMs: Long, density: Float) {
        if (!active && sent == EMPTY) return
        if (nowMs - lastFlushMs < FLUSH_MS) return
        lastFlushMs = nowMs
        val nowSec = DemoClock.nowSec()
        positions.values.removeAll { nowMs - it.seenMs > POS_TTL_MS }
        val picks = if (!active) emptyList() else choose(routes, nowSec) { plan ->
            var hit: DoubleArray? = null
            for ((feedTrip, p) in positions) if (sameTrip(plan, feedTrip)) { hit = doubleArrayOf(p.lat, p.lng); break }
            hit
        }
        curNames = HashSet()
        val text = json(picks, nowSec) { p, left ->
            val minutes = textOf(left)
            val name = imageName(p.route, minutes)
            curNames += name
            ensureImage(style, name, p.route, minutes, density)
            name
        }
        if (text != sent) pushNow(style, text)
        if (added.size > MAX_IMAGES) {
            for (n in added.toList()) if (n !in curNames) { runCatching { style.removeImage(n) }; added.remove(n) }
        }
    }

    private fun pushNow(style: Style?, text: String) {
        sent = text
        if (style == null) return
        runCatching {
            if (installedStyle !== style) install(style)
            style.getSourceAs<GeoJsonSource>(SRC)?.setGeoJson(text)
        }
    }

    private fun install(style: Style) {
        runCatching { style.removeLayer(LAYER) }
        runCatching { style.removeSource(SRC) }
        added.clear()
        style.addSource(GeoJsonSource(SRC, EMPTY))
        style.addLayer(
            SymbolLayer(LAYER, SRC).withProperties(
                PropertyFactory.iconImage(Expression.get("img")),
                PropertyFactory.iconAnchor(Property.ICON_ANCHOR_BOTTOM),
                PropertyFactory.iconOffset(arrayOf(0f, -12f)),
                PropertyFactory.iconAllowOverlap(true),
                PropertyFactory.iconIgnorePlacement(true),
            ),
        )
        installedStyle = style
    }

    private fun imageName(r: Route, minutes: String): String =
        "vela-stopco-" + Integer.toHexString("${r.label}|${r.bg}|${r.fg}|$minutes".hashCode())

    private fun ensureImage(style: Style, name: String, r: Route, minutes: String, density: Float) {
        if (installedStyle !== style) runCatching { install(style) }
        if (name in added) return
        if (runCatching { style.addImage(name, bitmap(r, minutes, density)) }.isSuccess) added += name
    }

    /** White bubble with a pointer: the route chip (its fill and text) then the minutes. */
    private fun bitmap(r: Route, minutes: String, k: Float): Bitmap {
        fun px(dp: Float) = dp * k
        val chip = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = px(12f); isFakeBoldText = true }
        val mins = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = px(12f); isFakeBoldText = true; color = 0xFF202124.toInt() }
        val label = r.label.take(6)
        val chipW = chip.measureText(label) + px(12f)
        val pad = px(6f)
        val w = Math.ceil((pad + chipW + px(6f) + mins.measureText(minutes) + pad).toDouble()).toInt()
        val bodyH = px(24f)
        val h = Math.ceil((bodyH + px(7f)).toDouble()).toInt()
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        bmp.density = (160f * k).toInt()
        val c = Canvas(bmp)
        val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFFFFFFF.toInt() }
        val edge = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = px(1f); color = 0x33000000 }
        val body = RectF(px(0.5f), px(0.5f), w - px(0.5f), bodyH)
        c.drawRoundRect(body, px(12f), px(12f), fill)
        val tip = Path().apply { moveTo(w / 2f - px(5f), bodyH - px(1f)); lineTo(w / 2f, h - px(0.5f)); lineTo(w / 2f + px(5f), bodyH - px(1f)); close() }
        c.drawPath(tip, fill)
        c.drawRoundRect(body, px(12f), px(12f), edge)
        val chipRect = RectF(pad, px(4f), pad + chipW, bodyH - px(4f))
        c.drawRoundRect(chipRect, px(8f), px(8f), Paint(Paint.ANTI_ALIAS_FLAG).apply { color = r.bg })
        chip.color = r.fg
        val base = (bodyH - (chip.ascent() + chip.descent())) / 2f
        c.drawText(label, chipRect.left + px(6f), base, chip)
        c.drawText(minutes, chipRect.right + px(6f), base, mins)
        return bmp
    }
}
