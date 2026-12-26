package app.vela.ui.map

import app.vela.core.gtiles.GTileKey
import app.vela.core.gtiles.GTileRequest
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.log2
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.tan

/** The pure part of [GoogleAreas]: which tiles a view needs and in what order they are asked for. Zooms named `zoom` are MapLibre's, one under Google's. */
internal object GoogleAreasPlan {
    /** The furthest out that Google's tiles are read (its zoom 3); the map's own far ground ([MapGround.FAR_LAYER]) is under it and beyond. */
    const val MIN_ZOOM = 2.0
    /** Up to these tiles a level reaches a third of a screen past the view, closer in half a screen: a far tile is up to five times the shapes. */
    private const val FAR_TILES = 9
    /** From these tiles outward the next two levels out are fetched ahead, down to the last one there is. */
    private const val OUT_TILES = 12
    private const val OUTERMOST_TILES = 3
    /** Far out a level comes this much early: Google changes on the whole zoom, and a view just under it would stand on the level without a single town. */
    private const val STEP_EARLY = 0.08
    /** The tiles from here in carry building outlines and no shop-street tint. They are drawn from [MapGround.BUILDINGS_FROM], where the map's own footprints start. */
    const val CLOSE_TILES = 17
    /** The coarse level a drive, and the map behind a close view, are drawn from: one tile is 1.2 km at the equator. */
    private const val COARSE_TILES = 15
    private const val FINEST_TILES = 19

    /** A part of the world, both sides 0..1, y down. */
    class Box(val x0: Double, val y0: Double, val x1: Double, val y1: Double) {
        /** Larger by [by] of its own size on every side. */
        fun grown(by: Double): Box { val w = (x1 - x0) * by; val h = (y1 - y0) * by; return Box(x0 - w, y0 - h, x1 + w, y1 + h) }
        fun contains(o: Box) = o.x0 >= x0 && o.y0 >= y0 && o.x1 <= x1 && o.y1 <= y1
        fun clippedTo(o: Box) = Box(maxOf(x0, o.x0), maxOf(y0, o.y0), minOf(x1, o.x1), minOf(y1, o.y1))
    }

    fun worldX(lng: Double) = (lng + 180) / 360
    fun worldY(lat: Double): Double {
        val r = Math.toRadians(lat.coerceIn(-85.0, 85.0))
        return (1 - ln(tan(r) + 1 / cos(r)) / PI) / 2
    }

    /** The part of the world under a flat screen of [w] x [h] dp turned by [bearing] degrees, and a twentieth more on every side. */
    fun screen(lat: Double, lng: Double, zoom: Double, bearing: Double, w: Double, h: Double): Box {
        val s = 2 * 512 * 2.0.pow(zoom)
        val c = abs(cos(Math.toRadians(bearing))); val n = abs(sin(Math.toRadians(bearing)))
        val dx = (w * c + h * n) / s; val dy = (w * n + h * c) / s
        val x = worldX(lng); val y = worldY(lat)
        return Box(x - dx, y - dy, x + dx, y + dy).grown(0.05)
    }

    /** The rectangle a set of tiles of one zoom covers. */
    fun boxOf(tiles: Set<GTileKey>): Box {
        val n = (1L shl tiles.first().z).toDouble()
        return Box(tiles.minOf { it.x } / n, tiles.minOf { it.y } / n, (tiles.maxOf { it.x } + 1) / n, (tiles.maxOf { it.y } + 1) / n)
    }

    /** The rectangle [tiles] of one zoom fill, or null when one is missing in it. */
    fun solid(tiles: Set<GTileKey>): Box? {
        if (tiles.isEmpty()) return null
        val nx = tiles.maxOf { it.x } - tiles.minOf { it.x } + 1; val ny = tiles.maxOf { it.y } - tiles.minOf { it.y } + 1
        return if (nx * ny == tiles.size) boxOf(tiles) else null
    }

    /** Tiles of one zoom: [view] must all be there before any is drawn, [wide] is drawn along with them and fills the screen down to zoom [out]. */
    class Level(val z: Int, val view: List<GTileKey>, val wide: List<GTileKey>, val out: Double)

