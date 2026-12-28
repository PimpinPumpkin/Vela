package app.vela.core.safety

import app.vela.core.model.LatLng
import java.io.File
import java.time.LocalDate
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Europe at municipality or district level from each statistics office's own table (Finland, Norway, Denmark, Germany,
 * Poland, Portugal). Expected unit names and keys were read from the baked outlines by an independent point-in-polygon script, not from the Kotlin locator.
 */
class EuropeMunicipalTest {
    private class Place(val label: String, val p: LatLng, val key: String, val name: String)
    private class Country(
        val id: String, val resource: String, val level: String, val capital: Place, val mid: Place, val rural: Place, val across: LatLng,
        val minUnits: Int, val strictSum: Boolean,
    )

    private val countries = listOf(
        Country(
            "fi-statfin", "fi_kunta.json", "municipality level",
            Place("capital", LatLng(60.1699, 24.9384), "KU091", "Helsinki"), Place("mid", LatLng(62.2426, 25.7473), "KU179", "Jyväskylä"),
            Place("rural", LatLng(69.9087, 27.0270), "KU890", "Utsjoki"), LatLng(59.33, 18.07), 300, false,
        ),
        Country(
            "no-ssb", "no_kommune.json", "municipality level",
            Place("capital", LatLng(59.9139, 10.7522), "0301", "Oslo"), Place("mid", LatLng(69.6492, 18.9553), "5501", "Tromsø"),
            Place("rural", LatLng(62.5744, 11.3849), "5025", "Røros"), LatLng(59.33, 18.07), 330, true,
        ),
        Country(
            "dk-statbank", "dk_kommune.json", "municipality level",
            Place("capital", LatLng(55.6761, 12.5683), "101", "Copenhagen"), Place("mid", LatLng(56.1629, 10.2039), "751", "Aarhus"),
            Place("rural", LatLng(57.2609, 10.9921), "825", "Læsø"), LatLng(55.60, 13.00), 95, false,
        ),
        Country(
            "de-kreis", "de_kreise.json", "district level",
            // Hamburg stands in for Berlin, whose neighborhood table answers before this one (NeighborhoodSourcesTest pins it).
            Place("large city", LatLng(53.5511, 9.9937), "02000", "Hamburg"), Place("mid", LatLng(47.9990, 7.8421), "08311", "Freiburg im Breisgau"),
            Place("rural", LatLng(53.0746, 11.8603), "12070", "Prignitz"), LatLng(48.58, 7.75), 400, true,
        ),
        Country(
            "pl-police", "pl_powiaty.json", "district level",
            Place("capital", LatLng(52.2297, 21.0122), "071412865000", "Warsaw"), Place("mid", LatLng(53.7784, 20.4801), "042815662000", "Olsztyn"),
            Place("rural", LatLng(49.43, 22.59), "061813301000", "Bieszczady County"), LatLng(54.6872, 25.2797), 370, true,
        ),
        Country(
            "pt-concelho", "pt_concelhos.json", "municipality level",
            Place("capital", LatLng(38.7223, -9.1393), "1106", "Lisbon"), Place("mid", LatLng(40.2033, -8.4103), "0603", "Coimbra"),
            Place("rural", LatLng(37.6406, -7.6616), "0209", "Mértola"), LatLng(37.39, -5.99), 300, true,
        ),
    )

