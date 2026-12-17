package app.vela.core.inspect

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The generic readers on trimmed real replies (checked live 2026-11-30), one block per authority. */
class InspectGenericTest {
    private fun text(name: String) = javaClass.getResource("/inspect/$name")!!.readText()
    private fun json(name: String) = Json.parseToJsonElement(text(name))
    private val none = InspectionHttp { null }
    private fun src(id: String, http: InspectionHttp = none) = GenericInspectionSource(InspectionAuthorities.all.first { it.id == id }, http) { "2026-12-01" }
    private fun fake(body: String, log: MutableList<String>? = null) = InspectionHttp { url -> log?.add(url); body }

    // ---- the table

    @Test fun everyEntryIsWellFormed() {
        val all = InspectionAuthorities.all
        assertEquals(all.size, all.map { it.id }.toSet().size)
        for (a in all) {
            assertTrue(a.id, a.kind in setOf("socrata", "arcgis", "ods", "ckan", "ckansql"))
            assertTrue(a.id, a.boxes.all { it.size == 4 && it[0] < it[2] && it[1] < it[3] })
            assertTrue(a.id, a.endpoint.startsWith("https://"))
            assertTrue(a.id, a.geo != null || a.nameCol != null || a.cols.name.isNotEmpty())
            if (a.kind == "ckansql") assertNotNull(a.id, a.resource)
            val ok = a.scale.words.values.all { InspectionStatus.valueOf(it) in InspectionStatus.values() } && a.scale.labels.keys.all { it in a.scale.words }
            assertTrue(a.id, ok)
        }
    }

    @Test fun datesAreReadInEveryShapeTheFeedsUse() {
        fun d(s: String) = dayOf(kotlinx.serialization.json.JsonPrimitive(s))
        assertEquals("2026-10-21", d("2026-10-21T00:00:00+00:00"))
        assertEquals("2025-10-24", d("20251024"))
        assertEquals("2025-03-07", d("3/7/2025 12:00:00 AM"))
        assertEquals("2024-06-02", d("1717286400000"))
        assertNull(d("n/a"))
    }

    @Test fun aTextPointIsReadAsLatLng() {
        val a = src("us-ma-boston")
        val rows = a.parse(json("boston_union.json"))
        val p = rows.first { it.first.name == "UNION OYSTER HOUSE" }.first
        assertEquals(42.36127, p.lat, 1e-4)
        assertEquals(-71.05688, p.lng, 1e-4)
    }

    // ---- France: Alim'confiance (Opendatasoft)

    @Test fun franceQueryAndParse() {
        val s = src("fr-alimconfiance")
        assertEquals(
            "https://dgal.opendatasoft.com/api/explore/v2.1/catalog/datasets/export_alimconfiance/records?where=within_distance%28geores%2C%20geom%27POINT%282.358935%2048.857158%29%27%2C%2080m%29" +
                "&select=siret%2Ccode_ua%2Capp_libelle_etablissement%2Censeigne%2Cadresse_activite%2Ccode_postal%2Clibelle_commune%2Cgeores%2Cdate_inspection%2Csynthese_eval_sanit&order_by=date_inspection%20desc&limit=50",
            s.queryUrl("Miznon", "22 Rue des Ecouffes, 75004 Paris, France", 48.857158, 2.358935),
        )
        val list = s.parse(json("fr_alimconfiance_paris.json"))
        val miznon = list.first { it.first.name == "MIZNON" }
        assertEquals(InspectionStatus.CONDITIONAL, miznon.second.status)
        assertEquals("A améliorer", miznon.second.headline)
        assertEquals("2026-10-19", miznon.second.lastDate)
        assertEquals("French Ministry of Agriculture", miznon.second.authority)
        // the trade name and the legal name are both offered to the matcher
        assertTrue(list.any { it.first.name == "YC ROSIERS" } && list.any { it.first.name == "YANN COUVREUR" })
        val satisfactory = list.first { it.first.name == "SCHWARTZ'S" }.second
        assertEquals(InspectionStatus.PASS, satisfactory.status)
        assertEquals("Satisfaisant", satisfactory.headline)
    }

    @Test fun franceLookupMatchesByPositionAndRejectsAnotherName() = runBlocking {
        val log = mutableListOf<String>()
        val s = src("fr-alimconfiance", fake(text("fr_alimconfiance_paris.json"), log))
        val r = s.lookup("Miznon", "22 Rue des Ecouffes, 75004 Paris", 48.85716, 2.35894)
        assertNotNull(r)
        assertEquals(InspectionStatus.CONDITIONAL, r!!.status)
        assertEquals(1, log.size)
        assertNull(s.lookup("Chez Nobody", "22 Rue des Ecouffes, 75004 Paris", 48.85716, 2.35894))
        assertTrue(s.covers(48.8566, 2.3522, "FR"))
        assertFalse(s.covers(51.5, -0.12, "GB"))
    }

