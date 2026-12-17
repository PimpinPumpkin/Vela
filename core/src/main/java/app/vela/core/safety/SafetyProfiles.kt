package app.vela.core.safety

import app.vela.core.model.LatLng
import app.vela.core.model.LatLngBounds
import java.time.LocalDate

/**
 * A place the scorer knows how to answer: its [boxes], the [sourceId] that serves it, the [residents] the baseline
 * divides by, and [fixedBaseline] when no city-wide total can be asked of the source (then the scale vs London is
 * assumed to be 1.0 and the profile says so in [cityName]'s scope).
 */
class SafetyProfile(
    val id: String,
    val cityName: String,
    val residents: Int,
    val boxes: List<LatLngBounds>,
    val sourceId: String,
    val fixedBaseline: Boolean = false,
    val placeBaseline: Boolean = false,
    /**
     * The country (ISO 3166-1 alpha-2) the profile answers for, when its boxes are coarse enough to hold a neighbor's cities. A place whose
     * country is known (the address, else the outlines) and differs is not matched; an unknown country matches, so the gate never hides a profile.
     */
    val iso: String? = null,
) {
    fun contains(p: LatLng): Boolean = boxes.any { p.lat in it.south..it.north && p.lng in it.west..it.east }
}

/** Where each source answers, most specific first: [at] is the first profile that holds the point, [matching] every one in order. */
object SafetyProfiles {
    private fun b(s: Double, w: Double, n: Double, e: Double) = LatLngBounds(s, w, n, e)

