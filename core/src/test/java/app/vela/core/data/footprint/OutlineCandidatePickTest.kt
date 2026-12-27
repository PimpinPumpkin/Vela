package app.vela.core.data.footprint

import app.vela.core.model.LatLng
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The city outline pick of a check over the whole world: deeper admin level first, region-level picks give way to the next source,
 *  and a sliver or degenerate outline is never drawn. Fixtures sit around Davis. */
class OutlineCandidatePickTest {
    private val at = LatLng(38.5449, -121.7405)
    private val mpu = PlaceFootprint.metersPerUnit(at.lat)

    /** A rectangle around [at], [kmH] tall and [kmW] wide. */
    private fun rect(kmH: Double, kmW: Double): List<LatLng> {
        val dLat = kmH / 2 / 111.0
        val dLng = kmW / 2 / (111.0 * Math.cos(Math.toRadians(at.lat)))
        return listOf(
            LatLng(at.lat - dLat, at.lng - dLng), LatLng(at.lat - dLat, at.lng + dLng),
            LatLng(at.lat + dLat, at.lng + dLng), LatLng(at.lat + dLat, at.lng - dLng), LatLng(at.lat - dLat, at.lng - dLng),
        )
    }

    private fun area(kmH: Double, kmW: Double, level: Int? = null, id: String = "r1", pop: Long? = null, type: String = "city boundary administrative") =
        RemoteArea(rect(kmH, kmW), emptyList(), "Testville", type, id, emptyList(), level, pop)

    private fun resolve(key: String, osm: List<RemoteArea>, wof: List<RemoteArea>?): FootprintOutcome {
        val resolver = PlaceFootprint(FootprintSources(
            tile = { _, _, _ -> ByteArray(0) }, nominatim = { _, _ -> null }, overpass = { _, _ -> null },
            nominatimArea = { _, _, _ -> osm }, overpassArea = { _, _, _ -> null },
            wikidataCity = { _, _ -> wof },
        ))
        resolver.failedCutSeaShare = 2.0
        return runBlocking { resolver.resolve(key, "Testville", "locality", at) }
    }

    private fun wof(kmH: Double, kmW: Double) = listOf(RemoteArea(rect(kmH, kmW), emptyList(), "Testville", "administrative", "wof:1"))

    // --- the shape guard, both sides of each threshold ---

    @Test fun aStripBelowTheCompactnessFloorIsDegenerateAndOneAboveIsNot() {
        val thin = listOf(area(200.0, 1.0)) // 4 pi A / P^2 = 0.0156
        val ok = listOf(area(100.0, 1.0))   // 0.0308
        assertTrue(OutlineGuards.compactness(thin) < OutlineGuards.MIN_COMPACTNESS)
        assertTrue(OutlineGuards.compactness(ok) > OutlineGuards.MIN_COMPACTNESS)
        assertTrue(OutlineGuards.isDegenerate(thin, 200e6))
        assertFalse(OutlineGuards.isDegenerate(ok, 100e6))
    }

    @Test fun aSquareScoresAboutPointSevenEight() {
        assertEquals(0.785, OutlineGuards.compactness(listOf(area(10.0, 10.0))), 0.01)
    }

    @Test fun anOutlineUnderFiftyThousandSquareMetersIsDegenerateAndOneOverIsNot() {
        val sq = listOf(area(0.2, 0.2))
        assertTrue(OutlineGuards.isDegenerate(sq, 0.04e6))
        assertFalse(OutlineGuards.isDegenerate(listOf(area(0.25, 0.25)), 0.0625e6))
    }

    @Test fun aSliverCityIsDrawnAsNoOutline() {
        assertNull(resolve("sliver", listOf(area(200.0, 1.0, level = 8)), null).footprint)
        assertNotNull(resolve("fat", listOf(area(100.0, 1.0, level = 8)), null).footprint)
    }

    // --- the population bound ---

