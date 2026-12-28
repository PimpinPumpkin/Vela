package app.vela.core.data

import app.vela.core.VelaConfig
import app.vela.core.hazard.EcccAlertsParser
import app.vela.core.hazard.EonetParser
import app.vela.core.hazard.GdacsParser
import app.vela.core.hazard.BmkgIndonesia
import app.vela.core.hazard.BomAustralia
import app.vela.core.hazard.SawsSouthAfrica
import app.vela.core.hazard.CwaTaiwan
import app.vela.core.hazard.GdacsWorld
import app.vela.core.hazard.Hazard
import app.vela.core.hazard.HazardKind
import app.vela.core.hazard.HazardPolicy
import app.vela.core.hazard.HazardSeverity
import app.vela.core.hazard.HazardSource
import app.vela.core.hazard.InmetBrazil
import app.vela.core.hazard.MeteoAlarmVis
import app.vela.core.hazard.WorldAdapter
import app.vela.core.hazard.WorldAlertFeeds
import app.vela.core.hazard.WorldAlertParser
import app.vela.core.hazard.WorldAlertRules
import app.vela.core.hazard.WorldFormat
import app.vela.core.hazard.NwsAlertsParser
import app.vela.core.hazard.NwsZoneQueries
import app.vela.core.model.LatLng
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.io.InputStream
import java.time.Instant
import java.time.ZoneOffset
import java.util.Locale
import java.util.concurrent.Callable
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

internal class CappedInputStream(
    private val delegate: InputStream,
    private val maxBytes: Long,
) : InputStream() {
    private var total = 0L

    override fun read(): Int {
        val b = delegate.read()
        if (b != -1 && ++total > maxBytes) throw IOException("Body exceeded cap of $maxBytes bytes")
        return b
    }

    override fun read(b: ByteArray, off: Int, len: Int): Int {
        val n = delegate.read(b, off, len)
        if (n > 0) {
            total += n
            if (total > maxBytes) throw IOException("Body exceeded cap of $maxBytes bytes")
        }
        return n
    }

    override fun close() = delegate.close()
}

object HazardClient {
    /** The last request that failed (address and reason), for the feed's pass log line; a diagnostic, not a state. */
    @Volatile var lastError: String? = null

    private const val CAP_3MB = 3L * 1024L * 1024L
    private const val CAP_6MB = 6L * 1024L * 1024L
    private const val CAP_16MB = 16L * 1024L * 1024L
    private const val CAP_24MB = 24L * 1024L * 1024L
    private const val CAP_1MB = 1L * 1024L * 1024L
    private const val CAP_200KB = 200L * 1024L

    private const val NWS_LIST_URL =
        "https://api.weather.gov/alerts/active?status=actual&message_type=alert,update&severity=Extreme,Severe,Moderate"
    private const val NWS_ZONE_SERVICE =
        "https://mapservices.weather.noaa.gov/static/rest/services/nws_reference_maps/nws_reference_map/MapServer/"
    private const val EONET_URL =
        "https://eonet.gsfc.nasa.gov/api/v3/events/geojson?status=open&days=7&category=wildfires,severeStorms,floods,volcanoes"

    private const val ECCC_BASE =
        "https://api.weather.gc.ca/collections/weather-alerts/items?f=json&limit=2000"

