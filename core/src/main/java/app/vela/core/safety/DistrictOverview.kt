package app.vela.core.safety

import app.vela.core.model.LatLng
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.cos

/**
 * The bundled district tables of [DistrictLevels] as areas of the zoomed-out safety layer ([SafetyOverview.items]): the same rows, read through the same classifier as the
 * place sheet. A country with thousands of units draws its states in a wide view and its municipalities from about zoom 6 in, so a country is never half filled. A table
 * that covers one part of crime ([AreaData.only]) carries no overall level: its areas show under the chip of that kind only, colored by the comparison the page gives,
 * and the plain view keeps the country's tint there.
 */
internal object DistrictOverview {
    private class Layer(val iso: String, val resource: String, val unit: AreaUnit, /** The coarser table for a view taller than [WIDE_DEG]. */ val wide: String? = null, val south: Double, val west: Double, val north: Double, val east: Double)

    /** One drawable area with its box. */
    private class Drawn(val item: OverviewItem, val south: Double, val west: Double, val north: Double, val east: Double) {
        val size get() = (north - south) * (east - west)
    }

    /** View heights, in degrees of latitude: above the first a country with a coarser table draws that one. */
    const val WIDE_DEG = 9.0

    /** An area lower and narrower than this share of the view is a speck: it is left to the area or country under it. */
    private const val SPECK = 1.0 / 250

    /** At most this many areas in one view, the largest first. */
    const val MAX_AREAS = 900

    private val layers = listOf(
        Layer("IN", "in_districts.json", AreaUnit.MUNICIPALITY, "in_states.json", 6.5, 68.0, 37.2, 97.5),
        Layer("MX", "mx_municipalities.json", AreaUnit.MUNICIPALITY, "mx_states.json", 14.4, -118.6, 32.8, -86.6),
        Layer("AR", "ar_departments.json", AreaUnit.MUNICIPALITY, null, -55.2, -73.6, -21.7, -53.6),
        Layer("IT", "it_areas.json", AreaUnit.MUNICIPALITY, null, 35.4, 6.6, 47.2, 18.6),
        Layer("BD", "bd_divisions.json", AreaUnit.REGION, null, 20.5, 88.0, 26.7, 92.7),
        Layer("CO", "co_bogota.json", AreaUnit.NEIGHBOURHOOD, null, 3.7, -74.5, 4.9, -73.9),
        Layer("DO", "do_provinces.json", AreaUnit.REGION, null, 17.4, -72.1, 20.0, -68.3),
        Layer("PA", "pa_provinces.json", AreaUnit.REGION, null, 7.1, -83.1, 9.7, -77.1),
        Layer("JP", DistrictLevels.JAPAN_CRIMES, AreaUnit.MUNICIPALITY, null, 33.0, 130.0, 35.7, 139.9),
        Layer("JP", DistrictLevels.KYOTO_RESOURCE, AreaUnit.MUNICIPALITY, null, 34.7, 134.8, 35.8, 136.1),
        Layer("JP", DistrictLevels.JAPAN_RESOURCE, AreaUnit.MUNICIPALITY, null, 24.0, 122.9, 45.6, 146.0),
    )

    private val drawn = ConcurrentHashMap<String, List<Drawn>>()

    /** The areas in view, small ones on top (a city over its province). A box that crosses the antimeridian touches none of these countries. */
    fun items(south: Double, west: Double, north: Double, east: Double): List<OverviewItem> {
        if (west > east) return emptyList()
        val tall = north - south
        val hits = ArrayList<Drawn>()
        for (l in layers) {
            if (l.north < south || l.south > north || l.east < west || l.west > east) continue
            val resource = if (tall > WIDE_DEG && l.wide != null) l.wide else l.resource
            for (d in drawn.getOrPut(resource) { build(l.iso, resource, l.unit) }) {
                if (d.north < south || d.south > north || d.east < west || d.west > east) continue
                if (d.north - d.south < tall * SPECK && d.east - d.west < tall * SPECK) continue
                hits += d
            }
        }
        return hits.sortedByDescending { it.size }.take(MAX_AREAS).map { it.item }
    }

