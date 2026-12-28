package app.vela.ui.map

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GoogleNameSizesTest {
    private fun plain(e: Any?): Any? = when (e) { is Array<*> -> e.map(::plain); is Number -> e.toFloat(); else -> e }
    private fun at(curve: List<*>, zoom: Float): Any? = curve[curve.indexOf(zoom) + 1]

    @Test fun `zoom stands only at the top of every size`() {
        for (e in listOf(GoogleNameSizes.town(), GoogleNameSizes.hood(), GoogleNameSizes.city(), GoogleNameSizes.capital())) {
            val a = plain(e.toArray()) as List<*>
            assertEquals("interpolate", a[0])
            assertEquals(listOf("zoom"), a[2])
            assertFalse(a.drop(3).toString().contains("zoom"))
        }
    }

    /** The size a city of [rank] has at a zoom stop: the step's value under the last bound not over the rank. */
    private fun city(zoom: Float, rank: Int): Any? {
        val step = at(plain(GoogleNameSizes.city().toArray()) as List<*>, zoom) as List<*>
        var size = step[2]
        for (i in 3 until step.size step 2) if (rank >= step[i] as Float) size = step[i + 1]
        return size
    }

    @Test fun `a city's size goes by its rank and the zoom`() {
        assertEquals(listOf(18f, 18f, 15f, 12f, 12f), listOf(3, 4, 5, 6, 10).map { city(7f, it) })
        assertEquals(listOf(26f, 15.7f, 15.5f, 12f), listOf(1, 4, 5, 12).map { city(10f, it) })
        assertEquals("a large city keeps its size from Google's zoom 11 to 13", listOf(26f, 26f), listOf(city(10f, 3), city(12f, 3)))
        assertEquals(27f, at(plain(GoogleNameSizes.capital().toArray()) as List<*>, 10f))
    }

    @Test fun `a ring's name starts beside it, whatever its size`() {
        for (sp in listOf(12f, 26f)) {
            val (x, y) = CityRings.offset(6.9f, sp)
            assertEquals(6.9f / 2 + 4f, x * sp, 0.001f)
            assertEquals(0.8f, y * sp, 0.001f)
        }
    }

    @Test fun `of two towns off Google's tiles the larger is placed first`() {
        assertTrue("near: by size, whatever the rank", GooglePlaceLayers.townOrder(3, 16.21, false) < GooglePlaceLayers.townOrder(5, 16.277, false))
        assertTrue("far: the one Google shows from further out", GooglePlaceLayers.townOrder(3, 14.266, true) < GooglePlaceLayers.townOrder(10, 12.166, true))
    }

    @Test fun `at Google's zoom 11 a town is 12 and a neighborhood 9`() {
        assertEquals(12f, at(plain(GoogleNameSizes.town().toArray()) as List<*>, 10f))
        assertEquals(8.9f, at(plain(GoogleNameSizes.hood().toArray()) as List<*>, 10f))
    }
}