    /**
     * Environment Canada warnings and watches, one national list with no location. The service
     * filters by one alert type per request, so warnings and watches are two calls; national
     * winter warning payloads regularly exceed 4 MB, hence the large caps. A failed warnings request
     * is retried by bbox when [areas] are given; still failed means null, so watches alone never
     * replace a good snapshot. Failed watches leave the warnings showing.
     */
    fun fetchEccc(
        http: OkHttpClient,
        french: Boolean,
        nowMs: Long = System.currentTimeMillis(),
        areas: List<HazardPolicy.Box> = emptyList(),
    ): List<Hazard>? {
        val lang = if (french) "fr" else "en"
        var warnings = executeCapped(
            http, "$ECCC_BASE&lang=$lang&alert_type=warning",
            timeoutSec = 35L, capBytes = CAP_24MB, geoJsonAccept = false,
        ) { stream -> EcccAlertsParser.parseAlerts(stream, french, nowMs) }
        if (warnings == null && areas.isNotEmpty()) {
            val s = (areas.minOf { it.south } - 2.0).coerceAtLeast(41.0)
            val w = (areas.minOf { it.west } - 2.0).coerceAtLeast(-142.0)
            val n = (areas.maxOf { it.north } + 2.0).coerceAtMost(84.0)
            val e = (areas.maxOf { it.east } + 2.0).coerceAtMost(-51.0)
            val bbox = String.format(Locale.US, "%.2f,%.2f,%.2f,%.2f", w, s, e, n)
            warnings = executeCapped(
                http, "$ECCC_BASE&lang=$lang&alert_type=warning&bbox=$bbox",
                timeoutSec = 25L, capBytes = CAP_16MB, geoJsonAccept = false,
            ) { stream -> EcccAlertsParser.parseAlerts(stream, french, nowMs) }
        }
        if (warnings == null) return null
        val watches = executeCapped(
            http, "$ECCC_BASE&lang=$lang&alert_type=watch",
            timeoutSec = 30L, capBytes = CAP_16MB, geoJsonAccept = false,
        ) { stream -> EcccAlertsParser.parseAlerts(stream, french, nowMs) }
        return warnings + watches.orEmpty()
    }

    fun fetchNwsList(http: OkHttpClient, nowMs: Long = System.currentTimeMillis()): List<Hazard>? =
        executeCapped(http, NWS_LIST_URL, timeoutSec = 35L, capBytes = CAP_16MB, geoJsonAccept = true) { stream ->
            NwsAlertsParser.parseAlerts(stream, nowMs)
        }

    fun fetchNwsZone(http: OkHttpClient, zoneUrl: String): List<List<List<LatLng>>>? {
        val url = HazardPolicy.zoneUrlFor(zoneUrl)
        return executeCapped(http, url, timeoutSec = 10L, capBytes = CAP_200KB, geoJsonAccept = true) { stream ->
            NwsAlertsParser.parseZoneGeometry(stream)
        }
    }

    /**
     * The outlines of many NWS zones in as few requests as possible, read from the weather.gov map service the NWS
     * site itself draws its alert map from (every public forecast, fire, marine and county zone, generalized to about
     * 1 km). One request holds up to [ZONE_BATCH] zones; a single-zone request to api.weather.gov costs 70 KB each.
     * [zones] are as the alert spells them (URL or bare code). The result is keyed by [HazardPolicy.zoneKey]; a zone
     * the service does not know is simply absent, and null means the service failed.
     */
    fun fetchNwsZoneBatch(http: OkHttpClient, zones: List<String>): Map<String, List<List<List<LatLng>>>>? {
        val out = LinkedHashMap<String, List<List<List<LatLng>>>>()
        var failed = false
        for (q in NwsZoneQueries.plan(zones)) {
            val url = NWS_ZONE_SERVICE + q.layer + "/query?" + q.query
            val rows = executeCapped(http, url, timeoutSec = 25L, capBytes = CAP_3MB, geoJsonAccept = false) { stream ->
                NwsAlertsParser.parseZoneBatch(stream)
            }
            if (rows == null) {
                failed = true
                continue
            }
            for ((props, polys) in rows) {
                val key = q.keyOf(props) ?: continue
                // One zone can come back as several features (split counties): the parts are joined.
                if (polys.isNotEmpty()) out[key] = out[key].orEmpty() + polys
            }
        }
        return if (failed && out.isEmpty()) null else out
    }

    fun fetchNwsPoint(
        http: OkHttpClient,
        lat: Double,
        lng: Double,
        nowMs: Long = System.currentTimeMillis(),
    ): List<Hazard>? {
        val pt = String.format(Locale.US, "%.3f,%.3f", lat, lng)
        val url = "https://api.weather.gov/alerts/active?point=$pt"
        return executeCapped(http, url, timeoutSec = 20L, capBytes = CAP_3MB, geoJsonAccept = true) { stream ->
            NwsAlertsParser.parseAlerts(stream, nowMs)
        }
    }

