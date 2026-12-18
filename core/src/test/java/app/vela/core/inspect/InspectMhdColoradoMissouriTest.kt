package app.vela.core.inspect

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Adams County and Arapahoe County (Colorado) and Christian County (Missouri) on the MyHealthDepartment platform (sp-us2-1203). The fixtures keep the shape of the site's
 * JSON rows with invented business names and real street names of Thornton, Aurora and Ozark. The Colorado sites showed only the word "Pass" (and an empty result on complaint
 * and re-inspection visits) in the replies sampled, so the entries map "Pass" and show any other word as the site wrote it with no level; the "Follow-up Needed" row below is an
 * invented word that pins that rule, not an observed one.
 */
class InspectMhdColoradoMissouriTest {
    private fun text(name: String) = javaClass.getResource("/inspect/$name")!!.readText()
    private fun site(id: String) = MhdSites.all.first { it.id == id }
    private class Fake(val body: String, val posts: MutableList<String> = ArrayList()) : InspectionHttp, InspectionForm {
        override suspend fun get(url: String): String? = null
        override suspend fun post(url: String, body: String, contentType: String): String? { posts.add(body); return this.body }
    }
    private fun ask(id: String, fixture: String, name: String, addr: String?, lat: Double, lng: Double): Pair<InspectionRecord?, Fake> {
        val f = Fake(text(fixture))
        return runBlocking { MhdSource(site(id), f) { "2026-12-01" }.lookup(name, addr, lat, lng) } to f
    }

    @Test fun adamsPassIsPassAndAnUnknownWordIsShownNeutralWithItsOwnText() {
        val (pass, f) = ask("us-co-adams", "us2_mhd_adams.json", "Prairie Sun Pizza", "8800 N Washington St, Thornton, CO 80229", 39.86, -104.98)
        assertNotNull(pass)
        assertEquals(InspectionStatus.PASS, pass!!.status)
        assertEquals("Passed inspection", pass.headline)
        assertEquals("RESULT", pass.kind)
        assertEquals("2026-10-27", pass.lastDate)
        assertEquals(listOf("2026-10-27", "2026-03-02"), pass.history.map { it.date })
        assertEquals("Adams County Health Department (Colorado)", pass.authority)
        assertTrue(f.posts.size in 1..3)
        val (open, _) = ask("us-co-adams", "us2_mhd_adams.json", "Granite Peak Deli", "8810 N Washington St, Thornton, CO 80229", 39.86, -104.98)
        assertNull(open!!.status)
        assertEquals("Follow-up Needed", open.headline)
        assertEquals("COUNT", open.kind) // neutral gray row, not a result level
        assertEquals(listOf("2026-09-14"), open.history.map { it.date }) // the complaint visit has no result and is not a row
    }

    @Test fun arapahoeReadsPassAndNeverShowsTheDemeritNumberAsAGrade() {
        val (r, _) = ask("us-co-arapahoe", "us2_mhd_arapahoe.json", "Blue Aspen Burgers", "14200 E Colfax Ave, Aurora, CO 80011", 39.74, -104.80)
        assertEquals(InspectionStatus.PASS, r!!.status)
        assertEquals("Passed inspection", r.headline)
        assertNull(r.grade)
        assertEquals("Arapahoe County Public Health (Colorado)", r.authority)
    }

    @Test fun christianCountyShowsTheScoreOutOf100WithNoLevel() {
        val (r, _) = ask("us-mo-christian", "us2_mhd_christian.json", "Maple Fork Kitchen", "100 W Jackson St, Ozark, MO 65721", 37.02, -93.21)
        assertEquals("Inspection score 94 of 100", r!!.headline)
        assertNull(r.status)
        assertEquals("COUNT", r.kind)
        assertEquals(listOf("Inspection score 94 of 100", "Inspection score 87 of 100"), r.history.map { it.result })
    }

