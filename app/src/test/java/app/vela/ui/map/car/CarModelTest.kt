package app.vela.ui.map.car

import app.vela.ui.PuckStyle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** The two car models that ship: their size, their lamps, wheels that turn on their own centers, and the still. */
class CarModelTest {
    private fun load(asset: String) = CarModel.parse(listOf("src/main/assets/$asset", "app/src/main/assets/$asset").map(::File).first { it.exists() }.readBytes())
    private val hatchback = load(CarModel.HATCHBACK)
    private val coupe = load(CarModel.COUPE)

    @Test fun theyAreTheSizeOfRealCarsWithEveryLamp() {
        assertEquals(4.1f, hatchback.length, 0.1f)
        assertEquals(4.71f, coupe.length, 0.05f)
        for (m in listOf(hatchback, coupe)) {
            val materials = m.parts.map { it.material }.toSet()
            assertTrue(materials.containsAll(listOf(CarModel.PAINT, CarModel.TIRE, CarModel.HEAD_L, CarModel.HEAD_R, CarModel.TAIL_L, CarModel.TAIL_R)))
            assertTrue("every material has a color", materials.all { it in CarRenderer.MATERIALS.indices })
            assertTrue(m.parts.sumOf { it.indexCount } / 3 < 50_000)
            assertTrue("headlights at the front, tail lamps at the back", m.lamps.any { it.material == CarModel.HEAD_L && it.y > 1f } && m.lamps.any { it.material == CarModel.TAIL_L && it.y < -1f })
        }
    }

    @Test fun theCoupesWheelsTurnOnTheirOwnAxles() {
        assertFalse(hatchback.stampedWheels)
        assertTrue(coupe.stampedWheels)
        assertEquals(0.377f, coupe.wheels.tireR, 0.01f)
        assertEquals(2.79f, coupe.wheels.wheelbase, 0.03f)
        assertTrue(coupe.wheels.rearTrackHalf > coupe.wheels.trackHalf)
    }

    /** Lettering would be a small loose piece of trim on a wheel; the only bright pieces left there are the nuts by the hub. */
    @Test fun nothingBrightIsLeftOnTheSpokes() {
        val w = coupe.wheels
        for (p in coupe.parts.filter { it.material == CarModel.RED_TRIM || it.material == CarModel.WHITE }) {
            for (i in p.firstIndex until p.firstIndex + p.indexCount) {
                val o = coupe.index(i) * CarModel.STRIDE
                val y = coupe.vertices.getFloat(o + 4); val z = coupe.vertices.getFloat(o + 8)
                val off = listOf(w.frontY, w.rearY).minOf { Math.hypot((y - it).toDouble(), (z - w.centerZ).toDouble()) }
                assertTrue("a red or white piece $off m from a hub", coupe.vertices.get(o + 15).toInt() == 0 || off > w.tireR)
            }
        }
    }

    @Test fun aStillFillsItsMiddleAndLeavesTheCornersClear() {
        for (m in listOf(hatchback, coupe)) {
            val px = CarStill.render(m, CarPaint.of("blue"), 96, 25f, 50f)
            assertEquals(0, px[0])
            assertEquals(0, px[96 * 96 - 1])
            assertEquals(0xFF, px[48 * 96 + 48] ushr 24)
            assertTrue(px.count { it != 0 } > 96 * 96 / 6)
        }
    }

    @Test fun everyColorHasAPaintAndOnlyTheTwoCarsHaveAModel() {
        val all = PuckStyle.CAR_COLORS + PuckStyle.PEARL_COLORS
        assertEquals(all.size, all.map { CarPaint.of(it) }.toSet().size)
        assertNotNull(PuckStyle.detailedCar(PuckStyle.SHAPE_COUPE))
        assertNull(PuckStyle.detailedCar(PuckStyle.SHAPE_CAR))
    }
}
