package app.vela.core.safety

/** What a page's figures cover: the pin's circle, a neighborhood table's unit, or a whole city, region or country. */
enum class FigureScope(val word: String, val phrase: String) {
    POINT("", ""),
    NEIGHBOURHOOD("Neighborhood", "neighborhood"),
    CITY("City", "city"),
    BOROUGH("Borough", "borough"),
    COMMUNE("Commune", "commune"),
    MUNICIPALITY("Municipality", "municipality"),
    REGION("Region", "region"),
    COUNTRY("Country", "country"),
    PROVINCE("Province", "province"),
    POLICE("Police district", "police district"),
}

/** One line of the safety page. [line] is the finished counts text when the figure needs one of its own (a rate for a whole area); null = the UI's usual counts line. */
class PageFigure(
    val key: String,
    val category: SafetyCategory?,
    val name: String,
    val noun: String,
    val count: Int?,
    val ratePer100k: Double?,
    val level: CrimeLabel?,
    val included: Boolean,
    val line: String? = null,
    /** The area's rate over the reference's; null = no reference for this kind (never invented). */
    val ratio: Double? = null,
    /** The reference's own rate per 100,000, when it has one. */
    val refValue: Double? = null,
    /** The plain comparison ("Half the US average"); null = the row shows [line] or the UI's counts line. */
    val comparison: String? = null,
    /** The exact numbers a row shows when opened ("170 per 100,000 in 2025 · 114 reports · US average 360"). */
    val detail: String? = null,
)

/**
 * Everything the safety row and the safety page say about one assessment, computed once from the same classified result so
 * the row and the page cannot disagree. [level] is the headline: the highest level among the rows counted in the level (never NONE; [leveled] is false when no row has one); [elevated] are the counted rows at High, the ones
 * the page's parking note reads (vehicle crime at High).
 * [heading] ("Region: Ile-de-France") is null for a place's own circle or neighborhood; [caption] states what a whole-area figure covers
 * and is null for the circle and the neighborhood (the UI's own captions). [sourceName] and [sourcePeriod] name where the
 * figures shown came from, not where the level came from; [periodText] is the phrase after a count ("in 2024", "from Nov 2025 to Oct 2026").
 */
class SafetyPageModel(
    val level: CrimeLabel,
    val area: String,
    val tier: SafetyTier,
    val scope: FigureScope,
    val heading: String?,
    val figures: List<PageFigure>,
    val elevated: List<PageFigure>,
    val kinds: String?,
    val periodText: String,
    val sourceName: String,
    val sourcePeriod: String,
    val caption: String?,
    val basis: String?,
    /** "<Area> · <period>", set when any row carries a comparison. */
    val footnote: String? = null,
    /** False when no counted row carries a level: the sheet row then shows no level word at all. */
    val leveled: Boolean = true,
    /** Set when the rows read higher than the absolute level: the sheet row's neutral title ("Higher than the US average"), never a level word. */
    val relativeTitle: String? = null,
    /** The smaller second line under [heading] for a circle: the city the circle lies in. */
    val subheading: String? = null,
    /** The top row's ratio behind [relativeTitle]; null when the title has no ratio (a circle's "Higher than most of <city>"). */
    val relativeRatio: Double? = null,
    /** True when the only figure is the all-offenses total (a table without kinds): the row's second line says so and no kind is named. */
    val totalsOnly: Boolean = false,
    /** The noun the heading and caption use for the level: [FigureScope.word] unless the table's own tier label names a finer one ("District"). */
    val scopeWord: String = scope.word,
    /** What the source publishes when it is less than the usual kinds ([AreaData.only]): the title is then the comparison itself, never a level word. */
    val only: String? = null,
) {
    /** The look of the comparison title: its ratio's band, or HIGHER for a ratio-less "Higher than..." title; null when there is no relative title. */
    val relativeBand: RelativeBand? get() = if (relativeTitle == null) null else relativeRatio?.let { RelativeBand.of(it) } ?: RelativeBand.HIGHER
}

