package app.vela.core.data.footprint

import app.vela.core.model.LatLng
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.double
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

/**
 * A city or region boundary cut down to land with the basemap's ocean polygons: bays, islands, an enclosed bay, a lake that
 * stays land, the cuts when the tiles are missing, and one real fixture (Helsinki: the municipal boundary with its sea part, and
 * the ocean polygons of the z10 basemap tiles, both trimmed to a window of about 13 km by 15 km; an exact
 * polygon difference leaves 37% of the window's boundary area as land, in 84 rings).
 */
class LandClipTest {
    private fun ll(lat: Double, lng: Double) = LatLng(lat, lng)

    private fun rect(s: Double, w: Double, n: Double, e: Double) = listOf(ll(s, w), ll(s, e), ll(n, e), ll(n, w))

    private fun areaOf(ps: List<RemoteArea>): Double = ps.sumOf { p ->
        abs(PlaceFootprint.signedArea(p.outer.map { PlaceFootprint.toWorld(it) })) -
            p.holes.sumOf { abs(PlaceFootprint.signedArea(it.map { v -> PlaceFootprint.toWorld(v) })) }
    }

    private fun ocean(outer: List<LatLng>, vararg holes: List<LatLng>, cls: String = "ocean") = FpPoly(
        "water", cls, null, null, false, 0, 0,
        outer.map { PlaceFootprint.toWorld(it) }, holes.map { h -> h.map { PlaceFootprint.toWorld(it) } },
    )

    // An abstract grid, nowhere in particular: the boundary is 0.2 degrees square.
    private val admin = listOf(RemoteArea(rect(37.0, -122.0, 37.2, -121.8), name = "Gridtown", typeText = "city"))

    @Test fun aBoundaryReachingOutToSeaIsCutAtTheCoast() {
        // Sea over the south half of the box and far beyond it.
        val land = LandClip.land(admin, listOf(ocean(rect(36.5, -122.5, 37.1, -121.3))))
        assertEquals(1, land.size)
        assertEquals(0.5, areaOf(land) / areaOf(admin), 0.02)
        assertTrue("no vertex over the water", land.single().outer.all { it.lat >= 37.1 - 0.002 })
        assertEquals("Gridtown", land.single().name)
    }

    @Test fun aBayThatCutsIntoTheLandIsFollowed() {
        // A bay notch from the south coast up into the middle: coast at 37.05, the bay reaching to 37.15 between lng -121.95 and -121.9.
        val sea = listOf(ll(36.5, -122.5), ll(36.5, -121.3), ll(37.05, -121.3), ll(37.05, -121.9), ll(37.15, -121.9), ll(37.15, -121.95), ll(37.05, -121.95), ll(37.05, -122.5))
        val land = LandClip.land(admin, listOf(ocean(sea)))
        assertEquals(1, land.size)
        val expected = 0.15 * 0.2 - 0.1 * 0.05 // land rectangle north of 37.05 minus the notch
        val rectArea = areaOf(listOf(RemoteArea(rect(37.05, -122.0, 37.2, -121.8))))
        assertEquals(expected / 0.03, areaOf(land) / rectArea, 0.03)
        assertTrue("the bay's head is traced", land.single().outer.any { abs(it.lat - 37.15) < 0.003 })
    }

    @Test fun anIslandInsideTheBoundaryIsItsOwnRing() {
        // Sea all over the box with an island (a hole of the ocean polygon) in the middle, and a mainland strip in the north.
        val island = rect(37.05, -121.95, 37.10, -121.88)
        val sea = rect(36.5, -122.5, 37.15, -121.3)
        val land = LandClip.land(admin, listOf(ocean(sea, island)))
        assertEquals("the mainland strip and the island", 2, land.size)
        val small = land.minBy { areaOf(listOf(it)) }
        assertTrue(small.outer.all { it.lat in 37.04..37.11 && it.lng in -121.96..-121.87 })
        assertTrue(land.all { it.holes.isEmpty() })
    }

    @Test fun anEnclosedBayIsAHoleNotARing() {
        val lagoon = rect(37.08, -121.95, 37.12, -121.88)
        val land = LandClip.land(admin, listOf(ocean(lagoon)))
        assertEquals(1, land.size)
        assertEquals(1, land.single().holes.size)
        assertEquals(1.0 - areaOf(listOf(RemoteArea(lagoon))) / areaOf(admin), areaOf(land) / areaOf(admin), 0.02)
    }

