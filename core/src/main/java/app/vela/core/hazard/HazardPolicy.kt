package app.vela.core.hazard

import app.vela.core.model.LatLng
import app.vela.core.model.distanceTo
import java.util.Locale
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Pure policy for weather and disaster hazard overlays. Kept free of Android
 * framework types so :core unit tests cover every threshold and geometry rule.
 * Numerical bounds below are engineering choices unless noted.
 */
object HazardPolicy {

    const val COLOR_EXTREME = 0xFFD93025.toInt()
    const val COLOR_SEVERE = 0xFFE8710A.toInt()
    const val COLOR_MODERATE = 0xFFF9AB00.toInt()
    const val COLOR_MINOR = 0xFF1A73E8.toInt()
    const val COLOR_UNKNOWN = 0xFF9AA0A6.toInt()

    const val NWS_TTL_MS = 5 * 60 * 1000L
    const val ECCC_TTL_MS = 5 * 60 * 1000L
    const val CAP_TTL_MS = 10 * 60 * 1000L
    const val GDACS_TTL_MS = 30 * 60 * 1000L
    const val EONET_TTL_MS = 60 * 60 * 1000L
    const val ZONE_TTL_MS = 7 * 24 * 60 * 60 * 1000L

    const val MAX_RING_POINTS = 250
    const val MAX_TOTAL_VERTICES = 36_000
    const val MAX_NWS_POLYGONS = 180
    const val MAX_VIEW_HAZARDS = 180

    data class Box(val south: Double, val west: Double, val north: Double, val east: Double) {
        fun intersects(s: Double, w: Double, n: Double, e: Double): Boolean =
            south <= n && north >= s && west <= e && east >= w
    }

    /**
     * WHAT SHOWS: every NWS product at CAP Moderate or worse (yellow, orange, red),
     * the one rule the national feeds use ([WorldAlertRules.isShown]); minor advisories (small craft, beach
     * hazards), statements, outlooks and end notices stay out.
     */
    fun isShown(hazard: Hazard): Boolean = when (hazard.source) {
        HazardSource.NWS, HazardSource.CAP -> WorldAlertRules.isShown(hazard)
        else -> false
    }

    /** The alert a route warns of: the worst one of a route kind ([HazardSurfaces.onRoute]) it crosses, one in force now before one that starts later. */
    fun routeAlert(alerts: List<Hazard>, route: List<LatLng>, nowMs: Long): Hazard? {
        if (route.size < 2) return null
        return sortWorstFirst(alerts.filter { HazardSurfaces.onRoute(it) && !isExpired(it, nowMs) }, route.first())
            .sortedBy { (it.startsMs ?: 0L) > nowMs }
            .firstOrNull { routeCrosses(it, route) }
    }

    /** The middle of the part of [route] inside [h], for the far route's marker; null when no vertex lies inside. */
    fun middleOnRoute(h: Hazard, route: List<LatLng>): LatLng? =
        route.filterIndexed { i, p -> i % (route.size / 600 + 1) == 0 && coversPoint(h, p.lat, p.lng) }.let { it.getOrNull(it.size / 2) }

    private val HIGHWAY = Regex("\\b[A-Z]{1,3}-\\d|\\b(Hwy|Highway|Trans-Canada)\\b")

    /** The second line for a snow or ice warning on a road that is already the major one: the side roads are worse. */
    fun detourIsWorse(h: Hazard, roadSummary: String?): Boolean =
        h.kind == HazardKind.WINTER && roadSummary != null && HIGHWAY.containsMatchIn(roadSummary)

    /** Sources a pass fetches: only NWS, and only where NWS covers the view. */
    fun sourcesToFetch(inUs: Boolean): List<HazardSource> =
        if (inUs) listOf(HazardSource.NWS) else emptyList()

    /**
     * The gray sub-label under the red title, from NWS `areaDesc` ("Chaves, NM; Eddy, NM"): the
     * first area, without its state, as a county ("Chaves County"). An area that is not a
     * "name, ST" pair (a forecast zone name) is kept as it is.
     */
    fun areaLabel(areaDesc: String?): String? {
        val first = areaDesc?.substringBefore(';')?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val m = Regex("^(.+?), ?[A-Z]{2}$").find(first) ?: return first
        return m.groupValues[1].trim() + " County"
    }

    /**
     * The area line of the alert sheet: the first area of `areaDesc` without its state and without
     * "County" ("Alamosa, CO; Rio Grande, CO" gives "Alamosa"). A
     * forecast zone name that is not a "name, ST" pair is kept as it is.
     */
    fun areaName(areaDesc: String?): String? {
        val first = areaDesc?.substringBefore(';')?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val m = Regex("^(.+?), ?[A-Z]{2}$").find(first) ?: return first
        return m.groupValues[1].trim()
    }

