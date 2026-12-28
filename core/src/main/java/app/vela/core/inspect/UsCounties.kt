package app.vela.core.inspect

import java.io.IOException
import java.util.zip.GZIPInputStream

/**
 * Which county of the United States a position is in (FIPS code: two digits of the state, three of the county), so that a health department is asked only for its own places.
 * The outlines are the Census Bureau's 1:20,000,000 counties (public domain), simplified to about 300 m (`us_counties.tsv.gz`, 221 KB, built by tools/inspect/build_us_counties.py).
 * They are read on the first question inside the country. A point just outside every outline (a pier, a sliver between two simplified borders) belongs to the nearest one within
 * about 1 km.
 */
internal object UsCounties {
    /** The box is read at once, the outline only when a place lies in the box: the sheet's first frame may be the one that asks. */
    private class County(val fips: String, val s: Int, val w: Int, val n: Int, val e: Int, text: String) {
        val rings: List<IntArray> by lazy(LazyThreadSafetyMode.PUBLICATION) { text.split('|').map(::ring) }
    }

    private val counties: List<County> by lazy { read() }

    @Volatile
    private var last: Triple<Double, Double, String?>? = null

    /** The county's FIPS code, null outside the country. */
    fun at(lat: Double, lng: Double): String? {
        if (!(bbox(lat, lng, 24.3, -125.0, 49.5, -66.8) || bbox(lat, lng, 18.8, -160.4, 22.4, -154.7) || bbox(lat, lng, 51.0, -180.0, 71.5, -129.9))) return null
        last?.let { if (it.first == lat && it.second == lng) return it.third }
        val found = find(lat * 1000, lng * 1000)
        last = Triple(lat, lng, found)
        return found
    }

    @Volatile
    private var lastAround: Triple<Double, Double, Set<String>>? = null

    /** The county of [at] and every other whose outline passes within about 900 m: the outlines are simplified, and downtown Grand Forks lies 660 m on the wrong side of the river in them. */
    fun around(lat: Double, lng: Double): Set<String> {
        val own = at(lat, lng) ?: return emptySet()
        lastAround?.let { if (it.first == lat && it.second == lng) return it.third }
        val y = lat * 1000
        val x = lng * 1000
        val out = linkedSetOf(own)
        for (c in counties) {
            if (c.fips == own || y < c.s - LINE || y > c.n + LINE || x < c.w - NEAR || x > c.e + NEAR) continue
            if (c.rings.any { distance2(y, x, it) < LINE * LINE }) out.add(c.fips)
        }
        lastAround = Triple(lat, lng, out)
        return out
    }

    private fun find(y: Double, x: Double): String? {
        var best: String? = null
        var bestD = NEAR * NEAR
        for (c in counties) {
            if (y < c.s - NEAR || y > c.n + NEAR || x < c.w - NEAR || x > c.e + NEAR) continue
            if (c.rings.count { inside(y, x, it) } % 2 == 1) return c.fips
            for (r in c.rings) {
                val d = distance2(y, x, r)
                if (d < bestD) { bestD = d; best = c.fips }
            }
        }
        return best
    }

    private fun inside(y: Double, x: Double, r: IntArray): Boolean {
        var inside = false
        var j = r.size - 2
        for (i in r.indices step 2) {
            val yi = r[i].toDouble(); val xi = r[i + 1].toDouble(); val yj = r[j].toDouble(); val xj = r[j + 1].toDouble()
            if ((yi > y) != (yj > y) && x < (xj - xi) * (y - yi) / (yj - yi) + xi) inside = !inside
            j = i
        }
        return inside
    }

    /** The squared distance to the ring, in thousandths of a degree of latitude (a degree of longitude counted at 40 degrees north). */
    private fun distance2(y: Double, x: Double, r: IntArray): Double {
        var best = Double.MAX_VALUE
        for (i in 0 until r.size - 2 step 2) {
            val ay = r[i] - y; val ax = (r[i + 1] - x) * SHRINK
            val dy = (r[i + 2] - r[i]).toDouble(); val dx = (r[i + 3] - r[i + 1]) * SHRINK
            val len = dy * dy + dx * dx
            val t = if (len == 0.0) 0.0 else (-(ay * dy + ax * dx) / len).coerceIn(0.0, 1.0)
            val py = ay + t * dy; val px = ax + t * dx
            best = minOf(best, py * py + px * px)
        }
        return best
    }

    private fun read(): List<County> = try {
        UsCounties::class.java.getResourceAsStream("/app/vela/core/inspect/us_counties.tsv.gz")?.use { raw ->
            GZIPInputStream(raw).bufferedReader(Charsets.UTF_8).useLines { lines ->
                lines.filter { it.isNotEmpty() }.map { l ->
                    val (fips, box, rings) = l.split('\t')
                    val (south, west, north, east) = box.split(' ').map { it.toInt() }
                    County(fips, south, west, north, east, rings)
                }.toList()
            }
        } ?: emptyList()
    } catch (e: IOException) {
        emptyList()
    }

    /** "39867,-75280 12,-5 ..": the first corner, then each step from the one before. */
    private fun ring(text: String): IntArray {
        val parts = text.split(' ')
        val out = IntArray(parts.size * 2)
        var y = 0
        var x = 0
        parts.forEachIndexed { i, p ->
            val c = p.indexOf(',')
            y += p.substring(0, c).toInt()
            x += p.substring(c + 1).toInt()
            out[2 * i] = y
            out[2 * i + 1] = x
        }
        return out
    }

    private const val NEAR = 10.0
    private const val LINE = 8.0
    private const val SHRINK = 0.77
}

/** The area of a source in the bundled tables: FIPS codes ("51013 51610"), a whole state ("47*"), or a box ("@32.55,-97.61,33.05,-97.03", "@CA 48.30,.." only inside that country). */
internal class UsArea(text: String) {
    private val box = if (text.startsWith("@")) text.drop(1).substringAfter(' ').split(',').map { it.toDouble() } else null
    private val country = if (text.startsWith("@") && ' ' in text) text.substring(1, 3) else null
    private val states = if (box == null) text.split(' ').filter { it.endsWith("*") }.map { it.dropLast(1) } else emptyList()
    private val counties = if (box == null) text.split(' ').toSet() else emptySet()

    /** At a line both sides are asked; an [address] that names its state leaves only that state's. */
    fun has(lat: Double, lng: Double, address: String? = null): Boolean {
        if (box != null) return bbox(lat, lng, box[0], box[1], box[2], box[3]) && (country == null || inCountry(lat, lng, country))
        val state = AddressRegion.of(address)?.let(AddressRegion::fips)
        return UsCounties.around(lat, lng).any { f -> (f in counties || f.take(2) in states) && (state == null || f.startsWith(state)) }
    }
}