    val all: List<SafetyProfile> = listOf(
        SafetyProfile("london", "London", SafetyModel.LONDON_RESIDENTS, listOf(b(51.28, -0.52, 51.70, 0.34)), "uk-police", fixedBaseline = true),
        SafetyProfile("nyc", "New York City", 8_260_000, listOf(b(40.49, -74.27, 40.92, -73.68)), "nyc"),
        SafetyProfile("chicago", "Chicago", 2_660_000, listOf(b(41.64, -87.94, 42.02, -87.52)), "chicago"),
        SafetyProfile("sf", "San Francisco", 810_000, listOf(b(37.70, -122.52, 37.83, -122.35)), "sf"),
        SafetyProfile("seattle", "Seattle", 750_000, listOf(b(47.48, -122.44, 47.74, -122.23)), "seattle"),
        SafetyProfile("denver", "Denver", 715_000, listOf(b(39.61, -105.11, 39.92, -104.60)), "denver"),
        SafetyProfile("toronto", "Toronto", 2_790_000, listOf(b(43.58, -79.64, 43.80, -79.12)), "toronto"),
        SafetyProfile("montreal", "Montreal", 2_000_000, listOf(b(45.41, -73.98, 45.71, -73.47)), "montreal"),
        SafetyProfile("edmonton", "Edmonton", 1_010_000, listOf(b(53.39, -113.72, 53.72, -113.27)), "edmonton"),
        SafetyProfile("cps-communities", "CPS communities", 1_400_000, listOf(b(50.84, -114.32, 51.22, -113.86)), "cps-communities", fixedBaseline = true),
        SafetyProfile("vancouver", "Vancouver", 662_000, listOf(b(49.19, -123.23, 49.32, -123.02)), "vancouver"),
        // Queensland in two boxes that stop at the coastal border: northern NSW towns (Byron, Tweed)
        // fall through to nsw instead of answering Queensland's no-data.
        SafetyProfile("queensland", "Queensland", 5_500_000, listOf(b(-28.16, 138.0, -10.0, 154.0), b(-29.2, 138.0, -28.16, 152.1)), "queensland"),
        // Victoria, local government area level (CSA tables, WorldAreaProfiles): its boxes stay south of the Murray, so they come before New South Wales.
        *WorldAreaProfiles.early,
        // New South Wales, LGA level (BOCSAR workbook): after Queensland so the border strip keeps Queensland's answer.
        SafetyProfile("nsw", "New South Wales", 8_500_000, listOf(b(-37.6, 141.0, -28.0, 153.7)), "nsw-bocsar", fixedBaseline = true),
        // Los Angeles and Nashville have open-data point feeds wired below, ahead of the
        // crimemapping.com fallback that also covers them.
        SafetyProfile("lapd", "Los Angeles", 3_900_000, listOf(b(33.70, -118.67, 34.34, -118.15)), "lapd"),
        SafetyProfile("nashville-mnpd", "Nashville", 700_000, listOf(b(35.97, -87.06, 36.41, -86.52)), "nashville"),
        // crimemapping.com agencies that publish there and have no open-data feed wired here; a spot no agency covers returns no pins (no data).
        SafetyProfile("cm-los-angeles", "Los Angeles", 3_900_000, listOf(b(33.70, -118.67, 34.34, -118.15)), "crimemapping", fixedBaseline = true, placeBaseline = true),
        SafetyProfile("cm-san-diego", "San Diego", 1_390_000, listOf(b(32.55, -117.28, 33.11, -116.91)), "crimemapping", fixedBaseline = true, placeBaseline = true),
        SafetyProfile("cm-san-jose", "San Jose", 1_000_000, listOf(b(37.12, -122.05, 37.47, -121.58)), "crimemapping", fixedBaseline = true, placeBaseline = true),
        SafetyProfile("cm-oakland", "Oakland", 440_000, listOf(b(37.70, -122.34, 37.89, -122.11)), "crimemapping", fixedBaseline = true, placeBaseline = true),
        SafetyProfile("cm-st-louis", "St. Louis", 280_000, listOf(b(38.53, -90.32, 38.80, -90.17)), "crimemapping", fixedBaseline = true, placeBaseline = true),
        SafetyProfile("cm-fort-worth", "Fort Worth", 960_000, listOf(b(32.55, -97.55, 32.99, -97.03)), "crimemapping", fixedBaseline = true, placeBaseline = true),
        SafetyProfile("cm-nashville", "Nashville", 700_000, listOf(b(35.97, -87.06, 36.41, -86.52)), "crimemapping", fixedBaseline = true, placeBaseline = true),
        SafetyProfile("cm-pittsburgh", "Pittsburgh", 300_000, listOf(b(40.36, -80.10, 40.50, -79.86)), "crimemapping", fixedBaseline = true, placeBaseline = true),
        SafetyProfile("netherlands", "the Netherlands", 18_000_000, listOf(b(50.75, 3.3, 53.6, 7.25)), "nl-cbs", fixedBaseline = true, iso = "NL"),
        // South African precincts answer by polygon: a box point outside every precinct (Lesotho, the sea) is "no data", never "quiet".
        SafetyProfile("south-africa", "South Africa", 63_000_000, listOf(b(-34.9, 16.4, -22.1, 33.0)), "za-saps", fixedBaseline = true, iso = "ZA"),
        // Switzerland (before france: its box holds both cities and the first match wins): Zurich municipality/Stadtkreise (canton statistics CSV) and Basel municipality (data.bs.ch records API).
        SafetyProfile("ch-zurich", "Zurich", 435_000, listOf(b(47.31, 8.42, 47.44, 8.66)), "ch-zh", fixedBaseline = true),
        SafetyProfile("ch-basel", "Basel", 176_000, listOf(b(47.50, 7.47, 47.62, 7.71)), "ch-bs", fixedBaseline = true),
        // Metropolitan France in four boxes cut away from the English south coast; an offset place the boxes miss is "no coverage", never a quiet one.
        SafetyProfile(
            "france", "France", 68_000_000,
            listOf(b(41.3, -5.2, 48.9, 9.6), b(48.9, -4.8, 49.8, -1.0), b(48.9, -1.0, 50.0, 8.2), b(50.0, 1.6, 51.1, 8.2)),
            "fr-ssmsi", fixedBaseline = true, iso = "FR",
        ),
        // Scotland by council area (bundled outlines): its boxes reach into the border counties, where the table has no outline and the next profile answers.
        ScotlandAreas.profile(),
        // New Zealand by territorial authority (bundled outlines).
        NewZealandAreas.profile(),
        // The rest of England, Wales and Northern Ireland, scored against the place's own police force (UkForceRates; one locate request per cell).
        SafetyProfile("ewni", "England, Wales and Northern Ireland", 60_000_000, listOf(b(49.9, -5.8, 55.85, 1.85), b(54.0, -8.2, 55.4, -5.4)), "uk-police", fixedBaseline = true, placeBaseline = true, iso = "GB"),
        // Colombia, municipality level (Policia Nacional tables on datos.gov.co): one fixed DIVIPOLA code per city.
        SafetyProfile("co-bogota", "Bogota", 8_034_649, listOf(b(4.50, -74.25, 4.85, -73.95)), "co-policia", fixedBaseline = true),
        SafetyProfile("co-medellin", "Medellin", 2_529_403, listOf(b(6.10, -75.75, 6.40, -75.45)), "co-policia", fixedBaseline = true),
        SafetyProfile("co-cali", "Cali", 2_471_474, listOf(b(3.25, -76.65, 3.55, -76.40)), "co-policia", fixedBaseline = true),
        SafetyProfile("co-barranquilla", "Barranquilla", 1_326_588, listOf(b(10.85, -75.00, 11.10, -74.75)), "co-policia", fixedBaseline = true),
        SafetyProfile("co-cartagena", "Cartagena", 973_035, listOf(b(10.30, -75.65, 10.50, -75.40)), "co-policia", fixedBaseline = true),
        // Mexico, municipality level (SESNSP municipal file): the capital is its 16 alcaldias, the rest one municipio.
        SafetyProfile("mx-cdmx", "Mexico City", 9_209_944, listOf(b(19.05, -99.36, 19.72, -98.94)), "mx-sesnsp", fixedBaseline = true),
        SafetyProfile("mx-guadalajara", "Guadalajara", 1_385_621, listOf(b(20.55, -103.55, 20.85, -103.20)), "mx-sesnsp", fixedBaseline = true),
        SafetyProfile("mx-monterrey", "Monterrey", 1_142_953, listOf(b(25.55, -100.50, 25.85, -100.10)), "mx-sesnsp", fixedBaseline = true),
        SafetyProfile("mx-puebla", "Puebla", 1_692_181, listOf(b(18.90, -98.30, 19.20, -98.00)), "mx-sesnsp", fixedBaseline = true),
        SafetyProfile("mx-tijuana", "Tijuana", 1_922_523, listOf(b(32.35, -117.15, 32.55, -116.75)), "mx-sesnsp", fixedBaseline = true),
        SafetyProfile("mx-juarez", "Juarez", 1_512_450, listOf(b(31.55, -106.65, 31.90, -106.30)), "mx-sesnsp", fixedBaseline = true),
        // Rio de Janeiro city, municipality level (ISP precinct-month file, capital rows only).
        SafetyProfile("br-rio", "Rio de Janeiro", 6_211_223, listOf(b(-23.10, -43.80, -22.70, -43.05)), "br-isp", fixedBaseline = true),
        // Sao Paulo state, municipality level (SSP-SP annual service; a point outside every municipality outline is "no data").
        SafetyProfile("br-sp", "Sao Paulo state", 44_411_238, listOf(b(-25.32, -53.12, -19.77, -44.15)), "br-ssp", fixedBaseline = true),
        // Denmark, kommune level (StatBank STRAF11): Copenhagen, Aarhus, Odense, Aalborg.
        SafetyProfile("dk-copenhagen", "Copenhagen", 668_000, listOf(b(55.60, 12.45, 55.74, 12.68)), "dk-statbank", fixedBaseline = true),
        SafetyProfile("dk-aarhus", "Aarhus", 361_000, listOf(b(56.08, 10.08, 56.24, 10.32)), "dk-statbank", fixedBaseline = true),
        SafetyProfile("dk-odense", "Odense", 208_000, listOf(b(55.34, 10.30, 55.46, 10.50)), "dk-statbank", fixedBaseline = true),
        SafetyProfile("dk-aalborg", "Aalborg", 223_000, listOf(b(56.99, 9.82, 57.11, 10.02)), "dk-statbank", fixedBaseline = true),
        // Norway, kommune level (SSB 08487): Oslo, Bergen, Trondheim, Stavanger.
        SafetyProfile("no-oslo", "Oslo", 724_000, listOf(b(59.85, 10.63, 59.97, 10.87)), "no-ssb", fixedBaseline = true),
        SafetyProfile("no-bergen", "Bergen", 293_000, listOf(b(60.33, 5.20, 60.45, 5.44)), "no-ssb", fixedBaseline = true),
        SafetyProfile("no-trondheim", "Trondheim", 213_000, listOf(b(63.37, 10.27, 63.49, 10.51)), "no-ssb", fixedBaseline = true),
        SafetyProfile("no-stavanger", "Stavanger", 144_000, listOf(b(58.91, 5.61, 59.03, 5.85)), "no-ssb", fixedBaseline = true),
        // Finland, kunta level (StatFin 13ex): Helsinki, Espoo, Tampere, Vantaa, Turku.
        SafetyProfile("fi-helsinki", "Helsinki", 675_000, listOf(b(60.11, 24.82, 60.23, 25.06)), "fi-statfin", fixedBaseline = true),
        SafetyProfile("fi-espoo", "Espoo", 321_000, listOf(b(60.15, 24.53, 60.26, 24.78)), "fi-statfin", fixedBaseline = true),
        SafetyProfile("fi-tampere", "Tampere", 255_000, listOf(b(61.44, 23.64, 61.55, 23.88)), "fi-statfin", fixedBaseline = true),
        SafetyProfile("fi-vantaa", "Vantaa", 248_000, listOf(b(60.24, 24.92, 60.35, 25.16)), "fi-statfin", fixedBaseline = true),
        SafetyProfile("fi-turku", "Turku", 202_000, listOf(b(60.40, 22.15, 60.51, 22.38)), "fi-statfin", fixedBaseline = true),
        // Ireland, Garda division level (CSO CJA07 stations summed per division): Dublin, Cork, Galway, Limerick.
        SafetyProfile("ie-dublin", "Dublin", 1_458_000, listOf(b(53.29, -6.38, 53.41, -6.14)), "ie-cso", fixedBaseline = true),
        SafetyProfile("ie-cork", "Cork", 224_000, listOf(b(51.84, -8.60, 51.96, -8.36)), "ie-cso", fixedBaseline = true),
        SafetyProfile("ie-galway", "Galway", 277_000, listOf(b(53.21, -9.18, 53.33, -8.94)), "ie-cso", fixedBaseline = true),
        SafetyProfile("ie-limerick", "Limerick", 209_000, listOf(b(52.60, -8.75, 52.72, -8.51)), "ie-cso", fixedBaseline = true),
        // Czechia, municipality points (policie.cz map feed): Prague, Brno, Ostrava.
        SafetyProfile("cz-prague", "Prague", 1_335_000, listOf(b(50.01, 14.32, 50.14, 14.56)), "cz-policie", fixedBaseline = true),
        SafetyProfile("cz-brno", "Brno", 402_000, listOf(b(49.13, 16.48, 49.26, 16.73)), "cz-policie", fixedBaseline = true),
        SafetyProfile("cz-ostrava", "Ostrava", 284_000, listOf(b(49.76, 18.14, 49.88, 18.38)), "cz-policie", fixedBaseline = true),
        // Poland, voivodeship level (police HQ CSVs on dane.gov.pl): capitals stand for their region.
        SafetyProfile("pl-warszawa", "the Mazowieckie region", 5_510_000, listOf(b(52.15, 20.89, 52.31, 21.13)), "pl-police", fixedBaseline = true),
        SafetyProfile("pl-krakow", "the Małopolskie region", 3_429_000, listOf(b(50.00, 19.82, 50.13, 20.07)), "pl-police", fixedBaseline = true),
        SafetyProfile("pl-gdansk", "the Pomorskie region", 2_359_000, listOf(b(54.29, 18.52, 54.42, 18.77)), "pl-police", fixedBaseline = true),
        SafetyProfile("pl-wroclaw", "the Dolnośląskie region", 2_886_000, listOf(b(51.04, 16.91, 51.17, 17.16)), "pl-police", fixedBaseline = true),
        SafetyProfile("pl-poznan", "the Wielkopolskie region", 3_489_000, listOf(b(52.34, 16.81, 52.47, 17.06)), "pl-police", fixedBaseline = true),
        SafetyProfile("pl-lodz", "the Łódzkie region", 2_357_000, listOf(b(51.69, 19.33, 51.83, 19.58)), "pl-police", fixedBaseline = true),
        SafetyProfile("pl-katowice", "the Śląskie region", 4_321_000, listOf(b(50.20, 18.90, 50.32, 19.15)), "pl-police", fixedBaseline = true),
        // Tokyo, ward level (MPD cho-chome file summed to wards; mainland plus Izu/Ogasawara).
        SafetyProfile("tokyo", "Tokyo", 14_078_000, listOf(b(34.0, 138.7, 35.95, 141.0), b(26.5, 140.5, 34.0, 142.2)), "tokyo-mpd", fixedBaseline = true),
        // Israel, locality level (police case file by Yeshuv on data.gov.il).
        SafetyProfile("israel", "Israel", 9_800_000, listOf(b(29.4, 34.2, 33.4, 35.95)), "il-police", fixedBaseline = true),
        // Hong Kong, territory level (Police in Figures annual JSON).
        SafetyProfile("hongkong", "Hong Kong", 7_526_000, listOf(b(22.15, 113.8, 22.6, 114.5)), "hk-pif", fixedBaseline = true),
        // US and Canadian point feeds wired tonight (SafetyNorthAmerica): most specific first.
        SafetyProfile("york", "York Region", 1_250_000, listOf(b(43.80, -79.81, 44.10, -79.10)), "york"),
        SafetyProfile("halton", "Halton Region", 650_000, listOf(b(43.30, -80.10, 43.70, -79.55)), "halton"),
        SafetyProfile("ottawa", "Ottawa", 1_020_000, listOf(b(45.25, -75.95, 45.60, -75.40)), "ottawa"),
        // Windsor before Detroit: the boxes step along the Detroit River so neither shadows the other.
        SafetyProfile(
            "windsor", "Windsor", 230_000,
            listOf(b(42.31, -83.055, 42.33, -82.90), b(42.25, -83.09, 42.31, -82.90)),
            "windsor",
        ),
        SafetyProfile(
            "detroit", "Detroit", 630_000,
            listOf(
                b(42.33, -83.30, 42.45, -83.04),
                b(42.31, -83.30, 42.33, -83.055),
                b(42.25, -83.30, 42.31, -83.09),
                b(42.34, -83.04, 42.45, -82.90),
            ),
            "detroit",
        ),
        SafetyProfile("dallas", "Dallas", 1_300_000, listOf(b(32.60, -97.12, 33.10, -96.55)), "dallas"),
        SafetyProfile("kcmo", "Kansas City", 510_000, listOf(b(38.90, -94.95, 39.35, -94.40)), "kcmo"),
        SafetyProfile("cincinnati", "Cincinnati", 310_000, listOf(b(39.00, -84.65, 39.25, -84.35)), "cincinnati"),
        SafetyProfile("baton-rouge", "Baton Rouge", 220_000, listOf(b(30.35, -91.30, 30.65, -90.95)), "baton-rouge"),
        SafetyProfile("minneapolis", "Minneapolis", 430_000, listOf(b(44.85, -93.45, 45.15, -92.95)), "minneapolis"),
        SafetyProfile("charlotte", "Charlotte", 920_000, listOf(b(34.95, -81.05, 35.35, -80.55)), "charlotte"),
        SafetyProfile("las-vegas", "Las Vegas", 670_000, listOf(b(35.90, -115.45, 36.40, -114.90)), "las-vegas"),
        SafetyProfile("philadelphia", "Philadelphia", 1_550_000, listOf(b(39.80, -75.35, 40.15, -75.00)), "philadelphia"),
        SafetyProfile("sacramento", "Sacramento", 530_000, listOf(b(38.40, -121.65, 38.75, -121.30)), "sacramento"),
        SafetyProfile("columbus", "Columbus", 910_000, listOf(b(39.80, -83.20, 40.20, -82.80)), "columbus"),
        SafetyProfile("omaha", "Omaha", 480_000, listOf(b(41.10, -96.20, 41.40, -95.80)), "omaha"),
        SafetyProfile("tampa", "Tampa", 400_000, listOf(b(27.75, -82.75, 28.20, -82.15)), "tampa"),
        SafetyProfile("raleigh", "Raleigh", 480_000, listOf(b(35.60, -78.95, 36.00, -78.45)), "raleigh"),
        SafetyProfile("cleveland", "Cleveland", 360_000, listOf(b(41.30, -81.95, 41.65, -81.45)), "cleveland"),
        SafetyProfile("memphis", "Memphis", 620_000, listOf(b(35.00, -90.20, 35.30, -89.80)), "memphis"),
        SafetyProfile("baltimore", "Baltimore", 570_000, listOf(b(39.20, -76.90, 39.45, -76.45)), "baltimore"),
        SafetyProfile("dc", "Washington DC", 700_000, listOf(b(38.80, -77.20, 39.00, -76.90)), "dc"),
        SafetyProfile("boston", "Boston", 650_000, listOf(b(42.20, -71.25, 42.45, -70.95)), "boston"),
        // FBI agency fallbacks (FbiSource, area = agency's municipality) for US metros without a city point feed.
        SafetyProfile("fbi-mesa", "Mesa", 520_000, listOf(b(33.25, -111.95, 33.55, -111.60)), "fbi-mesa", fixedBaseline = true),
        SafetyProfile("fbi-houston", "Houston", 2_410_000, listOf(b(29.55, -95.85, 30.15, -94.90)), "fbi-houston", fixedBaseline = true),
        SafetyProfile("fbi-sanantonio", "San Antonio", 1_550_000, listOf(b(29.25, -98.85, 29.65, -98.15)), "fbi-sanantonio", fixedBaseline = true),
        SafetyProfile("fbi-austin", "Austin", 1_000_000, listOf(b(30.15, -98.00, 30.55, -97.55)), "fbi-austin", fixedBaseline = true),
        SafetyProfile("fbi-phoenix", "Phoenix", 1_690_000, listOf(b(33.25, -112.35, 33.85, -111.85)), "fbi-phoenix", fixedBaseline = true),
        SafetyProfile("fbi-tucson", "Tucson", 557_000, listOf(b(32.05, -111.15, 32.45, -110.75)), "fbi-tucson", fixedBaseline = true),
        SafetyProfile("fbi-miami", "Miami", 499_000, listOf(b(25.55, -80.55, 26.00, -79.95)), "fbi-miami", fixedBaseline = true),
        SafetyProfile("fbi-jacksonville", "Jacksonville", 1_009_000, listOf(b(30.15, -81.95, 30.60, -81.35)), "fbi-jacksonville", fixedBaseline = true),
        SafetyProfile("fbi-portland", "Portland", 631_000, listOf(b(45.40, -122.85, 45.65, -122.35)), "fbi-portland", fixedBaseline = true),
        SafetyProfile("fbi-milwaukee", "Milwaukee", 560_000, listOf(b(42.85, -88.15, 43.25, -87.75)), "fbi-milwaukee", fixedBaseline = true),
        SafetyProfile("fbi-buffalo", "Buffalo", 276_000, listOf(b(42.75, -79.20, 43.05, -78.70)), "fbi-buffalo", fixedBaseline = true),
        SafetyProfile("fbi-rochester", "Rochester", 206_000, listOf(b(43.05, -77.95, 43.35, -77.35)), "fbi-rochester", fixedBaseline = true),
        SafetyProfile("fbi-providence", "Providence", 195_000, listOf(b(41.70, -71.60, 41.90, -71.30)), "fbi-providence", fixedBaseline = true),
        SafetyProfile("fbi-richmond", "Richmond", 236_000, listOf(b(37.40, -77.65, 37.70, -77.30)), "fbi-richmond", fixedBaseline = true),
        SafetyProfile("fbi-birmingham", "Birmingham", 195_000, listOf(b(33.35, -87.05, 33.75, -86.55)), "fbi-birmingham", fixedBaseline = true),
        SafetyProfile("fbi-saltlakecity", "Salt Lake City", 222_000, listOf(b(40.60, -112.10, 40.90, -111.75)), "fbi-saltlakecity", fixedBaseline = true),
        SafetyProfile("fbi-hartford", "Hartford", 123_000, listOf(b(41.65, -72.85, 41.90, -72.60)), "fbi-hartford", fixedBaseline = true),
        SafetyProfile("fbi-grandrapids", "Grand Rapids", 200_000, listOf(b(42.85, -85.85, 43.15, -85.45)), "fbi-grandrapids", fixedBaseline = true),
        SafetyProfile("fbi-okc", "Oklahoma City", 721_000, listOf(b(35.30, -97.80, 35.70, -97.20)), "fbi-okc", fixedBaseline = true),
        SafetyProfile("fbi-tulsa", "Tulsa", 416_000, listOf(b(35.90, -96.20, 36.30, -95.70)), "fbi-tulsa", fixedBaseline = true),
        SafetyProfile("fbi-louisville", "Louisville", 692_000, listOf(b(38.05, -85.95, 38.40, -85.45)), "fbi-louisville", fixedBaseline = true),
        SafetyProfile("fbi-fresno", "Fresno", 552_000, listOf(b(36.60, -120.00, 37.00, -119.60)), "fbi-fresno", fixedBaseline = true),
        SafetyProfile("fbi-indianapolis", "Indianapolis", 904_000, listOf(b(39.60, -86.40, 40.00, -85.90)), "fbi-indianapolis", fixedBaseline = true),
        SafetyProfile("fbi-atlanta", "Atlanta", 526_000, listOf(b(33.55, -84.65, 33.95, -84.15)), "fbi-atlanta", fixedBaseline = true),
        // Estonia, incident points (PPA open-data file); before the Eurostat country boxes below, which hold the region figure.
        SafetyProfile("estonia", "Estonia", 1_370_000, listOf(b(57.5, 21.7, 59.8, 28.3)), "ee-ppa", iso = "EE"),
        // South Australia, suburb level (SA Police table, ABS suburb lookup); after Queensland and New South Wales so their border strips keep their answers.
        SafetyProfile("au-sa", "South Australia", 1_800_000, listOf(b(-38.2, 129.0, -25.9, 141.1)), "au-sa-police", fixedBaseline = true),
    ) + WorldAreaProfiles.late + euRegionProfiles()

