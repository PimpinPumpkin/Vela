package app.vela.core.fuel

import app.vela.core.config.CalibrationStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.HttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

class FuelHttpRequest(val url: String, val headers: Map<String, String>, val jsonBody: String? = null)

/** [body] is null when the reply was not a 2xx or was too big to read. */
class FuelHttpReply(val status: Int, val body: String?)

/** The network seam: tests pass a fake. A null reply means the call failed at the socket. */
fun interface FuelHttp {
    suspend fun execute(req: FuelHttpRequest): FuelHttpReply?
}

/** Session cookies only (Cloudflare's bot-management cookie), kept in memory and gone with the process. */
internal class MemoryCookieJar : CookieJar {
    private val jar = HashMap<String, MutableList<Cookie>>()

    @Synchronized override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
        val list = jar.getOrPut(url.host) { ArrayList() }
        cookies.forEach { c -> list.removeAll { it.name == c.name && it.path == c.path }; list += c }
    }

    @Synchronized override fun loadForRequest(url: HttpUrl): List<Cookie> {
        val now = System.currentTimeMillis()
        val list = jar[url.host] ?: return emptyList()
        list.removeAll { it.expiresAt < now }
        return list.filter { it.matches(url) }
    }
}

/** OkHttp transport: cancelling the coroutine cancels the call; a body over [maxBytes] is dropped (status kept). */
class OkHttpFuelHttp(
    private val client: OkHttpClient = defaultClient(),
    private val maxBytes: Long = 1L * 1024 * 1024,
) : FuelHttp {
    override suspend fun execute(req: FuelHttpRequest): FuelHttpReply? = suspendCancellableCoroutine { cont ->
        val b = Request.Builder().url(req.url)
        req.headers.forEach { (k, v) -> b.header(k, v) }
        req.jsonBody?.let { b.post(it.toRequestBody("application/json".toMediaType())) }
        val call = client.newCall(b.build())
        cont.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) { if (cont.isActive) cont.resume(null) }
            override fun onResponse(call: Call, response: Response) {
                val reply = try {
                    response.use { r ->
                        val src = r.body?.source()
                        val text = if (src == null || !r.isSuccessful) null else {
                            src.request(maxBytes + 1)
                            if (src.buffer.size > maxBytes) null else src.readUtf8()
                        }
                        FuelHttpReply(r.code, text)
                    }
                } catch (e: IOException) {
                    null
                }
                if (cont.isActive) cont.resume(reply)
            }
        })
    }

    companion object {
        fun defaultClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(1500, TimeUnit.MILLISECONDS).readTimeout(2500, TimeUnit.MILLISECONDS)
            .callTimeout(3500, TimeUnit.MILLISECONDS).retryOnConnectionFailure(false)
            .cookieJar(MemoryCookieJar()).build()
    }
}

/** Results by ~1 km cell (0.009 degrees of latitude, longitude scaled by cos) for [ttlMs]. */
class FuelCellCache(
    private val clock: () -> Long = System::currentTimeMillis,
    private val ttlMs: Long = 15 * 60_000L,
    private val maxCells: Int = 64,
) {
    private class Entry(val at: Long, val stations: List<FuelStation>)
    private val map = LinkedHashMap<Pair<Long, Long>, Entry>()

    private fun cell(lat: Double, lng: Double): Pair<Long, Long> {
        val step = 0.009 / max(0.05, cos(Math.toRadians(lat)))
        return floor(lat / 0.009).toLong() to floor(lng / step).toLong()
    }

    @Synchronized fun get(lat: Double, lng: Double): List<FuelStation>? {
        val k = cell(lat, lng)
        val e = map[k] ?: return null
        if (clock() - e.at >= ttlMs) { map.remove(k); return null }
        return e.stations
    }

    @Synchronized fun put(lat: Double, lng: Double, stations: List<FuelStation>) {
        val now = clock()
        val k = cell(lat, lng)
        map.remove(k)
        map[k] = Entry(now, stations)
        map.entries.removeAll { now - it.value.at >= ttlMs }
        while (map.size > maxCells) map.remove(map.keys.first())
    }
}

/**
 * GasBuddy's prices of the stations around a point. Its page holds a form token (`window.gbcsrf`), which a
 * `POST /graphql` sends back in a header; the reply has about 20 stations. No account and no key. The token
 * is read once and again only after a 401 or 403. A 403, 429 or 503 stops the asking for [backoffBaseMs],
 * doubling up to an hour while it goes on. Only the point goes out. [stationsNear] never throws except
 * [CancellationException].
 */
