package app.vela.core.safety

import app.vela.core.model.LatLng
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.int
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Nigeria by state (NBS 2017) and Tanzania by region (NBS / Police 2025), one generic loader over bundled outlines. */
class AfricaSubnationalTest {
    private class Http : SafetyHttp {
        override suspend fun get(url: String, headers: Map<String, String>, body: String?): SafetyReply? = null
    }

    private val fetcher = SafetyFetcher(Http())
    private fun answer(p: LatLng): SafetyAssessment? =
        runBlocking { SafetyRepository(SafetySources.default(fetcher), world = SafetyWorldSource()).assess(p) }
    private fun load(id: String, p: LatLng): SafetyData? =
        runBlocking { AfricaSubnational.sources(fetcher).first { it.id == id }.load(SafetyRequest(p, SafetyWindow(java.time.LocalDate.of(2026, 12, 1)))) }

    private val abuja = LatLng(9.0765, 7.3986)
    private val lagos = LatLng(6.5244, 3.3792)
    private val kano = LatLng(12.0022, 8.5920)
    private val portHarcourt = LatLng(4.8156, 7.0498)
    private val dodoma = LatLng(-6.1630, 35.7516)
    private val dar = LatLng(-6.7924, 39.2083)
    private val mwanza = LatLng(-2.5164, 32.9175)
    private val zanzibar = LatLng(-6.1659, 39.2026)

    @Test fun `the first profile of a Nigerian or Tanzanian place is its own table, never a neighbor's`() {
        for (p in listOf(abuja, lagos, kano, portHarcourt)) assertEquals(p.toString(), "ng-state", SafetyProfiles.at(p, "NG")?.sourceId)
        for (p in listOf(dodoma, dar, mwanza, zanzibar)) assertEquals(p.toString(), "tz-region", SafetyProfiles.at(p, "TZ")?.sourceId)
        for (p in listOf(LatLng(-17.8292, 31.0522), LatLng(-20.1325, 28.6265))) assertEquals(p.toString(), "zw-province", SafetyProfiles.at(p, "ZW")?.sourceId)
        for (p in listOf(LatLng(-1.2864, 36.8172), LatLng(-4.0435, 39.6682))) assertEquals(p.toString(), "ke-county", SafetyProfiles.at(p, "KE")?.sourceId)
        assertEquals("rw-province", SafetyProfiles.at(LatLng(-1.9441, 30.0619), "RW")?.sourceId)
    }

    @Test fun `the capital and three more Nigerian cities answer at state level`() {
        val names = mapOf(abuja to "Federal Capital Territory", lagos to "Lagos", kano to "Kano", portHarcourt to "Rivers")
        for ((p, name) in names) {
            val a = answer(p) ?: error("no answer at $p")
            assertEquals(p.toString(), "ng-state", a.sourceId)
            assertEquals(name, a.areaName)
            assertEquals("state level", a.tierLabel)
            assertNotNull(a.classification)
        }
    }

    @Test fun `Dodoma and three more Tanzanian places answer at region level`() {
        val names = mapOf(dodoma to "Dodoma", dar to "Dar es Salaam", mwanza to "Mwanza", zanzibar to "Mjini Magharibi")
        for ((p, name) in names) {
            val a = answer(p) ?: error("no answer at $p")
            assertEquals(p.toString(), "tz-region", a.sourceId)
            assertEquals(name, a.areaName)
            assertEquals("region level", a.tierLabel)
        }
    }

    @Test fun `Harare and Bulawayo answer at province level for one quarter`() {
        for ((p, name) in mapOf(LatLng(-17.8292, 31.0522) to "Harare", LatLng(-20.1325, 28.6265) to "Bulawayo")) {
            val a = answer(p) ?: error("no answer at $p")
            assertEquals("zw-province", a.sourceId); assertEquals(name, a.areaName); assertEquals("province level", a.tierLabel)
        }
        val h = load("zw-province", LatLng(-17.8292, 31.0522)) as AreaData
        val row = AreaTables.load("zw_provinces.json").rows["harare"]!!
        assertEquals(row.violence, h.counts[SafetyCategory.VIOLENCE]); assertEquals("the fourth quarter of 2025", h.period)
    }