    // ---- King County (Socrata, searched by name; the feed has no coordinates)

    @Test fun kingQueryAndParse() {
        val s = src("us-wa-king")
        assertEquals(
            "https://data.kingcounty.gov/resource/r878-4sxa.json?\$select=business_id%2Cname%2Caddress%2Ccity%2Czip_code%2Cinspection_date%2Cviolation_description%2Cinspection_closed_business%2Cgrade" +
                "&\$where=upper%28name%29%20like%20%27%25CANLI%25%27%20AND%20upper%28address%29%20like%20%27%252576%25%27&\$order=inspection_date%20DESC&\$limit=150",
            s.queryUrl("Canlis", "2576 Aurora Ave N, Seattle, WA 98109", 47.6425, -122.3445),
        )
        val p = s.parse(json("king_seattle.json")).single()
        assertEquals("CANLIS RESTAURANT", p.first.name)
        assertTrue(p.first.lat.isNaN())
        assertEquals("Good", p.second.headline)
        assertEquals(InspectionStatus.PASS, p.second.status)
        assertEquals("2026-04-28", p.second.lastDate)
        assertTrue(p.second.history.size >= 2)
    }

    @Test fun kingMatchesByAddressWhenThereAreNoCoordinates() = runBlocking {
        val s = src("us-wa-king", fake(text("king_seattle.json")))
        assertNotNull(s.lookup("Canlis", "2576 Aurora Ave N, Seattle, WA 98109", 47.6425, -122.3445))
        assertNull(s.lookup("Canlis", "2600 Aurora Ave N, Seattle, WA 98109", 47.6425, -122.3445))
    }

    @Test fun kingScaleWordsAndClosure() {
        val a = InspectionAuthorities.all.first { it.id == "us-wa-king" }
        fun v(grade: String, closed: String = "No") = verdictOf(Json.parseToJsonElement("""{"grade":"$grade","inspection_closed_business":"$closed"}""") as kotlinx.serialization.json.JsonObject, a.scale)
        assertEquals(InspectionStatus.PASS, v("Excellent")!!.status)
        assertEquals(InspectionStatus.CONDITIONAL, v("Okay")!!.status)
        assertEquals(InspectionStatus.FAIL, v("Needs To Improve")!!.status)
        assertEquals(InspectionStatus.CLOSED, v("Good", "Yes")!!.status)
        assertNull(v("Not Rated"))
    }

    // ---- Marin County (Socrata, by position; green / yellow / red placard)

    @Test fun marinQueryAndParse() {
        val s = src("us-ca-marin")
        assertEquals(
            "https://data.marincounty.gov/resource/73zb-z5me.json?\$select=business_id%2Cbusiness_name%2Cformatted_address%2Cbusinessaddress%2Cinspection_date%2Cviolation_id%2Cplacard" +
                "&\$where=within_circle%28businessaddress%2C37.973350%2C-122.530220%2C80%29&\$order=inspection_date%20DESC&\$limit=100",
            s.queryUrl("My Thai Restaurant", "1230 4th St, San Rafael, CA 94901", 37.97335, -122.53022),
        )
        val list = s.parse(json("marin_sanrafael.json"))
        val thai = list.first { it.first.name.contains("MY THAI") }
        assertEquals(InspectionStatus.PASS, thai.second.status)
        assertEquals("Green placard", thai.second.headline)
        assertEquals(37.97335, thai.first.lat, 1e-5)
        assertEquals(-122.53022, thai.first.lng, 1e-5)
        assertEquals("2026-09-09", thai.second.lastDate)
    }

    @Test fun marinLookupHitsDespiteQuotesInTheFeedNames() = runBlocking {
        val s = src("us-ca-marin", fake(text("marin_sanrafael.json")))
        assertNotNull(s.lookup("My Thai Restaurant", "1230 4th St, San Rafael, CA 94901", 37.97335, -122.53022))
        assertNotNull(s.lookup("Amici's East Coast Pizzeria", null, 37.97338, -122.5305))
        assertNull(s.lookup("My Thai Restaurant", null, 37.9760, -122.5302))
    }

    // ---- Montgomery County, Maryland (Socrata, by name and street number)