    // Europe by NUTS region (Eurostat crim_gen_reg, EurostatRegionSource): one profile per country box, last so every city source above wins.
    // The bundled outlines decide the exact place; a box point outside them (sea, a neighbor without data) answers no data.
    private fun euRegionProfiles(): List<SafetyProfile> =
        // Smallest box first, so no country box is ever fully hidden by a larger one that holds it (Slovenia inside Italy's box).
        EurostatRegionSource.BOXES.entries.sortedBy { (_, b) -> (b.north - b.south) * (b.east - b.west) }.map { (cc, box) ->
            SafetyProfile("eu-" + cc.lowercase(), EurostatRegionSource.adjective(cc), 1, listOf(box), "eurostat-region", fixedBaseline = true)
        }

    /**
     * Every profile whose box holds [p], in list order, minus a profile that names a country other than the place's own ([placeIso] when given,
     * else the country outlines). The caller tries them in turn: a source with no answer for the point hands over to the next, and the bundled
     * region tables (the `eu-*` profiles) and the country row follow the last one.
     */
    fun matching(p: LatLng, placeIso: String? = null): List<SafetyProfile> {
        val held = all.filter { it.contains(p) }
        if (held.none { it.iso != null }) return held
        val country = try { SafetyWorld.countryIsoAt(p, placeIso) } catch (e: Exception) { null } ?: return held
        return held.filter { it.iso == null || it.iso == country }
    }