    @Test fun `Nairobi and Kigali answer at county and province level`() {
        val n = answer(LatLng(-1.2864, 36.8172)) ?: error("no answer")
        assertEquals("ke-county", n.sourceId); assertEquals("Nairobi City", n.areaName); assertEquals("county level", n.tierLabel)
        val d = load("ke-county", LatLng(-1.2864, 36.8172)) as AreaData
        val row = AreaTables.load("ke_counties.json").rows["nairobi"]!!
        assertEquals(row.violence, d.counts[SafetyCategory.VIOLENCE]); assertEquals(row.robbery, d.counts[SafetyCategory.ROBBERY]); assertEquals("2021", d.period)
        val g = answer(LatLng(-1.9441, 30.0619)) ?: error("no answer")
        assertEquals("rw-province", g.sourceId); assertEquals("City of Kigali", g.areaName)
    }

    @Test fun `figures at a city equal the baked row`() {
        val ng = AreaTables.load("ng_states.json")
        val lagosRow = ng.rows["lagos"]!!
        val d = load("ng-state", lagos) as AreaData
        assertEquals(lagosRow.violence, d.counts[SafetyCategory.VIOLENCE])
        assertEquals(lagosRow.robbery, d.counts[SafetyCategory.ROBBERY])
        assertEquals(lagosRow.theft, d.counts[SafetyCategory.THEFT_PERSON])
        assertTrue(d.generalTheft)
        assertEquals(lagosRow.residents, d.residents)
        assertEquals("2017", d.period)
        val tz = AreaTables.load("tz_regions.json")
        val darRow = tz.rows["Dar es Salaam"]!!
        val t = load("tz-region", dar) as AreaData
        assertEquals(darRow.violence, t.counts[SafetyCategory.VIOLENCE])
        assertEquals(darRow.robbery, t.counts[SafetyCategory.ROBBERY])
        assertEquals(darRow.vehicle, t.counts[SafetyCategory.VEHICLE])
        assertEquals("2025", t.period)
    }

