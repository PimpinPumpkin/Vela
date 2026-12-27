package app.vela.core.data.transit

import app.vela.core.data.transit.Transitous.Tier
import app.vela.core.model.LatLng
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TransitLineGeometryTest {
    private val a = LatLng(38.540, -121.740)
    private val b = LatLng(38.545, -121.740)
    private val c = LatLng(38.550, -121.740)
    private val eastbound = (0..10).map { LatLng(38.54500, -121.750 + it * 0.002) }
    private val westbound = eastbound.asReversed().map { it.copy(lat = 38.54507) } // parallel, 8 m away

    private fun line(tier: Tier, pts: List<LatLng>, vararg colors: String) =
        Transitous.MapLine(pts, colors.toList(), tier.kind, tier = tier)

    private fun dedup(vararg lines: Transitous.MapLine) = TransitLineGeometry.deduplicateCorridors(lines.toList())

    @Test fun clipToBoxDropsOutOfBoxTailAndKeepsBoundaryCrossing() {
        val pts = listOf(38.10, 38.40, 38.52, 38.58, 38.80, 39.20).map { LatLng(it, -121.75) }
        val clipped = TransitLineGeometry.clipToBox(pts, 38.50, -121.80, 38.60, -121.70)
        assertEquals(pts.subList(1, 5), clipped.single())
    }

    @Test fun deduplicateCorridorsDropsOverlappingHeavyRailCopiesAndKeepsSubway() {
        val track = (0..10).map { LatLng(38.540 + it * 0.002, -121.740) }
        val rail = line(Tier.RAIL, track, "#cc0000")
        val subway = line(Tier.SUBWAY, track, "#0055cc")
        val out = dedup(line(Tier.RAIL, track), rail, line(Tier.RAIL, track.asReversed()), subway)
        assertEquals(listOf(subway, rail), out)
    }

    @Test fun deduplicateCorridorsCollapsesTwinDirectionalTracksButKeepsCrossingLines() {
        val crossing = (0..10).map { LatLng(38.535 + it * 0.002, -121.740) }
        val east = line(Tier.SUBURBAN, eastbound, "#0066ad", "#eb7405")
        val across = line(Tier.SUBURBAN, crossing, "#da6ba2")
        assertEquals(listOf(east, across), dedup(east, east.copy(points = westbound), across))
    }

    @Test fun smoothCurvePreservesEndpointsAndRoundsSharpCorner() {
        val corner = listOf(LatLng(38.540, -121.750), a, c)
        val smoothed = TransitLineGeometry.smoothCurve(corner, simplifyTolM = 0.0, passes = 2)
        assertEquals(corner.first(), smoothed.first())
        assertEquals(corner.last(), smoothed.last())
        assertTrue(smoothed.size > corner.size && a !in smoothed)
    }

    @Test fun mergeAndOrientStitchesOppositeDirectionHopsIntoConsistentRibbon() {
        val first = line(Tier.SUBURBAN, listOf(a, b), "#0077b6", "#f58220")
        val second = first.copy(points = listOf(c, b))
        assertEquals(listOf(a, b, c), TransitLineGeometry.mergeAndOrient(listOf(first, second)).single().points)
    }

    @Test fun orientCanonicalMatchesRegardlessOfInputDirection() {
        val forward = listOf(a, LatLng(38.55, -121.73), LatLng(38.56, -121.72))
        assertEquals(TransitLineGeometry.orientCanonical(forward), TransitLineGeometry.orientCanonical(forward.asReversed()))
    }

    @Test fun pointAtFractionFindsMidpointAlongArcLength() {
        val mid = TransitLineGeometry.pointAtFraction(listOf(a, c, LatLng(38.560, -121.740)), 0.5)
        assertEquals(c.lat, mid.lat, 1e-4)
        assertEquals(c.lng, mid.lng, 1e-4)
    }

    @Test fun deduplicateCorridorsTrimsSharedTramAvenueAndKeepsUniqueBranch() {
        val avenue = (0..10).map { LatLng(38.540 + it * 0.001, -121.7400) }
        val branch = (0..5).map { LatLng(38.540 + it * 0.001, -121.7401) } +
            (1..5).map { LatLng(38.545, -121.7401 + it * 0.001) }
        val out = dedup(line(Tier.TRAM, avenue, "#ca1214"), line(Tier.TRAM, branch, "#ca1214"))
        assertEquals(2, out.size)
        assertEquals(avenue, out[0].points)
        assertTrue(out[1].points.size < branch.size)
        assertEquals(branch.last(), out[1].points.last())
    }

    @Test fun deduplicateCorridorsMergesOppositeDirectionColorsIntoKeptCenterline() {
        val out = dedup(line(Tier.SUBURBAN, eastbound, "#007734"), line(Tier.SUBURBAN, westbound, "#da6ba2"))
        assertEquals(listOf("#007734", "#da6ba2"), out.single().colors)
    }

    @Test fun mergeAndOrientCanonicalizesColorOrderSoHopsStitchAndNeverFlipSlots() {
        val first = line(Tier.SUBURBAN, listOf(a, b), "#eb7405", "#0066ad")
        val second = line(Tier.SUBURBAN, listOf(b, c), "#0066ad", "#eb7405")
        val merged = TransitLineGeometry.mergeAndOrient(listOf(first, second)).single()
        assertEquals(second.colors, merged.colors)
        assertEquals(listOf(a, b, c), merged.points)
    }

    @Test fun dedupeSimilarColorsCollapsesNearIdenticalShadesAndKeepsDistinctLines() {
        val ring = TransitLineGeometry.dedupeSimilarColors(listOf("#66aa22", "#66b055", "#ad5937", "#cb6418"))
        assertEquals(listOf("#66aa22", "#ad5937"), ring)
        val stadtbahn = listOf("#0066ad", "#816da6", "#992746", "#eb7405")
        assertEquals(stadtbahn, TransitLineGeometry.dedupeSimilarColors(stadtbahn))
    }

    @Test fun cityTramColorOverridesUnifiedFeedsAndLeavesOtherCitiesAlone() = with(TransitLineGeometry) {
        assertEquals("#ca1214", cityTramColor(52.5218, 13.4038))
        assertEquals("#e30613", cityTramColor(48.1351, 11.5820))
        assertEquals(null, cityTramColor(47.3769, 8.5417))
        assertEquals(null, cityTramColor(48.2082, 16.3738))
        assertEquals(null, cityTramColor(38.5449, -121.7405))
    }
}
