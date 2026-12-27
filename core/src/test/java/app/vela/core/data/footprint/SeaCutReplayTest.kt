package app.vela.core.data.footprint

import app.vela.core.model.LatLng
import kotlinx.coroutines.runBlocking
import kotlin.math.abs
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.ConcurrentHashMap

/**
 * The sea cut on real replies: for four places the Nominatim reply the app asks for, the reverse reply and the z/x/y basemap
 * tiles the cut reads were recorded once from the public hosts (`src/test/resources/footprint_sea/<id>/`: `area.json`, `rev.json`, and
 * `<z>_<x>_<y>.pbf` reduced to the `water` layer, gzip). The whole outline path (PlaceFootprint.resolve) is replayed on them. Helsinki,
 * Stockholm and Vancouver have an administrative boundary that reaches over the sea around islands; Malta is the control that always cut.
 * The test prints the numbers and the outlines (`SEACUT_*` lines) that the picture script reads.
 */
class SeaCutReplayTest {
    private val NL: Char = 10.toChar()
    private fun res(p: String): ByteArray? = SeaCutReplayTest::class.java.classLoader!!.getResourceAsStream(p)?.readBytes()

    private class Replay(val out: FootprintOutcome, val log: String, val before: List<RemoteArea>, val tiles: Map<String, ByteArray>)

    private fun replay(id: String, name: String, at: LatLng, category: String?, placeType: String?): Replay {
        val logs = StringBuilder()
        val tiles = ConcurrentHashMap<String, ByteArray>()
        val before = ArrayList<RemoteArea>()
        val old = FootprintRemote.log
        FootprintRemote.log = { logs.append(it).append('\n') }
        try {
            val area = res("footprint_sea/$id/area.json")?.toString(Charsets.UTF_8)
            val rev = res("footprint_sea/$id/rev.json")?.toString(Charsets.UTF_8)
            val r = PlaceFootprint(FootprintSources(
                tile = { z, x, y ->
                    val b = res("footprint_sea/$id/${z}_${x}_$y.pbf")
                    if (b == null) println("SEACUT_NEED $id $z $x $y") else tiles["$z/$x/$y"] = b
                    b
                },
                nominatim = { _, _ -> null }, overpass = { _, _ -> null },
                nominatimArea = { _, _, _ -> area?.let { FootprintRemote.parseNominatimAreas(it) }?.also { before += it } },
                overpassArea = { _, _, _ -> null },
                nominatimReverse = { _, _ -> rev?.let { FootprintRemote.parseNominatimReverse(it) } },
            ))
            val out = runBlocking { r.resolve("sea:$id", name, category, placeType, at) }
            return Replay(out, logs.toString(), before, tiles)
        } finally { FootprintRemote.log = old }
    }

    /** Share of the area inside [rings] (even-odd over all rings, so a hole is out) that lies on the basemap's ocean polygons, on a 240 x 240 grid. */
    private fun oceanShare(rings: List<List<LatLng>>, tiles: Map<String, ByteArray>): Double {
        val ocean = tiles.flatMap { (k, b) ->
            val (z, x, y) = k.split('/').map { it.toInt() }
            PlaceFootprint.decodeOcean(b, z, x, y).filter { it.cls == "ocean" }
        }
        val w = rings.map { r -> r.map { PlaceFootprint.toWorld(it) } }
        val x0 = w.minOf { r -> r.minOf { it.x } }; val x1 = w.maxOf { r -> r.maxOf { it.x } }
        val y0 = w.minOf { r -> r.minOf { it.y } }; val y1 = w.maxOf { r -> r.maxOf { it.y } }
        var inside = 0; var sea = 0
        val n = 240
        for (i in 0 until n) for (j in 0 until n) {
            val p = Pt(x0 + (x1 - x0) * (i + 0.5) / n, y0 + (y1 - y0) * (j + 0.5) / n)
            if (w.count { PlaceFootprint.ringContains(it, p) } % 2 == 0) continue
            inside++
            if (ocean.any { it.contains(p) }) sea++
        }
        return if (inside == 0) 0.0 else sea.toDouble() / inside
    }

    private fun dump(id: String, r: Replay): Pair<Double, Double> {
        val fp = r.out.footprint
        println("SEACUT_LOG $id ${r.log.replace('\n', '|')}")
        println("SEACUT_OUT $id reason=${r.out.reason}")
        if (fp == null) return 0.0 to 0.0
        val rings = fp.lines
        val beforeRings = r.before.flatMap { listOf(it.outer) + it.holes }
        val mpu = PlaceFootprint.metersPerUnit(rings.first().first().lat)
        val beforeKm2 = r.before.sumOf { p -> abs(PlaceFootprint.signedArea(p.outer.map { PlaceFootprint.toWorld(it) })) - p.holes.sumOf { h -> abs(PlaceFootprint.signedArea(h.map { PlaceFootprint.toWorld(it) })) } } * mpu * mpu / 1e6
        println("SEACUT_BEFORE_NUM $id beforeKm2=$beforeKm2 oceanShareBefore=${oceanShare(beforeRings, r.tiles)}")
        println("SEACUT_BEFORE $id " + beforeRings.joinToString(",", "[", "]") { ring -> ring.joinToString(",", "[", "]") { "[${"%.5f".format(it.lng)},${"%.5f".format(it.lat)}]" } })
        val share = oceanShare(rings, r.tiles)
        val afterKm2 = fp.m2 / 1e6
        println("SEACUT_NUM $id afterKm2=$afterKm2 oceanShareAfter=$share rings=${rings.size} verts=${rings.sumOf { it.size }}")
        println("SEACUT_AFTER $id " + rings.joinToString(",", "[", "]") { ring -> ring.joinToString(",", "[", "]") { "[${"%.5f".format(it.lng)},${"%.5f".format(it.lat)}]" } })
        return afterKm2 to share
    }

