package app.vela.core.safety

import app.vela.core.model.LatLng
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

/**
 * Europe sources: each saved real reply (core/src/test/resources/safety/, trimmed only to stay
 * small; values untouched) parses to the expected counts and categories, a malformed reply gives
 * no data without throwing, and the profile box holds a known point of the city but not a point
 * ~200 km away. Expected numbers were read off the live replies on 2026-11-30 (see REPORT.md).
 */
class SafetyEuropeTest {
    private fun res(name: String): String =
        (javaClass.getResourceAsStream("/safety/$name") ?: error("missing fixture $name")).readBytes().decodeToString()

    private fun req(lat: Double, lng: Double, end: LocalDate = LocalDate.of(2026, 11, 30)) =
        SafetyRequest(LatLng(lat, lng), SafetyWindow(end))

    // ---------- Denmark ----------

    @Test fun `copenhagen 2025 parses to five categories against the national row`() = runBlocking {
        val d = DenmarkSource(SafetyFetcher(FakeHttp { ok(res("dk_straf11_copenhagen_2025.json")) }))
            .load(req(55.6761, 12.5683)) as AreaData
        assertEquals("Copenhagen", d.areaName)
        assertEquals(4119, d.counts[SafetyCategory.VIOLENCE])
        assertEquals(336, d.counts[SafetyCategory.ROBBERY])
        assertEquals(3845 + 484, d.counts[SafetyCategory.VEHICLE])
        assertEquals(16094, d.counts[SafetyCategory.BIKE_THEFT])
        assertEquals(1492, d.counts[SafetyCategory.WEAPONS])
        assertEquals(668_000, d.residents)
        assertEquals("2025", d.period)
        assertEquals(29408 * 1000.0 / 5_933_000, d.referencePer1000[SafetyCategory.VIOLENCE]!!, 0.001)
        assertEquals(5, d.tracked.size)
    }

    @Test fun `denmark malformed replies give no data`() = runBlocking {
        val src = DenmarkSource(SafetyFetcher(FakeHttp { ok("""{"dataset":{}}""") }))
        assertNull(src.load(req(55.6761, 12.5683)))
        val down = DenmarkSource(SafetyFetcher(FakeHttp { null }))
        assertNull(down.load(req(55.6761, 12.5683)))
        val far = DenmarkSource(SafetyFetcher(FakeHttp { ok(res("dk_straf11_copenhagen_2025.json")) }))
        assertNull(far.load(req(54.0, 12.0))) // Baltic Sea: no served city near
    }

    @Test fun `denmark box holds copenhagen but not a point 200 km away`() {
        assertEquals("dk-statbank", SafetyProfiles.at(LatLng(55.6761, 12.5683))?.sourceId)
        assertTrue(SafetyProfiles.at(LatLng(54.0, 12.0))?.sourceId != "dk-statbank")
    }

    // ---------- Norway ----------

    @Test fun `oslo 2024-2025 parses violence with residents derived from the rate`() = runBlocking {
        val d = NorwaySource(SafetyFetcher(FakeHttp { ok(res("no_anmeldt04_oslo_2024_2025.json")) }))
            .load(req(59.9139, 10.7522)) as AreaData
        assertEquals("Oslo", d.areaName)
        assertEquals(9268, d.counts[SafetyCategory.VIOLENCE])
        assertEquals(724062, d.residents)
        assertEquals(8.2, d.referencePer1000[SafetyCategory.VIOLENCE]!!, 0.001)
        assertEquals("2024-2025", d.period)
        assertEquals(setOf(SafetyCategory.VIOLENCE), d.tracked)
    }

    @Test fun `norway malformed replies give no data`() = runBlocking {
        val src = NorwaySource(SafetyFetcher(FakeHttp { ok("""{"data":[]}""") }))
        assertNull(src.load(req(59.9139, 10.7522)))
        assertNull(NorwaySource(SafetyFetcher(FakeHttp { null })).load(req(59.9139, 10.7522)))
        assertNull(NorwaySource(SafetyFetcher(FakeHttp { ok(res("no_anmeldt04_oslo_2024_2025.json")) })).load(req(58.0, 10.0)))
    }

    @Test fun `norway box holds oslo but not a point 200 km away`() {
        assertEquals("no-ssb", SafetyProfiles.at(LatLng(59.9139, 10.7522))?.sourceId)
        assertTrue(SafetyProfiles.at(LatLng(58.0, 10.0))?.sourceId != "no-ssb")
    }

    // ---------- Finland ----------

