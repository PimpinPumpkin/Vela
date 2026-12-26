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

/** The safety row and its page read one model, whatever the tier. */
class SafetyPageModelTest {
    private fun fixture(): String =
        SafetyPageModelTest::class.java.getResourceAsStream("/safety/uk_covent_garden_2026-09.json")!!.use { it.readBytes().toString(Charsets.UTF_8) }

    private fun assessment(
        tier: SafetyTier = SafetyTier.POINT, cls: CrimeClassification?, counts: Map<SafetyCategory, Int> = emptyMap(),
        notices: List<SafetyNotice> = emptyList(), attribution: String = "src", period: String = "", area: String = "Somewhere",
        whole: SafetyArea.Scope? = null, unit: String = "near this spot", rates: Map<SafetyCategory, Double> = emptyMap(), adjusted: Boolean = false,
    ) = SafetyAssessment(
        LatLng(51.5, -0.12), "x", attribution, period, unit, area, notices, counts, null, adjusted, false, 0L, tier, area, null, rates,
        tier.label, cls, whole,
    )

    private fun notice(cat: SafetyCategory, level: SafetyLevel, n: Int) =
        SafetyNotice(cat, level, n, 1.0, 3.0, 0, null, "", "", "")

    private val ukCountry get() = SafetyClassifier.country("GB", "United Kingdom", 2021)!!

    @Test fun `F2 England and Wales street source answers and its counts reach the page model`() = runBlocking {
        val body = fixture()
        val http = FakeHttp { url ->
            if (url.contains("crime-last-updated")) ok("""{"date":"2026-09-01"}""") else ok(body)
        }
        val source = UkPoliceSource(SafetyFetcher(http), retryFirstMs = 0L, retrySecondMs = 0L)
        val repo = SafetyRepository(
            mapOf("uk-police" to source), world = SafetyWorldSource(), today = { LocalDate.of(2026, 12, 1) },
        )
        val a = repo.assess(LatLng(51.5117, -0.1240))!!
        assertEquals(SafetyTier.POINT, a.tier)
        assertEquals("Oct 2025 to Sep 2026", a.periodLabel)
        val m = SafetyPageModels.of(a)!!
        assertEquals(FigureScope.POINT, m.scope)
        assertTrue("page lists counts", m.figures.any { (it.count ?: 0) > 0 })
        assertTrue(m.sourceName.contains("UK Police open data"))
        assertEquals("Oct 2025 to Sep 2026", m.sourcePeriod)
        assertEquals("from Oct 2025 to Sep 2026", m.periodText)
        assertNull(m.caption)
        assertFalse(m.area == "United Kingdom")
    }

    @Test fun `F1 a country page lists the homicide rate, the year and how the level was derived`() {
        val row = SafetyWorld.countries()["AE"]!!
        val a = assessment(SafetyTier.COUNTRY, SafetyClassifier.country("AE", row.name, row.year), attribution = SafetyWorld.ATTRIBUTION, area = row.name)
        val m = SafetyPageModels.of(a)!!
        assertEquals(FigureScope.COUNTRY, m.scope)
        assertEquals("Country: United Arab Emirates", m.heading)
        val h = m.figures.first()
        assertEquals("Homicide", h.name)
        assertEquals(0.69, h.ratePer100k!!, 0.001)
        assertEquals("0.7 per 100,000 people in 2022", h.line)
        assertNotNull(m.basis)
        assertTrue(m.basis!!.startsWith("The homicide rate in United Arab Emirates (0.7 per 100,000) is below the global median of "))
        assertFalse(m.basis!!.contains("0.85"))
        assertFalse(m.basis!!.contains("1.7"))
        assertTrue(m.caption!!.contains("whole country of United Arab Emirates"))
    }

    @Test fun `F5 country source names the real source, Eurostat only where it covers`() {
        assertEquals("UNODC homicide statistics", SafetyWorld.sourceNameFor("AE"))
        assertEquals("UNODC homicide statistics", SafetyWorld.sourceNameFor("EG"))
        assertEquals("UNODC homicide statistics", SafetyWorld.sourceNameFor("US"))
        assertEquals("UNODC and Eurostat", SafetyWorld.sourceNameFor("CH"))
        val us = SafetyWorld.countries()["US"]!!
        val m = SafetyPageModels.of(assessment(SafetyTier.COUNTRY, SafetyClassifier.country("US", us.name, us.year), attribution = SafetyWorld.ATTRIBUTION, area = us.name))!!
        assertEquals("UNODC homicide statistics", m.sourceName)
        assertEquals("2023", m.sourcePeriod)
    }

