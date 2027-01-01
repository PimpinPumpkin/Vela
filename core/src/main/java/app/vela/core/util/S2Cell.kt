package app.vela.core.util

import app.vela.core.model.LatLng
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * The center of an S2 cell from its 64-bit id (the reference decoding: face, then the Hilbert
 * curve position to a leaf (i, j), then the cube face coordinates to a point on the sphere).
 * Google's feature id `0x<cell>:0x<id>` carries one as its first half, so a place link with no
 * coordinates still says roughly where the place is: within a hundred meters for a leaf cell,
 * a few kilometers for a coarser one.
 */
object S2Cell {
    private const val MAX_LEVEL = 30
    private const val POS_BITS = 2 * MAX_LEVEL + 1
    private const val MAX_SIZE = 1L shl MAX_LEVEL
    private const val LOOKUP_BITS = 4
    private const val SWAP = 1
    private const val INVERT = 2
    private val POS_TO_IJ = arrayOf(intArrayOf(0, 1, 3, 2), intArrayOf(0, 2, 3, 1), intArrayOf(3, 2, 0, 1), intArrayOf(3, 1, 0, 2))
    private val POS_TO_ORIENTATION = intArrayOf(SWAP, 0, 0, INVERT or SWAP)
    private val lookupIj = IntArray(1 shl (2 * LOOKUP_BITS + 2))
    private val lookupPos = IntArray(1 shl (2 * LOOKUP_BITS + 2))

    init {
        for (orientation in 0 until 4) initLookup(0, 0, 0, orientation, orientation, 0)
    }

    private fun initLookup(level: Int, i: Int, j: Int, origOrientation: Int, orientation: Int, pos: Int) {
        if (level == LOOKUP_BITS) {
            val ij = (i shl LOOKUP_BITS) + j
            lookupIj[(pos shl 2) + origOrientation] = (ij shl 2) + orientation
            lookupPos[(ij shl 2) + origOrientation] = (pos shl 2) + orientation
            return
        }
        val i2 = i shl 1; val j2 = j shl 1; val pos2 = pos shl 2
        for (sub in 0 until 4) {
            val d = POS_TO_IJ[orientation][sub]
            initLookup(level + 1, i2 + (d shr 1), j2 + (d and 1), origOrientation, orientation xor POS_TO_ORIENTATION[sub], pos2 + sub)
        }
    }

    /** Computes the S2 cell id containing ([lat], [lng]) truncated to [level] (0..30). */
    fun cellId(lat: Double, lng: Double, level: Int = MAX_LEVEL): Long {
        val lvl = level.coerceIn(0, MAX_LEVEL)
        val latR = Math.toRadians(lat.coerceIn(-90.0, 90.0))
        val lngR = Math.toRadians(lng)
        val cosLat = cos(latR)
        val x = cosLat * cos(lngR)
        val y = cosLat * sin(lngR)
        val z = sin(latR)
        val ax = abs(x); val ay = abs(y); val az = abs(z)
        val face: Int
        val u: Double
        val v: Double
        when {
            ax >= ay && ax >= az -> if (x >= 0) { face = 0; u = y / x; v = z / x } else { face = 3; u = z / x; v = y / x }
            ay >= ax && ay >= az -> if (y >= 0) { face = 1; u = -x / y; v = z / y } else { face = 4; u = z / y; v = -x / y }
            else -> if (z >= 0) { face = 2; u = -x / z; v = -y / z } else { face = 5; u = -y / z; v = -x / z }
        }
        val i = (uvToSt(u) * MAX_SIZE).toLong().coerceIn(0L, MAX_SIZE - 1)
        val j = (uvToSt(v) * MAX_SIZE).toLong().coerceIn(0L, MAX_SIZE - 1)
        var bits = face and SWAP
        var pos = 0L
        for (k in 7 downTo 0) {
            val mask = (1L shl LOOKUP_BITS) - 1
            val shift = k * LOOKUP_BITS
            val ii = ((i ushr shift) and mask).toInt()
            val jj = ((j ushr shift) and mask).toInt()
            bits = lookupPos[(((ii shl LOOKUP_BITS) or jj) shl 2) + bits]
            pos = (pos shl (2 * LOOKUP_BITS)) or (bits ushr 2).toLong()
            bits = bits and (SWAP or INVERT)
        }
        val leaf = (face.toLong() shl POS_BITS) or (pos shl 1) or 1L
        val lsb = 1L shl (2 * (MAX_LEVEL - lvl))
        return (leaf and -lsb) or lsb
    }

