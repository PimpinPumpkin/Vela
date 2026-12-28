package app.vela.core.safety

import app.vela.core.model.LatLng
import app.vela.core.model.LatLngBounds

/** Answers from a finer bundled table for a place of [iso], else from [base], whose id it carries, so profiles and stored answers see the same source. */
class LevelFirstSource(
    private val base: SafetySource, private val iso: String, private val finer: SafetySource, override val attribution: String,
) : SafetySource {
    override val id: String get() = base.id

    override suspend fun load(req: SafetyRequest): SafetyData? {
        // An outline drops its holes and is read up to 600 m past its edge: a known neighbor (San Marino, a border town) never takes it.
        val country = try { SafetyWorld.countryIsoAt(req.center) } catch (e: Exception) { null }
        return (if (country == null || country == iso) finer.load(req) else null) ?: base.load(req)
    }

    override suspend fun cityTotals(window: SafetyWindow): Map<SafetyCategory, Int>? = base.cityTotals(window)
    override fun baselineKey(center: LatLng): String? = base.baselineKey(center)
    override suspend fun localBaseline(center: LatLng, window: SafetyWindow, exposure: ExposureSource?): CityBaseline? = base.localBaseline(center, window, exposure)
}

/**
 * The district tables of 2026-12-25: countries that read one
 * figure for everybody, or one per state, now read their districts. Three kinds of entry: a finer table in front of a source that stays ([sources], first part),
 * a country that had no table ([countries], its own profile), and Japan's thefts by municipality, which carry bicycle theft and so use the [FineTable] layout.
 */
object DistrictLevels {
    /** A country whose first table this is. The profile gate is a plain country box plus the country itself, so no table is read before a place needs it. */
    private class Country(
        val id: String, val iso: String, val name: String, val residents: Int, val box: LatLngBounds, val resource: String, val unit: AreaUnit, val level: String, val attribution: String,
        /** Further boxes of a country that one box would stretch over its neighbors. */
        val more: List<LatLngBounds> = emptyList(),
    )

    private fun b(s: Double, w: Double, n: Double, e: Double) = LatLngBounds(s, w, n, e)

    private const val WORLDPOP = "residents estimated from WorldPop 2025 (CC BY 4.0)"