    @Test fun `F5 Switzerland's page also lists the offence rates the table carries, outside the level`() {
        val ch = SafetyWorld.countries()["CH"]!!
        val m = SafetyPageModels.of(assessment(SafetyTier.COUNTRY, SafetyClassifier.country("CH", ch.name, ch.year), attribution = SafetyWorld.ATTRIBUTION, area = ch.name))!!
        assertTrue(m.figures.first().included)
        assertTrue(m.figures.drop(1).isNotEmpty())
        assertTrue(m.figures.drop(1).all { !it.included && it.level == null })
    }

    @Test fun `F6 a whole-city figure on a point assessment is captioned for the city, with its own period`() {
        val city = WorldCity("Testville", "FR", 48.85, 2.35, 10.0, 2024, mapOf(SafetyCategory.THEFT_PERSON to 900.0, SafetyCategory.VEHICLE to 400.0),
            mapOf(SafetyCategory.THEFT_PERSON to 20000, SafetyCategory.VEHICLE to 9000), 2_200_000L, sourceName = "Ministere de l'Interieur, SSMSI")
        val cls = SafetyClassifier.city(city, SafetyWorld.peers["FR"])
        if (cls == null) return // no peer table bundled for this country in this build
        val a = assessment(SafetyTier.POINT, cls, counts = mapOf(SafetyCategory.THEFT_PERSON to 12), whole = SafetyArea.Scope.CITY, area = "Testville")
        val m = SafetyPageModels.of(a)!!
        assertEquals(FigureScope.CITY, m.scope)
        assertEquals("City: Testville", m.heading)
        assertEquals("in 2024", m.periodText)
        assertEquals("2024", m.sourcePeriod)
        assertEquals("Ministere de l'Interieur, SSMSI", m.sourceName)
        assertTrue(m.caption!!.contains("whole city of Testville"))
        assertFalse(m.caption!!.contains("near this spot"))
        assertTrue(m.figures.first().line!!.contains("per 100,000 people in 2024"))
    }

    @Test fun `F3 rows higher than the absolute level make a neutral comparison title, never the level word`() {
        val a = assessment(
            cls = ukCountry, counts = mapOf(SafetyCategory.VEHICLE to 40, SafetyCategory.VIOLENCE to 12, SafetyCategory.ROBBERY to 9),
            notices = listOf(notice(SafetyCategory.VEHICLE, SafetyLevel.HIGHER, 40), notice(SafetyCategory.VIOLENCE, SafetyLevel.HIGH, 12), notice(SafetyCategory.ROBBERY, SafetyLevel.VERY_HIGH, 9)),
            attribution = "data.police.uk", area = "London",
        )
        val m = SafetyPageModels.of(a)!!
        assertEquals(CrimeLabel.LOW, a.classification!!.label)
        assertEquals(CrimeLabel.LOW, m.level)
        assertEquals("Higher than most of London", m.relativeTitle)
        assertTrue(m.leveled)
        assertTrue(m.kinds!!.startsWith("mostly "))
    }

    @Test fun `F3 a moderate figure under a low absolute level is a comparison title`() {
        val a = assessment(cls = ukCountry, counts = mapOf(SafetyCategory.VEHICLE to 40), notices = listOf(notice(SafetyCategory.VEHICLE, SafetyLevel.HIGHER, 40)), area = "London")
        val m = SafetyPageModels.of(a)!!
        assertEquals(CrimeLabel.LOW, m.level)
        assertEquals("Higher than most of London", m.relativeTitle)
    }

    @Test fun `a page with no level on any row has no level on the sheet row`() {
        val a = assessment(cls = ukCountry, counts = mapOf(SafetyCategory.VEHICLE to 4), area = "London")
        val m = SafetyPageModels.of(a)!!
        assertFalse(m.leveled)
        assertTrue(m.elevated.isEmpty())
        assertEquals("few reports of any kind", m.kinds)
    }