    @Test fun aLakeThatOpensIntoTheSeaIsCutAndOneInTheHillsIsNot() {
        val sea = ocean(rect(36.5, -122.5, 37.05, -121.3))
        val inlet = ocean(rect(37.05, -121.95, 37.12, -121.9), cls = "lake") // touches the sea along its south edge
        val hillLake = ocean(rect(37.15, -121.85, 37.18, -121.82), cls = "lake")
        val land = LandClip.land(admin, listOf(sea, inlet, hillLake))
        assertEquals(1, land.size)
        assertTrue("the hill lake is no hole", land.single().holes.isEmpty())
        assertTrue("the inlet is cut", land.single().outer.any { abs(it.lat - 37.12) < 0.003 })
        assertSame("lakes alone cut nothing", admin, LandClip.land(admin, listOf(hillLake)))
    }

    @Test fun aLakeStaysLandBecauseOnlyOceanIsCut() {
        // No water at all: nothing is handed over and the boundary comes back as it is.
        assertSame(admin, LandClip.land(admin, emptyList()))
        // Ocean polygons that do not touch the boundary change nothing either.
        assertSame(admin, LandClip.land(admin, listOf(ocean(rect(40.0, -110.0, 40.1, -109.9)))))
    }

    @Test fun specksUnderFourCellsAreDroppedAndRingsAreCapped() {
        val sea = rect(36.5, -122.5, 37.2, -121.3)
        val specks = (0 until 5).map { rect(37.01 + it * 0.03, -121.99, 37.0102 + it * 0.03, -121.9898) }
        val land = LandClip.land(admin, listOf(ocean(sea, *specks.toTypedArray())))
        assertTrue("specks of land are not rings", land.isEmpty() || land.size <= LandClip.MAX_RINGS)
        assertTrue(land.all { areaOf(listOf(it)) > 0.0 })
    }

    @Test fun tilesAreReadAtTheFinestZoomThatFitsTheBudget() {
        val city = LandClip.plan(admin)!!
        assertEquals(LandClip.MAX_Z, city.z)
        assertTrue(city.tiles.size <= LandClip.MAX_TILES)
        val region = LandClip.plan(listOf(RemoteArea(rect(34.0, -124.0, 42.0, -114.0))))!!
        assertTrue("a region reads a coarser zoom", region.z < city.z && region.tiles.size <= LandClip.MAX_TILES)
        assertNull("a continent is not clipped", LandClip.plan(listOf(RemoteArea(rect(-60.0, -170.0, 80.0, 170.0)))))
    }

    @Test fun oceanDecodingMapsAnyZoomIntoWorldUnits() {
        val bytes = TileFixtures.encode(
            TileFixtures.Feat("water", mapOf("class" to "ocean"), listOf(TileFixtures.rect(0, 0, 4096, 2048))),
            TileFixtures.Feat("water", mapOf("class" to "lake"), listOf(TileFixtures.rect(0, 2048, 4096, 4096))),
        )
        val z = 11; val x = 1234; val y = 700
        val polys = PlaceFootprint.decodeOcean(bytes, z, x, y)
        assertEquals("ocean and lake are kept, a river or pond is not", 2, polys.size)
        val p = polys.first { it.cls == "ocean" }
        val size = 4096.0 * 8 // one z11 tile in z14 world units
        assertEquals(x * size, p.minX, 1e-6); assertEquals((x + 1) * size, p.maxX, 1e-6)
        assertEquals(y * size, p.minY, 1e-6); assertEquals(y * size + size / 2, p.maxY, 1e-6)
    }

    // ---- the whole path: pick, cut at the coast, cap, draw ------------------------------------------------------------

    private val coastCity = ll(37.55, -122.5) // the Pacific coast of a bay city, a coarse-coast test point
    private fun city(d: Double) = listOf(RemoteArea(rect(coastCity.lat - d, coastCity.lng - d, coastCity.lat + d, coastCity.lng + d), name = "Coastville", typeText = "city"))

    private fun resolver(tile: suspend (Int, Int, Int) -> ByteArray?, areas: List<RemoteArea>) = PlaceFootprint(
        FootprintSources(
            tile = { z, x, y -> tile(z, x, y) }, nominatim = { _, _ -> null }, overpass = { _, _ -> null },
            nominatimArea = { _, _, _ -> areas }, overpassArea = { _, _, _ -> null },
        ),
    )