    /**
     * NWS instruction and product text arrive hard-wrapped at about 68 columns. Single line breaks
     * inside a paragraph become spaces so the text reflows to the sheet's width; blank lines stay
     * paragraph breaks.
     */
    fun reflow(text: String): String =
        text.replace("\r\n", "\n").trim().split(Regex("\n[ \t]*\n+")).joinToString("\n\n") { para ->
            para.lines().joinToString(" ") { it.trim() }.replace(Regex(" {2,}"), " ")
        }

    /**
     * True when [route] passes through one of the hazard's outlines: a vertex inside it, or a
     * segment that crosses one of its edges (planar in degrees, which is exact enough at alert
     * scale), so a long straight leg cannot jump over a thin outline. A segment whose box misses
     * the alert's box costs four comparisons. Only outer rings count (holes are rare in NWS and a
     * route inside one still sits next to the alert).
     */
    fun routeCrosses(hazard: Hazard, route: List<LatLng>): Boolean {
        if (route.size < 2 || hazard.polygons.isEmpty()) return false
        val rings = hazard.polygons.mapNotNull { it.firstOrNull() }.filter { it.size >= 3 }
        if (rings.isEmpty()) return false
        var south = Double.MAX_VALUE
        var north = -Double.MAX_VALUE
        var west = Double.MAX_VALUE
        var east = -Double.MAX_VALUE
        for (ring in rings) for (p in ring) {
            south = min(south, p.lat); north = max(north, p.lat)
            west = min(west, p.lng); east = max(east, p.lng)
        }
        for (i in route.indices) {
            val a = route[i]
            if (a.lat in south..north && a.lng in west..east && coversPoint(hazard, a.lat, a.lng)) return true
            if (i == 0) continue
            val b = route[i - 1]
            if (max(a.lat, b.lat) < south || min(a.lat, b.lat) > north ||
                max(a.lng, b.lng) < west || min(a.lng, b.lng) > east
            ) continue
            for (ring in rings) {
                for (k in 1 until ring.size) {
                    if (segmentsCross(a, b, ring[k - 1], ring[k])) return true
                }
            }
        }
        return false
    }

    private fun segmentsCross(p1: LatLng, p2: LatLng, q1: LatLng, q2: LatLng): Boolean {
        fun side(a: LatLng, b: LatLng, c: LatLng): Double =
            (b.lng - a.lng) * (c.lat - a.lat) - (b.lat - a.lat) * (c.lng - a.lng)
        val d1 = side(q1, q2, p1)
        val d2 = side(q1, q2, p2)
        val d3 = side(p1, p2, q1)
        val d4 = side(p1, p2, q2)
        return ((d1 > 0) != (d2 > 0)) && ((d3 > 0) != (d4 > 0))
    }

    fun colorFor(severity: HazardSeverity): Int = severity.colorArgb

    fun ttlFor(source: HazardSource): Long = when (source) {
        HazardSource.NWS -> NWS_TTL_MS
        HazardSource.ECCC -> ECCC_TTL_MS
        HazardSource.GDACS -> GDACS_TTL_MS
        HazardSource.EONET -> EONET_TTL_MS
        HazardSource.CAP -> CAP_TTL_MS
    }

    fun isExpired(hazard: Hazard, nowMs: Long): Boolean =
        hazard.expiresMs != null && hazard.expiresMs < nowMs

    fun staleMinutes(fetchedAtMs: Long, nowMs: Long): Int =
        if (fetchedAtMs <= 0L || nowMs <= fetchedAtMs) 0 else ((nowMs - fetchedAtMs) / 60_000L).toInt()

    fun isStale(source: HazardSource, fetchedAtMs: Long, nowMs: Long): Boolean =
        fetchedAtMs <= 0L || (nowMs - fetchedAtMs) > 2 * ttlFor(source)

    /**
     * Coarse engineering approximation of US NWS coverage: the 50 states,
     * Puerto Rico/USVI, Guam/Marianas, and American Samoa.
     */
    private val NWS_BOXES = arrayOf(
        Box(24.0, -125.5, 50.0, -66.5),   // Contiguous US
        Box(51.0, -180.0, 72.0, -129.0),  // Alaska
        Box(51.0, 172.0, 55.0, 180.0),    // Western Aleutians
        Box(18.5, -161.0, 22.5, -154.5),  // Hawaii
        Box(17.5, -67.5, 18.6, -64.5),    // Puerto Rico and USVI
        Box(13.0, 144.0, 21.0, 146.5),    // Guam and Northern Marianas
        Box(-15.0, -171.5, -13.5, -169.0) // American Samoa
    )

    fun inNwsCoverage(south: Double, west: Double, north: Double, east: Double): Boolean =
        NWS_BOXES.any { it.intersects(south, west, north, east) }

    /**
     * Coarse engineering approximation of Environment Canada coverage: Canada north of the
     * 48th parallel, plus the southern strip from Lake Superior to Newfoundland. The list is one
     * national request with no location, so a box that spills into the northern US only costs
     * a fetch that would have been cheap anyway.
     */
    private val ECCC_BOXES = arrayOf(
        Box(48.0, -141.0, 84.0, -52.0),
        Box(41.6, -89.5, 48.0, -52.0),
    )

