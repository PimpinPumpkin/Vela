package app.vela.core.inspect

/** The state or province an address names, as the source ids write it ("us-nd", "ca-sk"): at a border the address knows better than an outline. */
internal object AddressRegion {
    private class State(val code: String, val name: String)

    private val STATES = (
        "AL Alabama|AK Alaska|AZ Arizona|AR Arkansas|CA California|CO Colorado|" +
            "CT Connecticut|DE Delaware|DC District of Columbia|FL Florida|GA Georgia|HI Hawaii|" +
            "ID Idaho|IL Illinois|IN Indiana|IA Iowa|KS Kansas|KY Kentucky|" +
            "LA Louisiana|ME Maine|MD Maryland|MA Massachusetts|MI Michigan|MN Minnesota|" +
            "MS Mississippi|MO Missouri|MT Montana|NE Nebraska|NV Nevada|NH New Hampshire|" +
            "NJ New Jersey|NM New Mexico|NY New York|NC North Carolina|ND North Dakota|OH Ohio|" +
            "OK Oklahoma|OR Oregon|PA Pennsylvania|RI Rhode Island|SC South Carolina|SD South Dakota|" +
            "TN Tennessee|TX Texas|UT Utah|VT Vermont|VA Virginia|WA Washington|" +
            "WV West Virginia|WI Wisconsin|WY Wyoming"
        ).split('|').map { State(it.substring(0, 2), it.substring(3)) }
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

    /** Whether a source may answer for an address in [region]: its id names the same state or province, or none ("passorfail"). */
    fun asks(sourceId: String, region: String?): Boolean = region == null || (OF_ID.find(sourceId)?.value?.dropLast(1) ?: region) == region

    private val OF_ID = Regex("^(?:us|ca)-[a-z]{2}-")
}