    @Test fun `helsinki 2024 parses to three categories`() = runBlocking {
        val d = FinlandSource(SafetyFetcher(FakeHttp { ok(res("fi_rpk_helsinki_2024.json")) }))
            .load(SafetyRequest(LatLng(60.1699, 24.9384), SafetyWindow(LocalDate.of(2025, 6, 30)))) as AreaData
        assertEquals("Helsinki", d.areaName)
        assertEquals(6941, d.counts[SafetyCategory.VIOLENCE])
        assertEquals(570, d.counts[SafetyCategory.ROBBERY])
        assertEquals(1367 + 97, d.counts[SafetyCategory.VEHICLE])
        assertEquals(675_000, d.residents)
        assertEquals("2024", d.period)
        assertEquals(41498 * 1000.0 / 5_623_000, d.referencePer1000[SafetyCategory.VIOLENCE]!!, 0.001)
        assertEquals(3, d.tracked.size)
    }

    @Test fun `finland malformed replies give no data`() = runBlocking {
        assertNull(FinlandSource(SafetyFetcher(FakeHttp { ok("nope") })).load(req(60.1699, 24.9384)))
        assertNull(FinlandSource(SafetyFetcher(FakeHttp { null })).load(req(60.1699, 24.9384)))
        assertNull(FinlandSource(SafetyFetcher(FakeHttp { ok(res("fi_rpk_helsinki_2024.json")) })).load(req(59.0, 24.0)))
    }

    @Test fun `finland box holds helsinki but not a point 200 km away`() {
        assertEquals("fi-statfin", SafetyProfiles.at(LatLng(60.1699, 24.9384))?.sourceId)
        assertTrue(SafetyProfiles.at(LatLng(59.0, 24.0))?.sourceId != "fi-statfin")
    }

    // ---------- Ireland ----------

    @Test fun `dublin 2025 sums its dmr stations for three categories`() = runBlocking {
        val d = IrelandSource(SafetyFetcher(FakeHttp { ok(res("ie_cja07_2025.json")) }))
            .load(req(53.3498, -6.2603)) as AreaData
        assertEquals("Dublin", d.areaName)
        assertEquals(8923, d.counts[SafetyCategory.VIOLENCE])
        assertEquals(1205, d.counts[SafetyCategory.ROBBERY])
        assertEquals(1440, d.counts[SafetyCategory.WEAPONS])
        assertEquals("2025", d.period)
        assertEquals(25305 * 1000.0 / 5_380_000, d.referencePer1000[SafetyCategory.VIOLENCE]!!, 0.001)
        assertEquals(3, d.tracked.size)
    }

    @Test fun `ireland malformed replies give no data`() = runBlocking {
        assertNull(IrelandSource(SafetyFetcher(FakeHttp { ok("{}") })).load(req(53.3498, -6.2603)))
        assertNull(IrelandSource(SafetyFetcher(FakeHttp { null })).load(req(53.3498, -6.2603)))
        assertNull(IrelandSource(SafetyFetcher(FakeHttp { ok(res("ie_cja07_2025.json")) })).load(req(51.5, -6.0)))
    }

    @Test fun `ireland box holds dublin but not a point 200 km away`() {
        assertEquals("ie-cso", SafetyProfiles.at(LatLng(53.3498, -6.2603))?.sourceId)
        assertTrue(SafetyProfiles.at(LatLng(51.5, -6.0))?.sourceId != "ie-cso")
    }

    // ---------- Czechia ----------

    @Test fun `prague points map to categories and only near rows count`() = runBlocking {
        val src = CzechiaSource(SafetyFetcher(FakeHttp { ok(res("cz_municipality_prague.json")) }))
        val d = src.load(SafetyRequest(LatLng(50.0878, 14.4213), SafetyWindow(LocalDate.of(2026, 10, 31)))) as PointData
        assertEquals(162, d.records.size)
        val near = d.records.filter { SafetyScorer.distanceM(50.0878, 14.4213, it.lat, it.lng) <= 300 }
        assertEquals(131, near.count { it.category == SafetyCategory.THEFT_PERSON })
        assertEquals(12, near.count { it.category == SafetyCategory.VIOLENCE })
        assertEquals(7, near.count { it.category == SafetyCategory.VEHICLE })
        assertEquals(6, d.tracked.size)
        assertTrue(d.records.all { it.hour == null || it.hour in 0..23 })
    }