    fun fetchGdacs(http: OkHttpClient, nowMs: Long = System.currentTimeMillis()): List<Hazard>? {
        val toDate = Instant.ofEpochMilli(nowMs).atZone(ZoneOffset.UTC).toLocalDate()
        val fromDate = toDate.minusDays(14)
        val url = "https://www.gdacs.org/gdacsapi/api/events/geteventlist/SEARCH" +
            "?eventlist=TC,FL,VO,EQ&alertlevel=Orange;Red&fromdate=$fromDate&todate=$toDate"
        return executeCapped(http, url, timeoutSec = 20L, capBytes = CAP_1MB, geoJsonAccept = false) { stream ->
            GdacsParser.parseEvents(stream)
        }
    }

    fun fetchGdacsGeometry(http: OkHttpClient, url: String, eventtype: String): List<List<List<LatLng>>>? =
        if (!url.startsWith(GdacsParser.GEOMETRY_PREFIX)) null else executeCapped(http, url, timeoutSec = 20L, capBytes = CAP_3MB, geoJsonAccept = false) { stream ->
            GdacsParser.parseGeometry(stream, eventtype)
        }

    fun fetchEonet(http: OkHttpClient): List<Hazard>? =
        executeCapped(http, EONET_URL, timeoutSec = 20L, capBytes = CAP_1MB, geoJsonAccept = false) { stream ->
            EonetParser.parseEvents(stream)
        }

    // Alert files never change under one address, so a file read once is not read again (bounded).
    private val capFileCache = ConcurrentHashMap<String, List<Hazard>>()
    @Volatile private var jmaAreas: String? = null
    @Volatile private var twOutlines: String? = null
    // A feed lists its history too, and a flood or a heat wave runs for days: the newest files of the last week are read.
    private const val RECENT_MS = 7L * 24 * 3_600_000L
    @Volatile private var worldGen = 0 // bumped by a toggle-off: a read that started before it writes no cache
    private const val MAX_DETAILS = 30
    private const val MAX_GDACS = 8
    private const val DETAIL_TTL_MS = 10L * 60_000L

    // MeteoAlarm area outlines never change under one area id, so they are read once; the warning text lives 10 minutes.
    private val visShapes = ConcurrentHashMap<String, List<List<List<LatLng>>>>()
    private val visDetails = ConcurrentHashMap<String, Pair<Long, List<MeteoAlarmVis.Detail>>>()

    private fun text(http: OkHttpClient, url: String, cap: Long, timeoutSec: Long = 25L): String? =
        executeCapped(http, url, timeoutSec = timeoutSec, capBytes = cap, geoJsonAccept = false) { s ->
            s.readBytes().toString(Charsets.UTF_8)
        }

    /** The raw body; a body that still carries the gzip magic after the HTTP layer (a server that forgot the header) is unpacked. */
    private fun bytes(http: OkHttpClient, url: String, cap: Long, timeoutSec: Long = 25L): ByteArray? {
        val raw = executeCapped(http, url, timeoutSec = timeoutSec, capBytes = cap, geoJsonAccept = false) { s -> s.readBytes() } ?: return null
        if (raw.size > 2 && raw[0] == 0x1f.toByte() && raw[1] == 0x8b.toByte()) {
            return runCatching { java.util.zip.GZIPInputStream(raw.inputStream()).use { CappedInputStream(it, 8_000_000L).readBytes() } }.getOrNull()
        }
        return raw
    }

    /**
     * One national feed of [WorldAlertFeeds] read into hazards (source CAP), flood-class warnings only; null when the
     * feed could not be read, so a failed pass never replaces a good list with an empty one.
     */
    fun fetchWorld(
        http: OkHttpClient,
        adapter: WorldAdapter,
        french: Boolean,
        nowMs: Long = System.currentTimeMillis(),
        areas: List<HazardPolicy.Box> = emptyList(),
    ): List<Hazard>? = runCatching { fetchWorldUnsafe(http, adapter, french, nowMs, areas) }
        .onFailure { lastError = adapter.id + ": " + it.javaClass.simpleName + " " + it.message?.take(100) }.getOrNull()

    /** Drops what the national feeds cached (the toggle is off): alert files, outlines and warning texts. */
    fun clearWorldCaches() {
        worldGen++
        capFileCache.clear()
        jmaAreas = null
        twOutlines = null
        visShapes.clear()
        visDetails.clear()
    }

