package app.vela.core.data.footprint

import app.vela.core.model.LatLng
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.double
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * Land-only country outlines (`land_outlines.json`, Natural Earth 1:50m admin 0, simplified to about 2 km). A country
 * relation from OSM includes territorial waters, so its dotted outline floats far offshore (Iceland).
 * [prefer] swaps in the land outline when the OSM one is clearly bigger than the land; an
 * inland country (South Sudan) is about the same size, so it keeps the OSM border.
 */
internal object LandOutlines {
    private const val RESOURCE = "/app/vela/core/data/land_outlines.json"

    /** The OSM outline must be this much bigger than the land before the land replaces it. */
    internal const val SEA_RATIO = 1.12

    private val PARTIAL_RECORD = setOf("western sahara", "sahrawi arab democratic republic", "w sahara")
    private val PARENT_RECORD = mapOf("svalbard" to "norway", "svalbard and jan mayen" to "norway", "jan mayen" to "norway")

    internal class Land(val names: Set<String>, val parts: List<RemoteArea>)

    internal var reader: () -> String? = {
        try { LandOutlines::class.java.getResourceAsStream(RESOURCE)?.use { it.readBytes().toString(Charsets.UTF_8) } } catch (e: Exception) { null }
    }

    private val lands: List<Land> by lazy { parse(reader() ?: "") }

    /** Every name of the country called [name] in the land file, and all its land parts. */
    internal fun landOf(name: String, land: List<Land> = lands): Land? {
        val want = PlaceFootprint.normName(name)
        return if (want.isEmpty()) null else land.firstOrNull { l -> want in l.names }
    }

    /** The largest land part (by area) of the country called [name], or null when the file does not hold it. */
    internal fun mainPart(name: String, land: List<Land> = lands): RemoteArea? {
        val want = PlaceFootprint.normName(name)
        if (want.isEmpty()) return null
        val hit = land.firstOrNull { l -> want in l.names } ?: return null
        return hit.parts.maxByOrNull { areaOf(listOf(it)) }
    }

    /** Whether the bundled land data was read at all; [seaShare] and [nearCoast] know nothing without it. */
    val loaded: Boolean get() = lands.isNotEmpty()

    internal fun parse(body: String): List<Land> {
        val root = try { Json.parseToJsonElement(body) as? JsonObject } catch (e: Exception) { null } ?: return emptyList()
        val out = ArrayList<Land>()
        (root["land"] as? JsonObject)?.forEach { (iso, v) ->
            val o = v as? JsonObject ?: return@forEach
            fun ring(a: JsonArray): List<LatLng> {
                val n = a.map { it.jsonPrimitive.double }
                return (0 until n.size / 2).map { LatLng(n[it * 2], n[it * 2 + 1]) }
            }
            val parts = o["r"]?.jsonArray?.mapNotNull { g ->
                val rings = g.jsonArray
                val outer = ring(rings[0].jsonArray).takeIf { it.size >= 3 } ?: return@mapNotNull null
                RemoteArea(outer, rings.drop(1).map { ring(it.jsonArray) }.filter { it.size >= 3 }, featureId = "land:$iso")
            }.orEmpty()
            val names = o["n"]?.jsonArray?.map { PlaceFootprint.normName(it.jsonPrimitive.content) }.orEmpty().toSet()
            if (parts.isNotEmpty() && names.isNotEmpty()) out += Land(names, parts)
        }
        return out
    }

    private fun areaOf(ps: List<RemoteArea>): Double = ps.sumOf { p ->
        kotlin.math.abs(PlaceFootprint.signedArea(p.outer.map { PlaceFootprint.toWorld(it) })) -
            p.holes.sumOf { h -> kotlin.math.abs(PlaceFootprint.signedArea(h.map { PlaceFootprint.toWorld(it) })) }
    }

    private fun box(ps: List<RemoteArea>): DoubleArray {
        var s = 90.0; var w = 180.0; var n = -90.0; var e = -180.0
        for (p in ps) for (q in p.outer) { s = minOf(s, q.lat); n = maxOf(n, q.lat); w = minOf(w, q.lng); e = maxOf(e, q.lng) }
        return doubleArrayOf(s, w, n, e)
    }

