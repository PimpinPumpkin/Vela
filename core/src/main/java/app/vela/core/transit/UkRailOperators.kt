package app.vela.core.transit

/**
 * Great Britain's national rail feed names a service by its operator code plus a service id ("XR215100"): the badge text is the operator's brand
 * from the bundled `uk_rail_operators.tsv` (pure JVM, tested by UkRailOperatorsTest). Used only for a Transitous trip of the `gb-national-rail` feed
 * whose short name has exactly that shape, so no other country's ids are read as operator codes.
 */
object UkRailOperators {
    private const val RESOURCE = "/app/vela/core/transit/uk_rail_operators.tsv"
    private val SHAPE = Regex("[A-Z]{2}[0-9]{6}")
    const val FEED_MARK = "gb-national-rail"

    internal val table: Map<String, String> by lazy { parse(runCatching { UkRailOperators::class.java.getResourceAsStream(RESOURCE)?.use { it.readBytes().toString(Charsets.UTF_8) } }.getOrNull().orEmpty()) }

    internal fun parse(text: String): Map<String, String> = text.lineSequence().filter { it.isNotBlank() && !it.startsWith("#") }
        .mapNotNull { l -> l.split('\t').takeIf { it.size >= 2 }?.let { it[0].trim().removeSuffix("*") to it[1].trim() } }
        .filter { it.first.length == 2 && it.second.isNotEmpty() }.toMap()

    /** The operator's name for [shortName] on [tripId], or "" when the trip is not of the British national rail feed, the shape differs or the code is unknown. */
    fun label(shortName: String, tripId: String?): String {
        val s = shortName.trim()
        if (tripId == null || !tripId.contains(FEED_MARK) || !SHAPE.matches(s)) return ""
        return table[s.substring(0, 2)].orEmpty()
    }
}