    private val countries: List<Country> = listOf(
        Country(
            "ar-department", "AR", "Argentina", 46_400_000, b(-55.2, -73.6, -21.7, -53.6), "ar_departments.json", AreaUnit.MUNICIPALITY, "department level",
            "Argentina's Ministry of National Security, National Criminal Information System 2025 (CC BY 4.0); National Geographic Institute department outlines",
        ),
        Country(
            "bd-division", "BD", "Bangladesh", 170_000_000, b(20.5, 88.0, 26.7, 92.7), "bd_divisions.json", AreaUnit.REGION, "division level",
            "Bangladesh Police, crime statistics by unit 2024, summed by division; Bangladesh Bureau of Statistics census 2022 population; geoBoundaries outlines",
        ),
        Country(
            "ph-region", "PH", "the Philippines", 112_000_000, b(4.5, 116.8, 21.2, 126.7), "ph_regions.json", AreaUnit.REGION, "region level",
            "Philippine National Police through the Philippine Statistics Authority, 2024; $WORLDPOP; geoBoundaries outlines",
        ),
        Country(
            "pk-punjab", "PK", "Punjab", 129_000_000, b(27.6, 69.2, 34.1, 75.4), "pk_punjab.json", AreaUnit.MUNICIPALITY, "district level",
            "Punjab Bureau of Statistics, registered crimes by district 2020; $WORLDPOP; geoBoundaries outlines",
        ),
        Country(
            "do-province", "DO", "the Dominican Republic", 11_200_000, b(17.4, -72.1, 20.0, -68.3), "do_provinces.json", AreaUnit.REGION, "province level",
            "Dominican National Police, thefts reported by province 2025; $WORLDPOP; Natural Earth outlines",
        ),
        Country(
            HondurasPoliceSource.ID, "HN", "Honduras", 10_800_000, b(12.9, -89.4, 17.5, -83.1), HondurasPoliceSource.TABLE, AreaUnit.MUNICIPALITY, "municipality level",
            "National Police of Honduras (SEPOL), homicides by municipality, the last twelve full months; $WORLDPOP; geoBoundaries outlines (CC BY 4.0)",
        ),
        Country(
            "kg-region", "KG", "Kyrgyzstan", 7_200_000, b(39.1, 69.2, 43.3, 80.3), "kg_regions.json", AreaUnit.REGION, "region level",
            "National Statistical Committee of the Kyrgyz Republic, registered crimes by region 2025 (CC BY-NC-SA 4.0); $WORLDPOP; geoBoundaries outlines",
        ),
        Country(
            "pa-province", "PA", "Panama", 4_500_000, b(7.1, -83.1, 9.7, -77.1), "pa_provinces.json", AreaUnit.REGION, "province level",
            "Panama's Attorney General, complaints of robbery and theft 2025; $WORLDPOP; geoBoundaries outlines",
        ),
        Country(
            "id-province", "ID", "Indonesia", 282_000_000, b(-11.1, 94.9, 6.2, 141.1), "id_provinces.json", AreaUnit.REGION, "province level",
            "Indonesian National Police, National Criminal Information Center yearbook 2024; $WORLDPOP; geoBoundaries outlines",
        ),
        // 23 of 77 provinces hand their figures to a public catalog; the others (Bangkok, Phuket, Surat Thani ...) keep the country row.
        Country(
            "th-province", "TH", "Thailand", 71_600_000, b(5.6, 97.3, 20.5, 105.7), "th_provinces.json", AreaUnit.REGION, "province level",
            "Provincial police of Thailand through the provinces' open data catalogs, offenses against life, body and sex 2024; $WORLDPOP; geoBoundaries outlines",
        ),
        // The newest open figures end with 2022: the prosecutors' portal has not been updated since, so the year stands in the row.
        Country(
            "ru-region", "RU", "Russia", 144_000_000, b(41.1, 27.3, 81.9, 180.0), "ru_regions.json", AreaUnit.REGION, "region level",
            "Prosecutor General's Office of the Russian Federation, registered crimes by region 2022, as republished by tochno.st (CC BY 4.0); $WORLDPOP; geoBoundaries outlines (ODbL)",
            // Kaliningrad, and Chukotka beyond the 180th meridian.
            more = listOf(b(54.3, 19.6, 55.3, 22.9), b(62.5, -180.0, 72.0, -168.9)),
        ),
    )

    fun profiles(): List<SafetyProfile> = countries.map { SafetyProfile(it.id, it.name, it.residents, listOf(it.box) + it.more, it.id, fixedBaseline = true, iso = it.iso) }

    private fun table(id: String, attribution: String, resource: String, unit: AreaUnit, level: String, fetcher: SafetyFetcher, levelOf: (String) -> String? = { null }) =
        AreaTableSource(id, attribution, resource, unit, EuropeMunicipal.LOCATOR, fetcher, levelLabel = level, levelOf = levelOf)

