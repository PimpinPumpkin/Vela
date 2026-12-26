package app.vela.core.safety

import app.vela.core.model.LatLngBounds

/**
 * Live incident feeds with positions: Kazakhstan's public map of criminal offenses and nine US cities and counties. Each was read against a second
 * figure before it was wired (robberies of 2025, feed and FBI table: Mesa 245 and 246, Colorado Springs 325 and 321, Tempe 115 and 113, Buffalo 431 and 442, Prince George's
 * County 594 and 630; Montgomery County 529 and 438, because the feed also holds the towns' own police). Boise, Gainesville and St. Louis County have no agency row to compare with.
 *
 * Looked at and left out: Tucson (one row per person involved, not per offense), King County WA (positions rounded to about a kilometer), Cambridge MA (the center of a
 * reporting area), Oakland and Santa Monica CA (several rows per offense: 2,273 and 237 robberies against 1,743 and 142), Chesterfield VA (35 robberies against 73), Lakewood CO (its police mask
 * the positions and ask that the data be read by neighborhood, not around an address).
 */
object MoreFeeds {
    private fun b(s: Double, w: Double, n: Double, e: Double) = LatLngBounds(s, w, n, e)
    private val PERSON_AND_CAR = setOf(SafetyCategory.VIOLENCE, SafetyCategory.ROBBERY, SafetyCategory.VEHICLE, SafetyCategory.WEAPONS, SafetyCategory.THEFT_PERSON)

    /** After the city feeds of [SafetyProfiles] (Washington and Denver hand over what they do not hold) and before the FBI agency rows. */
    val profiles: Array<SafetyProfile> = arrayOf(
        SafetyProfile("kazakhstan", "Kazakhstan", 20_600_000, listOf(b(40.5, 46.4, 55.5, 87.4)), "kz-crimemap", iso = "KZ"),
        SafetyProfile("montgomery-md", "Montgomery County", 1_075_000, listOf(b(38.93, -77.53, 39.36, -76.88)), "montgomery-md"),
        SafetyProfile("prince-georges-md", "Prince George's County", 950_000, listOf(b(38.53, -77.09, 39.13, -76.67)), "prince-georges-md"),
        SafetyProfile("st-louis-county", "St. Louis County", 990_000, listOf(b(38.38, -90.74, 38.89, -90.12)), "st-louis-county"),
        SafetyProfile("tempe", "Tempe", 191_000, listOf(b(33.319, -111.98, 33.466, -111.876)), "tempe"),
        SafetyProfile("mesa", "Mesa", 520_000, listOf(b(33.27, -111.90, 33.52, -111.58)), "mesa"),
        SafetyProfile("colorado-springs", "Colorado Springs", 497_000, listOf(b(38.68, -104.93, 39.04, -104.60)), "colorado-springs"),
        SafetyProfile("boise", "Boise", 236_000, listOf(b(43.50, -116.37, 43.69, -116.10)), "boise"),
        SafetyProfile("gainesville", "Gainesville", 146_000, listOf(b(29.58, -82.46, 29.75, -82.25)), "gainesville"),
        SafetyProfile("buffalo", "Buffalo", 276_000, listOf(b(42.825, -78.925, 42.968, -78.794)), "buffalo"),
    )

    /**
     * The articles of Kazakhstan's Criminal Code of 2014 as the map codes them (article 106 is "1060", 99 is "0990"), in the words [OffenceMapper] reads. Not mapped: theft (188, 187) and
     * fraud (190), which the map does not split by kind; 104 and 105 (negligent death, incitement to suicide: opened for every suicide). Sexual offenses are not on the public map.
     */
    internal val KAZAKHSTAN_ARTICLES: Map<String, String> = mapOf(
        "0990" to "homicide", "1060" to "assault", "1070" to "assault", "1080" to "assault", "1090" to "battery", "1100" to "assault", "1250" to "kidnapping",
        "1910" to "robbery", "1920" to "robbery", "2870" to "weapon offence", "2880" to "weapon offence",
    )

