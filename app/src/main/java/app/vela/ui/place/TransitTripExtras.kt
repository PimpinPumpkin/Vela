package app.vela.ui.place

import android.content.Context
import app.vela.core.data.LowDataMode
import app.vela.core.data.transit.FeedCatalog
import app.vela.core.data.transit.GtfsRtOccupancy
import app.vela.core.data.transit.Transitous
import app.vela.core.data.transit.TransitExtrasParser
import app.vela.core.model.LatLng
import app.vela.core.model.TransitCrowding
import app.vela.core.model.TransitExtras
import app.vela.core.model.TransitItinerary
import java.io.File
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request

/**
 * What the trip page shows beyond the timeline, from the non-Google sources, fetched once per trip page and
 * cached for [TTL_MS]: the fare and service alerts out of one Transitous plan request (skipped when the trip
 * itself came from Transitous and already carries them), and, only for a ride about to leave or under way,
 * the occupancy of its vehicle out of the area's GTFS-Realtime VehiclePositions feed (a second request, made
 * only where the Mobility Database's list has a keyless feed for the boarding stop). Every failure is silent: the page then shows what Google gave it.
 */
internal object TransitTripExtrasLoader {
    private const val TTL_MS = 120_000L
    private const val FEED_MAX_BYTES = 3 * 1024 * 1024
    private const val OCCUPANCY_LEAD_MS = 45 * 60_000L
    private const val CATALOG_URL = "https://share.mobilitydata.org/catalogs-csv"
    private const val CATALOG_TTL_MS = 7 * 24 * 3600 * 1000L
    private const val CATALOG_MAX_BYTES = 8 * 1024 * 1024

    private val http: OkHttpClient by lazy { OkHttpClient.Builder().callTimeout(12, TimeUnit.SECONDS).build() }
    private class Hit(val atMs: Long, val extras: TransitExtras?)
    private val cache = HashMap<String, Hit>()

    /** Cache key of a trip: its lines and boarding clocks. */
    internal fun keyOf(t: TransitItinerary): String =
        t.steps.joinToString("|") { (it.line?.name ?: "w") + "@" + (it.boardStop?.timeText ?: it.departText ?: "") } + "#" + (t.departureEpochSec ?: 0L)

    suspend fun load(context: Context, t: TransitItinerary, nowMs: Long = System.currentTimeMillis()): TransitExtras? {
        if (t.steps.none { it.line != null } || LowDataMode.enabled) return t.extras
        val key = keyOf(t)
        synchronized(cache) { cache[key]?.takeIf { nowMs - it.atMs < TTL_MS } }?.let { return it.extras }
        val out = withContext(Dispatchers.IO) { runCatching { build(context, t, nowMs) }.getOrNull() }
        synchronized(cache) { cache[key] = Hit(nowMs, out); if (cache.size > 24) cache.keys.firstOrNull()?.let { cache.remove(it) } }
        return out
    }

    private fun build(context: Context, t: TransitItinerary, nowMs: Long): TransitExtras? {
        // 1. Fare and alerts: the trip's own (Transitous-sourced), else the matching plan itinerary.
        var base = t.extras
        var tripIds: List<String?> = t.steps.filter { it.line != null }.map { it.tripId }
        if (base == null || tripIds.all { it == null }) {
            val plans = planAround(t)
            val m = plans?.let { TransitExtrasParser.match(it, t) }
            if (m != null) {
                base = base ?: m.extras
                tripIds = m.steps.filter { it.line != null }.map { it.tripId }
            }
        }
        // 2. Occupancy, per ride, only for vehicles that are running or about to.
        val crowding = occupancy(context, t, tripIds, nowMs)
        if (base == null && crowding.all { it == null }) return null
        return (base ?: TransitExtras()).copy(crowding = if (crowding.all { it == null }) emptyList() else crowding)
    }

