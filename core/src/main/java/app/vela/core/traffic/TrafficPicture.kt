package app.vela.core.traffic

import java.util.zip.DataFormatException
import java.util.zip.Inflater
import kotlin.math.abs

/**
 * Google's traffic picture of one map tile, read back as levels. Each direction of a road is a band
 * in one of four colors with a darker edge on both sides; two bands side by side keep the edge
 * between them. One byte a pixel is kept.
 */
class TrafficPicture(val width: Int, internal val code: ByteArray = ByteArray(width * width)) {
    private var unpacked = ByteArray(0)

    /** Reads [n] pixels (ARGB, not premultiplied) into the row at [x], [y]. */
    fun put(argb: IntArray, x: Int, y: Int, n: Int) {
        var at = y * width + x
        for (i in 0 until n) code[at++] = argb[i].let { if (it == 0) 0 else classify(it) }.toByte()
    }

    /**
     * Reads a square PNG [n] pixels wide into the picture at [x], [y], straight from its color table:
     * Google's have one, so each color is judged once, not each pixel, and no bitmap is made. False for
     * a PNG of another kind. The four quarters share one unpacking buffer.
     */
    fun putPng(png: ByteArray, x: Int, y: Int, n: Int): Boolean {
        if (png.size < 57 || int(png, 0) != 0x89504e47.toInt()) return false
        val levels = ByteArray(256)
        var at = 8
        var depth = 0
        val inflater = Inflater()
        try {
            val row = n + 1
            var have = 0
            if (unpacked.size < row * n) unpacked = ByteArray(row * n)
            val raw = unpacked
            while (at + 12 <= png.size) {
                val len = int(png, at)
                if (len < 0 || at + 12 + len > png.size) return false
                val from = at + 8
                when (int(png, at + 4)) {
                    0x49484452 -> { // IHDR: size, depth, a color table (3), no interlace
                        depth = png[from + 8].toInt()
                        if (int(png, from) != n || int(png, from + 4) != n || depth != 8 || png[from + 9].toInt() != 3 || png[from + 12].toInt() != 0) return false
                    }
                    0x504c5445 -> for (i in 0 until minOf(256, len / 3)) { // PLTE
                        levels[i] = classify(0xff000000.toInt() or ((png[from + 3 * i].toInt() and 0xff) shl 16) or
                            ((png[from + 3 * i + 1].toInt() and 0xff) shl 8) or (png[from + 3 * i + 2].toInt() and 0xff)).toByte()
                    }
                    0x74524e53 -> for (i in 0 until minOf(256, len)) { // tRNS: the same limit as classify's
                        if ((png[from + i].toInt() and 0xff) < SEEN) levels[i] = 0
                    }
                    0x49444154 -> { // IDAT, one stream in one or more pieces
                        if (depth == 0) return false
                        inflater.setInput(png, from, len)
                        while (have < row * n) {
                            val got = inflater.inflate(raw, have, row * n - have)
                            if (got <= 0) break
                            have += got
                        }
                    }
                    0x49454e44 -> break // IEND
                }
                at += 12 + len
            }
            if (have < row * n) return false
            unfilter(raw, n)
            for (r in 0 until n) {
                var from = r * row + 1
                var to = (y + r) * width + x
                for (i in 0 until n) code[to++] = levels[raw[from++].toInt() and 0xff]
            }
            return true
        } catch (e: DataFormatException) {
            return false
        } finally {
            inflater.end()
        }
    }

    /** 0 where there is no band, else the [level], with [EDGE] added on a band's darker edge.
     *  Outside the picture: [OUTSIDE]. */
    fun at(x: Int, y: Int): Int =
        if (x < 0 || y < 0 || x >= width || y * width + x >= code.size) OUTSIDE else code[y * width + x].toInt()

    /** Where the picture has traffic, coarsely. */
    fun mask(): TrafficMask {
        val side = (width + TrafficMask.CELL - 1) / TrafficMask.CELL
        val on = BooleanArray(side * side)
        // A band is three pixels wide at least, so every other pixel finds it.
        for (y in 0 until width step 2) {
            val row = (y / TrafficMask.CELL) * side
            var at = y * width
            // Test the four samples of an 8-pixel cell together.
            for (i in 0 until width / TrafficMask.CELL) {
                if (code[at].toInt() or code[at + 2].toInt() or code[at + 4].toInt() or code[at + 6].toInt() != 0) on[row + i] = true
                at += TrafficMask.CELL
            }
            for (i in at until (y + 1) * width step 2) if (code[i].toInt() != 0) on[row + side - 1] = true
        }
        return TrafficMask(side, on)
    }

