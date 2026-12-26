package app.vela.core.safety

import app.vela.core.model.LatLng
import java.time.LocalDate
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** OSM objects within the radius: the exposure proxy (what the people and activity around the place would produce). */
class Exposure(val buildings: Int, val pois: Int, val stops: Int) {
    val units: Double get() = buildings * SafetyModel.W_BUILDING + pois * SafetyModel.W_POI + stops * SafetyModel.W_STOP
}

/**
 * The expected-count model, fitted on 12 months of Greater London reports against OSM counts at 110 sampled 250 m
 * cells: expected within 300 m = scale x [c] x (units / [U0]) ^ [alpha].
 * [scale] is the city's per-resident rate over London's. Without an exposure reading units = [U0], i.e. the typical
 * inhabited circle, which is what "the city's typical" means.
 */
object SafetyModel {
    const val W_BUILDING = 1.0
    const val W_POI = 3.0
    const val W_STOP = 40.0
    const val U0 = 500.0
    const val SMOOTH = 3.0
    const val MIN_FACTOR = 0.2
    const val MAX_FACTOR = 12.0

    /** London 12-month expected count in a typical circle, and the elasticity of the count to exposure, by category. */
    val C: Map<SafetyCategory, Double> = mapOf(
        SafetyCategory.THEFT_PERSON to 11.1, SafetyCategory.VEHICLE to 16.9, SafetyCategory.ROBBERY to 5.6,
        SafetyCategory.VIOLENCE to 52.0, SafetyCategory.BIKE_THEFT to 2.8, SafetyCategory.WEAPONS to 1.6,
    )
    val ALPHA: Map<SafetyCategory, Double> = mapOf(
        SafetyCategory.THEFT_PERSON to 0.85, SafetyCategory.VEHICLE to 0.62, SafetyCategory.ROBBERY to 0.77,
        SafetyCategory.VIOLENCE to 0.72, SafetyCategory.BIKE_THEFT to 0.64, SafetyCategory.WEAPONS to 0.37,
    )

    /** London (Met + City) 12-month totals and residents, the reference for [CityBaseline.scale]. */
    const val LONDON_RESIDENTS = 8_800_000
    val LONDON_TOTALS: Map<SafetyCategory, Int> = mapOf(
        SafetyCategory.THEFT_PERSON to 72_390, SafetyCategory.VEHICLE to 82_786, SafetyCategory.ROBBERY to 30_803,
        SafetyCategory.VIOLENCE to 285_854, SafetyCategory.BIKE_THEFT to 14_556, SafetyCategory.WEAPONS to 7_084,
    )

    /**
     * Area sources count offences per resident, which inflates a district people visit but few live in. The activity
     * around the place (shops, services, stops, per building) is compared with the typical circle ([AREA_K0], 89
     * sampled London circles) and the expected count grows by that ratio to the category's elasticity. It never
     * lowers the expectation below [AREA_MIN] (a quiet suburb is not flagged more for being quiet), and an area with
     * too few mapped buildings ([AREA_MIN_BUILDINGS]) is left unadjusted.
     */
    const val AREA_K0 = 1.04
    const val AREA_MIN = 0.85
    const val AREA_MAX = 5.0
    const val AREA_MIN_BUILDINGS = 30
    const val AREA_RADIUS_M = 600

    fun areaUsable(e: Exposure?): Boolean = e != null && e.buildings >= AREA_MIN_BUILDINGS

    fun areaFactor(category: SafetyCategory, e: Exposure?): Double {
        if (e == null || !areaUsable(e)) return 1.0
        // A table with one total for all crimes has no fitted elasticity: it is left unadjusted (asking for one failed the whole answer in every built-up place).
        val alpha = ALPHA[category] ?: return 1.0
        val activity = (e.pois * W_POI + e.stops * W_STOP) / e.buildings
        return ((1.0 + activity) / (1.0 + AREA_K0)).coerceIn(AREA_MIN, AREA_MAX).pow(alpha)
    }

    /** The fit is for a 300 m circle; another radius scales the expected count with the circle's area. */
    fun expected(category: SafetyCategory, scale: Double, units: Double?, monthsCovered: Int, radiusM: Int = SAFETY_RADIUS_M): Double {
        val area = (radiusM.toDouble() / SAFETY_RADIUS_M).pow(2)
        // The exposure count covers the whole circle, so it grows with the area too: the fit takes it per 300 m circle.
        val f = ((units?.div(area) ?: U0) / U0).coerceIn(MIN_FACTOR, MAX_FACTOR)
        return scale * (C.getValue(category) * f.pow(ALPHA.getValue(category))) * area * monthsCovered / 12.0
    }
}

