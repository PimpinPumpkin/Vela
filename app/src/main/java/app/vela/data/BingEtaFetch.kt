package app.vela.data

import app.vela.core.config.CalibrationStore
import app.vela.core.data.BingEta
import app.vela.core.data.EtaTimes
import app.vela.core.model.LatLng
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit

/**
 * Bing's drive time with and without traffic (see [BingEta]), zero Google requests. The page key
 * is kept in memory only, read again after a 401 or 403 and never more than once an hour, and
 * never logged. Null on any failure.
 */
object BingEtaFetch {
    private val http: OkHttpClient by lazy {
        OkHttpClient.Builder().addInterceptor(app.vela.core.net.NetHealth.interceptor)
            .callTimeout(4, TimeUnit.SECONDS).build()
    }
    private val mutex = Mutex()
    @Volatile private var key: String? = null
    private var lastKeyFetchMs: Long? = null

    suspend fun eta(origin: LatLng, dest: LatLng): EtaTimes? = trip(origin, dest)?.first

    /** [eta] with the route's road meters (for matching the reply to one of our own routes). */
    suspend fun trip(origin: LatLng, dest: LatLng): Pair<EtaTimes, Double?>? = withContext(Dispatchers.IO) {
        val first = key ?: keyLocked() ?: return@withContext null
        var (status, body) = route(origin, dest, first)
        if (status == 401 || status == 403) {
            key = null
            val next = keyLocked() ?: return@withContext null
            val again = route(origin, dest, next)
            status = again.first; body = again.second
        }
        body?.takeIf { status == 200 }?.let(BingEta::parseTrip)
    }

    private suspend fun keyLocked(): String? = mutex.withLock {
        key?.let { return it }
        val now = System.currentTimeMillis()
        if (!BingEta.mayFetchKey(now, lastKeyFetchMs)) return null
        lastKeyFetchMs = now
        val html = runCatching {
            http.newCall(Request.Builder().url(BingEta.PAGE_URL).header("User-Agent", CalibrationStore.latest.userAgent).build())
                .execute().use { if (it.isSuccessful) it.body?.string() else null }
        }.getOrNull() ?: return null
        BingEta.parseKey(html)?.also { key = it }
    }

    private fun route(o: LatLng, d: LatLng, k: String): Pair<Int, String?> = runCatching {
        http.newCall(
            Request.Builder().url(BingEta.url(o, d, k)).header("User-Agent", CalibrationStore.latest.userAgent)
                .header("Origin", BingEta.ORIGIN).header("Referer", BingEta.ORIGIN + "/").build(),
        ).execute().use { it.code to (if (it.isSuccessful) it.body?.string() else null) }
    }.getOrDefault(-1 to null)
}
