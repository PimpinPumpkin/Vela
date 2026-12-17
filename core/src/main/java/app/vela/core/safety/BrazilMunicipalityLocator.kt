package app.vela.core.safety

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject

/**
 * Brazil: the municipality of a place. The table bundles only the 27 state outlines (keyed by IBGE state code); the municipality
 * outlines of the place's state come from IBGE's keyless boundary service (`servicodados.ibge.gov.br/api/v3/malhas/estados/<uf>`,
 * minimal quality, 0.2 to 0.5 MB) the first time a place in that state is opened, parsed once and kept for [CACHE_MS] (a 24 hour
 * session cache, never one request per pan). A place in no municipality outline (the sea, a border strip) is no data.
 */
class BrazilMunicipalityLocator(private val clock: () -> Long = System::currentTimeMillis) : AreaLocator {
    private class Mesh(val atMs: Long, val cells: List<Cell>)
    private class Cell(val code: String, val south: Double, val west: Double, val north: Double, val east: Double, val rings: List<DoubleArray>)

    private val meshes = HashMap<String, Mesh>()

    override suspend fun locate(fetcher: SafetyFetcher, table: AreaTable, lat: Double, lng: Double): AreaKey? {
        val uf = table.keyAt(lat, lng) ?: return null
        val cells = synchronized(meshes) { meshes[uf] }?.takeIf { clock() - it.atMs in 0 until CACHE_MS }?.cells ?: run {
            val body = fetcher.get(meshUrl(uf)) ?: return null
            val parsed = parseMesh(body) ?: return null
            synchronized(meshes) { meshes[uf] = Mesh(clock(), parsed) }
            parsed
        }
        return cells.firstOrNull { c -> lat in c.south..c.north && lng in c.west..c.east && c.rings.any { SafetyCities.inRing(it, lat, lng) } }
            ?.let { AreaKey(it.code) }
    }

    companion object {
        const val CACHE_MS = 24L * 3_600_000

        fun meshUrl(uf: String) =
            "https://servicodados.ibge.gov.br/api/v3/malhas/estados/$uf?formato=application/vnd.geo+json&intrarregiao=municipio&qualidade=minima"

        private fun parseMesh(body: String): List<Cell>? {
            val feats = parseObject(body)?.get("features") as? JsonArray ?: return null
            val out = ArrayList<Cell>()
            for (f in feats) {
                val o = f as? JsonObject ?: continue
                val code = (o["properties"] as? JsonObject)?.s("codarea") ?: continue
                val g = o["geometry"] as? JsonObject ?: continue
                val coords = g["coordinates"] as? JsonArray ?: continue
                // Polygon = [ring...], MultiPolygon = [[ring...]...]: only the outer ring of each polygon is kept.
                val polys: List<JsonArray> = if (g.s("type") == "MultiPolygon") coords.mapNotNull { it as? JsonArray } else listOf(coords)
                val rings = polys.mapNotNull { p ->
                    val ring = p.firstOrNull() as? JsonArray ?: return@mapNotNull null
                    val flat = DoubleArray(ring.size * 2)
                    var n = 0
                    for (pt in ring) {
                        val a = pt as? JsonArray ?: continue
                        val la = a.getOrNull(1).dbl()
                        val lo = a.getOrNull(0).dbl()
                        if (la == null || lo == null) continue
                        flat[n++] = la
                        flat[n++] = lo
                    }
                    if (n >= 6) flat.copyOf(n) else null
                }
                if (rings.isEmpty()) continue
                var s = 90.0; var w = 180.0; var nn = -90.0; var e = -180.0
                for (r in rings) for (i in r.indices step 2) {
                    s = minOf(s, r[i]); nn = maxOf(nn, r[i]); w = minOf(w, r[i + 1]); e = maxOf(e, r[i + 1])
                }
                out += Cell(code, s, w, nn, e, rings)
            }
            return out.takeIf { it.isNotEmpty() }
        }
    }
}
