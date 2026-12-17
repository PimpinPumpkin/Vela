package app.vela.core.safety

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull
import kotlin.math.cos
import kotlin.math.hypot

private val OUTLINE_JSON = Json { ignoreUnknownKeys = true }
private fun JsonElement?.num(): Double? = (this as? JsonPrimitive)?.doubleOrNull

private fun inOutlineRing(r: DoubleArray, lat: Double, lng: Double): Boolean {
    var inside = false
    val n = r.size / 2
    var j = n - 1
    for (i in 0 until n) {
        val yi = r[2 * i]; val xi = r[2 * i + 1]
        val yj = r[2 * j]; val xj = r[2 * j + 1]
        if ((yi > lat) != (yj > lat) && lng < (xj - xi) * (lat - yi) / (yj - yi) + xi) inside = !inside
        j = i
    }
    return inside
}

/**
 * Country outlines (`country_outlines.json`, Natural Earth 1:50m admin 0, simplified to about 1 km) where the coarse country
 * boxes nest inside each other: Europe, whose boxes overlap (without outlines every Swiss, Belgian or Austrian place west of the
 * larger neighbor's box edge read as that neighbor), and the neighbors of South Africa, whose box swallows Mozambique's capital
 * and Eswatini, Lesotho, Zimbabwe, Botswana and Namibia's borderlands, plus the two Congos. A point in no outline (open sea, a
 * coast inside the simplification, a country the file does not hold) falls back to the boxes. Parsed once, on the first lookup.
 *
 * Lookup order: [SMALL] hand outlines of the enclaves and micro states the data drops or draws wrong, the 1 km outlines above,
 * then the world's land outlines (`land_outlines.json`, the area sheet's own file, keyed by ISO code, about 2 km). A point inside
 * an outline answers with that outline (a territory rectangle only replaces its own sovereign state's answer). A point in no
 * outline (a beach, pier, harbor, small island or open water) takes the nearest outline edge within [COAST_KM]; a territory
 * rectangle answers there only when no other country's outline is nearer. The caller's boxes come last and may not contradict
 * a nearer outline ([nearestIso]).
 */
object SafetyCountryOutlines {
    private const val RESOURCE = "/app/vela/core/safety/country_outlines.json"
    private const val LAND_RESOURCE = "/app/vela/core/data/land_outlines.json"

    /** The nearest land outline answers for a point this close to a coast (a beach, pier or harbor the simplification leaves in the water). */
    internal const val COAST_KM = 30.0

    private class Country(val iso: String, val rings: List<DoubleArray>, val box: DoubleArray)

    private class Land(val iso: String, val parts: List<List<DoubleArray>>, val box: DoubleArray)

    /** A territory's rectangle: it answers for a point the outlines gave to nobody or to its [parent] sovereign state. */
    private class Territory(val iso: String, val parent: String, val s: Double, val w: Double, val n: Double, val e: Double) {
        /** An island rectangle (at most 2 square degrees), as against the UAE's or an atoll group's. */
        val small = (n - s) * (e - w) <= 2.0
        val halfKm = 0.5 * hypot((n - s) * 111.0, (e - w) * 111.32 * cos(Math.toRadians((n + s) / 2)))
        fun holds(lat: Double, lng: Double, pad: Double) = lat >= s - pad && lat <= n + pad && lng >= w - pad && lng <= e + pad
    }

    /** A small territory rectangle also answers this many degrees (about 4 km) beyond its edge: a pier, a beach, the water off its coast. */
    private const val PAD_DEG = 0.04

    /**
     * Keys of land_outlines.json whose first two letters are not the country: the file marks a second piece of a country with a
     * number ("SO48" Somaliland, "AU207" the Australian Indian Ocean Territories) and takes the code of the nearest sovereign state,
     * so "NO167" (Northern Cyprus) read as Norway and "SI217" (Siachen Glacier) as Slovenia. Northern Cyprus answers as Cyprus, the
     * country Google names in an address there; the Indian Ocean piece holds only Christmas Island.
     */
    private val KEY_ISO = mapOf("CN-TW" to "TW", "NO167" to "CY", "SI217" to "IN", "AU207" to "CX")

