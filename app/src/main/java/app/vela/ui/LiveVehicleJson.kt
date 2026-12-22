package app.vela.ui

/**
 * GeoJSON for the live vehicle sources, written straight into a reused [StringBuilder] (pure JVM,
 * unit tested). Building a `FeatureCollection` out of `Feature` objects cost about 20 objects and
 * a Gson pass per vehicle per update; the heap already runs near its ceiling, so the vehicles
 * write their text instead: the properties that never change for a vehicle are one prebuilt string
 * ([pointPrefix]), the rest are numbers appended in place, and the only allocation of an update is
 * the final String handed to the source.
 *
 * Coordinates are snapped to a grid ([quantumDeg]) a fraction of a pixel wide before they are
 * written, so a frame in which nothing moved visibly produces the same text as the one before and
 * is not sent at all.
 */
internal object VehicleJson {
    const val EMPTY = "{\"type\":\"FeatureCollection\",\"features\":[]}"
    private const val SCALE = 10_000_000L // 7 decimals, about 1 cm

    fun begin(sb: StringBuilder) {
        sb.setLength(0)
        sb.append("{\"type\":\"FeatureCollection\",\"features\":[")
    }

    fun end(sb: StringBuilder) { sb.append("]}") }

    /** A quoted JSON string; quotes, backslashes and control characters are escaped. */
    fun appendString(sb: StringBuilder, s: String) {
        sb.append('"')
        var from = 0
        for (i in s.indices) {
            val c = s[i]
            if (c != '"' && c != '\\' && c >= ' ') continue
            if (i > from) sb.append(s, from, i)
            from = i + 1
            when (c) {
                '"' -> sb.append("\\\"")
                '\\' -> sb.append("\\\\")
                '\n' -> sb.append("\\n")
                '\r' -> sb.append("\\r")
                '\t' -> sb.append("\\t")
                else -> {
                    sb.append("\\u00")
                    sb.append(HEX[(c.code shr 4) and 15]).append(HEX[c.code and 15])
                }
            }
        }
        if (s.length > from) sb.append(s, from, s.length)
        sb.append('"')
    }

    private const val HEX = "0123456789abcdef"

    /** [v] with 7 decimals and no allocation; NaN and infinity write 0. */
    fun appendCoord(sb: StringBuilder, v: Double) {
        if (v.isNaN() || v.isInfinite()) { sb.append('0'); return }
        val scaled = Math.round(Math.abs(v) * SCALE)
        if (v < 0 && scaled != 0L) sb.append('-')
        sb.append(scaled / SCALE).append('.')
        var frac = (scaled % SCALE).toInt()
        var div = (SCALE / 10).toInt()
        while (div > 0) { sb.append(('0'.code + frac / div).toChar()); frac %= div; div /= 10 }
    }

    /** [v] snapped to the grid [q] (degrees) and written. */
    fun appendSnapped(sb: StringBuilder, v: Double, q: Double) {
        appendCoord(sb, if (q > 0.0) Math.rint(v / q) * q else v)
    }

    /** The grid size in degrees for a map at [mpp] meters per pixel: a power of two between 0.15 and 0.3 px, at least 1 cm. Stable under small zoom changes. */
    fun quantumDeg(mpp: Double): Double {
        val m = (mpp * 0.3).coerceIn(0.01, 200.0)
        return Math.scalb(1.0, Math.getExponent(m / 111_320.0))
    }

    /** The start of a vehicle point feature up to and including the comma after "live": everything that stays the same for the vehicle. */
    fun pointPrefix(color: String, label: String, textColor: String, rail: Boolean, vid: String, live: Boolean): String {
        val sb = StringBuilder(160)
        sb.append("{\"type\":\"Feature\",\"properties\":{\"color\":")
        appendString(sb, color)
        sb.append(",\"label\":")
        appendString(sb, label)
        sb.append(",\"tc\":")
        appendString(sb, textColor)
        sb.append(",\"rail\":").append(rail).append(",\"vid\":")
        appendString(sb, vid)
        sb.append(",\"live\":").append(live).append(',')
        return sb.toString()
    }

