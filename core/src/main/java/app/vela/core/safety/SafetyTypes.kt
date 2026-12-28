package app.vela.core.safety

import app.vela.core.model.LatLng
import java.time.LocalDate

/**
 * The traveller-facing crime groups. [minCount] is the fewest reports within the radius that may raise a notice at
 * all (a ratio on three reports is noise); the numbers come from the multi-city prototype of 2026-11-29.
 * [noun] is the short word a "mostly ..." line strings together; [counted] is the plural that follows a number ("30 car thefts and break-ins reported").
 */
enum class SafetyCategory(val key: String, val noun: String, val headline: String, val minCount: Int, val counted: String) {
    THEFT_PERSON("theft_person", "pickpocketing", "Pickpocketing", 15, "pickpocketing and bag snatching"),
    VEHICLE("vehicle", "car crime", "Vehicle crime", 15, "car thefts and break-ins"),
    ROBBERY("robbery", "robberies", "Robbery", 8, "robberies"),
    VIOLENCE("violence", "violent crime", "Violent crime", 30, "violent crimes"),
    BIKE_THEFT("bike", "bike theft", "Bike theft", 10, "bicycle thefts"),
    WEAPONS("weapons", "weapons crime", "Weapons crime", 5, "weapons crimes"),
    /** Every crime a police service records, as one total: only a table that publishes no kinds (Zambia, Malawi, Botswana, Namibia) carries it, and then it is the only row. Never a kind of crime. */
    ALL_OFFENSES("all_offenses", "all crime", "All crime", 30, "reported crimes of every kind"),
}

/**
 * The one place a crime kind gets the name a person reads. A source's or the classifier's own name ("Theft from the person") stays in
 * data and logs; every row title goes through [kindTitle], so the police wording never reaches the screen.
 */
object SafetyLabels {
    const val THEFT_PERSON_TITLE = "Pickpocketing"

    /** The row title for classifier kind [key]; [name] is the kind's own name, used for every kind whose name is already plain. */
    fun kindTitle(key: String, name: String): String = if (key == SafetyCategory.THEFT_PERSON.key) THEFT_PERSON_TITLE else name
}

/** Owner-approved levels: ratio to the city's typical, exposure-adjusted. */
enum class SafetyLevel(val label: String, val adjective: String, val minRatio: Double) {
    NONE("Typical", "typical", 0.0),
    HIGHER("Higher than usual", "higher than usual", 2.0),
    HIGH("High", "high", 3.0),
    VERY_HIGH("Very high", "very high", 5.0),
    ;

    companion object {
        fun forRatio(ratio: Double): SafetyLevel = entries.lastOrNull { ratio >= it.minRatio } ?: NONE
    }
}

/** One reported offence. [hour] is the local hour of day when the source has it; [weapon] when the record says a weapon was involved. */
class CrimeRecord(
    val lat: Double,
    val lng: Double,
    val category: SafetyCategory,
    val epochDay: Long,
    val hour: Int? = null,
    val weapon: Boolean = false,
)

/** The scoring window: the last 12 months ending [end]; [start] is 24 months back so sources that can, supply the year before for the trend. */
class SafetyWindow(val end: LocalDate) {
    val currentStart: LocalDate get() = end.minusMonths(12)
    val priorStart: LocalDate get() = end.minusMonths(24)

    /** The window's label: twelve calendar months ending with [end]'s month ("Nov 2025 to Oct 2026"), [lagMonths] earlier for a source that runs behind. A 12 month window never reads as 13 months. */
    fun periodLabel(lagMonths: Long = 0): String =
        "${SafetyScorer.monthLabel(end.minusMonths(lagMonths + 11))} to ${SafetyScorer.monthLabel(end.minusMonths(lagMonths))}"
}

/** What a source needs to answer one place. */
class SafetyRequest(val center: LatLng, val window: SafetyWindow, val radiusM: Int = SAFETY_RADIUS_M)

const val SAFETY_RADIUS_M = 300

/** The kinds a street-level source can track: every one but the all-offenses total, which only an area table carries (it has no London fit in [SafetyModel]). */
internal val ALL_CATEGORIES: Set<SafetyCategory> = SafetyCategory.entries.filter { it != SafetyCategory.ALL_OFFENSES }.toSet()

/** What a source returns: individual offences (point sources) or counts for the neighborhood that holds the place (area sources). */
sealed interface SafetyData {
    val sourceId: String
}

/**
 * Point offences near the request. [periodLabel] names the months they cover ("Oct 2025 to Sep 2026"); [monthsCovered]
 * is how many of the 12 current-year months are actually present (UK data lags and a month can be missing);
 * [priorYearCovered] is true when the records also reach back to the 12 months before (the trend); [truncated] is true
 * when the source's row cap cut the list (counts are then lower bounds). [currentFromDay] is the epoch day the current
 * year starts at when the source's own months do not line up with the window (null = the window's own start).
 * [tracked] lists the categories the source records at all: the others are "not recorded here", never "zero".
 */
class PointData(
    override val sourceId: String,
    val records: List<CrimeRecord>,
    val periodLabel: String,
    val monthsCovered: Int = 12,
    val priorYearCovered: Boolean = false,
    val truncated: Boolean = false,
    val currentFromDay: Long? = null,
    val tracked: Set<SafetyCategory> = ALL_CATEGORIES,
    /** The words for the period in a notice when it does not end about now ("in the 12 months to Oct 27"). */
    val span: String? = null,
) : SafetyData

