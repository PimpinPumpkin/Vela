package app.vela.core.indoor

import app.vela.core.VelaConfig
import app.vela.core.data.OpenServiceDials
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.net.URLEncoder
import java.util.concurrent.TimeUnit
import okhttp3.OkHttpClient
import okhttp3.Request

/** What one venue fetch came back with. */
sealed interface IndoorFetch {
    /** A successful parse: [venue] is null when nothing indoor-mappable encloses the point. */
    data class Done(val venue: IndoorVenue?) : IndoorFetch

    /** The mirrors failed or throttled. [retryAfterMs] is the server's own hint (429 `Retry-After`) when it gave one. */
    data class Failed(val retryAfterMs: Long? = null) : IndoorFetch

    /** The reply passed the per-request size cap, so it was not parsed. */
    object TooLarge : IndoorFetch
}

/** The seam [IndoorRepository] fetches through; tests supply their own. */
fun interface IndoorFetcher {
    fun fetch(lat: Double, lng: Double, countryCode: String?): IndoorFetch
}

/**
 * The single Overpass request that answers "what is indoors here": one query finds the enclosing
 * building / mall / terminal polygons and everything mapped inside them (rooms, corridors, level-tagged
 * shops and amenities, entrances, elevators, escalators, steps, toilets), geometry included.
 */
class OkHttpIndoorFetcher(
    private val http: OkHttpClient,
    private val maxBytes: Long = IndoorOverpass.MAX_BYTES,
    private val endpoints: () -> List<String> = { if (OpenServiceDials.overpassOff()) emptyList() else OpenServiceDials.overpassMirrors() },
    private val clock: () -> Long = System::currentTimeMillis,
) : IndoorFetcher {
    private val client: OkHttpClient by lazy {
        http.newBuilder()
            .callTimeout(35, TimeUnit.SECONDS)
            .connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .build()
    }

    override fun fetch(lat: Double, lng: Double, countryCode: String?): IndoorFetch {
        val q = IndoorOverpass.query(lat, lng)
        var retryAfter: Long? = null
        for (ep in endpoints()) {
            val url = "$ep?data=" + URLEncoder.encode(q, "UTF-8")
            val req = Request.Builder().url(url).header("User-Agent", VelaConfig.VELA_UA).build()
            try {
                client.newCall(req).execute().use { resp ->
                    val body = resp.body
                    when {
                        // Rate limited: stop at once instead of asking the next mirror, the caller backs off.
                        resp.code == 429 -> {
                            retryAfter = resp.header("Retry-After")?.trim()?.toLongOrNull()?.times(1000)
                            return IndoorFetch.Failed(retryAfter)
                        }
                        resp.isSuccessful && body != null -> {
                            val capped = CappedStream(body.byteStream(), maxBytes)
                            val parsed = IndoorParser.parseChecked(capped, lat, lng, countryCode)
                            // A 200 whose remark says the query died (memory, time) is a failed mirror, not "no venue";
                            // so is "no venue" from a mirror whose area database is months old.
                            val stale = parsed.venue == null && IndoorReplyCheck.isStale(parsed.areasBase, clock())
                            if (!IndoorReplyCheck.isFailure(parsed.remark) && !stale) return IndoorFetch.Done(parsed.venue)
                        }
                        // 502/503/504 or no body: the next mirror may answer
                    }
                }
            } catch (e: Exception) {
                // The decoder may wrap the cap's exception, so look through the cause chain.
                if (generateSequence<Throwable>(e) { it.cause }.any { it is TooLargeException }) return IndoorFetch.TooLarge
                // network, timeout or a parse error on this mirror: try the next one
            }
        }
        return IndoorFetch.Failed(retryAfter)
    }
}

internal class TooLargeException : IOException("indoor reply over the size cap")