    /** What a view wants. [must] decides whether to ask Google; everything else only rides along in the same request. */
    class Plan(val must: Level, val far: Level?, val close: Level?, val next: List<GTileKey>) {
        /** The next finer tiles under the view, which carry the small place dots (GPlaces.dots); none where Google shows no dot. */
        val dots: List<GTileKey> get() = if (must.z !in 16..18) emptyList() else next.ifEmpty { close?.view.orEmpty() }

        /** The tiles of one request, the needed ones first. */
        fun ask(have: (GTileKey) -> Boolean): List<GTileKey> {
            val other = if (must === far) close else far
            return (must.view + must.wide + other?.view.orEmpty() + other?.wide.orEmpty() + next).distinct().filterNot(have).take(GTileRequest.MAX_TILES)
        }
    }

    fun tileZoom(zoom: Double): Int? = when {
        zoom < MIN_ZOOM -> null
        zoom < 8.9 -> floor(zoom + 1 + STEP_EARLY).toInt()
        else -> floor(zoom + 1).toInt().coerceAtMost(FINEST_TILES)
    }

    /** The tiles of zoom [z] that touch [b], the middle ones first. */
    fun cover(b: Box, z: Int): List<GTileKey> {
        val n = 1 shl z
        val xs = floor(b.x0 * n).toInt().coerceAtLeast(0)..(ceil(b.x1 * n).toInt() - 1).coerceAtMost(n - 1)
        val ys = floor(b.y0 * n).toInt().coerceAtLeast(0)..(ceil(b.y1 * n).toInt() - 1).coerceAtMost(n - 1)
        val cx = (b.x0 + b.x1) / 2 * n - 0.5; val cy = (b.y0 + b.y1) / 2 * n - 0.5
        return ys.flatMap { y -> xs.map { x -> GTileKey(z, x, y) } }.sortedBy { (it.x - cx) * (it.x - cx) + (it.y - cy) * (it.y - cy) }
    }

    /** Zoomed in close, the coarse ground behind reaches as far as the screen does at this zoom: a quick pinch out ends on it. */
    private const val BACK_ZOOM = 14.0

    /** [moving]: the camera follows a car, so only the coarse ground is drawn, one screen further each way, and nothing closer is asked for. */
    fun plan(zoom: Double, view: Box, moving: Boolean): Plan? {
        val z = tileZoom(zoom) ?: return null
        fun level(z: Int, margin: Double) = Level(z, cover(view, z), cover(view.grown(margin), z), zoom - log2(1 + 2 * margin))
        val margin = if (z <= FAR_TILES) 0.3 else 0.5
        if (moving) return level(minOf(z, COARSE_TILES), if (z <= FAR_TILES) margin else 1.0).let { Plan(it, it, null, emptyList()) }
        if (z >= CLOSE_TILES) {
            val close = level(z, 0.5)
            return Plan(close, level(COARSE_TILES, (2.0.pow(zoom - BACK_ZOOM) - 1) / 2), close, if (z < FINEST_TILES) cover(view, z + 1) else emptyList())
        }
        val far = level(z, margin)
        // Far out the two coarser levels ride along, a handful of tiles: zooming out from a town to the country asked once at every rest.
        val back = if (z > OUT_TILES) emptyList() else (1..2).filter { z - it >= OUTERMOST_TILES }.flatMap { cover(view.grown(if (it == 1) 0.5 else 1.5), z - it) }
        return if (z == CLOSE_TILES - 1) Plan(far, far, level(CLOSE_TILES, 0.0), emptyList()) else Plan(far, far, null, back + cover(view, z + 1))
    }

    /** Between these zooms a drawn level fades in: it is gone where it would no longer fill the screen, so its border is not seen; the map's own ground shows there. */
    fun fade(l: Level): Pair<Float, Float> {
        val from = maxOf(l.out.toFloat(), if (l.z >= CLOSE_TILES) MapGround.BUILDINGS_FROM else MIN_ZOOM.toFloat())
        return from to from + 0.2f
    }
}