    /**
     * The classification of the district that is the bundled city [name] itself, so the city's circle and the area under it say the same; null where no overall level exists or the
     * district under the center is only a part of the city (a borough of Mexico City, a ward of Fukuoka).
     */
    fun cityClass(iso: String, name: String, lat: Double, lng: Double): CrimeClassification? {
        val l = layers.firstOrNull { it.iso == iso && iso != "JP" && lat in it.south..it.north && lng in it.west..it.east } ?: return null
        val t = AreaTables.load(l.resource)
        if (t.only != null) return null
        val row = t.rows[EuropeMunicipal.unitAt(t, lat, lng) ?: return null] ?: return null
        if (!AdminNames.sameName(row.name, name)) return null
        return SafetyScorer.areaClassification(t.dataOf(row, "overview", null, l.unit, null) ?: return null, LatLng(lat, lng), iso = iso)
    }

    private fun build(iso: String, resource: String, unit: AreaUnit): List<Drawn> {
        if (resource == DistrictLevels.JAPAN_RESOURCE || resource == DistrictLevels.JAPAN_CRIMES) {
            val t = FineTables.load(resource)
            // A municipality with a row of every kind is drawn from that row alone, as on the page.
            val full = if (resource == DistrictLevels.JAPAN_RESOURCE) FineTables.load(DistrictLevels.JAPAN_CRIMES).units.mapTo(HashSet()) { it.key } else emptySet()
            return t.units.filter { it.key !in full }.mapNotNull { u -> DistrictLevels.japanData(t, u)?.let { area(iso, it, u.rings) } }
        }
        val t = AreaTables.load(resource)
        return t.rows.mapNotNull { (k, row) ->
            val rings = t.rings[k] ?: return@mapNotNull null
            t.dataOf(row, "overview", null, unit, null)?.let { area(iso, it, rings) }
        }
    }

    private fun area(iso: String, d: AreaData, rings: List<DoubleArray>): Drawn? {
        var s = 90.0; var w = 180.0; var n = -90.0; var e = -180.0
        for (r in rings) for (i in r.indices step 2) { s = minOf(s, r[i]); n = maxOf(n, r[i]); w = minOf(w, r[i + 1]); e = maxOf(e, r[i + 1]) }
        val main = rings.maxByOrNull { it.size } ?: return null
        val c = centroid(main)
        val cls = SafetyScorer.areaClassification(d, LatLng(c[0], c[1]), iso = iso) ?: return null
        val by = HashMap<SafetyCategory, CrimeLabel>()
        if (d.only == null) {
            for (f in cls.categories) if (f.included) SafetyClassifier.kind(f.key)?.category?.let { by[it] = f.label }
        } else {
            for ((cat, count) in d.counts) partLevel(d, cat, count)?.let { by[cat] = it }
            if (by.isEmpty()) return null
        }
        return Drawn(OverviewItem(d.areaName, c[0], c[1], 0.0, rings, cls.label, by, d.period, gradeless = d.only != null, district = true), s, w, n, e)
    }

    /** The level of one kind of a one-part table by the page's own rule: its comparison with the country, and none for a handful of cases or an office district with few residents. */
    private fun partLevel(d: AreaData, cat: SafetyCategory, count: Int): CrimeLabel? {
        val residents = d.residents ?: return null
        val ref = d.referencePer1000[cat]?.takeIf { it > 0 } ?: return null
        val ratio = count * 1000.0 / residents / ref
        if (count < cat.minCount || (residents < SafetyPageModels.MIN_RATIO_RESIDENTS && ratio >= SafetyPageModels.MULTIPLIER_RATIO)) return null
        return SafetyPageModels.levelForRatio(ratio)
    }

    /** The area centroid of a ring (its label point); the middle of the first and the opposite vertex for a ring without area. */
    internal fun centroid(r: DoubleArray): DoubleArray {
        val n = r.size / 2
        val k = cos(Math.toRadians(r[0]))
        var a = 0.0; var y = 0.0; var x = 0.0
        for (i in 0 until n) {
            val j = (i + 1) % n
            // Relative to the first vertex, so the sums keep their digits.
            val y0 = r[2 * i] - r[0]; val x0 = (r[2 * i + 1] - r[1]) * k
            val y1 = r[2 * j] - r[0]; val x1 = (r[2 * j + 1] - r[1]) * k
            val f = x0 * y1 - x1 * y0
            a += f; y += (y0 + y1) * f; x += (x0 + x1) * f
        }
        if (kotlin.math.abs(a) < 1e-12) return doubleArrayOf((r[0] + r[2 * (n / 2)]) / 2, (r[1] + r[2 * (n / 2) + 1]) / 2)
        return doubleArrayOf(r[0] + y / (3 * a), r[1] + x / (3 * a) / k)
    }
}
