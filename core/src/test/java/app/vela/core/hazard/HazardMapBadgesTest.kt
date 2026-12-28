package app.vela.core.hazard

import app.vela.core.model.LatLng
import app.vela.core.model.distanceTo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.cos
import kotlin.math.ln

class HazardMapBadgesTest {

    private val davis = LatLng(38.54, -121.74)

    private fun alert(
        id: String,
        title: String = "Coastal Flooding Warning",
        point: LatLng? = davis,
        area: String? = null,
        polygons: List<List<List<LatLng>>> = emptyList(),
    ) = Hazard(
        id = id, source = HazardSource.ECCC, kind = HazardKind.FLOOD,
        severity = HazardSeverity.SEVERE, title = title, areaDesc = area,
        point = point, polygons = polygons,
    )

    @Test fun sameTitleThreeHundredMetersApartMergesAndKeepsFirstId() {
        val badges = HazardPolicy.mapBadges(listOf(alert("a"), alert("b", point = LatLng(38.5427, -121.74))))
        assertEquals(1, badges.size)
        assertEquals(2, badges[0].count)
        assertEquals("a", badges[0].hazard.id)
    }

    @Test fun sameTitleFiveKilometersApartStaysTwoBadges() {
        val badges = HazardPolicy.mapBadges(listOf(alert("a"), alert("b", point = LatLng(38.585, -121.74))))
        assertEquals(2, badges.size)
        assertEquals(listOf(1, 1), badges.map { it.count })
    }

    @Test fun differentTitlesAtTheSamePointStayTwoBadges() {
        val badges = HazardPolicy.mapBadges(listOf(alert("a"), alert("b", title = "Wind Warning")))
        assertEquals(2, badges.size)
    }

    @Test fun titleComparisonIgnoresCaseAndSurroundingSpaces() {
        val badges = HazardPolicy.mapBadges(
            listOf(alert("a"), alert("b", title = "  COASTAL flooding warning  ")),
        )
        assertEquals(1, badges.size)
        assertEquals(2, badges[0].count)
    }

    @Test fun alertWithNoPointAndNoPolygonsGetsNoBadge() {
        assertTrue(HazardPolicy.mapBadges(listOf(alert("a", point = null))).isEmpty())
    }

    @Test fun alertWithOnlyPolygonsUsesTheRingCentroid() {
        val ring = listOf(
            LatLng(38.50, -121.80), LatLng(38.50, -121.70), LatLng(38.60, -121.70),
            LatLng(38.60, -121.80), LatLng(38.50, -121.80),
        )
        val badges = HazardPolicy.mapBadges(listOf(alert("a", point = null, polygons = listOf(listOf(ring)))))
        assertEquals(1, badges.size)
        assertEquals("a", badges[0].hazard.id)
    }

    @Test fun outputOrderEqualsInputOrder() {
        val input = listOf(
            alert("a", title = "Wind"),
            alert("b", title = "Flood", point = LatLng(38.60, -121.70)),
            alert("c", title = "Heat", point = LatLng(38.50, -121.80)),
            alert("d", title = "Wind"),
        )
        assertEquals(listOf("a", "b", "c"), HazardPolicy.mapBadges(input).map { it.hazard.id })
    }

    @Test fun areaLabelCutsTheMemberPlaceList() {
        assertEquals(
            "Coastline of Metro Vancouver",
            HazardPolicy.mapAreaLabel("Coastline of Metro Vancouver incl. West Vancouver and Bowen Island"),
        )
        assertEquals(
            "Boundary Bay",
            HazardPolicy.mapAreaLabel("Boundary Bay including Mud and Semiahmoo Bay"),
        )
    }

    @Test fun areaLabelTurnsStatePairIntoCounty() {
        assertEquals("Chaves County", HazardPolicy.mapAreaLabel("Chaves, NM; Eddy, NM"))
    }

    @Test fun areaLabelOfNullIsEmptyAndShortNameIsUnchanged() {
        assertEquals("", HazardPolicy.mapAreaLabel(null))
        assertEquals("Sacramento Valley", HazardPolicy.mapAreaLabel("Sacramento Valley"))
    }

    @Test fun longSingleZoneNameIsCutAtAWordEndWithEllipsis() {
        val name = "Northern Sacramento Valley Agricultural Foothills Region Davis"
        assertEquals(62, name.length)
        val out = HazardPolicy.mapAreaLabel(name)
        assertTrue(out, out.length <= HazardPolicy.MAP_AREA_MAX_CHARS + 1)
        assertTrue(out, out.endsWith("…"))
        // The text before the ellipsis is a whole-word prefix of the original.
        val head = out.removeSuffix("…")
        assertTrue(head, name.startsWith(head))
        assertEquals(' ', name[head.length])
    }

    private fun expectedZoom(meters: Double, lat: Double) =
        ln(96.0 * 78271.517 * cos(Math.toRadians(lat)) / meters) / ln(2.0)

    @Test fun firstBadgeOfATitleHasMinZoomZero() {
        assertEquals(0.0, HazardPolicy.mapBadges(listOf(alert("a")))[0].minZoom, 0.0)
    }

    @Test fun secondSameTitleBadgeTenKilometersAwayAppearsFromAboutZoomNine() {
        val far = LatLng(38.54 + 10000.0 / 111195.0, -121.74)
        val badges = HazardPolicy.mapBadges(listOf(alert("a"), alert("b", point = far)))
        assertEquals(0.0, badges[0].minZoom, 0.0)
        assertEquals(expectedZoom(davis.distanceTo(far), 38.54), badges[1].minZoom, 0.01)
        assertEquals(9.2, badges[1].minZoom, 0.1)
    }

    @Test fun differentTitleBadgesAlwaysHaveMinZoomZero() {
        val near = LatLng(38.54 + 5000.0 / 111195.0, -121.74)
        val badges = HazardPolicy.mapBadges(listOf(alert("a"), alert("b", title = "Wind Warning", point = near)))
        assertEquals(listOf(0.0, 0.0), badges.map { it.minZoom })
    }

    @Test fun thirdSameTitleBadgeTakesTheLargerZoomOfItsTwoDistances() {
        val b = LatLng(38.54 + 10000.0 / 111195.0, -121.74)
        val c = LatLng(38.54, -121.74 + 4000.0 / (111195.0 * cos(Math.toRadians(38.54))))
        val badges = HazardPolicy.mapBadges(listOf(alert("a"), alert("b", point = b), alert("c", point = c)))
        val zAc = expectedZoom(davis.distanceTo(c), 38.54)
        val zBc = expectedZoom(b.distanceTo(c), 38.54)
        assertTrue(zAc > zBc)
        assertEquals(zAc, badges[2].minZoom, 0.01)
    }

    @Test fun zoomForSpacingIsMonotonicAndClamped() {
        val zooms = listOf(100.0, 1000.0, 5000.0, 20000.0, 100000.0).map { HazardPolicy.zoomForSpacing(it, 38.54) }
        for (i in 1 until zooms.size) assertTrue(zooms[i - 1] > zooms[i])
        assertEquals(24.0, HazardPolicy.zoomForSpacing(0.0, 38.54), 0.0)
        assertEquals(24.0, HazardPolicy.zoomForSpacing(0.001, 38.54), 0.0)
        assertEquals(0.0, HazardPolicy.zoomForSpacing(1.0e9, 38.54), 0.0)
        assertTrue(zooms.all { it in 0.0..24.0 })
    }
}