    @Test fun `F3 invariant the headline is the absolute level and only a higher row makes a comparison title`() {
        for (label in listOf(CrimeLabel.LOW, CrimeLabel.MODERATE, CrimeLabel.HIGH)) {
            val base = SafetyClassifier.country("AE", "United Arab Emirates", 2022)!!
            val cls = CrimeClassification(base.areaName, null, SafetyTier.NEIGHBOURHOOD, "2025", label, listOf(
                CrimeCategoryFigure("vehicle", "Vehicle crime", "vehicle thefts", SeverityClass.VEHICLE, 30, null, CrimeLabel.MODERATE, true, 0.5, 3.0),
                CrimeCategoryFigure("robbery", "Robbery", "robberies", SeverityClass.VIOLENT, 20, null, CrimeLabel.LOW, true, 0.5, 0.5),
                CrimeCategoryFigure("bike", "Bike theft", "bike thefts", SeverityClass.EXCLUDED, 20, null, CrimeLabel.HIGH, false, 0.0, 3.0),
            ), emptyList(), "", null, Denominator.RESIDENTS, 1.0, null, 1.0)
            val m = SafetyPageModels.of(assessment(SafetyTier.NEIGHBOURHOOD, cls))!!
            assertEquals(label, m.level)
            assertEquals(label == CrimeLabel.LOW, m.relativeTitle != null)
        }
    }

    @Test fun `a ratio built on a tiny count is not a level`() {
        val peer = SafetyWorld.peers["US"] ?: return
        val city = WorldCity("Testville", "US", 38.5, -121.7, 10.0, 2025, mapOf(SafetyCategory.ROBBERY to 20.0), mapOf(SafetyCategory.ROBBERY to 2), 10_000L, sourceName = "agency")
        val cls = SafetyClassifier.city(city, peer) ?: return
        val m = SafetyPageModels.of(assessment(SafetyTier.POINT, cls, whole = SafetyArea.Scope.CITY, area = "Testville"))!!
        val f = m.figures.first { it.key == "robbery" }
        assertNull(f.level)
        assertNull(f.comparison)
        assertFalse(m.leveled)
    }

    @Test fun `level band edges are one function`() {
        assertEquals(CrimeLabel.LOW, SafetyPageModels.levelForRatio(0.849))
        assertEquals(CrimeLabel.MODERATE, SafetyPageModels.levelForRatio(0.85))
        assertEquals(CrimeLabel.MODERATE, SafetyPageModels.levelForRatio(1.699))
        assertEquals(CrimeLabel.HIGH, SafetyPageModels.levelForRatio(1.7))
        assertEquals(CrimeLabel.HIGH, SafetyPageModels.levelForRatio(40.0))
    }

    @Test fun `every bundled city figure reads one level with its comparison`() {
        var total = 0
        var bad = 0
        for (city in SafetyWorld.cities) {
            val cls = SafetyClassifier.city(city, SafetyWorld.peers[city.iso2]) ?: continue
            val m = SafetyPageModels.of(assessment(SafetyTier.POINT, cls, whole = SafetyArea.Scope.CITY, area = city.name)) ?: continue
            for (f in m.figures) {
                val cmp = f.comparison ?: continue
                total++
                val word = cmp.substringBefore(" the ")
                val implied = when {
                    word in setOf("Far below", "A quarter of", "A third of", "Half", "Below") -> CrimeLabel.LOW
                    word in setOf("About", "Above") -> CrimeLabel.MODERATE
                    else -> CrimeLabel.HIGH
                }
                if (f.level != implied) { bad++; if (bad <= 10) println("DISAGREE ${city.name} ${f.key} level=${f.level} text=$cmp") }
            }
            val top = m.figures.filter { it.included }.mapNotNull { it.level }.maxByOrNull { it.ordinal }
            if (top != null && m.level != cls.label) { bad++; println("HEADLINE ${city.name} ${m.level} vs absolute ${cls.label}") }
            if (top != null && (top.ordinal > cls.label.ordinal) != (m.relativeTitle != null)) { bad++; println("RELATIVE ${city.name} top=$top abs=${cls.label} title=${m.relativeTitle}") }
        }
        println("DISAGREEMENTS $bad of $total comparison rows")
        assertTrue(total > 0)
        assertEquals(0, bad)
    }

