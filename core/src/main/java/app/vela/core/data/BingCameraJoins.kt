package app.vela.core.data

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan

/**
 * Evens out the joins between the car's cameras, which lie inside Microsoft's faces and not on the
 * cube's edges (SPEC 10.7): five cameras look around, 72 degrees apart, and one looks up, whose part
 * of the sky is a five-sided patch. Each has its own exposure. A join is looked for near its nominal
 * place (it moves a few degrees from car to car), and the step across it is taken out, half on each
 * side, fading over [BAND]. A join that is not found is left alone.
 *
 * Directions are as in [BingStreetside.toEquirect]: x right, y up, z the way the car drove.
 */
object BingCameraJoins {
    private const val BAND = 14.0 * PI / 180
    private val TOP_AXES = doubleArrayOf(36.0, 108.0, 180.0, 252.0, 324.0)

    /** An edge of the top camera's patch: the line [r] from the middle of the up face, facing [az] radians. */
    private class Edge(val az: Double, val r: Double) { val sin = sin(az); val cos = cos(az) }
    /** Adds a join's log gain per channel, for a direction, to [g]. */
    private fun interface Gain { fun add(x: Double, y: Double, z: Double, g: DoubleArray) }
    private class Found(val a: Double, val b: Double, val sure: Boolean)

    fun even(faces: List<IntArray>) {
        val s = sqrt(faces[0].size.toDouble()).toInt()
        val px = max(1.0, 512.0 / s) // the sample offsets grow with the pixel on small faces
        val rim = findTop(faces, s, px)
        val top = rim?.let { topGain(faces, s, px, it) }
        val sides = sideGain(faces, s, px, rim, top)
        if (top == null && sides == null) return
        apply(faces, s) { x, y, z, g -> top?.add(x, y, z, g); sides?.add(x, y, z, g) }
    }

    /** The color at a direction, as log values per channel. */
    private fun at(faces: List<IntArray>, s: Int, x: Double, y: Double, z: Double): DoubleArray {
        val c = BingStreetside.colorAt(faces, s, x, y, z)
        return DoubleArray(3) { ln(((c shr (16 - 8 * it)) and 255) + 16.0) }
    }

    private fun light(faces: List<IntArray>, s: Int, x: Double, y: Double, z: Double): Double {
        val c = BingStreetside.colorAt(faces, s, x, y, z)
        return ln((((c shr 16) and 255) + ((c shr 8) and 255) + (c and 255)) / 3.0 + 16.0)
    }

    private fun median(v: DoubleArray, n: Int = v.size): Double {
        if (n == 0) return 0.0
        v.sort(0, n)
        return (v[(n - 1) / 2] + v[n / 2]) / 2
    }

    /**
     * How clearly a line of [n] points is a join. [light] gives the brightness at point i, [d] across
     * the line. Only points that are flat on both sides count, and a join steps the same way along it.
     * [Found.a] is the score; [Found.sure] asks for [agree] of the points and a step of [step].
     */
    private fun judge(n: Int, h: Double, agree: Double, step: Double, light: (Int, Double) -> Double): Found {
        val st = DoubleArray(n)
        var m = 0
        for (i in 0 until n) {
            val a2 = light(i, -3 * h); val a1 = light(i, -h); val b1 = light(i, h); val b2 = light(i, 3 * h)
            if (abs(a1 - a2) < 0.05 && abs(b2 - b1) < 0.05) st[m++] = b1 - a1
        }
        if (m < 20) return Found(0.0, 0.0, false)
        val med = median(st, m)
        val same = (0 until m).count { st[it] * med > 0 }.toDouble() / m
        return Found(abs(med) * max(0.0, same - 0.5) * 2, med, same >= agree && abs(med) >= step)
    }

    private fun smooth(p: DoubleArray, half: Int, wrap: Boolean): DoubleArray {
        val n = p.size
        val w = DoubleArray(2 * half + 1)
        return DoubleArray(n) { i ->
            var m = 0
            for (d in -half..half) {
                val k = if (wrap) (i + d + n) % n else i + d
                if (k in 0 until n) w[m++] = p[k]
            }
            median(w, m)
        }
    }

