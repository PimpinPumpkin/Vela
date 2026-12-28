package app.vela.core.data.transit

import app.vela.core.VelaConfig
import app.vela.core.config.CalibrationStore
import app.vela.core.data.transit.ServiceAlerts.Alert
import app.vela.core.data.transit.ServiceAlerts.Selector
import app.vela.core.model.LatLng
import app.vela.core.net.GoogleUsage
import app.vela.core.net.PlainStream
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.InputStream

/**
 * Which service alerts apply to a stop page. Pure. An alert applies when one of its selectors matches in full: a selector with
 * a route and a stop means "this line at this stop". Some agencies name a route by its short name ("93") where the schedule's id
 * is "93-20800", or the agency by its name, so an id the schedule does not know falls back to the name. An agency the schedule
 * knows neither way (the New York subway's "MTASBWY" for "MTA NYCT") says nothing where a route or a stop is named too.
 */
internal object AlertMatcher {
    /** The stop page as the schedule knows it. */
    class Stop(val stopIds: Set<String>, val lines: List<Line>)
    class Line(val routeIds: Set<String>, val names: Set<String>, val types: Set<Int>, val agencies: Set<String>)

    fun stopOf(index: GtfsIndex, stopIds: Set<String>, labels: List<String>): Stop = Stop(stopIds, labels.ifEmpty { listOf("") }.map { lineOf(index, it) })

    fun lineOf(index: GtfsIndex, label: String): Line {
        val only = index.agencies.singleOrNull()
        val routes = index.routesNamed(label)
        val agencies = routes.flatMap { listOfNotNull(it.agencyId, index.agencyName(it.agencyId)) } + listOfNotNull(only?.id, only?.name)
        return Line(
            routes.mapTo(HashSet()) { it.id },
            (routes.map { it.shortName } + label).map(GtfsIndex::norm).filter { it.isNotEmpty() }.toSet(),
            routes.mapNotNull { it.type }.toSet(),
            agencies.map(GtfsIndex::norm).toSet(),
        )
    }

    /** The alerts in force at [nowSec] on a whole line, at any of its stops. With [named] only those that name the line itself and no stop. */
    fun ofLine(alerts: List<Alert>, line: Line, index: GtfsIndex, nowSec: Long, named: Boolean = false): List<Alert> {
        val anywhere = Stop(emptySet(), listOf(line))
        return alerts.filter { it.activeAt(nowSec) }
            .mapNotNull { a ->
                a.selectors.mapNotNull { s ->
                    if (named && (s.routeId == null || s.stopId != null)) null
                    else if (s.stopId != null && s.routeId == null) null
                    else reach(s.copy(stopId = null), anywhere, line, index)
                }.minOrNull()?.let { a to it }
            }
            .sortedBy { it.second }.map { it.first }.distinctBy { it.header to it.body }
    }

    /** How close an alert is to the stop: 0 names the stop, 1 its line, 2 the whole agency; null when [sel] is about something else. */
    private fun reach(sel: Selector, stop: Stop, line: Line, index: GtfsIndex): Int? {
        if (sel.tripId != null) return null // one run of a line says nothing about the stop
        if (sel.agencyId != null && GtfsIndex.norm(sel.agencyId) !in line.agencies &&
            (index.hasAgency(sel.agencyId) || (sel.routeId == null && sel.stopId == null))
        ) return null
        if (sel.routeType != null && sel.routeType !in line.types) return null
        if (sel.routeId != null && sel.routeId !in line.routeIds && (index.hasRoute(sel.routeId) || GtfsIndex.norm(sel.routeId) !in line.names)) return null
        if (sel.stopId != null && sel.stopId !in stop.stopIds) return null
        return if (sel.stopId != null) 0 else if (sel.routeId != null || sel.routeType != null) 1 else 2
    }

    /** The alerts in force at [nowSec] that apply to [stop], the ones that name it first. */
    fun match(alerts: List<Alert>, stop: Stop, index: GtfsIndex, nowSec: Long): List<Alert> = alerts
        .filter { it.activeAt(nowSec) }
        .mapNotNull { a -> a.selectors.flatMap { s -> stop.lines.mapNotNull { reach(s, stop, it, index) } }.minOrNull()?.let { a to it } }
        .sortedBy { it.second }.map { it.first }.distinctBy { it.header to it.body }
}