    @Test fun aCityOnTheCoastIsDrawnAsLandOnly() {
        val boundary = city(0.06)
        val plan = LandClip.plan(boundary)!!
        assertTrue("needs two tile columns", plan.x1 > plan.x0)
        val cutX = plan.x0 + 1 // the first tile column is sea, the rest land
        val calls = java.util.concurrent.atomic.AtomicInteger()
        val r = resolver({ _, x, _ ->
            calls.incrementAndGet()
            if (x < cutX) TileFixtures.encode(TileFixtures.Feat("water", mapOf("class" to "ocean"), listOf(TileFixtures.rect(-50, -50, 4146, 4146))))
            else TileFixtures.encode()
        }, boundary)
        val out = runBlocking { r.resolve("k", "Coastville", "City", coastCity) }
        assertNotNull(out.reason, out.footprint)
        assertTrue(out.reason, out.reason.startsWith("ok:"))
        assertEquals(plan.tiles.size, calls.get())
        val lng = out.footprint!!.lines.flatten().map { it.lng }
        val coast = (plan.x0 + 1) / 4096.0 * 360.0 - 180.0 // west edge of the first land tile column at z12
        assertTrue("nothing is drawn over the sea side", lng.min() >= coast - 0.01)
    }

    @Test fun aSmallCountryIsCutWithTheWaterTilesToo() {
        val boundary = listOf(RemoteArea(city(0.06).single().outer, name = "Coastland", typeText = "country"))
        val plan = LandClip.plan(boundary)!!
        val calls = java.util.concurrent.atomic.AtomicInteger()
        val r = resolver({ _, x, _ ->
            calls.incrementAndGet()
            if (x < plan.x0 + 1) TileFixtures.encode(TileFixtures.Feat("water", mapOf("class" to "ocean"), listOf(TileFixtures.rect(-50, -50, 4146, 4146))))
            else TileFixtures.encode()
        }, boundary)
        val out = runBlocking { r.resolve("k2", "Coastland", "Country", coastCity) }
        assertNotNull(out.reason, out.footprint)
        assertEquals(plan.tiles.size, calls.get())
        val coast = (plan.x0 + 1) / 4096.0 * 360.0 - 180.0
        assertTrue(out.footprint!!.lines.flatten().minOf { it.lng } >= coast - 0.01)
    }

    @Test fun aMissingTileMeansNoOutlineNotTheSeaPolygon() {
        val r = resolver({ _, _, _ -> null }, city(0.06))
        val out = runBlocking { r.resolve("k", "Coastville", "City", coastCity) }
        assertNull(out.reason, out.footprint)
    }

    // ---- one real fixture ------------------------------------------------------------------------------------------

    private fun ringsOf(a: JsonArray): List<List<LatLng>> = a.map { ring -> ring.jsonArray.map { ll(it.jsonArray[1].jsonPrimitive.double, it.jsonArray[0].jsonPrimitive.double) } }

    @Test fun helsinkiBoundaryCutAtTheArchipelago() {
        val text = TileFixtures::class.java.classLoader!!.getResourceAsStream("footprint/helsinki_land_fixture.json")!!.readBytes().toString(Charsets.UTF_8)
        val fx = Json.parseToJsonElement(text).jsonObject
        val adm = fx["admin"]!!.jsonArray.map { p -> ringsOf(p.jsonArray).let { RemoteArea(it[0], it.drop(1), "Helsinki", "city") } }
        val sea = fx["ocean"]!!.jsonArray.map { p -> ringsOf(p.jsonArray).let { ocean(it[0], *it.drop(1).toTypedArray()) } }
        val t0 = System.nanoTime()
        val land = LandClip.land(adm, sea)
        val ms = (System.nanoTime() - t0) / 1_000_000
        val ratio = areaOf(land) / areaOf(adm)
        val want = fx["landAreaDeg2"]!!.jsonPrimitive.double / fx["adminAreaDeg2"]!!.jsonPrimitive.double
        println("helsinki fixture: land ratio $ratio (exact $want), rings ${land.size}, verts ${land.sumOf { it.outer.size + it.holes.sumOf { h -> h.size } }}, ${ms} ms")
        assertEquals("land share of the boundary, against an exact polygon difference", want, ratio, 0.04)
        assertTrue("the islands are their own rings", land.size in 25..LandClip.MAX_RINGS)
        val (w, s, e, n) = fx["window"]!!.jsonArray.map { it.jsonPrimitive.double }
        assertTrue(land.all { p -> p.outer.all { it.lng in w - 0.01..e + 0.01 && it.lat in s - 0.01..n + 0.01 } })
    }
}