    @Test fun `czechia picks robbery over violence and skips unknown codes`() {
        val src = CzechiaSource(SafetyFetcher(FakeHttp { null }))
        assertEquals(SafetyCategory.ROBBERY, src.catFor(listOf(8, 3)))
        assertEquals(SafetyCategory.THEFT_PERSON, src.catFor(listOf(35, 43)))
        assertEquals(SafetyCategory.VEHICLE, src.catFor(listOf(41)))
        assertEquals(SafetyCategory.BIKE_THEFT, src.catFor(listOf(42)))
        assertEquals(SafetyCategory.WEAPONS, src.catFor(listOf(85)))
        assertEquals(SafetyCategory.VIOLENCE, src.catFor(listOf(1)))
        assertNull(src.catFor(listOf(35, 55, 97)))
        assertNull(src.catFor(emptyList()))
    }

    @Test fun `czechia malformed replies give no data`() = runBlocking {
        assertNull(CzechiaSource(SafetyFetcher(FakeHttp { ok("""{"status":200}""") })).load(req(50.0755, 14.4378)))
        assertNull(CzechiaSource(SafetyFetcher(FakeHttp { null })).load(req(50.0755, 14.4378)))
        assertNull(CzechiaSource(SafetyFetcher(FakeHttp { ok(res("cz_municipality_prague.json")) })).load(req(48.0, 14.0)))
    }

    @Test fun `czechia box holds prague but not a point 200 km away`() {
        assertEquals("cz-policie", SafetyProfiles.at(LatLng(50.0755, 14.4378))?.sourceId)
        assertTrue(SafetyProfiles.at(LatLng(48.0, 14.0))?.sourceId != "cz-policie")
    }

    // ---------- Poland ----------

    private fun polandHttp() = FakeHttp { url ->
        val name = when {
            "1160427" in url -> "pl_bojka.csv"
            "1160450" in url -> "pl_zgwalcenie.csv"
            "1160444" in url -> "pl_rozboj.csv"
            "1160434" in url -> "pl_samochod.csv"
            else -> error("unexpected $url")
        }
        ok(res(name))
    }

    @Test fun `mazowieckie 2024 sums four files to violence robbery vehicle`() = runBlocking {
        val d = PolandSource(SafetyFetcher(polandHttp())).load(req(52.2297, 21.0122)) as AreaData
        assertEquals("the Mazowieckie region", d.areaName)
        assertEquals(353 + 153, d.counts[SafetyCategory.VIOLENCE])
        assertEquals(542, d.counts[SafetyCategory.ROBBERY])
        assertEquals(2309, d.counts[SafetyCategory.VEHICLE])
        assertEquals("2024", d.period)
        assertEquals((2304 + 1047) * 1000.0 / 37_600_000, d.referencePer1000[SafetyCategory.VIOLENCE]!!, 0.0001)
        assertEquals(3679 * 1000.0 / 37_600_000, d.referencePer1000[SafetyCategory.ROBBERY]!!, 0.0001)
        assertEquals(3, d.tracked.size)
    }

    @Test fun `poland malformed and mismatched years give no data`() = runBlocking {
        assertNull(PolandSource(SafetyFetcher(FakeHttp { ok("junk") })).load(req(52.2297, 21.0122)))
        assertNull(PolandSource(SafetyFetcher(FakeHttp { null })).load(req(52.2297, 21.0122)))
        assertNull(PolandSource(SafetyFetcher(polandHttp())).load(req(54.5, 21.0)))
    }

    @Test fun `poland box holds warsaw but not a point 200 km away`() {
        assertEquals("pl-police", SafetyProfiles.at(LatLng(52.2297, 21.0122))?.sourceId)
        assertTrue(SafetyProfiles.at(LatLng(54.5, 21.0))?.sourceId != "pl-police")
    }

    // ---------- Zurich ----------

    @Test fun `zurich 2025 sums its stadtkreise to violence`() = runBlocking {
        val d = ZurichSource(SafetyFetcher(FakeHttp { ok(res("zh_gemeinden.csv")) }))
            .load(req(47.3769, 8.5417)) as AreaData
        assertEquals("Zurich", d.areaName)
        assertEquals(2565 + 981, d.counts[SafetyCategory.VIOLENCE])
        assertEquals(435101, d.residents)
        assertEquals("2025", d.period)
        assertEquals(5.226, d.referencePer1000[SafetyCategory.VIOLENCE]!!, 0.001)
        assertEquals(setOf(SafetyCategory.VIOLENCE), d.tracked)
    }

    @Test fun `zurich malformed replies give no data`() = runBlocking {
        assertNull(ZurichSource(SafetyFetcher(FakeHttp { ok("junk") })).load(req(47.3769, 8.5417)))
        assertNull(ZurichSource(SafetyFetcher(FakeHttp { null })).load(req(47.3769, 8.5417)))
        assertNull(ZurichSource(SafetyFetcher(FakeHttp { ok(res("zh_gemeinden.csv")) })).load(req(46.2, 6.1)))
    }