    private class Case(val id: String, val name: String, val at: LatLng, val category: String?, val placeType: String?, val landKm2: Double)
    private val helsinki = Case("hel", "Helsinki", LatLng(60.1699, 24.9384), null, "locality", 214.0)
    private val stockholm = Case("sto", "Stockholm", LatLng(59.3293, 18.0686), null, "locality", 187.0)
    private val vancouver = Case("van", "Vancouver", LatLng(49.2827, -123.1207), null, "locality", 115.0)
    private val malta = Case("mlt", "Malta", LatLng(35.8997, 14.5146), "Country", null, 316.0)

    /** The place's land area (published, km2) is the yardstick: the cut outline keeps it within [tol], and no more than 2% of it lies on ocean polygons. */
    private fun check(c: Case, tol: Double): Replay {
        val r = replay(c.id, c.name, c.at, c.category, c.placeType)
        val (km2, share) = dump(c.id, r)
        assertNotNull(r.out.reason, r.out.footprint)
        assertTrue("${c.id} area $km2 km2 against land ${c.landKm2}", km2 in c.landKm2 * (1 - tol)..c.landKm2 * (1 + tol))
        assertTrue("${c.id} ocean share after the cut $share", share < 0.02)
        return r
    }

    @Test fun helsinki() { check(helsinki, 0.15) }
    @Test fun stockholm() { check(stockholm, 0.15) }
    @Test fun vancouver() { check(vancouver, 0.15) }
    @Test fun malta() { check(malta, 0.15) }

    private fun oceanOf(tiles: Map<String, ByteArray>): List<FpPoly> = tiles.flatMap { (k, b) ->
        val (z, x, y) = k.split('/').map { it.toInt() }
        PlaceFootprint.decodeOcean(b, z, x, y)
    }

    /** The uncut boundaries lie on the sea by the tiles' own polygons (Helsinki 70%, Malta's territorial sea 93%); a cut outline does not. */
    @Test fun theOverlapReadsTheSeaWithoutBundledLand() {
        val r = replay("hel", "Helsinki", helsinki.at, null, "locality")
        val water = oceanOf(r.tiles)
        val before = LandClip.oceanOverlap(r.before, water)
        assertTrue("Helsinki boundary on ocean polygons: $before", before in 0.6..0.8)
        val after = LandClip.oceanOverlap(r.out.footprint!!.lines.map { RemoteArea(it) }, water)
        assertTrue("cut outline on ocean polygons: $after", after < 0.02)
        val inland = replay("sto", "Stockholm", stockholm.at, null, "locality")
        assertTrue("Stockholm municipality is 3% water by the tiles: ${LandClip.oceanOverlap(inland.before, oceanOf(inland.tiles))}",
            LandClip.oceanOverlap(inland.before, oceanOf(inland.tiles)) < PlaceFootprint.LAND_FAILED_CUT_OVERLAP)
    }

    private fun resolveWith(c: Case, cutter: (List<RemoteArea>, List<FpPoly>, Int) -> List<RemoteArea>, log: StringBuilder): FootprintOutcome {
        val area = res("footprint_sea/${c.id}/area.json")!!.toString(Charsets.UTF_8)
        val old = FootprintRemote.log
        FootprintRemote.log = { log.append(it).append(NL) }
        try {
            val r = PlaceFootprint(FootprintSources(
                tile = { z, x, y -> res("footprint_sea/${c.id}/${z}_${x}_$y.pbf") },
                nominatim = { _, _ -> null }, overpass = { _, _ -> null },
                nominatimArea = { _, _, _ -> FootprintRemote.parseNominatimAreas(area) }, overpassArea = { _, _, _ -> null },
            ))
            r.failedCutSeaShare = 2.0 // the bundled land reads nothing (as on the phone, where seaShare was 0): only the tiles can tell
            r.landCut = cutter
            return runBlocking { r.resolve("sea:${c.id}", c.name, c.category, c.placeType, c.at) }
        } finally { FootprintRemote.log = old }
    }

    /** The phone's failure: ocean polygons found, raster cut leaves the boundary as it was, bundled land says 0%. The tiles' own overlap fails the cut and the retry cuts. */
    @Test fun aCutThatFoundNoOverlapIsRetriedWhenTheBundledLandSaysNothing() {
        val log = StringBuilder()
        var calls = 0
        val out = resolveWith(helsinki, { admin, water, grid -> if (calls++ == 0) admin else LandClip.land(admin, water, grid) }, log)
        println("SEACUT_RETRY ${out.reason} | ${log.toString().replace(NL, '|')}")
        assertNotNull(out.reason, out.footprint)
        assertTrue("land only: ${out.footprint!!.m2}", out.footprint!!.m2 / 1e6 in 182.0..246.0)
        assertTrue(log.toString(), "reading the tiles again" in log.toString())
        assertTrue(log.toString(), "overlap=0%" !in log.toString() && "overlap=" in log.toString())
    }

    @Test fun twoCutsThatFindNoOverlapGiveNoOutlineNeverTheSeaBoundary() {
        val log = StringBuilder()
        val out = resolveWith(helsinki, { admin, _, _ -> admin }, log)
        assertTrue(out.reason, out.footprint == null)
    }
}