    /**
     * The finer table of each base source, by the base's id (the caller lists these after the bases: the last entry of an id wins). [base] looks a source up by id; an id
     * it does not know is left out.
     */
    fun sources(fetcher: SafetyFetcher, base: (String) -> SafetySource?): List<SafetySource> {
        fun first(id: String, iso: String, attribution: String, resource: String, unit: AreaUnit, level: String): SafetySource? =
            base(id)?.let { LevelFirstSource(it, iso, table(id, attribution, resource, unit, level, fetcher), attribution) }
        val mexico = "Mexico's National Public Security System, crimes by municipality 2025; National Institute of Statistics and Geography census population"
        return listOfNotNull(
            first(
                "in-state", "IN", "National Crime Records Bureau, Crime in India 2022, offenses by district (Government Open Data License - India); residents estimated from the 2011 census and the bureau's 2022 state figures; geoBoundaries and OpenStreetMap outlines (ODbL)",
                "in_districts.json", AreaUnit.MUNICIPALITY, "district level",
            ),
            first("mx-state", "MX", mexico, "mx_municipalities.json", AreaUnit.MUNICIPALITY, "municipality level"),
            // The six city profiles read the ministry's file, which left its address in 2026: the bundled municipality (a borough in the capital) answers them.
            first("mx-sesnsp", "MX", mexico, "mx_municipalities.json", AreaUnit.MUNICIPALITY, "municipality level"),
            first(
                "co-policia", "CO", "Bogota's Security Department, high impact crimes by locality 2025 (CC BY-SA 4.0); National Police of Colombia; $WORLDPOP",
                "co_bogota.json", AreaUnit.NEIGHBOURHOOD, "locality level",
            ),
            base("eurostat-region")?.let { eu ->
                val a = "Istat, offenses reported by the police 2025 (CC BY 4.0)"
                LevelFirstSource(eu, "IT", table("eurostat-region", a, "it_areas.json", AreaUnit.MUNICIPALITY, "province level", fetcher, DistrictLevels::italianCity), "${eu.attribution}; $a")
            },
            base("jp-prefecture")?.let { p ->
                val a = "Kyoto Prefectural Police, crimes by municipality 2025; National Police Agency"
                // Kyoto's city wards are 26101 to 26111.
                val kyoto = table("jp-prefecture", a, KYOTO_RESOURCE, AreaUnit.MUNICIPALITY, "municipality level", fetcher) { if (it.startsWith("261")) "ward level" else null }
                FineFirstSource(LevelFirstSource(p, "JP", kyoto, "$a; ${p.attribution}"), "Prefectural police of Japan, 2025; census 2025 population; municipality outlines", DistrictLevels::japan)
            },
        ) + countries.map {
            // Honduras has no figures on the phone: its police are asked.
            if (it.id == HondurasPoliceSource.ID) HondurasPoliceSource(it.attribution, fetcher) else table(it.id, it.attribution, it.resource, it.unit, it.level, fetcher)
        }
    }

    /** The Italian table holds provinces (ITC11) and, inside them, 108 large municipalities under their six-digit Istat code. */
    internal fun italianCity(key: String): String? = if (key.length == 6 && key.all(Char::isDigit)) "municipality level" else null

    /** Thefts by municipality, 31 prefectures. */
    const val JAPAN_RESOURCE = "jp_municipalities.json"

    /** Every kind of crime by municipality: Fukuoka and Kanagawa (Yokohama, Kawasaki), whose police print it. Kyoto prints the main groups only and has the [AreaTable] [KYOTO_RESOURCE]. */
    const val JAPAN_CRIMES = "jp_crimes.json"
    const val KYOTO_RESOURCE = "jp_kyoto.json"

    /** The municipality (a ward in a city that has them) holding the point, with every kind where the police print them, else its thefts; null in the prefectures without either, which keep the prefecture row. */
    fun japan(lat: Double, lng: Double): AreaData? {
        val tables = listOf(FineTables.load(JAPAN_CRIMES), FineTables.load(JAPAN_RESOURCE))
        // Inside an outline first, in either table: the edge rule of the one must not take a place the other holds.
        for (t in tables) t.unitAt(lat, lng)?.let { return japanData(t, it) }
        for (t in tables) t.unitNear(lat, lng)?.let { return japanData(t, it) }
        return null
    }

    internal fun japanData(t: FineTable, u: FineUnit): AreaData? {
        if (t.refResidents <= 0) return null
        // A thefts file leaves a zero out; the full files name every kind the police print (Fukuoka prints no pickpocketing).
        val tracked = SafetyCategory.entries.filter { it.name in t.ref && (t.only != null || it.name in u.counts) }.toSet()
        if (tracked.isEmpty()) return null
        return AreaData(
            "jp-prefecture", u.name, AreaUnit.MUNICIPALITY, tracked.associateWith { u.counts[it.name] ?: 0 }, u.residents.takeIf { it >= FineLevels.MIN_RESIDENTS },
            tracked.associateWith { (t.ref[it.name] ?: 0) * 1000.0 / t.refResidents }, "the Japanese rate", t.period, tracked,
            compare = true, levelLabel = if (", " in u.name) "ward level" else "municipality level", only = t.only,
        )
    }
}
