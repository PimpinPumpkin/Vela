package app.vela.ui.map.car

import android.content.Context
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * A car's mesh ("VCAR" v1): one interleaved vertex buffer (position as three floats in meters, x right, y forward, z up, ground at z = 0;
 * normal as three signed bytes plus a byte for the wheel the vertex belongs to), one 16-bit index buffer, and a table of parts, each a
 * material and a range of the index buffer. A lamp is its own part, so it can be lit. `assets/car/README.md` names who made the models.
 */
class CarModel(
    val vertices: ByteBuffer,
    val indices: ByteBuffer,
    val parts: List<Part>,
    val halfWidth: Float,
    val halfLength: Float,
    val height: Float,
    /** The file itself says which wheel a vertex belongs to, on every piece of a wheel (the coupe); else only tires and rims turn. */
    val stampedWheels: Boolean = false,
) {
    class Part(val material: Int, val firstIndex: Int, val indexCount: Int)

    /** Where a lamp's light comes from, in model meters: its lens center and outward normal.
     *  An indicator part that wraps both ends of the car gives one lamp per end. */
    class Lamp(val material: Int, val x: Float, val y: Float, val z: Float, val nx: Float, val ny: Float, val nz: Float)

    var lamps: List<Lamp> = emptyList()
        private set

    /** The four road wheels, read off the TIRE part's own vertices (see [wheelsOf]). */
    var wheels = Wheels()
        private set

    /** Wheel centers and the true tire radius, in model meters. Ids 1..4 = FL, FR, RL, RR. */
    class Wheels(
        val trackHalf: Float = 0.72f,
        val frontY: Float = 1.225f,
        val rearY: Float = -1.31f,
        val centerZ: Float = 0.318f,
        val tireR: Float = 0.319f,
        val wheelbase: Float = 2.535f,
        /** The rear axle's half track; the front one is [trackHalf]. */
        val rearTrackHalf: Float = trackHalf,
    )

    val length: Float get() = halfLength * 2f

    /** The vertex at place [i] of the index buffer. */
    internal fun index(i: Int): Int = indices.getShort(i * 2).toInt() and 0xFFFF

    companion object {
        const val STRIDE = 16

        // Material ids.
        const val PAINT = 0
        const val TRIM = 1
        const val PLASTIC = 2
        const val CHROME = 3
        const val GLASS = 4
        const val TIRE = 5
        const val RIM = 6
        const val HEAD_L = 7
        const val HEAD_R = 8
        const val TAIL_L = 9
        const val TAIL_R = 10
        const val IND_L = 11
        const val IND_R = 12
        const val MIRROR = 13
        const val PLATE = 14
        const val CARBON = 15
        const val CALIPER = 16
        const val RED_TRIM = 17
        const val WHITE = 18
        const val RIM_DARK = 19

        const val HATCHBACK = "car/hatchback.bin"
        const val COUPE = "car/coupe.bin"

        private val cached = java.util.concurrent.ConcurrentHashMap<String, CarModel>()

        /** Reads [asset] once per process; null when it is missing or malformed. */
        fun load(context: Context, asset: String): CarModel? {
            cached[asset]?.let { return it }
            val m = runCatching {
                val bytes = context.assets.open(asset).use { it.readBytes() }
                parse(bytes)
            }.onFailure { android.util.Log.w("VelaCar3d", "car model $asset unreadable", it) }.getOrNull()
            if (m != null) cached[asset] = m
            return m
        }

        fun parse(bytes: ByteArray): CarModel {
            val b = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
            val magic = ByteArray(4).also { b.get(it) }
            require(String(magic, Charsets.US_ASCII) == "VCAR") { "not a VCAR file" }
            require(b.int == 1) { "unknown VCAR version" }
            val vCount = b.int
            val iCount = b.int
            val pCount = b.int
            val parts = List(pCount) { Part(b.int, b.int, b.int) }
            val vBytes = vCount * STRIDE
            val verts = ByteBuffer.allocateDirect(vBytes).order(ByteOrder.nativeOrder())
            var minX = Float.MAX_VALUE; var maxX = -Float.MAX_VALUE
            var minY = Float.MAX_VALUE; var maxY = -Float.MAX_VALUE; var maxZ = 0f
            for (i in 0 until vCount) {
                val x = b.float; val y = b.float; val z = b.float
                verts.putFloat(x).putFloat(y).putFloat(z)
                verts.put(b.get()).put(b.get()).put(b.get()).put(b.get())
                if (x < minX) minX = x; if (x > maxX) maxX = x
                if (y < minY) minY = y; if (y > maxY) maxY = y
                if (z > maxZ) maxZ = z
            }
            verts.flip()
            val idx = ByteBuffer.allocateDirect(iCount * 2).order(ByteOrder.nativeOrder())
            for (i in 0 until iCount) idx.putShort(b.short)
            idx.flip()
            require(parts.all { it.firstIndex >= 0 && it.firstIndex + it.indexCount <= iCount }) { "part out of range" }
            // A wheel id outside the tire and rim parts means the file carries them all.
            var stamped = false
            for (p in parts) {
                if (stamped || p.material == TIRE || p.material == RIM) continue
                for (i in p.firstIndex until p.firstIndex + p.indexCount) {
                    if (verts.get((idx.getShort(i * 2).toInt() and 0xFFFF) * STRIDE + 15).toInt() != 0) { stamped = true; break }
                }
            }
            return CarModel(verts, idx, parts, (maxX - minX) / 2f, (maxY - minY) / 2f, maxZ, stamped)
                .also { it.lamps = lampsOf(verts, idx, parts); it.wheels = wheelsOf(verts, idx, parts, stamped) }
        }

        /** Averages each lamp part's vertices (and normals), split front/rear by the sign of y. */
        private fun lampsOf(verts: ByteBuffer, idx: ByteBuffer, parts: List<Part>): List<Lamp> = buildList {
            for (p in parts) {
                if (p.material !in HEAD_L..IND_R) continue
                val seen = HashSet<Int>()
                for (i in p.firstIndex until p.firstIndex + p.indexCount) seen += idx.getShort(i * 2).toInt() and 0xFFFF
                for (front in listOf(true, false)) {
                    val s = FloatArray(6); var n = 0
                    for (v in seen) {
                        val o = v * STRIDE
                        val y = verts.getFloat(o + 4)
                        if ((y >= 0f) != front) continue
                        s[0] += verts.getFloat(o); s[1] += y; s[2] += verts.getFloat(o + 8)
                        s[3] += verts.get(o + 12); s[4] += verts.get(o + 13); s[5] += verts.get(o + 14)
                        n++
                    }
                    if (n < 8) continue
                    val l = kotlin.math.sqrt(s[3] * s[3] + s[4] * s[4] + s[5] * s[5]).coerceAtLeast(1e-3f)
                    add(Lamp(p.material, s[0] / n, s[1] / n, s[2] / n, s[3] / l, s[4] / l, s[5] / l))
                }
            }
        }

        /**
         * Reads the wheel centers and the true tire radius off the TIRE part's vertices (one
         * quadrant each: FL, FR, RL, RR by the signs of x and y), then stamps every TIRE/RIM
         * vertex with its wheel id (1..4) in the pad byte after its normal, so the vertex
         * shader can pivot each wheel exactly instead of guessing by position. Vertices of
         * other parts keep pad 0 (the body). Falls back to [Wheels] defaults without the part.
         */
        private fun wheelsOf(verts: ByteBuffer, idx: ByteBuffer, parts: List<Part>, perAxle: Boolean = false): Wheels {
            val tire = parts.firstOrNull { it.material == TIRE } ?: return Wheels()
            val seen = HashSet<Int>()
            for (i in tire.firstIndex until tire.firstIndex + tire.indexCount) seen += idx.getShort(i * 2).toInt() and 0xFFFF
            if (seen.size < 16) return Wheels()
            fun px(v: Int) = verts.getFloat(v * STRIDE)
            fun py(v: Int) = verts.getFloat(v * STRIDE + 4)
            fun pz(v: Int) = verts.getFloat(v * STRIDE + 8)
            val q = Array(4) { mutableListOf<Int>() }
            for (v in seen) q[(if (px(v) < 0f) 0 else 1) + (if (py(v) < 0f) 2 else 0)] += v
            if (q.any { it.size < 4 }) return Wheels()
            val cx = q.map { l -> l.sumOf { Math.abs(px(it)).toDouble() } / l.size }
            val cy = q.map { l -> l.sumOf { py(it).toDouble() } / l.size }
            val cz = q.map { l -> l.sumOf { pz(it).toDouble() } / l.size }
            var r = 0.319f
            for (w in 0..3) {
                for (v in q[w]) {
                    val dy = py(v) - cy[w].toFloat(); val dz = pz(v) - cz[w].toFloat()
                    r = maxOf(r, kotlin.math.sqrt(dy * dy + dz * dz).toFloat())
                }
            }
            // Stamp the pad byte of every tire and rim vertex with its quadrant's id.
            for (p in parts) {
                if (p.material != TIRE && p.material != RIM) continue
                for (i in p.firstIndex until p.firstIndex + p.indexCount) {
                    val v = idx.getShort(i * 2).toInt() and 0xFFFF
                    val id = (if (px(v) < 0f) 1 else 2) + (if (py(v) < 0f) 2 else 0)
                    verts.put(v * STRIDE + 15, id.toByte())
                }
            }
            val track = ((cx[0] + cx[1] + cx[2] + cx[3]) / 4.0).toFloat()
            val fy = ((cy[0] + cy[1]) / 2.0).toFloat()
            val ry = ((cy[2] + cy[3]) / 2.0).toFloat()
            val z = ((cz[0] + cz[1] + cz[2] + cz[3]) / 4.0).toFloat()
            // The coupe's rear track is a little wider, so each of its axles turns on its own.
            val front = ((cx[0] + cx[1]) / 2.0).toFloat()
            val rear = ((cx[2] + cx[3]) / 2.0).toFloat()
            return if (perAxle) Wheels(front, fy, ry, z, r, fy - ry, rear) else Wheels(track, fy, ry, z, r, fy - ry)
        }
    }
}
