package app.vela.core.safety

import app.vela.core.model.LatLng
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

/** Taiwan safety rows: the land survey lookup answers XML or JSON, and every Taipei and New Taipei district has a row (twfix-1204). */
class TaiwanTownshipLookupTest {
    private val xml = "<townVillageItem><ctyName>臺北市</ctyName><townName>信義區</townName></townVillageItem>"
    private val json = "{\"ctyCode\":\"A\",\"ctyName\":\"臺北市\",\"officeCode\":\"AD\",\"townCode\":\"A17\",\"townName\":\"信義區\"}"

    private class Http(val body: String) : SafetyHttp {
        override suspend fun get(url: String, headers: Map<String, String>, body: String?) = SafetyReply(200, this.body)
    }

    private fun load(body: String): SafetyData? = runBlocking {
        val s = WorldAreaSources.all(SafetyFetcher(Http(body))).first { it.id == "tw-township" }
        s.load(SafetyRequest(LatLng(25.033, 121.5654), SafetyWindow(LocalDate.of(2026, 12, 1))))
    }

    @Test fun jsonReplyGivesTheSameRowAsXml() {
        val a = load(xml) as AreaData
        val b = load(json) as AreaData
        assertEquals("Xinyi District, Taipei City", b.areaName)
        assertEquals(a.areaName, b.areaName)
    }

    @Test fun oldCharacterVariantStillFindsTheRow() {
        assertNotNull(load(json.replace("臺北市", "台北市")))
    }

    @Test fun everyTaipeiAndNewTaipeiDistrictHasARow() {
        val t = AreaTables.load("tw_townships.json")
        val taipei = t.rows.keys.filter { it.startsWith("臺北市") }
        val newTaipei = t.rows.keys.filter { it.startsWith("新北市") }
        assertEquals(12, taipei.size)
        assertEquals(29, newTaipei.size)
        assertTrue(taipei.all { t.rows.getValue(it).robbery != null })
    }
}
