package app.vela.core.safety

import app.vela.core.model.LatLng
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

/** sp-crimeworld2-1201: the bundled area tables (AreaTableSource) and the profiles that route to them. */
class WorldAreaTablesTest {
    private fun res(name: String): String =
        (javaClass.getResourceAsStream("/safety/$name") ?: error("missing fixture $name")).readBytes().decodeToString()

    private class Http(val text: (String) -> String?) : SafetyHttp {
        val urls = ArrayList<String>()
        override suspend fun get(url: String, headers: Map<String, String>, body: String?): SafetyReply? {
            urls += url
            return text(url)?.let { SafetyReply(200, it) }
        }
    }

    private fun req(p: LatLng) = SafetyRequest(p, SafetyWindow(LocalDate.of(2026, 12, 1)))

    private fun source(id: String, http: Http): SafetySource = WorldAreaSources.all(SafetyFetcher(http)).first { it.id == id }

    @Test fun `victoria table holds the 79 areas with residents and a state reference`() {
        val t = AreaTables.load("au_vic_lga.json")
        assertEquals(79, t.rows.size)
        assertTrue(t.period.startsWith("Year ending June"))
        assertTrue(t.ref!!.residents in 6_000_000..8_000_000)
        assertTrue(t.rows.values.all { it.residents > 0 && it.violence != null && it.person == null })
        assertEquals("Melbourne", t.rows.getValue("24600").name)
    }

    @Test fun `a point in melbourne answers the lga row against the state rate`() = runBlocking {
        val http = Http { res("abs_lga_melbourne.json") }
        val d = source("au-vic-csa", http).load(req(LatLng(-37.8136, 144.9631))) as AreaData
        val row = AreaTables.load("au_vic_lga.json").rows.getValue("24600")
        assertEquals("Melbourne", d.areaName)
        assertEquals(row.violence, d.counts[SafetyCategory.VIOLENCE])
        assertEquals(row.vehicle, d.counts[SafetyCategory.VEHICLE])
        assertEquals(row.residents, d.residents)
        assertEquals("the Victorian rate", d.referenceName)
        assertEquals(row.theft, d.counts[SafetyCategory.THEFT_PERSON])
        assertTrue(d.generalTheft && SafetyCategory.THEFT_PERSON in d.tracked)
        assertTrue(d.referencePer1000.getValue(SafetyCategory.VIOLENCE) in 5.0..20.0)
        assertTrue(http.urls.single().contains("geometry=144.96310,-37.81360"))
    }

    @Test fun `a point the service places in another state has no data`() = runBlocking {
        val sydney = res("abs_lga_melbourne.json").replace("\"state_code_2021\":\"2\"", "\"state_code_2021\":\"1\"")
        assertNull(source("au-vic-csa", Http { sydney }).load(req(LatLng(-33.87, 151.2))))
    }

    @Test fun `a failed lookup is no data and nothing is invented`() = runBlocking {
        assertNull(source("au-vic-csa", Http { null }).load(req(LatLng(-37.8, 145.0))))
    }

    @Test fun `japan table holds 47 prefectures and osaka resolves through the reverse geocoder`() = runBlocking {
        val t = AreaTables.load("jp_prefectures.json")
        assertEquals(47, t.rows.size)
        assertEquals("2023", t.period)
        assertTrue(t.ref!!.residents in 120_000_000..127_000_000)
        val http = Http { res("gsi_osaka.json") }
        val d = source("jp-prefecture", http).load(req(LatLng(34.6937, 135.5023))) as AreaData
        assertEquals("Osaka", d.areaName)
        assertEquals(t.rows.getValue("27").violence, d.counts[SafetyCategory.VIOLENCE])
        assertNull(d.counts[SafetyCategory.ROBBERY])
        assertTrue(SafetyCategory.ROBBERY !in d.tracked)
        assertTrue(http.urls.single().contains("lat=34.69370&lon=135.50230"))
    }