object SafetyPageModels {
    /** The words before " level" in a tier label ("district level" gives "district"); null for a label without that suffix or one the city wording already says. */
    fun levelNounOf(tierLabel: String): String? =
        tierLabel.trim().takeIf { it.endsWith(" level") }?.removeSuffix(" level")?.trim()?.takeIf { it.isNotEmpty() && it !in setOf("city", "point", "neighbourhood", "country") }

    /** The plain heading word for a source's own tier noun: the police and statistics terms a person does not use become the ones they do. */
    fun plainLevelNoun(noun: String): String = when (noun.lowercase()) {
        "police service" -> "police district"
        "territorial authority" -> "district"
        "metropolitan police area" -> "metro area"
        else -> noun
    }

    /** The notice minimum for a kind that has no [SafetyCategory] of its own. */
    private const val TINY_COUNT = 15

    /** A counted figure with no level reads as "few reports" only below this count. */
    private const val FEW_REPORTS = 20

    private val MONTH_RANGE = Regex("^[A-Z][a-z]{2,8} \\d{4} to ")

    private fun rank(l: CrimeLabel?): Int = when (l) { CrimeLabel.LOW -> 1; CrimeLabel.MODERATE -> 2; CrimeLabel.HIGH -> 3; else -> 0 }

    /** The phrase after a count: a bare year is "in 2024", a month range "from Nov 2025 to Oct 2026", no label on a local tier a rolling "in the past 12 months". */
    fun periodText(label: String, scope: FigureScope): String {
        val l = label.trim()
        return when {
            l.isEmpty() -> if (scope == FigureScope.POINT || scope == FigureScope.NEIGHBOURHOOD) "in the past 12 months" else ""
            MONTH_RANGE.containsMatchIn(l) -> "from $l"
            else -> "in $l"
        }
    }

    /** The plain plural of a kind in the row's second line, by classifier key. */
    private fun nounForKey(key: String, plural: String): String = SafetyClassifier.kind(key)?.plural ?: plural

    private fun excluded(cat: SafetyCategory) = cat == SafetyCategory.BIKE_THEFT || cat == SafetyCategory.WEAPONS

