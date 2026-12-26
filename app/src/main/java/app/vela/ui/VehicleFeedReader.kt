package app.vela.ui

import app.vela.core.data.NoGoogle
import app.vela.core.net.GoogleUsage
import app.vela.core.transit.LineLabel
import app.vela.core.transit.TransitDefaultColors
import app.vela.core.transit.UkRailOperators
import app.vela.ui.LiveVehicles.Fix
import app.vela.ui.LiveVehicles.TransitSeg
import app.vela.ui.VehicleColors.normColor
import app.vela.ui.VehicleTrack.decodeTrack
import app.vela.ui.VehicleTrack.trackLengths
import java.net.HttpURLConnection
import java.net.URL

/** Gets and reads what the vehicles come from: an agency's GTFS-Realtime feed, and Transitous' runs around a view. */
internal object VehicleFeedReader {
    // ---- Transitous map/trips ----

    /** Parses a map/trips reply: one entry per vehicle driving from one stop to the next. */
    internal fun parseTransitSegments(text: String): List<TransitSeg> {
        val out = ArrayList<TransitSeg>()
        val arr = runCatching { org.json.JSONArray(text) }.getOrNull() ?: return out
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val pts = decodeTrack(jsonStr(o, "polyline"))
            if (pts.size < 2) continue
            val depS = isoSec(jsonStr(o, "departure")) ?: continue
            val arrS = isoSec(jsonStr(o, "arrival")) ?: continue
            if (arrS <= depS) continue
            val trips = o.optJSONArray("trips")
            val t0 = if (trips != null && trips.length() > 0) trips.optJSONObject(0) else null
            val tripId = jsonStr(t0, "tripId").takeIf { it.isNotEmpty() }
            val label = LineLabel.of(jsonStr(t0, "routeShortName"), jsonStr(t0, "routeLongName"))
                .ifEmpty { UkRailOperators.label(jsonStr(t0, "routeShortName"), tripId) }
            val fromName = jsonStr(o.optJSONObject("from"), "name")
            val toName = jsonStr(o.optJSONObject("to"), "name")
            val (cum, total) = trackLengths(pts)
            val modeName = jsonStr(o, "mode").uppercase(java.util.Locale.US)
            out += TransitSeg(
                id = "${tripId ?: "$label|$fromName|$toName"}@$depS",
                pts = pts, cumM = cum, totalM = total,
                depS = depS, arrS = arrS,
                schedDepS = isoSec(jsonStr(o, "scheduledDeparture")),
                realTime = o.optBoolean("realTime", false),
                mode = jsonStr(o, "mode").uppercase(java.util.Locale.US),
                color = normColor(jsonStr(o, "routeColor")),
                label = label, tripId = tripId,
                fromName = fromName, toName = toName,
                dflt = if (normColor(jsonStr(o, "routeColor")) == null) TransitDefaultColors.of(modeName, jsonStr(t0, "routeShortName"), tripId, jsonStr(o.optJSONObject("from"), "stopId")) else null,
            )
        }
        return out
    }

    /** optString(key, "") returns the text "null" for a JSON null; this returns "" instead. */
    internal fun jsonStr(o: org.json.JSONObject?, key: String): String {
        if (o == null || o.isNull(key)) return ""
        return o.optString(key, "")
    }

    internal fun isoSec(iso: String): Long? {
        if (iso.isBlank()) return null
        return runCatching { java.time.OffsetDateTime.parse(iso).toEpochSecond() }.getOrNull()
    }

    // ---- Network ----

    internal const val MAX_REDIRECTS = 5
    internal const val TRANSIT_MAX_BYTES = 10 * 1024 * 1024

    /** Opens [url] and follows redirects by hand: HttpURLConnection never follows one that changes
     *  between http and https, which agencies' schedule links do all the time. Only http and https
     *  are ever opened. Returns the connection at its final answer. The Mobility Database keeps its catalog and its
     *  copies of schedules in Google's cloud storage, so each hop is checked against "Use Vela without Google"
     *  and counted with the other Google requests. */
    internal fun open(url: String, range: String? = null): HttpURLConnection {
        var target = URL(url)
        var hops = 0
        while (true) {
            if (GoogleUsage.isGoogle(target.host)) {
                if (NoGoogle.enabled) error("not asked: ${target.host} is Google's")
                GoogleUsage.record("transit schedules", url = target.host + target.path)
            }
            val c = target.openConnection() as? HttpURLConnection ?: error("not an http address")
            c.connectTimeout = 15_000
            c.readTimeout = 30_000
            c.instanceFollowRedirects = false
            c.setRequestProperty("User-Agent", app.vela.core.VelaConfig.VELA_UA)
            if (range != null) c.setRequestProperty("Range", range)
            for ((k, v) in clientHeaders(target.host)) c.setRequestProperty(k, v)
            val next = redirectTarget(target, c.responseCode, c.getHeaderField("Location"))
            if (next == null) return c
            c.disconnect()
            if (++hops > MAX_REDIRECTS) error("too many redirects")
            target = next
        }
    }

    /** Entur (Norway) asks every client to name itself; a generic app identifier, no personal data. */
    internal const val ENTUR_CLIENT_NAME = "velamaps-android"

    /** Extra request headers for [host]: the `ET-Client-Name` header for Entur's hosts, none elsewhere. */
    internal fun clientHeaders(host: String): Map<String, String> =
        if (host.equals("entur.io", ignoreCase = true) || host.endsWith(".entur.io", ignoreCase = true))
            mapOf("ET-Client-Name" to ENTUR_CLIENT_NAME) else emptyMap()

    /** A non-200 answer; [retryAfterMs] is the 429's Retry-After (0 when none). Still an IllegalStateException with the old message. */
    internal class HttpError(val code: Int, val retryAfterMs: Long = 0L) : IllegalStateException("HTTP $code")

    /** Where a 301/302/303/307/308 [status] answer from [base] points, or null for any other answer
     *  or a target that is not http(s). */
    internal fun redirectTarget(base: URL, status: Int, location: String?): URL? {
        if (status != 301 && status != 302 && status != 303 && status != 307 && status != 308) return null
        if (location.isNullOrBlank()) return null
        val next = runCatching { URL(base, location.trim()) }.getOrNull() ?: return null
        return if (next.protocol == "http" || next.protocol == "https") next else null
    }

    /** The body, or an error when it is longer than [maxBytes] (checked on the header and while reading). */
    internal fun fetch(url: String, maxBytes: Int): ByteArray {
        val c = open(url)
        try {
            if (c.responseCode != 200) throw HttpError(c.responseCode, if (c.responseCode == 429) retryAfterMs(c.getHeaderField("Retry-After"), System.currentTimeMillis()) else 0L)
            if (c.contentLengthLong > maxBytes) error("response over $maxBytes bytes")
            return c.inputStream.use { readCapped(it, maxBytes) }
        } finally { c.disconnect() }
    }

    internal fun readCapped(input: java.io.InputStream, maxBytes: Int): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        val buf = ByteArray(16 * 1024)
        while (true) {
            val n = input.read(buf)
            if (n < 0) break
            if (out.size() + n > maxBytes) error("response over $maxBytes bytes")
            out.write(buf, 0, n)
        }
        return out.toByteArray()
    }

    internal fun fetchText(url: String): String = fetch(url, TRANSIT_MAX_BYTES).toString(Charsets.UTF_8)

    // ---- GTFS-Realtime (protobuf, decoded by hand: four messages, no library) ----

    private class Pb(val b: ByteArray, var i: Int, val end: Int) {
        fun more() = i < end
        fun varint(): Long {
            var r = 0L; var s = 0
            while (true) {
                if (i >= end) error("truncated")
                val c = b[i++].toInt() and 0xFF
                r = r or ((c and 0x7F).toLong() shl s)
                if (c < 0x80) return r
                s += 7
            }
        }
        /** A length that is not negative and fits in what is left of this message. */
        private fun len(): Int {
            val n = varint()
            if (n < 0 || n > end - i) error("bad length $n")
            return n.toInt()
        }
        private fun need(k: Int) { if (k > end - i) error("truncated") }
        fun skip(wt: Int) {
            when (wt) {
                0 -> varint()
                1 -> { need(8); i += 8 }
                2 -> { val n = len(); i += n } // len() moves i past the varint: read it before adding, never `i += len()`
                5 -> { need(4); i += 4 }
                else -> error("wire type $wt")
            }
        }
        fun sub(): Pb { val n = len(); val p = Pb(b, i, i + n); i += n; return p }
        fun str(): String { val n = len(); val s = String(b, i, n, Charsets.UTF_8); i += n; return s }
        fun f32(): Float {
            need(4)
            val v = (b[i].toInt() and 0xFF) or ((b[i + 1].toInt() and 0xFF) shl 8) or
                ((b[i + 2].toInt() and 0xFF) shl 16) or ((b[i + 3].toInt() and 0xFF) shl 24)
            i += 4
            return java.lang.Float.intBitsToFloat(v)
        }
    }

    /** FeedMessage -> (header timestamp, vehicle fixes). */
    internal fun parseVehicles(bytes: ByteArray): Pair<Long, List<Fix>> {
        val top = Pb(bytes, 0, bytes.size)
        var headerTs = 0L
        val out = ArrayList<Fix>()
        while (top.more()) {
            val k = top.varint().toInt(); val f = k ushr 3; val wt = k and 7
            when {
                f == 1 && wt == 2 -> { // FeedHeader
                    val h = top.sub()
                    while (h.more()) { val hk = h.varint().toInt(); if (hk ushr 3 == 3 && hk and 7 == 0) headerTs = h.varint() else h.skip(hk and 7) }
                }
                f == 2 && wt == 2 -> entity(top.sub())?.let { out += it }
                else -> top.skip(wt)
            }
        }
        return headerTs to out
    }

    private fun entity(p: Pb): Fix? {
        var entityId: String? = null
        var fix: Fix? = null
        var deleted = false
        while (p.more()) {
            val k = p.varint().toInt(); val f = k ushr 3; val wt = k and 7
            when {
                f == 1 && wt == 2 -> entityId = p.str()
                f == 2 && wt == 0 -> deleted = p.varint() != 0L // is_deleted: a differential feed's removal
                f == 4 && wt == 2 -> fix = vehicle(p.sub(), entityId)
                else -> p.skip(wt)
            }
        }
        if (deleted) return null
        return fix?.let { if (it.vehicleId.isEmpty()) it.copy(vehicleId = entityId.orEmpty()) else it }?.takeIf { it.vehicleId.isNotEmpty() }
    }

    private fun vehicle(p: Pb, entityId: String?): Fix? {
        var trip: String? = null; var route: String? = null
        var lat = Double.NaN; var lng = Double.NaN; var speed = Double.NaN; var bearing = Double.NaN
        var ts = 0L; var vid: String? = null
        while (p.more()) {
            val k = p.varint().toInt(); val f = k ushr 3; val wt = k and 7
            when {
                f == 1 && wt == 2 -> { // TripDescriptor
                    val t = p.sub()
                    while (t.more()) {
                        val tk = t.varint().toInt()
                        when {
                            tk ushr 3 == 1 && tk and 7 == 2 -> trip = t.str()
                            tk ushr 3 == 5 && tk and 7 == 2 -> route = t.str()
                            else -> t.skip(tk and 7)
                        }
                    }
                }
                f == 2 && wt == 2 -> { // Position
                    val q = p.sub()
                    while (q.more()) {
                        val qk = q.varint().toInt()
                        when {
                            qk ushr 3 == 1 && qk and 7 == 5 -> lat = q.f32().toDouble()
                            qk ushr 3 == 2 && qk and 7 == 5 -> lng = q.f32().toDouble()
                            qk ushr 3 == 5 && qk and 7 == 5 -> speed = q.f32().toDouble() // Position.speed, m/s
                            qk ushr 3 == 3 && qk and 7 == 5 -> bearing = q.f32().toDouble() // Position.bearing, degrees
                            else -> q.skip(qk and 7)
                        }
                    }
                }
                f == 5 && wt == 0 -> ts = p.varint()
                f == 8 && wt == 2 -> { // VehicleDescriptor
                    val v = p.sub()
                    while (v.more()) { val vk = v.varint().toInt(); if (vk ushr 3 == 1 && vk and 7 == 2) vid = v.str() else v.skip(vk and 7) }
                }
                else -> p.skip(wt)
            }
        }
        if (lat !in -90.0..90.0 || lng !in -180.0..180.0 || (lat == 0.0 && lng == 0.0)) return null // also NaN and infinity
        val hd = if (bearing.isFinite() && bearing in 0.0..360.0) bearing else Double.NaN
        return Fix(vid ?: entityId.orEmpty(), trip, route, lat, lng, ts, speed, hd)
    }

    /** A Retry-After header (whole seconds, or an HTTP date) as milliseconds from [nowMs]; 0 when absent or unreadable. */
    internal fun retryAfterMs(header: String?, nowMs: Long): Long {
        val v = header?.trim().orEmpty()
        if (v.isEmpty()) return 0L
        v.toLongOrNull()?.let { return (it.coerceIn(0L, 86_400L)) * 1000L }
        val date = runCatching {
            java.text.SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss zzz", java.util.Locale.US).parse(v)?.time
        }.getOrNull() ?: return 0L
        return (date - nowMs).coerceIn(0L, 86_400_000L)
    }
}