    @Test fun anotherBusinessOnTheSameStreetAndANameAloneAreNotMatched() {
        assertNull(ask("us-co-adams", "us2_mhd_adams.json", "Silver Kettle Ramen", "8800 N Washington St, Thornton, CO 80229", 39.86, -104.98).first)
        assertNull(ask("us-co-arapahoe", "us2_mhd_arapahoe.json", "Blue Aspen Burgers", "9000 E Colfax Ave, Aurora, CO 80011", 39.74, -104.70).first)
        assertNull(ask("us-mo-christian", "us2_mhd_christian.json", "Maple Fork Kitchen", null, 37.5, -93.0).first)
        assertNull(ask("us-mo-christian", "us2_mhd_christian.json", "Hickory Barn Grill", "100 W Jackson St, Ozark, MO 65721", 37.02, -93.21).first)
    }

    @Test fun coverageHasTheCountiesInsideAndDenverBoulderAndNeighborsOutside() {
        val adams = MhdSource(site("us-co-adams"), Fake("[]"))
        val arap = MhdSource(site("us-co-arapahoe"), Fake("[]"))
        val chr = MhdSource(site("us-mo-christian"), Fake("[]"))
        assertTrue(adams.covers(39.8680, -104.9719, null)) // Thornton
        assertTrue(adams.covers(39.8367, -105.0372, null)) // Westminster
        assertTrue(adams.covers(39.9853, -104.8205, null)) // Brighton
        assertTrue(arap.covers(39.7294, -104.8319, null)) // Aurora
        assertTrue(arap.covers(39.6133, -105.0166, null)) // Littleton
        assertTrue(arap.covers(39.5792, -104.8761, null)) // Centennial
        for (s in listOf(adams, arap)) {
            assertFalse(s.covers(39.7392, -104.9903, null)) // Denver
            assertFalse(s.covers(40.0150, -105.2705, null)) // Boulder
        }
        assertFalse(adams.covers(39.7294, -104.8319, null)) // Aurora is Arapahoe's
        assertFalse(arap.covers(39.8680, -104.9719, null)) // Thornton is Adams's
        assertTrue(chr.covers(37.0209, -93.2064, null)) // Ozark
        assertTrue(chr.covers(37.0434, -93.2946, null)) // Nixa
        assertFalse(chr.covers(37.2090, -93.2923, null)) // Springfield
        assertFalse(chr.covers(36.6437, -93.2185, null)) // Branson
    }

    @Test fun theCountySitesAnswerBeforeTheStatewideColoradoEntryAndAreInTheCatalog() {
        val ids = FoodInspections.all(app.vela.core.safety.SafetyFetcher(app.vela.core.safety.SafetyHttp { _, _, _ -> null }), OkInspectionHttp()).map { it.id }
        val colorado = ids.indexOf("us-co-cdphe")
        for (id in listOf("us-co-adams", "us-co-arapahoe")) assertTrue(id, ids.indexOf(id) in 0 until colorado)
        for (id in listOf("us-mo-christian", "us-az-maricopa", "us-pa-philadelphia", "us-dc-health")) assertTrue(id, id in ids)
        // Aurora and Thornton: the county site is the first source that covers them
        val first = { lat: Double, lng: Double -> ids.first { id -> FoodInspections.all(app.vela.core.safety.SafetyFetcher(app.vela.core.safety.SafetyHttp { _, _, _ -> null }), OkInspectionHttp()).first { it.id == id }.covers(lat, lng, null) && id.startsWith("us-co") } }
        assertEquals("us-co-arapahoe", first(39.7294, -104.8319))
        assertEquals("us-co-adams", first(39.8680, -104.9719))
    }

    @Test fun commentsAndOtherFieldsOfTheRowAreNeverShown() {
        val (r, _) = ask("us-co-adams", "us2_mhd_adams.json", "Prairie Sun Pizza", "8800 N Washington St, Thornton, CO 80229", 39.86, -104.98)
        assertFalse(r.toString().contains("INVENTED COMMENT"))
        assertFalse(r.toString().contains("303-555-0100"))
    }
}
