package app.vela.ui

import java.io.BufferedReader
import java.io.StringReader
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Route colors and labels (trip first, route id second), the routes file, and the schedule download rule. */
class LiveVehicleLookTest {
    private val feed = LiveVehicles.Feed("look-test", 38.3, -122.0, 38.9, -121.2, "", "")
    private fun glide(trip: String?, route: String?) = LiveVehicles.Glide(0.0, 0.0, 0.0, 0.0, 0L, 1L, 0L, trip, route)
    private fun routes(vararg r: Pair<String, LiveVehicles.RouteInfo>) = mapOf(*r)
    private val red = LiveVehicles.RouteInfo("5", 3, "#d52b1e", "#ffffff")

    @Test fun `a trip takes its route's color and text color`() {
        val idx = mapOf("t1" to LiveVehicles.TripInfo("5", 3, "Downtown", "s1", "r5"))
        val look = LiveVehicles.glideLook(glide("t1", "r5"), feed, "d:v1", idx, routes("r5" to red))
        assertEquals("5", look.label)
        assertEquals("#d52b1e", look.color)
        assertEquals("#ffffff", look.textColor)
        assertEquals("Downtown", look.dest)
    }

    @Test fun `a vehicle with no trip id is labeled and colored from its route id`() {
        val look = LiveVehicles.glideLook(glide(null, "r5"), feed, "d:v1", emptyMap(), routes("r5" to red))
        assertEquals("5", look.label)
        assertEquals("#d52b1e", look.color)
        assertEquals("", look.dest)
        assertEquals("", look.trip)
    }

    @Test fun `a vehicle with neither a known trip nor route is unlabeled gray`() {
        val look = LiveVehicles.glideLook(glide("nope", "r9"), feed, "d:v1", mapOf("t1" to LiveVehicles.TripInfo("5", 3, "x")), routes("r5" to red))
        assertEquals("", look.label)
        assertEquals("#5F6368", look.color)
        assertEquals("#ffffff", look.textColor)
    }

    @Test fun `a feed's own color and label for a line come before the schedule's`() {
        val f = feed.copy(colors = mapOf("5" to "#00ff00"), labels = mapOf("5" to "Green"))
        val look = LiveVehicles.glideLook(glide(null, "r5"), f, "d:v1", null, routes("r5" to red))
        assertEquals("#00ff00", look.color)
        assertEquals("Green", look.label)
        val other = LiveVehicles.glideLook(glide(null, "r7"), f, "d:v1", null, routes("r7" to red.copy(label = "7")))
        assertEquals("#d52b1e", other.color)
        assertEquals("7", other.label)
    }

    @Test fun `a route with no color gets the default of its mode`() {
        fun colorOf(type: Int) = LiveVehicles.glideLook(
            glide(null, "r"), feed, "v", null, routes("r" to LiveVehicles.RouteInfo("L", type, null, null)),
        ).color
        assertEquals("#1A73E8", colorOf(3))
        assertEquals("#12B5A5", colorOf(0))
        assertEquals("#7E57C2", colorOf(2))
        assertEquals("#1A73E8", colorOf(11))
    }

    @Test fun `a text color too close to the color falls back to black or white`() {
        val r = LiveVehicles.RouteInfo("7", 3, "#222222", "#333333")
        val look = LiveVehicles.glideLook(glide(null, "r"), feed, "v", null, routes("r" to r))
        assertEquals("#222222", look.color)
        assertEquals("#ffffff", look.textColor)
    }

    @Test fun `routes txt gives label type and usable colors, an all white color is none`() {
        val csv = "﻿route_id,agency_id,route_short_name,route_long_name,route_type,route_color,route_text_color\n" +
            "r1,a,5,Main Street,3,D52B1E,FFFFFF\n" +
            "r2,a,,\"Long, name\",0,FFFFFF,000000\n" +
            "r3,a,9,Nine,3,,\n"
        val m = VehicleSchedule.parseRoutesCsv(BufferedReader(StringReader(csv)))
        assertEquals(LiveVehicles.RouteInfo("5", 3, "#d52b1e", "#ffffff"), m["r1"])
        assertEquals(LiveVehicles.RouteInfo("Long, name", 0, null, "#000000"), m["r2"])
        assertEquals(LiveVehicles.RouteInfo("9", 3, null, null), m["r3"])
    }

    @Test fun `a routes file line round trips and a short line is skipped`() {
        val r = LiveVehicles.RouteInfo("5\tA", 3, "#d52b1e", "#ffffff")
        val (id, back) = VehicleSchedule.parseRouteLine(VehicleSchedule.routeLine("r\t5", r))!!
        assertEquals("r 5", id)
        assertEquals(LiveVehicles.RouteInfo("5 A", 3, "#d52b1e", "#ffffff"), back)
        assertNull(VehicleSchedule.parseRouteLine("r1\tonly"))
        assertEquals(LiveVehicles.RouteInfo("L", 2, null, null), VehicleSchedule.parseRouteLine("r2\tL\t2")!!.second)
    }

    @Test fun `the trip index line carries the route id and an old line has none`() {
        val withRoute = VehicleSchedule.parseTripLine("t1\t5\t3\tDowntown\ts1\tr5")!!.second
        assertEquals("r5", withRoute.routeId)
        assertEquals("s1", withRoute.shapeId)
        assertEquals("", VehicleSchedule.parseTripLine("t1\t5\t3\tDowntown\ts1")!!.second.routeId)
    }

    @Test fun `schedule zips are capped at 5 MB only under Use less data on a metered link`() {
        val full = VehicleSchedule.STATIC_ZIP_MAX_BYTES
        val small = VehicleSchedule.METERED_ZIP_MAX_BYTES
        assertEquals(5L * 1024 * 1024, small)
        assertEquals(0L, VehicleSchedule.zipCapBytes(online = false, metered = false, lowData = false))
        assertEquals(full, VehicleSchedule.zipCapBytes(online = true, metered = false, lowData = false))
        assertEquals(full, VehicleSchedule.zipCapBytes(online = true, metered = false, lowData = true)) // Wi-Fi is as before
        assertEquals(full, VehicleSchedule.zipCapBytes(online = true, metered = true, lowData = false)) // switch off: no limit
        assertEquals(small, VehicleSchedule.zipCapBytes(online = true, metered = true, lowData = true))
    }

    @Test fun `a zip past the mobile cap stops streaming at the cap`() {
        val cap = VehicleSchedule.METERED_ZIP_MAX_BYTES
        val src = object : java.io.InputStream() { override fun read(): Int = 0; override fun read(b: ByteArray, o: Int, l: Int): Int = l }
        var wrote = 0L
        val sink = object : java.io.OutputStream() { override fun write(b: Int) { wrote++ }; override fun write(b: ByteArray, o: Int, l: Int) { wrote += l } }
        val failed = runCatching { VehicleSchedule.copyCapped(src, sink, cap) }.isFailure
        assertTrue(failed)
        assertTrue("wrote $wrote", wrote <= cap)
    }

    @Test fun `the default color of a mode follows the Transitous fallback`() {
        assertEquals("#12B5A5", VehicleColors.modeDefaultColor(1))
        assertEquals("#7E57C2", VehicleColors.modeDefaultColor(101))
        assertEquals("#0097A7", VehicleColors.modeDefaultColor(4))
        assertEquals("#1A73E8", VehicleColors.modeDefaultColor(700))
        assertNull(VehicleColors.routeColor("FFFFFF"))
        assertNull(VehicleColors.routeColor("not a color"))
        assertEquals("#000000", VehicleColors.routeColor("000000"))
    }
}