    fun inEcccCoverage(south: Double, west: Double, north: Double, east: Double): Boolean =
        ECCC_BOXES.any { it.intersects(south, west, north, east) }

    /** True when a ring has vertices on both sides of the antimeridian (its longitudes span more than half the globe). */
    private fun spansAntimeridian(ring: List<LatLng>): Boolean {
        if (ring.size < 3) return false
        var lo = Double.MAX_VALUE
        var hi = -Double.MAX_VALUE
        for (p in ring) { lo = min(lo, p.lng); hi = max(hi, p.lng) }
        return hi - lo > 180.0
    }

    /** A ring that crosses the antimeridian with its western longitudes lifted by 360, so it is one connected shape (170E to 189E, not 171W to 170E). */
    private fun unwrapped(ring: List<LatLng>): List<LatLng> =
        if (spansAntimeridian(ring)) ring.map { if (it.lng < 0) LatLng(it.lat, it.lng + 360.0) else it } else ring

    /** The outer rings' boxes, longitudes unwrapped across the antimeridian, so a Bering Sea zone is a small box and not a world-wide one. */
    private fun ringBoxes(h: Hazard): List<Box> = h.polygons.mapNotNull { poly ->
        val ring = poly.firstOrNull()?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
        val r = unwrapped(ring)
        Box(r.minOf { it.lat }, r.minOf { it.lng }, r.maxOf { it.lat }, r.maxOf { it.lng })
    }

    /** True when [lat], [lng] lies inside one of the hazard's polygons (outer ring, not a hole). */
    fun coversPoint(hazard: Hazard, lat: Double, lng: Double): Boolean =
        hazard.polygons.any { poly ->
            val outer = poly.firstOrNull() ?: return@any false
            val wrap = spansAntimeridian(outer)
            val x = if (wrap && lng < 0) lng + 360.0 else lng
            fun inside(r: List<LatLng>) =
                inRing(if (wrap) r.map { if (it.lng < 0) LatLng(it.lat, it.lng + 360.0) else it } else r, lat, x)
            inside(outer) && poly.drop(1).none { inside(it) }
        }

    private fun inRing(ring: List<LatLng>, lat: Double, lng: Double): Boolean {
        var inside = false
        var j = ring.size - 1
        for (i in ring.indices) {
            val a = ring[i]
            val b = ring[j]
            if ((a.lat > lat) != (b.lat > lat) &&
                lng < (b.lng - a.lng) * (lat - a.lat) / (b.lat - a.lat) + a.lng
            ) {
                inside = !inside
            }
            j = i
        }
        return inside
    }

    /** Coarse state/territory boxes for UGC prefix filtering (engineering approximation). */
    private val STATE_BOXES: Map<String, Box> = mapOf(
        "AL" to Box(30.1, -88.5, 35.1, -84.8), "AK" to Box(51.0, -180.0, 72.0, -129.0),
        "AZ" to Box(31.3, -114.9, 37.1, -109.0), "AR" to Box(33.0, -94.7, 36.6, -89.6),
        "CA" to Box(32.5, -124.5, 42.1, -114.1), "CO" to Box(36.9, -109.1, 41.1, -102.0),
        "CT" to Box(40.9, -73.8, 42.1, -71.7), "DE" to Box(38.4, -75.8, 39.9, -75.0),
        "DC" to Box(38.8, -77.2, 39.0, -76.9), "FL" to Box(24.4, -87.7, 31.1, -79.9),
        "GA" to Box(30.3, -85.7, 35.1, -80.8), "HI" to Box(18.5, -161.0, 22.5, -154.5),
        "ID" to Box(41.9, -117.3, 49.1, -111.0), "IL" to Box(36.9, -91.6, 42.6, -87.4),
        "IN" to Box(37.7, -88.1, 41.8, -84.7), "IA" to Box(40.3, -96.7, 43.6, -90.1),
        "KS" to Box(36.9, -102.1, 40.1, -94.5), "KY" to Box(36.4, -89.6, 39.2, -81.9),
        "LA" to Box(28.9, -94.1, 33.1, -88.8), "ME" to Box(43.0, -71.1, 47.5, -66.9),
        "MD" to Box(37.9, -79.5, 39.8, -75.0), "MA" to Box(41.2, -73.6, 42.9, -69.9),
        "MI" to Box(41.6, -90.5, 48.3, -82.1), "MN" to Box(43.4, -97.3, 49.4, -89.4),
        "MS" to Box(30.1, -91.7, 35.1, -88.0), "MO" to Box(35.9, -95.8, 40.7, -89.1),
        "MT" to Box(44.3, -116.1, 49.1, -104.0), "NE" to Box(39.9, -104.1, 43.1, -95.3),
        "NV" to Box(35.0, -120.1, 42.1, -114.0), "NH" to Box(42.6, -72.6, 45.4, -70.6),
        "NJ" to Box(38.9, -75.6, 41.4, -73.8), "NM" to Box(31.3, -109.1, 37.1, -103.0),
        "NY" to Box(40.4, -79.8, 45.1, -71.8), "NC" to Box(33.8, -84.4, 36.6, -75.4),
        "ND" to Box(45.9, -104.1, 49.1, -96.5), "OH" to Box(38.4, -84.9, 42.0, -80.5),
        "OK" to Box(33.6, -103.1, 37.1, -94.4), "OR" to Box(41.9, -124.6, 46.3, -116.4),
        "PA" to Box(39.7, -80.6, 42.3, -74.6), "RI" to Box(41.1, -71.9, 42.1, -71.1),
        "SC" to Box(32.0, -83.4, 35.3, -78.5), "SD" to Box(42.4, -104.1, 46.0, -96.4),
        "TN" to Box(34.9, -90.4, 36.7, -81.6), "TX" to Box(25.8, -106.7, 36.6, -93.5),
        "UT" to Box(36.9, -114.1, 42.1, -109.0), "VT" to Box(42.7, -73.5, 45.1, -71.4),
        "VA" to Box(36.5, -83.7, 39.5, -75.2), "WA" to Box(45.5, -124.8, 49.1, -116.9),
        "WV" to Box(37.2, -82.7, 40.7, -77.7), "WI" to Box(42.4, -92.9, 47.1, -86.7),
        "WY" to Box(40.9, -111.1, 45.1, -104.0), "PR" to Box(17.8, -67.4, 18.6, -65.2),
        "VI" to Box(17.6, -65.2, 18.5, -64.5), "GU" to Box(13.1, 144.5, 13.8, 145.0),
        "MP" to Box(14.0, 144.8, 20.6, 146.2), "AS" to Box(-14.6, -171.2, -14.1, -169.4),
    )