/** The per-city rate relative to London's, per category (1.0 when unknown), computed once per city from [SafetyModel.LONDON_TOTALS]. */
class CityBaseline(val cityName: String, val scale: Map<SafetyCategory, Double>) {
    fun scaleFor(c: SafetyCategory): Double = scale[c] ?: 1.0

    companion object {
        /** From a city's 12-month totals and residents. A category without a total keeps 1.0. */
        fun fromTotals(cityName: String, totals: Map<SafetyCategory, Int>, residents: Int): CityBaseline {
            val scale = HashMap<SafetyCategory, Double>()
            for ((c, t) in totals) {
                val london = SafetyModel.LONDON_TOTALS[c] ?: continue
                if (residents <= 0 || t <= 0) continue
                scale[c] = ((t.toDouble() / residents) / (london.toDouble() / SafetyModel.LONDON_RESIDENTS)).coerceIn(0.05, 20.0)
            }
            return CityBaseline(cityName, scale)
        }
    }
}

/** Pure scoring: counts within the radius, levels, busiest hours, trend and the notice texts. No I/O. */
object SafetyScorer {
    /** True when at least one record lies inside the circle and the window: none at all means outside the source's area or a stale feed, never a quiet place. */
    fun hasLocalData(data: PointData, req: SafetyRequest): Boolean {
        val from = data.currentFromDay ?: req.window.currentStart.toEpochDay()
        val to = req.window.end.toEpochDay()
        return data.records.any { it.epochDay in from..to && distanceM(req.center.lat, req.center.lng, it.lat, it.lng) <= req.radiusM }
    }

    fun distanceM(aLat: Double, aLng: Double, bLat: Double, bLng: Double): Double {
        val dy = (bLat - aLat) * 110_574.0
        val dx = (bLng - aLng) * 111_320.0 * cos(Math.toRadians((aLat + bLat) / 2))
        return sqrt(dx * dx + dy * dy)
    }

    /** "3.6", "14", "over 50": a ratio above 50 is shown capped, because the sampled rate it divides by is a rough one. */
    fun ratioText(r: Double): String = if (r >= 50) "over 50" else if (r >= 10) r.roundToInt().toString() else {
        val t = (r * 10).roundToInt() / 10.0
        if (t == t.toLong().toDouble()) t.toLong().toString() else t.toString()
    }

    /** [monthsCovered] below 12 scales the category's minimum count down with the shorter period. */
    fun levelFor(count: Int, expected: Double, category: SafetyCategory, monthsCovered: Int = 12): Pair<SafetyLevel, Double> {
        val ratio = (count + SafetyModel.SMOOTH) / (expected + SafetyModel.SMOOTH)
        val minCount = kotlin.math.ceil(category.minCount * monthsCovered.coerceIn(1, 12) / 12.0).toInt()
        val level = if (count < minCount) SafetyLevel.NONE else SafetyLevel.forRatio(ratio)
        return level to ratio
    }

    fun scorePoints(
        data: PointData,
        req: SafetyRequest,
        baseline: CityBaseline,
        exposure: Exposure?,
        attribution: String,
        nowMs: Long,
    ): SafetyAssessment {
        val curFrom = data.currentFromDay ?: req.window.currentStart.toEpochDay()
        val endDay = req.window.end.toEpochDay()
        val cur = HashMap<SafetyCategory, Int>()
        val prior = HashMap<SafetyCategory, Int>()
        val weapon = HashMap<SafetyCategory, Int>()
        val nearHours = ArrayList<Pair<SafetyCategory, Int>>()
        for (r in data.records) {
            if (distanceM(req.center.lat, req.center.lng, r.lat, r.lng) > req.radiusM) continue
            when {
                r.epochDay in curFrom..endDay -> {
                    cur.merge(r.category, 1, Int::plus)
                    if (r.weapon) weapon.merge(r.category, 1, Int::plus)
                    r.hour?.let { nearHours += r.category to it }
                }
                r.epochDay < curFrom -> prior.merge(r.category, 1, Int::plus)
            }
        }
        val notices = ArrayList<SafetyNotice>()
        for (c in SafetyCategory.entries) {
            if (c !in data.tracked) continue
            val n = cur[c] ?: 0
            val expected = SafetyModel.expected(c, baseline.scaleFor(c), exposure?.units, data.monthsCovered, req.radiusM)
            val (level, ratio) = levelFor(n, expected, c, data.monthsCovered)
            if (level == SafetyLevel.NONE) continue
            val p = prior[c] ?: 0
            val trend = if (data.priorYearCovered && !data.truncated && p >= 10) ((n - p) * 100.0 / p).roundToInt() else null
            val span = data.span ?: if (data.monthsCovered >= 12) "in the last 12 months" else "in the last ${data.monthsCovered} months with data"
            notices += notice(c, level, n, expected, ratio, weapon[c] ?: 0, trend, "within ${req.radiusM} m", baseline.cityName, span, atLeast = data.truncated)
        }
        notices.sortWith(compareByDescending<SafetyNotice> { it.level }.thenByDescending { it.ratio })
        val flagged = notices.map { it.category }.toSet()
        val hours = nearHours.filter { flagged.isEmpty() || it.first in flagged }.map { it.second }
        return SafetyAssessment(
            center = req.center, sourceId = data.sourceId, attribution = attribution, periodLabel = data.periodLabel,
            unitPhrase = "within ${req.radiusM} m", cityName = baseline.cityName, notices = notices,
            counts = SafetyCategory.entries.filter { it in data.tracked }.associateWith { cur[it] ?: 0 }, busiest = busiestHours(hours),
            exposureAdjusted = exposure != null, truncated = data.truncated, computedAtMs = nowMs, tier = SafetyTier.POINT,
        )
    }

