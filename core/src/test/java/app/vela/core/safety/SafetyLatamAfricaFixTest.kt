package app.vela.core.safety

import app.vela.core.model.LatLng
import java.io.ByteArrayOutputStream
import java.time.LocalDate
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Review fixes for the Latin America safety sources (REVIEW-A1-1): one test per applied point. */
class SafetyLatamAfricaFixTest {
    private fun cat(t: String) = OffenceMapper.map(t)?.category

    // Review point 1 (vehicle words; veiculo|veiculos now in VEHICLE_WORDS).
    @Test fun `spanish and portuguese vehicle spellings read as vehicle crime`() {
        assertEquals(SafetyCategory.VEHICLE, cat("robo de vehiculo"))
        assertEquals(SafetyCategory.VEHICLE, cat("roubo veiculo"))
        assertEquals(SafetyCategory.VEHICLE, cat("furto veiculos"))
        assertEquals(SafetyCategory.VEHICLE, cat("hurto de vehiculos"))
    }

    // Review point 2 (bare unauth removed; explicit "unauthorized use" kept).
    @Test fun `bare unauthorized no longer maps to vehicle crime`() {
        assertNull(cat("unauthorized entry"))
        assertNull(cat("unauthorized use of credit card"))
        assertEquals(SafetyCategory.VEHICLE, cat("unauthorized use of motor vehicle"))
        assertEquals(SafetyCategory.VEHICLE, cat("uumv"))
    }

    // Review point 3 (the pre-robbery vehicle branch is ES/PT-only with a violence guard).
    @Test fun `english robbery and assault keep priority over vehicle words`() {
        assertEquals(SafetyCategory.ROBBERY, cat("Robbery - stolen vehicle"))
        assertEquals(SafetyCategory.VIOLENCE, cat("Assault - burglary of motor vehicle"))
        assertEquals(SafetyCategory.VEHICLE, cat("theft-from-motor-vehicle"))
        assertEquals(SafetyCategory.THEFT_PERSON, cat("larceny from person in vehicle"))
    }

    // Review point 4 (rapi narrowed; weak person words need a theft word).
    @Test fun `rapid and rapist read as violence and weak person words need theft`() {
        assertEquals(SafetyCategory.VIOLENCE, cat("assault on rapid transit"))
        assertEquals(SafetyCategory.VIOLENCE, cat("rapist"))
        assertEquals(SafetyCategory.VIOLENCE, cat("lesiones a personas"))
        assertNull(cat("amenazas por telefono"))
        assertEquals(SafetyCategory.THEFT_PERSON, cat("hurto a personas"))
        assertEquals(SafetyCategory.THEFT_PERSON, cat("furto celular"))
        assertEquals(SafetyCategory.ROBBERY, cat("rapina"))
    }

    // Review point 5 (Windsor tightened south of the river; Detroit matches first).
    @Test fun `downtown detroit routes to detroit and windsor stays south of the river`() {
        assertEquals("detroit", SafetyProfiles.at(LatLng(42.3314, -83.0458))?.id)
        assertEquals("windsor", SafetyProfiles.at(LatLng(42.3149, -83.0364))?.id)
        assertTrue(SafetyProfiles.at(LatLng(42.335, -83.03))?.id != "windsor")
    }

    // Colombia test transport.
    private class FixHttp(
        val text: (url: String) -> SafetyReply? = { null },
        val binary: (url: String) -> ByteArray? = { null },
    ) : SafetyHttp {
        override suspend fun get(url: String, headers: Map<String, String>, body: String?): SafetyReply? = text(url)
        override suspend fun getBytes(url: String, headers: Map<String, String>): ByteArray? = binary(url)
    }

    private fun coBody(months: List<String>, n: Int): String =
        months.joinToString(",", "[", "]") { "{\"ym\":\"$it-01T00:00:00.000\",\"n\":\"$n\"}" }

    private val coWindow = SafetyWindow(LocalDate.of(2026, 11, 30)) // want = Nov 2025..Oct 2026