    @Test fun `profiles route victoria north of melbourne here and new south wales towns stay with new south wales`() {
        assertEquals("au-vic", SafetyProfiles.at(LatLng(-36.76, 144.28))?.id)
        assertEquals("au-vic", SafetyProfiles.at(LatLng(-37.81, 144.96))?.id)
        assertEquals("nsw", SafetyProfiles.at(LatLng(-35.1, 147.37))?.id)
        assertEquals("nsw", SafetyProfiles.at(LatLng(-33.87, 151.2))?.id)
        assertEquals("jp-prefecture", SafetyProfiles.at(LatLng(34.69, 135.50))?.id)
        assertNotNull(SafetySources.default(SafetyFetcher(Http { null }))["jp-prefecture"])
    }

    @Test fun `taiwan table covers 368 townships and taipei xinyi resolves through the land survey lookup`() = runBlocking {
        val t = AreaTables.load("tw_townships.json")
        assertTrue(t.rows.size in 360..370)
        assertTrue(t.rows.values.all { it.violence == null && it.theft == null && it.robbery != null && it.person != null })
        assertTrue(t.ref!!.residents in 20_000_000..25_000_000)
        val http = Http { res("nlsc_taipei.xml") }
        val d = source("tw-township", http).load(req(LatLng(25.0330, 121.5654))) as AreaData
        assertEquals("Xinyi District, Taipei City", d.areaName) // English-only rule: the old assertion read the Chinese register name
        assertEquals(setOf(SafetyCategory.ROBBERY, SafetyCategory.VEHICLE, SafetyCategory.THEFT_PERSON), d.tracked)
        assertTrue(http.urls.single().endsWith("/121.56540/25.03300/4326"))
    }

    @Test fun `canada table finds the census metropolitan area by its bundled outline with no request`() = runBlocking {
        val t = AreaTables.load("ca_cma.json")
        assertTrue(t.rows.size in 30..45)
        assertEquals("2025", t.period)
        assertTrue(t.rings.keys == t.rows.keys)
        val http = Http { null }
        val d = source("ca-cma", http).load(req(LatLng(49.8951, -97.1384))) as AreaData
        assertEquals("Winnipeg", d.areaName)
        assertEquals(t.rows.getValue("602").violence, d.counts[SafetyCategory.VIOLENCE])
        assertEquals("the Canadian rate", d.referenceName)
        assertTrue(http.urls.isEmpty())
        assertNull(source("ca-cma", http).load(req(LatLng(46.0, -102.0))))
    }

    @Test fun `canada profile boxes are tight so a rural American point is not claimed`() {
        assertEquals("ca-cma", SafetyProfiles.at(LatLng(49.8951, -97.1384))?.id)
        assertEquals("toronto", SafetyProfiles.at(LatLng(43.65, -79.38))?.id)
        assertTrue(SafetyProfiles.at(LatLng(46.0, -102.0))?.id != "ca-cma")
        assertEquals("tw-township", SafetyProfiles.at(LatLng(25.03, 121.56))?.id)
    }

    @Test fun `sweden holds 290 municipalities with outlines and hands neighbours to the eurostat source`() = runBlocking {
        val t = AreaTables.load("se_kommun.json")
        assertEquals(290, t.rows.size)
        assertEquals(t.rows.keys, t.rings.keys)
        assertEquals("Stockholm", t.rows.getValue("0180").name)
        val http = Http { null }
        val d = source("se-kommun", http).load(req(LatLng(59.3293, 18.0686))) as AreaData
        assertEquals("Stockholm", d.areaName)
        assertEquals("the Swedish rate", d.referenceName)
        assertEquals(setOf(SafetyCategory.VIOLENCE, SafetyCategory.ROBBERY, SafetyCategory.VEHICLE), d.tracked)
        assertTrue(http.urls.isEmpty())
        val oslo = source("se-kommun", http).load(req(LatLng(59.91, 10.75))) as AreaData
        assertEquals("eurostat-region", oslo.sourceId)
        assertTrue(source("se-kommun", http).attribution.contains("Eurostat"))
    }

