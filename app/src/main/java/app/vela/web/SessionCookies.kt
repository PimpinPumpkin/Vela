package app.vela.web

import android.webkit.CookieManager
import app.vela.core.net.CookieStore
import app.vela.core.net.SessionCookieJar

/**
 * The WebView's cookie store as the store of the one Google session ([SessionCookieJar]). Installed by
 * VelaApp before any Google request. The first touch of CookieManager starts the WebView's browser part,
 * once per process and here on a network thread; the log line says how long it took.
 */
object SessionCookies {
    private class Store : CookieStore {
        @Volatile private var cm: CookieManager? = null

        private fun cm(): CookieManager = cm ?: synchronized(this) {
            cm ?: run {
                val t0 = android.os.SystemClock.elapsedRealtime()
                CookieManager.getInstance().also {
                    it.setAcceptCookie(true)
                    android.util.Log.i("VelaSession", "cookie store ready in ${android.os.SystemClock.elapsedRealtime() - t0} ms")
                    cm = it
                }
            }
        }

        override fun get(url: String): String? = cm().getCookie(url)
        override fun set(url: String, setCookie: String) = cm().setCookie(url, setCookie)
        override fun flush() = cm().flush()
        override fun removeAll() { cm().removeAllCookies(null) }
    }

    fun install() {
        if (SessionCookieJar.shared.store == null) SessionCookieJar.shared.store = Store()
    }

    /** Background: write the session to disk now (off the main thread; flush does IO). */
    fun flushSoon() {
        if (SessionCookieJar.shared.store == null) return
        Thread { SessionCookieJar.shared.flush() }.apply { isDaemon = true }.start()
    }
}
