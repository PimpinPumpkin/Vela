package app.vela.core.nav

import app.vela.core.data.TrafficControl
import app.vela.core.model.LatLng
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.roundToInt

class DriveLightsTest {
    // A straight road north through Davis with a light every 104 m, 18 of them, as dense as the street Google was filmed on.
    private val step = 104.0 / 111_320.0
    private val road = listOf(LatLng(38.5400, -121.7400), LatLng(38.5400 + 20 * step, -121.7400))
    private fun light(k: Int, offLng: Double = 0.0) = TrafficControl(LatLng(38.5400 + k * step, -121.7400 + offLng), TrafficControl.Kind.SIGNAL)
    private val lights = (1..18).map { light(it) }
    private val stop = TrafficControl(LatLng(38.5400 + 2 * step, -121.7400), TrafficControl.Kind.STOP)

    private fun shown(at: Double, controls: List<TrafficControl> = lights): List<Int> {
        val on = DriveLights.onRoute(road, controls)
        return DriveLights.drawn(controls, on, DriveLights.behind(on, at)).filter { it.kind == TrafficControl.Kind.SIGNAL }
            .map { ((it.loc.lat - 38.5400) / step).roundToInt() }
    }

    @Test fun `a drive draws the next three lights and a new one as one goes`() {
        assertEquals(listOf(1, 2, 3), shown(0.0))
        assertEquals(listOf(1, 2, 3), shown(90.0))
        assertEquals("gone just before the car is on it", listOf(2, 3, 4), shown(96.0))
        assertEquals("the last ones", listOf(17, 18), shown(16.5 * 104.0))
        assertTrue(shown(3_000.0).isEmpty())
    }

    @Test fun `lights beside the route are not counted and the order of the data does not matter`() {
        val cross = light(2, offLng = 0.0008) // about 70 m up a cross street
        assertEquals(listOf(1, 2, 3), shown(0.0, (lights + cross).reversed()))
    }

    @Test fun `signs stay as they are`() {
        val on = DriveLights.onRoute(road, lights + stop)
        val drawn = DriveLights.drawn(lights + stop, on, DriveLights.behind(on, 1_000.0))
        assertEquals(listOf(stop), drawn.filter { it.kind == TrafficControl.Kind.STOP })
        assertEquals(DriveLights.AHEAD + 1, drawn.size)
    }
}
