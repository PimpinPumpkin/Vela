package app.vela.core.area

import java.util.Locale

/**
 * Names of countries and first-level regions, for a pick that arrives with no category and no
 * place type (an Apple address row, a search hit whose marker is missing): the exact name of a
 * country or a state / province / Bundesland, with a subtitle that fits, is that area. Google's
 * own type always wins; this only fills the gap. A listing that has a category never uses it.
 */
object AreaNames {
    private val countries: Set<String> by lazy {
        val out = HashSet<String>()
        for (iso in Locale.getISOCountries()) out += norm(Locale("", iso).getDisplayCountry(Locale.ENGLISH))
        out += setOf("usa", "uk", "united states of america", "england", "scotland", "wales", "northern ireland", "czechia", "turkiye")
        out
    }

    // region -> the countries its subtitle may name
    private val regions: Map<String, List<String>> by lazy {
        val m = HashMap<String, List<String>>()
        fun add(parent: List<String>, names: String) { names.split(",").forEach { m.merge(norm(it), parent) { a, b -> a + b } } }
        val us = listOf("united states", "usa", "us")
        add(us, "Alabama,Alaska,Arizona,Arkansas,California,Colorado,Connecticut,Delaware,Florida,Georgia,Hawaii,Idaho,Illinois,Indiana," +
            "Iowa,Kansas,Kentucky,Louisiana,Maine,Maryland,Massachusetts,Michigan,Minnesota,Mississippi,Missouri,Montana,Nebraska,Nevada," +
            "New Hampshire,New Jersey,New Mexico,New York,North Carolina,North Dakota,Ohio,Oklahoma,Oregon,Pennsylvania,Rhode Island," +
            "South Carolina,South Dakota,Tennessee,Texas,Utah,Vermont,Virginia,Washington,West Virginia,Wisconsin,Wyoming")
        add(listOf("canada"), "Ontario,Quebec,British Columbia,Alberta,Manitoba,Saskatchewan,Nova Scotia,New Brunswick," +
            "Newfoundland and Labrador,Prince Edward Island,Yukon,Northwest Territories,Nunavut")
        add(listOf("germany", "deutschland"), "Bavaria,Bayern,Baden-Wurttemberg,Berlin,Brandenburg,Bremen,Hamburg,Hesse,Hessen," +
            "Lower Saxony,Niedersachsen,Mecklenburg-Vorpommern,North Rhine-Westphalia,Nordrhein-Westfalen,Rhineland-Palatinate," +
            "Rheinland-Pfalz,Saarland,Saxony,Sachsen,Saxony-Anhalt,Sachsen-Anhalt,Schleswig-Holstein,Thuringia,Thüringen")
        add(listOf("australia"), "New South Wales,Victoria,Queensland,Tasmania,South Australia,Western Australia,Northern Territory")
        add(listOf("india"), "Maharashtra,Kerala,Karnataka,Tamil Nadu,Gujarat,Rajasthan,Punjab,Goa,West Bengal,Uttar Pradesh")
        add(listOf("japan"), "Hokkaido,Okinawa,Kyoto,Osaka,Aichi,Hyogo,Kanagawa,Fukuoka")
        add(listOf("austria"), "Tyrol,Tirol,Styria,Carinthia,Salzburg,Vorarlberg,Burgenland,Upper Austria,Lower Austria")
        add(listOf("switzerland"), "Zurich,Bern,Ticino,Valais,Vaud,Geneva,Graubunden")
        add(listOf("italy"), "Tuscany,Lombardy,Sicily,Sardinia,Piedmont,Veneto,Lazio,Campania,Apulia,Puglia,Umbria,Liguria,Emilia-Romagna")
        add(listOf("spain"), "Catalonia,Andalusia,Galicia,Asturias,Aragon,Navarre,Valencia,Castile and Leon,Basque Country")
        add(listOf("france"), "Brittany,Normandy,Provence,Alsace,Occitanie,Corsica,Auvergne-Rhone-Alpes,Ile-de-France")
        m
    }

    internal fun norm(s: String): String =
        java.text.Normalizer.normalize(s.lowercase(), java.text.Normalizer.Form.NFD)
            .replace(Regex("\\p{M}+"), "").replace(Regex("[^a-z0-9]+"), " ").trim()

    /** True when [name] is exactly a country name (any subtitle). */
    fun isCountry(name: String?): Boolean = name != null && norm(name) in countries

    /** True when [name] is exactly a first-level region name (any parent country). */
    fun isRegion(name: String?): Boolean = name != null && norm(name) in regions

    /** "country", "administrative_area_level_1" or null for the exact area [name] with [address] as
     *  its subtitle (blank, or naming the country / parent country; a different country is a business
     *  that shares the name, e.g. "Germany" in the United Arab Emirates). */
    fun typeOf(name: String?, address: String?): String? {
        val n = norm(name ?: return null)
        if (n.isEmpty()) return null
        val a = norm(address.orEmpty())
        regions[n]?.let { parents ->
            if (a.isEmpty() || parents.any { a.contains(norm(it)) }) return "administrative_area_level_1"
        }
        if (n in countries && (a.isEmpty() || a.contains(n))) return "country"
        return labelType(address)
    }

    private val REGION_LABEL = Regex("^(State|Province|Prefecture|Canton|Region|Territory|County|Special administrative region) in .+")

    /** The area type an AREA row's own subtitle states ("Country in Asia", "State in United States"): a Recents entry stores that
     *  label as its second line, and it is the row's identity when the saved record has no type of its own. */
    fun labelType(address: String?): String? {
        val a = address?.trim() ?: return null
        return when {
            a == "Country" || a.startsWith("Country in ") -> "country"
            REGION_LABEL.matches(a) -> "administrative_area_level_1"
            else -> null
        }
    }

    /** English type word of a first-level region by its country ("State" in the United States). */
    private val typeWord = mapOf(
        "united states" to "State", "canada" to "Province", "germany" to "State", "australia" to "State", "india" to "State",
        "japan" to "Prefecture", "austria" to "State", "switzerland" to "Canton", "italy" to "Region", "spain" to "Region", "france" to "Region",
    )

    private fun canonCountry(parentNorm: String): String = when (parentNorm) {
        "united states", "usa", "us" -> "United States"
        "deutschland" -> "Germany"
        else -> parentNorm.split(' ').joinToString(" ") { w -> w.replaceFirstChar { it.titlecase() } }
    }

    /** "State in United States" / "Province in Canada" for the first-level region [name] whose subtitle is [address]
     *  (the parent named there, else the first one listed); "<Country>" when the type word is unknown; null when
     *  [name] is no listed region. */
    fun regionLabel(name: String?, address: String?): String? {
        val parents = regions[norm(name ?: return null)] ?: return null
        val a = norm(address.orEmpty())
        val country = canonCountry(parents.firstOrNull { a.contains(it) } ?: parents.first())
        val word = typeWord[country.lowercase()] ?: return country
        return "$word in $country"
    }
}