    /** The Mobility Database's list of transit feeds (about 0.3 MB), kept for a week; an old copy serves while a new one fails. */
    private fun catalog(context: Context): File? {
        val file = File(context.filesDir, "transit_feeds.csv")
        if (!file.exists() || System.currentTimeMillis() - file.lastModified() > CATALOG_TTL_MS) runCatching {
            http.newCall(Request.Builder().url(CATALOG_URL).header("User-Agent", app.vela.core.VelaConfig.VELA_UA).build()).execute().use { r ->
                val body = r.body?.takeIf { r.isSuccessful }?.bytes()?.takeIf { it.size in 10_000..CATALOG_MAX_BYTES } ?: return@use
                val part = File(context.filesDir, "transit_feeds.part")
                part.writeBytes(body)
                part.renameTo(file)
            }
        }
        return file.takeIf { it.exists() }
    }

    private fun endpoints(t: TransitItinerary): Pair<LatLng, LatLng>? {
        val o = t.steps.firstNotNullOfOrNull { it.walkFrom ?: it.boardStop?.location }
        val d = t.steps.asReversed().firstNotNullOfOrNull { it.walkTo ?: it.alightStop?.location }
        return if (o != null && d != null) o to d else null
    }

    private fun planAround(t: TransitItinerary): List<TransitItinerary>? {
        val (o, d) = endpoints(t) ?: return null
        val at = t.departureEpochSec
        return Transitous.plan(http, o, d, timeMode = if (at != null) 1 else 0, timeEpochSec = at, max = 6).takeIf { it.isNotEmpty() }
    }

    /** The occupancy of each ride, null where no feed, no vehicle or no field says. */
    private fun occupancy(context: Context, t: TransitItinerary, tripIds: List<String?>, nowMs: Long): List<TransitCrowding?> {
        val rides = t.steps.filter { it.line != null }
        if (rides.isEmpty() || tripIds.size != rides.size || tripIds.all { it == null }) return emptyList()
        val boardAt = rides.firstOrNull()?.boardStop?.timeText ?: rides.first().departText
        // The boarding clock is the stop's own, so "now" is the stop's clock too (the phone may sit in another zone).
        val stopZone = rides.first().boardStop?.location?.let { app.vela.core.util.PlaceZones.zoneFor(null, it.lat, it.lng) }
        val minsNow = (stopZone?.localDateTime(System.currentTimeMillis())?.toLocalTime() ?: java.time.LocalTime.now()).let { it.hour * 60 + it.minute }
        val boardMin = clockMinutes(boardAt) ?: return emptyList()
        val lead = ((boardMin - minsNow + 1440) % 1440) * 60_000L
        if (lead > OCCUPANCY_LEAD_MS) return emptyList() // not running yet: a vehicle on another run says nothing
        val at = rides.first().boardStop?.location ?: return emptyList()
        val file = catalog(context) ?: return emptyList()
        val entries = runCatching { FeedCatalog.parse(file.readText(Charsets.UTF_8)) }.getOrDefault(emptyList())
        val feed = entries.filter { at.lat in it.south..it.north && at.lng in it.west..it.east }
            .minByOrNull { (it.north - it.south) * (it.east - it.west) } ?: return emptyList()
        val bytes = http.newCall(Request.Builder().url(feed.vehiclesUrl).header("User-Agent", app.vela.core.VelaConfig.VELA_UA).build()).execute().use { r ->
            if (!r.isSuccessful) return emptyList()
            val out = java.io.ByteArrayOutputStream()
            val buf = ByteArray(8192)
            r.body?.byteStream()?.use { s ->
                while (true) {
                    val n = s.read(buf)
                    if (n < 0) break
                    out.write(buf, 0, n)
                    if (out.size() > FEED_MAX_BYTES) return emptyList() // a bigger live feed is skipped, like the vehicle layer's
                }
            } ?: return emptyList()
            out.toByteArray()
        }
        val vehicles = GtfsRtOccupancy.parse(bytes)
        val nowSec = nowMs / 1000
        return tripIds.map { id -> id?.let { GtfsRtOccupancy.crowdingFor(vehicles, it, nowSec) } }
    }
}