    /** The second round (Garda station, district and commune levels). */
    private val round2 = listOf(
        Country(
            "ie-cso", "ie_garda.json", "Garda station area level",
            Place("capital", LatLng(53.3498, -6.2603), "62301", "Store Street"), Place("mid", LatLng(52.8463, -8.9807), "21102", "Ennis"),
            Place("rural", LatLng(54.2255, -9.9863), "22104", "Belmullet"), LatLng(54.5973, -5.9301), 560, true,
        ),
        Country(
            "cz-policie", "cz_obce.json", "municipality level",
            Place("capital", LatLng(50.0755, 14.4378), "554782", "Prague"), Place("mid", LatLng(49.5938, 17.2509), "500496", "Olomouc"),
            Place("rural", LatLng(49.0307, 13.5784), "550337", "Kvilda"), LatLng(51.05, 13.74), 6200, true,
        ),
        Country(
            "be-police", "be_communes.json", "municipality level",
            Place("capital", LatLng(50.8467, 4.3525), "21004", "Brussels"), Place("mid", LatLng(50.4674, 4.8719), "92094", "Namur"),
            Place("rural", LatLng(50.0, 5.2), "84035", "Libin"), LatLng(50.6292, 3.0573), 560, false,
        ),
        Country(
            "lt-ird", "lt_savivaldybes.json", "municipality level",
            Place("capital", LatLng(54.6872, 25.2797), "13", "Vilnius"), Place("mid", LatLng(54.8985, 23.9036), "19", "Kaunas"),
            Place("rural", LatLng(55.73, 26.25), "43", "Zarasai district"), LatLng(56.95, 24.1), 59, true,
        ),
        Country(
            "si-police", "si_upravne_enote.json", "district level",
            Place("capital", LatLng(46.0569, 14.5058), "24", "Ljubljana"), Place("mid", LatLng(46.5547, 15.6459), "64", "Maribor"),
            Place("rural", LatLng(45.64, 14.86), "16", "Kočevje"), LatLng(45.815, 15.98), 58, false,
        ),
    )

    private class Http : SafetyHttp {
        override suspend fun get(url: String, headers: Map<String, String>, body: String?): SafetyReply? = null
    }

    private val fetcher = SafetyFetcher(Http())
    private val req = { p: LatLng -> SafetyRequest(p, SafetyWindow(LocalDate.of(2026, 12, 1))) }

    private fun answer(p: LatLng, iso: String): SafetyAssessment =
        runBlocking { SafetyRepository(SafetySources.default(fetcher), world = SafetyWorldSource()).assess(p, iso) } ?: error("no answer at $p")

    private fun source(id: String): SafetySource = EuropeMunicipal.sources(fetcher).first { it.id == id }

    private fun raw(resource: String): JsonObject =
        Json.parseToJsonElement(File(EuropeMunicipalTest::class.java.getResource("/app/vela/core/safety/$resource")!!.toURI()).readText()) as JsonObject

    private fun gzSize(resource: String): Int {
        val out = java.io.ByteArrayOutputStream()
        java.util.zip.GZIPOutputStream(out).use { it.write(File(EuropeMunicipalTest::class.java.getResource("/app/vela/core/safety/$resource")!!.toURI()).readBytes()) }
        return out.size()
    }

    private fun tables(list: List<Country>) {
        for (c in list) {
            val t = AreaTables.load(c.resource)
            assertTrue("${c.id} units ${t.rows.size}", t.rows.size >= c.minUnits)
            assertEquals(c.id, t.rows.keys, t.rings.keys)
            assertTrue(c.id, t.rows.values.all { it.residents > 0 && (it.violence != null || it.theft != null) })
            assertEquals(c.id, t.rows.values.sumOf { it.residents }, t.ref!!.residents)
            assertEquals(c.id, t.rows.values.sumOf { it.violence ?: 0 }, t.ref!!.violence)
            assertTrue(c.id + " period", t.period.contains("202"))
            assertTrue(c.id + " size", gzSize(c.resource) < 600_000)
        }
    }

    @Test fun `every table holds its units with residents, counts and outlines and a reference row that is the sum`() = tables(countries)

    @Test fun `every table holds its units with residents, counts and outlines and a reference row that is the sum, round two countries`() = tables(round2)