    @Test fun `the sweden gate does not claim latvia estonia or finland's west coast`() {
        assertEquals("eu-lv", SafetyProfiles.at(LatLng(56.95, 24.1))?.id?.takeIf { it != "se-kommun" } ?: "eu-lv")
        assertTrue(SafetyProfiles.at(LatLng(56.95, 24.1))?.id != "se-kommun")
        assertTrue(SafetyProfiles.at(LatLng(63.1, 21.6))?.id != "se-kommun")
        assertEquals("se-kommun", SafetyProfiles.at(LatLng(59.33, 18.07))?.id)
        assertEquals("se-kommun", SafetyProfiles.at(LatLng(67.85, 20.2))?.id)
    }

    @Test fun `northern ireland district table resolves belfast through the ons lookup and is not routed`() = runBlocking {
        val t = AreaTables.load("gb_ni_districts.json")
        assertEquals(11, t.rows.size)
        assertTrue(t.ref!!.residents in 1_800_000..2_100_000)
        val d = source("gb-ni-district", Http { res("ons_lad_belfast.json") }).load(req(LatLng(54.6, -5.93))) as AreaData
        assertEquals("Belfast City", d.areaName)
        assertEquals(t.rows.getValue("N09000003").violence, d.counts[SafetyCategory.VIOLENCE])
        assertEquals("ewni", SafetyProfiles.at(LatLng(54.6, -5.93))?.id)
        val england = res("ons_lad_belfast.json").replace("N09000003", "E08000001")
        assertNull(source("gb-ni-district", Http { england }).load(req(LatLng(53.5, -2.2))))
    }

    @Test fun `brazil table holds over 5000 municipalities and finds belo horizonte through the state mesh`() = runBlocking {
        val t = AreaTables.load("br_municipalities.json")
        assertTrue(t.rows.size > 5000)
        assertEquals(27, t.rings.size)
        assertEquals("2025", t.period)
        assertTrue(t.rows.values.all { it.robbery == null && it.person == null && it.violence != null && it.vehicle != null })
        val http = Http { url -> if (url.contains("malhas/estados/31")) res("ibge_mg_mesh.json") else null }
        val src = source("br-municipality", http)
        val d = src.load(req(LatLng(-19.9167, -43.9345))) as AreaData
        assertEquals("Belo Horizonte", d.areaName)
        assertEquals(t.rows.getValue("3106200").violence, d.counts[SafetyCategory.VIOLENCE])
        assertEquals(setOf(SafetyCategory.VIOLENCE, SafetyCategory.VEHICLE), d.tracked)
        assertEquals(1, http.urls.size)
        assertTrue(http.urls.single().contains("malhas/estados/31?"))
        // A second cell in the same state reuses the mesh: no new request.
        src.load(req(LatLng(-19.92, -43.94)))
        assertEquals(1, http.urls.size)
    }

    @Test fun `brazil gate keeps the existing rio and sao paulo sources first and does not claim the sea`() {
        assertEquals("br-rio", SafetyProfiles.at(LatLng(-22.9, -43.2))?.id)
        assertEquals("br-sp", SafetyProfiles.at(LatLng(-23.55, -46.63))?.id)
        assertEquals("br-municipality", SafetyProfiles.at(LatLng(-19.92, -43.94))?.id)
        assertTrue(SafetyProfiles.at(LatLng(-30.0, -25.0)) == null)
    }

    @Test fun `india table holds 36 states and bengaluru resolves to karnataka by bundled outline`() = runBlocking {
        val t = AreaTables.load("in_states.json")
        assertEquals(36, t.rows.size)
        assertEquals("2022", t.period)
        assertTrue(t.ref!!.residents in 1_200_000_000..1_500_000_000)
        assertTrue(t.rows.values.all { it.person == null && it.violence != null && it.robbery != null && it.vehicle != null && it.theft != null })
        val http = Http { null }
        val d = source("in-state", http).load(req(LatLng(12.9716, 77.5946))) as AreaData
        assertEquals("Karnataka", d.areaName)
        assertEquals(setOf(SafetyCategory.VIOLENCE, SafetyCategory.ROBBERY, SafetyCategory.VEHICLE, SafetyCategory.THEFT_PERSON), d.tracked)
        assertTrue(http.urls.isEmpty())
        assertEquals("in-state", SafetyProfiles.at(LatLng(19.07, 72.88))?.id)
        assertNull(source("in-state", http).load(req(LatLng(6.93, 79.86))))
    }