    fun stateBoxFor(ugcPrefix: String): Box? {
        val code = ugcPrefix.substringAfterLast('/').trim().uppercase(Locale.US)
        if (code.length < 2) return null
        return STATE_BOXES[code.substring(0, 2)]
    }

    private const val NWS_ZONES = "https://api.weather.gov/zones/"

    /**
     * The card's "More details" link, or null. The feeds name it (NWS `web`, GDACS `report`, EONET
     * `sources[].url`), so only a web address with a host is opened: a `file:`, `intent:` or app
     * scheme from a reply never reaches an ACTION_VIEW intent. Plain http stays, as EONET sources use it.
     */
    fun safeLinkUrl(url: String?): String? {
        val u = url?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val sep = u.indexOf("://")
        if (sep <= 0) return null
        val scheme = u.substring(0, sep).lowercase(Locale.US)
        if (scheme != "https" && scheme != "http") return null
        val host = u.substring(sep + 3).takeWhile { it != '/' && it != '?' && it != '#' }
        if (host.isBlank() || host.any { it.isWhitespace() }) return null
        return u
    }

    /**
     * The URL a zone's outline is fetched from. A zone URL from the alert is used as is when it
     * points at api.weather.gov (it names the zone type); anything else is rebuilt from the code:
     * third letter C is a county, otherwise a forecast zone. Never a host the alert names, so a
     * reply cannot steer the app to another server.
     */
    fun zoneUrlFor(zoneIdOrUrl: String): String {
        val trimmed = zoneIdOrUrl.trim()
        if (trimmed.startsWith(NWS_ZONES) && trimmed.length > NWS_ZONES.length) return trimmed
        val id = trimmed.substringAfterLast('/').uppercase(Locale.US)
        val kind = if (id.length >= 3 && id[2] == 'C') "county" else "forecast"
        return "$NWS_ZONES$kind/$id"
    }

    /** Cache key of a zone: "type/CODE" ("forecast/WYZ018", "fire/CAZ211"), from a URL or a bare code. */
    fun zoneKey(zoneIdOrUrl: String): String {
        val url = zoneUrlFor(zoneIdOrUrl)
        val code = url.substringAfterLast('/').uppercase(Locale.US)
        val kind = url.substringBeforeLast('/').substringAfterLast('/').lowercase(Locale.US)
        return "$kind/$code"
    }