    private fun fetchWorldUnsafe(http: OkHttpClient, adapter: WorldAdapter, french: Boolean, nowMs: Long, areas: List<HazardPolicy.Box>): List<Hazard>? {
        val all: List<Hazard>? = when (adapter.format) {
            WorldFormat.ECCC -> fetchEccc(http, false, nowMs, areas)?.map {
                it.copy(id = "ca-eccc:" + it.id, source = HazardSource.CAP, issuer = it.issuer ?: adapter.authority)
            }
            WorldFormat.METEOALARM_ATOM -> text(http, adapter.url, adapter.capBytes)
                ?.let { WorldAlertParser.parseMeteoAlarmAtom(it, adapter.authority, adapter.id, nowMs) }
            WorldFormat.DWD_WFS -> text(http, adapter.url, adapter.capBytes, 40L)?.let { WorldAlertParser.parseDwd(it, nowMs) }
            WorldFormat.VIC_GEOJSON -> text(http, adapter.url, adapter.capBytes)?.let { WorldAlertParser.parseVic(it, nowMs) }
            WorldFormat.METEOALARM_VIS -> fetchVis(http, adapter, nowMs, areas)
            WorldFormat.CWA_TW -> fetchCwa(http, adapter, nowMs)
            WorldFormat.GDACS -> fetchGdacsWorld(http, nowMs)
            WorldFormat.INMET_BR -> text(http, adapter.url, adapter.capBytes, 40L)?.let { InmetBrazil.parse(it, nowMs) }
            WorldFormat.JMA -> text(http, adapter.url, adapter.capBytes, 40L)?.let { raw ->
                val active = WorldAlertParser.parseJmaActive(raw, nowMs, WorldAlertParser.JMA_ALL)
                if (active.isEmpty()) emptyList() else {
                    // The outlines are fetched only when some area has a flood-class warning, then kept for the process.
                    val outlines = jmaAreas ?: text(http, WorldAlertFeeds.JMA_AREAS_URL, 1_000_000L)?.also { jmaAreas = it }
                    outlines?.let { WorldAlertParser.parseJma(active, it, nowMs, WorldAlertParser.JMA_ALL) }
                }
            }
            WorldFormat.CAP_LIST -> fetchCapList(http, adapter, nowMs)
            WorldFormat.BOM_AU -> fetchBom(http, adapter, nowMs, areas)
            WorldFormat.SAWS_ZA -> text(http, adapter.url, adapter.capBytes, 30L)?.let { SawsSouthAfrica.parse(it, nowMs) }
            WorldFormat.BMKG_ID -> {
                val inBox = areas.filter { a -> adapter.boxes.any { it.intersects(a.south, a.west, a.north, a.east) } }
                val box = if (inBox.isEmpty()) null else HazardPolicy.Box(
                    inBox.minOf { it.south }, inBox.minOf { it.west }, inBox.maxOf { it.north }, inBox.maxOf { it.east },
                )
                executeCapped(http, BmkgIndonesia.url(box, nowMs), timeoutSec = 40L, capBytes = 4_000_000L, geoJsonAccept = false, referer = BmkgIndonesia.REFERER, userAgent = BmkgIndonesia.USER_AGENT) { stream ->
                    BmkgIndonesia.parse(stream.readBytes().toString(Charsets.UTF_8), nowMs)
                }
            }
        }
        return all?.filter(WorldAlertRules::isShown)
    }


    // Every country of a Europe-wide view reads the same service at once: at most six requests to it in flight.
    private val visGate = java.util.concurrent.Semaphore(6)

    private fun <T> gated(call: () -> T): T {
        visGate.acquire()
        try {
            return call()
        } finally {
            visGate.release()
        }
    }

    // One small pool for every MeteoAlarm and GDACS read: a Europe-wide view must not start a thread pool per country.
    private val ioPool: java.util.concurrent.ExecutorService by lazy {
        Executors.newFixedThreadPool(6) { r -> Thread(r, "hazard-io").apply { isDaemon = true } }
    }

    /** Runs [work] over [items] on the shared pool, results in order; an item that throws gives null. */
    private fun <A, R> parallel(items: List<A>, work: (A) -> R?): List<R?> {
        if (items.isEmpty()) return emptyList()
        return ioPool.invokeAll(items.map { item -> Callable { runCatching { work(item) }.getOrNull() } })
            .map { f -> runCatching { f.get() }.getOrNull() }
    }