    @Test fun `zurich box holds the city but not geneva 200 km away`() {
        // Zurich city sits inside the France profile's generous box, which is listed first, so
        // at() answers fr-ssmsi until the coordinator orders ch-zh before france (REPORT 5):
        // what this job owns is the box itself holding the city and not a far point.
        assertTrue(SafetyProfiles.byId("ch-zurich")!!.contains(LatLng(47.3769, 8.5417)))
        assertTrue(!(SafetyProfiles.byId("ch-zurich")!!.contains(LatLng(46.2, 6.1))))
    }

    // ---------- Basel ----------

    @Test fun `basel 2024 maps articles to five categories skipping totals`() = runBlocking {
        val d = BaselSource(SafetyFetcher(FakeHttp { ok(res("bs_basel_2024.json")) }))
            .load(SafetyRequest(LatLng(47.5596, 7.5886), SafetyWindow(LocalDate.of(2025, 6, 30)))) as AreaData
        assertEquals("Basel", d.areaName)
        assertEquals(2522, d.counts[SafetyCategory.VIOLENCE])
        assertEquals(2623, d.counts[SafetyCategory.VEHICLE])
        assertEquals(580, d.counts[SafetyCategory.THEFT_PERSON])
        assertEquals(3226, d.counts[SafetyCategory.BIKE_THEFT])
        assertEquals(132, d.counts[SafetyCategory.ROBBERY])
        assertEquals("2024", d.period)
        assertEquals(12.79, d.referencePer1000[SafetyCategory.VIOLENCE]!!, 0.001)
        assertEquals(5, d.tracked.size)
    }

    @Test fun `basel article mapping skips aggregates`() {
        val src = BaselSource(SafetyFetcher(FakeHttp { null }))
        assertNull(src.baselCat("Art. 111 – 136", "Total Gegen Leib und Leben"))
        assertEquals(SafetyCategory.ROBBERY, src.baselCat("Art. 140", "Raub"))
        assertEquals(SafetyCategory.THEFT_PERSON, src.baselCat("Art. 139", "Taschendiebstahl"))
        assertEquals(SafetyCategory.BIKE_THEFT, src.baselCat("Art. 139", "Fahrzeugdiebstahl: Fahrräder"))
        assertEquals(SafetyCategory.VEHICLE, src.baselCat("Art. 139", "Fahrzeugdiebstahl: Personenwagen"))
        assertEquals(SafetyCategory.VIOLENCE, src.baselCat("Art. 123", "Einfache Körperverletzung"))
        assertNull(src.baselCat("Art. 144", "Sachbeschädigung, einschl. Sachbeschädigung mit Diebstahl"))
    }

    @Test fun `basel malformed replies give no data`() = runBlocking {
        assertNull(BaselSource(SafetyFetcher(FakeHttp { ok("""{"records":[]}""") })).load(req(47.5596, 7.5886)))
        assertNull(BaselSource(SafetyFetcher(FakeHttp { null })).load(req(47.5596, 7.5886)))
        assertNull(BaselSource(SafetyFetcher(FakeHttp { ok(res("bs_basel_2024.json")) })).load(req(48.5, 9.0)))
    }

    @Test fun `basel box holds the city but not stuttgart 200 km away`() {
        // Same France-box ordering caveat as Zurich (REPORT 5): assert the box itself.
        assertTrue(SafetyProfiles.byId("ch-basel")!!.contains(LatLng(47.5596, 7.5886)))
        assertTrue(!(SafetyProfiles.byId("ch-basel")!!.contains(LatLng(48.5, 9.0))))
    }

    // ---------- helpers ----------

    @Test fun `nearest euro city needs a city close by`() {
        val cities = listOf(EuroCity("X", "x", 1.0, 1.0, 1))
        assertEquals("X", nearestEuro(cities, 1.05, 1.05)?.name)
        assertNull(nearestEuro(cities, 5.0, 5.0))
    }

    @Test fun `split csv respects quotes`() {
        assertEquals(listOf("a", "b,c", "d"), splitCsv("a,\"b,c\",d", ','))
        assertEquals(listOf("a", "b", "2 304"), splitCsv("a;b;2 304", ';'))
    }

    @Test fun `skeleton strips diacritics and spaces`() {
        assertEquals("WOJMAZOWIECKIEKWP", skeleton("woj. Mazowieckie (KWP)"))
    }
}
