package app.vela.core.inspect

import kotlinx.serialization.Serializable

/** The four outcomes the place sheet colors (green, amber, red, red); the source's own words travel beside it. */
enum class InspectionStatus { PASS, CONDITIONAL, FAIL, CLOSED }

/**
 * One past inspection: [date] is yyyy-MM-dd ("" when the source publishes none), [result] the source's own words, [violations] null when the source
 * does not count them. [status] is null (neutral: no green, amber or red) when the authority publishes no grade or outcome, only facts such as a count.
 */
@Serializable
data class InspectionEntry(val date: String, val result: String, val status: InspectionStatus?, val violations: Int? = null)

/**
 * What a place sheet shows for one food premises. [headline] is the result in the source's own scale ("Grade A",
 * "Food hygiene rating 5", "Conditional pass"); [grade] the bare grade or score when the source has one;
 * [history] newest first and may be a single entry (the UK scheme publishes only the latest rating).
 */
@Serializable
data class InspectionRecord(
    val authority: String,
    /** Null = neutral (the authority published a count or a rating but no grade or outcome); the sheet draws the plain gray pair. */
    val status: InspectionStatus?,
    val statusText: String,
    val headline: String,
    val grade: String?,
    /** yyyy-MM-dd, or "" when the source publishes no date (Brisbane Eat Safe stars). */
    val lastDate: String,
    val history: List<InspectionEntry>,
    val sourceUrl: String?,
    /** The site that carried the record when it is not the authority's own; null for an official feed. The authority stays [authority]. */
    val via: String? = null,
    /** RESULT (an inspection outcome), COUNT (the authority's counts only, neutral), CLOSED_BY_ORDER (a published closure or disposition list), PENALTY (a published penalty notice register, neutral) or CERTIFIED (a list of premises that earned a rating). */
    val kind: String = "RESULT",
    /** Phone-check aid (logcat only, never shown): the source that answered, the business name it listed and the name similarity of the match. */
    val sourceId: String? = null,
    val matchedName: String? = null,
    val matchScore: Double? = null,
)

/** An official inspection feed. A transport failure throws [InspectionFetchException] (not cached); a clean "no such premises" is null. */
interface FoodInspectionSource {
    val id: String
    fun covers(lat: Double, lng: Double, country: String?): Boolean
    /** A host that takes several requests a place or blocks a busy visitor: it is asked last, and a refusal silences it for a day. */
    val openedOnly: Boolean get() = false
    /**
     * A host that sleeps between visitors and then needs many seconds for its first answer: the source after it is asked beside it and shown until it answers. Its [preload] is a few
     * hundred bytes that wake it, sent again when the map rests there later.
     */
    val slowStart: Boolean get() = false
    /** Reads what the source ships inside the app (no request), so that the first lookup does not wait for it. */
    fun warm() {}
    /** Downloads a list that comes as one file for its whole area, so that the lookups after it send nothing more. */
    suspend fun preload() {}
    suspend fun lookup(name: String, address: String?, lat: Double, lng: Double): InspectionRecord?
}

class InspectionFetchException(message: String) : Exception(message)

/** A premises as one feed lists it, before matching. [lat]/[lng] are NaN when the feed has no coordinates. */
class Premises(val name: String, val address: String?, val lat: Double, val lng: Double, val key: String)