    /**
     * One MeteoAlarm country through the website's own map service: the active warnings by area, level and type, the
     * outlines from the vector tiles of the areas not seen before, and the warning texts for the areas that matter
     * most (the ones over the view, you or a route first, then the worst). Null when the country call fails, or when
     * tiles failed and nothing could be drawn (the earlier list stays then).
     */
    private fun fetchVis(http: OkHttpClient, adapter: WorldAdapter, nowMs: Long, areas: List<HazardPolicy.Box>): List<Hazard>? {
        val gen = worldGen
        val ref = MeteoAlarmVis.reference(nowMs)
        val regional = gated { text(http, MeteoAlarmVis.regionalUrl(adapter.code, ref), 3_000_000L, 40L) }?.let(MeteoAlarmVis::parseRegional) ?: return null
        if (regional.active.isEmpty()) return emptyList()
        val ids = regional.active.map { it.featureId }.toSet()
        if (visDetails.size > 3000) visDetails.entries.removeIf { it.value.first < nowMs - 6 * DETAIL_TTL_MS }
        if (visShapes.size > 4000) visShapes.clear()

        // What this pass builds from is copied first: a clear by another country or a toggle-off cannot take it away mid-build.
        val known = HashMap<String, List<List<List<LatLng>>>>()
        for (id in ids) visShapes[id]?.let { known[id] = it }
        val missing = ids.filter { it !in known && regional.areas[it] != null }.toSet()
        var tilesFailed = false
        if (missing.isNotEmpty()) {
            val all = MeteoAlarmVis.tilesFor(missing.mapNotNull { regional.areas[it] })
            val tiles = all.take(MeteoAlarmVis.MAX_TILES)
            val reads = parallel(tiles) { (x, y) ->
                gated { bytes(http, MeteoAlarmVis.tileUrl(MeteoAlarmVis.ZOOM, x, y, ref), 3_000_000L, 30L) }?.let { MeteoAlarmVis.shapesIn(it, x, y, missing) }
            }
            tilesFailed = reads.any { it == null }
            val fresh = HashMap<String, List<List<List<LatLng>>>>()
            for (m in reads) m?.forEach { (id, polys) -> fresh[id] = MeteoAlarmVis.richer(fresh[id], polys) }
            known.putAll(fresh)
            // Only a complete read is remembered: a failed tile or a country wider than the tile cap would pin a part outline.
            if (!tilesFailed && all.size <= MeteoAlarmVis.MAX_TILES && gen == worldGen) {
                for (id in missing) visShapes[id] = fresh[id].orEmpty()
            }
        }

        val wantDetails = regional.active
            .sortedWith(
                compareBy<MeteoAlarmVis.Active> { a ->
                    val b = regional.areas[a.featureId]
                    if (b != null && areas.any { it.intersects(b.south, b.west, b.north, b.east) }) 0 else 1
                }.thenBy { it.levelId }, // level 1 is Extreme: the worst first
            )
            .distinctBy { it.featureId }
            .filter { known[it.featureId]?.isNotEmpty() == true }
            .map { it.featureId }
            .filter { id -> (visDetails[id]?.first ?: 0L) < nowMs - DETAIL_TTL_MS }
            .take(MAX_DETAILS)
        val got = parallel(wantDetails) { id ->
            gated { text(http, MeteoAlarmVis.detailsUrl(id, ref), 200_000L, 15L) }?.let { id to (nowMs to MeteoAlarmVis.parseDetails(it)) }
        }
        val details = HashMap<String, Pair<Long, List<MeteoAlarmVis.Detail>>>()
        for (id in ids) visDetails[id]?.let { details[id] = it }
        for (g in got) if (g != null) {
            details[g.first] = g.second
            if (gen == worldGen) visDetails[g.first] = g.second
        }

        val built = MeteoAlarmVis.build(
            adapter.code, regional,
            shapes = { id -> known[id]?.takeIf { it.isNotEmpty() } },
            // A text older than three refresh windows is not attached: it may belong to an earlier warning of the same area.
            details = { id -> details[id]?.takeIf { it.first >= nowMs - 3 * DETAIL_TTL_MS }?.second.orEmpty() },
            nowMs = nowMs,
        )
        return if (built.isEmpty() && tilesFailed) null else built
    }

