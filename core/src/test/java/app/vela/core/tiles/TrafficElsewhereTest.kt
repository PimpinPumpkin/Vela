package app.vela.core.tiles

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

/** Traffic colors for countries the usual pictures leave empty: where another map's grid lies, and Hong Kong's speeds (a recorded reply cut to a few rows). */
class TrafficElsewhereTest {
    private fun res(name: String) = checkNotNull(javaClass.getResource("/source/$name")) { name }.readText()

    @Test fun `a traffic picture of another grid is laid on the web's`() {
        fun off(z: Int, x: Int, y: Int) = TrafficElsewhere.siteFor(z, x, y)?.let { s -> s.corner(z, x, y).let { (px, py) -> "${s.switch} ${px - x * 256} ${py - y * 256}" } }
        assertEquals("amap 73 -21", off(14, 13490, 6207)) // Beijing; both fitted against OpenStreetMap's own picture
        assertEquals("yandex 0 3699", off(14, 9903, 5122)) // Moscow
        assertNull(off(14, 2636, 6271)) // Davis
    }

    @Test fun `Hong Kong's speeds color its roads, and an old or cut reply none`() {
        val xml = res("live/hk_speeds.xml"); val at = Instant.parse("2026-12-22T23:45:00Z").toEpochMilli()
        val s = checkNotNull(HongKongSpeeds.speeds(xml, at))
        assertNull(HongKongSpeeds.speeds(xml, at + 1_800_000L))
        assertNull(HongKongSpeeds.speeds(xml.take(xml.length / 2), at))
        assertNull(HongKongSpeeds.speeds(res("wall_cloudflare.html"), at))
        assertTrue(HongKongSpeeds.covers(12, 3347, 1787) && !HongKongSpeeds.covers(12, 3347, 1792))
        fun colors(speed: Double) = HongKongSpeeds.paint(12, 3347, 1787, s.mapValues { speed }).filter { it.toInt() != 0 }.map { it.toInt() }.toSet()
        assertEquals(setOf(1), colors(80.0)); assertEquals(setOf(1, 2), colors(30.0)); assertEquals(setOf(3), colors(10.0))
        assertTrue(HongKongSpeeds.paint(12, 3347, 1787, emptyMap()).all { it.toInt() == 0 })
    }
}
