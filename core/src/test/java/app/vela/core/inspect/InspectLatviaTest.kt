package app.vela.core.inspect

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

/** sp-lv-food-1203: the Latvian Food and Veterinary Service grade list. Business names and house numbers below are invented, on real Riga street names. */
class InspectLatviaTest {
    private val def = InspectionBulkFeeds.all.first { it.id == "lv-pvd" }

    private val rows = listOf(
        "Zilais Kakis\tBrīvības iela 901\t1010\tA",
        "Pelēkais Bizons\tElizabetes iela 902\t1010\tB",
        "Sarkanā Lapsa\tTērbatas iela 903\t1011\tC",
        "Dzintara Kafejnīca\tKrišjāņa Barona iela 904A\t1050\tA",
        "Melnā Pūce\tMatīsa iela 905\t\tB",
        "Zaļā Bite\tKalpaka bulvāris 908\t1050\tB",
        "Vizbulīte\tVienības gatve 909\t1058\tA",
    )

    private fun fixture(): BulkInspectionSource {
        val bytes = ByteArrayOutputStream().also { o -> GZIPOutputStream(o).use { it.write(rows.joinToString("\n").toByteArray(Charsets.UTF_8)) } }.toByteArray()
        return BulkInspectionSource(def) { ByteArrayInputStream(bytes) }
    }

    @Test fun theBundledListHoldsOnlyGradedStreetAddressesAndOnlyRigaAndLatviaAskIt() {
        val lines = GZIPInputStream(InspectLatviaTest::class.java.getResourceAsStream(def.resource)!!).bufferedReader(Charsets.UTF_8).readLines()
        assertEquals(3389, lines.size)
        assertTrue(lines.all { l -> l.split('\t').let { it.size == 4 && it[3] in setOf("A", "B", "C") && Regex("\\s\\d{1,4}[A-Za-z]?$").containsMatchIn(it[1]) } })
        assertTrue(fixture().covers(56.95, 24.11, null))
        assertFalse(fixture().covers(59.44, 24.75, null))
        assertFalse(fixture().covers(54.69, 25.28, null))
        assertEquals(3389, BulkInspectionSource(def).size())
    }

    @Test fun gradeAIsGreenAndHasNoDate() = runBlocking {
        val r = fixture().lookup("Zilais Kakis", "Brīvības iela 901, Centra rajons, Rīga, LV-1010", 56.95, 24.11)!!
        assertEquals(InspectionStatus.PASS, r.status)
        assertEquals("Hygiene grade: A (fully compliant)", r.headline)
        assertEquals("", r.lastDate)
        assertEquals("Food and Veterinary Service of Latvia (PVD), grade of the last planned inspection", r.authority)
        assertEquals("https://data.gov.lv/dati/lv/dataset/pvd-ur", r.sourceUrl)
        assertEquals("RESULT", r.kind)
    }

    @Test fun gradeBIsCompliantAndGradeCIsRed() = runBlocking {
        val b = fixture().lookup("Pelēkais Bizons", "Elizabetes iela 902, Rīga, LV-1010", 56.95, 24.11)!!
        assertEquals(InspectionStatus.PASS, b.status)
        assertEquals("Hygiene grade: B (compliant, minor deviations)", b.headline)
        val c = fixture().lookup("Sarkanā Lapsa", "Tērbatas iela 903, Rīga, LV-1011", 56.95, 24.11)!!
        assertEquals(InspectionStatus.FAIL, c.status)
        assertEquals("Hygiene grade: C (not compliant)", c.headline)
    }

    @Test fun aBusinessInTheSameBuildingGetsNothing() = runBlocking {
        assertNull(fixture().lookup("Rimi Kafe", "Brīvības iela 901, Rīga, LV-1010", 56.95, 24.11))
        assertNull(fixture().lookup("Rimi Kafe", "Brīvības iela 901, Rīga", 56.95, 24.11))
    }

    @Test fun aNameAloneNeverMatches() = runBlocking {
        assertNull(fixture().lookup("Zilais Kakis", "Elizabetes iela 11, Rīga, LV-1010", 56.95, 24.11))
        assertNull(fixture().lookup("Zilais Kakis", "Brīvības iela 902, Rīga, LV-1010", 56.95, 24.11))
        assertNull(fixture().lookup("Zilais Kakis", null, 56.95, 24.11))
    }

    @Test fun aPlaceWithoutAPostcodeMatchesByNameHouseNumberAndStreet() = runBlocking {
        val r = fixture().lookup("Zilais Kakis", "Brīvības iela 901, Rīga", 56.95, 24.11)!!
        assertEquals("Hygiene grade: A (fully compliant)", r.headline)
        assertNotNull(fixture().lookup("Melnā Pūce", "Matīsa iela 905, Rīga", 56.95, 24.11))
    }

    @Test fun latvianLettersMeetTheirAsciiTwinsInNamesAndStreets() = runBlocking {
        assertEquals("acegiklnsuz", InspectionMatcher.fold("āčēģīķļņšūž"))
        val r = fixture().lookup("Dzintara Kafejnica", "Krisjana Barona iela 904A, Riga, LV-1050", 56.95, 24.11)
        assertEquals("Hygiene grade: A (fully compliant)", r!!.headline)
        assertNotNull(fixture().lookup("Zala Bite", "Kalpaka bulvaris 908, Riga", 56.95, 24.11))
    }

    @Test fun streetTypeWordsAndTheOrderOfNumberAndStreetDoNotMatter() = runBlocking {
        assertNotNull(fixture().lookup("Zaļā Bite", "908 Kalpaka Bulvāris, Rīga, LV-1050", 56.95, 24.11))
        assertNotNull(fixture().lookup("Vizbulīte", "Vienības gatve 909, Rīga, LV-1058", 56.95, 24.11))
        assertNotNull(fixture().lookup("Zilais Kakis", "Brivibas street 901, Riga, LV-1010", 56.95, 24.11))
    }

    /** The build drops ungraded objects, B+ rows and every non-food activity: the shipped list holds A, B and C only (checked in the first test), so such a place finds nothing. */
    @Test fun anUngradedOrNonFoodObjectIsNotInTheList() = runBlocking {
        assertNull(fixture().lookup("Aptieka Mēness", "Tērbatas iela 903, Rīga, LV-1011", 56.95, 24.11))
        assertNull(fixture().lookup("Zelta Zivs", "Akmeņu iela 910, Rīga, LV-1073", 56.95, 24.11))
    }
}