    @Test fun `a sweep of regional capitals reads each its own unit`() {
        val ng = mapOf(
            LatLng(7.3775, 3.9470) to "oyo", LatLng(6.4584, 7.5464) to "enugu", LatLng(11.8333, 13.15) to "borno", LatLng(10.5105, 7.4165) to "kaduna",
            LatLng(6.3350, 5.6037) to "edo", LatLng(9.9167, 8.8833) to "plateau", LatLng(12.9908, 7.6018) to "katsina", LatLng(5.0377, 7.9128) to "akwaibom",
        )
        val t = AreaTables.load("ng_states.json")
        for ((p, key) in ng) assertEquals(p.toString(), key, t.keyAt(p.lat, p.lng) ?: AreaEdge.keyNear(t, p.lat, p.lng))
        val tz = mapOf(
            LatLng(-3.3869, 36.6830) to "Arusha", LatLng(-8.9094, 33.4606) to "Mbeya", LatLng(-5.0689, 39.0988) to "Tanga", LatLng(-4.8769, 29.6269) to "Kigoma",
            LatLng(-10.2736, 40.1828) to "Mtwara", LatLng(-2.8714, 32.2349) to "Geita", LatLng(-1.3314, 31.8120) to "Kagera", LatLng(-6.8211, 37.6595) to "Morogoro",
            LatLng(-7.7700, 35.6914) to "Iringa", LatLng(-3.3667, 37.3333) to "Kilimanjaro", LatLng(-5.0833, 32.8167) to "Tabora", LatLng(-5.2476, 39.7677) to "Kusini Pemba", LatLng(-5.0586, 39.7289) to "Kaskazini Pemba",
        )
        val zw = mapOf(
            LatLng(-17.8292, 31.0522) to "harare", LatLng(-20.1325, 28.6265) to "bulawayo", LatLng(-18.9707, 32.6709) to "manicaland", LatLng(-19.4500, 29.8167) to "midlands",
            LatLng(-20.0744, 30.8328) to "masvingo", LatLng(-17.3667, 30.2) to "mashonalandwest",
        )
        val z = AreaTables.load("zw_provinces.json")
        for ((p, key) in zw) assertEquals(p.toString(), key, z.keyAt(p.lat, p.lng) ?: AreaEdge.keyNear(z, p.lat, p.lng))
        val ke = mapOf(
            LatLng(-1.2864, 36.8172) to "nairobi", LatLng(-4.0435, 39.6682) to "mombasa", LatLng(-0.0917, 34.7680) to "kisumu", LatLng(-0.3031, 36.0800) to "nakuru",
            LatLng(0.5143, 35.2698) to "uasingishu", LatLng(-0.4532, 39.6461) to "garissa", LatLng(-0.4167, 36.95) to "nyeri", LatLng(0.0467, 37.6490) to "meru",
            LatLng(0.2827, 34.7519) to "kakamega", LatLng(3.1191, 35.5973) to "turkana", LatLng(-1.5177, 37.2634) to "machakos", LatLng(-0.6817, 34.7667) to "kisii",
            LatLng(-1.0333, 37.0693) to "kiambu", LatLng(-0.7210, 37.1526) to "muranga",
        )
        val k = AreaTables.load("ke_counties.json")
        for ((p, key) in ke) assertEquals(p.toString(), key, k.keyAt(p.lat, p.lng) ?: AreaEdge.keyNear(k, p.lat, p.lng))
        val rw = mapOf(
            LatLng(-1.9441, 30.0619) to "cityofkigali", LatLng(-1.4998, 29.6344) to "north", LatLng(-2.5967, 29.7394) to "south",
            LatLng(-1.7028, 29.2564) to "west", LatLng(-1.9487, 30.4347) to "east",
        )
        val w = AreaTables.load("rw_provinces.json")
        for ((p, key) in rw) assertEquals(p.toString(), key, w.keyAt(p.lat, p.lng) ?: AreaEdge.keyNear(w, p.lat, p.lng))
        val ug = mapOf(
            LatLng(2.7747, 32.2990) to "Gulu", LatLng(-0.6072, 30.6545) to "Mbarara", LatLng(2.2499, 32.8998) to "Lira", LatLng(-0.3136, 31.7350) to "Masaka",
            LatLng(1.4331, 31.3524) to "Hoima", LatLng(-1.2490, 29.9899) to "Kabale", LatLng(1.0827, 34.1750) to "Mbale", LatLng(1.7147, 33.6111) to "Soroti",
        )
        val u = AreaTables.load("ug_districts.json")
        for ((p, name) in ug) assertEquals(p.toString(), name, u.rows[u.keyAt(p.lat, p.lng) ?: AreaEdge.keyNear(u, p.lat, p.lng)]?.name)
        val gh = mapOf(
            LatLng(5.6037, -0.1870) to "greateraccra", LatLng(6.6885, -1.6244) to "ashanti", LatLng(9.4034, -0.8424) to "northern", LatLng(4.8962, -1.7554) to "western",
            LatLng(6.6012, 0.4713) to "volta", LatLng(10.7856, -0.8514) to "uppereast", LatLng(10.0601, -2.5099) to "upperwest", LatLng(5.1053, -1.2466) to "central",
            LatLng(6.0940, -0.2593) to "eastern", LatLng(7.3349, -2.3123) to "brongahafo",
        )
        val h = AreaTables.load("gh_regions.json")
        for ((p, key) in gh) assertEquals(p.toString(), key, h.keyAt(p.lat, p.lng) ?: AreaEdge.keyNear(h, p.lat, p.lng))
        val r = AreaTables.load("tz_regions.json")
        for ((p, key) in tz) assertEquals(p.toString(), key, r.keyAt(p.lat, p.lng) ?: AreaEdge.keyNear(r, p.lat, p.lng))
    }

    @Test fun `a state the report prints inconsistently ships only the block that adds up`() {
        val ng = AreaTables.load("ng_states.json")
        assertNull(ng.rows["ekiti"]); assertNull(ng.rows["yobe"])
        assertNotNull(ng.rows["kaduna"]!!.violence); assertNull(ng.rows["kaduna"]!!.robbery)
        assertNull(ng.rows["ogun"]!!.violence); assertNotNull(ng.rows["ogun"]!!.robbery)
        // the reference sums only the states that publish every column
        val complete = ng.rows.values.filter { it.violence != null && it.robbery != null && it.theft != null }
        assertEquals(complete.sumOf { it.residents }, ng.ref!!.residents)
        assertEquals(complete.sumOf { it.violence!! }, ng.ref!!.violence)
    }