/**
 * The service alerts of a stop, a line, a trip and a map view (SPEC 8, Service alerts): the alert feeds whose service area holds the stop ([AlertFeeds]), and
 * for a feed with an alert in force its schedule's small tables, which turn the page's lines and place into the feed's own ids. A feed
 * whose schedule does not know the stop gives nothing, so agencies whose areas overlap never lend each other alerts.
 *
 * Blocking. A feed is asked at most every [TTL_MS], a schedule once a day; a failed one is left alone for [RETRY_MS].
 */
class StopAlerts(
    private val feeds: List<AlertFeeds.Feed> = AlertFeeds.shipped,
    private val clock: () -> Long = System::currentTimeMillis,
    /** The remote settings' addresses by feed id (SPEC 11). */
    private val moved: () -> Map<String, String> = { CalibrationStore.latest.transitAlertFeeds },
    private val feedBytes: (String) -> ByteArray,
    private val schedule: (String) -> GtfsIndex,
    /** The last bytes of a feed that is read from its end ([AlertFeeds.Feed.tail]). */
    private val feedEnd: (String, Int) -> ByteArray = { url, _ -> feedBytes(url) },
) {
    constructor(http: OkHttpClient) : this(
        feedBytes = { url -> AlertHttp(http).bytes(url) },
        schedule = { url -> GtfsZipTables.index(url, AlertHttp(http)) },
        feedEnd = { url, n -> AlertHttp(http).range(url, "-$n", n).second },
    )

    private class Kept<T : Any>(val value: T?, val at: Long)

    private val alerts = HashMap<String, Kept<List<Alert>>>()
    private val schedules = HashMap<String, Kept<GtfsIndex>>()

    /** The alerts for the stop called [name] at [lat], [lng] where the lines [labels] call, texts in [language]. [googleOff] leaves out schedules kept on Google's storage, and with them their feeds. */
    fun at(lat: Double, lng: Double, name: String?, labels: List<String>, language: String, googleOff: Boolean, atSec: Long = clock() / 1000): List<Alert> =
        ready(AlertFeeds.at(lat, lng, feeds, moved()), language, googleOff, atSec).flatMap { (inForce, index) ->
            val ids = index.stopsAt(name, lat, lng)
            if (ids.isEmpty()) emptyList() else AlertMatcher.match(inForce, AlertMatcher.stopOf(index, ids, labels), index, atSec)
        }

    /** The alerts on the line [label] anywhere along it, looked at from a stop of it at [lat], [lng]. */
    fun line(lat: Double, lng: Double, label: String, language: String, googleOff: Boolean, atSec: Long = clock() / 1000): List<Alert> =
        ready(AlertFeeds.at(lat, lng, feeds, moved()), language, googleOff, atSec).flatMap { (inForce, index) ->
            if (index.routesNamed(label).isEmpty()) emptyList() else AlertMatcher.ofLine(inForce, AlertMatcher.lineOf(index, label), index, atSec)
        }.distinctBy { it.header to it.body }

    /** A sign for the map: the stop or the line ([line]) called [title], where it stands and its alerts. */
    data class OnMap(val id: String, val title: String, val line: Boolean, val lat: Double, val lng: Double, val alerts: List<Alert>)

    /** The alerts that name a stop in the view, and those that name a whole line of [lines] (its label and where its sign goes). Nothing for a view over a degree wide. */
    fun onMap(south: Double, west: Double, north: Double, east: Double, lines: Map<String, LatLng>, language: String, googleOff: Boolean): List<OnMap> {
        if (north - south > MAX_VIEW_DEG || east - west > MAX_VIEW_DEG) return emptyList()
        val now = clock() / 1000
        val out = LinkedHashMap<String, OnMap>()
        fun add(id: String, title: String, line: Boolean, lat: Double, lng: Double, a: Alert) {
            val was = out[id]
            out[id] = was?.copy(alerts = (was.alerts + a).distinctBy { it.header to it.body }) ?: OnMap(id, title, line, lat, lng, listOf(a))
        }
        for ((inForce, index) in ready(AlertFeeds.meeting(south, west, north, east, feeds, moved()), language, googleOff, now)) {
            // One pass over the schedule's stops for every stop the alerts name.
            index.find(inForce.flatMap { a -> a.selectors.mapNotNull { it.stopId } })
            for (a in inForce) for (sel in a.selectors) {
                val st = sel.stopId?.takeIf { sel.tripId == null }?.let(index::stop) ?: continue
                if (st.lat in south..north && st.lng in west..east && out.size < MAX_SIGNS) add("s|" + st.id, st.name, false, st.lat, st.lng, a)
            }
            for ((label, at) in lines) {
                if (index.routesNamed(label).isEmpty()) continue
                AlertMatcher.ofLine(inForce, AlertMatcher.lineOf(index, label), index, now, named = true).forEach { add("l|$label", label, true, at.lat, at.lng, it) }
            }
        }
        return out.values.toList()
    }

    /** The first [MAX_FEEDS] of [of] with an alert in force at [atSec], each with its schedule. */
    private fun ready(of: List<AlertFeeds.Feed>, language: String, googleOff: Boolean, atSec: Long): List<Pair<List<Alert>, GtfsIndex>> =
        of.filter { it.scheduleUrl.isNotEmpty() && !(googleOff && onGoogle(it.scheduleUrl)) }.take(MAX_FEEDS).mapNotNull { f ->
            val inForce = kept(alerts, f.url + "|" + language, TTL_MS) {
                val message = if (f.tail > 0) checkNotNull(ServiceAlerts.wholeEnd(feedEnd(f.url, f.tail))) { "no whole entity" } else feedBytes(f.url)
                ServiceAlerts.parse(message, language)
            }.orEmpty().filter { it.activeAt(atSec) }
            if (inForce.isEmpty()) return@mapNotNull null
            inForce to (kept(schedules, f.scheduleUrl, DAY_MS) { schedule(f.scheduleUrl) } ?: return@mapNotNull null)
        }

    private fun <T : Any> kept(map: HashMap<String, Kept<T>>, key: String, ttlMs: Long, load: () -> T): T? {
        synchronized(map) { map[key] }?.let { if (clock() - it.at < (if (it.value != null) ttlMs else RETRY_MS)) return it.value }
        val v = runCatching(load).getOrNull()
        synchronized(map) {
            map.entries.removeIf { clock() - it.value.at > DAY_MS }
            map[key] = Kept(v, clock())
        }
        return v
    }

    companion object {
        const val TTL_MS = 3 * 60_000L
        const val RETRY_MS = 10 * 60_000L
        const val DAY_MS = 24 * 3_600_000L
        /** The most feeds asked for one stop, the smallest service areas first. */
        const val MAX_FEEDS = 3
        private const val MAX_VIEW_DEG = 1.0
        private const val MAX_SIGNS = 300

        internal fun onGoogle(url: String): Boolean = url.toHttpUrlOrNull()?.let { GoogleUsage.isGoogle(it.host) } == true
    }
}