    /** Multiplies each pixel by exp of what [gain] adds up for its direction; the black hole stays black. */
    private fun apply(faces: List<IntArray>, s: Int, gain: Gain) {
        val g = DoubleArray(3)
        for (f in 0 until 6) {
            val img = faces[f]
            for (j in 0 until s) for (i in 0 until s) {
                val u = (i + 0.5) / s * 2 - 1
                val v = 1 - (j + 0.5) / s * 2
                g.fill(0.0)
                when (f) {
                    0 -> gain.add(u, v, 1.0, g)
                    1 -> gain.add(1.0, v, -u, g)
                    2 -> gain.add(-u, v, -1.0, g)
                    3 -> gain.add(-1.0, v, u, g)
                    4 -> gain.add(u, 1.0, -v, g)
                    else -> gain.add(u, -1.0, v, g)
                }
                val c = img[j * s + i]
                if ((g[0] == 0.0 && g[1] == 0.0 && g[2] == 0.0) || (c and 0xF0F0F0) == 0) continue
                var out = 255 shl 24
                for (ch in 0 until 3) {
                    val sh = 16 - 8 * ch
                    val value = (((c shr sh) and 255) + 16) * exp(g[ch]) - 16
                    out = out or (value.roundToInt().coerceIn(0, 255) shl sh)
                }
                img[j * s + i] = out
            }
        }
    }

    /** +0.5 on the near side of a join, -0.5 on the far side, turning over the join's own softness. */
    private fun side(angle: Double, s: Int) = 0.5 * (-angle / max(0.0025, 1.0 / s)).coerceIn(-1.0, 1.0)

    /** The edges of the top camera's patch, or null when fewer than three are found. */
    private fun findTop(faces: List<IntArray>, s: Int, px: Double): List<Edge>? {
        val h = 0.004 * px
        fun along(az: Double, r: Double, t: Double, d: Double) =
            light(faces, s, (r + d) * sin(az) + t * cos(az), 1.0, (r + d) * cos(az) - t * sin(az))
        fun points(r: Double) = (r * 0.7 / 0.008).toInt()
        val found = TOP_AXES.map { axis ->
            var best = Found(0.0, 0.0, false)
            var off = 0.0
            var r = 0.83
            for (o in -10..10) for (q in 0..15) {
                val az = Math.toRadians(axis + o * 0.25)
                val rr = 0.80 + q * 0.004
                val n = points(rr)
                val f = judge(2 * n + 1, h, 0.9, 0.05) { i, d -> along(az, rr, (i - n) * 0.008, d) }
                if (f.a > best.a) { best = f; off = o * 0.25; r = rr }
            }
            // The exact place is where the step is steepest.
            var fine = -1.0
            var fineOff = off
            var fineR = r
            val step = DoubleArray(2 * points(r) + 1)
            val half = step.size / 2
            for (o in -5..5) for (q in -4..10) {
                val az = Math.toRadians(axis + off + o * 0.05)
                val rr = r + q * 0.001
                for (i in step.indices) step[i] = along(az, rr, (i - half) * 0.008, h / 2) - along(az, rr, (i - half) * 0.008, -h / 2)
                val g = abs(median(step))
                if (g > fine) { fine = g; fineOff = off + o * 0.05; fineR = rr }
            }
            Found(fineOff, fineR, best.sure)
        }
        val sure = found.filter { it.sure }
        if (sure.size < 3) return null
        val anyOff = median(sure.map { it.a }.toDoubleArray())
        val anyR = median(sure.map { it.b }.toDoubleArray())
        return found.mapIndexed { k, f ->
            Edge(Math.toRadians(TOP_AXES[k] + if (f.sure) f.a else anyOff), if (f.sure) f.b else anyR)
        }
    }

    /** The step across the patch's rim, one per degree of azimuth, and the gain that takes it out. */
    private fun topGain(faces: List<IntArray>, s: Int, px: Double, edges: List<Edge>): Gain {
        val raw = Array(3) { DoubleArray(360) }
        for (deg in 0 until 360) {
            val az = Math.toRadians(deg + 0.5)
            val rim = edges.minOf { e -> cos(az - e.az).let { if (it > 0.3) e.r / it else 9.0 } }
            fun ring(d: Double) = at(faces, s, (rim + d * px) * sin(az), 1.0, (rim + d * px) * cos(az))
            val a = ring(-0.012); val b = ring(-0.006); val c = ring(0.006); val d = ring(0.012)
            for (ch in 0 until 3) raw[ch][deg] = (c[ch] + d[ch] - a[ch] - b[ch]) / 2
        }
        val step = raw.map { p -> smooth(smooth(p, 6, true).map { it.coerceIn(-0.6, 0.6) }.toDoubleArray(), 3, true) }

        return Gain { x, y, z, g ->
            if (y <= 0 || 24 * y * y <= x * x + z * z) return@Gain // the rim is high up
            val qx = x / y; val qz = z / y
            val angle = outside(edges, qx, qz) / (1 + qx * qx + qz * qz)
            val w = 1 - abs(angle) / BAND
            if (w <= 0) return@Gain
            val deg = (Math.toDegrees(atan2(x, z)) - 0.5 + 720) % 360
            val i = deg.toInt() % 360
            val t = deg - deg.toInt()
            val k = side(angle, s) * w
            for (ch in 0 until 3) g[ch] += k * (step[ch][i] * (1 - t) + step[ch][(i + 1) % 360] * t)
        }
    }