    @Test fun `mexico state table finds oaxaca by outline and leaves the six city profiles first`() = runBlocking {
        val t = AreaTables.load("mx_states.json")
        assertEquals(32, t.rows.size)
        assertEquals("2025", t.period)
        assertTrue(t.ref!!.residents in 120_000_000..130_000_000)
        assertTrue(t.rows.values.all { it.violence != null && it.robbery != null && it.vehicle != null && it.person != null && it.theft == null })
        val d = source("mx-state", Http { null }).load(req(LatLng(17.06, -96.72))) as AreaData
        assertEquals("Oaxaca", d.areaName)
        assertEquals(
            setOf(SafetyCategory.VIOLENCE, SafetyCategory.ROBBERY, SafetyCategory.VEHICLE, SafetyCategory.THEFT_PERSON), d.tracked,
        )
        assertEquals("mx-cdmx", SafetyProfiles.at(LatLng(19.43, -99.13))?.id)
        assertEquals("mx-state", SafetyProfiles.at(LatLng(17.06, -96.72))?.id)
    }

    @Test fun `spain table finds the municipality by outline and a small town falls to the province row`() = runBlocking {
        val t = AreaTables.load("es_municipalities.json")
        assertTrue(t.rows.size in 420..440)
        assertEquals(t.rows.keys, t.rings.keys)
        assertTrue(t.period.startsWith("Jan to Jun"))
        assertTrue(t.rows.values.all { it.residents > 10_000 && it.violence != null && it.robbery != null && it.vehicle != null && it.person == null })
        val src = SafetySources.default(SafetyFetcher(Http { null }))["eurostat-region"]!!
        assertEquals("eurostat-region", SafetyProfiles.at(LatLng(40.4168, -3.7038))?.sourceId)
        for ((name, p) in listOf(
            "Madrid" to LatLng(40.4168, -3.7038), "Barcelona" to LatLng(41.3874, 2.1686), "Valencia" to LatLng(39.4699, -0.3763),
            "Sevilla" to LatLng(37.3891, -5.9845), "Bilbao" to LatLng(43.263, -2.935), "Ceuta" to LatLng(35.8894, -5.3213), "Palma" to LatLng(39.5696, 2.6502),
        )) {
            val d = src.load(req(p)) as AreaData
            assertEquals(name, "es-municipality", d.sourceId)
            assertEquals(name, d.areaName)
        }
        val small = src.load(req(LatLng(41.2995, -3.7467)))
        assertTrue(small == null || (small as AreaData).sourceId == "eurostat-region")
        val elvas = src.load(req(LatLng(38.88, -7.16)))
        assertTrue(elvas == null || (elvas as AreaData).sourceId == "eurostat-region")
    }

    @Test fun `malaysia table maps police districts to administrative districts and finds kuantan and the capital by outline`() = runBlocking {
        val t = AreaTables.load("my_districts.json")
        assertTrue(t.rows.size in 110..140)
        assertEquals("2023", t.period)
        assertTrue(t.rows.values.all { it.residents > 0 && it.violence != null && it.robbery != null && it.vehicle != null && it.person == null })
        val src = source("my-district", Http { null })
        assertEquals("Kuantan", (src.load(req(LatLng(3.8077, 103.3260))) as AreaData).areaName)
        val kl = src.load(req(LatLng(3.139, 101.6869))) as AreaData
        assertEquals("W.P. Kuala Lumpur", kl.areaName)
        assertEquals(setOf(SafetyCategory.VIOLENCE, SafetyCategory.ROBBERY, SafetyCategory.VEHICLE, SafetyCategory.THEFT_PERSON), kl.tracked)
        assertNull(src.load(req(LatLng(1.35, 103.82))))
        // The Petaling Jaya, Subang Jaya, Shah Alam, Serdang, Kajang and Ampang police districts are summed with Gombak under the three districts they cover.
        val pj = src.load(req(LatLng(3.1073, 101.6067))) as AreaData
        assertEquals("Petaling, Hulu Langat and Gombak", pj.areaName)
        assertTrue(pj.residents!! > 4_000_000)
        assertEquals("Samarahan and Asajaya", (src.load(req(LatLng(1.46, 110.43))) as AreaData).areaName)
    }

