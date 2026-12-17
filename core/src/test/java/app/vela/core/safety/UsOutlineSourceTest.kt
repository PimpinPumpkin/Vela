package app.vela.core.safety

import app.vela.core.model.LatLng
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The city boundary under a close view's US figure. */
class UsOutlineSourceTest {
    private val davis = SafetyUsLocal.at(LatLng(38.5449, -121.7405))!!

    @Test fun `the city is asked once by name inside its own area and its rings come back as lat lng pairs`() = runBlocking {
        val http = FakeHttp { ok("""[{"geojson":{"type":"MultiPolygon","coordinates":[[[[-121.7,38.5],[-121.6,38.5],[-121.6,38.6]]],[[[-121.8,38.5],[-121.7,38.5],[-121.7,38.6],[-121.8,38.6]]]]}}]""") }
        val src = UsOutlineSource(SafetyFetcher(http))
        val rings = src.rings(davis)
        assertEquals(2, rings.size)
        assertArrayEquals(doubleArrayOf(38.5, -121.8, 38.5, -121.7, 38.6, -121.7, 38.6, -121.8), rings[0], 1e-9)
        src.rings(davis)
        val url = http.urls.single()
        assertTrue(url, url.contains("&q=Davis") && url.contains("&bounded=1") && url.contains("featureType=city"))
    }

    @Test fun `a point, a broken reply and no reply are no outline`() = runBlocking {
        val src = UsOutlineSource(SafetyFetcher(FakeHttp { null }))
        assertTrue(src.rings(davis).isEmpty())
        assertTrue(src.parse("""[{"geojson":{"type":"Point","coordinates":[1,2]}}]""").isEmpty())
        assertTrue(src.parse("[]").isEmpty())
        assertTrue(src.parse("<html>").isEmpty())
    }
}