    @Test fun `source and area names never show a raw layer id`() {
        val http = FakeHttp { null }
        val raws = ArrayList<String>()
        SafetySources.default(SafetyFetcher(http)).values.forEach { raws += it.attribution }
        SafetyWorld.cities.forEach { if (it.sourceName.isNotBlank()) raws += it.sourceName }
        raws += SafetyWorld.ATTRIBUTION
        for (e in SafetyHoods.index()) SafetyHoods.city(e.id)?.let { raws += it.attribution }
        raws += listOf("Eurostat crim_gen_reg, police-recorded offenses by NUTS 3 region", "City of X open data (Police_Crime_3Years)", "X Police: POLICE_BEATS", "crimemapping.com, police agency data (personal use)")
        val bad = raws.filter { SourceNames.hasRawId(SourceNames.display(it)) }
        assertTrue("raw ids still shown: ${bad.take(5)}", bad.isEmpty())
        assertEquals("Eurostat regional crime statistics, police-recorded offenses by NUTS 3 region", SourceNames.display("Eurostat crim_gen_reg, police-recorded offenses by NUTS 3 region"))
        assertEquals("City of X open data", SourceNames.display("City of X open data (Police_Crime_3Years)"))
        assertEquals("crimemapping.com, police agency data", SourceNames.display("crimemapping.com, police agency data (personal use)"))
        assertEquals("Local police service", SourceNames.display("Police service Community Safety Dashboard (public Power BI report); City open data community boundaries"))
        assertEquals("South Australia Police", SourceNames.display("South Australia Police (data.sa.gov.au, CC BY 4.0)"))
        assertEquals("NYC Open Data: NYPD Complaint Data", SourceNames.display("NYC Open Data: NYPD Complaint Data (qgea-i56i); population 2020 Census"))
        assertEquals("Police beats", AdminNames.display("POLICE_BEATS"))
        assertEquals("Chicago police beat 3M", AdminNames.display("police beat 3M", "Chicago"))
    }

    @Test fun `a counts-only page of thousands has no level and no few-reports claim`() {
        val thousands = assessment(SafetyTier.NEIGHBOURHOOD, SafetyClassifier.country("CH", "Switzerland", 2024), counts = mapOf(SafetyCategory.VIOLENCE to 3546), area = "Zurich")
        val m = SafetyPageModels.of(thousands)!!
        assertFalse(m.leveled)
        assertEquals("violent crime 3,546 reports in the past 12 months", m.kinds)
    }

    @Test fun `F5 area names map raw administrative strings to display names`() {
        assertEquals("Egypt", AdminNames.display("Egypt, Arab Rep."))
        assertEquals("Iran", AdminNames.display("Iran, Islamic Rep."))
        assertEquals("Chicago police beat 6B", AdminNames.display("Beat 6B", "Chicago"))
        assertEquals("Police beat 6B", AdminNames.display("Beat 6B"))
        assertEquals("Davis", AdminNames.display(" Davis "))
        assertEquals("Nearby", AdminNames.display("the surrounding area"))
    }

    @Test fun `rates are shown as they are and the city footnote has no possessive`() {
        assertEquals("0.7", SafetyPageModels.rateText(0.69))
        assertEquals("21", SafetyPageModels.rateText(21.4))
        assertEquals("612", SafetyPageModels.rateText(611.6))
        assertEquals("1,202", SafetyPageModels.rateText(1201.7))
        assertEquals("57", SafetyPageModels.rateText(57.0))
        val city = WorldCity("Testville", "US", 38.5, -121.7, 10.0, 2025, mapOf(SafetyCategory.THEFT_PERSON to 1202.0, SafetyCategory.VEHICLE to 61.0),
            mapOf(SafetyCategory.THEFT_PERSON to 1202, SafetyCategory.VEHICLE to 61), 100_000L, sourceName = "agency")
        val cls = SafetyClassifier.city(city, SafetyWorld.peers["US"]) ?: return
        val m = SafetyPageModels.of(assessment(SafetyTier.POINT, cls, whole = SafetyArea.Scope.CITY, area = "Testville"))!!
        assertTrue(m.figures.none { it.line!!.contains("over") })
        assertTrue(m.figures.any { it.line!!.startsWith("1,202 per 100,000 people") })
        assertTrue(m.basis!!.startsWith("Ratings compare reported rates per resident against the "))
        assertTrue(m.basis!!.contains("Low is below average, Moderate is around or slightly above average, and High is well above average."))
        assertFalse(m.basis!!.contains("0.85"))
        assertFalse(m.basis!!.contains("1.7"))
        assertFalse(m.basis!!.contains("homicide"))
        assertFalse(m.basis!!.contains("'s"))
    }