    private fun resolve(list: List<Country>) {
        for (c in list) {
            val t = AreaTables.load(c.resource)
            for (pl in listOf(c.capital, c.mid, c.rural)) {
                val k = runBlocking { EuropeMunicipal.LOCATOR.locate(fetcher, t, pl.p.lat, pl.p.lng) }
                assertEquals("${c.id} ${pl.label}", pl.key, k?.key)
                assertEquals("${c.id} ${pl.label} name", pl.name, t.rows[pl.key]?.name)
            }
        }
    }

    @Test fun `the capital, a mid-size town and a rural municipality resolve to their own unit`() = resolve(countries)

    @Test fun `the capital, a mid-size town and a rural municipality resolve to their own unit, round two countries`() = resolve(round2)

    private fun chain(list: List<Country>) {
        for (c in list) for (pl in listOf(c.capital, c.mid, c.rural)) {
            val iso = EuropeMunicipal.countries.first { it.id == c.id }.iso
            assertEquals("${c.id} ${pl.label} profile", c.id, SafetyProfiles.matching(pl.p, iso).firstOrNull()?.sourceId)
            val a = answer(pl.p, iso)
            assertEquals("${c.id} ${pl.label} source", c.id, a.sourceId)
            assertEquals("${c.id} ${pl.label} area", pl.name, a.areaName)
            assertEquals("${c.id} ${pl.label} tier", c.level, a.tierLabel)
            assertNotNull(a.classification)
        }
    }

    @Test fun `the first matching profile of each of those places is the country table and the full chain answers at its level`() = chain(countries)

    @Test fun `the first matching profile of each of those places is the country table and the full chain answers at its level, round two countries`() = chain(round2)

    private fun figures(list: List<Country>) {
        for (c in list) {
            val t = AreaTables.load(c.resource)
            for (pl in listOf(c.capital, c.mid, c.rural)) {
                val d = runBlocking { source(c.id).load(req(pl.p)) } as? AreaData ?: error("no data ${c.id} ${pl.label}")
                val row = t.rows[pl.key]!!
                assertEquals(row.name, d.areaName)
                assertEquals(row.residents, d.residents)
                if (row.violence != null) assertEquals(row.violence, d.counts[SafetyCategory.VIOLENCE])
                if (row.robbery != null) assertEquals(row.robbery, d.counts[SafetyCategory.ROBBERY])
                if (row.vehicle != null) assertEquals(row.vehicle, d.counts[SafetyCategory.VEHICLE])
                assertEquals(t.period, d.period)
            }
        }
    }

    @Test fun `the answered figures equal the baked row`() = figures(countries)

    @Test fun `the answered figures equal the baked row, round two countries`() = figures(round2)

    private fun across(list: List<Country>) {
        for (c in list) {
            val t = AreaTables.load(c.resource)
            assertNull(c.id, runBlocking { EuropeMunicipal.LOCATOR.locate(fetcher, t, c.across.lat, c.across.lng) })
            val d = runBlocking { source(c.id).load(req(c.across)) }
            assertTrue("${c.id} fell through", d == null || d.sourceId != c.id)
        }
    }

    @Test fun `a point across the border is in no unit and falls through to the next source`() = across(countries)

    @Test fun `a point across the border is in no unit and falls through to the next source, round two countries`() = across(round2)

    @Test fun `a city district inside its surrounding land district reads as the city`() {
        val t = AreaTables.load("pl_powiaty.json")
        assertEquals("060611163000", runBlocking { EuropeMunicipal.LOCATOR.locate(fetcher, t, 51.2465, 22.5684) }?.key) // Lublin city
        assertEquals("060611020000", runBlocking { EuropeMunicipal.LOCATOR.locate(fetcher, t, 50.8, 23.2) }?.key) // Zamosc district
    }

