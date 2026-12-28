package app.vela.core.data

import app.vela.core.model.LatLng
import app.vela.core.model.Maneuver
import app.vela.core.model.ManeuverType
import app.vela.core.model.Place
import app.vela.core.model.Route
import app.vela.core.model.RouteLeg
import app.vela.core.model.RouteSource
import app.vela.core.model.TripBundle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** The saved-trip upgrade: the way back, the street picture, the format version, the day of departures. */
class TripBundleUpgradeTest {
    @get:Rule val tmp = TemporaryFolder()

    private val home = LatLng(38.5560, -121.7590)
    private val away = LatLng(38.5449, -121.7405)

    private fun place(id: String, at: LatLng) = Place(id = id, name = id, location = at)

    private fun route(from: LatLng, to: LatLng) = Route(
        polyline = listOf(from, to),
        legs = listOf(
            RouteLeg(
                2000.0, 300.0, 330.0,
                listOf(
                    Maneuver(ManeuverType.DEPART, "Head out", from, 1000.0, 120.0),
                    Maneuver(ManeuverType.ARRIVE, "Arrive", to, 0.0, 0.0),
                ),
            ),
        ),
        distanceMeters = 2000.0, durationSeconds = 300.0, durationInTrafficSeconds = 330.0, source = RouteSource.OSRM,
    )

    private fun trip(id: String, created: Long, withBack: Boolean) = TripBundle(
        id = id, name = id, createdAtMs = created, originName = "o", originLat = home.lat, originLng = home.lng,
        destPlace = place("dest", away), driveRoutes = listOf(route(home, away)),
        returnRoutes = if (withBack) listOf(route(away, home)) else emptyList(),
        version = TripBundle.FORMAT_VERSION,
    )

    @Test fun roundTripKeepsVersionReturnRoutesAndPicture() {
        val root = tmp.newFolder("tb")
        val b = trip("t1", 5, true).copy(picture = "pic.jpg")
        assertTrue(TripBundleStore.save(root, b))
        val back = TripBundleStore.load(root, "t1")!!
        assertEquals(TripBundle.FORMAT_VERSION, back.version)
        assertEquals(1, back.returnRoutes.size)
        assertEquals(away, back.returnRoutes[0].polyline.first())
        assertEquals("pic.jpg", back.picture)
        // The version is written to the file, not left to the default.
        assertTrue(java.io.File(TripBundleStore.bundleDir(root, "t1"), "bundle.json").readText().contains("\"version\":2"))
    }

    @Test fun anOldFileWithoutTheNewFieldsStillLoads() {
        val root = tmp.newFolder("old")
        val b = trip("t2", 5, false).copy(version = 0)
        TripBundleStore.save(root, b)
        val back = TripBundleStore.load(root, "t2")!!
        assertEquals(0, back.version)
        assertTrue(back.returnRoutes.isEmpty())
        assertNull(back.picture)
    }

    @Test fun unknownFieldsAreIgnored() {
        val root = tmp.newFolder("unk")
        TripBundleStore.save(root, trip("t3", 5, true))
        val f = java.io.File(TripBundleStore.bundleDir(root, "t3"), "bundle.json")
        f.writeText(f.readText().replaceFirst("{", "{\"someFutureField\":{\"a\":[1,2,3]},\"version\":9,"))
        val back = TripBundleStore.load(root, "t3")
        assertNotNull(back)
        assertEquals(1, back!!.returnRoutes.size)
    }

    @Test fun theWayBackMatchesADriveFromTheDestinationToTheOrigin() {
        val list = listOf(trip("a", 1, true), trip("b", 2, false))
        assertEquals("a", TripBundles.matchReturn(list, away, home)?.id)
        // The outbound direction is not the way back, and a trip without return routes never matches.
        assertNull(TripBundles.matchReturn(list, home, away))
        assertNull(TripBundles.matchReturn(listOf(trip("b", 2, false)), away, home))
        // Somewhere else entirely.
        assertNull(TripBundles.matchReturn(list, LatLng(37.77, -122.42), home))
    }

    @Test fun theNewestTripWithAWayBackWins() {
        val list = listOf(trip("old", 1, true), trip("new", 9, true))
        assertEquals("new", TripBundles.matchReturn(list, away, home)?.id)
    }

    @Test fun daySlicesStepTwoHoursToMidnightAndAreCapped() {
        val base = 1_000_000L
        // Eleven hours left: two-hour steps at +2, +4, +6, +8, +10 (all before the end).
        assertEquals(listOf(2, 4, 6, 8, 10).map { base + it * 3600L }, TripBundles.daySlices(base, base + 11 * 3600L))
        // A long day stops at the cap.
        assertEquals(TripBundles.DAY_MAX_LATER, TripBundles.daySlices(base, base + 24 * 3600L).size)
        // The evening: nothing after the last slice that still falls before midnight.
        assertEquals(listOf(base + 2 * 3600L), TripBundles.daySlices(base, base + 3 * 3600L))
        assertTrue(TripBundles.daySlices(base, base + 3600L).isEmpty())
    }

    @Test fun dayEndIsTheNextLocalMidnight() {
        // 2026-12-01 10:00 UTC with no zone info and the phone on UTC: midnight is 14 hours on.
        val old = java.util.TimeZone.getDefault()
        java.util.TimeZone.setDefault(java.util.TimeZone.getTimeZone("UTC"))
        try {
            val ms = java.time.LocalDateTime.of(2026, 12, 1, 10, 0).toInstant(java.time.ZoneOffset.UTC).toEpochMilli()
            assertEquals(ms / 1000 + 14 * 3600L, TripBundles.dayEndSec(ms, null))
        } finally {
            java.util.TimeZone.setDefault(old)
        }
    }

    @Test fun laterSavedDeparturesStillShowTwoHoursOn() {
        // The day's board: one departure per hour from 08:00. At 10:00 the first two are gone.
        val t0 = 8 * 3600L
        val saved = (0..9).map { h ->
            app.vela.core.model.TransitItinerary(departureEpochSec = t0 + h * 3600L, departureText = "$h")
        }
        val (shown, passed) = TripBundles.transitToShow(saved, t0 + 2 * 3600L)
        assertEquals(false, passed)
        assertEquals(8, shown.size)
        assertEquals(t0 + 2 * 3600L, shown.first().departureEpochSec)
    }
}
