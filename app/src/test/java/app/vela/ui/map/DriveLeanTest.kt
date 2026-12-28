package app.vela.ui.map

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DriveLeanTest {
    private val dt = 1 / 60.0
    private var now = 0L

    private fun DriveLean.drive(seconds: Double, ahead: Double = Double.NaN, on: Boolean = true, speed: (Double) -> Double): List<Double> {
        val out = ArrayList<Double>()
        var t = 0.0
        while (t < seconds) { out += step(dt, now, speed(t), ahead, Double.NaN, on); t += dt; now += 17 }
        return out
    }

    @Test fun `it trails the car under power, leads it under braking and comes back`() {
        val l = DriveLean()
        l.drive(4.0) { 10.0 }
        val power = l.drive(4.0) { 10.0 + 3.0 * it }
        assertTrue("${power.max()}", power.max() in 0.015..DriveLean.MAX * 1.05)
        assertEquals(0.0, l.drive(4.0) { 22.0 }.last(), 0.0005)
        val brakes = l.drive(3.0) { 22.0 - 4.0 * it }
        assertTrue("${brakes.min()}", brakes.min() in -DriveLean.MAX * 1.05..-0.015)
    }

    @Test fun `one bad fix does not move it`() {
        val l = DriveLean()
        val x = l.drive(6.0) { if (it in 5.0..5.02) 60.0 else 20.0 }
        assertTrue("${x.max()}", x.all { Math.abs(it) < 1e-6 })
    }

    @Test fun `still at a junction, at a crawl and switched off`() {
        for ((ahead, on, from) in listOf(Triple(0.0, true, 10.0), Triple(Double.NaN, false, 10.0), Triple(Double.NaN, true, 0.0))) {
            val l = DriveLean()
            l.drive(4.0, ahead, on) { from }
            val x = l.drive(1.2, ahead, on) { from + 3.0 * it }
            assertTrue("$ahead $on $from: ${x.max()}", x.all { Math.abs(it) < 1e-6 })
        }
    }

    @Test fun `it never steps`() {
        val l = DriveLean()
        val x = l.drive(10.0) { 10.0 + 8.0 * Math.sin(it) }
        for (i in 1 until x.size) assertTrue(Math.abs(x[i] - x[i - 1]) < 0.0012)
    }
}