    @Test fun `comparison wording on each boundary`() {
        val r = "the US average"
        val cases = listOf(
            0.149 to "Far below the US average", 0.15 to "A quarter of the US average", 0.289 to "A quarter of the US average",
            0.29 to "A third of the US average", 0.419 to "A third of the US average", 0.42 to "Half the US average",
            0.599 to "Half the US average", 0.6 to "Below the US average", 0.849 to "Below the US average",
            0.85 to "About the US average", 1.199 to "About the US average", 1.2 to "Above the US average",
            1.699 to "Above the US average", 1.7 to "Twice the US average", 2.499 to "Twice the US average",
            2.5 to "3 times the US average", 3.4 to "3 times the US average", 3.5 to "4 times the US average", 11.6 to "12 times the US average",
        )
        for ((ratio, text) in cases) assertEquals("ratio $ratio", text, SafetyPageModels.comparisonText(ratio, r))
    }

    @Test fun `reference names follow the data`() {
        assertEquals("the US average", SafetyClassifier.nationalAverage("United States"))
        assertEquals("the UK average", SafetyClassifier.nationalAverage("United Kingdom"))
        assertEquals("the national average", SafetyClassifier.nationalAverage("Narnia"))
        assertEquals("the Davis average", SafetyClassifier.cityAverage("Davis"))
        assertEquals("the city average", SafetyClassifier.cityAverage("Greater Manchester, England"))
        assertEquals("the city average", SafetyClassifier.cityAverage(""))
    }

    @Test fun `a city row compares with the national average and opens to the numbers, a kind without a reference keeps its count line`() {
        val peer = SafetyWorld.peers["US"] ?: return
        val city = WorldCity("Testville", "US", 38.5, -121.7, 10.0, 2025, mapOf(SafetyCategory.VIOLENCE to 170.0, SafetyCategory.WEAPONS to 30.0),
            mapOf(SafetyCategory.VIOLENCE to 114, SafetyCategory.WEAPONS to 20), 67_000L, sourceName = "agency")
        val cls = SafetyClassifier.city(city, peer) ?: return
        val m = SafetyPageModels.of(assessment(SafetyTier.POINT, cls, whole = SafetyArea.Scope.CITY, area = "Testville"))!!
        val v = m.figures.first { it.key == "violence" }
        if (v.ratio != null) {
            assertTrue(v.comparison!!.endsWith("the US average"))
            assertTrue(v.detail!!.contains("114 reports"))
            assertTrue(v.detail!!.contains("US average"))
            assertFalse(m.footnote!!.contains("tap a row"))
        }
        m.figures.filter { it.ratio == null }.forEach { assertNull(it.comparison) }
    }

    @Test fun `a country compares homicide with the world median and nothing else`() {
        val row = SafetyWorld.countries()["AE"]!!
        val m = SafetyPageModels.of(assessment(SafetyTier.COUNTRY, SafetyClassifier.country("AE", row.name, row.year), attribution = SafetyWorld.ATTRIBUTION, area = row.name))!!
        assertTrue(m.figures.first().comparison!!.endsWith(" the world median"))
        assertTrue(m.figures.drop(1).all { it.comparison == null })
    }

    @Test fun `a point figure shows counts and never a comparison, so the text is the same on every open`() {
        val a = assessment(
            cls = ukCountry, counts = mapOf(SafetyCategory.VEHICLE to 40, SafetyCategory.VIOLENCE to 12),
            notices = listOf(notice(SafetyCategory.VEHICLE, SafetyLevel.HIGHER, 40)), area = "London", adjusted = true,
        )
        val m = SafetyPageModels.of(a)!!
        assertTrue(m.figures.all { it.comparison == null })
        val b = SafetyPageModels.of(assessment(cls = ukCountry, counts = mapOf(SafetyCategory.VEHICLE to 40, SafetyCategory.VIOLENCE to 12), notices = a.notices, area = "London", adjusted = false))!!
        assertEquals(m.figures.map { it.comparison to it.line }, b.figures.map { it.comparison to it.line })
    }