    /** Neighborhood data: the ratio is the area's rate per resident over the reference rate. */
    fun scoreArea(data: AreaData, center: LatLng, attribution: String, nowMs: Long, exposure: Exposure? = null): SafetyAssessment {
        val residents = data.residents ?: 0
        val notices = ArrayList<SafetyNotice>()
        for (c in SafetyCategory.entries) {
            if (c !in data.tracked) continue
            val n = data.counts[c] ?: 0
            val ref = data.referencePer1000[c] ?: continue
            if (residents <= 0) continue
            val expected = ref * residents / 1000.0 * SafetyModel.areaFactor(c, exposure)
            val (level, ratio) = levelFor(n, expected, c)
            if (level == SafetyLevel.NONE) continue
            val made = notice(c, level, n, expected, ratio, 0, null, data.unit.phrase, data.referenceName, "in ${data.period}", data.areaName)
            notices += if (data.generalTheft && c == SafetyCategory.THEFT_PERSON) generalTheftWords(made) else made
        }
        notices.sortWith(compareByDescending<SafetyNotice> { it.level }.thenByDescending { it.ratio })
        return SafetyAssessment(
            center = center, sourceId = data.sourceId, attribution = attribution, periodLabel = data.period,
            unitPhrase = data.unit.phrase, cityName = data.referenceName, notices = notices,
            counts = SafetyCategory.entries.filter { it in data.tracked }.associateWith { data.counts[it] ?: 0 }, busiest = null,
            exposureAdjusted = SafetyModel.areaUsable(exposure), truncated = false, computedAtMs = nowMs, tier = SafetyTier.NEIGHBOURHOOD, areaName = data.areaName, generalTheft = data.generalTheft,
            tierLabel = data.levelLabel ?: SafetyTier.NEIGHBOURHOOD.label,
            classification = if (data.compare) areaClassification(data, center, attribution) else null, areaSource = if (data.compare) data else null,
        )
    }

    /**
     * The common-scale reading of an area table row: its rates against the table's reference row (the country, or the state the table covers) through the same
     * classifier as a bundled city row, so every counted kind gets a level and a comparison in words ("Half the national average"), never a bare count.
     * [iso] is the country when the caller knows it (else the outlines are asked).
     */
    internal fun areaClassification(d: AreaData, center: LatLng, sourceName: String = "", iso: String? = null): CrimeClassification? {
        val residents = d.residents?.takeIf { it > 0 } ?: return null
        if (d.referencePer1000.isEmpty()) return null
        val country = iso ?: SafetyWorld.countryIsoAt(center) ?: return null
        val counts = d.counts.filterKeys { it in d.tracked }
        val rates = counts.mapValues { it.value * 100_000.0 / residents }
        val peer = CityPeer(country, d.referenceName, d.referencePer1000.mapValues { it.value * 100.0 })
        val row = WorldCity(d.areaName, country, center.lat, center.lng, 0.0, null, rates, counts, residents.toLong(), sourceName = sourceName, generalTheft = d.generalTheft)
        val c = SafetyClassifier.city(row, peer) ?: return null
        val ref = d.referenceName.removeSuffix(" rate").let { if (it == d.referenceName) it else "$it average" }
        return CrimeClassification(
            c.areaName, c.cityName, c.tier, d.period, c.label, c.categories, c.mainKinds, c.kindsLine, c.standout, c.denominator, c.index,
            c.ratioToNational, c.ratioToWorld, c.sourceName, if (ref.startsWith("the ")) ref else "the $ref",
        )
    }

