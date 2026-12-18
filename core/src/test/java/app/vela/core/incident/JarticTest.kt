package app.vela.core.incident

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** JARTIC two-step fetch helpers: batch pointer, URL shape, and view-to-area mapping. */
class JarticTest {
    @Test fun tokyoViewNeedsTokyoPrefectureAndMetroAreas() {
        val got = Jartic.areasFor(IncidentBox(35.6, 139.6, 35.8, 139.9))
        assertTrue(got.contains("R13"))
        assertTrue(got.contains("C01"))
        assertTrue(got.size <= Jartic.maxAreas)
    }

    @Test fun hokkaidoViewNeedsHokkaidoBlockAndPrefecture() {
        val got = Jartic.areasFor(IncidentBox(42.8, 141.0, 43.2, 141.8))
        assertTrue(got.contains("R01"))
        assertTrue(got.contains("A01"))
    }

    @Test fun viewOutsideJapanNeedsNothing() {
        assertTrue(Jartic.areasFor(IncidentBox(38.4, -122.0, 38.6, -121.6)).isEmpty())
        assertTrue(!Jartic.japanBox.intersects(IncidentBox(38.4, -122.0, 38.6, -121.6)))
    }

    @Test fun japanBoxCoversTokyoAndKanagawa() {
        assertTrue(Jartic.japanBox.intersects(IncidentBox(35.6, 139.6, 35.8, 139.9)))
        assertTrue(Jartic.japanBox.intersects(IncidentBox(35.2, 139.1, 35.6, 139.7)))
    }

    @Test fun batchPointerParsesAndMalformedGivesNull() {
        assertEquals("202611301532", Jartic.parseBatch("{\"target\":\"202611301532\"}"))
        assertNull(Jartic.parseBatch("{}"))
        assertNull(Jartic.parseBatch(""))
        assertNull(Jartic.parseBatch("{\"target\":123}"))
        assertNull(Jartic.parseBatch("{\"target\":\"abc\"}"))
    }

    @Test fun areaUrlShape() {
        assertEquals(
            "https://www.jartic.or.jp/d/traffic_info/r1/202611301532/d/301/R14.json",
            Jartic.areaUrl("202611301532", "R14"),
        )
    }
}
