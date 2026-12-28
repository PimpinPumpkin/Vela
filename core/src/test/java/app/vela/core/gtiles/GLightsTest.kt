package app.vela.core.gtiles

import app.vela.core.model.LatLng
import org.junit.Assert.assertEquals
import org.junit.Test

class GLightsTest {
    private fun mark(at: IntArray, letters: Int = 17164, text: String = "", type: IntArray = intArrayOf()) =
        GName(type, 7864, 1, listOf(GText(text, letters)), emptyList(), at, null, null, null)

    @Test fun `a wordless mark in the lights' letter style is a light, at its own point`() {
        val names = listOf(mark(intArrayOf(512, 512)), mark(intArrayOf(9, 9), letters = 11896), mark(intArrayOf(9, 9), text = "A"),
            mark(intArrayOf(9, 9), type = intArrayOf(0, 1)), mark(intArrayOf(1024, 9)), mark(intArrayOf(-1, 9)))
        val got = GLights.of(GTile(1, 1, 0, 1024, emptyList(), emptyList(), names))
        assertEquals("the neighbor has what lies past the border", 1, got.size)
        assertEquals(90.0, got[0].lng, 1e-9)
        assertEquals(66.513, got[0].lat, 1e-3)
    }

    @Test fun `Google's lights take the place of ours where its tile is known`() {
        val google = LatLng(38.54, -121.74); val twin = LatLng(38.54001, -121.74)
        val ours = LatLng(38.5402, -121.74) // 22 m off, the middle of the junction's arms
        val far = LatLng(38.55, -121.74)
        assertEquals(listOf(google), GLights.settle(listOf(ours, far), listOf(google, twin)) { true })
        assertEquals("no tile there: ours stays", listOf(google, far), GLights.settle(listOf(ours, far), listOf(google)) { false })
        assertEquals("a known tile without a light shows none", emptyList<LatLng>(), GLights.settle(listOf(ours), emptyList()) { true })
    }
}