    /** The model for a classified assessment; null while the assessment carries no label (the UI then uses its fallback). */
    fun of(a: SafetyAssessment): SafetyPageModel? {
        val c = a.classification ?: return null
        if (c.label == CrimeLabel.NONE) return null
        val whole = a.wholeScope
        val countryRow = if (c.tier == SafetyTier.COUNTRY) SafetyWorld.countries().values.firstOrNull { it.name == c.areaName } else null
        val useCountry = c.tier == SafetyTier.COUNTRY && (whole != null || a.tier == SafetyTier.COUNTRY)
        val useClass = !useCountry && c.categories.isNotEmpty() &&
            !(a.tier == SafetyTier.POINT && whole == null && c.tier != SafetyTier.NEIGHBOURHOOD && a.counts.isNotEmpty())

        val scope: FigureScope = when {
            useCountry -> FigureScope.COUNTRY
            useClass && c.tier == SafetyTier.NEIGHBOURHOOD -> FigureScope.NEIGHBOURHOOD
            useClass && whole != null -> when (whole) {
                SafetyArea.Scope.REGION -> FigureScope.REGION
                SafetyArea.Scope.COUNTRY -> FigureScope.COUNTRY
                else -> FigureScope.CITY
            }
            useClass -> if (c.tier == SafetyTier.COUNTRY) FigureScope.COUNTRY else when {
                a.tierLabel.startsWith("borough") -> FigureScope.BOROUGH
                a.tierLabel.startsWith("province") -> FigureScope.PROVINCE
                a.tierLabel.startsWith("police") -> FigureScope.POLICE
                // A unit inside a city (Sydney suburb, Buenos Aires barrio, Tokyo block) is never worded as the whole city.
                a.tierLabel.startsWith("suburb") || a.tierLabel.startsWith("barrio") || a.tierLabel.startsWith("block") -> FigureScope.NEIGHBOURHOOD
                else -> FigureScope.CITY
            }
            else -> when (a.tier) {
                SafetyTier.POINT -> FigureScope.POINT
                SafetyTier.CITY -> if (a.tierLabel.startsWith("borough")) FigureScope.BOROUGH else FigureScope.CITY
                SafetyTier.COUNTRY -> FigureScope.COUNTRY
                SafetyTier.NEIGHBOURHOOD -> when {
                    "commune" in a.unitPhrase -> FigureScope.COMMUNE
                    "region" in a.unitPhrase -> FigureScope.REGION
                    "municipality" in a.unitPhrase -> FigureScope.MUNICIPALITY
                    else -> FigureScope.NEIGHBOURHOOD
                }
            }
        }

        // A whole-area table names its own level ("district level" reads "District: Lilongwe"), never the city wording.
        val levelNoun = if ((scope == FigureScope.CITY && !(useClass && whole != null)) || (scope == FigureScope.POLICE && !useCountry)) levelNounOf(a.tierLabel)?.let { plainLevelNoun(it) } else null
        val scopeWord = levelNoun?.replaceFirstChar { it.uppercase() } ?: scope.word
        val scopePhrase = levelNoun ?: scope.phrase

        val rawArea = when {
            useCountry -> countryRow?.name ?: c.areaName
            useClass -> c.areaName
            scope == FigureScope.POINT -> a.cityName.ifBlank { c.areaName }
            else -> a.areaName.ifBlank { c.areaName }
        }
        val shownArea = AdminNames.display(rawArea, c.cityName ?: a.cityName).ifBlank { a.cityName }
        // A neighborhood table's unit is named with its city, so a unit that shares its name with a city elsewhere is not read as that city.
        val area = if (useClass && scope == FigureScope.NEIGHBOURHOOD) AdminNames.withCity(shownArea, c.cityName) else shownArea

        val table = a.areaSource?.takeIf { useClass }
        val only = table?.only
        val figures: List<PageFigure> = when {
            useCountry -> countryFigures(countryRow, c)
            useClass -> c.categories.map { f ->
                val cat = SafetyCategory.entries.firstOrNull { it.key == f.key }
                PageFigure(f.key, cat, SafetyLabels.kindTitle(f.key, f.name), nounForKey(f.key, f.plural), f.count, f.ratePer100k, f.label.takeIf { it != CrimeLabel.NONE }, f.included, ratio = f.ratio, refValue = f.refValue)
            }
            else -> assessFigures(a)
        }.filter { it.count != null || it.ratePer100k != null }

        val sourcePeriod = when {
            useCountry -> countryRow?.year?.toString() ?: c.monthsLabel
            useClass -> c.monthsLabel
            else -> a.periodLabel.ifBlank { a.dataYear?.toString() ?: "" }
        }
        val sourceName = when {
            useCountry -> SafetyWorld.sourceNameFor(countryRow?.iso2 ?: "")
            useClass -> c.sourceName.ifBlank { a.attribution }
            a.attribution == SafetyWorld.ATTRIBUTION ->
                SafetyWorld.cities.firstOrNull { it.name == a.areaName }?.iso2?.let { SafetyWorld.sourceNameFor(it) } ?: a.attribution
            else -> a.attribution
        }
        val period = periodText(sourcePeriod, scope)
        val lined = if (scope == FigureScope.POINT || scope == FigureScope.NEIGHBOURHOOD) figures else figures.map { withRateLine(it, period) }
        val refName = when {
            useCountry -> "the world median"
            useClass -> c.refName
            // A point figure counts reports in a 300 m circle: a whole city's average is another area basis and a late exposure lookup moves it, so a circle shows its counts, never a comparison.
            else -> ""
        }
        // A whole-area ratio over a district few people live in is a daytime-population artifact (offices, visitors), not a rate: counts only, no multiplier.
        val residentsBasis = impliedResidents(lined)
        val topRatio = lined.mapNotNull { it.ratio }.maxOrNull()
        val capped = scope == FigureScope.NEIGHBOURHOOD && topRatio != null && topRatio >= UNIT_RATIO_CAP
        val shaped = if (ratioMeaningful(scope, residentsBasis, topRatio, refName)) lined.map { withComparison(it, refName, period) }
        else lined.map { f -> if (f.level == null && f.ratio == null) f else PageFigure(f.key, f.category, f.name, f.noun, f.count, f.ratePer100k, null, f.included, f.line) }

        // One rule: a row's level comes from its own ratio when it has a comparison (else the classifier's level); the headline is the highest
        // level among the rows counted in the level, never lower. A page with no level on any row has no headline level at all.
        val rowLevels = shaped.filter { it.included }.mapNotNull { it.level }
        val leveled = rowLevels.isNotEmpty()
        val rowMax = rowLevels.maxByOrNull { rank(it) } ?: c.label
        // The headline word is the absolute level (the classifier's: country factor included); only a country page, whose one row IS that
        // level, takes its row. A district whose rows read higher than its absolute level is high only relative to its own area: its
        // sheet title is a neutral comparison ("Higher than the US average"), never a red "High crime".
        val headline = if (useCountry || !leveled) rowMax else c.label
        // A table that publishes one part of crime (thefts only, violent crimes only, one total) carries no overall level: its title is always the comparison of that part.
        val relative = leveled && !useCountry && (only != null || rank(rowMax) > rank(c.label))
        // The title is the highest row's own comparison ("Twice the US average"), true by construction; a circle's rows have none, so it reads "Higher than most of <city>".
        val topRow = shaped.filter { it.included && it.level != null }.maxWithOrNull(compareBy<PageFigure>({ rank(it.level) }, { it.ratio ?: 0.0 }))
        val relativeTitle = if (relative) topRow?.comparison ?: (if (a.cityName.startsWith("the ")) "Higher than ${a.cityName}" else "Higher than most of ${a.cityName.ifBlank { area }}") else null
        val elevated = shaped.filter { it.included && it.level == CrimeLabel.HIGH }
        val totalsOnly = useClass && shaped.isNotEmpty() && shaped.all { it.category == SafetyCategory.ALL_OFFENSES }
        val kinds = if (only != null) listOf(only, sourcePeriod).filter { it.isNotBlank() }.joinToString(", ") else if (totalsOnly) "all crime" else if (leveled) kindsFor(if (relative) rowMax else headline, shaped, if (useClass) c else null) else neutralKinds(shaped, period)
        // Old figures name their year in the row, not only on the page ("Pune · mostly violent crime, 2022").
        val shownKinds = if (only == null && table?.dated == true) listOfNotNull(kinds, sourcePeriod.takeIf { it.isNotBlank() }).joinToString(", ") else kinds
        val whole2 = scope != FigureScope.POINT && scope != FigureScope.NEIGHBOURHOOD
        val tier = when (scope) {
            FigureScope.POINT -> SafetyTier.POINT
            FigureScope.NEIGHBOURHOOD -> SafetyTier.NEIGHBOURHOOD
            FigureScope.COUNTRY -> SafetyTier.COUNTRY
            FigureScope.CITY, FigureScope.BOROUGH, FigureScope.PROVINCE, FigureScope.POLICE -> SafetyTier.CITY
            FigureScope.REGION -> if (useClass) SafetyTier.CITY else SafetyTier.NEIGHBOURHOOD
            FigureScope.COMMUNE, FigureScope.MUNICIPALITY -> SafetyTier.NEIGHBOURHOOD
        }
        return SafetyPageModel(
            level = headline, area = area, tier = tier, scope = scope,
            heading = if (whole2) "$scopeWord: $area" else if (scope == FigureScope.POINT) "Around this spot" else null,
            subheading = if (scope == FigureScope.POINT) area.takeIf { it.isNotBlank() } else null,
            figures = shaped, elevated = elevated, kinds = shownKinds, periodText = period, leveled = leveled, relativeTitle = relativeTitle, relativeRatio = if (relativeTitle != null) topRow?.takeIf { it.comparison != null }?.ratio else null,
            sourceName = SourceNames.display(sourceName), sourcePeriod = sourcePeriod,
            caption = if (whole2) "These figures cover the whole $scopePhrase of $area, not this spot. " + (if (only != null && !totalsOnly) "The source publishes $only at this level, so there is no overall level." else if (totalsOnly) "They are the crimes the police recorded, all kinds together; the source does not split them by kind." else "A crime that is not listed is not published for $area.") else null,
            basis = basisFor(scope, area, c, countryRow, refName.takeIf { shaped.any { f -> f.comparison != null } }) ?: FEW_RESIDENTS_NOTE.takeIf { capped },
            totalsOnly = totalsOnly, scopeWord = scopeWord, only = only,
            footnote = if (shaped.any { it.comparison != null }) listOf(area, sourcePeriod).filter { it.isNotBlank() }.joinToString(" · ") else null,
        )
    }