    /** How far outside the patch the point ([x], [z]) of the plane one unit up is; negative inside. */
    private fun outside(edges: List<Edge>, x: Double, z: Double): Double {
        var d = -9.0
        for (e in edges) d = max(d, x * e.sin + z * e.cos - e.r)
        return d
    }

    /** The five upright joins between the side cameras, each a little off its place and leaning. */
    private fun sideGain(faces: List<IntArray>, s: Int, px: Double, rim: List<Edge>?, top: Gain?): Gain? {
        fun azimuth(k: Int, off: Double, lean: Double, el: Double) = Math.toRadians(k * 72 + off + lean * tan(el))
        fun light(az: Double, el: Double) = light(faces, s, sin(az) * cos(el), sin(el), cos(az) * cos(el))
        val els = DoubleArray(193) { Math.toRadians(-40 + it * 0.4) }
        val h = Math.toRadians(0.15) * px
        val offs = arrayOfNulls<DoubleArray>(5) // degrees off, lean
        val steps = arrayOfNulls<List<DoubleArray>>(5)
        for (k in 0 until 5) {
            var best = Found(0.0, 0.0, false)
            var off = 0.0
            var lean = 0.0
            for (o in -16..16) for (l in -4..4) {
                val f = judge(els.size, h, 0.75, 0.012) { i, d -> light(azimuth(k, o * 0.15, l * 0.5, els[i]) + d, els[i]) }
                if (f.a > best.a) { best = f; off = o * 0.15; lean = l * 0.5 }
            }
            if (!best.sure) continue
            val fine = DoubleArray(els.size)
            off = (-6..6).map { off + it * 0.05 }.maxBy { o ->
                for (i in els.indices) {
                    val az = azimuth(k, o, lean, els[i])
                    fine[i] = light(az + h * 2 / 3, els[i]) - light(az - h * 2 / 3, els[i])
                }
                abs(median(fine))
            }
            // The step across the join, one per degree of height from -60 to 55.
            val raw = Array(3) { DoubleArray(116) }
            val d = Math.toRadians(0.2) * px
            for (n in 0 until 116) {
                val el = Math.toRadians(n - 60.0)
                val az = azimuth(k, off, lean, el)
                fun col(by: Double): DoubleArray {
                    val x = sin(az + by) * cos(el); val y = sin(el); val z = cos(az + by) * cos(el)
                    val g = DoubleArray(3).also { top?.add(x, y, z, it) } // as it will be once the rim is even
                    return at(faces, s, x, y, z).also { for (ch in 0 until 3) it[ch] += g[ch] }
                }
                val a = col(-2 * d); val b = col(-d); val c = col(d); val e = col(2 * d)
                for (ch in 0 until 3) raw[ch][n] = (c[ch] + e[ch] - a[ch] - b[ch]) / 2
            }
            offs[k] = doubleArrayOf(off, lean)
            steps[k] = raw.map { p -> smooth(smooth(p, 10, false).map { it.coerceIn(-0.3, 0.3) }.toDoubleArray(), 4, false) }
        }
        if (steps.all { it == null }) return null

        return Gain { x, y, z, g ->
            val flat = sqrt(x * x + z * z)
            if (y >= 2.14 * flat || y <= -1.88 * flat) return@Gain // above 65 degrees or under the car
            val az = atan2(x, z)
            val k = ((Math.toDegrees(az) / 72).roundToInt() + 5) % 5 // only the nearest join can be within the band
            val (off, lean) = offs[k] ?: return@Gain
            val line = Math.toRadians(k * 72 + off + lean * (y / flat).coerceIn(-1.55, 1.43))
            val angle = ((az - line + 3 * PI) % (2 * PI) - PI) * flat / sqrt(flat * flat + y * y)
            val w = 1 - abs(angle) / BAND
            if (w <= 0 || (rim != null && y > 0 && outside(rim, x / y, z / y) < 0)) return@Gain
            val el = Math.toDegrees(atan2(y, flat))
            val t = (el + 60).coerceIn(0.0, 114.999)
            val i = t.toInt()
            val weight = side(angle, s) * w * min(1.0, (65 - el) / 10)
            val step = steps[k]!!
            for (ch in 0 until 3) g[ch] += weight * (step[ch][i] * (1 - (t - i)) + step[ch][i + 1] * (t - i))
        }
    }
}