    /** Formats an S2 cell id as its canonical lowercase hex token with trailing zeros stripped. */
    fun toToken(id: Long): String {
        if (id == 0L) return "X"
        val hex = String.format(java.util.Locale.US, "%016x", id)
        return hex.trimEnd('0').ifEmpty { "0" }
    }

    /** Lists unique S2 tokens at [level] covering the given bounding box, capped at [maxCells]. */
    fun cellsInBox(
        south: Double,
        west: Double,
        north: Double,
        east: Double,
        level: Int = 10,
        maxCells: Int = 16,
    ): List<String> {
        val lvl = level.coerceIn(0, MAX_LEVEL)
        // Average S2 cell edge in degrees at level L: ~90 deg / 2^L; sample at 0.55x edge so cells don't skip.
        val stepLat = (90.0 / (1 shl lvl.coerceAtMost(20))) * 0.55
        val midLat = ((south + north) * 0.5).coerceIn(-85.0, 85.0)
        val stepLng = stepLat / cos(Math.toRadians(midLat)).coerceAtLeast(0.2)
        val lngSpan = if (east >= west) east - west else (east + 360.0) - west
        val out = LinkedHashSet<String>()
        var lat = south
        while (lat <= north + stepLat * 0.4 && out.size < maxCells) {
            val cLat = lat.coerceAtMost(north)
            var offset = 0.0
            while (offset <= lngSpan + stepLng * 0.4 && out.size < maxCells) {
                var lng = west + offset.coerceAtMost(lngSpan)
                if (lng > 180.0) lng -= 360.0
                out.add(toToken(cellId(cLat, lng, lvl)))
                offset += stepLng
            }
            lat += stepLat
        }
        return out.toList()
    }

    /** The id's level: 30 for a leaf, lower for every trailing zero pair. */
    fun level(id: Long): Int = MAX_LEVEL - (java.lang.Long.numberOfTrailingZeros(id) shr 1)

    /** The cell's center, or null for an id with no face or no trailing one bit. */
    fun center(id: Long): LatLng? {
        if (id == 0L) return null
        val face = (id ushr POS_BITS).toInt()
        if (face > 5) return null
        var bits = face and SWAP
        var i = 0L
        var j = 0L
        for (k in 7 downTo 0) {
            val nbits = if (k == 7) MAX_LEVEL - 7 * LOOKUP_BITS else LOOKUP_BITS
            bits += (((id ushr (k * 2 * LOOKUP_BITS + 1)) and ((1L shl (2 * nbits)) - 1)) shl 2).toInt()
            bits = lookupIj[bits]
            i += (bits shr (LOOKUP_BITS + 2)).toLong() shl (k * LOOKUP_BITS)
            j += ((bits shr 2) and ((1 shl LOOKUP_BITS) - 1)).toLong() shl (k * LOOKUP_BITS)
            bits = bits and (SWAP or INVERT)
        }
        // The decoded (i, j) is a leaf by the cell's center; the reference's delta puts the
        // center on the right half-leaf for a coarser cell.
        val delta = when {
            level(id) == MAX_LEVEL -> 1L
            ((i xor (id shr 2)) and 1L) != 0L -> 2L
            else -> 0L
        }
        val u = stToUv((2 * i + delta).toDouble() / (2 * MAX_SIZE))
        val v = stToUv((2 * j + delta).toDouble() / (2 * MAX_SIZE))
        val (x, y, z) = when (face) {
            0 -> Triple(1.0, u, v)
            1 -> Triple(-u, 1.0, v)
            2 -> Triple(-u, -v, 1.0)
            3 -> Triple(-1.0, -v, -u)
            4 -> Triple(v, -1.0, -u)
            else -> Triple(v, u, -1.0)
        }
        return LatLng(Math.toDegrees(atan2(z, hypot(x, y))), Math.toDegrees(atan2(y, x)))
    }

    private fun stToUv(s: Double): Double = if (s >= 0.5) (1.0 / 3) * (4 * s * s - 1) else (1.0 / 3) * (1 - 4 * (1 - s) * (1 - s))

    private fun uvToSt(u: Double): Double = if (u >= 0.0) 0.5 * sqrt(1.0 + 3.0 * u) else 1.0 - 0.5 * sqrt(1.0 - 3.0 * u)
}