    /**
     * One vehicle point: [prefix] (from [pointPrefix]), the form it is drawn in ([rep] 0 dot, 1
     * sprite named [img], 2 footprint), its heading in whole degrees, and where it stands. The
     * caller writes the comma between features.
     */
    fun appendPoint(
        sb: StringBuilder, prefix: String, rep: Int, img: String?, hd: Double,
        selected: Boolean, dim: Boolean, lat: Double, lng: Double, q: Double,
    ) {
        sb.append(prefix)
        when (rep) {
            0 -> sb.append("\"dot\":true,\"spr\":false,\"shape\":false,")
            1 -> {
                sb.append("\"dot\":false,\"spr\":true,\"shape\":false,\"img\":")
                appendString(sb, img.orEmpty())
                sb.append(',')
            }
            else -> sb.append("\"dot\":false,\"spr\":false,\"shape\":true,")
        }
        var h = Math.round(hd).toInt() % 360
        if (h < 0) h += 360
        sb.append("\"hd\":").append(h)
            .append(",\"sk\":").append(if (selected) 1 else 0)
            .append(",\"sel\":").append(selected)
            .append(",\"dim\":").append(dim)
            .append("},\"geometry\":{\"type\":\"Point\",\"coordinates\":[")
        appendSnapped(sb, lng, q)
        sb.append(',')
        appendSnapped(sb, lat, q)
        sb.append("]}}")
    }

    /** The start of a polygon feature through its geometry's opening, for properties already written by the caller. */
    private fun polygonOpen(sb: StringBuilder) { sb.append("},\"geometry\":{\"type\":\"Polygon\",\"coordinates\":[[") }

    private fun ring(sb: StringBuilder, a: DoubleArray, points: Int, q: Double) {
        for (j in 0 until points) {
            if (j > 0) sb.append(',')
            sb.append('[')
            appendSnapped(sb, a[j * 2], q)
            sb.append(',')
            appendSnapped(sb, a[j * 2 + 1], q)
            sb.append(']')
        }
        sb.append("]]}}")
    }

    /** A flat footprint: fill color [color], timetable-only ([hollow]), faded ([dim]), the picked one ([sel]). [ring] holds lng/lat pairs. */
    fun appendFlatPolygon(sb: StringBuilder, color: String, hollow: Boolean, dim: Boolean, sel: Boolean, ring: DoubleArray, points: Int, q: Double) {
        sb.append("{\"type\":\"Feature\",\"properties\":{\"c\":")
        appendString(sb, color)
        sb.append(",\"hollow\":").append(hollow).append(",\"dim\":").append(dim).append(",\"sel\":").append(sel)
        polygonOpen(sb)
        ring(sb, ring, points, q)
    }

    /** An extruded footprint: body color, roof color, total height and the height where the roof starts. */
    fun appendSolidPolygon(sb: StringBuilder, color: String, roof: String, h: Double, hb: Double, ring: DoubleArray, points: Int, q: Double) {
        sb.append("{\"type\":\"Feature\",\"properties\":{\"c\":")
        appendString(sb, color)
        sb.append(",\"cl\":")
        appendString(sb, roof)
        sb.append(",\"h\":")
        appendCoord(sb, h)
        sb.append(",\"hb\":")
        appendCoord(sb, hb)
        polygonOpen(sb)
        ring(sb, ring, points, q)
    }
}

/** How often the vehicle sources are rebuilt: only as often as the picture can change. */
internal object VehicleCadence {
    const val POINT_MIN_MS = 50L
    const val POINT_MAX_MS = 500L
    const val SHAPE_MIN_MS = 100L
    const val FAST_POINT_MS = 150L
    const val FAST_SHAPE_MS = 300L
    /** A vehicle's top speed the cadence plans for, and the movement per update below which nobody sees it. */
    const val REF_SPEED_MPS = 15.0
    const val MOVE_PX = 0.6
    /** A camera move of at least this many pixels in one frame (pan plus zoom) is "fast". */
    const val FAST_CAM_PX = 30.0

    /** Milliseconds between point updates at [mpp] meters per pixel: long when zoomed out (a bus moves a fraction of a pixel a second), the frame time at street zoom. */
    fun pointMs(mpp: Double): Long = Math.round(MOVE_PX * mpp / REF_SPEED_MPS * 1000.0).coerceIn(POINT_MIN_MS, POINT_MAX_MS)

    /** Footprints move at most every [SHAPE_MIN_MS] and never faster than the points. */
    fun shapeMs(mpp: Double): Long = Math.max(SHAPE_MIN_MS, pointMs(mpp))

    /** Pixels the camera moved between two frames: the center's shift plus 256 px per zoom level. */
    fun cameraMovePx(dLatM: Double, dLngM: Double, dZoom: Double, mpp: Double): Double =
        (Math.sqrt(dLatM * dLatM + dLngM * dLngM) / Math.max(mpp, 1e-6)) + Math.abs(dZoom) * 256.0

    fun fast(movePx: Double): Boolean = movePx >= FAST_CAM_PX

    fun pointInterval(mpp: Double, fastCamera: Boolean): Long =
        if (fastCamera) Math.max(pointMs(mpp), FAST_POINT_MS) else pointMs(mpp)

    fun shapeInterval(mpp: Double, fastCamera: Boolean): Long =
        if (fastCamera) Math.max(shapeMs(mpp), FAST_SHAPE_MS) else shapeMs(mpp)
}
