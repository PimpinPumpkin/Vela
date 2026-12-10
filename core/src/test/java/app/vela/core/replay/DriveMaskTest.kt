package app.vela.core.replay

import app.vela.core.data.google.PolylineCodec
import app.vela.core.model.LatLng
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The masking DriveReplayTest prints through. A made-up trip in Davis: a step onto "Example
 * Street" toward "I 80", its spoken line, a fix and an engine input. Nothing of it may come out:
 * no name, no route number, no coordinate.
 */
class DriveMaskTest {
    private val line = listOf(LatLng(38.5449, -121.7405), LatLng(38.5449, -121.7205), LatLng(38.5521, -121.7205))
    private val trip = """
        META,Drive to Example Street,1700000000000,38.5449,-121.7405,3217
        RP,${PolylineCodec.encode(line)}
        RD,2400.0,300.0,,start,source=GOOGLE_HYBRID;steps=3;named=1of1
        M,DEPART,38.5449,-121.7405,1600.0,Head east on Covell Boulevard	Covell Boulevard		120.0
        M,TURN_LEFT,38.5449,-121.7205,800.0,Turn left onto Example Street toward I 80	Example Street	I 80	60.0
        M,ARRIVE,38.5521,-121.7205,0.0,Your destination is on the right			0.0
        38.5449,-121.7405,1700000001000,90.0,12.5,0,4.0,gps,0
        N,1700000001100,f,100,38.54491,-121.74049,12.5,4.0,90.0
        S,1700000002000,In 500 feet, turn left onto Example Street toward I 80
        S,1700000003000,Take exit 72 toward Davis, then turn right at 1451 W Covell Blvd
    """.trimIndent()

    private val parsed = TripLog.parse(trip)
    private val mask = DriveMask.of(parsed.segments.flatMap { it.route.maneuvers })

    /** No part of the fixture's places, numbers or coordinates survives [out]. */
    private fun assertClean(out: String) {
        for (bad in listOf("Example", "Street", "Covell", "Boulevard", "Blvd", "Davis", "80", "72", "1451", "38.5", "121.7", "5449", "7405")) {
            assertFalse("'$bad' left in: $out", out.contains(bad))
        }
    }

    @Test fun `a step onto a made-up street toward a route number comes out masked`() {
        val turn = parsed.segments.single().route.maneuvers[1]
        val out = mask.text(turn.instruction)
        assertEquals("Turn left onto R2 toward {I 2d}", out)
        assertEquals("R2", mask.road(turn.road))
        assertEquals("{I 2d}", mask.ref(turn.ref))
        assertClean(out)
    }

    @Test fun `the spoken line keeps its phrase words and loses the names and the three digit distance`() {
        val spoken = parsed.events.filter { it.tag == "S" }.map { mask.text(it.text) }
        assertEquals("In {3d} feet, turn left onto R2 toward {I 2d}", spoken[0])
        // A name the steps never carry, an exit number and a house number.
        assertEquals("Take exit {2d} toward W, then turn right at {4d} W", spoken[1])
        spoken.forEach { assertClean(it) }
    }

    @Test fun `the opener says its compass word and tags the first road`() {
        assertEquals("Head east on R1", mask.text(parsed.segments.single().route.maneuvers[0].instruction))
    }

    @Test fun `whole lines of the file come out masked, coordinates included`() {
        for (line in trip.lines()) assertClean(mask.text(line))
        val fix = mask.text(trip.lines().first { it.startsWith("38.") })
        assertTrue(fix, fix.startsWith("{2d.4d},-{3d.4d},{13d},{2d.1d},"))
    }

    @Test fun `a short distance before a unit stays and other short numbers do not`() {
        assertEquals("In 50 feet, use the right 2 lanes", DriveMask.NONE.text("In 50 feet, use the right 2 lanes"))
        assertEquals("Continue for 1.2 miles", DriveMask.NONE.text("Continue for 1.2 miles"))
        assertEquals("At the roundabout, take the 2nd exit", DriveMask.NONE.text("At the roundabout, take the 2nd exit"))
        assertEquals("Turn left onto W", DriveMask.NONE.text("Turn left onto E 8th St"))
        assertEquals("Take exit {2dA}", DriveMask.NONE.text("Take exit 14A"))
    }

    @Test fun `a state's route number hides its state`() {
        assertEquals("{SR 3d}", DriveMask.NONE.ref("CA 113"))
        assertEquals("{US 2d E}", DriveMask.NONE.ref("US 50 E"))
        assertEquals("Keep left to stay on {SR 2d}", DriveMask.NONE.text("Keep left to stay on Highway 99"))
    }

    @Test fun `a word of another script and a compass suffix are names`() {
        assertEquals("Turn right onto W", DriveMask.NONE.text("Turn right onto Example Street North"))
        assertEquals("Turn right onto W", DriveMask.NONE.text("Turn right onto ถนนสุขุมวิท"))
    }
}
