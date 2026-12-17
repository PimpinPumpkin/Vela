package app.vela.core.inspect

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Australian expansion sources (Logan and Gold Coast Eat Safe star ratings, plus WA, VIC and SA court conviction registers).
 * All fixtures use invented business names in the exact live wire format. No network.
 */
class InspectAustraliaExtraTest {

    // ---- Eat Safe Logan (ArcGIS JSON) ----

    private val loganJson = """
        {"features":[
          {"attributes":{"FoodStoreName":"CEDAR BAKEHOUSE","PropertyAddress":"26 Herbert Street","PropertySuburb":"Slacks Creek","StarRating":"5     "}},
          {"attributes":{"FoodStoreName":"CORAL NOODLE BAR","PropertyAddress":"LOGAN PLAZA\r92-102 Chambers Flat Road","PropertySuburb":"Waterford West","StarRating":"4     "}},
          {"attributes":{"FoodStoreName":"RIVERBEND CLUB","PropertyAddress":"42-46 Blackwood Road","PropertySuburb":"Logan Central","StarRating":"3     "}},
          {"attributes":{"FoodStoreName":"UNRATED PLACE","PropertyAddress":"10 Main Street","PropertySuburb":"Beenleigh","StarRating":"Rating Not Displayed"}}
        ]}
    """.trimIndent()

    @Test fun loganMatchesSingleLineMultiLineAndStreetRange() {
        var gets = 0
        val src = LoganEatSafeSource(InspectionHttp { gets++; loganJson }) { 1_000_000L }

        val r1 = runBlocking { src.lookup("Cedar Bakehouse", "26 Herbert St, Slacks Creek QLD 4127, Australia", -27.64, 153.13) }!!
        assertEquals("CERTIFIED", r1.kind)
        assertEquals(InspectionStatus.PASS, r1.status)
        assertEquals("5", r1.grade)
        assertEquals("Eat Safe rating: 5 stars (Excellent)", r1.headline)
        assertEquals("", r1.lastDate)

        // Multi-line venue prefix + street range ("96" inside "92-102")
        val r2 = runBlocking { src.lookup("Coral Noodle Bar", "Shop 4, 96 Chambers Flat Rd, Waterford West QLD 4133", -27.68, 153.14) }!!
        assertEquals("4", r2.grade)
        assertEquals("Eat Safe rating: 4 stars (Very Good)", r2.headline)

        // Range first number and inside number; cached list means still 1 GET
        assertNotNull(runBlocking { src.lookup("Riverbend Club", "44 Blackwood Rd, Logan Central QLD 4114", -27.64, 153.11) })
        assertEquals(1, gets)

        // Unrated, wrong suburb, wrong state, and neighbor at same address return null
        assertNull(runBlocking { src.lookup("Unrated Place", "10 Main St, Beenleigh QLD 4207", -27.71, 153.20) })
        assertNull(runBlocking { src.lookup("Cedar Bakehouse", "26 Herbert St, Brisbane City QLD 4000", -27.64, 153.13) })
        assertNull(runBlocking { src.lookup("Cedar Bakehouse", "26 Herbert St, Sydney NSW 2000", -27.64, 153.13) })
        assertNull(runBlocking { src.lookup("Other Bakery", "26 Herbert St, Slacks Creek QLD 4127", -27.64, 153.13) })
    }

    // ---- Eat Safe Gold Coast (ePathway search + detail confirmation) ----

    private val gcFormHtml = """
        <form method="post" action="./EnquirySearch.aspx?EnquiryListId=111&amp;ERB=5001">
        <input type="hidden" name="__VIEWSTATE" value="abc123" />
        <input type="hidden" name="__EVENTVALIDATION" value="xyz789" />
        </form>
    """.trimIndent()

    private val gcSummaryHtml = """
        <table>
          <tr id="row1" class="ContentPanel">
            <td><div class='ContentText'><a href='EnquiryDetailView.aspx?Id=8059&amp;ERB=5002&amp;EnquiryListId=111'>Saffron Coast Thai</a></div></td>
            <td><div class='ContentText'>Tedder Avenue</div></td>
            <td><div class='ContentText'>Main Beach</div></td>
            <td><div class='ContentText'>Cafe / Restaurant</div></td>
            <td><div class='ContentText'>4 star</div></td>
          </tr>
          <tr id="row2" class="AlternateContentPanel">
            <td><div class='AlternateContentText'><a href='EnquiryDetailView.aspx?Id=8060&amp;ERB=5002&amp;EnquiryListId=111'>Unrated Coast Cafe</a></div></td>
            <td><div class='AlternateContentText'>Tedder Avenue</div></td>
            <td><div class='AlternateContentText'>Main Beach</div></td>
            <td><div class='AlternateContentText'>Cafe / Restaurant</div></td>
            <td><div class='AlternateContentText'>Rating not displayed</div></td>
          </tr>
        </table>
    """.trimIndent()