    private fun colombiaHttp(hom: String, per: String, veh: String, seen: MutableList<String>): FixHttp =
        FixHttp(text = { url ->
            seen += url
            when {
                url.contains(ColombiaSource.HOMICIDE) -> SafetyReply(200, hom)
                url.contains(ColombiaSource.HURTO_PERSONAS) -> SafetyReply(200, per)
                url.contains(ColombiaSource.HURTO_VEHICULOS) -> SafetyReply(200, veh)
                else -> null
            }
        })

    private fun fullYear(n: Int): String {
        val months = (0..11).map {
            val d = LocalDate.of(2026, 11, 30).minusMonths((it + 1).toLong())
            "%04d-%02d".format(Locale.US, d.year, d.monthValue)
        }
        return coBody(months, n)
    }

    // Review point 6 (Locale.US in ym).
    @Test fun `colombia queries stay ascii on an arabic locale and cover the wanted window`() = runBlocking {
        val prev = Locale.getDefault()
        try {
            Locale.setDefault(Locale("ar", "EG"))
            val seen = mutableListOf<String>()
            val data = ColombiaSource(SafetyFetcher(colombiaHttp(fullYear(10), fullYear(10), fullYear(10), seen)))
                .load(SafetyRequest(LatLng(4.711, -74.072), coWindow)) as AreaData
            assertTrue(seen.isNotEmpty())
            assertTrue(seen.all { u -> u.all { c -> c.code < 128 } })
            assertTrue(seen.any { it.contains("2025-11-01") })
            assertEquals("Nov 2025 to Oct 2026", data.period)
        } finally {
            Locale.setDefault(prev)
        }
    }

    // Review point 7 (query lower bound derived from the wanted window, not the
    // SafetyWindow start, so a shorter window can never silently drop months).
    @Test fun `colombia query lower bound is the first wanted month`() = runBlocking {
        val seen = mutableListOf<String>()
        val data = ColombiaSource(SafetyFetcher(colombiaHttp(fullYear(10), fullYear(10), fullYear(10), seen)))
            .load(SafetyRequest(LatLng(4.711, -74.072), coWindow)) as AreaData
        assertTrue(seen.isNotEmpty())
        assertTrue(seen.all { it.contains("2025-11-01") })
        assertEquals("Nov 2025 to Oct 2026", data.period)
    }

    // Review point 8 (per-table coverage; scaled reference; no zero for missing data).
    @Test fun `colombia partial year scales the reference and a missing table gives no data`() = runBlocking {
        val ten = (0..9).map {
            val d = LocalDate.of(2026, 11, 30).minusMonths((it + 1).toLong())
            "%04d-%02d".format(Locale.US, d.year, d.monthValue)
        } // Jan 2026..Oct 2026
        val seen = mutableListOf<String>()
        val partial = ColombiaSource(SafetyFetcher(colombiaHttp(coBody(ten, 10), coBody(ten, 10), coBody(ten, 10), seen)))
            .load(SafetyRequest(LatLng(4.711, -74.072), coWindow)) as AreaData
        assertEquals(100, partial.counts[SafetyCategory.VIOLENCE])
        assertEquals(100, partial.counts[SafetyCategory.THEFT_PERSON])
        assertEquals(100, partial.counts[SafetyCategory.VEHICLE])
        assertEquals("Jan 2026 to Oct 2026", partial.period)
        for ((c, v) in ColombiaSource.NATIONAL_PER_1000) {
            assertEquals(v * 10.0 / 12.0, partial.referencePer1000.getValue(c), 1e-9)
        }
        // One lagging table: no data, never a zero category.
        val missing = ColombiaSource(SafetyFetcher(colombiaHttp(fullYear(10), fullYear(10), "[]", mutableListOf())))
            .load(SafetyRequest(LatLng(4.711, -74.072), coWindow))
        assertNull(missing)
        // Fewer than 9 months everywhere: no data.
        val few = ten.takeLast(8)
        val short = ColombiaSource(SafetyFetcher(colombiaHttp(coBody(few, 10), coBody(few, 10), coBody(few, 10), mutableListOf())))
            .load(SafetyRequest(LatLng(4.711, -74.072), coWindow))
        assertNull(short)
    }