    fun at(p: LatLng, placeIso: String? = null): SafetyProfile? = matching(p, placeIso).firstOrNull()

    fun byId(id: String): SafetyProfile? = all.firstOrNull { it.id == id }
}

/** The adapters wired for the profiles above, by source id. */
object SafetySources {
    fun default(fetcher: SafetyFetcher): Map<String, SafetySource> {
        fun socrata(id: String, attribution: String, vararg t: SocrataTable): SafetySource = SocrataSource(id, attribution, fetcher, t.toList())
        return (listOf<SafetySource>(
            UkPoliceSource(fetcher),
            CpsCommunitySource(fetcher),
            VancouverSource(fetcher),
            QueenslandSource(fetcher),
            CrimeMappingSource(fetcher),
            NetherlandsSource(fetcher),
            FranceSource(fetcher),
            SouthAfricaSource(fetcher),
            MontrealSource(fetcher),
            ColombiaSource(fetcher),
            MexicoSource(fetcher),
            RioSource(fetcher),
            SaoPauloSource(fetcher),
            DenmarkSource(fetcher),
            NorwaySource(fetcher),
            FinlandSource(fetcher),
            IrelandSource(fetcher),
            CzechiaSource(fetcher),
            PolandSource(fetcher),
            ScotlandAreas.source(fetcher),
            NewZealandAreas.source(fetcher),
            ZurichSource(fetcher),
            BaselSource(fetcher),
            NswBocsSource(fetcher),
            TokyoMpdSource(fetcher),
            IsraelPoliceSource(fetcher),
            HkPifSource(fetcher),
            ArcGisSource(
                "edmonton", "City of Edmonton, Edmonton Police Service community safety data", fetcher,
                ArcGisLayer(
                    "https://services9.arcgis.com/pkzvt2xlZJnPgk1Z/arcgis/rest/services/Historic_Occurrences_CSDP/FeatureServer/0",
                    "Reported_Date", listOf("Occurrence_Group", "Occurrence_Type_Group"), null,
                    "Occurrence_Group IN ('Personal Violence','Sexual Violations') OR Occurrence_Group LIKE 'Weapons%' OR Occurrence_Type_Group = 'Theft of Motor Vehicle'",
                    setOf(SafetyCategory.VEHICLE, SafetyCategory.ROBBERY, SafetyCategory.VIOLENCE, SafetyCategory.WEAPONS),
                ),
            ),
            socrata(
                "nyc", "New York City Open Data, NYPD complaints",
                SocrataTable("data.cityofnewyork.us", "qgea-i56i", "cmplnt_fr_dt", "latitude", "longitude", "lat_lon", listOf("ofns_desc", "pd_desc"), "cmplnt_fr_tm", 2),
                SocrataTable("data.cityofnewyork.us", "5uac-w243", "cmplnt_fr_dt", "latitude", "longitude", "lat_lon", listOf("ofns_desc", "pd_desc"), "cmplnt_fr_tm", 2),
            ),
            socrata("chicago", "City of Chicago Data Portal, CPD crimes", SocrataTable("data.cityofchicago.org", "ijzp-q8t2", "date", "latitude", "longitude", "location", listOf("primary_type", "description"), null, 0)),
            socrata("lapd", "Los Angeles Police Department, LAPD NIBRS offences", NorthAmericaTables.lapd()),
            socrata("dallas", "City of Dallas Open Data, DPD RMS incidents", NorthAmericaTables.dallas()),
            socrata("kcmo", "City of Kansas City, KCPD crime data", NorthAmericaTables.kcmo()),
            socrata("cincinnati", "City of Cincinnati, CPD reported crimes", NorthAmericaTables.cincinnati()),
            socrata("baton-rouge", "City of Baton Rouge, BRPD crime incidents", NorthAmericaTables.batonRouge()),
            ArcGisSource("ottawa", "Ottawa Police Service, criminal offences open data", fetcher, NorthAmericaLayers.ottawa()),
            ArcGisSource("york", "York Regional Police, community safety data", fetcher, NorthAmericaLayers.york()),
            ArcGisSource("halton", "Halton Region police crime map", fetcher, NorthAmericaLayers.halton()),
            ArcGisSource("windsor", "Windsor Police Service, incident reporting", fetcher, NorthAmericaLayers.windsor()),
            ArcGisSource("detroit", "City of Detroit, DPD RMS crime incidents", fetcher, NorthAmericaLayers.detroit()),
            ArcGisSource("minneapolis", "City of Minneapolis, police incidents", fetcher, NorthAmericaLayers.minneapolis()),
            ArcGisSource("charlotte", "City of Charlotte, CMPD incidents", fetcher, NorthAmericaLayers.charlotte()),
            ArcGisSource("las-vegas", "Las Vegas Metropolitan Police Department, reported NIBRS crimes", fetcher, NorthAmericaLayers.lasVegas()),
            ArcGisSource("philadelphia", "City of Philadelphia, police incidents part 1 and 2", fetcher, NorthAmericaLayers.philadelphia()),
            ArcGisSource("sacramento", "City of Sacramento, police crime reports", fetcher, NorthAmericaLayers.sacramento()),
            ArcGisSource("columbus", "City of Columbus, police incident reports", fetcher, NorthAmericaLayers.columbus()),
            ArcGisSource("omaha", "City of Omaha, police incident data", fetcher, NorthAmericaLayers.omaha()),
            ArcGisSource("nashville", "Metropolitan Nashville Police Department, incidents", fetcher, NorthAmericaLayers.nashville()),
            ArcGisSource("tampa", "Tampa Police Department, public crimes", fetcher, NorthAmericaLayers.tampa()),
            ArcGisSource("raleigh", "Raleigh Police Department, NIBRS incidents", fetcher, NorthAmericaLayers.raleigh()),
            ArcGisSource("cleveland", "City of Cleveland, police crime incidents", fetcher, NorthAmericaLayers.cleveland()),
            ArcGisSource("memphis", "Memphis Police Department, public safety incidents", fetcher, NorthAmericaLayers.memphis()),
            ArcGisSource("baltimore", "City of Baltimore, NIBRS group A crime data", fetcher, NorthAmericaLayers.baltimore()),
            MultiArcGisSource("dc", "Metropolitan Police Department, DC crime incidents", fetcher, listOf(NorthAmericaLayers.dc2025(), NorthAmericaLayers.dc2026()), LocalDate.of(2025, 1, 1)),
            BostonSource(fetcher),
            FbiSource("fbi-houston", "Houston", "TXHPD0000", fetcher),
            FbiSource("fbi-sanantonio", "San Antonio", "TXSPD0000", fetcher),
            FbiSource("fbi-austin", "Austin", "TX2270100", fetcher),
            FbiSource("fbi-phoenix", "Phoenix", "AZ0072300", fetcher),
            FbiSource("fbi-tucson", "Tucson", "AZ0100300", fetcher),
            FbiSource("fbi-mesa", "Mesa", "AZ0071700", fetcher),
            FbiSource("fbi-miami", "Miami", "FL0130600", fetcher),
            FbiSource("fbi-jacksonville", "Jacksonville", "FL0160000", fetcher),
            FbiSource("fbi-portland", "Portland", "OR0260200", fetcher),
            FbiSource("fbi-milwaukee", "Milwaukee", "WIMPD0000", fetcher),
            FbiSource("fbi-buffalo", "Buffalo", "NY0140100", fetcher),
            FbiSource("fbi-rochester", "Rochester", "NY0270100", fetcher),
            FbiSource("fbi-providence", "Providence", "RI0040900", fetcher),
            FbiSource("fbi-richmond", "Richmond", "VA1220000", fetcher),
            FbiSource("fbi-birmingham", "Birmingham", "AL0010200", fetcher),
            FbiSource("fbi-saltlakecity", "Salt Lake City", "UT0180300", fetcher),
            FbiSource("fbi-hartford", "Hartford", "CT0006400", fetcher),
            FbiSource("fbi-grandrapids", "Grand Rapids", "MI4143600", fetcher),
            FbiSource("fbi-okc", "Oklahoma City", "OK0550600", fetcher),
            FbiSource("fbi-tulsa", "Tulsa", "OK0720500", fetcher),
            FbiSource("fbi-louisville", "Louisville", "KY0568000", fetcher),
            FbiSource("fbi-fresno", "Fresno", "CA0100500", fetcher),
            FbiSource("fbi-indianapolis", "Indianapolis", "INIPD0000", fetcher),
            FbiSource("fbi-atlanta", "Atlanta", "GAAPD0000", fetcher),
            EurostatRegionSource(fetcher, spainFirst = WorldAreaSources.spain(fetcher)),
            EstoniaPoliceSource(fetcher),
            AustraliaSaSource(fetcher),
            socrata("sf", "DataSF, SFPD incident reports", SocrataTable("data.sf.gov", "wg3w-h783", "incident_datetime", "latitude", "longitude", "point", listOf("incident_category", "incident_subcategory"), null, 0)),
            socrata("seattle", "City of Seattle Open Data, SPD offense reports", SocrataTable("data.seattle.gov", "tazs-3rd5", "offense_date", "latitude", "longitude", null, listOf("offense_sub_category", "nibrs_offense_code_description"), null, 0)),
            ArcGisSource(
                "denver", "City and County of Denver, crime offenses", fetcher,
                ArcGisLayer(
                    "https://services1.arcgis.com/zdB7qR0BtYrg0Xpl/arcgis/rest/services/ODC_CRIME_OFFENSES_P/FeatureServer/324",
                    "FIRST_OCCURRENCE_DATE", listOf("OFFENSE_TYPE_ID", "OFFENSE_CATEGORY_ID"), null,
                    "OFFENSE_CATEGORY_ID IN ('aggravated-assault','auto-theft','larceny','murder','other-crimes-against-persons','robbery','theft-from-motor-vehicle') OR OFFENSE_TYPE_ID LIKE 'weapon%'",
                ),
            ),
            ArcGisSource(
                "toronto", "City of Toronto Open Data, TPS major crime indicators", fetcher,
                ArcGisLayer(
                    "https://services.arcgis.com/S9th0jAJ7bqgIRjw/arcgis/rest/services/Major_Crime_Indicators_Open_Data/FeatureServer/0",
                    "OCC_DATE", listOf("OFFENCE", "CSI_CATEGORY"), "OCC_HOUR",
                    tracked = setOf(SafetyCategory.VEHICLE, SafetyCategory.ROBBERY, SafetyCategory.VIOLENCE),
                ),
            ),
        ) + WorldAreaSources.all(fetcher)).associateBy { it.id }
    }
}