    private val gcDetailHtml = """
        <div><span>Business name</span><td><div>Saffron Coast Thai</div></td></div>
        <div><span>Location</span><td><div>26 Tedder Avenue, Main Beach</div></td></div>
        <div><span>Star rating</span><td><div>4 star</div></td></div>
    """.trimIndent()

    @Test fun goldCoastConfirmsHouseNumberOnDetailWithReferer() {
        var sawReferer: String? = null
        val http = object : InspectionHttp, InspectionForm {
            override suspend fun get(url: String): String? = if (url == GoldCoastEatSafeSource.START_URL) gcFormHtml else null
            override suspend fun post(url: String, body: String, contentType: String): String? {
                assertTrue(url.contains("EnquirySearch.aspx?EnquiryListId=111&ERB=5001"))
                assertTrue(body.contains("*saffron*", ignoreCase = true) || body.contains("%2Asaffron%2A", ignoreCase = true))
                return gcSummaryHtml
            }
            override suspend fun getWith(url: String, headers: Map<String, String>): String? {
                sawReferer = headers["Referer"]
                return if ("Id=8059" in url) gcDetailHtml else null
            }
        }
        val src = GoldCoastEatSafeSource(http)
        val r = runBlocking { src.lookup("Saffron Coast Thai", "26 Tedder Ave, Main Beach QLD 4217, Australia", -27.98, 153.43) }!!
        assertEquals("CERTIFIED", r.kind)
        assertEquals(InspectionStatus.PASS, r.status)
        assertEquals("4", r.grade)
        assertEquals("Eat Safe rating: 4 stars (Very Good)", r.headline)
        assertEquals("${GoldCoastEatSafeSource.BASE}EnquirySummaryView.aspx?EnquiryListId=111&ERB=5002", sawReferer)

        // Wrong house number on the same street is rejected after detail check
        assertNull(runBlocking { src.lookup("Saffron Coast Thai", "99 Tedder Ave, Main Beach QLD 4217, Australia", -27.98, 153.43) })
        // NSW address across the border asks nothing
        assertNull(runBlocking { src.lookup("Saffron Coast Thai", "26 Tedder Ave, Tweed Heads NSW 2485", -28.18, 153.54) })
    }

    // ---- Western Australia Food Offenders Register ----

    private val waHtml = """
        <table>
          <tr><th>Date</th><th>Food Business</th><th>Name of Convicted Persons</th><th>Enforcement Agency</th></tr>
          <tr>
            <td>16/11/2026&nbsp;</td>
            <td><a href="/media/offenders/2026-midvale.pdf">Harbor Grill Midvale (PDF 192KB)</a><br/>83 Farrall Road Midvale WA 6056&nbsp;</td>
            <td>Private Person Name&nbsp;</td>
            <td>City of Swan&nbsp;</td>
          </tr>
          <tr>
            <td>09/10/2026</td>
            <td><a href="/media/offenders/2026-morley.pdf">Lotus Buffet (PDF 198KB)</a><br/>Shop 195, 243-253 Walter Road West, Morley WA 6062</td>
            <td>Another Person</td>
            <td>City of Bayswater</td>
          </tr>
        </table>
    """.trimIndent()

    @Test fun waOffendersMatchesStreetAndNeverExposesPersonalNames() {
        val src = WaFoodOffendersSource(InspectionHttp { waHtml }) { 1_000_000L }
        val r1 = runBlocking { src.lookup("Harbor Grill Midvale", "83 Farrall Rd, Midvale WA 6056, Australia", -31.89, 116.02) }!!
        assertEquals("PENALTY", r1.kind)
        assertNull(r1.status)
        assertEquals("2026-11-16", r1.lastDate)
        assertEquals("Convicted of a food safety offense", r1.headline)
        assertEquals("https://www.health.wa.gov.au/media/offenders/2026-midvale.pdf", r1.sourceUrl)
        assertFalse(r1.history.joinToString { it.result }.contains("Private Person"))

        // Range match: 245 inside 243-253
        val r2 = runBlocking { src.lookup("Lotus Buffet", "245 Walter Rd W, Morley WA 6062", -31.89, 115.90) }!!
        assertEquals("2026-10-09", r2.lastDate)

        // Wrong postcode or neighbor at same address gets nothing
        assertNull(runBlocking { src.lookup("Harbor Grill Midvale", "83 Farrall Rd, Perth WA 6000", -31.95, 115.86) })
        assertNull(runBlocking { src.lookup("Unrelated Cafe", "83 Farrall Rd, Midvale WA 6056", -31.89, 116.02) })
    }

    // ---- Safe Food Victoria Register of Convictions ----