    /**
     * Picks up to [max] uncached NWS zones to fetch for [alertsWithoutGeometry], as the alert
     * spells them (zone URL or bare code). Pads the view box by half a screen on each side,
     * orders worst severity first, places unknown/marine prefixes after known in-view state
     * prefixes, and skips known prefixes whose state box does not meet the padded view.
     * [cachedZoneIds] holds [zoneKey] values.
     */
    fun zonesToResolve(
        alertsWithoutGeometry: List<Hazard>,
        south: Double,
        west: Double,
        north: Double,
        east: Double,
        cachedZoneIds: Set<String>,
        max: Int = 10,
    ): List<String> {
        if (max <= 0 || alertsWithoutGeometry.isEmpty()) return emptyList()
        val padLat = max(0.25, (north - south) * 0.5)
        val padLng = max(0.25, (east - west) * 0.5)
        val pS = south - padLat
        val pN = north + padLat
        val pW = west - padLng
        val pE = east + padLng

        val sortedAlerts = alertsWithoutGeometry
            .filter { it.polygons.isEmpty() && it.zoneIds.isNotEmpty() }
            .sortedBy { it.severity.ordinal }

        val knownInView = LinkedHashMap<String, String>()
        val unknownPrefix = LinkedHashMap<String, String>()

        for (alert in sortedAlerts) {
            for (rawZone in alert.zoneIds) {
                val zid = rawZone.substringAfterLast('/').trim().uppercase(Locale.US)
                if (zid.isEmpty()) continue
                val key = zoneKey(rawZone)
                if (key in cachedZoneIds) continue
                val box = stateBoxFor(zid)
                if (box != null) {
                    if (box.intersects(pS, pW, pN, pE)) knownInView.putIfAbsent(key, rawZone.trim())
                } else {
                    unknownPrefix.putIfAbsent(key, rawZone.trim())
                }
            }
        }
        val out = ArrayList<String>(min(max, knownInView.size + unknownPrefix.size))
        for (z in knownInView.values) {
            if (out.size >= max) break
            out.add(z)
        }
        for ((k, z) in unknownPrefix) {
            if (out.size >= max) break
            if (k !in knownInView) out.add(z)
        }
        return out
    }

    /**
     * Simplifies a polygon ring using Douglas-Peucker importance splitting so the
     * returned ring is always closed, has at least 4 points (when input has >= 3),
     * and never exceeds [maxPoints].
     */
    fun simplify(ring: List<LatLng>, maxPoints: Int = MAX_RING_POINTS): List<LatLng> {
        if (ring.size < 3) return ring
        val budget = max(4, maxPoints)
        val openEnd = if (ring.first() == ring.last()) ring.size - 1 else ring.size
        if (openEnd < 3) return ring
        if (openEnd + 1 <= budget) {
            return if (ring.first() == ring.last()) ring else ring + ring.first()
        }
        val keep = BooleanArray(openEnd)
        keep[0] = true
        keep[openEnd - 1] = true
        val mid = openEnd / 2
        keep[mid] = true
        var keptCount = 3

        data class Seg(val start: Int, val end: Int, val splitIdx: Int, val maxSqDist: Double)
        fun evalSeg(s: Int, e: Int): Seg {
            if (e - s <= 1) return Seg(s, e, -1, -1.0)
            val a = ring[s]
            val b = ring[e]
            var bestIdx = -1
            var bestDist = -1.0
            for (i in (s + 1) until e) {
                val d = perpDistSq(ring[i], a, b)
                if (d > bestDist) {
                    bestDist = d
                    bestIdx = i
                }
            }
            return Seg(s, e, bestIdx, bestDist)
        }

        val queue = ArrayList<Seg>()
        queue.add(evalSeg(0, mid))
        queue.add(evalSeg(mid, openEnd - 1))

        val maxOpen = budget - 1
        while (keptCount < maxOpen && queue.isNotEmpty()) {
            var bestPos = 0
            for (i in 1 until queue.size) {
                if (queue[i].maxSqDist > queue[bestPos].maxSqDist) bestPos = i
            }
            val top = queue.removeAt(bestPos)
            if (top.splitIdx < 0 || top.maxSqDist <= 0.0) break
            keep[top.splitIdx] = true
            keptCount++
            queue.add(evalSeg(top.start, top.splitIdx))
            queue.add(evalSeg(top.splitIdx, top.end))
        }

        val out = ArrayList<LatLng>(keptCount + 1)
        for (i in 0 until openEnd) {
            if (keep[i]) out.add(ring[i])
        }
        out.add(out.first())
        return out
    }

    fun simplifyPolygons(
        polygons: List<List<List<LatLng>>>,
        maxRingPoints: Int = MAX_RING_POINTS,
    ): List<List<List<LatLng>>> =
        polygons.mapNotNull { poly ->
            poly.map { ring -> simplify(ring, maxRingPoints) }.takeIf { it.isNotEmpty() }
        }

    fun enforceVertexBudget(
        hazards: List<Hazard>,
        maxRingPoints: Int = MAX_RING_POINTS,
        maxTotalVertices: Int = MAX_TOTAL_VERTICES,
    ): List<Hazard> {
        var used = 0
        val out = ArrayList<Hazard>(hazards.size)
        for (h in hazards) {
            if (h.polygons.isEmpty()) {
                out.add(h)
                continue
            }
            val simp = simplifyPolygons(h.polygons, maxRingPoints)
            val verts = simp.sumOf { poly -> poly.sumOf { it.size } }
            if (used + verts <= maxTotalVertices) {
                used += verts
                out.add(h.copy(polygons = simp, point = h.point ?: largestRingCentroid(simp)))
            } else {
                val pt = h.representativePoint()
                if (pt != null) out.add(h.copy(polygons = emptyList(), point = pt))
            }
        }
        return out
    }

