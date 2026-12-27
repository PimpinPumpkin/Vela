package app.vela.core.data.footprint

import app.vela.core.model.LatLng
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LandOutlinesTest {
    private fun box(s: Double, w: Double, n: Double, e: Double, name: String) =
        RemoteArea(listOf(LatLng(s, w), LatLng(s, e), LatLng(n, e), LatLng(n, w)), name = name, typeText = "country")

    private fun area(ps: List<RemoteArea>) = ps.sumOf { p ->
        kotlin.math.abs(PlaceFootprint.signedArea(p.outer.map { PlaceFootprint.toWorld(it) }))
    }

    private fun landOf(iso: String): List<RemoteArea> =
        LandOutlines.parse(LandOutlines.reader().orEmpty()).first { it.parts.first().featureId == "land:$iso" }.parts

    @Test fun icelandWithSeaAroundItBecomesTheLand() {
        val osm = listOf(box(60.0, -30.0, 70.0, -8.0, "Iceland"))
        val got = LandOutlines.prefer(osm, "Iceland", emptyList())
        assertTrue(got !== osm)
        assertTrue("land is much smaller than the sea box", area(got) < area(osm) / 3)
        assertTrue(got.sumOf { it.outer.size } in 20..400)
    }

    @Test fun japanKeepsItsFourMainIslandsAndDropsSpecks() {
        val osm = listOf(box(20.0, 122.0, 46.0, 154.0, "Japan"))
        val land = LandOutlines.prefer(osm, "Japan", listOf("Nihon"))
        assertTrue(land !== osm)
        val kept = PlaceFootprint().dropTinyParts(land)
        assertTrue("the main islands stay", kept.size >= 4)
        assertTrue("specks go", kept.size < land.size || land.size < 40)
    }

    @Test fun anInlandCountryKeepsTheOsmBorder() {
        val ss = landOf("SS")
        val osm = listOf(RemoteArea(ss.first().outer, name = "South Sudan", typeText = "country"))
        assertTrue(LandOutlines.prefer(osm, "South Sudan", emptyList()) === osm)
    }

    @Test fun anUnknownNameOrNoBundledCountryKeepsTheOsmOutline() {
        val osm = listOf(box(0.0, 0.0, 10.0, 10.0, "Atlantis"))
        assertTrue(LandOutlines.prefer(osm, "Atlantis", emptyList()) === osm)
    }

    @Test fun aLandPartFarFromTheOsmBoxIsLeftOut() {
        // France: the NE country holds French Guiana too; an OSM box around the mainland must not pull it in.
        val osm = listOf(box(40.0, -6.0, 52.0, 10.0, "France"))
        val got = LandOutlines.prefer(osm, "France", emptyList())
        for (p in got) assertTrue(p.outer.all { it.lat > 30.0 && it.lng > -10.0 && it.lng < 20.0 })
    }

    @Test fun aNameInAnotherLanguageMatchesThroughAliases() {
        val osm = listOf(box(60.0, -30.0, 70.0, -8.0, "Island"))
        assertTrue(LandOutlines.prefer(osm, "Island", listOf("Iceland")) !== osm)
    }

    @Test fun landReplacesOnlyWhenTheSeaIsReallyIn() {
        val land = LandOutlines.parse(LandOutlines.reader().orEmpty())
        val tight = landOf("IS")
        val osm = tight.map { RemoteArea(it.outer, name = "Iceland", typeText = "country") }
        assertEquals(osm, LandOutlines.prefer(osm, "Iceland", emptyList(), land))
    }
}