/** Counts the decoded bytes and throws [TooLargeException] past [max], so a runaway reply stops mid-stream. */
internal class CappedStream(src: InputStream, private val max: Long) : FilterInputStream(src) {
    private var seen = 0L
    private fun add(n: Int) {
        if (n > 0) { seen += n; if (seen > max) throw TooLargeException() }
    }
    override fun read(): Int = super.read().also { if (it >= 0) add(1) }
    override fun read(b: ByteArray, off: Int, len: Int): Int = super.read(b, off, len).also { add(it) }
}

object IndoorOverpass {
    /** Per-request cap on the decoded reply: a big airport terminal is a few hundred KB of geometry. */
    const val MAX_BYTES = 3_000_000L

    /** Overpass's working-memory ceiling for one query. A big station complex needs more than 30 MB
     *  (it answered "ran out of memory" with no elements); 100 MB is accepted by the public mirrors and the
     *  replies stay far below it (largest measured venue reply: 678 KB). */
    const val MAX_QUERY_BYTES = 100_000_000L

    /** Hard cap on the contents elements one reply may hold (the candidate polygons are printed first, uncapped). */
    const val MAX_ELEMENTS = 4000

    private const val NOT_A_VENUE = "house|detached|semidetached_house|terrace|garage|garages|shed|roof|carport|hut|" +
        "cabin|static_caravan|bungalow|farm_auxiliary|greenhouse|barn|stable|service|ruins"
    private const val FURNITURE = "bench|waste_basket|waste_disposal|bicycle_parking|parking_space|parking|recycling|" +
        "shelter|vending_machine|drinking_water|telephone|clock"

    /** The Overpass QL for the venue enclosing ([lat], [lng]). `out geom` for the polygons first so the
     *  element cap can never cut the building ring off. */
    fun query(lat: Double, lng: Double): String {
        // Only when no venue polygon encloses the point (`.p` empty): stations, terminals and malls within
        // IndoorParser.NEAR_M, so a camera over a station's roofed tracks still finds the station.
        val none = "(if:p.count(ways)+p.count(relations)==0)"
        val r = "around:${IndoorParser.NEAR_M.toInt()},$lat,$lng"
        return "[out:json][timeout:25][maxsize:$MAX_QUERY_BYTES];" +
            "is_in($lat,$lng)->.a;" +
            "(way(pivot.a)[\"building\"][\"building\"!~\"^($NOT_A_VENUE)$\"];" +
            "rel(pivot.a)[\"building\"][\"building\"!~\"^($NOT_A_VENUE)$\"];" +
            "way(pivot.a)[\"shop\"=\"mall\"];rel(pivot.a)[\"shop\"=\"mall\"];" +
            "way(pivot.a)[\"aeroway\"=\"terminal\"];rel(pivot.a)[\"aeroway\"=\"terminal\"];)->.p;" +
            "(way($r)[\"building\"~\"^(train_station|transportation)$\"]$none;" +
            "rel($r)[\"building\"~\"^(train_station|transportation)$\"]$none;" +
            "way($r)[\"shop\"=\"mall\"]$none;rel($r)[\"shop\"=\"mall\"]$none;" +
            "way($r)[\"aeroway\"=\"terminal\"]$none;rel($r)[\"aeroway\"=\"terminal\"]$none;)->.n;" +
            "(.p;.n;)->.v;" +
            ".v out geom;" +
            ".v map_to_area->.va;" +
            "(nwr(area.va)[\"indoor\"];" +
            "nwr(area.va)[\"highway\"~\"^(elevator|steps|corridor)\$\"][\"level\"];" +
            "nwr(area.va)[\"shop\"];" +
            "nwr(area.va)[\"amenity\"][\"amenity\"!~\"^($FURNITURE)\$\"];" +
            "nwr(area.va)[\"railway\"=\"platform\"][\"level\"];" +
            "nwr(area.va)[\"tourism\"=\"information\"][\"information\"~\"^(office|visitor_centre)\$\"];" +
            "nwr(area.va)[\"entrance\"];node(w.v)[\"entrance\"];);" +
            "out geom $MAX_ELEMENTS;"
    }
}