    private val vicHtml = """
        <table>
          <tr>
            <td><a href="https://www.safefood.vic.gov.au/maple-dumplings">Maple Dumplings</a></td>
            <td>Date of conviction: 21 Sep 2026 Private Co Pty Ltd &#x04c0; 129 Main Street, Pakenham VIC 3810 &#x04c0; Cardinia Shire Conviction number 394</td>
          </tr>
          <tr>
            <td><a href="//www.safefood.vic.gov.au/river-pho">River Pho House</a></td>
            <td>Date of conviction: 19 Aug 2026 Someone Else I 366-368 High Street, Preston VIC 3072 &#x04c0; Darebin City Conviction number 393</td>
          </tr>
          <tr>
            <td><a href="/lantern-noodles">Lantern Noodles</a></td>
            <td>Date of conviction: 21 July 2025 Lantern Pty Ltd | 212 Little Burke Street, Melbourne, Vic 3000 | Melbourne City Conviction number 386</td>
          </tr>
        </table>
    """.trimIndent()

    @Test fun vicConvictionsParsesAllSeparatorsMonthsAndUrlForms() {
        val src = VicConvictionsSource(InspectionHttp { vicHtml }) { 1_000_000L }

        val r1 = runBlocking { src.lookup("Maple Dumplings", "129 Main St, Pakenham VIC 3810", -38.07, 145.48) }!!
        assertEquals("PENALTY", r1.kind)
        assertNull(r1.status)
        assertEquals("2026-09-21", r1.lastDate)
        assertEquals("https://www.safefood.vic.gov.au/maple-dumplings", r1.sourceUrl)

        val r2 = runBlocking { src.lookup("River Pho House", "368 High St, Preston VIC 3072", -37.74, 145.00) }!!
        assertEquals("2026-08-19", r2.lastDate)
        assertEquals("https://www.safefood.vic.gov.au/river-pho", r2.sourceUrl)

        val r3 = runBlocking { src.lookup("Lantern Noodles", "212 Little Burke St, Melbourne VIC 3000", -37.81, 144.96) }!!
        assertEquals("2025-07-21", r3.lastDate)
        assertEquals("https://www.safefood.vic.gov.au/lantern-noodles", r3.sourceUrl)

        assertNull(runBlocking { src.lookup("Clean Cafe", "212 Little Burke St, Melbourne VIC 3000", -37.81, 144.96) })
    }

    // ---- SA Health Food Prosecution Register ----

    private val saHtml = """
        <h2>Enforcement options</h2><p>General text.</p>
        <h2>Coastal Fish &amp; Chips</h2>
        <p><strong>Trading name*</strong>:&nbsp;Coastal Fish &amp; Chips</p>
        <p><strong>Name of convicted*</strong>:&nbsp;Private Name</p>
        <p><strong>Address of business</strong>:&nbsp;1 Nelson Road Valley View, SA, 5093</p>
        <p><strong>Date of offence</strong>: 28 August 2024</p>
        <p><b>Court decision date</b>:&nbsp;2 July 2025</p>
        <p><strong>Prosecution brought by</strong>:&nbsp;City of Port Adelaide Enfield</p>
    """.trimIndent()

    @Test fun saProsecutionsMatchesAndNeverExposesConvictedName() {
        val src = SaProsecutionsSource(InspectionHttp { saHtml }) { 1_000_000L }
        val r = runBlocking { src.lookup("Coastal Fish & Chips", "1 Nelson Rd, Valley View SA 5093, Australia", -34.84, 138.66) }!!
        assertEquals("PENALTY", r.kind)
        assertNull(r.status)
        assertEquals("2025-07-02", r.lastDate)
        assertEquals("Convicted of a food safety offense", r.headline)
        assertFalse(r.history.joinToString { it.result }.contains("Private Name"))
        assertNull(runBlocking { src.lookup("Coastal Fish & Chips", "55 Nelson Rd, Valley View SA 5093", -34.84, 138.66) })
    }

    @Test fun coverageAndCatalogOrder() {
        val ids = FoodInspections.all(app.vela.core.safety.SafetyFetcher(app.vela.core.safety.SafetyHttp { _, _, _ -> null }), OkInspectionHttp()).map { it.id }
        for (id in listOf("au-wa-offenders", "au-vic-convictions", "au-sa-prosecutions", "au-qld-logan", "au-qld-goldcoast")) {
            assertTrue("missing $id", id in ids)
        }
        assertTrue(LoganEatSafeSource(InspectionHttp { null }).covers(-27.64, 153.11, null))
        assertTrue(GoldCoastEatSafeSource(InspectionHttp { null }).covers(-28.00, 153.43, null))
        assertTrue(WaFoodOffendersSource(InspectionHttp { null }).covers(-31.95, 115.86, null))
        assertTrue(VicConvictionsSource(InspectionHttp { null }).covers(-37.81, 144.96, null))
        assertTrue(SaProsecutionsSource(InspectionHttp { null }).covers(-34.93, 138.60, null))
        assertFalse(VicConvictionsSource(InspectionHttp { null }).covers(-31.95, 115.86, null))
    }
}