/** What an area source's unit is called in a notice ("in the neighborhood", "in the commune", ...). */
enum class AreaUnit(val phrase: String) {
    NEIGHBOURHOOD("in the neighbourhood"),
    COMMUNE("in the commune"),
    PRECINCT("in the police precinct"),
    REGION("in the region"),
    MUNICIPALITY("in the municipality"),
}

/**
 * Counts for the area containing the place over 12 months, with the residents (when known) and the reference rate
 * per 1,000 residents of the wider region ([referenceName], e.g. "the national rate") the ratio is taken against.
 */
class AreaData(
    override val sourceId: String,
    val areaName: String,
    val unit: AreaUnit,
    val counts: Map<SafetyCategory, Int>,
    val residents: Int?,
    val referencePer1000: Map<SafetyCategory, Double>,
    val referenceName: String,
    val period: String,
    val tracked: Set<SafetyCategory> = counts.keys.toSet(),
    /** The [SafetyCategory.THEFT_PERSON] count is general theft (all larceny), shown and worded as "Theft", never "Pickpocketing". */
    val generalTheft: Boolean = false,
    /** True for a table whose rows each carry a level from their ratio to [referencePer1000] (the page then lists every counted kind with a level and a comparison in words). */
    val compare: Boolean = false,
    /** What kind of area the figures cover when the page words it by level ("province level", "police service level"); null = the default city wording. */
    val levelLabel: String? = null,
    /** What the source publishes when it is less than the usual kinds ("thefts only", "all crimes together"): the row and the page say it and no overall level is given. */
    val only: String? = null,
    /** True when the figures are old enough that the row names their year next to the area. */
    val dated: Boolean = false,
) : SafetyData

/** How fine the figures behind an assessment are: a street circle, a neighborhood, a whole city, or a whole country. */
enum class SafetyTier(val label: String) {
    POINT("point level"), NEIGHBOURHOOD("neighbourhood level"), CITY("city level"), COUNTRY("country level"),
}

/** One notice: a category that is above the city's typical for the place. [text] is the complete plain sentence pair BUILD B may show as is. */
class SafetyNotice(
    val category: SafetyCategory,
    val level: SafetyLevel,
    val count: Int,
    val expected: Double,
    val ratio: Double,
    val weaponCount: Int,
    val trendPct: Int?,
    val unitPhrase: String,
    val headline: String,
    val text: String,
)

/** Hours of day (0-23) when most reports fall: [startHour] to [startHour]+3, [share] of the reports that carry an hour. */
class BusiestHours(val startHour: Int, val share: Double) {
    val label: String get() = "${hour12(startHour)} to ${hour12((startHour + 3) % 24)}"

    private fun hour12(h: Int): String = when {
        h == 0 -> "12 am"
        h < 12 -> "$h am"
        h == 12 -> "12 pm"
        else -> "${h - 12} pm"
    }
}

/**
 * The whole answer for one place. [notices] holds only categories at or above "Higher than usual", strongest first;
 * [counts] lists every category the source records with its raw count so the safety page can show the quiet ones too (a
 * category missing from [counts] is one this source does not record: show nothing, not "0"). [exposureAdjusted]
 * is false when the exposure lookup failed and the typical circle of the city was used instead.
 */
class SafetyAssessment(
    val center: LatLng,
    val sourceId: String,
    val attribution: String,
    val periodLabel: String,
    val unitPhrase: String,
    val cityName: String,
    val notices: List<SafetyNotice>,
    val counts: Map<SafetyCategory, Int>,
    val busiest: BusiestHours?,
    val exposureAdjusted: Boolean,
    val truncated: Boolean,
    val computedAtMs: Long,
    val tier: SafetyTier = SafetyTier.POINT,
    val areaName: String = cityName,
    val dataYear: Int? = null,
    val ratesPer100k: Map<SafetyCategory, Double> = emptyMap(),
    /** The tier words shown under the headline; differs from [SafetyTier.label] for a borough row ("borough level"). */
    val tierLabel: String = tier.label,
    /** The place's label on the common scale (SafetyClassifier), from the finest bundled tier; null when no tier has figures. */
    val classification: CrimeClassification? = null,
    /** Set by [SafetyArea.apply] when the sheet describes a whole city, region or country: the page then shows that area's own figures, never the pin's. */
    val wholeScope: SafetyArea.Scope? = null,
    /** The [SafetyCategory.THEFT_PERSON] figures are general theft (an area source's larceny count): worded "Theft", never "Pickpocketing". */
    val generalTheft: Boolean = false,
    /** The area table row this answer came from when its page compares every kind with a reference ([AreaData.compare]); kept in the stored copy so the comparison survives a cache read. */
    val areaSource: AreaData? = null,
) {
    val topLevel: SafetyLevel get() = notices.maxOfOrNull { it.level } ?: SafetyLevel.NONE

    /** The same assessment carrying [c]. */
    fun withClassification(c: CrimeClassification?, whole: SafetyArea.Scope? = wholeScope): SafetyAssessment = SafetyAssessment(
        center, sourceId, attribution, periodLabel, unitPhrase, cityName, notices, counts, busiest, exposureAdjusted, truncated,
        computedAtMs, tier, areaName, dataYear, ratesPer100k, tierLabel, c, whole, generalTheft, areaSource,
    )
}

/** A recent incident near the place (CityAlert supplement); never counted into a level. */
class RecentIncident(
    val lat: Double,
    val lng: Double,
    val type: String,
    val title: String,
    val timeIso: String,
    val sourceKey: String,
    val distanceM: Int,
)