    @Test fun montgomeryQueryAndParse() {
        val s = src("us-md-montgomery")
        assertEquals(
            "https://data.montgomerycountymd.gov/resource/dkrp-gr48.json?\$select=registration_number%2Cbusiness_name%2Caddress%2Ccity%2Czip%2Cinspection_start_date%2Cstatus" +
                "&\$where=%28upper%28business_name%29%20like%20%27%25MARIACHI%25%27%20OR%20upper%28business_name%29%20like%20%27%25GRILL%25%27%29%20AND%20upper%28address%29%20like%20%27%2511301%25%27&\$order=inspection_start_date%20DESC&\$limit=100",
            s.queryUrl("Mi Mariachi Bar & Grill", "11301 Fern St, Silver Spring, MD 20902", 39.0366, -77.0301),
        )
        val p = s.parse(json("montgomery_md.json")).single()
        assertEquals("Passed inspection", p.second.headline)
        assertEquals(InspectionStatus.PASS, p.second.status)
        assertEquals("2026-11-17", p.second.lastDate)
    }

    @Test fun montgomeryFailAndClosedWords() {
        val a = InspectionAuthorities.all.first { it.id == "us-md-montgomery" }
        fun v(s: String) = verdictOf(Json.parseToJsonElement("""{"status":"$s"}""") as kotlinx.serialization.json.JsonObject, a.scale)
        assertEquals(InspectionStatus.FAIL, v("Fail")!!.status)
        assertEquals(InspectionStatus.CLOSED, v("Closed With Complaint")!!.status)
        assertNull(v("Incomplete"))
        assertNull(v("Cancelled"))
    }

    // ---- Boston (CKAN datastore SQL)

    @Test fun bostonQueryAndParse() {
        val s = src("us-ma-boston")
        assertEquals(
            "https://data.boston.gov/api/3/action/datastore_search_sql?sql=SELECT%20%22licenseno%22%2C%22businessname%22%2C%22dbaname%22%2C%22address%22%2C%22city%22%2C%22zip%22%2C%22location%22%2C%22resultdttm%22%2C%22violation%22%2C%22result%22" +
                "%20FROM%20%224582bec6-2b4f-4f9e-bc55-cbaa73117f4c%22%20WHERE%20%28UPPER%28%22businessname%22%29%20LIKE%20%27%25OYSTER%25%27%20OR%20UPPER%28%22businessname%22%29%20LIKE%20%27%25UNION%25%27%29%20AND%20UPPER%28%22address%22%29%20LIKE%20%27%2541%25%27" +
                "%20AND%20%22resultdttm%22%20IS%20NOT%20NULL%20ORDER%20BY%20%22resultdttm%22%20DESC%20LIMIT%20100",
            s.queryUrl("Union Oyster House", "41 Union St, Boston, MA 02108", 42.36127, -71.05688),
        )
        val list = s.parse(json("boston_union.json"))
        val union = list.first { it.first.name == "UNION OYSTER HOUSE" }.second
        assertEquals("Passed inspection", union.headline)
        assertEquals("2026-11-06", union.lastDate)
        assertEquals(InspectionStatus.PASS, union.status)
    }

    @Test fun bostonLookupAndNoMatchForAnotherPlaceNextDoor() = runBlocking {
        val s = src("us-ma-boston", fake(text("boston_union.json")))
        assertNotNull(s.lookup("Union Oyster House", "41 Union St, Boston, MA 02108", 42.36127, -71.05688))
        assertNull(s.lookup("Green Dragon Tavern", "41 Union St, Boston, MA 02108", 42.36127, -71.05688))
    }

    @Test fun aFeedFailureIsAFetchErrorNotAnEmptyAnswer() {
        val s = src("us-ma-boston", fake("<html>not json</html>"))
        var failed = false
        try {
            runBlocking { s.lookup("Union Oyster House", "41 Union St, Boston, MA 02108", 42.36127, -71.05688) }
        } catch (e: InspectionFetchException) {
            failed = true
        }
        assertTrue(failed)
    }

    // ---- Douglas County, Nebraska (ArcGIS FeatureServer, by position)

