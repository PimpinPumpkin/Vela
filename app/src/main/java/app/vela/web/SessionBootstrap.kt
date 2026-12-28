package app.vela.web

import android.content.Context
import android.webkit.CookieManager
import android.webkit.WebView
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean

/**
 * One load of Google's Maps page for a session that has never run Google's page script. Vela's plain
 * requests are never given an `NID` cookie; a browser gets one from the page's script on its first
 * visit, so without this a session goes on for weeks without the cookie every browser has.
 *
 * Asked by [app.vela.core.data.google.GoogleSession] after it opened the start page, once per process.
 * It runs only when the shared store ([SessionCookies]) holds no NID, at most once a day (once a week
 * after a load that left none), never with "Use Vela without Google" or on a phone with little memory,
 * and 10 s after it is asked, to stay off the first frames. The page is told the same browser as the
 * plain requests ([WebViewIdentity.applyNative]) and is let go 15 s after it settles. The log holds
 * cookie names only.
 */
object SessionBootstrap {
    private val asked = AtomicBoolean(false)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    @Volatile private var page: Page? = null

    private class Page(context: Context) : HiddenWebView(context, "session", reapIdleMs = 15_000L) {
        override fun configure(view: WebView) {
            WebViewIdentity.applyNative(view.settings)
            // A phone-sized offscreen viewport, so the mobile page lays out and runs as on a phone.
            val w = 1080; val h = 2340
            view.measure(
                android.view.View.MeasureSpec.makeMeasureSpec(w, android.view.View.MeasureSpec.EXACTLY),
                android.view.View.MeasureSpec.makeMeasureSpec(h, android.view.View.MeasureSpec.EXACTLY),
            )
            view.layout(0, 0, w, h)
        }

        /** Nothing is drawn: no images, fonts, media or map tiles; the page's scripts still run. */
        override fun skipResource(request: android.webkit.WebResourceRequest): Boolean =
            !request.isForMainFrame &&
                (PageResourceRules.skippable(request) || (request.url?.path.orEmpty()).startsWith("/maps/vt"))

        override fun onPageFinished(view: WebView, url: String?, requestId: String) {
            // Let the page's scripts run (cookies, the first telemetry) before the view is let go.
            main.postDelayed({ deliver(requestId, "ok") }, SETTLE_MS)
        }

        suspend fun run(url: String): String? = session { request(TIMEOUT_MS) { id -> load(url, id) } }
    }

    private fun prefs(c: Context) = c.getSharedPreferences("vela_settings", Context.MODE_PRIVATE)

    private fun cookieNames(): List<String> = runCatching {
        CookieManager.getInstance().getCookie("https://www.google.com")
            ?.split(';')?.map { it.substringBefore('=').trim() }?.filter { it.isNotEmpty() }?.sorted()
    }.getOrNull().orEmpty()

    /** Called after the session warm-up; returns at once, the page (if any) loads later. */
    fun maybeRun(context: Context) {
        if (!asked.compareAndSet(false, true)) return
        val appCtx = context.applicationContext
        scope.launch {
            delay(START_DELAY_MS)
            if (app.vela.ui.GoogleFree.on.value || app.vela.ui.MemoryPressure.lowRam) return@launch
            if (!app.vela.ui.AppTune.on("sessionBootstrap", true)) return@launch
            val before = cookieNames()
            if ("NID" in before) return@launch
            val p = prefs(appCtx)
            val now = System.currentTimeMillis()
            if (!due(now, p.getLong(KEY_LAST, 0L), p.getBoolean(KEY_LOADED, false))) return@launch
            p.edit().putLong(KEY_LAST, now).putBoolean(KEY_LOADED, false).apply()
            val t0 = android.os.SystemClock.elapsedRealtime()
            val view = page ?: Page(appCtx).also { page = it }
            val ok = runCatching { view.run(app.vela.core.config.CalibrationStore.latest.sessionWarmUrl) }.getOrNull() != null
            if (ok) p.edit().putBoolean(KEY_LOADED, true).apply()
            runCatching { CookieManager.getInstance().flush() }
            android.util.Log.i(
                "VelaSession",
                "bootstrap page ${if (ok) "loaded" else "timed out"} in ${android.os.SystemClock.elapsedRealtime() - t0} ms, cookies before $before after ${cookieNames()}",
            )
        }
    }

    private const val START_DELAY_MS = 10_000L
    private const val SETTLE_MS = 6_000L
    private const val TIMEOUT_MS = 40_000L
    private const val RETRY_MS = 24L * 3600_000
    /** A page that loaded but left no NID (the seeded consent makes Google set another one, so this is
     *  the usual outcome) is not worth another Maps page load, tens of requests, every day. */
    private const val LOADED_RETRY_MS = 7L * 24 * 3600_000
    private const val KEY_LOADED = "google_session_bootstrap_loaded"

    /** Whether a bootstrap may run now: a day after a failed or timed-out one, a week after one that loaded. */
    internal fun due(now: Long, lastAt: Long, lastLoaded: Boolean): Boolean =
        now - lastAt >= (if (lastLoaded) LOADED_RETRY_MS else RETRY_MS)
    private const val KEY_LAST = "google_session_bootstrap_at"
}