    internal var reader: () -> String? = {
        try { SafetyCountryOutlines::class.java.getResourceAsStream(RESOURCE)?.use { it.readBytes().toString(Charsets.UTF_8) } } catch (e: Exception) { null }
    }

    internal var landReader: () -> String? = {
        try { SafetyCountryOutlines::class.java.getResourceAsStream(LAND_RESOURCE)?.use { it.readBytes().toString(Charsets.UTF_8) } } catch (e: Exception) { null }
    }

    private val countries: List<Country> by lazy { parse(reader() ?: "") }
    private val lands: List<Land> by lazy { parseLand(landReader() ?: "") }

    private fun boxOf(r: DoubleArray): DoubleArray {
        var s = 90.0; var w = 180.0; var n = -90.0; var e = -180.0
        for (i in r.indices step 2) { s = minOf(s, r[i]); n = maxOf(n, r[i]); w = minOf(w, r[i + 1]); e = maxOf(e, r[i + 1]) }
        return doubleArrayOf(s, w, n, e)
    }

    // Hand outlines (lat, lng, ...), about 100 m accurate: Natural Earth 1:50m has no Vatican, Gibraltar or Macau, draws Monaco as a
    // sliver, and puts Ceuta and Melilla inside Morocco at 2 km.
    private val SMALL: List<Country> by lazy {
        listOf(
            "VA" to doubleArrayOf(41.9075, 12.4465, 41.9060, 12.4545, 41.9015, 12.4585, 41.8985, 12.4540, 41.9000, 12.4470, 41.9040, 12.4440),
            "MC" to doubleArrayOf(43.7277, 7.4097, 43.7399, 7.4090, 43.7515, 7.4225, 43.7519, 7.4366, 43.7437, 7.4398, 43.7313, 7.4285),
            "GI" to doubleArrayOf(36.1550, -5.3560, 36.1550, -5.3380, 36.1100, -5.3360, 36.1100, -5.3560),
            "MO" to doubleArrayOf(22.2200, 113.5300, 22.2200, 113.5700, 22.1750, 113.5700, 22.1050, 113.5800, 22.1050, 113.5300, 22.1500, 113.5300),
            "ES" to doubleArrayOf(35.9150, -5.3800, 35.9150, -5.2900, 35.8700, -5.2750, 35.8600, -5.3500),
            "ES" to doubleArrayOf(35.3200, -2.9700, 35.3200, -2.9300, 35.2800, -2.9250, 35.2700, -2.9600),
        ).map { (iso, r) -> Country(iso, listOf(r), boxOf(r)) }
    }

    private fun t(iso: String, parent: String, s: Double, w: Double, n: Double, e: Double) = Territory(iso, parent, s, w, n, e)