    @Test fun thePopulationBoundIsFiftyTimesTheExpectedArea() {
        val pop = 100_000L // 40 km2 expected
        val limit = 50 * OutlineGuards.expectedM2(pop)
        assertTrue(OutlineGuards.tooBigForPopulation(limit * 1.01, pop))
        assertFalse(OutlineGuards.tooBigForPopulation(limit * 0.99, pop))
        assertFalse(OutlineGuards.tooBigForPopulation(limit * 10, null))
        assertEquals(10e6, OutlineGuards.expectedM2(500), 1.0) // the 10 km2 floor
    }

    // --- the pick order ---

    @Test fun theDeeperAdminLevelWinsForACityAndTheLargerWinsWithoutLevels() {
        val commune = area(40.0, 40.0, level = 7, id = "r7")
        val town = area(5.0, 5.0, level = 8, id = "r8")
        val deep = PlaceFootprint().pickAdminParts(listOf(commune, town), AreaHint.CITY, "Testville", at, mpu)!!
        assertEquals("r8", deep[0].featureId)
        val c2 = area(40.0, 40.0, id = "a"); val t2 = area(5.0, 5.0, id = "b")
        assertEquals("a", PlaceFootprint().pickAdminParts(listOf(c2, t2), AreaHint.CITY, "Testville", at, mpu)!![0].featureId)
    }

    // --- the fall-through from a region-level pick ---

    @Test fun aRegionLevelPickGivesWayToTheLinkedCityPolygon() {
        val region = listOf(area(50.0, 50.0, level = 6, id = "r6")) // 2,500 km2 at level 6
        val out = resolve("a", region, wof(10.0, 10.0))
        assertNotNull(out.reason, out.footprint)
        assertTrue(out.reason, out.footprint!!.m2 / 1e6 in 80.0..120.0)
    }

    @Test fun aRegionLevelPickStaysWhenNothingBetterIsFoundAndNoPopulationContradictsIt() {
        val out = resolve("b", listOf(area(50.0, 50.0, level = 6, id = "r6")), null)
        assertNotNull(out.reason, out.footprint)
        assertTrue(out.footprint!!.m2 / 1e6 > 2000.0)
    }

    @Test fun aRegionLevelPickThePopulationContradictsIsNoOutlineWhenNothingBetterIsFound() {
        val region = listOf(area(50.0, 50.0, level = 6, id = "r6", pop = 20_000)) // 2,500 km2 for 20,000 people
        assertNull(resolve("c", region, null).footprint)
        assertNotNull(resolve("d", region, wof(10.0, 10.0)).footprint)
    }

    @Test fun aSmallCityLevelPickIsKeptWhenTheOtherSourceIsNoBetter() {
        val small = listOf(area(1.5, 1.5, level = 8, id = "r8")) // 2.25 km2, under the city floor
        val out = resolve("e", small, null)
        assertNotNull(out.reason, out.footprint)
        assertTrue(out.footprint!!.m2 / 1e6 < 5.0)
    }

    @Test fun aCoreDistrictFarBelowThePopulationGivesWayToTheLinkedCityPolygon() {
        // 25 km2 for 5 million people (2,000 km2 expected, a thirtieth is 67 km2): the district, not the city
        val core = listOf(area(5.0, 5.0, level = 8, id = "r8", pop = 5_000_000))
        val out = resolve("f", core, wof(10.0, 10.0))
        assertTrue(out.reason, out.footprint!!.m2 / 1e6 in 80.0..120.0)
        // 25 km2 for 500,000 people (200 km2 expected, a thirtieth is 6.7 km2): a plausible city, the other source is not asked
        val ok = listOf(area(5.0, 5.0, level = 8, id = "r8", pop = 500_000))
        assertTrue(resolve("g", ok, wof(10.0, 10.0)).footprint!!.m2 / 1e6 < 30.0)
    }

    @Test fun theSmallBoundIsAThirtiethOfTheExpectedArea() {
        val pop = 3_000_000L // 1,200 km2 expected, 40 km2 the floor
        val floor = OutlineGuards.expectedM2(pop) / 30
        assertTrue(OutlineGuards.tooSmallForPopulation(floor * 0.99, pop))
        assertFalse(OutlineGuards.tooSmallForPopulation(floor * 1.01, pop))
        assertFalse(OutlineGuards.tooSmallForPopulation(1.0, null))
    }
}