    /** Below this many residents a whole-district ratio (city, borough, municipality, region) is not read as a level: fitted on the 12-city sweep, where Tokyo Chiyoda (about 69,000) and Seoul Jung-gu (about 117,000) are office districts whose per-resident ratio read 4 to 11 times a national figure, and the smallest district that reads sensibly (Setagaya, about 930,000) sits far above. */
    const val MIN_RATIO_RESIDENTS = 150_000L

    /** The resident count the figures imply (count over rate per 100,000) from the row with the most reports; null when no row has both. */
    fun impliedResidents(figures: List<PageFigure>): Long? {
        val f = figures.filter { (it.count ?: 0) > 0 && (it.ratePer100k ?: 0.0) > 0.0 }.maxByOrNull { it.count!! } ?: return null
        return Math.round(f.count!! * 100_000.0 / f.ratePer100k!!)
    }

    /** A multiplier of a nationwide average from this ratio up is the claim the residents basis must carry. */
    const val MULTIPLIER_RATIO = 2.5

    /** A unit inside a city (neighborhood, suburb, barrio, block) at this ratio or more is a daytime-population artifact (offices and visitors over few residents), never a multiplier: counts only. */
    const val UNIT_RATIO_CAP = 10.0

    /** The page's one sentence for a unit whose multiplier was dropped under [UNIT_RATIO_CAP]. */
    const val FEW_RESIDENTS_NOTE = "Few people live here compared with the people who work or visit, so reports are counted without a comparison."