    /**
     * The popup rule: only a shown, unexpired
     * alert whose outline covers the point [lat], [lng] (the location the map shows as "you") may pop up. An alert
     * elsewhere stays a shape on the layer, with its details on tap. Worst first, then nearest the point. An alert
     * with no outline yet (its zones are not resolved) covers nothing, so it never pops up by guesswork.
     */
    fun coveringPoint(hazards: List<Hazard>, lat: Double, lng: Double, nowMs: Long): List<Hazard> =
        sortWorstFirst(
            hazards.filter { isShown(it) && !isExpired(it, nowMs) && coversPoint(it, lat, lng) },
            LatLng(lat, lng),
        )

    /** A viewport wider than this (km, at its middle latitude) is a continent view: the peek card stays away. */
    const val PEEK_MAX_VIEW_KM = 1500.0

    /**
     * The peek-card rule: the card is about what the map SHOWS. Shown, unexpired alerts whose outline (not its
     * bounding box; the point when it has none) meets the viewport [view], the alert covering [here] first when
     * [here] is inside the view, then worst first and nearest the view's middle. Empty when nothing is in view
     * or the view is wider than [PEEK_MAX_VIEW_KM]. The card shows the first.
     */
    fun peekAlerts(hazards: List<Hazard>, view: Box, here: LatLng?, nowMs: Long): List<Hazard> {
        val midLat = (view.south + view.north) * 0.5
        val widthDeg = if (view.east >= view.west) view.east - view.west else view.east - view.west + 360.0
        if (widthDeg * 111.32 * kotlin.math.cos(Math.toRadians(midLat)) > PEEK_MAX_VIEW_KM) return emptyList()
        val inView = hazards.filter { h ->
            if (!isShown(h) || isExpired(h, nowMs)) return@filter false
            if (h.polygons.isEmpty()) h.point?.let { view.intersects(it.lat, it.lng, it.lat, it.lng) } == true
            else outlineMeets(h.polygons, view)
        }
        if (inView.isEmpty()) return emptyList()
        val center = LatLng(midLat, (view.west + view.east) * 0.5)
        val sorted = sortWorstFirst(inView, center)
        val hereIn = here != null && view.intersects(here.lat, here.lng, here.lat, here.lng)
        if (!hereIn || here == null) return sorted
        val (covering, rest) = sorted.partition { coversPoint(it, here.lat, here.lng) }
        return covering + rest
    }

    /** True when an outer ring overlaps [view]. Each ring is unwrapped across the antimeridian and judged alone: one box over
     *  every ring's vertices made a Bering Sea zone (171W to 180) a world-wide box that met any view. */
    private fun outlineMeets(polygons: List<List<List<LatLng>>>, view: Box): Boolean = polygons.any { poly ->
        val r = poly.firstOrNull()?.takeIf { it.isNotEmpty() }?.let(::unwrapped) ?: return@any false
        val s = r.minOf { it.lat }; val n = r.maxOf { it.lat }
        val w = r.minOf { it.lng }; val e = r.maxOf { it.lng }
        listOf(-360.0, 0.0, 360.0).any { off ->
            view.intersects(s, w + off, n, e + off) &&
                ringMeets(r, Box(view.south, view.west - off, view.north, view.east - off))
        }
    }

    /** A ring overlaps a box when it has a vertex in it, surrounds it, or crosses one of its sides. */
    private fun ringMeets(ring: List<LatLng>, v: Box): Boolean {
        if (ring.any { it.lat in v.south..v.north && it.lng in v.west..v.east }) return true
        if (inRing(ring, v.south, v.west)) return true
        val c = listOf(LatLng(v.south, v.west), LatLng(v.south, v.east), LatLng(v.north, v.east), LatLng(v.north, v.west))
        return (1 until ring.size).any { k -> c.indices.any { segmentsCross(c[it], c[(it + 1) % 4], ring[k - 1], ring[k]) } }
    }

    /**
     * [h] with its area text cut to the one zone the card is about. NWS lists the zone names of `areaDesc` and the zone ids in
     * the same order, so a 21-zone advisory over Davis read as its first
     * zone, a county 250 km north. The zone is the one over [here] (when in [view]), else over the view's middle, else the
     * first one in view; [zoneOutline] gives a zone's cached outline. Unchanged when the two lists do not pair up.
     */
    fun withAreaInView(h: Hazard, view: Box, here: LatLng?, zoneOutline: (String) -> List<List<List<LatLng>>>?): Hazard {
        val names = h.areaDesc?.split(';')?.map { it.trim() }?.filter { it.isNotEmpty() }.orEmpty()
        if (h.source != HazardSource.NWS || names.size < 2 || names.size != h.zoneIds.size) return h
        val zones = h.zoneIds.map { z -> zoneOutline(z)?.takeIf { it.isNotEmpty() }?.let { h.copy(polygons = it) } }
        fun over(p: LatLng) = zones.indexOfFirst { it != null && coversPoint(it, p.lat, p.lng) }.takeIf { it >= 0 }
        val i = here?.takeIf { view.intersects(it.lat, it.lng, it.lat, it.lng) }?.let(::over)
            ?: over(LatLng((view.south + view.north) * 0.5, (view.west + view.east) * 0.5))
            ?: zones.indexOfFirst { it != null && outlineMeets(it.polygons, view) }.takeIf { it >= 0 }
        return if (i == null) h else h.copy(areaDesc = names[i])
    }