    @Test fun `tables hold units with outlines and the sums equal the reports national totals within one percent`() {
        for ((res, units, ids) in listOf(Triple("ng_states.json", 35, "ng"), Triple("tz_regions.json", 31, "tz"), Triple("zw_provinces.json", 10, "zw"), Triple("ke_counties.json", 47, "ke"), Triple("rw_provinces.json", 5, "rw"), Triple("ug_districts.json", 130, "ug"), Triple("gh_regions.json", 10, "gh"))) {
            val t = AreaTables.load(res)
            assertEquals(ids, units, t.rows.size)
            assertEquals(ids, units, t.rings.size)
            assertTrue(ids, t.rows.values.all { it.residents > 20_000 })
            val checks = (Json.parseToJsonElement(javaClass.getResource("/app/vela/core/safety/$res")!!.readText()) as JsonObject)["checks"] as JsonArray
            assertTrue(ids, checks.isNotEmpty())
            for (c in checks) {
                val o = c as JsonObject
                val national = (o["national"] as JsonPrimitive).int.toDouble(); val sum = (o["sum"] as JsonPrimitive).int.toDouble()
                assertTrue("$res $o", Math.abs(sum - national) / national <= 0.01)
            }
        }
    }

    @Test fun `a point on the coast reads the unit within 600 m and not at 900 m, and a point in a neighbor reads none`() {
        for ((res, key) in listOf("ng_states.json" to "lagos", "tz_regions.json" to "Dar es Salaam")) {
            val t = AreaTables.load(res)
            val ring = t.rings[key]!!.maxByOrNull { it.size }!!
            // the outermost vertex towards the border (Lagos, west to Benin) or the sea (Dar es Salaam, east)
            var bi = 0
            for (i in ring.indices step 2) if (if (key == "lagos") ring[i + 1] < ring[bi + 1] else ring[i + 1] > ring[bi + 1]) bi = i
            val lat = ring[bi]; val lng = ring[bi + 1]
            val mLng = 1.0 / (111_320.0 * Math.cos(Math.toRadians(lat)))
            val sign = if (key == "lagos") -1.0 else 1.0
            fun at(m: Double) = AreaEdge.keyNear(t, lat, lng + sign * m * mLng)
            assertEquals(key, at(300.0))
            assertNull(at(900.0))
        }
        assertNull(load("ng-state", LatLng(6.3703, 2.3912)))   // Cotonou, Benin
        assertNull(load("tz-region", LatLng(-1.2864, 36.8172))) // Nairobi, Kenya
        assertNull(load("zw-province", LatLng(-15.4167, 28.2833))) // Lusaka, Zambia
        assertNull(load("ke-county", LatLng(0.3136, 32.5811)))   // Kampala, Uganda
        assertNull(load("rw-province", LatLng(-3.3614, 29.3599))) // Bujumbura, Burundi
        // the capital is now the Kampala Metropolitan unit (Kampala, Wakiso and Mukono outlines)
        assertEquals("Kampala", (load("ug-district", LatLng(0.3136, 32.5811)) as AreaData).areaName)
        assertEquals("Kampala", (load("ug-district", LatLng(0.3533, 32.7553)) as AreaData).areaName)
        assertNull(load("gh-region", LatLng(6.1319, 1.2228)))     // Lome, Togo
        assertNull(load("gh-region", LatLng(5.3600, -4.0083)))    // Abidjan, Cote d'Ivoire
        assertNull(load("ng-state", LatLng(5.5600, -0.2057)))   // Accra, Ghana
    }

    // ---- Jinja from the KIIRA region, and Malawi's districts as a totals-only table

    @Test fun `Jinja reads the three KIIRA stations the report lists as Jinja Central, East and North`() {
        val a = answer(LatLng(0.4244, 33.2041)) ?: error("no answer")
        assertEquals("ug-district", a.sourceId); assertEquals("Jinja", a.areaName)
        val row = AreaTables.load("ug_districts.json").rows.values.first { it.name == "Jinja" }
        assertEquals(1031, row.violence); assertEquals(220, row.robbery); assertEquals(864, row.theft)   // 2,076 + 865 + 914 = the region's 3,855 cases, offence columns summed
        // the KMP East row "Jinja Road Division" is Kampala's, never Jinja's; Kampala is now the Kampala Metropolitan unit
        assertEquals("Kampala", (load("ug-district", LatLng(0.3136, 32.5811)) as AreaData).areaName)
        assertEquals("Kampala", (load("ug-district", LatLng(0.4044, 32.4594)) as AreaData).areaName)   // Wakiso: the same metropolitan unit
    }