    @Test fun `an edge point within 600 m reads the nearest unit, a far one reads none`() {
        val ring = doubleArrayOf(55.00, -4.00, 55.00, -3.98, 55.02, -3.98, 55.02, -4.00)
        val ix = EuropeMunicipal.Index(AreaTable("2025", "the rate", null, emptyMap(), mapOf("U1" to listOf(ring))))
        val mLng = 111_320.0 * Math.cos(Math.toRadians(55.01))
        assertEquals("U1", ix.keyAt(55.01, -3.99))
        assertEquals("U1", ix.keyNear(55.01, -4.0 - 300.0 / mLng))
        assertNull(ix.keyNear(55.01, -4.0 - 900.0 / mLng))
    }

    @Test fun `a town enclosed by a surrounding district reads as the town`() {
        val t = AreaTables.load("de_kreise.json")
        val bamberg = LatLng(49.8917, 10.8869)
        assertEquals("09461", runBlocking { EuropeMunicipal.LOCATOR.locate(fetcher, t, bamberg.lat, bamberg.lng) }?.key)
        // a village of the surrounding district, away from the city
        assertEquals("09471", runBlocking { EuropeMunicipal.LOCATOR.locate(fetcher, t, 49.9772, 10.8330) }?.key)
    }

    /** The 600 m edge rule on the real round-two tables: a point 300 m beyond the northernmost outline vertex still reads that unit, 900 m beyond reads none. */
    @Test fun `round two tables read an edge point within 600 m and not one 900 m beyond`() {
        val northmost = listOf(
            Triple("ie-cso", LatLng(55.383, -7.382), "12203"),
            Triple("cz-policie", LatLng(51.055, 14.318), "545708"),
            Triple("be-police", LatLng(51.505, 4.776), "13014"),
            Triple("lt-ird", LatLng(56.45, 24.875), "36"),
            Triple("si-police", LatLng(46.877, 16.233), "36"),
        )
        for ((id, v, key) in northmost) {
            val c = EuropeMunicipal.countries.first { it.id == id }
            val ix = EuropeMunicipal.Index(AreaTables.load(c.resource))
            val mLat = 1.0 / 111_320.0
            assertEquals("$id 300 m", key, ix.keyNear(v.lat + 300.0 * mLat, v.lng))
            assertNull("$id 900 m", ix.keyNear(v.lat + 900.0 * mLat, v.lng))
        }
    }

    private fun nums(o: JsonObject, k: String): List<Double?> = (o[k] as? JsonArray)?.map { (it as? JsonPrimitive)?.content?.toDoubleOrNull() } ?: emptyList()

    private fun totals(list: List<Country>) {
        for (c in list) {
            val o = raw(c.resource)
            val units = (o["u"] as JsonObject).values.map { (it as JsonArray).map { e -> (e as? JsonPrimitive)?.content?.toDoubleOrNull() } }
            val nat = nums(o, "nat")
            val unplaced = nums(o, "unplaced")
            val ref = (o["ref"] as JsonArray).map { (it as? JsonPrimitive)?.content?.toDoubleOrNull() }
            var checked = 0
            // row columns: 2 violence, 3 robbery, 4 vehicle, 5 person theft, 6 theft; nat and unplaced are indexed from violence
            for (i in 2..6) {
                val n = nat.getOrNull(i - 2) ?: continue
                val sum = units.sumOf { it[i] ?: 0.0 }
                if (ref[i] == null) continue // a kind outside 1 percent is dropped from the table by the bake
                // Finland and Denmark: the office's own "abroad" and "unknown place" rows hold the rest; the municipalities plus those rows are the national total
                val total = if (c.strictSum) sum else sum + (unplaced.getOrNull(i - 2) ?: 0.0)
                assertTrue("${c.id} col $i units $sum national $n", Math.abs(total - n) / n <= 0.01)
                checked++
            }
            assertTrue("${c.id} kinds checked $checked", checked >= 2)
        }
    }

    @Test fun `table totals are within 1 percent of the office's national total`() = totals(countries)

    @Test fun `table totals are within 1 percent of the office's national total, round two countries`() = totals(round2)

