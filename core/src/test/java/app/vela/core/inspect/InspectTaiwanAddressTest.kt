package app.vela.core.inspect

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

/** Taipei hygiene list: a road the map translates ("City Hall Rd") still reaches its Chinese list row (twfix-1204). */
class InspectTaiwanAddressTest {
    private val src = TaiwanHygieneSource()

    @Test fun translatedRoadReadsAsItsChineseName() {
        val a = TaiwanMatch.parse("110, Taiwan, Taipei City, Xinyi District, City Hall Rd, 45號B1")!!
        assertEquals("信義區", a.district); assertEquals("45", a.number); assertEquals("市府路", a.road)
        assertNull(a.roadKey)
    }

    @Test fun englishAddressMatchesTheChineseListRow() {
        InspectionMatcher.lastMatch = null
        val r = runBlocking { src.lookup("鼎泰豐 台北101店", "No. 45, City Hall Rd, Xinyi District, Taipei City, Taiwan 110, 45號B1", 25.034, 121.565) }
        assertNotNull(r)
        assertEquals("CERTIFIED", r!!.kind)
    }

    @Test fun anotherNumberOnTheSameRoadGetsNothing() {
        assertNull(runBlocking { src.lookup("鼎泰豐 台北101店", "110, Taiwan, Taipei City, Xinyi District, City Hall Rd, 99號B1", 25.034, 121.565) })
    }

    @Test fun romanizedRoadsStillUseTheirReadings() {
        assertEquals("songshou", TaiwanMatch.parse("110, Taiwan, Taipei City, Xinyi District, Songshou Rd, 12號")!!.roadKey)
    }
}