    // Rectangles (south, west, north, east) of the islands and territories the outlines miss or give to a sovereign state. First
    // match wins: neighbors that interleave (the two Virgin Island groups, the two halves of Saint Martin) are ordered by hand.
    private val TERRITORIES: List<Territory> by lazy {
        listOf(
            // Inside a sovereign state's outline.
            t("GF", "FR", 2.1, -54.6, 5.8, -51.6), t("GP", "FR", 15.8, -61.9, 16.55, -60.95), t("MQ", "FR", 14.38, -61.25, 14.9, -60.78),
            t("RE", "FR", -21.45, 55.2, -20.8, 55.9), t("YT", "FR", -13.1, 44.95, -12.6, 45.35),
            t("GG", "FR", 49.38, -2.75, 49.52, -2.30), t("GG", "FR", 49.68, -2.30, 49.75, -2.12),
            t("BQ", "NL", 12.0, -68.5, 12.32, -68.18), t("SJ", "NO", 74.3, 10.0, 81.0, 35.0), t("SJ", "NO", 70.8, -9.2, 71.2, -7.9),
            t("EH", "MA", 20.7, -17.2, 27.66, -8.6), t("IL", "PS", 31.725, 35.15, 31.86, 35.28),
            // Outside every outline.
            t("AE", "", 22.6, 51.5, 25.9, 56.4), t("AI", "", 18.15, -63.18, 18.3, -62.95), t("AX", "", 59.85, 19.4, 60.55, 21.4),
            t("AS", "", -14.45, -170.9, -14.2, -170.5), t("AS", "", -14.3, -169.7, -14.2, -169.4), t("AS", "", -11.1, -171.15, -11.0, -171.05),
            t("BL", "", 17.87, -62.89, 17.93, -62.78), t("BM", "", 32.2, -64.9, 32.42, -64.63),
            t("BQ", "", 17.44, -63.0, 17.53, -62.93), t("BQ", "", 17.6, -63.28, 17.67, -63.2), t("BZ", "", 15.9, -88.4, 18.2, -87.4),
            t("CC", "", -12.25, 96.8, -11.8, 96.95), t("CX", "AU", -10.6, 105.5, -10.4, 105.75),
            t("CK", "", -22.2, -160.0, -18.7, -157.2), t("CK", "", -11.2, -166.1, -8.8, -157.8),
            t("FM", "", 5.2, 151.0, 9.0, 154.2), t("FM", "", 5.6, 157.0, 7.3, 161.0), t("FM", "", 5.2, 162.8, 5.6, 163.2), t("FM", "", 8.2, 137.0, 10.4, 140.2),
            t("GD", "", 11.98, -61.85, 12.55, -61.35), t("KY", "", 19.2, -81.5, 19.8, -79.65),
            t("KI", "", -2.8, 172.5, 3.8, 177.2), t("KI", "", -0.95, 169.45, -0.75, 169.65), t("KI", "", -4.8, -174.6, -2.5, -170.4),
            t("KI", "", 1.6, -157.7, 2.1, -157.2), t("KI", "", 3.8, -159.45, 3.95, -159.2), t("KI", "", 4.6, -160.5, 4.8, -160.3),
            t("KI", "", -4.1, -155.1, -3.9, -154.8), t("KI", "", -5.7, -156.0, -5.5, -155.8),
            t("MH", "", 4.5, 160.7, 14.8, 172.3), t("MP", "", 14.0, 144.8, 20.6, 146.2), t("MS", "", 16.65, -62.25, 16.83, -62.13),
            t("MF", "", 18.058, -63.16, 18.14, -62.97), t("SX", "", 17.98, -63.16, 18.058, -62.97),
            t("MT", "", 35.78, 14.15, 36.1, 14.62), t("MV", "", -0.8, 72.6, 7.15, 73.9),
            t("MU", "", -19.8, 63.3, -19.65, 63.55), t("MU", "", -10.5, 56.5, -10.3, 56.7), t("MU", "", -16.7, 59.5, -16.5, 59.7),
            t("NF", "", -29.2, 167.85, -28.95, 168.05), t("NR", "", -0.57, 166.89, -0.49, 166.97),
            t("PF", "", -18.2, -152.6, -16.2, -148.0), t("PF", "", -23.2, -149.5, -14.0, -134.5), t("PF", "", -10.7, -141.0, -7.8, -138.3),
            t("PF", "", -28.0, -151.6, -22.3, -143.9), t("PF", "", -23.3, -135.2, -23.0, -134.8),
            t("PM", "", 46.72, -56.45, 47.15, -56.08), t("PN", "", -25.2, -130.8, -23.8, -124.6),
            t("PW", "", 6.8, 134.0, 8.2, 134.8), t("PW", "", 2.9, 131.0, 5.4, 132.4),
            t("SB", "", -12.4, 155.5, -6.5, 170.3), t("SC", "", -4.9, 55.1, -3.6, 56.0), t("SC", "", -7.2, 52.6, -5.0, 53.8),
            t("SC", "", -10.2, 46.1, -9.0, 47.0), t("SC", "", -10.3, 50.9, -10.0, 51.3),
            t("SH", "", -16.05, -5.85, -15.85, -5.6), t("SH", "", -8.05, -14.5, -7.85, -14.28),
            t("SH", "", -37.45, -12.8, -37.0, -12.2), t("SH", "", -40.5, -10.0, -40.2, -9.8),
            t("TC", "", 21.1, -72.5, 21.99, -71.05), t("TK", "", -9.5, -172.7, -8.4, -171.1),
            t("TO", "", -22.4, -176.3, -15.5, -173.5), t("TV", "", -10.9, 176.0, -5.5, 180.0),
            t("VI", "", 17.65, -65.1, 17.8, -64.5), t("VI", "", 18.29, -65.1, 18.42, -64.76), t("VG", "", 18.28, -64.76, 18.8, -64.25),
            t("WF", "", -13.45, -176.35, -13.15, -176.1), t("WF", "", -14.4, -178.25, -14.2, -177.9),
        )
    }