    /** A person-theft notice whose count is general theft says "Theft" and "thefts" (never pickpocketing). */
    internal fun generalTheftWords(n: SafetyNotice): SafetyNotice {
        val c = SafetyCategory.THEFT_PERSON
        fun w(t: String) = t.replace(c.headline, "Theft").replace(c.counted, "thefts")
        return SafetyNotice(n.category, n.level, n.count, n.expected, n.ratio, n.weaponCount, n.trendPct, n.unitPhrase, w(n.headline), w(n.text))
    }

    /**
     * City/country tiers: each published rate is compared with its peer rate ([peerPer100k]: the national rate for a
     * city, the world median for a country) using the same level thresholds as the local tiers. The wording always
     * names [areaName], never "here": a national figure says nothing about one street.
     */
    fun scoreRates(
        center: LatLng, sourceId: String, attribution: String, tier: SafetyTier, areaName: String, year: Int?,
        ratesPer100k: Map<SafetyCategory, Double>, counts: Map<SafetyCategory, Int>, peerPer100k: Map<SafetyCategory, Double>,
        peerName: String, nowMs: Long, tierLabel: String = tier.label,
    ): SafetyAssessment {
        val notices = ArrayList<SafetyNotice>()
        for ((cat, rate) in ratesPer100k) {
            val peer = peerPer100k[cat] ?: continue
            if (peer <= 0.0 || rate <= 0.0) continue
            val ratio = rate / peer
            val level = SafetyLevel.forRatio(ratio)
            if (level == SafetyLevel.NONE) continue
            val headline = "${cat.headline} is ${level.adjective} in $areaName"
            val text = "$headline: ${ratioText(rate)} per 100,000 people in $areaName, ${ratioText(ratio)}x $peerName."
            notices += SafetyNotice(cat, level, counts[cat] ?: 0, peer, ratio, 0, null, "in $areaName", headline, text)
        }
        notices.sortWith(compareByDescending<SafetyNotice> { it.level }.thenByDescending { it.ratio })
        return SafetyAssessment(
            center = center, sourceId = sourceId, attribution = attribution,
            periodLabel = year?.toString() ?: "", unitPhrase = "in $areaName", cityName = areaName, notices = notices,
            counts = counts, busiest = null, exposureAdjusted = false, truncated = false, computedAtMs = nowMs,
            tier = tier, areaName = areaName, dataYear = year, ratesPer100k = ratesPer100k, tierLabel = tierLabel,
        )
    }

    private fun notice(
        c: SafetyCategory, level: SafetyLevel, n: Int, expected: Double, ratio: Double, weapons: Int, trend: Int?,
        unit: String, baseName: String, span: String, areaName: String? = null, atLeast: Boolean = false,
    ): SafetyNotice {
        val where = if (areaName != null) "$unit of $areaName" else unit
        val sb = StringBuilder()
        sb.append(c.headline).append(" is ").append(level.adjective).append(" here")
        val headline = sb.toString()
        sb.append(": ").append(if (atLeast) "at least " else "").append(n).append(' ').append(c.counted).append(" reported ").append(where).append(' ').append(span)
        // Area sources name their reference as a rate ("the French national rate"), points as a place ("London").
        sb.append(", ").append(ratioText(ratio)).append(if (areaName != null) "x " else "x the typical level for ").append(baseName).append('.')
        if (weapons > 0) sb.append(' ').append(weapons).append(" of them involved a weapon.")
        if (trend != null) {
            sb.append(' ').append(
                when {
                    abs(trend) < 10 -> "About the same as the year before."
                    trend > 0 -> "Up $trend% on the year before."
                    else -> "Down ${-trend}% on the year before."
                },
            )
        }
        return SafetyNotice(c, level, n, expected, ratio, weapons, trend, where, headline, sb.toString())
    }

    /** The 3-hour stretch holding the most reports, or null when too few reports carry an hour or they are spread evenly. */
    fun busiestHours(hours: List<Int>): BusiestHours? {
        if (hours.size < 30) return null
        val byHour = IntArray(24)
        for (h in hours) if (h in 0..23) byHour[h]++
        var best = 0
        var bestSum = -1
        for (s in 0 until 24) {
            val sum = byHour[s] + byHour[(s + 1) % 24] + byHour[(s + 2) % 24]
            if (sum > bestSum) { bestSum = sum; best = s }
        }
        val share = bestSum.toDouble() / hours.size
        return if (share >= 0.25) BusiestHours(best, share) else null
    }

    /** The month label of a window end: "Sep 2026". */
    fun monthLabel(d: LocalDate): String =
        d.month.getDisplayName(java.time.format.TextStyle.SHORT, java.util.Locale.ENGLISH) + " " + d.year
}
