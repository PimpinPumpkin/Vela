package app.vela.core.safety

import app.vela.core.model.LatLng
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.time.LocalDate

/** The district tables of 2026-12-25 ([DistrictLevels]) and the residents every bundled table divides by. */
class DistrictLevelsTest {
    private class NoNet : SafetyHttp {
        override suspend fun get(url: String, headers: Map<String, String>, body: String?): SafetyReply? = null
    }

    private val fetcher = SafetyFetcher(NoNet())
    private val sources = SafetySources.default(fetcher)
    private val store = MemorySafetyStore()
    private val repo = SafetyRepository(sources, store = store, world = SafetyWorldSource(null), today = { LocalDate.of(2026, 12, 25) })

    /** The same places read back from [store] alone: every source here answers nothing. */
    private val later = SafetyRepository(
        sources.mapValues { (k, _) ->
            object : SafetySource {
                override val id = k
                override val attribution = ""
                override suspend fun load(req: SafetyRequest): SafetyData? = null
            }
        },
        store = store, world = SafetyWorldSource(null), today = { LocalDate.of(2026, 12, 25) },
    )

    private fun answer(lat: Double, lng: Double, iso: String): SafetyAssessment =
        runBlocking { repo.assess(LatLng(lat, lng), iso) } ?: error("no answer at $lat,$lng")

    private fun data(id: String, lat: Double, lng: Double): AreaData =
        runBlocking { sources.getValue(id).load(SafetyRequest(LatLng(lat, lng), SafetyWindow(LocalDate.of(2026, 12, 1)))) } as AreaData

    /** Portugal's table once held every resident twice (the all-ages row added to the age groups), so each rate read half: no table of a whole country may hold more people than it has. */
    @Test fun `no bundled table counts its residents twice`() {
        val dir = File(DistrictLevelsTest::class.java.getResource("/app/vela/core/safety/pt_concelhos.json")!!.toURI()).parentFile!!
        val world = SafetyWorld.countries()
        var seen = 0
        for (f in dir.listFiles().orEmpty().filter { Regex("[a-z]{2}_.*\\.json").matches(it.name) }) {
            val iso = f.name.substring(0, 2).uppercase()
            val people = world[iso]?.population ?: continue
            val t = AreaTables.load(f.name)
            val held = t.ref?.residents?.toLong() ?: continue
            seen++
            assertTrue("${f.name}: $held residents in a country of $people", held <= people * 1.12)
        }
        assertTrue("tables seen $seen", seen >= 40)
        assertTrue(AreaTables.load("pt_concelhos.json").rows.getValue("1106").residents < 700_000) // Lisbon
    }

    @Test fun `the units of every new table add up to the source's own national count`() {
        for (r in listOf("in_districts", "mx_municipalities", "ar_departments", "it_areas", "bd_divisions", "ph_regions", "pk_punjab", "do_provinces", "pa_provinces", "co_bogota")) {
            val t = AreaTables.load("$r.json")
            assertTrue(r, t.rows.isNotEmpty() && t.rows.keys == t.rings.keys)
            val ref = t.ref!!
            val body = DistrictLevelsTest::class.java.getResource("/app/vela/core/safety/$r.json")!!.readText()
            val nat = (parseObject(body)!!["nat"] as kotlinx.serialization.json.JsonArray).map { it.dbl()?.toInt() }
            val mine = listOf(ref.violence, ref.robbery, ref.vehicle, ref.person, ref.theft, ref.all)
            var checked = 0
            for ((i, n) in nat.withIndex()) {
                val m = mine[i] ?: continue
                if (n == null) continue
                checked++
                // India's thefts and robberies on the railways are recorded by police forces that belong to no district.
                assertTrue("$r kind $i: $m of $n", m <= n && m >= n * (if (r == "in_districts") 0.93 else 0.98))
            }
            assertTrue(r, checked > 0)
        }
    }

    @Test fun `places read their district`() {
        assertEquals("Mumbai", data("in-state", 19.0700, 72.8800).areaName)
        assertEquals("Delhi", data("in-state", 28.6139, 77.2090).areaName)
        assertEquals("Guadalajara", data("mx-sesnsp", 20.6737, -103.3440).areaName)
        assertEquals("Cuauhtémoc", data("mx-sesnsp", 19.4326, -99.1332).areaName)
        assertEquals("Benito Juárez", data("mx-state", 21.1619, -86.8515).areaName) // Cancun
        assertEquals("La Plata", data("ar-department", -34.9205, -57.9536).areaName)
        assertEquals("Dhaka Division", data("bd-division", 23.8103, 90.4125).areaName)
        assertEquals("Lahore", data("pk-punjab", 31.5204, 74.3587).areaName)
        assertEquals("Chapinero", data("co-policia", 4.6486, -74.0628).areaName)
        assertTrue(data("in-state", 19.0700, 72.8800).residents!! > 12_000_000) // the census, not the raster that spreads the city out
    }

    @Test fun `italy reads its cities and provinces with pickpocketing, and its neighbors do not`() {
        val venice = data("eurostat-region", 45.4342, 12.3388)
        assertEquals("Venice", venice.areaName)
        assertEquals("municipality level", venice.levelLabel)
        assertEquals(5013, venice.counts[SafetyCategory.THEFT_PERSON])
        val chianti = data("eurostat-region", 43.5500, 11.3000)
        assertEquals("Florence", chianti.areaName)
        assertEquals("province level", chianti.levelLabel)
        // San Marino lies in a hole of the province of Rimini that the outline does not keep.
        val sm = runBlocking { sources.getValue("eurostat-region").load(SafetyRequest(LatLng(43.9424, 12.4578), SafetyWindow(LocalDate.of(2026, 12, 1)))) } as AreaData?
        assertTrue(sm == null || sm.period != "2025" || sm.counts[SafetyCategory.THEFT_PERSON] == null)
    }

