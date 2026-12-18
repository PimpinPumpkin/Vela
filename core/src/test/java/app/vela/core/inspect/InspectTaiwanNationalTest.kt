package app.vela.core.inspect

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Taiwan national FDA food service hygiene grading (tw-fda-hygiene, 114/2025 and 113/2024 rounds across all 20 counties
 * and cities outside Taipei City). Runs against the bundled bulk_tw_fda.tsv.gz asset with no network.
 */
class InspectTaiwanNationalTest {
    private val src = TaiwanNationalHygieneSource()

    @Test fun bundledAssetCoversTwentyCountiesAndCitiesOutsideTaipei() {
        assertTrue("expected >8000 rows, got ${src.size()}", src.size() > 8000)
        val lines = java.util.zip.GZIPInputStream(TaiwanNationalHygieneSource::class.java.getResourceAsStream(TaiwanNationalHygieneSource.RESOURCE)!!)
            .bufferedReader(Charsets.UTF_8).readLines()
        assertTrue(lines.first().startsWith("# Taiwan FDA"))
        val rows = lines.drop(1).filter { it.isNotEmpty() }.map { it.split('\t') }
        assertTrue(rows.all { it.size == 12 && it[2] in setOf("1", "2") && it[3] != "台北市" && it[11] in setOf("2024", "2025") })
        val cities = rows.map { it[3] }.toSet()
        assertTrue("cities=$cities", cities.size >= 18)
        assertTrue("新北市" in cities && "台中市" in cities && "高雄市" in cities && "台南市" in cities && "桃園市" in cities)
    }

    @Test fun matchesChineseAndEnglishAddressesOutsideTaipei() {
        // New Taipei City (Banqiao): Chinese and English map address shapes
        val rZh = runBlocking { src.lookup("MO-MO-PARADISE-板橋大遠百牧場", "新北市板橋區新站路28號7樓", 25.013, 121.467) }!!
        assertEquals("CERTIFIED", rZh.kind)
        assertEquals(InspectionStatus.PASS, rZh.status)
        assertTrue(rZh.headline, rZh.headline.startsWith("Hygiene grade: Excellent"))
        assertFalse("English only: ${rZh.headline}", rZh.headline.any { it in '\u4e00'..'\u9fff' })

        val rEn = runBlocking { src.lookup("MO-MO-PARADISE", "220, Taiwan, New Taipei City, Banqiao District, Xinzhan Rd, 28號7樓", 25.013, 121.467) }!!
        assertEquals(rZh.headline, rEn.headline)

        // Nantou County (county seat "Nantou City" + numeral road "Sanhe 1st Rd" + "No. 22" without 號)
        val rNantou = runBlocking { src.lookup("日宸飲品烘焙", "No. 22, Sanhe 1st Rd, Nantou City, Nantou County, Taiwan 540", 23.91, 120.68) }!!
        assertEquals("CERTIFIED", rNantou.kind)
        assertTrue(rNantou.headline.startsWith("Hygiene grade: Excellent"))

        // Parenthesized trade brand at exact address
        val rParen = runBlocking { src.lookup("黑丸嫩仙草", "南投縣南投市三和二路80號", 23.91, 120.68) }!!
        assertEquals("CERTIFIED", rParen.kind)
    }

    @Test fun rejectsWrongAddressNeighborAndTaipeiCity() {
        // Neighbor in the same Banqiao mall tower gets nothing
        assertNull(runBlocking { src.lookup("Unlisted Noodle Shop", "新北市板橋區新站路28號7樓", 25.013, 121.467) })
        // Wrong house number gets nothing
        assertNull(runBlocking { src.lookup("MO-MO-PARADISE", "新北市板橋區新站路99號", 25.013, 121.467) })
        // Taipei City is excluded here and handled by tw-taipei-hygiene
        assertNull(TaiwanNationalMatch.parse("110, Taiwan, Taipei City, Xinyi District, Songshou Rd, 22號"))
        assertNull(TaiwanNationalMatch.parse("台北市信義區松壽路22號"))
        // Catalog contains both tw-taipei-hygiene (first) and tw-fda-hygiene (second)
        val ids = FoodInspections.all(app.vela.core.safety.SafetyFetcher(app.vela.core.safety.SafetyHttp { _, _, _ -> null }), OkInspectionHttp()).map { it.id }
        assertTrue(ids.indexOf("tw-taipei-hygiene") in 0 until ids.indexOf("tw-fda-hygiene"))
    }
}