    @Test fun `Malawi reads one all-offenses total per district, the cities counted in their districts`() {
        val t = AreaTables.load("mw_districts.json")
        assertEquals(28, t.rows.size); assertEquals(28, t.rings.size)
        assertTrue(t.rows.values.all { it.violence == null && it.robbery == null && it.vehicle == null && it.person == null && it.theft == null && it.all != null })
        assertTrue(t.rows.values.all { it.residents > 10_000 })
        // 2023 recorded cases: the districts add to the report's 45,490 (printed grand total and overview), within one percent
        val sum = t.rows.values.sumOf { it.all!! }
        assertEquals(45_490, sum); assertEquals(sum, t.ref!!.all)
        assertEquals(10_400, t.rows["lilongwe"]!!.all); assertEquals(5_967, t.rows["blantyre"]!!.all); assertEquals(3_376, t.rows["mzimba"]!!.all)
        // Lilongwe = the district and its city, so its residents are two of the file's 32 units summed
        assertTrue(t.rows["lilongwe"]!!.residents > 2_900_000)
        val checks = (Json.parseToJsonElement(javaClass.getResource("/app/vela/core/safety/mw_districts.json")!!.readText()) as JsonObject)["checks"] as JsonArray
        for (c in checks) {
            val o = c as JsonObject
            assertTrue(Math.abs((o["sum"] as JsonPrimitive).int - (o["national"] as JsonPrimitive).int) <= 455)
        }
    }

    @Test fun `Lilongwe, Mzuzu, Blantyre and Zomba answer at district level with the one total`() {
        val names = mapOf(LatLng(-13.9626, 33.7741) to "Lilongwe", LatLng(-11.4656, 34.0207) to "Mzimba", LatLng(-15.7861, 35.0058) to "Blantyre", LatLng(-15.3833, 35.3333) to "Zomba")
        for ((p, name) in names) {
            val a = answer(p) ?: error("no answer at $p")
            assertEquals(p.toString(), "mw-district", a.sourceId); assertEquals(name, a.areaName); assertEquals("district level", a.tierLabel)
            assertEquals(listOf(SafetyCategory.ALL_OFFENSES), a.counts.keys.toList())
            assertNotNull(a.classification)
            assertEquals(listOf("all_offenses"), a.classification!!.categories.map { it.key })
        }
        val d = load("mw-district", LatLng(-13.9626, 33.7741)) as AreaData
        assertEquals(10_400, d.counts[SafetyCategory.ALL_OFFENSES]); assertEquals("2023", d.period)
        assertEquals(setOf(SafetyCategory.ALL_OFFENSES), d.counts.keys)
        assertEquals(setOf(SafetyCategory.ALL_OFFENSES), d.referencePer1000.keys)
    }

    @Test fun `a totals-only page names no kind, compares the total rate with the country's own and says what the figure is`() {
        val m = SafetyPageModels.of(answer(LatLng(-13.9626, 33.7741)) ?: error("no answer")) ?: error("no model")
        assertTrue(m.totalsOnly); assertEquals("all crime", m.kinds)
        assertEquals(1, m.figures.size)
        val f = m.figures.single()
        assertEquals(SafetyCategory.ALL_OFFENSES, f.category); assertEquals(10_400, f.count)
        // Lilongwe's rate per resident is about 1.6 times the national one
        assertNotNull(f.ratio); assertTrue(f.ratio!! in 1.4..1.9)
        assertTrue(f.comparison!!, f.comparison!!.endsWith("the Malawian average")); assertTrue(f.detail!!.contains("Malawian average"))
        assertTrue(m.caption!!.contains("all kinds together")); assertEquals("2023", m.sourcePeriod)
        // a quiet district reads as a comparison too, never as a kind: Kasungu is under the average
        val k = SafetyPageModels.of(answer(LatLng(-13.0254, 33.4783)) ?: error("no answer")) ?: error("no model")
        assertEquals("all crime", k.kinds); assertTrue(k.figures.single().comparison!!.endsWith("the Malawian average"))
    }

