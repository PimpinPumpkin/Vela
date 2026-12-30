package app.vela.core.di

import android.content.Context
import app.vela.core.VelaConfig
import app.vela.core.data.ObfRouteEngine
import app.vela.core.data.MapDataSource
import app.vela.core.data.MockMapDataSource
import app.vela.core.data.RouteEngine
import app.vela.core.data.google.GoogleMapsDataSource
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import java.io.File
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.HttpUrl
import okhttp3.Dispatcher
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object CoreModule {

    @Provides
    @Singleton
    fun okHttpClient(): OkHttpClient =
        OkHttpClient.Builder()
            .cookieJar(InMemoryCookieJar())
            // Outside NetHealth: a list answered from the phone is no proof of a network.
            .addInterceptor(app.vela.core.net.ManifestCache)
            // Google-host requests over Chrome's network stack when the app installs it (Cronet);
            // everything else, and any transport failure, stays on OkHttp. See GoogleTransport.
            // Before that, so it sees every response including the Cronet ones: proof the internet answered.
            .addInterceptor(app.vela.core.net.NetHealth.interceptor)
            .addInterceptor(app.vela.core.net.GoogleTransport.hook)
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .callTimeout(12, TimeUnit.SECONDS) // bound a single hung scrape so it can't stall a fan-out
            .dispatcher(
                Dispatcher().apply {
                    // The ambient-POI load fans out 15 google.com searches (8 on the lean path,
                    // GoogleMapsDataSource.nearbyPlaces), plus search, suggest and place fetches on
                    // the same host. OkHttp's default 5-per-host queued them behind each other - the
                    // "POIs take ~10 s to load" report. The fan-out's own concurrency is set by its
                    // semaphore (ambientFanoutPermits), not by this cap.
                    maxRequestsPerHost = 24
                    maxRequests = 64
                },
            )
            .build()

    /**
     * The live data source. Defaults to the mock so the app is fully usable
     * before any Google calibration; flip [VelaConfig.USE_GOOGLE_SOURCE] once
     * the scraper shapes are pinned.
     */
    @Provides
    @Singleton
    fun mapDataSource(
        mock: MockMapDataSource,
        google: GoogleMapsDataSource,
    ): MapDataSource = if (VelaConfig.USE_GOOGLE_SOURCE) google else mock

    /**
     * The on-device routing engine: OsmAnd obf region files from **internal** storage
     * (`filesDir/obf/<id>.obf` + `index.json`, maintained by `ObfStore` in `:app`). When no
     * installed file covers a trip it returns empty, so `directions()` keeps using OSRM.
     */
    @Provides
    @Singleton
    fun routeEngine(@ApplicationContext context: Context): RouteEngine =
        ObfRouteEngine { File(app.vela.core.data.OfflineRoot.dir ?: context.filesDir, "obf") }
}

/** A cookie jar the app can empty (Settings > Privacy "Start a new Google session"). */
interface ResettableCookieJar : CookieJar {
    fun reset()
}

/**
 * Minimal per-host cookie store so session cookies from the bootstrap GET ride
 * along on later requests — enough to behave like one browser. Deliberately
 * tiny; swap for a persistent jar if cookies need to survive process death.
 *
 * Pre-seeds Google's **consent** cookies (`SOCS` + `CONSENT`) for google.com so a
 * fresh, cookieless session in the EU/EEA isn't bounced to the
 * `consent.google.com` interstitial before search/directions can run. US sessions
 * are unaffected. Best-effort and the lightest-touch bypass — if Google overwrites
 * `CONSENT` with a `PENDING` value, a consent-redirect could still occur; the full
 * form-POST handshake is the follow-up if reports show the wall persisting.
 *
 * One cookie per name and host. A cookie whose expiry has passed is no longer sent, and a
 * `Set-Cookie` that has already expired removes the cookie of that name, as a browser does.
 */
internal class InMemoryCookieJar(private val clock: () -> Long = System::currentTimeMillis) : ResettableCookieJar {
    private val store = HashMap<String, LinkedHashMap<String, Cookie>>()

    init { seedConsent() }

    @Synchronized
    override fun reset() {
        store.clear()
        seedConsent()
    }

    private fun seedConsent() {
        val consent = listOf(
            // "consent recorded" — presence + valid form is what the wall checks.
            Cookie.Builder().domain("google.com").name("SOCS").value("CAESHAgBEhIaAB").path("/").build(),
            Cookie.Builder().domain("google.com").name("CONSENT").value("YES+").path("/").build(),
        )
        for (host in listOf("www.google.com", "google.com", "consent.google.com")) {
            store[host] = LinkedHashMap(consent.associateBy { it.name })
        }
    }

    @Synchronized
    override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
        val now = clock()
        val held = store.getOrPut(url.host) { LinkedHashMap() }
        for (c in cookies) {
            // Don't let Google downgrade our pre-seeded consent to a PENDING value.
            if (c.name == "CONSENT" && !c.value.startsWith("YES")) continue
            if (c.expiresAt <= now) held.remove(c.name) else held[c.name] = c
        }
    }

    @Synchronized
    override fun loadForRequest(url: HttpUrl): List<Cookie> {
        val held = store[url.host] ?: return emptyList()
        val now = clock()
        held.values.removeAll { it.expiresAt <= now }
        return held.values.toList()
    }
}
