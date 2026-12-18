package app.vela.core.safety

import app.vela.core.model.LatLng

/**
 * Per-force crime rates of England and Wales relative to London, so a place outside London is judged against its own
 * police force and not against London's per-resident rates (which would hide every offence above the local norm).
 * Source: Home Office police recorded crime open data tables, police force area (12 months to June 2026, quarterly
 * file of 2026-10-22), over the ONS police force area populations (offences / rate per 1,000 of ONS table P3 of the
 * year to June 2026). Each figure is the force's offences per resident over the Metropolitan Police's, with the
 * categories matched to data.police.uk's own: theft from the person; vehicle offences; robbery; violence against the
 * person plus sexual offences; bicycle theft; possession of weapons. Figures computed offline by
 * jobs/safetya2-1129/dl/ewni (ods.py + the ONS xlsx); refresh once a year. Order of each row:
 * [SafetyCategory.THEFT_PERSON], VEHICLE, ROBBERY, VIOLENCE, BIKE_THEFT, WEAPONS.
 */
object UkForceRates {
    private val ORDER = listOf(
        SafetyCategory.THEFT_PERSON, SafetyCategory.VEHICLE, SafetyCategory.ROBBERY,
        SafetyCategory.VIOLENCE, SafetyCategory.BIKE_THEFT, SafetyCategory.WEAPONS,
    )

    private val TABLE: Map<String, String> = mapOf(
        "avon-and-somerset" to "0.05,0.538,0.462,1.335,0.638,0.824",
        "bedfordshire" to "0.066,0.593,0.313,0.925,0.429,1.063",
        "cambridgeshire" to "0.084,0.429,0.19,1.007,1.093,1.511",
        "cheshire" to "0.03,0.207,0.118,1.085,0.359,0.911",
        "cleveland" to "0.057,0.632,0.724,1.625,0.491,1.575",
        "cumbria" to "0.037,0.162,0.083,1.154,0.301,1.316",
        "derbyshire" to "0.07,0.345,0.207,1.209,0.252,1.217",
        "devon-and-cornwall" to "0.047,0.204,0.131,1.119,0.242,1.074",
        "dorset" to "0.042,0.459,0.163,0.827,0.515,0.624",
        "durham" to "0.031,0.424,0.186,1.271,0.234,1.049",
        "dyfed-powys" to "0.023,0.142,0.051,1.153,0.138,1.009",
        "essex" to "0.058,0.561,0.219,1.097,0.392,1.102",
        "gloucestershire" to "0.045,0.39,0.258,0.938,0.599,0.821",
        "greater-manchester" to "0.135,0.567,0.421,1.47,0.511,2.047",
        "gwent" to "0.026,0.556,0.21,1.376,0.23,1.323",
        "hampshire" to "0.053,0.379,0.25,1.083,0.491,1.308",
        "hertfordshire" to "0.086,0.516,0.225,0.94,0.464,0.824",
        "humberside" to "0.043,0.409,0.331,1.372,0.851,1.13",
        "kent" to "0.047,0.411,0.218,1.136,0.343,1.169",
        "lancashire" to "0.05,0.438,0.22,1.271,0.382,1.343",
        "leicestershire" to "0.082,0.469,0.206,1.014,0.565,0.793",
        "lincolnshire" to "0.016,0.303,0.208,1.036,0.44,0.682",
        "merseyside" to "0.066,0.369,0.279,1.313,0.479,1.143",
        "norfolk" to "0.046,0.159,0.125,0.96,0.514,1.034",
        "north-wales" to "0.018,0.181,0.075,1.207,0.276,0.962",
        "north-yorkshire" to "0.02,0.187,0.137,0.779,0.512,0.741",
        "northamptonshire" to "0.033,0.498,0.378,0.985,0.304,1.353",
        "northumbria" to "0.091,0.476,0.441,1.159,0.402,1.13",
        "nottinghamshire" to "0.105,0.5,0.461,1.113,0.599,1.644",
        "south-wales" to "0.056,0.49,0.212,1.097,0.505,1.114",
        "south-yorkshire" to "0.078,0.754,0.45,1.356,0.358,1.698",
        "staffordshire" to "0.026,0.415,0.288,1.182,0.438,1.252",
        "suffolk" to "0.035,0.273,0.105,0.855,0.342,1.033",
        "surrey" to "0.043,0.358,0.156,0.801,0.322,0.809",
        "sussex" to "0.062,0.313,0.305,0.952,0.469,1.691",
        "thames-valley" to "0.07,0.449,0.227,0.865,0.691,0.629",
        "warwickshire" to "0.034,0.535,0.225,0.844,0.351,1.122",
        "west-mercia" to "0.024,0.254,0.18,0.887,0.303,0.887",
        "west-midlands" to "0.098,0.979,0.615,1.432,0.369,2.724",
        "west-yorkshire" to "0.104,0.704,0.426,1.575,0.423,1.157",
        "wiltshire" to "0.034,0.255,0.114,0.865,0.363,0.714",
    )

    /** Rest of England and Wales outside London, population weighted: used for Northern Ireland (PSNI publishes no table in this format). */
    private const val OUTSIDE_LONDON = "0.063,0.462,0.287,1.148,0.45,1.248"

    private fun scales(row: String): Map<SafetyCategory, Double> =
        row.split(',').mapIndexed { i, v -> ORDER[i] to v.toDouble() }.toMap()

    /** The baseline of a police.uk force id ("thames-valley"); London forces are 1.0 by definition; an unknown id is null (no answer). */
    fun baseline(forceId: String): CityBaseline? = when (forceId) {
        "metropolitan", "city-of-london" -> CityBaseline("London", emptyMap())
        "northern-ireland" -> CityBaseline("England and Wales outside London", scales(OUTSIDE_LONDON))
        else -> TABLE[forceId]?.let { CityBaseline(forceName(forceId), scales(it)) }
    }

    /** "thames-valley" to "Thames Valley". */
    fun forceName(id: String): String = id.split('-').joinToString(" ") { w -> if (w == "and") w else w.replaceFirstChar { it.uppercase() } }
        .replace("Dyfed Powys", "Dyfed-Powys")

    val forceIds: Set<String> get() = TABLE.keys

    /** The URL that names the force holding a point (one request, any cell). */
    fun locateUrl(p: LatLng): String =
        "https://data.police.uk/api/locate-neighbourhood?q=${"%.5f".format(java.util.Locale.ROOT, p.lat)},${"%.5f".format(java.util.Locale.ROOT, p.lng)}"
}