class GasBuddyClient(
    private val http: FuelHttp = OkHttpFuelHttp(),
    private val clock: () -> Long = System::currentTimeMillis,
    private val timeoutMs: Long = 3000,
    private val backoffBaseMs: Long = 5 * 60_000L,
    private val cache: FuelCellCache = FuelCellCache(clock),
) {
    private sealed interface Outcome {
        class Ok(val stations: List<FuelStation>) : Outcome
        object Blocked : Outcome
        object Failed : Outcome
    }

    private val tokenLock = Mutex()
    @Volatile private var token: String? = null
    @Volatile private var backoffUntil = 0L
    @Volatile private var blockedRuns = 0

    /** True while a recent 403/429/503 keeps the client off the network. */
    val backingOff: Boolean get() = clock() < backoffUntil

    suspend fun stationsNear(lat: Double, lng: Double): List<FuelStation> {
        if (!lat.isFinite() || !lng.isFinite() || lat !in -90.0..90.0 || lng !in -180.0..180.0) return emptyList()
        if (!FuelRegion.covers(lat, lng)) return emptyList() // GasBuddy prices the US, Canada and Mexico only
        cache.get(lat, lng)?.let { return it }
        if (backingOff) return emptyList()
        val outcome = try {
            fetch(lat, lng)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Outcome.Failed
        }
        return when (outcome) {
            is Outcome.Ok -> {
                blockedRuns = 0
                cache.put(lat, lng, outcome.stations)
                outcome.stations
            }
            Outcome.Blocked -> {
                backoffUntil = clock() + min(backoffBaseMs shl min(blockedRuns, 4), 60 * 60_000L)
                blockedRuns++
                emptyList()
            }
            Outcome.Failed -> emptyList()
        }
    }

    private suspend fun call(req: FuelHttpRequest): FuelHttpReply? = withTimeoutOrNull(timeoutMs) { http.execute(req) }

    private fun blocked(status: Int) = status == 403 || status == 429 || status == 503

    /** The token, fetched when absent. [stale] is a token that was just refused: it is dropped unless someone already replaced it. */
    private suspend fun ensureToken(stale: String?): Pair<String?, Outcome?> = tokenLock.withLock {
        token?.let { if (it != stale) return@withLock it to null }
        token = null
        val r = call(FuelHttpRequest(PAGE_URL, pageHeaders()))
        when {
            r == null -> null to Outcome.Failed
            blocked(r.status) -> null to Outcome.Blocked
            r.status != 200 -> null to Outcome.Failed
            else -> {
                val t = TOKEN.find(r.body.orEmpty())?.groupValues?.get(1)
                token = t
                if (t != null) t to null else null to Outcome.Failed
            }
        }
    }

    private suspend fun fetch(lat: Double, lng: Double): Outcome {
        val (tok, bad) = ensureToken(null)
        if (tok == null) return bad ?: Outcome.Failed
        var reply = call(graphqlRequest(tok, lat, lng))
        if (reply != null && (reply.status == 401 || reply.status == 403)) {
            val (fresh, bad2) = ensureToken(tok)
            if (fresh == null) return bad2 ?: Outcome.Failed
            reply = call(graphqlRequest(fresh, lat, lng))
        }
        return when {
            reply == null -> Outcome.Failed
            reply.status == 401 || blocked(reply.status) -> Outcome.Blocked
            reply.status != 200 -> Outcome.Failed
            else -> reply.body?.let { GasBuddyParser.parse(it) }?.let { Outcome.Ok(it) } ?: Outcome.Failed
        }
    }

    private fun pageHeaders() = mapOf(
        "User-Agent" to CalibrationStore.latest.userAgent, "Accept-Language" to "en-US,en;q=0.9",
        "Accept" to "text/html,application/xhtml+xml;q=0.9,*/*;q=0.8",
    )

    internal fun graphqlRequest(tok: String, lat: Double, lng: Double): FuelHttpRequest {
        val body = buildJsonObject {
            put("operationName", "LocationBySearchTerm")
            put("variables", buildJsonObject {
                put("fuel", 1); put("lat", lat); put("lng", lng); put("maxAge", 0)
            })
            put("query", CalibrationStore.latest.gasBuddyQuery)
        }
        return FuelHttpRequest(
            GRAPHQL_URL,
            mapOf(
                "User-Agent" to CalibrationStore.latest.userAgent, "Accept-Language" to "en-US,en;q=0.9", "Accept" to "application/json",
                "Origin" to "https://www.gasbuddy.com", "Referer" to PAGE_URL,
                "apollo-require-preflight" to "true", "gbcsrf" to tok,
            ),
            body.toString(),
        )
    }

    companion object {
        const val PAGE_URL = "https://www.gasbuddy.com/home"
        const val GRAPHQL_URL = "https://www.gasbuddy.com/graphql"
        private val TOKEN = Regex("""window\.gbcsrf\s*=\s*"([^"]+)"""")
        const val DEFAULT_QUERY =
            "query LocationBySearchTerm(\$fuel:Int,\$lat:Float,\$lng:Float,\$maxAge:Int){locationBySearchTerm(lat:\$lat,lng:\$lng)" +
                "{stations(fuel:\$fuel lat:\$lat lng:\$lng maxAge:\$maxAge){count results{id name priceUnit latitude longitude " +
                "brands{name} address{line1 locality region postalCode country} " +
                "prices{fuelProduct longName credit{postedTime price formattedPrice} cash{postedTime price formattedPrice}}}}}}"
    }
}
