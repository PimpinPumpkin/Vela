package app.vela.core.safety

/**
 * One African country answered at its first sub-national level (state, region ...) from the national statistics office's or police's own table, bundled as an
 * [AreaTable] (`tools/crimeworld/build_africa.py` over `africa_<cc>.py`). [id] is the source id and the profile id; [iso] keeps a neighbor's place out of the profile's
 * boxes; [residents] is the country's population (profile display only).
 */
class AfricaCountry(
    val id: String,
    val iso: String,
    val country: String,
    val resource: String,
    val attribution: String,
    val unit: AreaUnit,
    val levelLabel: String,
    val residents: Int,
    /** A unit key to its own tier label when it differs from [levelLabel]. */
    val levelByKey: Map<String, String> = emptyMap(),
)

/**
 * The Africa round (sp-crimeafrica-1202): one generic loader over [AreaTable] plus one entry per country in [countries]. A place is read against the unit whose
 * bundled outline holds it, else the unit within [SafetyHoods.EDGE_M] of an outline edge ([AreaEdge]); a point in no unit (the sea, a neighbor) hands over to the
 * next source, which is the country row. South Africa keeps its own precinct source.
 */
object AfricaSubnational {
    val countries: List<AfricaCountry> = listOf(
        AfricaCountry(
            "ng-state", "NG", "Nigeria", "ng_states.json",
            "National Bureau of Statistics (Nigeria), Crime Statistics: Reported Offences by Type and State 2017, and projected population 2017 (Demographic Statistics Bulletin 2020); geoBoundaries/GRID3 state outlines (CC BY 4.0)",
            AreaUnit.REGION, "state level", 200_000_000,
        ),
        AfricaCountry(
            "tz-region", "TZ", "Tanzania", "tz_regions.json",
            "National Bureau of Statistics (Tanzania) and Tanzania Police Force, Crime and Traffic Incidents Statistics January-December 2025, and the 2022 census (Tanzania in Figures 2024); geoBoundaries/NBS region outlines (CC BY 4.0)",
            AreaUnit.REGION, "region level", 65_000_000,
        ),
        AfricaCountry(
            "zw-province", "ZW", "Zimbabwe", "zw_provinces.json",
            "Zimbabwe National Statistics Agency (ZIMSTAT), Crime in Zimbabwe, Fourth Quarter 2025 (police recorded crime by province, one quarter); geoBoundaries/ZIMSTAT province outlines (CC BY 3.0 IGO)",
            AreaUnit.REGION, "province level", 15_000_000,
        ),
        AfricaCountry(
            "ke-county", "KE", "Kenya", "ke_counties.json",
            "National Police Service, Annual Crime Report 2021 (offences per county), checked against the KNBS Economic Survey 2026; KNBS 2019 census population; geoBoundaries county outlines (public domain)",
            AreaUnit.REGION, "county level", 48_000_000,
        ),
        AfricaCountry(
            "rw-province", "RW", "Rwanda", "rw_provinces.json",
            "Rwanda Investigation Bureau via the NISR Statistical Yearbook 2025 (ten most frequent offences by province, 2024); NISR 2022 census population; geoBoundaries outlines (CC BY 4.0)",
            AreaUnit.REGION, "province level", 13_000_000,
        ),
        AfricaCountry(
            "ug-district", "UG", "Uganda", "ug_districts.json",
            "Uganda Police Force, Annual Crime Report 2025 (district and station rows; the three Kampala Metropolitan Police regions summed into one metropolitan area); UBOS population projection via OCHA COD-PS; UBOS/OCHA district outlines (CC BY-IGO)",
            AreaUnit.MUNICIPALITY, "district level", 47_000_000,
            // The three Kampala Metropolitan Police regions are one unit over the Kampala, Wakiso and Mukono outlines (africa_ug.py).
            levelByKey = mapOf("UGKMP" to "metropolitan police area level"),
        ),
        AfricaCountry(
            "gh-region", "GH", "Ghana", "gh_regions.json",
            "Ghana Police Service, Director-General CID, crime statistics January to 21 May 2018 (police regions summed into today's regions); Ghana Statistical Service 2021 census; geoBoundaries region outlines (CC BY-SA 2.0)",
            AreaUnit.REGION, "region level", 31_000_000,
        ),
        // Totals only: the report publishes one all-offenses figure per district and no kinds (the page model's totals-only row).
        AfricaCountry(
            "mw-district", "MW", "Malawi", "mw_districts.json",
            "Malawi Police Service, Annual Report 2023 (recorded cases by district, all offenses together, the cities counted in their districts); Malawi National Statistics Office 2023 population projection via OCHA COD-PS; NSO/OCHA district outlines (CC BY-IGO)",
            AreaUnit.MUNICIPALITY, "district level", 20_000_000,
        ),
    )

    /** The unit holding the point, else the nearest within the 600 m edge rule. */
    val LOCATOR = AreaLocator { _, table, lat, lng -> (table.keyAt(lat, lng) ?: AreaEdge.keyNear(table, lat, lng))?.let { AreaKey(it) } }

    fun profiles(): List<SafetyProfile> = countries.map {
        SafetyProfile(it.id, it.country, it.residents, AreaTables.load(it.resource).outlineBoxes(0.02), it.id, fixedBaseline = true, iso = it.iso)
    }

    fun sources(fetcher: SafetyFetcher): List<SafetySource> = countries.map {
        AreaTableSource(it.id, it.attribution, it.resource, it.unit, LOCATOR, fetcher, levelLabel = it.levelLabel, levelByKey = it.levelByKey)
    }
}
