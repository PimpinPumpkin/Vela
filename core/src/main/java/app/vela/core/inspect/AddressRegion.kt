package app.vela.core.inspect

/** The state or province an address names, as the source ids write it ("us-nd", "ca-sk"): at a border the address knows better than an outline. */
internal object AddressRegion {
    private class State(val code: String, val fips: String, val name: String)

    private val STATES = (
        "AL 01 Alabama|AK 02 Alaska|AZ 04 Arizona|AR 05 Arkansas|CA 06 California|CO 08 Colorado|" +
            "CT 09 Connecticut|DE 10 Delaware|DC 11 District of Columbia|FL 12 Florida|GA 13 Georgia|HI 15 Hawaii|" +
            "ID 16 Idaho|IL 17 Illinois|IN 18 Indiana|IA 19 Iowa|KS 20 Kansas|KY 21 Kentucky|" +
            "LA 22 Louisiana|ME 23 Maine|MD 24 Maryland|MA 25 Massachusetts|MI 26 Michigan|MN 27 Minnesota|" +
            "MS 28 Mississippi|MO 29 Missouri|MT 30 Montana|NE 31 Nebraska|NV 32 Nevada|NH 33 New Hampshire|" +
            "NJ 34 New Jersey|NM 35 New Mexico|NY 36 New York|NC 37 North Carolina|ND 38 North Dakota|OH 39 Ohio|" +
            "OK 40 Oklahoma|OR 41 Oregon|PA 42 Pennsylvania|RI 44 Rhode Island|SC 45 South Carolina|SD 46 South Dakota|" +
            "TN 47 Tennessee|TX 48 Texas|UT 49 Utah|VT 50 Vermont|VA 51 Virginia|WA 53 Washington|" +
            "WV 54 West Virginia|WI 55 Wisconsin|WY 56 Wyoming"
        ).split('|').map { State(it.substring(0, 2), it.substring(3, 5), it.substring(6)) }
    private val PROVINCES = mapOf(
        "alberta" to "ab", "british columbia" to "bc", "manitoba" to "mb", "new brunswick" to "nb", "newfoundland and labrador" to "nl", "nova scotia" to "ns", "northwest territories" to "nt",
        "nunavut" to "nu", "ontario" to "on", "prince edward island" to "pe", "quebec" to "qc", "saskatchewan" to "sk", "yukon" to "yt",
    )
    private val WITH_ZIP = Regex(""",\s*([A-Z]{2})\s+\d{5}(?:-\d{4})?(?!\d)""")
    private val AT_END = Regex(""",\s*([A-Z]{2})\s*(?:,\s*(?:USA|US|United States)\s*)?$""")
    private val SPELLED = Regex(""",\s*([\p{L} ]+?)\s*(?:\d{5}(?:-\d{4})?)?\s*(?=,|$)""")

    fun of(address: String?): String? {
        if (address.isNullOrBlank()) return null
        fun state(m: MatchResult?): String? = STATES.firstOrNull { it.code == m?.groupValues?.get(1) }?.let { "us-" + it.code.lowercase() }
        state(WITH_ZIP.findAll(address).lastOrNull())?.let { return it }
        OpenWarningSource.provinceOf(address)?.let { return "ca-" + it.lowercase() }
        state(AT_END.find(address))?.let { return it }
        for (m in SPELLED.findAll(address).toList().asReversed()) {
            val word = InspectionMatcher.fold(m.groupValues[1]).trim()
            STATES.firstOrNull { it.name.equals(word, true) }?.let { return "us-" + it.code.lowercase() }
            PROVINCES[word]?.let { return "ca-$it" }
        }
        return null
    }

    /** The two digits of a state's counties; null for a province. */
    fun fips(region: String): String? = STATES.firstOrNull { "us-" + it.code.lowercase() == region }?.fips

    /** Whether a source may answer for an address in [region]: its id names the same state or province, or none ("us-mhd-net", "passorfail"). */
    fun asks(sourceId: String, region: String?): Boolean = region == null || (OF_ID.find(sourceId)?.value?.dropLast(1) ?: region) == region

    private val OF_ID = Regex("^(?:us|ca)-[a-z]{2}-")
}
