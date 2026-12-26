package app.vela.core.hazard

import app.vela.core.hazard.HazardSeverity.SEVERE

/**
 * Which warnings are shown where, as one table by kind and level. A row gives the lowest level that gets the route card and the
 * drive's notice ([Row.route]) and the lowest that gets a map marker ([Row.marker]); null = never. The first row that fits an alert decides. To correct a kind, change its line.
 *
 * Every service's own levels are already read onto [HazardSeverity] by its parser:
 *
 *   EXTREME   CAP Extreme (NWS Blizzard Warning), Canada red, MeteoAlarm and GDACS red, Japan emergency warning, INMET "grande perigo"
 *   SEVERE    CAP Severe (NWS warnings), Canada orange, MeteoAlarm and GDACS orange, Japan warning, INMET "perigo"
 *   MODERATE  CAP Moderate (NWS advisories), Canada and MeteoAlarm yellow, Japan advisory, Indonesia (one level only)
 *
 * An advisory or a watch never counts, whatever level its service gives it (Canada and NWS call some watches Severe).
 */
object HazardSurfaces {
    class Row(val what: String, val route: HazardSeverity?, val marker: HazardSeverity?, val fits: (Hazard) -> Boolean)

    private fun kinds(vararg k: HazardKind): (Hazard) -> Boolean = { it.kind in k }
    private fun words(re: String): (Hazard) -> Boolean = Regex("\\b($re)", RegexOption.IGNORE_CASE).let { r -> { h: Hazard -> r.containsMatchIn(h.title) } }

    val TABLE: List<Row> = listOf(
        //  kind                                     route   marker
        Row("fog",                                   null,   null, words("fog")), // Canada yellow only
        Row("frost for plants, spray on ships",      null,   null, words("freeze\\b|frost|freezing spray")),
        Row("fire weather outlook (Red Flag)",       null,   null, words("red flag|fire weather")),
        Row("blizzard, winter storm, snow, ice, extreme cold", SEVERE, SEVERE, kinds(HazardKind.WINTER)),
        Row("high wind",                             SEVERE, null, kinds(HazardKind.WIND)),
        Row("flood, coastal flood, heavy rain",      null,   SEVERE, kinds(HazardKind.FLOOD)),
        Row("waves, surge",                          null,   null, kinds(HazardKind.MARINE)),
        Row("tornado",                               SEVERE, SEVERE, kinds(HazardKind.TORNADO)),
        Row("hurricane, typhoon, cyclone",           SEVERE, SEVERE, kinds(HazardKind.CYCLONE)),
        Row("tsunami",                               SEVERE, SEVERE, kinds(HazardKind.TSUNAMI)),
        Row("extreme heat",                          SEVERE, SEVERE, kinds(HazardKind.HEAT)),
        Row("wildfire",                              SEVERE, SEVERE, kinds(HazardKind.FIRE)),
        Row("severe thunderstorm",                   SEVERE, SEVERE, kinds(HazardKind.THUNDERSTORM)),
        Row("anything else",                         SEVERE, SEVERE) { true },
    )

    private val LESSER = Regex("\\b(advisory|watch)\\b", RegexOption.IGNORE_CASE)

    private fun reaches(h: Hazard, least: (Row) -> HazardSeverity?): Boolean {
        if (!HazardPolicy.isShown(h) || LESSER.containsMatchIn(h.title)) return false
        val min = least(TABLE.first { it.fits(h) }) ?: return false
        return h.severity.ordinal <= min.ordinal // the lower ordinal is the worse level
    }

    /** The route card and the drive-start notice. */
    fun onRoute(h: Hazard): Boolean = reaches(h) { it.route }

    /** The marker on the browse map. */
    fun marked(h: Hazard): Boolean = reaches(h) { it.marker }

    /** Shown on either: the kinds whose outlines are worth fetching, and the home card's over the place you are at. */
    fun any(h: Hazard): Boolean = onRoute(h) || marked(h)
}