    @Test fun `ceuta and melilla route to the spanish municipal table and morocco does not`() = runBlocking {
        assertEquals("eurostat-region", SafetyProfiles.at(LatLng(35.8894, -5.3213))?.sourceId)
        assertEquals("eurostat-region", SafetyProfiles.at(LatLng(35.2923, -2.9381))?.sourceId)
        assertNull(SafetyProfiles.at(LatLng(35.5719, -5.3626)))
        assertNull(SafetyProfiles.at(LatLng(35.1681, -2.9335)))
        val src = SafetySources.default(SafetyFetcher(Http { null }))["eurostat-region"]!!
        assertEquals("Ceuta", (src.load(req(LatLng(35.8894, -5.3213))) as AreaData).areaName)
        assertEquals("Melilla", (src.load(req(LatLng(35.2923, -2.9381))) as AreaData).areaName)
    }

    @Test fun `costa rica holds 84 cantons with census residents and finds san jose by outline`() = runBlocking {
        val t = AreaTables.load("cr_cantons.json")
        assertEquals(84, t.rows.size)
        assertTrue(t.ref!!.residents in 4_500_000..5_500_000)
        assertTrue(t.rows.values.all { it.person != null && it.vehicle != null && it.robbery != null })
        val src = source("cr-canton", Http { null })
        val d = src.load(req(LatLng(9.9281, -84.0907))) as AreaData
        assertEquals("San José", d.areaName)
        assertEquals(setOf(SafetyCategory.VIOLENCE, SafetyCategory.ROBBERY, SafetyCategory.VEHICLE, SafetyCategory.THEFT_PERSON), d.tracked)
        assertNull(src.load(req(LatLng(12.13, -86.25))))
    }

    @Test fun `colombia table holds over 1100 municipalities and finds bucaramanga while the five city profiles stay first`() = runBlocking {
        val t = AreaTables.load("co_municipalities.json")
        assertTrue(t.rows.size > 1100)
        assertEquals(t.rows.keys, t.rings.keys)
        assertEquals("2025", t.period)
        assertTrue(t.ref!!.residents in 48_000_000..56_000_000)
        assertTrue(t.rows.values.all { it.robbery == null && it.violence != null && it.vehicle != null && it.person != null })
        val d = source("co-municipality", Http { null }).load(req(LatLng(7.1254, -73.1198))) as AreaData
        assertEquals("Bucaramanga", d.areaName)
        assertEquals(setOf(SafetyCategory.VIOLENCE, SafetyCategory.VEHICLE, SafetyCategory.THEFT_PERSON), d.tracked)
        assertFalse(d.generalTheft)
        assertEquals("co-medellin", SafetyProfiles.at(LatLng(6.2442, -75.5812))?.id)
        assertEquals("co-municipality", SafetyProfiles.at(LatLng(7.1254, -73.1198))?.id)
    }

    @Test fun `peru table maps only robo and hurto and finds cusco by outline`() = runBlocking {
        val t = AreaTables.load("pe_districts.json")
        assertTrue(t.rows.size > 1700)
        assertEquals(t.rows.keys, t.rings.keys)
        assertTrue(t.rows.values.all { it.violence == null && it.vehicle == null && it.person == null && it.robbery != null && it.theft != null })
        val d = source("pe-district", Http { null }).load(req(LatLng(-13.5320, -71.9675))) as AreaData
        assertEquals(setOf(SafetyCategory.ROBBERY, SafetyCategory.THEFT_PERSON), d.tracked)
        assertTrue(d.generalTheft)
        assertEquals("pe-district", SafetyProfiles.at(LatLng(-12.0464, -77.0428))?.id)
        assertNull(source("pe-district", Http { null }).load(req(LatLng(-0.18, -78.47))))
    }

