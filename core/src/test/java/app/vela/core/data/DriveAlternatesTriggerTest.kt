package app.vela.core.data

import app.vela.core.model.LatLng
import app.vela.core.model.TravelMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** When a drive plan asks the open Valhalla for driving alternates. */
class DriveAlternatesTriggerTest {
    private fun wants(mode: TravelMode = TravelMode.DRIVE, offered: Int = 1, stops: Boolean = false, avoid: Boolean = false, urgent: Boolean = false) =
        ValhallaRouter.wantsDriveAlternates(mode, offered, stops, avoid, urgent)

    @Test fun `one drive route asks for alternates`() = assertTrue(wants())

    @Test fun `a trip that already has alternates is left alone`() {
        assertFalse(wants(offered = 2))
        assertFalse(wants(offered = 4))
    }

    @Test fun `nothing offered at all is not a Valhalla job`() = assertFalse(wants(offered = 0))

    @Test fun `only driving, never stops, avoid or a reroute`() {
        assertFalse(wants(mode = TravelMode.WALK))
        assertFalse(wants(mode = TravelMode.BICYCLE))
        assertFalse(wants(stops = true))
        assertFalse(wants(avoid = true))
        assertFalse(wants(urgent = true))
    }

    @Test fun `request body is auto costing with two alternates`() {
        val body = ValhallaRouter.driveBody(LatLng(37.77, -122.42), LatLng(37.80, -122.27))
        assertTrue(body.contains("\"costing\":\"auto\""))
        assertTrue(body.contains("\"alternates\":2"))
        assertEquals(2, Regex("\"lat\"").findAll(body).count())
    }

    @Test fun `a drive reply keeps the time of the ramp steps it folds`() {
        // An invented reply: a freeway step, an exit ramp and the step after it, which consolidateExits folds
        // into the ramp by distance. The route must still take the whole 302 s the steps add up to.
        val text = javaClass.getResourceAsStream("/valhalla/drive_ramp_fold.json")!!.reader().readText()
        val r = ValhallaRouter.parse(text).single()
        assertEquals(302.0, r.durationSeconds, 2.0)
        assertEquals(1600.0, r.distanceMeters, 5.0)
    }
}