    private fun parse(body: String): List<Country> {
        val root = try { OUTLINE_JSON.parseToJsonElement(body) as? JsonObject } catch (e: Exception) { null } ?: return emptyList()
        val out = ArrayList<Country>()
        (root["countries"] as? JsonObject)?.forEach { (iso, v) ->
            val rings = (v as? JsonArray)?.mapNotNull { r ->
                (r as? JsonArray)?.mapNotNull { it.num() }?.takeIf { it.size >= 6 && it.size % 2 == 0 }?.toDoubleArray()
            } ?: return@forEach
            if (rings.isEmpty()) return@forEach
            var s = 90.0; var w = 180.0; var n = -90.0; var e = -180.0
            for (r in rings) for (i in r.indices step 2) {
                s = minOf(s, r[i]); n = maxOf(n, r[i]); w = minOf(w, r[i + 1]); e = maxOf(e, r[i + 1])
            }
            out += Country(iso.uppercase(), rings, doubleArrayOf(s, w, n, e))
        }
        return out
    }

    private fun parseLand(body: String): List<Land> {
        val root = try { OUTLINE_JSON.parseToJsonElement(body) as? JsonObject } catch (e: Exception) { null } ?: return emptyList()
        val out = ArrayList<Land>()
        (root["land"] as? JsonObject)?.forEach { (key, v) ->
            // Keys are the ISO code, sometimes with a suffix for a second piece ("NO167") or a territory ("CN-TW" is Taiwan).
            val iso = KEY_ISO[key] ?: key.take(2).uppercase()
            val parts = ((v as? JsonObject)?.get("r") as? JsonArray)?.mapNotNull { g ->
                (g as? JsonArray)?.mapNotNull { r ->
                    (r as? JsonArray)?.mapNotNull { it.num() }?.takeIf { it.size >= 6 && it.size % 2 == 0 }?.toDoubleArray()
                }?.takeIf { it.isNotEmpty() }
            } ?: return@forEach
            if (parts.isEmpty()) return@forEach
            var s = 90.0; var w = 180.0; var n = -90.0; var e = -180.0
            for (g in parts) for (r in g) for (i in r.indices step 2) {
                s = minOf(s, r[i]); n = maxOf(n, r[i]); w = minOf(w, r[i + 1]); e = maxOf(e, r[i + 1])
            }
            out += Land(iso, parts, doubleArrayOf(s, w, n, e))
        }
        return out
    }

    private fun holds(c: Country, lat: Double, lng: Double): Boolean {
        val b = c.box
        if (lat < b[0] || lat > b[2] || lng < b[1] || lng > b[3]) return false
        var inside = false
        for (r in c.rings) if (inOutlineRing(r, lat, lng)) inside = !inside
        return inside
    }

    /**
     * The country whose outline holds the point, or the one whose coast is within [COAST_KM]; null in open sea and in no outline.
     * [TERRITORIES] answer for a point inside the sovereign state that draws the territory inside its own outline (France's overseas
     * departments, Svalbard, East Jerusalem), and for a point in no outline when no other country's outline is nearer: an island
     * rectangle also holds the sea a few km around it, and a large rectangle (the UAE's) holds none of the water a neighbor's coast
     * is closer to. Precise outlines always beat rectangles.
     */
    fun isoAt(lat: Double, lng: Double): String? {
        val inside = containingIso(lat, lng)
        if (inside != null) {
            for (t in TERRITORIES) if (t.parent == inside && t.holds(lat, lng, 0.0)) return t.iso
            return inside
        }
        val near = nearestLand(lat, lng, COAST_KM)
        // Exact rectangles first, then the small ones widened by [PAD_DEG], so a neighbor's margin never takes a point from a rectangle that holds it.
        for (pass in 0..1) for (t in TERRITORIES) {
            if (pass == 1 && !t.small) continue
            if (!t.holds(lat, lng, if (pass == 1) PAD_DEG else 0.0)) continue
            // A point inside a small island rectangle is on that territory whatever coast is near (the Aland islands, Guernsey); in its margin
            // the territory must be nearer than the edge, that is the edge is farther than the rectangle's half diagonal.
            if (near == null || near.first == t.iso || (t.parent.isNotEmpty() && near.first == t.parent) ||
                (t.small && (pass == 0 || t.halfKm < near.second))) return t.iso
        }
        return near?.first
    }