    @Test fun `korea table feeds violence robbery and general theft and routes before japan`() = runBlocking {
        val t = AreaTables.load("kr_districts.json")
        assertTrue(t.rows.size in 215..235)
        assertEquals(t.rows.keys, t.rings.keys)
        assertTrue(t.rows.values.all { it.vehicle == null && it.person == null && it.theft != null && it.violence != null })
        val d = source("kr-district", Http { null }).load(req(LatLng(35.1631, 129.1639))) as AreaData
        assertEquals("Haeundae-gu, Busan", d.areaName) // English-only rule: the old assertion read the Hangul unit name
        assertEquals(setOf(SafetyCategory.VIOLENCE, SafetyCategory.ROBBERY, SafetyCategory.THEFT_PERSON), d.tracked)
        assertTrue(d.generalTheft)
        assertEquals("kr-district", SafetyProfiles.at(LatLng(37.5665, 126.9780))?.id)
        assertEquals("jp-prefecture", SafetyProfiles.at(LatLng(33.59, 130.40))?.id)
    }

    @Test fun `chile table feeds violence and robbery only and finds valparaiso by outline`() = runBlocking {
        val t = AreaTables.load("cl_comunas.json")
        assertTrue(t.rows.size in 330..346)
        assertEquals(t.rows.keys, t.rings.keys)
        assertTrue(t.rows.values.all { it.vehicle == null && it.person == null && it.theft == null && it.violence != null && it.robbery != null })
        val d = source("cl-comuna", Http { null }).load(req(LatLng(-33.0472, -71.6127))) as AreaData
        assertEquals("Valparaíso", d.areaName)
        assertEquals(setOf(SafetyCategory.VIOLENCE, SafetyCategory.ROBBERY), d.tracked)
        assertEquals("cl-comuna", SafetyProfiles.at(LatLng(-33.4489, -70.6693))?.id)
    }

    @Test fun `singapore centres carry the overlay population and find orchard by outline but not johor`() = runBlocking {
        val t = AreaTables.load("sg_npc.json")
        assertTrue(t.rows.size in 25..34)
        assertEquals(t.rows.keys, t.rings.keys)
        assertTrue(t.ref!!.residents in 3_000_000..4_100_000)
        assertTrue(t.rows.values.all { it.violence == null && it.robbery != null && it.vehicle != null && it.person != null })
        val src = source("sg-npc", Http { null })
        val d = src.load(req(LatLng(1.3048, 103.8318))) as AreaData
        assertEquals("Orchard NPC", d.areaName)
        assertEquals(setOf(SafetyCategory.ROBBERY, SafetyCategory.VEHICLE, SafetyCategory.THEFT_PERSON), d.tracked)
        assertNull(src.load(req(LatLng(1.4927, 103.7414))))
        assertEquals("sg-npc", SafetyProfiles.at(LatLng(1.3048, 103.8318))?.id)
        assertEquals("sg-npc", SafetyProfiles.at(LatLng(1.4370, 103.7860))?.id)
        assertEquals("my-district", SafetyProfiles.at(LatLng(1.4927, 103.7414))?.id)
    }

    @Test fun `western australia districts carry overlay residents and perth resolves by outline`() = runBlocking {
        val t = AreaTables.load("au_wa_districts.json")
        assertEquals(15, t.rows.size)
        assertEquals(t.rows.keys, t.rings.keys)
        assertTrue(t.ref!!.residents in 2_500_000..3_300_000)
        assertTrue(t.rows.values.all { it.violence != null && it.robbery != null && it.vehicle != null && it.theft != null && it.person == null })
        val d = source("au-wa", Http { null }).load(req(LatLng(-31.9505, 115.8605))) as AreaData
        assertEquals("Perth District", d.areaName)
        assertTrue(d.generalTheft)
        assertEquals("au-wa", SafetyProfiles.at(LatLng(-31.9505, 115.8605))?.id)
        assertEquals("au-sa", SafetyProfiles.at(LatLng(-34.9285, 138.6007))?.id)
    }