/** Downloads for [StopAlerts], under Vela's own name and with a size limit. Throws on any failure. */
internal class AlertHttp(private val http: OkHttpClient) : GtfsZipTables.Source {
    private fun open(url: String, range: String? = null) = http.newCall(
        // Past the Google transport, which reads a whole body into memory: these are read as they come.
        Request.Builder().url(url).header("User-Agent", VelaConfig.VELA_UA).tag(PlainStream::class.java, PlainStream)
            .apply {
                if (range != null) {
                    header("Range", range)
                    // Ask for raw bytes: a server that compresses a range reply sends the tail of the gzip stream, which cannot be unpacked.
                    header("Accept-Encoding", "identity")
                    // And its own connection each time: download.gtfs.de answers 403 after a few range requests on one connection.
                    header("Connection", "close")
                }
            }.build(),
    ).execute()

    override fun version(url: String): String? = http.newCall(
        Request.Builder().url(url).head().header("User-Agent", VelaConfig.VELA_UA).tag(PlainStream::class.java, PlainStream).build(),
    ).execute().use { r -> if (r.isSuccessful) r.header("ETag") ?: r.header("Last-Modified") else null }

    fun bytes(url: String, max: Int = 6 * 1024 * 1024): ByteArray = open(url).use { r ->
        check(r.isSuccessful) { "HTTP ${r.code}" }
        checkNotNull(GtfsIndex.atMost(r.body!!.byteStream(), max)) { "over $max bytes" }
    }

    override fun range(url: String, range: String, max: Int): Pair<Long, ByteArray> = open(url, "bytes=$range").use { r ->
        check(r.code == 206) { "the server ignores ranges" }
        val total = r.header("Content-Range")?.substringAfter('/')?.trim()?.toLongOrNull() ?: error("no size")
        total to checkNotNull(GtfsIndex.atMost(r.body!!.byteStream(), max)) { "over $max bytes" }
    }

    override fun stream(url: String): InputStream {
        val r = open(url)
        if (!r.isSuccessful) { r.close(); error("HTTP ${r.code}") }
        return r.body!!.byteStream()
    }
}