    @Test fun `japan reads its municipality, thefts only, and a prefecture without files keeps its own row`() {
        val naka = data("jp-prefecture", 35.1686, 136.9086)
        assertEquals("Naka, Nagoya", naka.areaName)
        assertEquals("ward level", naka.levelLabel)
        assertEquals("thefts only", naka.only)
        assertEquals(setOf(SafetyCategory.VEHICLE, SafetyCategory.BIKE_THEFT, SafetyCategory.THEFT_PERSON), naka.tracked)
        assertEquals("Hamamatsu", data("jp-prefecture", 34.7108, 137.7261).areaName)
        assertEquals("Kita, Osaka", data("jp-prefecture", 34.7025, 135.4959).areaName)
        assertNull(DistrictLevels.japan(26.2124, 127.6809)) // Naha: the police allow no copy of their files
        assertNull(DistrictLevels.japan(36.3659, 140.4710)) // Mito: Ibaraki's police publish neither file
    }

    @Test fun `fukuoka, yokohama and kyoto read every kind their police print, against the whole country`() {
        val hakata = data("jp-prefecture", 33.5900, 130.4205)
        assertEquals("Hakata, Fukuoka", hakata.areaName)
        assertEquals("ward level", hakata.levelLabel)
        assertEquals("2025", hakata.period)
        assertNull(hakata.only)
        assertEquals(setOf(SafetyCategory.VIOLENCE, SafetyCategory.ROBBERY, SafetyCategory.VEHICLE, SafetyCategory.BIKE_THEFT), hakata.tracked)
        assertEquals(67_709 * 1000.0 / 122_997_992, hakata.referencePer1000.getValue(SafetyCategory.VIOLENCE), 1e-9)
        val yokohama = data("jp-prefecture", 35.4437, 139.6380)
        assertEquals("Naka, Yokohama", yokohama.areaName)
        assertEquals(mapOf(SafetyCategory.VIOLENCE to 196, SafetyCategory.ROBBERY to 4, SafetyCategory.VEHICLE to 117, SafetyCategory.BIKE_THEFT to 304), yokohama.counts)
        val gion = data("jp-prefecture", 35.0037, 135.7788)
        assertEquals("Higashiyama, Kyoto", gion.areaName)
        assertEquals("ward level", gion.levelLabel)
        assertEquals(mapOf(SafetyCategory.VIOLENCE to 44, SafetyCategory.THEFT_PERSON to 193), gion.counts)
        assertTrue("all theft, not pickpocketing", gion.generalTheft)
        // The page gives them a level, which the thefts table alone never did.
        assertNull(SafetyPageModels.of(answer(35.4437, 139.6380, "JP"))!!.only)
    }

    @Test fun `a table of one kind says so, gives no level and compares only that kind`() {
        for ((p, iso, only, year) in listOf(
            Case(LatLng(35.1686, 136.9086), "JP", "thefts only", "2025"), Case(LatLng(18.7883, 98.9853), "TH", "violent crimes only", "2024"), Case(LatLng(18.4861, -69.9312), "DO", "thefts only", "2025"),
            Case(LatLng(14.5995, 120.9842), "PH", "all crimes together", "2024"),
            Case(LatLng(31.5204, 74.3587), "PK", "all crimes together", "2020"),
        )) {
            val a = answer(p.lat, p.lng, iso)
            val m = SafetyPageModels.of(a) ?: error("no page for $iso")
            assertEquals(iso, only, m.only)
            assertEquals(iso, "$only, $year", m.kinds)
            // The title is the comparison of that kind or, with too few cases, nothing: never "Low crime", "Moderate crime" or "High crime".
            assertTrue("$iso ${m.relativeTitle}", !m.leveled || m.relativeTitle != null)
            assertTrue(m.caption!!, "no overall level" in m.caption!! || "all kinds together" in m.caption!!)
            // The stored copy says the same on the next opening (the repository classifies it again; the stored form carries no classification of its own).
            val again = SafetyPageModels.of(runBlocking { later.assess(p, iso) }!!) ?: error("no page for $iso from the store")
            assertEquals(iso, m.only, again.only)
            assertEquals(iso, m.kinds, again.kinds)
            assertEquals(iso, m.relativeTitle, again.relativeTitle)
        }
    }

    @Test fun `the tables with one total answer with many buildings around, as on a phone`() {
        for ((id, p, name) in listOf(Triple("ph-region", LatLng(14.5547, 121.0244), "Metro Manila"), Triple("id-province", LatLng(-6.2088, 106.8456), "Greater Jakarta"), Triple("pk-punjab", LatLng(31.5204, 74.3587), "Lahore"))) {
            val a = SafetyScorer.scoreArea(data(id, p.lat, p.lng), p, "t", 1L, Exposure(buildings = 900, pois = 200, stops = 30))
            assertEquals(name, a.areaName)
            assertEquals("all crimes together", SafetyPageModels.of(a)!!.only)
        }
    }

    private data class Case(val p: LatLng, val iso: String, val only: String, val year: String)

    @Test fun `old figures name their year in the row, new ones do not`() {
        val mumbai = SafetyPageModels.of(answer(19.0700, 72.8800, "IN"))!!
        assertNull(mumbai.only)
        assertTrue("${mumbai.kinds}", mumbai.kinds!!.endsWith("2022"))
        val laPlata = SafetyPageModels.of(answer(-34.9205, -57.9536, "AR"))!!
        assertFalse("${laPlata.kinds}", laPlata.kinds.orEmpty().contains("2025"))
    }
}
