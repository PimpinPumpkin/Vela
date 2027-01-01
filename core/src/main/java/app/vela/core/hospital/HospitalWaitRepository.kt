package app.vela.core.hospital

import app.vela.core.model.LatLng
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/**
 * Fetches live hospital / ER wait times from keyless public portals and open aggregators,
 * caching each regional feed for [CACHE_TTL_MS] so browsing nearby hospitals reuses one fetch.
 */
class HospitalWaitRepository(
    private val http: OkHttpClient = defaultClient(),
    private val nowMs: () -> Long = System::currentTimeMillis,
) {
    private data class CachedFeed(val fetchedAtMs: Long, val entries: List<HospitalFeedEntry>)
    private val cache = ConcurrentHashMap<String, CachedFeed>()

    /** Looks up a live or modeled ER wait time for [placeName] at [location], or null if unsupported / unavailable. */
    suspend fun fetchFor(placeName: String, location: LatLng, countryCode: String? = null): HospitalWait? {
        val cc = countryCode?.uppercase()
        // 1. Alberta, Canada: prefer official Alberta Health Services 2-minute live feed, fall back to ERstat.
        val province = if (cc == null || cc == "CA") caProvinceFor(location) else null
        if (province == "AB") {
            val ahs = loadFeed(AHS_URL) { HospitalWaitParsers.parseAhsJson(it, nowMs()) }
            matchHospitalEntry(placeName, location, ahs)?.let { return it }
        }
        // 2. All Canadian provinces/territories: ERstat open API (800+ hospitals).
        if (province != null) {
            val erstat = loadFeed("$ERSTAT_BASE?province=$province") { HospitalWaitParsers.parseErstatJson(it, nowMs()) }
            matchHospitalEntry(placeName, location, erstat)?.let { return it }
        }
        // 3. United Kingdom: A&E Wait Times UK (162 EDs across England, Scotland, Wales, Northern Ireland).
        if ((cc == null || cc == "GB" || cc == "UK") && isInUk(location)) {
            val uk = loadFeed(UK_AE_URL) { HospitalWaitParsers.parseAeWaitTimesUkHtml(it, nowMs()) }
            matchHospitalEntry(placeName, location, uk)?.let { return it }
        }
        // 4. United States (AdventHealth network): Epic MyChart EDWaitTimeWidget.
        if ((cc == null || cc == "US") && placeName.contains("adventhealth", ignoreCase = true)) {
            val us = loadFeed(ADVENTHEALTH_US_URL) { HospitalWaitParsers.parseAdventHealthHtml(it, nowMs()) }
            matchHospitalEntry(placeName, location, us)?.let { return it }
        }
        // 5. Australia (Western Australia): WA Health live ED activity feed.
        if ((cc == null || cc == "AU") && isInWaAustralia(location)) {
            val wa = loadFeed(WA_HEALTH_AU_URL) { HospitalWaitParsers.parseWaHealthAuHtml(it, nowMs()) }
            matchHospitalEntry(placeName, location, wa)?.let { return it }
        }
        // 6. New Zealand (Auckland / Northland): White Cross Urgent Care live wait times.
        if ((cc == null || cc == "NZ") && isInNz(location)) {
            val nz = loadFeed(WHITECROSS_NZ_URL) { HospitalWaitParsers.parseWhiteCrossNzHtml(it, nowMs()) }
            matchHospitalEntry(placeName, location, nz)?.let { return it }
        }
        // 7. Switzerland (Geneva): Réseau Urgences Genève (HUG RUG) live crowding levels.
        if ((cc == null || cc == "CH") && isInGeneva(location)) {
            val ch = loadFeed(HUG_RUG_CH_URL) { HospitalWaitParsers.parseHugRugChHtml(it, nowMs()) }
            matchHospitalEntry(placeName, location, ch)?.let { return it }
        }
        return null
    }

    private suspend fun loadFeed(url: String, parse: (String) -> List<HospitalFeedEntry>): List<HospitalFeedEntry> {
        val now = nowMs()
        cache[url]?.takeIf { now - it.fetchedAtMs < CACHE_TTL_MS }?.let { return it.entries }
        val parsed = withContext(Dispatchers.IO) {
            val body = runCatching {
                val req = Request.Builder()
                    .url(url)
                    .header("User-Agent", "VelaMaps/1.0")
                    .build()
                http.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) null else resp.body?.string()
                }
            }.getOrNull() ?: return@withContext null
            parse(body)
        } ?: return cache[url]?.entries.orEmpty()
        if (parsed.isNotEmpty()) cache[url] = CachedFeed(now, parsed)
        return parsed
    }

    companion object {
        private const val CACHE_TTL_MS = 3 * 60_000L
        internal const val AHS_URL = "https://www.albertahealthservices.ca/Webapps/WaitTimes/api/WaitTimes"
        internal const val ERSTAT_BASE = "https://api.erstat.ca/api/hospitals"
        internal const val UK_AE_URL = "https://aewaittimes.co.uk/"
        internal const val ADVENTHEALTH_US_URL = "https://mychart.adventhealth.com/mychartprd/Scheduling/EDWaitTime/EDWaitTimeWidget"
        internal const val WA_HEALTH_AU_URL = "https://www.health.wa.gov.au/Reports-and-publications/Emergency-Department-activity/Data?report=ed_activity_now"
        internal const val WHITECROSS_NZ_URL = "https://www.whitecross.co.nz/urgent-care-wait-times"
        internal const val HUG_RUG_CH_URL = "https://www.hug.ch/rug"

        private fun defaultClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(10, TimeUnit.SECONDS)
            .build()

        /** Rough Canadian province code for [p], or null if outside Canada. */
        internal fun caProvinceFor(p: LatLng): String? {
            if (p.lat < 41.6 || p.lat > 70.0 || p.lng < -141.0 || p.lng > -52.5) return null
            return when {
                p.lng < -120.0 && p.lat < 60.0 -> "BC"
                p.lng < -110.0 && p.lat < 60.0 -> "AB"
                p.lng < -101.5 && p.lat < 60.0 -> "SK"
                p.lng < -95.15 && p.lat < 60.0 -> "MB"
                p.lng < -79.5 && p.lat < 57.0 -> "ON"
                p.lng < -74.3 && p.lat < 46.2 -> "ON"
                p.lng in -64.5..-61.9 && p.lat in 45.9..47.1 -> "PE"
                p.lng in -69.0..-63.8 && p.lat in 44.5..48.1 -> "NB"
                p.lng in -66.5..-59.5 && p.lat in 43.3..47.1 -> "NS"
                p.lng < -64.0 && p.lat < 62.5 && p.lat > 44.9 -> "QC"
                p.lng >= -60.0 && p.lat in 46.5..55.0 -> "NL"
                p.lat >= 60.0 && p.lng < -123.5 -> "YT"
                p.lat >= 60.0 && p.lng < -102.0 -> "NT"
                p.lat >= 60.0 -> "NU"
                else -> null
            }
        }

        internal fun isInUk(p: LatLng): Boolean =
            p.lat in 49.8..60.9 && p.lng in -8.2..1.8

        internal fun isInWaAustralia(p: LatLng): Boolean =
            p.lat in -35.5..-13.5 && p.lng in 112.5..129.0

        internal fun isInNz(p: LatLng): Boolean =
            p.lat in -47.5..-34.0 && p.lng in 166.0..179.0

        internal fun isInGeneva(p: LatLng): Boolean =
            p.lat in 46.1..46.4 && p.lng in 5.9..6.4
    }
}