    /**
     * The global fallback for big events: GDACS tropical cyclones and floods at Orange or Red, each with the outline GDACS
     * publishes for it (a cyclone's cone, a flood's affected area). An event with no outline cannot say it covers you and is
     * left out; an outline request that failed makes the pass a failure, so a good earlier list is kept.
     */
    private fun fetchGdacsWorld(http: OkHttpClient, nowMs: Long): List<Hazard>? {
        // GDACS answers 204 with no body when no event is at Orange or Red: that is an empty list, not a failure.
        val to = Instant.ofEpochMilli(nowMs).atZone(ZoneOffset.UTC).toLocalDate()
        val body = text(
            http,
            "https://www.gdacs.org/gdacsapi/api/events/geteventlist/SEARCH?eventlist=TC,FL&alertlevel=Orange;Red&fromdate=${to.minusDays(14)}&todate=$to",
            CAP_1MB, 25L,
        ) ?: return null
        val events = (if (body.isBlank()) emptyList() else runCatching { GdacsParser.parseEvents(body) }.getOrNull() ?: return null)
            .filter { (it.kind == HazardKind.CYCLONE || it.kind == HazardKind.FLOOD) && it.severity.ordinal <= HazardSeverity.SEVERE.ordinal }
            .filter { it.polygons.isNotEmpty() || it.zoneIds.isNotEmpty() }
            .take(MAX_GDACS)
        val parts = parallel(events) { h ->
            (h.polygons.ifEmpty { null } ?: h.zoneIds.firstOrNull()?.let { fetchGdacsGeometry(http, it, if (h.kind == HazardKind.CYCLONE) "TC" else "FL") })
                ?.let { h to it }
        }
        if (parts.any { it == null }) return null
        return parts.mapNotNull { p -> p?.let { GdacsWorld.fromEvent(it.first, it.second) } }
    }

    /** CWA Taiwan: the county warning codes and bulletin of the warning page, on the open county outlines (read once). */
    private fun fetchCwa(http: OkHttpClient, adapter: WorldAdapter, nowMs: Long): List<Hazard>? {
        val gen = worldGen
        val active = text(http, adapter.url + "?_=$nowMs", 200_000L)?.let(CwaTaiwan::parseActive) ?: return null
        if (active.isEmpty()) return emptyList()
        val content = text(http, CwaTaiwan.CONTENT_URL + "?_=$nowMs", 800_000L)?.let(CwaTaiwan::parseContent).orEmpty()
        val outlines = twOutlines ?: run {
            val api = text(http, CwaTaiwan.BOUNDS_API, 100_000L) ?: return null
            val url = CwaTaiwan.shapeUrl(api) ?: run { lastError = "tw-cwa: no outline address in " + api.take(80); return null }
            text(http, url, 1_500_000L)?.also { if (gen == worldGen) twOutlines = it }
        } ?: return null
        return CwaTaiwan.build(active, content, outlines, nowMs)
    }

    /**
     * Australia: the Bureau's warning list, then the CAP file of each warning in a state the view, you or a route meets
     * (cached by warning id and issue time: a warning's file only changes with a new issue). Null when the list or every
     * file fails, so an earlier list stays.
     */
    private fun fetchBom(http: OkHttpClient, adapter: WorldAdapter, nowMs: Long, areas: List<HazardPolicy.Box>): List<Hazard>? {
        val items = BomAustralia.parseList(text(http, adapter.url, adapter.capBytes) ?: return null, nowMs)
        val wanted = items.filter { it ->
            areas.isEmpty() || it.states.isEmpty() || it.states.any { st ->
                val bx = BomAustralia.STATE_BOXES[st] ?: return@any true
                areas.any { a -> bx.intersects(a.south, a.west, a.north, a.east) }
            }
        }.take(60)
        if (wanted.isEmpty()) return emptyList()
        val gen = worldGen
        if (capFileCache.size > 300) capFileCache.clear()
        val done = parallel(wanted) { item ->
            val key = "bom:" + item.id + ":" + item.issued
            capFileCache[key] ?: gated { text(http, BomAustralia.capUrl(item.id), 300_000L, 20L) }?.let { xml ->
                BomAustralia.parse(xml, item, BomAustralia.outlines(BomAustralia.areaCodes(xml)), nowMs)
            }?.also { if (gen == worldGen) capFileCache[key] = it }
        }
        if (done.all { it == null }) return null
        return done.flatMap { it.orEmpty() }.filter { it.expiresMs == null || it.expiresMs >= nowMs }
    }