    // Mexico synthetic SESNSP workbook (review points 9, 10, 12).
    private fun sesnspXlsx(header: List<String>, headerMonths: List<String>, rows: List<Pair<List<String>, List<Double>>>): ByteArray {
        val dict = ArrayList<String>()
        fun idx(s: String): Int {
            val i = dict.indexOf(s)
            return if (i >= 0) i else {
                dict += s
                dict.size - 1
            }
        }
        fun esc(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
        val sb = StringBuilder()
        sb.append("""<worksheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main"><sheetData>""")
        fun row(r: Int, strs: List<String>, nums: List<Double>, monthsShared: Boolean) {
            sb.append("<row r=\"$r\">")
            val cols = ('A'..'U').toList()
            strs.forEachIndexed { i, s -> sb.append("""<c r="${cols[i]}$r" t="s"><v>${idx(s)}</v></c>""") }
            nums.forEachIndexed { i, n ->
                val num = if (n == n.toLong().toDouble()) n.toLong().toString() else n.toString()
                if (monthsShared) sb.append("""<c r="${cols[9 + i]}$r" t="s"><v>${idx(headerMonths[i])}</v></c>""")
                else sb.append("""<c r="${cols[9 + i]}$r"><v>$num</v></c>""")
            }
            sb.append("</row>")
        }
        row(1, header, List(12) { 0.0 }, monthsShared = true)
        rows.forEachIndexed { i, (s, n) -> row(i + 2, s, n, monthsShared = false) }
        sb.append("</sheetData></worksheet>")
        val shared = dict.joinToString("", """<sst xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main" count="${dict.size}" uniqueCount="${dict.size}">""", "</sst>") {
            "<si><t>${esc(it)}</t></si>"
        }
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { z ->
            z.putNextEntry(ZipEntry("xl/sharedStrings.xml"))
            z.write(shared.toByteArray(Charsets.UTF_8))
            z.closeEntry()
            z.putNextEntry(ZipEntry("xl/worksheets/sheet1.xml"))
            z.write(sb.toString().toByteArray(Charsets.UTF_8))
            z.closeEntry()
        }
        return out.toByteArray()
    }

    private fun tijuanaXlsx(): ByteArray {
        val header = listOf("Año", "Clave_Ent", "Entidad", "Cve. Municipio", "Municipio", "Tipo", "Subtipo", "X", "Modalidad")
        val months = listOf("Enero", "Febrero", "Marzo", "Abril", "Mayo", "Junio", "Julio", "Agosto", "Septiembre", "Octubre", "Noviembre", "Diciembre")
        // Unpadded "2004": the registered Tijuana code is "02004" (review point 10).
        val strs = listOf("2026", "02", "Baja California", "2004", "Tijuana", "El patrimonio", "Robo", "Robo a transeúnte en vía pública", "X")
        val nums = List(12) { if (it < 10) 1.0 else 0.0 } // Jan-Oct only
        return sesnspXlsx(header, months, List(105) { strs to nums })
    }

    // Review point 9 (header out of the sums).
    @Test fun `mexico header stays out of the sums and unpadded codes match`() = runBlocking {
        val xlsx = tijuanaXlsx()
        val http = FixHttp(
            text = { url -> if (url == MexicoSource.HISTORICO) SafetyReply(200, "<html><a href=\"${MexicoSource.FALLBACK_URL}\">x</a></html>") else null },
            binary = { if (it.endsWith(".xlsx")) xlsx else null },
        )
        val data = MexicoSource(SafetyFetcher(http)).load(SafetyRequest(LatLng(32.5, -117.0), coWindow)) as AreaData
        assertEquals("Tijuana", data.areaName)
        assertEquals(1050, data.counts[SafetyCategory.ROBBERY])
        assertEquals("Jan 2026 to Oct 2026", data.period)
        assertEquals(1050.0 / MexicoSource.MX_POP * 1000.0, data.referencePer1000.getValue(SafetyCategory.ROBBERY), 1e-9)
    }

    // Review point 10 (municipality codes compared unpadded on both sides: the
    // file's "2004" matches the registered "02004"; pre-fix this load is null).
    @Test fun `mexico unpadded municipality codes match padded registrations`() = runBlocking {
        val xlsx = tijuanaXlsx()
        val http = FixHttp(
            text = { url -> if (url == MexicoSource.HISTORICO) SafetyReply(200, "<html><a href=\"${MexicoSource.FALLBACK_URL}\">x</a></html>") else null },
            binary = { if (it.endsWith(".xlsx")) xlsx else null },
        )
        val data = MexicoSource(SafetyFetcher(http)).load(SafetyRequest(LatLng(32.5, -117.0), coWindow)) as AreaData
        assertEquals("Tijuana", data.areaName)
        assertEquals(1050, data.counts[SafetyCategory.ROBBERY])
    }

    // Review point 12 (a dead historical page still falls back to the pinned file).
    @Test fun `mexico falls back to the pinned file when the historical page is down`() = runBlocking {
        val xlsx = tijuanaXlsx()
        val http = FixHttp(
            text = { null },
            binary = { if (it.endsWith(".xlsx")) xlsx else null },
        )
        val data = MexicoSource(SafetyFetcher(http)).load(SafetyRequest(LatLng(32.5, -117.0), coWindow)) as AreaData
        assertEquals("Tijuana", data.areaName)
        assertEquals(1050, data.counts[SafetyCategory.ROBBERY])
    }

    // Review point 11 (a numeric A-I cell without t="s" reads as its raw value).
    @Test fun `xlsx cells without a shared-string marker read as raw values`() {
        val dict = listOf("2026", "02", "Baja California", "Tijuana", "El patrimonio", "Robo", "X")
        val shared = dict.joinToString("", """<sst xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main">""", "</sst>") {
            "<si><t>$it</t></si>"
        }
        // A2 and D2 carry plain numbers (no t="s"): year 2026 and code 2004.
        val sheet = """<worksheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main"><sheetData>""" +
            """<row r="1"><c r="A1" t="s"><v>0</v></c><c r="B1" t="s"><v>1</v></c><c r="C1" t="s"><v>2</v></c><c r="D1" t="s"><v>3</v></c><c r="E1" t="s"><v>3</v></c><c r="F1" t="s"><v>4</v></c><c r="G1" t="s"><v>5</v></c><c r="H1" t="s"><v>0</v></c><c r="I1" t="s"><v>6</v></c><c r="J1"><v>0</v></c></row>""" +
            """<row r="2"><c r="A2"><v>2026</v></c><c r="B2" t="s"><v>1</v></c><c r="C2" t="s"><v>2</v></c><c r="D2"><v>2004</v></c><c r="E2" t="s"><v>3</v></c><c r="F2" t="s"><v>4</v></c><c r="G2" t="s"><v>5</v></c><c r="H2" t="s"><v>0</v></c><c r="I2" t="s"><v>6</v></c><c r="J2"><v>3</v></c></row>""" +
            "</sheetData></worksheet>"
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { z ->
            z.putNextEntry(ZipEntry("xl/sharedStrings.xml"))
            z.write(shared.toByteArray(Charsets.UTF_8))
            z.closeEntry()
            z.putNextEntry(ZipEntry("xl/worksheets/sheet1.xml"))
            z.write(sheet.toByteArray(Charsets.UTF_8))
            z.closeEntry()
        }
        val rows = XlsxScan.rows(out.toByteArray()) { _, _ -> true }
        assertEquals(2, rows.size)
        assertEquals("2026", rows[1].first[0])
        assertEquals("2004", rows[1].first[3])
        assertEquals(3.0, rows[1].second[0], 1e-9)
    }
}