    /**
     * False for a whole-area scope (not a neighborhood or circle) whose implied residents are under [MIN_RATIO_RESIDENTS] while its top ratio is
     * [MULTIPLIER_RATIO] or more against a nationwide average (the reference's name says "national" or "average"): an office district's reports over
     * its few residents, never a multiplier. A reference that is the unit's own region (a territory's rate) and unknown residents keep the ratio.
     * Neighborhoods carry their own denominator rule.
     */
    fun ratioMeaningful(scope: FigureScope, residents: Long?, topRatio: Double?, refName: String): Boolean {
        if (scope == FigureScope.NEIGHBOURHOOD && topRatio != null && topRatio >= UNIT_RATIO_CAP) return false
        val whole = scope == FigureScope.CITY || scope == FigureScope.BOROUGH || scope == FigureScope.MUNICIPALITY || scope == FigureScope.REGION || scope == FigureScope.COMMUNE ||
            scope == FigureScope.PROVINCE || scope == FigureScope.POLICE
        if (!whole || residents == null || topRatio == null) return true
        val nationwide = refName.contains("national", ignoreCase = true) || refName.contains("average", ignoreCase = true)
        return !(residents < MIN_RATIO_RESIDENTS && topRatio >= MULTIPLIER_RATIO && nationwide)
    }

    /** A rate as it is: one decimal under 10, whole numbers under 1,000, a thousands separator above; never capped ("over 50" hid the real figure). */
    fun rateText(r: Double): String = when {
        r < 10.0 -> SafetyScorer.ratioText(r)
        else -> String.format(java.util.Locale.US, "%,d", Math.round(r))
    }

    /**
     * The plain comparison for a ratio to its reference ([ref] reads "the US average"): under 0.15 far below, a quarter, a third, half,
     * below, about (0.85 to 1.2), above, twice (1.7 to 2.5), then "N times" with N rounded to a whole number.
     */
    fun comparisonText(ratio: Double, ref: String): String = when {
        ratio < 0.15 -> "Far below $ref"
        ratio < 0.29 -> "A quarter of $ref"
        ratio < 0.42 -> "A third of $ref"
        ratio < 0.6 -> "Half $ref"
        ratio < 0.85 -> "Below $ref"
        ratio < 1.2 -> "About $ref"
        ratio < 1.7 -> "Above $ref"
        ratio < 2.5 -> "Twice $ref"
        else -> "${Math.round(ratio)} times $ref"
    }