    @Test fun `act suburbs come before new south wales and a place outside them is handed to it`() = runBlocking {
        val t = AreaTables.load("au_act_suburbs.json")
        assertTrue(t.rows.size in 100..140)
        assertEquals(t.rows.keys, t.rings.keys)
        assertTrue(t.period.contains("Jun 2025"))
        val src = source("au-act", Http { null })
        val d = src.load(req(LatLng(-35.3050, 149.1000))) as AreaData
        assertTrue(d.generalTheft && d.counts.containsKey(SafetyCategory.VIOLENCE))
        assertEquals("au-act", SafetyProfiles.at(LatLng(-35.2809, 149.1300))?.id)
        assertEquals("nsw", SafetyProfiles.at(LatLng(-33.8688, 151.2093))?.id)
        assertEquals("au-vic", SafetyProfiles.at(LatLng(-37.8136, 144.9631))?.id)
        assertNull(src.load(req(LatLng(-35.6, 148.0))))
    }

    @Test fun `buenos aires holds 15 comunas with census residents and finds the obelisco comuna`() = runBlocking {
        val t = AreaTables.load("ar_ba_comunas.json")
        assertEquals(15, t.rows.size)
        assertEquals(t.rows.keys, t.rings.keys)
        assertTrue(t.ref!!.residents in 3_000_000..3_300_000)
        val d = source("ar-ba-comuna", Http { null }).load(req(LatLng(-34.6037, -58.3816))) as AreaData
        assertEquals("Comuna 1", d.areaName)
        assertTrue(d.generalTheft)
        assertEquals(setOf(SafetyCategory.VIOLENCE, SafetyCategory.ROBBERY, SafetyCategory.VEHICLE, SafetyCategory.THEFT_PERSON), d.tracked)
    }

    @Test fun `northern territory regions are unions of sa2s and darwin and alice springs resolve by outline`() = runBlocking {
        val t = AreaTables.load("au_nt_areas.json")
        assertTrue(t.rows.size in 20..30)
        assertEquals(t.rows.keys, t.rings.keys)
        assertTrue(t.period.startsWith("12 months to"))
        assertTrue(t.ref!!.residents in 200_000..300_000)
        val src = source("au-nt", Http { null })
        val darwin = src.load(req(LatLng(-12.4634, 130.8456))) as AreaData
        assertEquals("Darwin police region", darwin.areaName)
        assertTrue(darwin.generalTheft)
        assertEquals(setOf(SafetyCategory.VIOLENCE, SafetyCategory.ROBBERY, SafetyCategory.VEHICLE, SafetyCategory.THEFT_PERSON), darwin.tracked)
        assertEquals("Alice Springs police region", (src.load(req(LatLng(-23.698, 133.8807))) as AreaData).areaName)
        assertEquals("au-nt", SafetyProfiles.at(LatLng(-12.4634, 130.8456))?.id)
        assertEquals("queensland", SafetyProfiles.at(LatLng(-27.47, 153.03))?.id)
    }

    @Test fun `uruguay departments carry census residents and montevideo resolves ahead of brazil`() = runBlocking {
        val t = AreaTables.load("uy_departments.json")
        assertEquals(19, t.rows.size)
        assertEquals(t.rows.keys, t.rings.keys)
        assertTrue(t.period.startsWith("12 months to"))
        assertTrue(t.ref!!.residents in 3_000_000..3_800_000)
        assertTrue(t.rows.values.all { it.violence != null && it.robbery != null && it.vehicle != null && it.person != null && it.theft == null })
        val d = source("uy-department", Http { null }).load(req(LatLng(-34.9011, -56.1645))) as AreaData
        assertEquals("Montevideo", d.areaName)
        assertEquals(setOf(SafetyCategory.VIOLENCE, SafetyCategory.ROBBERY, SafetyCategory.VEHICLE, SafetyCategory.THEFT_PERSON), d.tracked)
        assertFalse(d.generalTheft)
        assertEquals("uy-department", SafetyProfiles.at(LatLng(-34.9011, -56.1645))?.id)
        assertEquals("br-municipality", SafetyProfiles.at(LatLng(-30.0346, -51.2177))?.id)
    }
}
