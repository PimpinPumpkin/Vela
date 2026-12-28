package app.vela.core.data.camera

/**
 * Pure rules of the camera wall (SPEC 4.9c): the grid shape for n pinned cameras, which tiles are on screen
 * ([visibleTiles]: every one of them plays, there is no count cap) and when a tile that failed tries again ([retryDelayMs]).
 */
object CameraMonitorLayout {
    /** A tile that failed tries again after 10 s, then 30 s, then every 60 s, for as long as it is on screen. [attempt] counts the retries made so far. */
    fun retryDelayMs(attempt: Int): Long = when {
        attempt <= 0 -> 10_000L
        attempt == 1 -> 30_000L
        else -> 60_000L
    }

    /** Whether a failed video tile schedules its next try: on screen, active, and not limited to another country (that never answers from here). */
    fun retryDue(failed: Boolean, playing: Boolean, active: Boolean, video: Boolean, regionLimited: Boolean): Boolean =
        failed && playing && active && video && !regionLimited

    /** The tiles in pinned order with the region-limited ones after the working ones (stable within each group). */
    fun <T> regionLast(items: List<T>, regionLimited: (T) -> Boolean): List<T> {
        val (limited, ok) = items.partition(regionLimited)
        return ok + limited
    }

    /**
     * The tiles that are on screen: their box meets the visible part of the wall, [scrollY] to [scrollY] + [viewH] vertically, and a strip tile
     * of the one-large layout ([focus] is the large one, -1 for the grid) also meets [stripOff] to [stripOff] + [viewW] horizontally.
     * Units are the caller's (dp). Tiles scrolled out of sight release their player; every visible video tile plays.
     */
    fun visibleTiles(wall: Wall, focus: Int, scrollY: Float, viewH: Float, stripOff: Float, viewW: Float): Set<Int> {
        val out = HashSet<Int>()
        for ((i, b) in wall.boxes.withIndex()) {
            if (b.y + b.h <= scrollY || b.y >= scrollY + viewH) continue
            if (focus >= 0 && i != focus && (b.x + b.w - stripOff <= 0f || b.x - stripOff >= viewW)) continue
            out.add(i)
        }
        return out
    }

    data class Grid(val rows: Int, val cols: Int)

    /** 1: full; 2: stacked in portrait, side by side in landscape; 3 to 4: 2x2; 5 to 6: 2 columns by 3 rows in portrait, 3 by 2 in landscape. */
    fun grid(n: Int, landscape: Boolean): Grid = when {
        n <= 1 -> Grid(1, 1)
        n == 2 -> if (landscape) Grid(1, 2) else Grid(2, 1)
        n <= 4 -> Grid(2, 2)
        landscape -> Grid(2, (n + 1) / 2)
        else -> Grid((n + 1) / 2, 2)
    }

    /** One tile's box inside the wall, in the caller's units (dp), before any centering. */
    data class Box(val x: Float, val y: Float, val w: Float, val h: Float)

    /** The tiles plus the wall's natural [height] and, for the one-large layout, the strip's vertical span and total width. */
    data class Wall(val boxes: List<Box>, val height: Float, val stripTop: Float = 0f, val stripBottom: Float = 0f, val stripWidth: Float = 0f)

    /** A tile is its picture (full tile width, its own aspect; a portrait source is capped at the tile width as height) plus a caption strip. */
    fun tileHeight(width: Float, aspect: Float, caption: Float): Float = width / aspect.coerceAtLeast(1f) + caption

    /**
     * Tiles at their natural height. Grid: rows of [grid] shape, each tile as tall as its own picture needs, a row as tall as its tallest tile.
     * One large ([focus] is an index): that tile on top (full width, or as wide as keeps it under 62% of the height in landscape) and
     * the others beside each other beneath at 1/3 (portrait) or 1/5 (landscape) of the width, wider than the wall when they are many, so the strip scrolls.
     * Tiles keep their pinned order so a layout switch only moves and resizes them and the players inside are never rebuilt.
     */
    fun natural(aspects: List<Float>, landscape: Boolean, focus: Int, w: Float, h: Float, gap: Float, caption: Float): Wall {
        val n = aspects.size
        if (n == 0) return Wall(emptyList(), 0f)
        if (focus in 0 until n && n >= 2) {
            val a = aspects[focus].coerceAtLeast(1f)
            val bw = if (landscape) minOf(w, (h * 0.62f - caption) * a) else w
            val bh = tileHeight(bw, a, caption)
            val sw = (w - gap * (if (landscape) 4 else 2)) / (if (landscape) 5 else 3)
            val top = bh + gap
            var x = 0f
            var tallest = 0f
            val strip = ArrayList<Box>()
            for (i in 0 until n) if (i != focus) {
                val th = tileHeight(sw, aspects[i], caption)
                strip.add(Box(x, top, sw, th)); x += sw + gap; tallest = maxOf(tallest, th)
            }
            val sWidth = x - gap
            var k = 0
            return Wall(List(n) { i -> if (i == focus) Box((w - bw) / 2, 0f, bw, bh) else strip[k++] }, top + tallest, top, top + tallest, sWidth)
        }
        val g = grid(n, landscape)
        val cw = (w - gap * (g.cols - 1)) / g.cols
        val out = arrayOfNulls<Box>(n)
        var y = 0f
        for (r in 0 until g.rows) {
            var rowH = 0f
            for (c in 0 until g.cols) {
                val i = r * g.cols + c
                if (i >= n) break
                val th = tileHeight(cw, aspects[i], caption)
                out[i] = Box(c * (cw + gap), y, cw, th); rowH = maxOf(rowH, th)
            }
            y += rowH + gap
        }
        return Wall(out.map { it!! }, y - gap)
    }
}