    /** The one set of band edges: under 0.85 of the reference is Low, 0.85 up to 1.7 Moderate, 1.7 and above High. A row with a comparison shows this level. */
    fun levelForRatio(ratio: Double): CrimeLabel = when {
        ratio < 0.85 -> CrimeLabel.LOW
        ratio < 1.7 -> CrimeLabel.MODERATE
        else -> CrimeLabel.HIGH
    }

    /** True when the level word and the comparison pull apart (a High on a figure below its reference, a Low on one at twice it or more). */
    fun contradicts(level: CrimeLabel?, ratio: Double?): Boolean =
        ratio != null && ((level == CrimeLabel.HIGH && ratio < 0.85) || (level == CrimeLabel.LOW && ratio >= 1.7))

    /** The comparison and the opened-row numbers for a figure that has a ratio and a reference name; the figure unchanged otherwise. */
    private fun withComparison(f: PageFigure, ref: String, period: String): PageFigure {
        val r = f.ratio ?: return f
        if (ref.isBlank()) return f
        // A ratio built on fewer events than the category's own notice minimum is not a level (a tiny count in a district with few residents).
        val n = f.count
        if (n != null && n < (f.category?.minCount ?: TINY_COUNT)) return PageFigure(f.key, f.category, f.name, f.noun, f.count, f.ratePer100k, null, f.included, f.line)
        val parts = ArrayList<String>()
        f.ratePer100k?.let { parts += "${rateText(it)} per 100,000" + (if (period.isNotBlank()) " $period" else "") }
        f.count?.let { parts += (if (it == 1) "1 report" else "${String.format(java.util.Locale.US, "%,d", it)} reports") + (if (f.ratePer100k == null && period.isNotBlank()) " $period" else "") }
        f.refValue?.let { parts += "${ref.removePrefix("the ").replaceFirstChar { c -> c.uppercase() }} ${rateText(it)}" }
        return PageFigure(f.key, f.category, f.name, f.noun, f.count, f.ratePer100k, levelForRatio(r), f.included, f.line, f.ratio, f.refValue, comparisonText(r, ref), parts.joinToString(" · "))
    }

    /** A whole-area figure with a rate reads "0.7 per 100,000 people in 2022" (with the count when the source has it). */
    private fun withRateLine(f: PageFigure, period: String): PageFigure {
        val r = f.ratePer100k ?: return f
        val line = "${rateText(r)} per 100,000 people" + (if (period.isNotBlank()) " $period" else "") +
            (f.count?.let { " · ${if (it == 1) "1 report" else String.format(java.util.Locale.US, "%,d", it) + " reports"}" } ?: "")
        return PageFigure(f.key, f.category, f.name, f.noun, f.count, f.ratePer100k, f.level, f.included, line, f.ratio, f.refValue)
    }

    /** The country's bundled figures: the homicide rate (the level's own basis) first, the offence rates the table has after it, never compared across countries. */
    private fun countryFigures(row: WorldCountry?, c: CrimeClassification): List<PageFigure> {
        val out = ArrayList<PageFigure>()
        val h = row?.homicidePer100k ?: SafetyClassifier.homicide[row?.iso2 ?: c.areaName]
        if (h != null) out += PageFigure("homicide", null, "Homicide", "homicides", null, h, c.label, true, ratio = h / SafetyClassifier.worldHomicide(), refValue = SafetyClassifier.worldHomicide())
        if (row != null) for ((cat, rate) in row.ratesPer100k) {
            if (cat == SafetyCategory.VIOLENCE && row.violenceIsHomicide) continue
            out += PageFigure(cat.key, cat, cat.headline, cat.noun, row.counts[cat], rate, null, false)
        }
        return out
    }