    /** The country of the nearest outline edge within [maxKm] km, or null: the coarse boxes must not name a different country than this. */
    fun nearestIso(lat: Double, lng: Double, maxKm: Double): String? = nearestLand(lat, lng, maxKm)?.first

    private val known: Set<String> by lazy { (countries.map { it.iso } + lands.map { it.iso } + TERRITORIES.map { it.iso } + SMALL.map { it.iso }).toSet() }

    /** True when [iso] is a country or territory code the outlines (or the territory rectangles) know. */
    fun knows(iso: String): Boolean = iso in known

    private fun containingIso(lat: Double, lng: Double): String? {
        for (c in SMALL) if (holds(c, lat, lng)) return c.iso
        for (c in countries) if (holds(c, lat, lng)) return c.iso
        for (l in lands) {
            val b = l.box
            if (lat < b[0] || lat > b[2] || lng < b[1] || lng > b[3]) continue
            // Even-odd over one polygon's own rings (the outer ring and its holes).
            for (g in l.parts) {
                var inside = false
                for (r in g) if (inOutlineRing(r, lat, lng)) inside = !inside
                if (inside) return l.iso
            }
        }
        return null
    }

    /**
     * The land of every country whose box meets the view, by ISO code: the outer ring of each part (flat lat/lng pairs), thinned to
     * at most [maxPoints] points a ring. A box that crosses the antimeridian (west greater than east) takes every longitude.
     * The overview tints these under the finer figures so no land in view is left unshaded.
     */
    fun landInView(south: Double, west: Double, north: Double, east: Double, maxPoints: Int): Map<String, List<DoubleArray>> {
        val out = LinkedHashMap<String, ArrayList<DoubleArray>>()
        for (l in lands) {
            val b = l.box
            if (b[2] < south || b[0] > north) continue
            if (west <= east && (b[3] < west || b[1] > east)) continue
            for (g in l.parts) {
                val r = g.firstOrNull() ?: continue
                val n = r.size / 2
                val step = ((n + maxPoints - 1) / maxPoints).coerceAtLeast(1)
                val kept = (0 until n step step).toList()
                if (kept.size < 3) continue
                out.getOrPut(l.iso) { ArrayList() } += DoubleArray(kept.size * 2) { i -> r[2 * kept[i / 2] + i % 2] }
            }
        }
        return out
    }

    /** The country of the nearest land outline edge within [maxKm], with that distance in km; null when none is that close. */
    private fun nearestLand(lat: Double, lng: Double, maxKm: Double): Pair<String, Double>? {
        val kx = 111.32 * cos(Math.toRadians(lat)).coerceAtLeast(0.05)
        val padLat = maxKm / 111.0
        val padLng = maxKm / kx
        var best = maxKm
        var iso: String? = null
        for (l in lands) {
            val b = l.box
            if (lat < b[0] - padLat || lat > b[2] + padLat || lng < b[1] - padLng || lng > b[3] + padLng) continue
            for (g in l.parts) for (r in g) {
                val n = r.size / 2
                var j = n - 1
                for (i in 0 until n) {
                    val d = segKm(lat, lng, r[2 * j], r[2 * j + 1], r[2 * i], r[2 * i + 1], kx)
                    if (d < best) { best = d; iso = l.iso }
                    j = i
                }
            }
        }
        return iso?.let { it to best }
    }

    /** Distance in km from the point to the segment a-b on a local flat projection (kx km per degree of longitude). */
    private fun segKm(lat: Double, lng: Double, aLat: Double, aLng: Double, bLat: Double, bLng: Double, kx: Double): Double {
        val ax = (aLng - lng) * kx; val ay = (aLat - lat) * 111.0
        val bx = (bLng - lng) * kx; val by = (bLat - lat) * 111.0
        val dx = bx - ax; val dy = by - ay
        val len2 = dx * dx + dy * dy
        val t = if (len2 == 0.0) 0.0 else ((-ax * dx - ay * dy) / len2).coerceIn(0.0, 1.0)
        return hypot(ax + t * dx, ay + t * dy)
    }
}
