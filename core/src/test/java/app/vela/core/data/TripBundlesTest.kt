package app.vela.core.data

import app.vela.core.model.LatLng
import app.vela.core.model.Maneuver
import app.vela.core.model.ManeuverType
import app.vela.core.model.Place
import app.vela.core.model.Route
import app.vela.core.model.RouteLeg
import app.vela.core.model.RouteSource
import app.vela.core.model.TransitItinerary
import app.vela.core.model.TransitLine
import app.vela.core.model.TransitMode
import app.vela.core.model.TransitStep
import app.vela.core.model.TravelMode
import app.vela.core.model.TripBundle
import app.vela.core.model.TripPiece
import app.vela.core.model.TripPieceKind
import app.vela.core.model.TripPieceReason
import app.vela.core.model.TripPieceStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class TripBundlesTest {
    @get:Rule val tmp = TemporaryFolder()

    // Davis fixture: the standard example address and a point across town.
    private val covell = LatLng(38.5560, -121.7590)
    private val downtown = LatLng(38.5449, -121.7405)

    private fun place(id: String, at: LatLng) = Place(id = id, name = id, location = at)

    private fun route(from: LatLng, to: LatLng) = Route(
        polyline = listOf(from, LatLng((from.lat + to.lat) / 2, from.lng), to),
        legs = listOf(
            RouteLeg(
                2000.0, 300.0, 330.0,
                listOf(
                    Maneuver(ManeuverType.DEPART, "Head south", from, 1000.0, 120.0, road = "Covell Blvd"),
                    Maneuver(ManeuverType.ARRIVE, "Arrive", to, 0.0, 0.0, side = "right"),
                ),
            ),
        ),
        distanceMeters = 2000.0,
        durationSeconds = 300.0,
        durationInTrafficSeconds = 330.0,
        source = RouteSource.OSRM,
    )

    private fun itin(dep: Long?, line: String) = TransitItinerary(
        departureEpochSec = dep, departureText = dep?.toString(),
        lines = listOf(TransitLine(line, TransitMode.BUS)),
        steps = listOf(TransitStep(TransitMode.BUS, line = TransitLine(line, TransitMode.BUS), walkFrom = covell)),
    )

    private fun bundle(id: String, dest: Place, origin: LatLng?, created: Long) = TripBundle(
        id = id, name = id, createdAtMs = created, originName = "o",
        originLat = origin?.lat, originLng = origin?.lng, destPlace = dest,
    )

    @Test fun roundTripsEveryPieceThroughTheStore() {
        val root = tmp.newFolder("tripbundles")
        val b = bundle("t1", place("dest", downtown), covell, 5).copy(
            travelMode = TravelMode.TRANSIT,
            driveRoutes = listOf(route(covell, downtown)),
            walkRoute = route(covell, downtown).copy(source = RouteSource.OSRM),
            transit = listOf(itin(1000, "42B")),
            pieces = listOf(TripPiece(TripPieceKind.TRANSIT, TripPieceStatus.NO_DATA), TripPiece(TripPieceKind.MAP, TripPieceStatus.FAILED, reason = TripPieceReason.TIMEOUT)),
            complete = true,
        )
        assertTrue(TripBundleStore.save(root, b))
        val back = TripBundleStore.load(root, "t1")
        assertEquals(b, back)
        assertEquals("Covell Blvd", back!!.drives.single().legs.single().maneuvers.first().road)
        assertEquals(TripPieceStatus.NO_DATA, back.piece(TripPieceKind.TRANSIT)!!.status)
        // No temp file left behind.
        assertFalse(java.io.File(TripBundleStore.bundleDir(root, "t1"), "bundle.json.tmp").exists())
    }

    @Test fun oldBundlesWithOneRouteStillDrive() {
        val b = bundle("old", place("d", downtown), covell, 1).copy(route = route(covell, downtown))
        assertEquals(1, b.drives.size)
    }

    @Test fun listIsNewestFirstAndSkipsBrokenFiles() {
        val root = tmp.newFolder("tb")
        TripBundleStore.save(root, bundle("a", place("d", downtown), covell, 1))
        TripBundleStore.save(root, bundle("b", place("d", downtown), covell, 2))
        java.io.File(root, "junk").mkdirs()
        java.io.File(root, "junk/bundle.json").writeText("{not json")
        assertEquals(listOf("b", "a"), TripBundleStore.list(root).map { it.id })
        TripBundleStore.delete(root, "b")
        assertEquals(listOf("a"), TripBundleStore.list(root).map { it.id })
    }

    @Test fun matchNeedsTheDestinationAndANearbyStartForRoutes() {
        val dest = place("cafe", downtown)
        val saved = listOf(bundle("t", dest, covell, 1))
        // Same place id: matched even when the tap point moved.
        assertNotNull(TripBundles.matchFor(saved, LatLng(38.6, -121.7), "cafe", covell, requireOrigin = true))
        // Another place 5 km away: not matched.
        assertNull(TripBundles.matchFor(saved, LatLng(38.59, -121.74), "other", covell, requireOrigin = true))
        // Starting 10 km away: a drive route is not served from it, the transit board can be.
        val far = LatLng(38.65, -121.76)
        assertNull(TripBundles.matchFor(saved, downtown, null, far, requireOrigin = true))
        assertNotNull(TripBundles.matchFor(saved, downtown, null, far, requireOrigin = false))
        // No location fix: only the origin-free match.
        assertNull(TripBundles.matchFor(saved, downtown, null, null, requireOrigin = true))
    }

    @Test fun matchPrefersTheSamePlaceThenTheNewest() {
        val near = place("neighbor", LatLng(downtown.lat + 0.0005, downtown.lng))
        val same = place("cafe", downtown)
        val saved = listOf(bundle("newer-neighbor", near, covell, 9), bundle("older-same", same, covell, 1))
        assertEquals("older-same", TripBundles.matchFor(saved, downtown, "cafe", covell, true)!!.id)
        assertEquals("newer-neighbor", TripBundles.matchFor(saved, downtown, null, covell, true)!!.id)
    }

    @Test fun transitSlicesMergeByDepartureAndDropDuplicates() {
        val merged = TripBundles.mergeTransit(listOf(listOf(itin(300, "42B"), itin(100, "42B")), listOf(itin(300, "42B"), itin(200, "230"), itin(null, "X"))))
        assertEquals(listOf(100L, 200L, 300L, null), merged.map { it.departureEpochSec })
    }

    @Test fun departedRowsHideWhileLaterOnesRemain() {
        val saved = listOf(itin(100, "a"), itin(1000, "b"), itin(2000, "c"))
        val (shown, stale) = TripBundles.transitToShow(saved, nowSec = 1500)
        assertEquals(listOf(2000L), shown.map { it.departureEpochSec })
        assertFalse(stale)
        val (all, allStale) = TripBundles.transitToShow(saved, nowSec = 5000)
        assertEquals(3, all.size)
        assertTrue(allStale)
        assertFalse(TripBundles.transitToShow(emptyList(), 5000).second)
        // A walk-only suggestion (no departure) does not hide that every bus has left.
        val withWalk = saved + itin(null, "walk")
        val (shownW, staleW) = TripBundles.transitToShow(withWalk, nowSec = 5000)
        assertEquals(4, shownW.size)
        assertTrue(staleW)
        assertEquals(listOf(2000L, null), TripBundles.transitToShow(withWalk, nowSec = 1500).first.map { it.departureEpochSec })
    }

    @Test fun corridorIsABandAlongTheRouteNotTheWholeRectangle() {
        // A 0.5 degree diagonal: the bounding rectangle at z14 is ~45x56 tiles = ~2,500;
        // the band along the line is a small fraction of it.
        val line = (0..50).map { LatLng(38.3 + it * 0.01, -122.0 + it * 0.01) }
        val boxes = TripBundles.corridorBoxes(listOf(line), halfWidthM = 600.0, stepM = 500.0)
        val band = TripBundles.tilesAt(boxes, 14)
        val rect = TripBundles.tilesAt(listOf(doubleArrayOf(38.3, -122.0, 38.8, -121.5)), 14)
        assertTrue("band $band rect $rect", band * 5 < rect)
        assertTrue(band > 50)
    }

    @Test fun boxCountIsCappedOnLongTrips() {
        val line = (0..2000).map { LatLng(38.0 + it * 0.005, -122.0) } // ~1,100 km
        val boxes = TripBundles.corridorBoxes(listOf(line), 600.0, 500.0, maxBoxes = 400)
        assertTrue("${boxes.size}", boxes.size <= 402)
    }

    @Test fun fitMaxZoomDropsZoomUntilUnderTheCap() {
        val line = (0..400).map { LatLng(38.0 + it * 0.005, -122.0) } // ~220 km
        val boxes = TripBundles.corridorBoxes(listOf(line), 600.0, 500.0)
        val z = TripBundles.fitMaxZoom(boxes, 8, 16, 1000)
        assertTrue(TripBundles.tiles(boxes, 8, z) <= 1000)
        assertTrue(z < 16)
        // A short trip keeps street zoom.
        val short = TripBundles.corridorBoxes(listOf(listOf(covell, downtown)), 600.0, 500.0)
        assertEquals(16, TripBundles.fitMaxZoom(short, 10, 16, 3000))
    }

    @Test fun progressCountsFinishedPiecesWhole() {
        var p = TripBundles.initialPieces()
        assertEquals(0, TripBundles.overallPct(p))
        assertFalse(TripBundles.finished(p))
        p = TripBundles.withPiece(p, TripPiece(TripPieceKind.PLACE, TripPieceStatus.SAVED))
        p = TripBundles.withPiece(p, TripPiece(TripPieceKind.MAP, TripPieceStatus.RUNNING, pct = 50))
        assertEquals((100 * 1.5 / 6).toInt(), TripBundles.overallPct(p))
        assertEquals(TripPieceKind.entries.toList(), p.map { it.kind })
        p = TripPieceKind.entries.fold(p) { acc, k -> TripBundles.withPiece(acc, TripPiece(k, TripPieceStatus.NO_DATA)) }
        assertTrue(TripBundles.finished(p))
        assertEquals(100, TripBundles.overallPct(p))
    }

    @Test fun idIsFileSafe() {
        val id = TripBundles.idFor(0L, "Your location", "Café / Bar #1")
        assertTrue(id, id.matches(Regex("[0-9]{8}-[0-9]{6}-[a-z0-9-]+")))
    }
}
