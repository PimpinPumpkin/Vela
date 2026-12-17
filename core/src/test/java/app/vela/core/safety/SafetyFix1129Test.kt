package app.vela.core.safety

import app.vela.core.model.LatLng
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Point 1: VPD hides every violent row (X = 0, Y = 0, OFFSET TO PROTECT PRIVACY), so VIOLENCE must not be tracked. */
class VancouverPrivacyFixTest {
    private val window = SafetyWindow(LocalDate.of(2026, 11, 29))

    private val header = "TYPE,YEAR,MONTH,DAY,HOUR,MINUTE,HUNDRED_BLOCK,NEIGHBOURHOOD,X,Y\n"
    // Real row shapes from dl/van/*.csv (invented block names); the located person-offence row
    // pins the tracked-filter: even with real coordinates a violence row must not load.
    private fun csv(): String = header +
        "Offence Against a Person,2026,6,3,23,10,OFFSET TO PROTECT PRIVACY,Downtown,0,0\n" +
        "Homicide,2026,5,1,22,15,OFFSET TO PROTECT PRIVACY,Downtown,0,0\n" +
        "Offence Against a Person,2026,6,4,21,5,\"10XX LOCATED ST, UNIT 2\",Sampletown,489520.0,5458520.0\n" +
        "Theft from Vehicle,2026,5,10,14,30,10XX TEST ST,Sampletown,489500.0,5458500.0\n" +
        "Theft of Bicycle,2026,7,3,10,0,20XX TEST AVE,Sampletown,489550.0,5458550.0\n" +
        "Other Theft,2026,6,3,12,0,30XX TEST BLVD,Sampletown,489600.0,5458600.0\n"

    private fun zipOf(csv: String): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { z ->
            z.putNextEntry(ZipEntry("crimedata_csv.csv")); z.write(csv.toByteArray()); z.closeEntry()
        }
        return out.toByteArray()
    }

    @Test fun `violence is not a tracked category and untracked rows never parse`() {
        val src = VancouverSource(SafetyFetcher(WireHttp()))
        assertEquals(setOf(SafetyCategory.VEHICLE, SafetyCategory.BIKE_THEFT), VancouverSource.TRACKED)
        val records = src.parse(csv())
        assertTrue(records.none { it.category == SafetyCategory.VIOLENCE })
        assertEquals(2, records.size) // vehicle + bike; the located person offence is untracked, the rest unmapped
        assertEquals(SafetyCategory.VEHICLE, records.single { it.hour == 14 }.category)
    }

    @Test fun `loads and city totals never mention violence`() = runBlocking {
        val csv25 = header + "Theft from Vehicle,2025,12,2,9,5,10XX TEST ST,Sampletown,489500.0,5458500.0\n" +
            "Offence Against a Person,2025,11,2,9,5,OFFSET TO PROTECT PRIVACY,Downtown,0,0\n"
        val http = WireHttp(binary = { url -> zipOf(if (url.contains("_2026")) csv() else csv25) })
        val src = VancouverSource(SafetyFetcher(http))
        val (lat, lng) = utm10ToLatLng(489500.0, 5458500.0)
        val d = src.load(SafetyRequest(LatLng(lat, lng), window)) as PointData
        assertEquals(setOf(SafetyCategory.VEHICLE, SafetyCategory.BIKE_THEFT), d.tracked)
        assertTrue(d.records.none { it.category == SafetyCategory.VIOLENCE })
        assertEquals(3, d.records.size) // two vehicle thefts (one prior year) + the bike theft
        val totals = src.cityTotals(window)!!
        assertNull(totals[SafetyCategory.VIOLENCE])
        assertEquals(2, totals[SafetyCategory.VEHICLE])
        assertEquals(1, totals[SafetyCategory.BIKE_THEFT])
    }
}

/** Point 5: baseline failures must be visible to every tile and stop the rest. */
class CrimeMappingBaselineRaceFixTest {
    private val window = SafetyWindow(LocalDate.of(2026, 11, 29))
    private val center = LatLng(38.5450, -121.7400)

    private fun xy(lat: Double, lng: Double) = (lng * 20037508.34 / 180) to (Math.log(Math.tan((90 + lat) * Math.PI / 360)) / (Math.PI / 180) * 20037508.34 / 180)

    private fun pin(lat: Double, lng: Double, l: Int): String {
        val (x, y) = xy(lat, lng)
        return """{"x":$x,"y":$y,"l":$l,"i":["0_1"]}"""
    }

    private fun reply(nr: Int, vararg pins: String) = ok("""{"result":{"nr":$nr,"rs":[${pins.joinToString(",")}]}}""")

    @Test fun `an uncapped split failure stops the other tiles`() = runBlocking {
        var calls = 0
        // The first tile and its first split hit the cap (the split is past the one allowed
        // split, so the baseline is unknown); every other tile would answer normally.
        val http = WireHttp(
            text = { _, _ ->
                calls++
                if (calls <= 2) reply(1000, pin(38.54, -121.74, 2)) else reply(3, pin(38.54, -121.74, 2))
            },
        )
        assertNull(CrimeMappingSource(SafetyFetcher(http)).localBaseline(center, window, null))
        // Old code kept all 9 tiles plus the split going (10 requests); the fix stops the
        // siblings once the failure is known: the first batch of 3 plus the one split.
        assertTrue(http.urls.size.toString(), http.urls.size <= 6)
        assertNotNull(CrimeMappingSource(SafetyFetcher(WireHttp(text = { _, _ -> reply(3, pin(38.54, -121.74, 2)) }))).localBaseline(center, window, null))
    }
}