    companion object {
        /** Takes a PNG's row filters off, for one byte a pixel: each row of [n] has its filter's number first. */
        private fun unfilter(b: ByteArray, n: Int) {
            val row = n + 1
            for (r in 0 until n) {
                val s = r * row + 1
                val up = s - row
                var left = 0
                when (val filter = b[s - 1].toInt()) {
                    1 -> for (i in s until s + n) { left += b[i]; b[i] = left.toByte() }
                    2 -> if (r > 0) for (i in 0 until n) b[s + i] = (b[s + i] + b[up + i]).toByte()
                    3, 4 -> {
                        var corner = 0
                        for (i in 0 until n) {
                            val top = if (r > 0) b[up + i].toInt() and 0xff else 0
                            // Average, or Paeth (which picks left when top and corner match).
                            if (filter == 3) left = (left + top) shr 1
                            else if (top != corner) {
                                val p = left + top - corner
                                val pa = abs(p - left); val pb = abs(p - top); val pc = abs(p - corner)
                                left = if (pa <= pb && pa <= pc) left else if (pb <= pc) top else corner
                            }
                            corner = top
                            left = (b[s + i] + left) and 0xff
                            b[s + i] = left.toByte()
                        }
                    }
                }
            }
        }

        private fun int(b: ByteArray, i: Int) =
            ((b[i].toInt() and 0xff) shl 24) or ((b[i + 1].toInt() and 0xff) shl 16) or ((b[i + 2].toInt() and 0xff) shl 8) or (b[i + 3].toInt() and 0xff)

        /** A color less solid than this, of 255, is no band. */
        private const val SEEN = 100

        const val FREE = 1
        const val SLOW = 2
        const val HEAVY = 3
        const val JAM = 4
        const val EDGE = 8
        const val OUTSIDE = -1

        /** Reads a color by its hue, so a small change in Google's palette still reads. Green, yellow
         *  and the two reds; the reds differ in strength, and an edge is its band's color darker or,
         *  for yellow, stronger. */
        fun classify(argb: Int): Int {
            if (argb ushr 24 < SEEN) return 0
            val r = (argb shr 16) and 0xff
            val g = (argb shr 8) and 0xff
            val b = argb and 0xff
            val max = maxOf(r, g, b)
            val span = max - minOf(r, g, b)
            if (max < 60 || span * 100 < max * 45) return 0 // white, gray, black: a sign, not a band
            val hue = when (max) {
                r -> 60f * (g - b) / span
                g -> 60f * (b - r) / span + 120f
                else -> 60f * (r - g) / span + 240f
            }.let { if (it < 0) it + 360f else it }
            val strength = 100 * span / max
            return when {
                hue in 90f..200f -> if (max >= 198) FREE else FREE + EDGE
                hue in 24f..70f -> if (strength < 81) SLOW else SLOW + EDGE
                hue > 330f || hue < 24f -> when {
                    max >= 205 -> if (strength >= 82) 0 else HEAVY // stronger: a "road closed" sign
                    strength >= 70 && max >= 145 -> JAM
                    strength < 70 && max >= 140 -> HEAVY + EDGE
                    else -> JAM + EDGE
                }
                else -> 0
            }
        }
    }
}

/** The squares of a [TrafficPicture], [CELL] pixels wide, that have any traffic in them. */
class TrafficMask internal constructor(private val side: Int, private val on: BooleanArray) {
    fun at(x: Float, y: Float): Boolean {
        val a = Math.floorDiv(x.toInt(), CELL).coerceIn(0, side - 1)
        return on[Math.floorDiv(y.toInt(), CELL).coerceIn(0, side - 1) * side + a]
    }

    /** The same with every square within [cells] of one with traffic. */
    fun grown(cells: Int): TrafficMask {
        fun along(from: BooleanArray, step: Int, line: Int) = BooleanArray(from.size).also { to ->
            for (l in 0 until side) for (i in 0 until side) if (from[l * line + i * step]) {
                for (k in maxOf(0, i - cells)..minOf(side - 1, i + cells)) to[l * line + k * step] = true
            }
        }
        return TrafficMask(side, along(along(on, 1, side), side, 1))
    }

    companion object { const val CELL = 8 }
}
