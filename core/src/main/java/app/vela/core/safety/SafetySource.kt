package app.vela.core.safety

import app.vela.core.model.LatLng
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import java.net.URLEncoder
import java.time.LocalDate

/** Thrown by [SafetySource.load] for a point outside the area the source covers: a miss of that cell, not a failure of the source. */
class OutsideCoverage : Exception()

/** One feed of offences. Nothing here is specific to a city: [SafetyProfiles] maps places to sources. */
interface SafetySource {
    /** Short id used in the cache key and the assessment ("uk-police"). */
    val id: String

    /** Attribution line the safety page must show. */
    val attribution: String

    /** The data for the circle around the request's center, or null when the source failed or had nothing parseable. */
    suspend fun load(req: SafetyRequest): SafetyData?

    /** City-wide 12-month totals per category (one aggregate request per dataset) for the baseline; null when unsupported or failed. */
    suspend fun cityTotals(window: SafetyWindow): Map<SafetyCategory, Int>? = null

    /** Cache key shared by every cell that has the same [localBaseline]; null = compute it for each cell. */
    fun baselineKey(center: LatLng): String? = null

    /** For a profile with [SafetyProfile.placeBaseline]: the place's own baseline (rates relative to London's), or null when it cannot be had: then there is no answer, never London's rates. */
    suspend fun localBaseline(center: LatLng, window: SafetyWindow, exposure: ExposureSource?): CityBaseline? = null
}

internal val SAFETY_JSON = Json { ignoreUnknownKeys = true; isLenient = true }

internal fun enc(s: String): String = URLEncoder.encode(s, "UTF-8")

internal fun JsonElement?.str(): String? = (this as? JsonPrimitive)?.contentOrNull
internal fun JsonElement?.dbl(): Double? = (this as? JsonPrimitive)?.let { it.doubleOrNull ?: it.contentOrNull?.toDoubleOrNull() }
internal fun JsonObject.s(k: String): String? = this[k].str()

/** Parses the leading yyyy-MM-dd of an ISO-ish timestamp to an epoch day, or null. */
internal fun isoDay(text: String?): Long? {
    if (text == null || text.length < 10) return null
    return try { LocalDate.parse(text.substring(0, 10)).toEpochDay() } catch (e: Exception) { null }
}

/** The hour of an ISO timestamp ("2026-09-07T17:15:00.000"), null when absent or exactly midnight (a date-only placeholder). */
internal fun isoHour(text: String?): Int? {
    if (text == null || text.length < 16 || text[10] != 'T') return null
    val h = text.substring(11, 13).toIntOrNull() ?: return null
    val m = text.substring(14, 16).toIntOrNull() ?: return null
    return if ((h == 0 && m == 0) || h !in 0..23) null else h
}

/** "HH:MM:SS" or "HH:MM" to an hour (a bare "00:00:00" is a placeholder too, so null). */
internal fun clockHour(text: String?): Int? {
    if (text == null || text.length < 5 || text[2] != ':') return null
    val h = text.substring(0, 2).toIntOrNull() ?: return null
    return if ((h == 0 && text.substring(3, 5) == "00") || h !in 0..23) null else h
}

internal fun parseArray(body: String): JsonArray? = try {
    SAFETY_JSON.parseToJsonElement(body) as? JsonArray
} catch (e: Exception) {
    null
}