    /** English display names. No shown name carries a native generic unit word; a changed row keeps its official name as the never-shown eighth field. */
    private val genericWords = Regex(
        "(^|[\\s(,-])(savivaldyb\\w*|rajono|miesto|powiat|okres|obec|gemeinde|landkreis|kreisfreie|stadtkreis|kommune|kunta|kaupunki|concelho|upravna|enota|commune|gemeente)($|[\\s),-])",
        RegexOption.IGNORE_CASE,
    )

    @Test fun `no display name of any Europe table holds a native generic unit word`() {
        for (c in EuropeMunicipal.countries) {
            val bad = AreaTables.load(c.resource).rows.values.map { it.name }.filter { genericWords.containsMatchIn(it) }
            assertTrue("${c.id} names with a generic unit word: ${bad.take(5)}", bad.isEmpty())
        }
    }

    @Test fun `English names read the way English text names the unit and a city and its rural unit never share a label`() {
        val lt = AreaTables.load("lt_savivaldybes.json").rows
        assertEquals("Trakai district", lt["79"]?.name)
        assertEquals("Kaunas", lt["19"]?.name)
        assertTrue("Kaunas district", lt.values.any { it.name == "Kaunas district" })
        assertEquals("a Lithuanian unit label is shown once", lt.size, lt.values.map { it.name }.toSet().size)
        assertEquals("Warsaw", AreaTables.load("pl_powiaty.json").rows["071412865000"]?.name)
        val pl = AreaTables.load("pl_powiaty.json").rows.values.map { it.name }
        assertEquals("a Polish unit label is shown once", pl.size, pl.toSet().size)
        assertTrue(pl.containsAll(listOf("Brzeg County", "Brzesko County", "Kraków", "Kraków County")))
    }

    @Test fun `a changed name keeps the official original as the never-shown eighth field`() {
        val u = raw("lt_savivaldybes.json")["u"] as JsonObject
        assertEquals("Trakų rajono savivaldybė", ((u["79"] as JsonArray)[7] as JsonPrimitive).content)
        val pl = raw("pl_powiaty.json")["u"] as JsonObject
        assertEquals("Powiat bieszczadzki", ((pl["061813301000"] as JsonArray)[7] as JsonPrimitive).content)
        // a row that needed no change carries no eighth field
        val fi = (raw("fi_kunta.json")["u"] as JsonObject).values.map { (it as JsonArray).size }
        assertTrue(fi.all { it == 7 })
    }

    @Test fun `no two Polish units share one outline and the two Brzeg counties sit apart`() {
        val t = AreaTables.load("pl_powiaty.json")
        val firsts = t.rings.values.map { it.first().take(6).joinToString(",") }
        assertEquals("every Polish unit has its own outline", firsts.size, firsts.toSet().size)
        val brzeg = EuropeMunicipal.LOCATOR.let { loc -> runBlocking { loc.locate(fetcher, t, 50.87, 17.47) }?.key }
        val brzesko = runBlocking { EuropeMunicipal.LOCATOR.locate(fetcher, t, 49.97, 20.60) }?.key
        assertEquals("Brzeg County", t.rows[brzeg]?.name)
        assertEquals("Brzesko County", t.rows[brzesko]?.name)
    }

    /** Outcome 3: a Garda sub-district with no station is joined only to a neighbor of its own county and division. */
    @Test fun `Stepaside is read in its own Dublin district and not in the Wicklow one across the county line`() {
        val t = AreaTables.load("ie_garda.json")
        val stepaside = runBlocking { EuropeMunicipal.LOCATOR.locate(fetcher, t, 53.2420, -6.2000) }?.key
        assertEquals("Cabinteely", t.rows[stepaside]?.name)
        val enniskerry = runBlocking { EuropeMunicipal.LOCATOR.locate(fetcher, t, 53.2000, -6.1700) }?.key
        assertEquals("Enniskerry", t.rows[enniskerry]?.name)
        assertTrue("different units", stepaside != enniskerry)
    }
}
