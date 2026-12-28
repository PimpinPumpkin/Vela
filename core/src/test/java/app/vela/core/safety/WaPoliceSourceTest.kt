package app.vela.core.safety

import app.vela.core.model.LatLng
import java.io.ByteArrayOutputStream
import java.time.LocalDate
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Western Australia read from the state's workbook. The workbook here is made in the test, with invented figures. */
class WaPoliceSourceTest {
    private val heads = listOf(
        "Month and Year", "Homicide Total", "Recent Sexual Offence Total", "Historical Sexual Offence Total", "Assault (Family) Total",
        "Assault (Non-Family) Total", "Robbery Total", "Stealing of Motor Vehicle", "Stealing Total", "Stealing From Motor Vehicle (Contents or Parts)",
    )

    /** Fourteen months ending September 2026. In the newest twelve each column counts its own number; the two before count 1,000. */
    private fun sheet(times: Int, drop: Int = 0): String {
        val rows = StringBuilder("<row r=\"8\">" + heads.indices.joinToString("") { "<c r=\"${'A' + it}8\" t=\"s\"><v>$it</v></c>" } + "</row>")
        for (m in 0 until 14 - drop) {
            val day = LocalDate.of(2025, 8, 1).plusMonths(m.toLong()).toEpochDay() - LocalDate.of(1899, 12, 30).toEpochDay()
            rows.append("<row r=\"${9 + m}\"><c r=\"A${9 + m}\"><v>$day</v></c>")
            for (c in 1 until heads.size) rows.append("<c r=\"${'A' + c}${9 + m}\"><v>${if (m < 2) 1000 else c * times}</v></c>")
            rows.append("</row>")
        }
        return "<worksheet><sheetData>$rows</sheetData></worksheet>"
    }

    private fun workbook(districts: List<String> = WaPoliceSource.RESIDENTS.keys.toList(), short: String? = null): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { z ->
            fun put(name: String, body: String) { z.putNextEntry(ZipEntry(name)); z.write(body.toByteArray()); z.closeEntry() }
            put("xl/workbook.xml", "<workbook><sheets><sheet name=\"Contents\" sheetId=\"1\" r:id=\"rId99\"/>" +
                districts.mapIndexed { i, d -> "<sheet name=\"${d.lowercase()} District\" sheetId=\"${i + 2}\" r:id=\"rId$i\"/>" }.joinToString("") + "</sheets></workbook>")
            put("xl/_rels/workbook.xml.rels", "<Relationships>" + districts.indices.joinToString("") { "<Relationship Target=\"worksheets/sheet$it.xml\" Id=\"rId$it\"/>" } + "</Relationships>")
            districts.forEachIndexed { i, d -> put("xl/worksheets/sheet$i.xml", sheet(if (d == "PERTH") 2 else 1, if (d == short) 1 else 0)) }
            put("xl/sharedStrings.xml", "<sst>" + heads.joinToString("") { "<si><t>$it</t></si>" } + "</sst>")
        }
        return out.toByteArray()
    }

    private class Site(val book: ByteArray?, val district: String) : SafetyHttp {
        val asked = ArrayList<String>()
        override suspend fun get(url: String, headers: Map<String, String>, body: String?): SafetyReply? {
            asked += url
            return SafetyReply(200, if (district.isEmpty()) """{"features":[]}""" else """{"features":[{"attributes":{"district":"$district"}}]}""")
        }
        override suspend fun getBytes(url: String, headers: Map<String, String>): ByteArray? { asked += url; return book }
    }

    private fun req(lat: Double, lng: Double) = SafetyRequest(LatLng(lat, lng), SafetyWindow(LocalDate.of(2026, 12, 1)))

    @Test fun `the newest twelve months of the place's district are read and the workbook is read once`() = runBlocking {
        val site = Site(workbook(), " PERTH")
        val src = WaPoliceSource(SafetyFetcher(site))
        val d = src.load(req(-31.9505, 115.8605)) as AreaData
        assertEquals("Perth District", d.areaName)
        assertEquals("Oct 2025 to Sep 2026", d.period)
        // Twice the column number, twelve months: homicide 1, recent sexual 2, family 4 and other assault 5; the historical column is not counted.
        assertEquals(12 * 2 * (1 + 2 + 4 + 5), d.counts[SafetyCategory.VIOLENCE])
        assertEquals(12 * 2 * 6, d.counts[SafetyCategory.ROBBERY])
        assertEquals(12 * 2 * (7 + 9), d.counts[SafetyCategory.VEHICLE])
        assertEquals(12 * 2 * (8 + 7), d.counts[SafetyCategory.THEFT_PERSON])
        assertTrue(d.generalTheft)
        assertEquals((14 + 2) * 12 * 6 * 1000.0 / WaPoliceSource.RESIDENTS.values.sum(), d.referencePer1000[SafetyCategory.ROBBERY]!!, 1e-9)
        assertNotNull(src.load(req(-31.96, 115.87)))
        assertEquals(1, site.asked.count { it == WaPoliceSource.WORKBOOK })
    }

    @Test fun `outside the districts nothing is downloaded`() = runBlocking {
        val site = Site(workbook(), "")
        assertNull(WaPoliceSource(SafetyFetcher(site)).load(req(-31.0, 128.9)))
        assertEquals(1, site.asked.size)
    }

    @Test fun `a changed or broken workbook is no data`() = runBlocking {
        val src = WaPoliceSource(SafetyFetcher(Site(null, "PERTH")))
        assertNull(src.load(req(-31.9505, 115.8605)))
        assertNull(src.parse(ByteArray(10)))
        assertNull(src.parse(workbook(WaPoliceSource.RESIDENTS.keys.drop(1))))
        assertNull(src.parse(workbook(short = "PERTH"))) // one district ends a month early
    }

    @Test fun `perth and kununurra are routed here and adelaide is not`() {
        assertEquals("au-wa", SafetyProfiles.at(LatLng(-31.9505, 115.8605))?.id)
        assertEquals("au-wa", SafetyProfiles.at(LatLng(-15.7783, 128.7439))?.id)
        assertEquals("au-sa", SafetyProfiles.at(LatLng(-34.9285, 138.6007))?.id)
    }
}