    @Test fun `report where the level word and the comparison disagree across the bundled cities`() {
        var total = 0
        var bad = 0
        var highBelow = 0
        var modBelowHalf = 0
        for (city in SafetyWorld.cities) {
            val cls = SafetyClassifier.city(city, SafetyWorld.peers[city.iso2]) ?: continue
            if (cls.refName.isBlank()) continue
            for (f in cls.categories) {
                if (f.ratio == null || !f.included) continue
                total++
                if (f.label == CrimeLabel.HIGH && f.ratio < 0.85) highBelow++
                if (f.label == CrimeLabel.MODERATE && f.ratio < 0.6) modBelowHalf++
                if (SafetyPageModels.contradicts(f.label, f.ratio)) {
                    bad++
                    if (bad <= 25) println("CONTRADICTION ${city.name} ${city.iso2} ${f.key} level=${f.label} ratio=${"%.2f".format(f.ratio)} -> ${SafetyPageModels.comparisonText(f.ratio, cls.refName)}")
                }
            }
        }
        println("CONTRADICTIONS $bad of $total counted city figures; HIGH below 0.85: $highBelow; MODERATE below 0.6: $modBelowHalf")
        assertTrue(total > 0)
    }

    @Test fun `heading says what the numbers cover`() {
        val point = SafetyPageModels.of(assessment(cls = ukCountry, counts = mapOf(SafetyCategory.VIOLENCE to 17), notices = listOf(notice(SafetyCategory.VIOLENCE, SafetyLevel.HIGHER, 17)), area = "New York City"))!!
        assertEquals("Around this spot", point.heading)
        assertEquals("New York City", point.subheading)
        val ae = SafetyWorld.countries()["AE"]!!
        val country = SafetyPageModels.of(assessment(SafetyTier.COUNTRY, SafetyClassifier.country("AE", ae.name, ae.year), attribution = SafetyWorld.ATTRIBUTION, area = ae.name))!!
        assertEquals("Country: United Arab Emirates", country.heading)
        assertNull(country.subheading)
    }

    @Test fun `a park or a neighborhood asks for the neighborhood table`() {
        assertTrue(SafetyArea.prefersHood(app.vela.core.area.AreaKind.NEIGHBORHOOD, null))
        assertTrue(SafetyArea.prefersHood(app.vela.core.area.AreaKind.OTHER, "City park"))
        assertFalse(SafetyArea.prefersHood(app.vela.core.area.AreaKind.OTHER, "Restaurant"))
        assertFalse(SafetyArea.prefersHood(app.vela.core.area.AreaKind.CITY, null))
    }

    @Test fun `a park inside a bundled neighborhood table is answered by the table, a restaurant by the point source`() = runBlocking {
        val p = LatLng(43.6426, -79.3871)
        val today = LocalDate.of(2026, 11, 30)
        lateinit var centerHolder: LatLng
        val stub = object : SafetySource {
            override val id = "toronto"
            override val attribution = "stub point source"
            override suspend fun load(req: SafetyRequest): SafetyData? = PointData(
                id, (1..40).map { CrimeRecord(centerHolder.lat, centerHolder.lng, SafetyCategory.VIOLENCE, req.window.end.minusDays(5).toEpochDay()) }, "Dec 2025 to Nov 2026",
            )
            override suspend fun cityTotals(window: SafetyWindow): Map<SafetyCategory, Int>? = mapOf(SafetyCategory.VIOLENCE to 20000, SafetyCategory.ROBBERY to 3000)
        }
        val repo = SafetyRepository(mapOf("toronto" to stub), world = SafetyWorldSource(null), today = { today })
        centerHolder = repo.snap(p)
        assertEquals(SafetyTier.POINT, repo.assess(p)!!.tier)
        assertEquals(SafetyTier.NEIGHBOURHOOD, repo.assess(p, null, preferHood = true)!!.tier)
    }

    @Test fun `a point source that runs to the start of a month names the last full month`() {
        val src = CrimeMappingSource(SafetyFetcher(FakeHttp { null }))
        assertEquals("Jul 2026 to Nov 2026", src.periodLabel(LocalDate.of(2026, 7, 1), LocalDate.of(2026, 12, 1)))
        assertEquals("Jun 2026 to Nov 2026", src.periodLabel(LocalDate.of(2026, 6, 29), LocalDate.of(2026, 11, 29)))
    }