    internal val kazakhstan = ArcGisLayer(
        "https://gis.kgp.kz/arcgis/rest/services/KPSSU/crime/FeatureServer/1", "dat_sover", listOf("crime_code"),
        extraWhere = "crime_code IN (${KAZAKHSTAN_ARTICLES.keys.joinToString(",") { "'$it'" }})",
        tracked = setOf(SafetyCategory.VIOLENCE, SafetyCategory.ROBBERY, SafetyCategory.WEAPONS), words = KAZAKHSTAN_ARTICLES,
    )

    fun sources(fetcher: SafetyFetcher): List<SafetySource> = listOf(
        ArcGisSource("kz-crimemap", "Prosecutor General's Office of Kazakhstan, map of criminal offenses", fetcher, kazakhstan),
        SocrataSource(
            "montgomery-md", "Montgomery County, Maryland, police crime reports", fetcher,
            listOf(SocrataTable("data.montgomerycountymd.gov", "icn6-v9z3", "start_date", "latitude", "longitude", "geolocation", listOf("crimename2", "crimename3"))), PERSON_AND_CAR,
        ),
        SocrataSource(
            "prince-georges-md", "Prince George's County, Maryland, police crime incidents", fetcher,
            listOf(SocrataTable("data.princegeorgescountymd.gov", "xjru-idbe", "date", "latitude", "longitude", "geo_reference_", listOf("clearance_code_inc_type"))),
            setOf(SafetyCategory.VIOLENCE, SafetyCategory.ROBBERY, SafetyCategory.VEHICLE),
        ),
        SocrataSource(
            "mesa", "City of Mesa, police criminal offenses", fetcher,
            listOf(SocrataTable("citydata.mesaaz.gov", "t445-fism", "report_date", "latitude", "longitude", "location_wkt", listOf("offense_description"))), PERSON_AND_CAR,
        ),
        // The table keeps its position only in the point column, so that column is asked for in place of a latitude and a longitude.
        SocrataSource(
            "colorado-springs", "Colorado Springs Police Department, crime level data", fetcher,
            listOf(SocrataTable("policedata.coloradosprings.gov", "bc88-hemr", "reporteddate", "location_point", "location_point", "location_point", listOf("crimecodedescription"), pointCoords = true)), PERSON_AND_CAR,
        ),
        SocrataSource(
            "gainesville", "City of Gainesville, police crime responses", fetcher,
            listOf(SocrataTable("data.cityofgainesville.org", "gvua-xt9q", "report_date", "latitude", "longitude", "location", listOf("narrative"))),
        ),
        // Positions are rounded to three decimals (about 100 m) by the police; thefts come without a kind, so pickpocketing and thefts from cars are not told apart.
        SocrataSource(
            "buffalo", "City of Buffalo, police crime incidents", fetcher,
            listOf(SocrataTable("data.buffalony.gov", "d6g9-xbgu", "incident_datetime", "latitude", "longitude", "location", listOf("parent_incident_type"))),
            setOf(SafetyCategory.VIOLENCE, SafetyCategory.ROBBERY, SafetyCategory.VEHICLE),
        ),
        ArcGisSource(
            "st-louis-county", "St. Louis County Police Department, reported offenses", fetcher,
            ArcGisLayer("https://services2.arcgis.com/w657bnjzrjguNyOy/arcgis/rest/services/crimedata2023_XYTableToPoint2/FeatureServer/0", "dtCalledIntoCad", listOf("OffenseName")),
        ),
        ArcGisSource(
            "tempe", "City of Tempe, police general offenses", fetcher,
            ArcGisLayer("https://services.arcgis.com/lQySeXwbBg53XWDi/arcgis/rest/services/General_Offenses_(Open_Data)/FeatureServer/0", "OccurrenceDatetime", listOf("OffenseCustom")),
        ),
        ArcGisSource(
            "boise", "Boise Police Department, reported crimes", fetcher,
            ArcGisLayer("https://services1.arcgis.com/WHM6qC35aMtyAAlN/arcgis/rest/services/BPD_Crimes_Public/FeatureServer/0", "ReportedDate", listOf("CrimeCodeDescription"), "Occurred_HR", tracked = PERSON_AND_CAR),
        ),
    )
}
