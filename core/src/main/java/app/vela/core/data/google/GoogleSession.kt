package app.vela.core.data.google

import app.vela.core.config.CalibrationStore
import app.vela.core.data.google.BrowserHeaders.browserHeaders
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Cookie warming for the per-user session.
 *
 * Calibration (2026-06-15) showed that both the search and directions endpoints
 * need NO per-user token — only ordinary cookies. So this is deliberately tiny:
 * a single GET of the maps home page so the shared OkHttp cookie jar picks up
 * Google's consent/NID cookies, after which the data requests behave like one
 * logged-out browser. No API key, no extracted token — that's what keeps Vela
 * on the NewPipe footing.
 *
 * In consent-gated regions (much of the EU) a cookieless GET would redirect to a
 * consent wall; the shared cookie jar (CoreModule's InMemoryCookieJar) pre-seeds
 * SOCS + CONSENT so it does not. Posting the consent form is left for the case
 * where reports show the wall persisting anyway.
 */
@Singleton
class GoogleSession @Inject constructor(
    private val http: OkHttpClient,
    private val calibration: CalibrationStore,
) {
    @Volatile
    private var warmed = false

    /** One warm GET per session however many callers arrive together (the first tap's search,
     *  photos and details used to send one each). */
    private val warmLock = Mutex()

    suspend fun ensure() {
        if (warmed) return
        warmLock.withLock { warmOnce() }
    }

    private suspend fun warmOnce() {
        if (warmed) return
        withContext(Dispatchers.IO) {
            runCatching {
                val cal = calibration.current()
                // A real first navigation to maps.google.com: document dest, no Referer,
                // Sec-Fetch-Site "none". The data RPCs that follow use browserXhrHeaders instead.
                val req = Request.Builder()
                    .url(cal.sessionWarmUrl)
                    .browserHeaders(cal.userAgent, cal.secChUa)
                    .build()
                http.newCall(req).execute().use { it.body?.string() }
            }
            warmed = true
        }
    }

    fun invalidate() {
        warmed = false
    }
}