    fun sortWorstFirst(hazards: List<Hazard>, center: LatLng? = null): List<Hazard> =
        hazards.sortedWith { a, b ->
            val cmp = a.severity.ordinal.compareTo(b.severity.ordinal)
            if (cmp != 0) cmp
            else if (center != null) {
                val da = a.representativePoint()?.distanceTo(center) ?: Double.MAX_VALUE
                val db = b.representativePoint()?.distanceTo(center) ?: Double.MAX_VALUE
                da.compareTo(db)
            } else {
                (b.issuedMs ?: 0L).compareTo(a.issuedMs ?: 0L)
            }
        }

    fun capForView(
        hazards: List<Hazard>,
        south: Double,
        west: Double,
        north: Double,
        east: Double,
        maxCount: Int = MAX_VIEW_HAZARDS,
        maxNwsPolygons: Int = MAX_NWS_POLYGONS,
    ): List<Hazard> {
        if (hazards.isEmpty() || maxCount <= 0) return emptyList()
        val center = LatLng((south + north) * 0.5, (west + east) * 0.5)
        val view = Box(south - 0.5, west - 0.5, north + 0.5, east + 0.5)
        // Prioritize alerts that intersect the current viewport so moderate local alerts
        // are never crowded out or stripped of polygons by severe alerts thousands of km away.
        val (inView, outside) = hazards.partition { h ->
            val boxes = ringBoxes(h).ifEmpty { listOfNotNull(h.point?.let { Box(it.lat, it.lng, it.lat, it.lng) }) }
            boxes.any { b -> listOf(-360.0, 0.0, 360.0).any { off -> view.intersects(b.south, b.west + off, b.north, b.east + off) } }
        }
        val sorted = sortWorstFirst(inView, center) + sortWorstFirst(outside, center)
        val out = ArrayList<Hazard>(min(maxCount, sorted.size))
        val polysBySource = HashMap<HazardSource, Int>()
        for (h in sorted) {
            if (out.size >= maxCount) break
            if ((h.source == HazardSource.NWS || h.source == HazardSource.ECCC) && h.polygons.isNotEmpty()) {
                val used = polysBySource[h.source] ?: 0
                if (used >= maxNwsPolygons) continue
                polysBySource[h.source] = used + 1
            }
            out.add(h)
        }
        return out
    }

    /** One marker on the map: the alert a tap opens, where it sits, its short area line, how many alerts it stands for. */
    data class MapBadge(val hazard: Hazard, val point: LatLng, val area: String, val count: Int, val minZoom: Double = 0.0)

    /** Two alerts with the same title whose markers are closer than this draw as one marker. */
    const val BADGE_MERGE_M = 1500.0

    /** A second marker of the same warning appears only from the zoom where it sits this far (dp) from the earlier ones. */
    const val BADGE_SPACING_DP = 96.0

    /** The area line under a map title never runs past this many characters. */
    const val MAP_AREA_MAX_CHARS = 30

    /**
     * Where [h]'s marker stands beside the [taken] worse ones: not on ground one of them covers, but on a further zone of
     * its own when there is one. Null = all of it lies under worse alerts, which speak for the area (a
     * Blizzard Warning alone, no High Wind Warning beside it).
     */
    private fun markerPoint(h: Hazard, taken: List<Pair<Hazard, List<Box>>>): LatLng? {
        // The boxes first: this runs on the main thread over a whole country's warnings.
        fun free(p: LatLng) = taken.none { (w, boxes) ->
            boxes.any { p.lat in it.south..it.north && (p.lng in it.west..it.east || p.lng + 360.0 in it.west..it.east) } && coversPoint(w, p.lat, p.lng)
        }
        val main = h.representativePoint() ?: return null
        val sharesZone = taken.any { (w, _) -> w.zoneIds.any(h.zoneIds::contains) }
        if (!sharesZone && free(main)) return main
        return h.polygons.sortedByDescending { it.firstOrNull()?.size ?: 0 }
            .firstNotNullOfOrNull { p -> largestRingCentroid(listOf(p))?.takeIf { free(it) && coversPoint(h, it.lat, it.lng) } }
    }

