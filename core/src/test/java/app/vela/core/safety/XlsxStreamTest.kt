package app.vela.core.safety

import app.vela.core.model.LatLng
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.time.LocalDate
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The streaming xlsx reader behind the Mexico source: the national SESNSP sheet is about 125 MB of XML, so it is
 * read one row at a time with hard caps, never as one String under a regex (that grew the app past 2 GB native).
 */
class XlsxStreamTest {
    private class CountingHttp(val text: (String) -> SafetyReply?, val binary: (String) -> ByteArray?) : SafetyHttp {
        var binaryCalls = 0
        override suspend fun get(url: String, headers: Map<String, String>, body: String?): SafetyReply? = text(url)
        override suspend fun getBytes(url: String, headers: Map<String, String>): ByteArray? {
            binaryCalls++
            return binary(url)
        }
    }

    /** One read returns at most [step] bytes, so rows and tags straddle read boundaries. */
    private class Trickle(bytes: ByteArray, val step: Int) : InputStream() {
        private val src = ByteArrayInputStream(bytes)
        override fun read(): Int = src.read()
        override fun read(b: ByteArray, off: Int, len: Int): Int = src.read(b, off, minOf(len, step))
    }

    private fun zip(shared: String, sheet: String): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { z ->
            z.putNextEntry(ZipEntry("xl/sharedStrings.xml"))
            z.write(shared.toByteArray(Charsets.UTF_8))
            z.closeEntry()
            z.putNextEntry(ZipEntry("xl/worksheets/sheet1.xml"))
            z.write(sheet.toByteArray(Charsets.UTF_8))
            z.closeEntry()
        }
        return out.toByteArray()
    }

    /**
     * A workbook in the real SESNSP layout: `r` on the row and on the FIRST cell only, styles on some cells, the
     * year and municipality code as plain numbers, the months as numbers after the nine string columns.
     */
    private fun realLayoutXlsx(rows: Int): ByteArray {
        val dict = listOf(
            "Año", "Clave_Ent", "Entidad", "Cve. Municipio", "Municipio", "Bien jurídico afectado", "Tipo de delito",
            "Subtipo de delito", "Modalidad", "Enero", "Febrero", "Marzo", "Abril", "Mayo", "Junio", "Julio", "Agosto",
            "Septiembre", "Octubre", "Noviembre", "Diciembre",
            "02", "Baja California", "Tijuana", "El patrimonio", "Robo", "Robo a transeúnte en vía pública", "Con violencia",
            "Fraude",
        )
        val shared = dict.joinToString("", "<sst>", "</sst>") { "<si><t>$it</t></si>" }
        val sb = StringBuilder("""<?xml version="1.0"?><worksheet><sheetData>""")
        sb.append("""<row r="1" spans="1:21" ht="15">""")
        sb.append("""<c r="A1" s="2" t="s"><v>0</v></c>""")
        for (i in 1..20) sb.append("""<c s="2" t="s"><v>$i</v></c>""")
        sb.append("</row>")
        for (r in 2..rows + 1) {
            // Every other row is an untracked type (fraud) so the keep filter has something to drop.
            val subtipo = if (r % 2 == 0) 26 else 28
            sb.append("""<row r="$r" spans="1:21" ht="15"><c r="A$r"><v>2026</v></c><c s="1" t="s"><v>21</v></c><c t="s"><v>22</v></c>""")
            sb.append("""<c><v>2004</v></c><c t="s"><v>23</v></c><c t="s"><v>24</v></c><c t="s"><v>25</v></c><c t="s"><v>$subtipo</v></c><c t="s"><v>27</v></c>""")
            for (m in 0 until 12) sb.append("<c><v>${if (m < 10) 1 else 0}</v></c>")
            sb.append("</row>")
        }
        sb.append("<row r=\"${rows + 2}\"/></sheetData></worksheet>")
        return zip(shared, sb.toString())
    }

    private val window = SafetyWindow(LocalDate.of(2026, 11, 30))

    @Test fun `rows split across tiny reads come out whole and in order`() {
        val sheet = "<worksheet><sheetData>" + (1..50).joinToString("") { "<row r=\"$it\"><c><v>$it</v></c></row>" } +
            "<row r=\"51\"/><rows-not-a-row/></sheetData></worksheet>"
        for (step in listOf(1, 3, 7, 64, 100_000)) {
            val got = ArrayList<String>()
            assertTrue(XlsxScan.forEachRow(Trickle(sheet.toByteArray(), step), Long.MAX_VALUE, 1024) { got += it })
            assertEquals("step $step", 50, got.size)
            assertEquals("<row r=\"7\"><c><v>7</v></c></row>", got[6])
            assertEquals(7, XlsxScan.rowNumber(got[6]))
        }
    }

    @Test fun `a row over the row cap is skipped and the next row still reads`() {
        val long = "<row r=\"2\">" + "<c><v>1</v></c>".repeat(200) + "</row>"
        val sheet = "<sheetData><row r=\"1\"><c><v>1</v></c></row>$long<row r=\"3\"><c><v>3</v></c></row></sheetData>"
        for (step in listOf(5, 1000, 100_000)) {
            val got = ArrayList<String>()
            assertTrue(XlsxScan.forEachRow(Trickle(sheet.toByteArray(), step), Long.MAX_VALUE, 512) { got += it })
            assertEquals(listOf(1, 3), got.map { XlsxScan.rowNumber(it) })
        }
    }

    @Test fun `a sheet over the inflated cap is refused, not held`() {
        val sheet = "<sheetData>" + "<row r=\"1\"><c><v>1</v></c></row>".repeat(1000) + "</sheetData>"
        assertFalse(XlsxScan.forEachRow(ByteArrayInputStream(sheet.toByteArray()), 10_000, 1024) { })
        val xlsx = realLayoutXlsx(200)
        assertTrue(XlsxScan.rows(xlsx, maxSheetBytes = 4_000) { _, _ -> true }.isEmpty())
    }

    @Test fun `cells without a column reference read in order, a named column wins`() {
        val cells = XlsxScan.cells("""<row r="2"><c r="A2"><v>2026</v></c><c s="1" t="s"><v>4</v></c><c/><c r="E2" t="s"><v>5</v></c><c t="inlineStr"><is><t>x &amp; y</t></is></c></row>""")
        assertEquals(listOf(0, -1, -1, 4, -1), cells.map { it.col })
        assertEquals(listOf(false, true, false, true, false), cells.map { it.shared })
        assertEquals(listOf("2026", "4", "", "5", "x & y"), cells.map { it.value })
    }

    @Test fun `the real SESNSP layout parses (r on the first cell only)`() {
        val rows = XlsxScan.rows(realLayoutXlsx(210)) { s, _ -> (s[5] + " " + s[6] + " " + s[7]) in MexicoSource.TRACKED_KEYS }
        assertEquals(1 + 105, rows.size)
        assertEquals("Cve. Municipio", rows[0].first[3])
        assertEquals("2004", rows[1].first[3])
        assertEquals("Robo a transeúnte en vía pública", rows[1].first[7])
        assertEquals(12, rows[1].second.size)
        assertEquals(1.0, rows[1].second[0], 0.0)
    }

    @Test fun `mexico source answers from the real layout`() = runBlocking {
        val xlsx = realLayoutXlsx(210)
        val http = CountingHttp(text = { null }, binary = { if (it.endsWith(".xlsx")) xlsx else null })
        val data = MexicoSource(SafetyFetcher(http)).load(SafetyRequest(LatLng(32.5, -117.0), window)) as AreaData
        assertEquals("Tijuana", data.areaName)
        assertEquals(105 * 10, data.counts[SafetyCategory.ROBBERY])
    }

    @Test fun `a file that does not parse is not fetched again on the next open`() = runBlocking {
        var now = 1_000_000L
        val http = CountingHttp(text = { null }, binary = { if (it.endsWith(".xlsx")) "not a zip".toByteArray() else null })
        val src = MexicoSource(SafetyFetcher(http), clock = { now })
        val req = SafetyRequest(LatLng(19.355, -99.1625), window)
        assertNull(src.load(req))
        val first = http.binaryCalls
        assertTrue(first >= 1)
        assertNull(src.load(req))
        assertNull(src.load(req))
        assertEquals(first, http.binaryCalls)
        now += MexicoSource.FAIL_RETRY_MS
        assertNull(src.load(req))
        assertTrue(http.binaryCalls > first)
    }
}
