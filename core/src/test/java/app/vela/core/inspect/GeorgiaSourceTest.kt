package app.vela.core.inspect

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Georgia's yearly spreadsheet read on the phone. `ge_made_up.xls` is a made-up file in the agency's layout. */
class GeorgiaSourceTest {
    @get:Rule val folder = TemporaryFolder()

    private val file = GeorgiaSourceTest::class.java.getResourceAsStream("/inspect/ge_made_up.xls")!!.use { it.readBytes() }

    private val page = """<h2><a href="/Ge/Files/Download/11" download>ინსპექტირება (2024)</a></h2>
        <h2><a href="/Ge/Files/Download/22" download>ინსპექტირება (2025)</a></h2>
        <h2><a href="/Ge/Files/Download/33" download>მონიტორინგი (2026)</a></h2>
        <h2><a href="/Ge/Files/Download/44" download>ინსპექტირება (2019)</a></h2>"""

    private inner class Site(val bytes: ByteArray? = file, val slowMs: Long = 0) : InspectionHttp, InspectionBytes {
        val asked = ArrayList<String>()
        override suspend fun get(url: String): String? {
            asked += url
            return page
        }
        override suspend fun bytes(url: String, maxBytes: Long): ByteArray? {
            asked += url
            kotlinx.coroutines.delay(slowMs)
            return bytes
        }
    }

    @Test fun readsTheSheetsOfAnOldExcelFile() {
        val sheets = XlsSheets.read(file)
        assertEquals(2, sheets.size)
        assertEquals("რეგიონი", sheets[0].rows[0][0])
        assertEquals("12", sheets[1].rows[1][1])
        assertTrue(XlsSheets.read(ByteArray(10)).isEmpty())
        assertTrue(XlsSheets.read(file.copyOf(700)).isEmpty())
        // Hundreds of long texts run over record ends.
        assertEquals("text number 399 " + "ა".repeat(40), sheets[1].rows[400][0])
    }

    @Test fun takesTheTwoNewestYearsOfInspections() {
        assertEquals(listOf("/Ge/Files/Download/22", "/Ge/Files/Download/11"), GeorgiaSource.files(page))
    }

    @Test fun keepsPlacesToEatWithAResultATownAndADoor() {
        val rows = GeorgiaSource.rows(XlsSheets.read(file))
        assertEquals(listOf("C", "O"), rows.map { it.code }.sorted())
        assertEquals("2025-02-04", rows.first { it.code == "C" }.date)
        assertEquals("batumi", rows.first { it.code == "O" }.town)
    }

    @Test fun answersOnlyWhenNameStreetAndNumberAgree() = runBlocking {
        val site = Site()
        val source = GeorgiaSource(site, folder.root)
        val hit = source.lookup("Kazbegi Restaurant", "12 Rustaveli Ave, Tbilisi", 41.70, 44.79)
        assertNotNull(hit)
        assertEquals("Inspected: critical faults found", hit!!.statusText)
        assertEquals("2025-02-04", hit.lastDate)
        assertNull(source.lookup("Kazbegi", "14 Rustaveli Ave, Tbilisi", 41.70, 44.79))
        assertNull(source.lookup("Another Kitchen", "12 Rustaveli Ave, Tbilisi", 41.70, 44.79))
        // the page and two files once, however many places are asked
        assertEquals(3, site.asked.size)
        // a new source reads the kept rows and asks nothing
        val again = Site()
        assertNotNull(GeorgiaSource(again, folder.root).lookup("Kazbegi", "12 Rustaveli Ave, Tbilisi", 41.70, 44.79))
        assertTrue(again.asked.isEmpty())
    }

    @Test fun aLookupThatStopsWaitingDoesNotStopTheRead() = runBlocking {
        val site = Site(slowMs = 300)
        val source = GeorgiaSource(site, null)
        assertNull(kotlinx.coroutines.withTimeoutOrNull(30) { source.lookup("Kazbegi", "12 Rustaveli Ave, Tbilisi", 41.70, 44.79) })
        assertNotNull(source.lookup("Kazbegi", "12 Rustaveli Ave, Tbilisi", 41.70, 44.79))
        assertEquals(3, site.asked.size)
    }

    @Test(expected = InspectionFetchException::class)
    fun aFileThatDoesNotComeIsAFailureNotAMiss() {
        runBlocking { GeorgiaSource(Site(null), null).lookup("Kazbegi", "12 Rustaveli Ave, Tbilisi", 41.70, 44.79) }
    }
}