    private fun fetchCapList(http: OkHttpClient, adapter: WorldAdapter, nowMs: Long): List<Hazard>? {
        // Every hazard type: the newest alert files of the last two days (a feed lists its history too), end notices left out.
        val items = WorldAlertParser.parseFeedItems(text(http, adapter.url, adapter.capBytes) ?: return null)
            .filter { WorldAlertRules.isWarningText(it.title) }
            .filter { it.pubMs == null || it.pubMs >= nowMs - RECENT_MS }
            .filter { it.link.startsWith("https://") || it.link.startsWith("http://") }
            .sortedByDescending { it.pubMs ?: Long.MIN_VALUE }
            .take(adapter.maxFiles)
        val gen = worldGen
        if (items.isEmpty()) return emptyList()
        if (capFileCache.size > 300) capFileCache.clear()
        val pool = Executors.newFixedThreadPool(minOf(4, items.size))
        try {
            val jobs = items.map { item ->
                Callable {
                    // The pub time is part of the key: a feed that rewrites one file in place (Kuwait) must not serve the old text.
                    val key = item.link + "#" + (item.pubMs ?: 0L)
                    capFileCache[key] ?: text(http, item.link, 600_000L, 20L)
                        ?.let { raw ->
                            val outline = WorldAlertParser.outlineUrl(raw, item.link)?.let { text(http, it, 900_000L, 25L) }
                            WorldAlertParser.parseCap(if (outline != null) WorldAlertParser.withOutline(raw, outline) else raw, adapter.authority, adapter.id, nowMs)
                        }
                        ?.also { if (gen == worldGen) capFileCache[key] = it }
                }
            }
            val done = pool.invokeAll(jobs).map { f -> runCatching { f.get() }.getOrNull() }
            // Every alert file failed: the list is unknown, not empty, so a good earlier list is kept.
            if (done.all { it == null }) return null
            return done.flatMap { it.orEmpty() }.filter { it.expiresMs == null || it.expiresMs >= nowMs }
        } finally {
            pool.shutdownNow()
        }
    }

    /** [url] on the server the remote settings put in place of its own (`weatherWarningServers`, by host); null when they switched it off. */
    internal fun moved(url: String, servers: Map<String, String> = app.vela.core.config.CalibrationStore.latest.weatherWarningServers): String? {
        val host = url.substringAfter("://").substringBefore('/').substringBefore('?')
        val to = servers[host] ?: return url
        return if (to.isEmpty()) null else to + url.substringAfter("://").removePrefix(host)
    }

    private fun <T> executeCapped(
        base: OkHttpClient,
        url: String,
        timeoutSec: Long,
        capBytes: Long,
        geoJsonAccept: Boolean,
        referer: String? = null,
        userAgent: String = VelaConfig.VELA_UA,
        block: (InputStream) -> T,
    ): T? = runCatching {
        val address = moved(url) ?: return null
        val client = base.newBuilder()
            .callTimeout(timeoutSec, TimeUnit.SECONDS)
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(timeoutSec, TimeUnit.SECONDS)
            .build()
        val reqBuilder = Request.Builder()
            .url(address)
            .header("User-Agent", userAgent)
        if (geoJsonAccept) reqBuilder.header("Accept", "application/geo+json")
        if (referer != null) reqBuilder.header("Referer", referer)
        client.newCall(reqBuilder.build()).execute().use { resp ->
            if (!resp.isSuccessful) {
                lastError = "HTTP ${resp.code} " + url.substringBefore('?')
                return null
            }
            val body = resp.body ?: return null
            CappedInputStream(body.byteStream(), capBytes).use(block)
        }
    }.onFailure { lastError = url.substringBefore('?') + " " + it.javaClass.simpleName + ": " + it.message?.take(100) }.getOrNull()
}