    @Test fun omahaQueryAndParse() {
        val s = src("us-ne-douglas")
        assertEquals(
            "https://services.arcgis.com/pDAi2YK0L0QxVJHj/arcgis/rest/services/Restaurant_Inspections/FeatureServer/14/query?f=json&where=1%3D1&geometry=-95.935180%2C41.256400&geometryType=esriGeometryPoint&inSR=4326" +
                "&spatialRel=esriSpatialRelIntersects&distance=80&units=esriSRUnit_Meter&outFields=firm_number%2Cest_name%2Cest_address%2Cest_city%2Cest_zip%2Cinspection_date%2Crating&returnGeometry=true&outSR=4326&orderByFields=inspection_date%20DESC&resultRecordCount=50",
            s.queryUrl("Wilson & Washburn", "1407 Harney St, Omaha, NE 68102", 41.2564, -95.93518),
        )
        val list = s.parse(json("omaha_douglas.json"))
        val p = list.first { it.first.name == "Wilson & Washburn" }
        assertEquals("Grade A", p.second.headline)
        assertEquals(InspectionStatus.PASS, p.second.status)
        assertEquals("2026-07-29", p.second.lastDate)
        assertEquals(41.2564, p.first.lat, 1e-3)
        assertEquals(-95.9352, p.first.lng, 1e-3)
    }

    @Test fun omahaLookupMatchesByTheGeometryOfTheFeature() = runBlocking {
        val s = src("us-ne-douglas", fake(text("omaha_douglas.json")))
        assertNotNull(s.lookup("Wilson and Washburn", null, 41.25641, -95.93517))
        assertNull(s.lookup("Wilson and Washburn", null, 41.2600, -95.9352))
    }

    @Test fun gradeLettersMapToTheFourLevels() {
        val a = InspectionAuthorities.all.first { it.id == "us-ne-douglas" }
        fun v(g: String) = verdictOf(Json.parseToJsonElement("""{"rating":"$g"}""") as kotlinx.serialization.json.JsonObject, a.scale)
        assertEquals(InspectionStatus.PASS, v("A")!!.status)
        assertEquals(InspectionStatus.CONDITIONAL, v("B")!!.status)
        assertEquals(InspectionStatus.FAIL, v("C")!!.status)
        assertEquals(InspectionStatus.FAIL, v("D")!!.status)
        assertNull(v("NA"))
    }

    @Test fun aVisitDatedAheadIsNotAResult() {
        val soon = GenericInspectionSource(InspectionAuthorities.all.first { it.id == "us-ne-douglas" }, none) { "2026-08-01" }
        // the fixture's newest visit for this premises is 2026-07-29; one scheduled for later is dropped
        assertEquals("2026-07-29", soon.parse(json("omaha_douglas.json")).first { it.first.name == "Wilson & Washburn" }.second.lastDate)
        val early = GenericInspectionSource(InspectionAuthorities.all.first { it.id == "us-ne-douglas" }, none) { "2026-07-01" }
        assertTrue(early.parse(json("omaha_douglas.json")).none { it.first.name == "Wilson & Washburn" && it.second.lastDate > "2026-07-01" })
    }

    // ---- Louisville Metro (ArcGIS table, by name and street number)

    @Test fun louisvilleQueryAndParse() {
        val s = src("us-ky-louisville")
        assertEquals(
            "https://services1.arcgis.com/79kfd2K6fskCAkyg/arcgis/rest/services/FoodServiceData/FeatureServer/0/query?f=json&where=%28UPPER%28EstablishmentName%29%20LIKE%20%27%25PROOF%25%27%20OR%20UPPER%28EstablishmentName%29%20LIKE%20%27%25MAIN%25%27%29%20AND%20UPPER%28Address%29%20LIKE%20%27%25702%25%27" +
                "&outFields=EstablishmentID%2CEstablishmentName%2CPlaceName%2CAddress%2CCity%2CZip%2CInspectionDate%2CGrade&returnGeometry=false&outSR=4326&orderByFields=InspectionDate%20DESC&resultRecordCount=100",
            s.queryUrl("Proof on Main", "702 W Main St, Louisville, KY 40202", 38.2570, -85.7650),
        )
        val p = s.parse(json("louisville_ky.json")).single()
        assertEquals("PROOF ON MAIN", p.first.name)
        assertEquals("Grade A", p.second.headline)
        assertEquals("2026-11-18", p.second.lastDate)
        assertEquals(3, p.second.history.size)
    }

    @Test fun louisvilleLookupMatchesByAddress() = runBlocking {
        val s = src("us-ky-louisville", fake(text("louisville_ky.json")))
        assertNotNull(s.lookup("Proof on Main", "702 W Main St, Louisville, KY 40202", 38.2570, -85.7650))
        assertNull(s.lookup("Proof on Main", "710 W Main St, Louisville, KY 40202", 38.2570, -85.7650))
    }
}
