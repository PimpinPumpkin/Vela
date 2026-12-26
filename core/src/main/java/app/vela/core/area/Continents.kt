package app.vela.core.area

import java.util.Locale

/**
 * A country's ISO code, continent and flag, from its English name: the typed-search country row reads
 * "Country in Europe" and shows the flag, as Google's does. Transcontinental countries take the
 * conventional side (Russia and Cyprus Europe; Turkey, Georgia, Armenia, Azerbaijan, Kazakhstan Asia; Egypt Africa).
 */
object Continents {
    private fun codes(s: String) = s.split(' ').filter { it.isNotEmpty() }
    private val byContinent: Map<String, Set<String>> = mapOf(
        "Europe" to codes("AD AL AT AX BA BE BG BY CH CY CZ DE DK EE ES FI FO FR GB GG GI GR HR HU IE IM IS IT JE LI LT LU LV MC MD ME MK MT NL NO PL PT RO RS RU SE SI SJ SK SM UA VA XK").toSet(),
        "Asia" to codes("AE AF AM AZ BD BH BN BT CN GE HK ID IL IN IQ IR JO JP KG KH KP KR KW KZ LA LB LK MM MN MO MV MY NP OM PH PK PS QA SA SG SY TH TJ TL TM TR TW UZ VN YE").toSet(),
        "Africa" to codes("AO BF BI BJ BW CD CF CG CI CM CV DJ DZ EG EH ER ET GA GH GM GN GQ GW KE KM LR LS LY MA MG ML MR MU MW MZ NA NE NG RE RW SC SD SL SN SO SS ST SZ TD TG TN TZ UG YT ZA ZM ZW").toSet(),
        "North America" to codes("AG AI AW BB BL BM BQ BS BZ CA CR CU CW DM DO GD GL GP GT HN HT JM KN KY LC MF MQ MS MX NI PA PM PR SV SX TC TT US VC VG VI").toSet(),
        "South America" to codes("AR BO BR CL CO EC FK GF GY PE PY SR UY VE").toSet(),
        "Oceania" to codes("AS AU CK FJ FM GU KI MH MP NC NR NU NZ PF PG PN PW SB TK TO TV VU WF WS").toSet(),
        "Antarctica" to codes("AQ BV GS HM TF").toSet(),
    )

    /**
     * Google's own phrase under a country row (the `zi` field of its autocomplete entity), by ISO code: it names a subregion
     * ("Country in South Asia", "Country in the Caribbean"), not always the continent. Generated 2026-11-30 from the reply for each
     * country name, then checked against the Google Maps app for 14 countries (Nepal, Denmark, Brazil, Kenya, Egypt, Mexico, Spain,
     * France, Australia, Jordan, Finland, Chad: all equal; plain "Country" kept only where the app shows it: Spain, Egypt).
     * A country missing here falls back to the continent table above.
     */
    private val googleLabels: Map<String, String> by lazy {
        val m = HashMap<String, String>()
        for ((label, set) in listOf(
        "Country in Europe" to codes("AD AL BA BE BY CH CZ DE DK EE FR GB HR IE IS IT LI LT LU LV MD ME MK MT NL PL RO RS SE SI SK SM UA VA"),
        "Country" to codes("EG ES GE"),
        "Country in East Africa" to codes("BI DJ ER ET KE KM MG MU MZ RW SC SO SS TZ UG"),
        "Country in West Africa" to codes("BF BJ CI GH GM GN GW LR ML NE NG SL SN TG"),
        "Country in the Middle East" to codes("AE BH CY IL IQ IR JO KW LB OM QA SA SY YE"),
        "Country in the Caribbean" to codes("AG BB BS CU DM GD HT JM KN LC TT VC"),
        "Country in Asia" to codes("AM BN ID KH LA MM MY PH SG TH TL VN"),
        "Country in Oceania" to codes("AU FJ FM KI MH NR NZ PG PW SB TO WS"),
        "Country in South America" to codes("AR BO BR CL CO EC GY PE SR UY VE"),
        "Country in Central Africa" to codes("AO CD CF CM GA GQ ST TD"),
        "Country in South Asia" to codes("BD BT IN LK MV NP PK"),
        "Country in Central America" to codes("BZ CR GT NI PA SV"),
        "Country in East Asia" to codes("CN JP KP KR MN"),
        "Country in Central Asia" to codes("KG KZ TJ TM UZ"),
        "Country in Africa" to codes("CV MR ZM ZW"),
        "Country in North Africa" to codes("DZ LY MA TN"),
        "Country in Southern Africa" to codes("LS NA SZ ZA"),
        "Island country" to codes("AW CK NU"),
        "Country in North America" to codes("CA MX US"),
        "Country in the Balkans" to codes("BG GR"),
        "Landlocked country" to codes("MW"),
        )) for (iso in set) m[iso] = label
        m
    }

    private val isoByName: Map<String, String> by lazy {
        val m = HashMap<String, String>()
        for (iso in Locale.getISOCountries()) m[AreaNames.norm(Locale("", iso).getDisplayCountry(Locale.ENGLISH))] = iso
        m += mapOf(
            "usa" to "US", "united states of america" to "US", "uk" to "GB", "england" to "GB", "scotland" to "GB", "wales" to "GB",
            "northern ireland" to "GB", "czechia" to "CZ", "turkiye" to "TR", "turkey" to "TR", "south korea" to "KR", "north korea" to "KP",
            "russia" to "RU", "vietnam" to "VN", "ivory coast" to "CI",
        )
        m
    }

    /** The ISO 3166 alpha-2 code of the country named [name], or null. */
    fun isoOf(name: String?): String? = isoByName[AreaNames.norm(name ?: return null)]

    /** The continent of the country [name] ("Europe", "North America", ...), or null. */
    fun continentOf(name: String?): String? {
        val iso = isoOf(name) ?: return null
        return byContinent.entries.firstOrNull { iso in it.value }?.key
    }

    /** Google's phrase for [name] ("Country in South Asia"), else "Country in <continent>"; plain "Country" when neither is known. */
    fun countryLabel(name: String?): String =
        territoryLabels[AreaNames.norm(name ?: "")] ?: isoOf(name)?.let { googleLabels[it] } ?: continentOf(name)?.let { "Country in $it" } ?: "Country"

    /** Places whose description Google words in a way Vela has not measured: with no line from Google they show none, not a derived "Country in ...". */
    fun noLine(name: String?): Boolean = AreaNames.norm(name ?: "") in setOf("taiwan", "scotland", "england", "wales", "northern ireland")

    /** Places that are not sovereign states, worded so none reads "Country" (only when Google's own description is missing: [AreaSuggest.googleDescription] wins). */
    private val territoryLabels: Map<String, String> = mapOf(
        "hong kong" to "Special administrative regions of China", "macau" to "Special administrative regions of China",
        "macao" to "Special administrative regions of China",
        "puerto rico" to "Territory of the United States", "guam" to "Territory of the United States",
        "us virgin islands" to "Territory of the United States", "american samoa" to "Territory of the United States",
        "greenland" to "Autonomous territory of Denmark", "faroe islands" to "Autonomous territory of Denmark",
        "gibraltar" to "Territory of the United Kingdom",
    )

    /** The flag emoji (two regional indicator letters) of the country [name], or null. */
    fun flagOf(name: String?): String? {
        val iso = isoOf(name) ?: return null
        return String(iso.flatMap { listOf(0x1F1E6 + (it - 'A')) }.toIntArray(), 0, 2)
    }
}
