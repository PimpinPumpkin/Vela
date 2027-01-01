package app.vela.ui.place

import androidx.compose.ui.graphics.Color
import app.vela.core.airport.AirportWait
import app.vela.core.airport.Checkpoint
import app.vela.core.airport.CheckpointKind
import app.vela.core.airport.CheckpointStatus
import app.vela.core.airport.WaitSeverity
import app.vela.core.model.LatLng
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AirportWaitsTest {
    @Test fun `the gate needs the setting on and no offline and no low data`() {
        assertTrue(AirportWaits.allowed(on = true, offline = false, lowData = false))
        assertFalse(AirportWaits.allowed(on = false, offline = false, lowData = false))
        assertFalse(AirportWaits.allowed(on = true, offline = true, lowData = false))
        assertFalse(AirportWaits.allowed(on = true, offline = false, lowData = true))
    }

    @Test fun `a checkpoint name drops the tail that says who it serves`() {
        val cp = Checkpoint(name = "D - International", serves = "International")
        assertEquals("D", checkpointTitle(cp))
        assertEquals("International", checkpointSubtitle(cp, "Passport control"))
    }

    @Test fun `a name that is the same as what it serves is not said twice`() {
        val cp = Checkpoint(name = "Terminal 1", serves = "Terminal 1")
        assertEquals("Terminal 1", checkpointTitle(cp))
        assertNull(checkpointSubtitle(cp, "Passport control"))
    }

    @Test fun `a name with no tail stays whole and a passport point says so`() {
        val plain = Checkpoint(name = "Checkpoint A")
        assertEquals("Checkpoint A", checkpointTitle(plain))
        assertNull(checkpointSubtitle(plain, "Passport control"))
        val passport = Checkpoint(name = "Hall B", kind = CheckpointKind.PASSPORT)
        assertEquals("Passport control", checkpointSubtitle(passport, "Passport control"))
    }

    @Test fun `severity colors are the traffic tokens and unknown is dim`() {
        val dim = Color(0xFF123456)
        assertEquals(app.vela.ui.SheetPalette.TrafficRed, severityColor(WaitSeverity.RED, dark = false, dim = dim))
        assertEquals(app.vela.ui.SheetPalette.TrafficAmber, severityColor(WaitSeverity.AMBER, dark = true, dim = dim))
        assertEquals(app.vela.ui.SheetPalette.statusGreen(true), severityColor(WaitSeverity.GREEN, dark = true, dim = dim))
        assertEquals(dim, severityColor(WaitSeverity.UNKNOWN, dark = false, dim = dim))
    }

    @Test fun `a route ends at an airport only when the name and the place both say so`() {
        assertEquals("YVR", airportAtRouteEnd("Vancouver International Airport", LatLng(49.19, -123.18)))
        assertNull(airportAtRouteEnd("Vancouver", LatLng(49.19, -123.18)))
        assertNull(airportAtRouteEnd("Vancouver International Airport", LatLng(10.0, 10.0)))
        assertNull(airportAtRouteEnd(null, LatLng(49.19, -123.18)))
        assertNull(airportAtRouteEnd("Phoenix Sky Harbor International Airport", LatLng(33.43, -112.01)))
    }

    @Test fun `header badge distinguishes live telemetry from estimates and hides when stale`() {
        val live = AirportWait(
            "AMS",
            listOf(Checkpoint("Hall 1", minMinutes = 10, maxMinutes = 10, status = CheckpointStatus.OPEN)),
            "lufthaven.app",
            1_000_000L,
        )
        val estimate = AirportWait(
            "DXB",
            listOf(Checkpoint("Security", minMinutes = 9, maxMinutes = 9, status = CheckpointStatus.OPEN, note = "Estimate")),
            "flightqueue.com",
            1_000_000L,
        )
        val liveWithEstPassport = AirportWait(
            "LGW",
            listOf(
                Checkpoint("Security", minMinutes = 22, maxMinutes = 22, status = CheckpointStatus.OPEN),
                Checkpoint("Passport control", kind = CheckpointKind.PASSPORT, minMinutes = 7, maxMinutes = 7, status = CheckpointStatus.OPEN, note = "Estimate"),
            ),
            "flightqueue.com",
            1_000_000L,
        )
        assertEquals(WaitBadgeKind.LIVE, waitBadgeKind(live, 1_060_000L))
        assertEquals(WaitBadgeKind.ESTIMATE, waitBadgeKind(estimate, 1_060_000L))
        assertEquals(WaitBadgeKind.LIVE, waitBadgeKind(liveWithEstPassport, 1_060_000L))
        assertEquals(WaitBadgeKind.NONE, waitBadgeKind(live, 1_000_000L + 5 * 60_000L))
        assertEquals(WaitBadgeKind.NONE, waitBadgeKind(estimate, 1_000_000L + 5 * 60_000L))
    }
}