    private fun hoodFigure(key: String, name: String, plural: String, n: Int, level: CrimeLabel, share: Double) =
        CrimeCategoryFigure(key, name, plural, SeverityClass.VIOLENT, n, null, level, true, share, 1.0)

    @Test fun `the mostly words name only rows rated at the headline level`() {
        val theft = hoodFigure("theft", "Theft", "thefts", 1202, CrimeLabel.MODERATE, 0.6)
        val violent = hoodFigure("violence", "Violent crime", "assaults", 114, CrimeLabel.LOW, 0.2)
        val vehicle = hoodFigure("vehicle", "Vehicle crime", "vehicle thefts", 61, CrimeLabel.LOW, 0.1)
        val cls = CrimeClassification("Testville", "Testville", SafetyTier.NEIGHBOURHOOD, "2025", CrimeLabel.MODERATE, listOf(theft, violent, vehicle),
            listOf(theft, violent), "", null, Denominator.RESIDENTS, 1.0, null, 1.0)
        val m = SafetyPageModels.of(assessment(SafetyTier.NEIGHBOURHOOD, cls))!!
        assertEquals(CrimeLabel.MODERATE, m.level)
        assertEquals("mostly theft", m.kinds)
    }

    @Test fun `two rows at the headline level are both named`() {
        val a = hoodFigure("violence", "Violent crime", "assaults", 507, CrimeLabel.HIGH, 0.5)
        val b = hoodFigure("theft_person", "Theft from the person", "street thefts", 1243, CrimeLabel.HIGH, 0.4)
        val cls = CrimeClassification("Testville", "Testville", SafetyTier.NEIGHBOURHOOD, "2025", CrimeLabel.HIGH, listOf(b, a), listOf(b, a), "", null, Denominator.RESIDENTS, 1.0, null, 1.0)
        assertEquals("mostly pickpocketing and violent crime", SafetyPageModels.of(assessment(SafetyTier.NEIGHBOURHOOD, cls))!!.kinds)
    }

    @Test fun `a neighborhood is named with its city and a unit that holds the city name is not repeated`() {
        fun model(unit: String, city: String): SafetyPageModel {
            val f = CrimeCategoryFigure("violence", "Violent crime", "assaults", SeverityClass.VIOLENT, 40, null, CrimeLabel.MODERATE, true, 1.0, 1.0, 1.0)
            val cls = CrimeClassification(unit, city, SafetyTier.NEIGHBOURHOOD, "2025", CrimeLabel.MODERATE, listOf(f), listOf(f), "", null, Denominator.RESIDENTS, 1.0, null, 1.0, "agency", "the $city average")
            return SafetyPageModels.of(assessment(SafetyTier.NEIGHBOURHOOD, cls))!!
        }
        val a = model("Chelsea", "New York")
        assertEquals("Chelsea, New York", a.area)
        assertTrue(a.footnote!!.startsWith("Chelsea, New York · "))
        assertEquals("Richmond District, San Francisco", model("Richmond District", "San Francisco").area)
        assertEquals("New York Mills", model("New York Mills", "New York").area)
        assertEquals("Chelsea", AdminNames.withCity("Chelsea", ""))
    }

    @Test fun `period text comes from the data`() {
        assertEquals("in 2024", SafetyPageModels.periodText("2024", FigureScope.CITY))
        assertEquals("from Nov 2025 to Oct 2026", SafetyPageModels.periodText("Nov 2025 to Oct 2026", FigureScope.NEIGHBOURHOOD))
        assertEquals("from Jul 2026 to Nov 2026", SafetyPageModels.periodText("Jul 2026 to Nov 2026", FigureScope.POINT))
        assertEquals("in the past 12 months", SafetyPageModels.periodText("", FigureScope.POINT))
        assertEquals("", SafetyPageModels.periodText("", FigureScope.COUNTRY))
    }

    @Test fun `a kind outside the level shows its count and no level word`() {
        // Sacramento's police beat 4A: no bike theft and 22 weapons crimes in twelve months, both without a comparison.
        val m = SafetyPageModels.of(SafetyHoods.assess(LatLng(38.5590, -121.4752), 1L)!!)!!
        val shown = m.figures.associateBy { it.key }
        assertEquals(0, shown.getValue("bike").count)
        assertNull(shown.getValue("bike").level)
        assertNull(shown.getValue("weapons").level)
        assertTrue(m.figures.filter { it.included }.any { it.level != null })
    }
}