    /**
     * The markers the map draws for a list of alerts, in the list's order (worst first). National feeds send one
     * alert per zone, so one coastal warning arrives as several alerts whose markers land on the same shore:
     * alerts with the same title within [BADGE_MERGE_M] become one marker, which keeps the first (worst, nearest)
     * alert for the tap. An alert with no position gets no marker. The remaining labels are thinned by the map's
     * own collision, in this order.
     */
    fun mapBadges(hazards: List<Hazard>): List<MapBadge> {
        val out = ArrayList<MapBadge>(hazards.size)
        val taken = ArrayList<Pair<Hazard, List<Box>>>(hazards.size)
        for (h in hazards) {
            val pt = markerPoint(h, taken) ?: continue
            val key = h.title.trim().lowercase(java.util.Locale.ROOT)
            val at = out.indexOfFirst {
                it.hazard.title.trim().lowercase(java.util.Locale.ROOT) == key && it.point.distanceTo(pt) < BADGE_MERGE_M
            }
            if (at >= 0) {
                out[at] = out[at].copy(count = out[at].count + 1)
                continue
            }
            var minZoom = 0.0
            for (b in out) {
                if (b.hazard.title.trim().lowercase(java.util.Locale.ROOT) != key) continue
                minZoom = max(minZoom, zoomForSpacing(b.point.distanceTo(pt), pt.lat))
            }
            out.add(MapBadge(h, pt, mapAreaLabel(h.areaDesc), 1, minZoom))
            taken.add(h to ringBoxes(h))
        }
        return out
    }

    /**
     * The zoom from which two markers [meters] apart at [lat] sit at least [BADGE_SPACING_DP] apart on screen
     * (512 px tiles, the map's own scale). Measured on live national feeds, zone markers of one warning sit
     * 1.5 to 50 km apart, so a fixed merge distance cannot separate them at every zoom.
     */
    fun zoomForSpacing(meters: Double, lat: Double): Double {
        if (meters <= 0.0) return 24.0
        val z = ln(BADGE_SPACING_DP * 78271.517 * cos(Math.toRadians(lat)).coerceAtLeast(0.01) / meters) / ln(2.0)
        return z.coerceIn(0.0, 24.0)
    }

    /**
     * The area line as the map writes it: [areaLabel] without a trailing list of member places
     * ("Coastline of Metro Vancouver incl. West Vancouver and Bowen Island" gives "Coastline of Metro
     * Vancouver"), cut at a word end with an ellipsis past [MAP_AREA_MAX_CHARS]. The alert sheet keeps the full text.
     */
    fun mapAreaLabel(areaDesc: String?): String {
        var s = areaLabel(areaDesc) ?: return ""
        for (cut in MAP_AREA_CUTS) {
            val i = s.indexOf(cut, ignoreCase = true)
            if (i > 0) s = s.substring(0, i)
        }
        s = s.trim().trimEnd(',', '-', ':')
        if (s.length <= MAP_AREA_MAX_CHARS) return s
        val head = s.substring(0, MAP_AREA_MAX_CHARS)
        val sp = head.lastIndexOf(' ')
        return (if (sp >= MAP_AREA_MAX_CHARS / 2) head.substring(0, sp) else head).trimEnd(',', '-', ':', ' ') + "…"
    }

    private val MAP_AREA_CUTS = listOf(" incl.", " incl ", " including ", " (", " - ")

    fun largestRingCentroid(polygons: List<List<List<LatLng>>>): LatLng? {
        var bestRing: List<LatLng>? = null
        var bestSize = 0
        for (poly in polygons) {
            val outer = poly.firstOrNull() ?: continue
            if (outer.size > bestSize) {
                bestSize = outer.size
                bestRing = outer
            }
        }
        val ring = unwrapped(bestRing ?: return null)
        val n = if (ring.size > 1 && ring.first() == ring.last()) ring.size - 1 else ring.size
        if (n <= 0) return null
        var sumLat = 0.0
        var sumLng = 0.0
        for (i in 0 until n) {
            sumLat += ring[i].lat
            sumLng += ring[i].lng
        }
        val lng = sumLng / n
        return LatLng(sumLat / n, if (lng > 180.0) lng - 360.0 else lng)
    }

    private fun perpDistSq(p: LatLng, a: LatLng, b: LatLng): Double {
        val dx = b.lng - a.lng
        val dy = b.lat - a.lat
        val lenSq = dx * dx + dy * dy
        if (lenSq == 0.0) {
            val ex = p.lng - a.lng
            val ey = p.lat - a.lat
            return ex * ex + ey * ey
        }
        val t = (((p.lng - a.lng) * dx + (p.lat - a.lat) * dy) / lenSq).coerceIn(0.0, 1.0)
        val projX = a.lng + t * dx
        val projY = a.lat + t * dy
        val ex = p.lng - projX
        val ey = p.lat - projY
        return ex * ex + ey * ey
    }
}

fun Hazard.isExpired(nowMs: Long): Boolean = HazardPolicy.isExpired(this, nowMs)