    @Test fun `a sweep of Malawian district towns reads each its own unit, and a neighbor reads none`() {
        val mw = mapOf(
            LatLng(-13.9626, 33.7741) to "Lilongwe", LatLng(-15.7861, 35.0058) to "Blantyre", LatLng(-15.3833, 35.3333) to "Zomba", LatLng(-13.0254, 33.4783) to "Kasungu",
            LatLng(-14.4782, 35.2645) to "Mangochi", LatLng(-13.7804, 34.4587) to "Salima", LatLng(-9.9333, 33.9333) to "Karonga", LatLng(-9.7036, 33.2697) to "Chitipa",
            LatLng(-14.3779, 34.3332) to "Dedza", LatLng(-16.9189, 35.2619) to "Nsanje", LatLng(-11.0167, 33.8667) to "Rumphi", LatLng(-12.0667, 34.7333) to "Likoma",
        )
        val t = AreaTables.load("mw_districts.json")
        for ((p, name) in mw) assertEquals(p.toString(), name, t.rows[t.keyAt(p.lat, p.lng) ?: AreaEdge.keyNear(t, p.lat, p.lng)]?.name)
        assertEquals("Mzimba", t.rows[t.keyAt(-11.4656, 34.0207)]?.name)   // Mzuzu city sits in the Mzimba unit
        assertNull(load("mw-district", LatLng(-15.4167, 28.2833)))   // Lusaka, Zambia
        assertNull(load("mw-district", LatLng(-16.1564, 33.5867)))   // Tete, Mozambique
        assertNull(load("mw-district", LatLng(-6.7924, 39.2083)))    // Dar es Salaam, Tanzania
    }

    // ---- The three Kampala Metropolitan Police regions as one unit over the Kampala, Wakiso and Mukono outlines

    @Test fun `Kampala, Entebbe, Wakiso and Mukono resolve to the one metropolitan unit`() {
        for (p in listOf(LatLng(0.3136, 32.5811), LatLng(0.0512, 32.4637), LatLng(0.4044, 32.4594), LatLng(0.3533, 32.7553), LatLng(0.3950, 32.6400))) {
            val a = answer(p) ?: error("no answer at $p")
            assertEquals(p.toString(), "ug-district", a.sourceId); assertEquals("Kampala", a.areaName); assertEquals("metropolitan police area level", a.tierLabel)
        }
    }

    @Test fun `Jinja city still resolves to Jinja district, and the metropolitan unit is the report's three regions summed`() {
        val a = answer(LatLng(0.4244, 33.2041)) ?: error("no answer")
        assertEquals("Jinja", a.areaName); assertEquals("district level", a.tierLabel)
        val t = AreaTables.load("ug_districts.json")
        assertEquals(130, t.rows.size)
        val k = t.rows.values.filter { it.name == "Kampala" }.single()
        // KMP East + North + South rows (10,388 + 13,340 + 14,203 cases): violence, robbery and theft columns summed
        assertEquals(9747, k.violence); assertEquals(2455, k.robbery); assertEquals(12488, k.theft)
        assertEquals(1_820_702 + 3_446_241 + 773_792, k.residents.toInt())   // Kampala + Wakiso + Mukono, UBOS 2022 projection
        assertTrue(t.rows.values.none { it.name == "Wakiso" || it.name == "Mukono" })   // the one row named Kampala is the metropolitan unit
    }

    @Test fun `a table with one total answers in a built-up place too`() {
        // The buildings, shops and stops around the place are only known on a phone: a total has no elasticity, and Manila and Jakarta lost their row over it.
        val d = AreaData(
            "t", "Lilongwe", AreaUnit.MUNICIPALITY, mapOf(SafetyCategory.ALL_OFFENSES to 10_400), 2_600_000, mapOf(SafetyCategory.ALL_OFFENSES to 2.0),
            "the national rate", "2023", setOf(SafetyCategory.ALL_OFFENSES), compare = true,
        )
        val bare = SafetyScorer.scoreArea(d, LatLng(-13.9626, 33.7741), "t", 1L)
        val busy = SafetyScorer.scoreArea(d, LatLng(-13.9626, 33.7741), "t", 1L, Exposure(buildings = 400, pois = 120, stops = 20))
        assertEquals(10_400, busy.counts[SafetyCategory.ALL_OFFENSES])
        assertEquals(bare.notices.map { it.text }, busy.notices.map { it.text })
    }
}