    /** Whether the boundary [parts] come within [km] of a coast: any vertex (at most 400 sampled) near a ring vertex of the bundled
     *  land data, or no bundled land at all around the box (islands the 1:50m data lacks). False means inland. */
    fun nearCoast(parts: List<RemoteArea>, km: Double, land: List<Land> = lands): Boolean {
        val b = box(parts)
        val pad = km / 111.0
        val near = land.flatMap { it.parts }.filter { p ->
            val q = box(listOf(p))
            q[2] >= b[0] - pad && q[0] <= b[2] + pad && q[3] >= b[1] - pad && q[1] <= b[3] + pad
        }
        if (near.isEmpty()) return true
        val all = parts.flatMap { it.outer }
        val sample = if (all.size <= 400) all else List(400) { all[it * all.size / 400] }
        for (p in near) for (r in listOf(p.outer) + p.holes) for (c in r) for (v in sample) {
            val dy = (v.lat - c.lat) * 111.0
            val dx = (v.lng - c.lng) * 111.0 * kotlin.math.cos(Math.toRadians(c.lat))
            if (dx * dx + dy * dy <= km * km) return true
        }
        return false
    }

    /** The share (0..1) of the boundary's own area that lies outside every bundled land polygon, sampled on a grid of
     *  [n] by [n] points over its box: a boundary that reaches over open sea (Helsinki: about 70%) is high, one that keeps to
     *  land is near 0. The 1:50m land is coarse, so a coast city reads a few percent from the data alone. 0 when fewer than
     *  20 sample points fall inside the boundary or no land is bundled. */
    fun seaShare(parts: List<RemoteArea>, n: Int = 32, land: List<Land> = lands): Double {
        if (land.isEmpty() || parts.isEmpty()) return 0.0
        val b = box(parts)
        val rings = parts.map { p -> p.outer.map { PlaceFootprint.toWorld(it) } to p.holes.map { h -> h.map { PlaceFootprint.toWorld(it) } } }
        val landRings = land.flatMap { it.parts }.filter { p ->
            val q = box(listOf(p))
            q[2] >= b[0] && q[0] <= b[2] && q[3] >= b[1] && q[1] <= b[3]
        }.map { p -> p.outer.map { PlaceFootprint.toWorld(it) } }
        var inside = 0; var sea = 0
        for (i in 0 until n) for (j in 0 until n) {
            val at = LatLng(b[0] + (b[2] - b[0]) * (i + 0.5) / n, b[1] + (b[3] - b[1]) * (j + 0.5) / n)
            val w = PlaceFootprint.toWorld(at)
            if (rings.none { (o, hs) -> PlaceFootprint.ringContains(o, w) && hs.none { PlaceFootprint.ringContains(it, w) } }) continue
            inside++
            if (landRings.none { PlaceFootprint.ringContains(it, w) }) sea++
        }
        return if (inside < 20) 0.0 else sea.toDouble() / inside
    }

    /** The land parts of the country called [name] (or one of [aliases]), limited to the parts that touch the box of the
     *  OSM [osm] outline (a country's far overseas territories are not in that relation), when the OSM outline is
     *  [SEA_RATIO] times the land or more; otherwise [osm] itself. */
    fun prefer(osm: List<RemoteArea>, name: String, aliases: List<String>, land: List<Land> = lands): List<RemoteArea> {
        if (osm.isEmpty()) return osm
        val want = (listOf(name) + aliases).map { PlaceFootprint.normName(it) }.filter { it.isNotEmpty() }.toSet()
        // A dependency Natural Earth does not list on its own (Svalbard is part of the Norway record): the parent's parts that touch the box.
        // Natural Earth leaves the Moroccan-held part of Western Sahara to Morocco (90,736 of 266,000 km2): the OSM boundary stays.
        if (want.any { it in PARTIAL_RECORD }) return osm
        val hit = land.firstOrNull { l -> l.names.any { it in want } }
            ?: PARENT_RECORD[want.firstOrNull { it in PARENT_RECORD }]?.let { parent -> land.firstOrNull { l -> parent in l.names } }
            ?: return osm
        val b = box(osm)
        val near = hit.parts.filter { p ->
            val q = box(listOf(p))
            q[2] >= b[0] && q[0] <= b[2] && q[3] >= b[1] && q[1] <= b[3]
        }
        if (near.isEmpty()) return osm
        return if (areaOf(osm) >= SEA_RATIO * areaOf(near)) near else osm
    }
}
