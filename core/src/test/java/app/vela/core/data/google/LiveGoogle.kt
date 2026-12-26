package app.vela.core.data.google

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import app.vela.core.config.Calibration
import app.vela.core.config.CalibrationStore
import app.vela.core.config.JsTransforms
import app.vela.core.data.RouteEngine
import app.vela.core.diag.DiagLog
import app.vela.core.di.InMemoryCookieJar
import app.vela.core.di.ResettableCookieJar
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.HttpUrl
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Response
import java.io.File
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * The plumbing the live search probes share ([SearchParityProbeTest], [SearchSpotCheckTest]): a
 * client with the app's own cookie jar (consent seeded, emptied by a new session), and the app's
 * whole core search built on it with the repository's signed `calibration.json`.
 */
internal object LiveGoogle {
    /** Starts a new Google session on [http] as Settings > Privacy does: an empty jar, and the
     *  next request warms again. */
    fun newSession(http: OkHttpClient) {
        (http.cookieJar as? ResettableCookieJar)?.reset()
        SessionHeal.began()
    }

    /**
     * Starts each request at least [gapMs] after the one before it, on any thread, plus up to a
     * second of jitter (CLAUDE.md: a desk-side tool waits 5 s between Google requests). The core
     * search fans out in parallel; through this the fan-out goes one request at a time.
     */
    class Pace(private val gapMs: Long) : Interceptor {
        private var last = 0L
        val sent = AtomicInteger()
        override fun intercept(chain: Interceptor.Chain): Response {
            synchronized(this) {
                val wait = last + gapMs + (0L..1_000L).random() - System.currentTimeMillis()
                if (last > 0 && wait > 0) Thread.sleep(wait)
                last = System.currentTimeMillis()
            }
            sent.incrementAndGet()
            return chain.proceed(chain.request())
        }
    }

    /**
     * Hands each reply's `Set-Cookie` headers to [jar] and takes them off the reply. Android's
     * OkHttp parses them against the public suffix list in Android's assets and throws on the JVM,
     * so without this the session warm failed quietly and a probe ran with none of the session
     * cookies the app keeps. An expired one reaches the jar expired, which drops that name.
     */
    private class TakeCookies(private val jar: CookieJar) : Interceptor {
        override fun intercept(chain: Interceptor.Chain): Response {
            val resp = chain.proceed(chain.request())
            val sets = resp.headers("Set-Cookie")
            if (sets.isEmpty()) return resp
            val url = chain.request().url
            jar.saveFromResponse(url, sets.mapNotNull { cookie(it, url) })
            return resp.newBuilder().removeHeader("Set-Cookie").build()
        }

        private fun cookie(header: String, url: HttpUrl): Cookie? = runCatching {
            val parts = header.split(';').map { it.trim() }
            val (name, value) = parts.first().split('=', limit = 2).let { it[0] to it.getOrElse(1) { "" } }
            val attrs = parts.drop(1).associate { a -> a.substringBefore('=').lowercase() to a.substringAfter('=', "") }
            // "Expires=Wed, 10-Dec-2027 08:00:00 GMT"; Max-Age wins when both are set.
            val expires = attrs["max-age"]?.toLongOrNull()?.let { System.currentTimeMillis() + it * 1_000 }
                ?: attrs["expires"]?.let { e ->
                    runCatching { java.time.ZonedDateTime.parse(e.replace('-', ' '), java.time.format.DateTimeFormatter.RFC_1123_DATE_TIME).toInstant().toEpochMilli() }.getOrNull()
                }
            Cookie.Builder().name(name).value(value)
                .apply { attrs["domain"]?.removePrefix(".")?.takeIf { it.isNotBlank() }?.let { domain(it) } ?: hostOnlyDomain(url.host) }
                .path(attrs["path"]?.takeIf { it.startsWith("/") } ?: "/")
                .apply { if ("secure" in attrs) secure(); if ("httponly" in attrs) httpOnly() }
                .apply { expires?.let { expiresAt(it) } }
                .build()
        }.getOrNull()
    }

    fun client(pace: Pace? = null): OkHttpClient {
        val jar = InMemoryCookieJar()
        return OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS).readTimeout(30, TimeUnit.SECONDS)
            .cookieJar(jar)
            .apply { pace?.let { addInterceptor(it) } }
            .addNetworkInterceptor(TakeCookies(jar))
            .build()
    }

    /** Defaults for every call: an empty preference file and a stub for the parts search never uses. */
    @Suppress("UNCHECKED_CAST")
    fun <T> stub(vararg types: Class<*>): T = java.lang.reflect.Proxy.newProxyInstance(javaClass.classLoader, types) { proxy, m, args ->
        when (m.name) {
            "edit", "putBoolean", "putString", "putInt", "putLong", "putFloat", "putStringSet", "remove", "clear" -> proxy
            "commit", "equals" -> false
            "getBoolean", "getString", "getInt", "getLong", "getFloat", "getStringSet" -> args?.getOrNull(1)
            "contains" -> false
            "getAll" -> emptyMap<String, Any>()
            "hashCode" -> 0
            "toString" -> "stub"
            else -> null
        }
    } as T

    private fun context(dir: File): Context {
        val prefs: SharedPreferences = stub(SharedPreferences::class.java, SharedPreferences.Editor::class.java)
        return object : ContextWrapper(null) {
            override fun getFilesDir() = dir
            override fun getCacheDir() = dir
            override fun getSharedPreferences(name: String?, mode: Int) = prefs
        }
    }

    private fun repoFile(name: String) = listOf(File("../$name"), File(name)).first { it.exists() }

    /** The app's core search over [http], with the repository's calibration (checked to have loaded). */
    fun source(http: OkHttpClient): Pair<GoogleMapsDataSource, Calibration> {
        BrowserViewport.set(1920, 945)
        val dir = kotlin.io.path.createTempDirectory("vela-live").toFile().apply { deleteOnExit() }
        repoFile("calibration.json").copyTo(File(dir, "calibration.json"), overwrite = true)
        repoFile("calibration.json.sig").copyTo(File(dir, "calibration.json.sig"), overwrite = true)
        val ctx = context(dir)
        val store = CalibrationStore(ctx, http)
        val cal = store.current()
        check(cal.version > 1) { "the repo's calibration did not load (signature?)" }
        val source = GoogleMapsDataSource(http, GoogleSession(http, store), store, JsTransforms(store), DiagLog(ctx), stub(RouteEngine::class.java))
        return source to cal
    }
}
