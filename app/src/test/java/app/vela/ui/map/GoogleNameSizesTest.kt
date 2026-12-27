package app.vela.ui.map

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class GoogleNameSizesTest {
    private fun plain(e: Any?): Any? = when (e) { is Array<*> -> e.map(::plain); is Number -> e.toFloat(); else -> e }
    private fun at(curve: List<*>, zoom: Float): Any? = curve[curve.indexOf(zoom) + 1]

    @Test fun `zoom stands only at the top of every size`() {
        for (e in listOf(GoogleNameSizes.town(), GoogleNameSizes.hood())) {
            val a = plain(e.toArray()) as List<*>
            assertEquals("interpolate", a[0])
            assertEquals(listOf("zoom"), a[2])
            assertFalse(a.drop(3).toString().contains("zoom"))
        }
    }

    @Test fun `at Google's zoom 11 a town is 12 and a neighborhood 9`() {
        assertEquals(12f, at(plain(GoogleNameSizes.town().toArray()) as List<*>, 10f))
        assertEquals(8.9f, at(plain(GoogleNameSizes.hood().toArray()) as List<*>, 10f))
    }
}