    /** A point or area source's own counts; a category's level comes from its notice (Higher than usual is moderate, High or above is high), none without one. */
    internal fun assessFigures(a: SafetyAssessment): List<PageFigure> {
        val cats = SafetyCategory.entries.filter { a.counts[it] != null || a.ratesPer100k[it] != null }
        return cats.map { cat ->
            val lvl = when (a.notices.firstOrNull { it.category == cat }?.level) {
                SafetyLevel.HIGHER -> CrimeLabel.MODERATE
                SafetyLevel.HIGH, SafetyLevel.VERY_HIGH -> CrimeLabel.HIGH
                else -> null
            }
            val general = a.generalTheft && cat == SafetyCategory.THEFT_PERSON
            PageFigure(cat.key, cat, if (general) "Theft" else cat.headline, if (general) "theft" else kindNoun(cat), a.counts[cat], a.ratesPer100k[cat], lvl, !excluded(cat), ratio = a.notices.firstOrNull { it.category == cat }?.ratio)
        }.sortedWith(compareByDescending<PageFigure> { rank(it.level) }.thenByDescending { it.count ?: 0 })
    }

    private fun kindNoun(c: SafetyCategory): String = c.noun

    /**
     * The row's second-line kinds. A low area says "few reports of any kind" only when the page lists few; a raised area names its main
     * kinds. Null when there is nothing honest to name.
     */
    private fun kindsFor(level: CrimeLabel, figures: List<PageFigure>, c: CrimeClassification?): String? {
        if (level == CrimeLabel.LOW) {
            val quiet = figures.filter { it.included && ((it.count ?: 0) > 0 || (it.ratePer100k ?: 0.0) > 0.0) }
                .all { it.level == CrimeLabel.LOW || (it.level == null && (it.count ?: 0) < FEW_REPORTS) }
            return if (quiet) "few reports of any kind" else null
        }
        // "Mostly ..." names only counted rows rated at the headline level: a row the page rates lower is never named.
        val atLevel = figures.filter { it.included && it.level == level }
        val keys = atLevel.map { it.key }.toSet()
        val fromClass = c?.mainKinds?.filter { it.included && it.key in keys }?.take(2)?.map { nounForKey(it.key, it.plural) }.orEmpty()
        val nouns = fromClass.ifEmpty {
            atLevel.sortedByDescending { it.count?.toDouble() ?: it.ratePer100k ?: 0.0 }
                .filter { (it.count ?: 0) > 0 || (it.ratePer100k ?: 0.0) > 0.0 }.take(2).map { it.noun }
        }
        return if (nouns.isEmpty()) null else "mostly " + nouns.joinToString(" and ")
    }

    /** A page with no level on any row: one counted kind reads "violent crime 3,546 reports in 2025", several read "mostly a and b". */
    private fun neutralKinds(figures: List<PageFigure>, period: String): String? {
        val counted = figures.filter { it.included && (it.count ?: 0) > 0 }.sortedByDescending { it.count }
        if (counted.isEmpty()) return null
        val f = counted.first()
        if (counted.all { (it.count ?: 0) < TINY_COUNT }) return "few reports of any kind"
        if (counted.size == 1) return "${f.name.lowercase()} ${String.format(java.util.Locale.US, "%,d", f.count)} reports" + (if (period.isNotBlank()) " $period" else "")
        return "mostly " + counted.take(2).joinToString(" and ") { it.noun }
    }

    /** Plain-language explanation of how ratings compare to the reference average (shown in the About dialog). */
    private fun basisFor(scope: FigureScope, area: String, c: CrimeClassification, row: WorldCountry?, refName: String?): String? {
        if (scope == FigureScope.COUNTRY) {
            val h = row?.homicidePer100k ?: return null
            val median = SafetyClassifier.worldHomicide()
            val lvl = levelForRatio(h / median)
            val word = when (lvl) {
                CrimeLabel.LOW -> "below"
                CrimeLabel.MODERATE -> "near"
                else -> "well above"
            }
            return "The homicide rate in $area (${SafetyScorer.ratioText(h)} per 100,000) is $word the global median of ${SafetyScorer.ratioText(median)}."
        }
        if (refName != null) {
            return "Ratings compare reported rates per resident against $refName. Low is below average, Moderate is around or slightly above average, and High is well above average."
        }
        return null
    }
}
