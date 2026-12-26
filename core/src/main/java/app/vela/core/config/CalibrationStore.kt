package app.vela.core.config

import android.content.Context
import app.vela.core.VelaConfig
import app.vela.core.data.google.BrowserHeaders
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Holds the active [Calibration] and refreshes it from the public repo.
 *
 * On construction it loads a cached copy (if signature-valid and newer than the
 * bundled [DEFAULT]), else uses [DEFAULT] — so the app always starts with a
 * working config, offline. [refresh] (called once at startup) pulls
 * `calibration.json` + its detached `calibration.json.sig` over HTTPS and adopts
 * the remote only if:
 *   1. the **signature verifies** against [PINNED_PUBLIC_KEY] (so only the holder
 *      of the private key — kept out of the repo — can push config/notices/code),
 *   2. every endpoint host is on the allowlist (a tampered file can't redirect
 *      requests off Google), and
 *   3. the version is newer.
 * The newest config thus reaches every user within a launch or two — no APK
 * update — which is the whole point. Because the bundle is signed, it can safely
 * carry not just pb/endpoint/path config but user-facing [Notice]s and a sandboxed
 * JavaScript transform bundle ([Calibration.transformsJs]).
 */
@Singleton
class CalibrationStore @Inject constructor(
    @ApplicationContext context: Context,
    private val http: OkHttpClient,
) {
    private val cacheFile = File(context.filesDir, "calibration.json")
    private val sigFile = File(context.filesDir, "calibration.json.sig")

    @Volatile
    private var active: Calibration = (loadCached() ?: Calibration.DEFAULT).also { latest = it; VelaLinks.overrides = it.links }

    @Volatile
    private var refreshed = false

    /** The config every scraper call reads. Never null; never blocks. */
    fun current(): Calibration = active

    suspend fun refresh() {
        if (refreshed) return
        refreshed = true
        withContext(Dispatchers.IO) {
            runCatching {
                val (body, sig, remote) = fetchSigned() ?: return@runCatching
                if (remote.version > active.version && isAllowed(remote)) {
                    runCatching {
                        cacheFile.writeText(body)
                        sigFile.writeText(sig)
                    }
                    active = remote
                    latest = remote
                    VelaLinks.overrides = remote.links
                }
            }
        }
    }

    /**
     * The file asked for again while the app is open, for its notices only (SPEC 11, `notices`). A
     * newer signed file is cached for the next launch, and only its `notices` replace the running
     * ones: the request templates and dials stay as they were until then. True when the notices
     * changed.
     */
    suspend fun recheckNotices(): Boolean = withContext(Dispatchers.IO) {
        runCatching {
            val (body, sig, remote) = fetchSigned() ?: return@runCatching false
            if (remote.version <= active.version || !isAllowed(remote)) return@runCatching false
            if (remote.version > cachedVersion) runCatching {
                cacheFile.writeText(body)
                sigFile.writeText(sig)
                cachedVersion = remote.version
            }
            if (remote.notices == active.notices) return@runCatching false
            active = active.copy(notices = remote.notices)
            latest = active
            true
        }.getOrDefault(false)
    }

    /** The highest version written to the cache this run (a recheck does not raise [active]'s). */
    @Volatile
    private var cachedVersion = 0

    /**
     * The signed file: asked for where the last bundle said it lives (a moved repository announces
     * its new place through the old one first); when that does not answer, where this build was
     * compiled to look; and when GitHub itself does not answer, the copy on the website, which is
     * what makes a closed account one signed push. A host that does not resolve, refuses or times
     * out moves on to the next address, as a non-2xx reply does, and so does a copy that answers
     * with the wrong bytes (a site's catch-all page, a stale mirror). Anything not signed with the
     * pinned key is rejected: this is what makes pushing code safe.
     */
    private fun fetchSigned(): Triple<String, String, Calibration>? {
        val pushed = VelaLinks.calibration()
        val compiledUrl = VelaLinks.default(VelaLinks.CALIBRATION)
        val mirror = VelaLinks.calibrationMirror()
        val compiledMirror = VelaLinks.default(VelaLinks.CALIBRATION_MIRROR)
        for (url in listOf(pushed, compiledUrl, mirror, compiledMirror).distinct()) {
            val b = fetchQuiet(url) ?: continue
            val s = fetchQuiet("$url.sig") ?: continue
            if (!verifySignature(b.toByteArray(Charsets.UTF_8), s)) continue
            return parseBundle(b)?.let { Triple(b, s, it) }
        }
        return null
    }

    private fun fetchQuiet(url: String): String? = runCatching { fetch(url) }.getOrNull()

    private fun fetch(url: String): String? {
        // Vela's own repo — the honest, contactable identifier, not the scrape's browser UA.
        val req = Request.Builder().url(url).header("User-Agent", VelaConfig.VELA_UA).build()
        return http.newCall(req).execute().use { resp ->
            if (resp.isSuccessful) resp.body?.string() else null
        }
    }

    private fun loadCached(): Calibration? = runCatching {
        if (!cacheFile.exists() || !sigFile.exists()) return null
        val body = cacheFile.readText()
        // Re-verify the cache too — a cache written by an older (unsigned) build, or
        // tampered on disk, falls back to the bundled DEFAULT for one launch.
        if (!verifySignature(body.toByteArray(Charsets.UTF_8), sigFile.readText())) return null
        parseBundle(body)?.takeIf { it.version >= Calibration.DEFAULT.version && isAllowed(it) }
    }.getOrNull()

    /** ECDSA-P256/SHA-256 verify against the detached [sigBase64] using the pinned key. */
    private fun verifySignature(content: ByteArray, sigBase64: String): Boolean =
        BundleSignature.verify(content, sigBase64, PINNED_PUBLIC_KEY)


    companion object {
        /** Security gate: every request URL must name an allow-listed host, so a compromised
         *  config can never send requests to an attacker's server. */
        internal fun isAllowed(c: Calibration): Boolean =
            c.requestUrls.all { hostOf(it) in ALLOWED_HOSTS } && VelaLinks.acceptable(c.links)

        /** The host of an https URL or URL template: everything between `https://` and the first
         *  `/`, `?` or `#`, read as written, so a placeholder elsewhere in a template cannot hide it.
         *  A port, user info or placeholder there makes it match no allowed host. */
        internal fun hostOf(url: String): String? {
            if (!url.startsWith("https://")) return null
            val rest = url.substring("https://".length)
            val end = rest.indexOfFirst { it == '/' || it == '?' || it == '#' }.let { if (it < 0) rest.length else it }
            return rest.substring(0, end).takeIf { it.isNotEmpty() }
        }

        private val BUNDLE_JSON = Json { ignoreUnknownKeys = true }

        /** Lenient JSON → Calibration: any missing field falls back to [DEFAULT], so
         *  a remote file can override just the one thing that drifted. */
        fun parseBundle(body: String): Calibration? = runCatching {
            val o = BUNDLE_JSON.parseToJsonElement(body).jsonObject
            fun str(k: String, fallback: String): String =
                (o[k] as? JsonPrimitive)?.content?.takeIf { it.isNotBlank() } ?: fallback
            // A URL template missing a placeholder the code fills in keeps the compiled one.
            fun template(k: String, fallback: String): String =
                str(k, fallback).takeIf { t -> Calibration.TEMPLATE_PLACEHOLDERS[k].orEmpty().all { it in t } } ?: fallback
            val version = (o["version"] as? JsonPrimitive)?.content?.toIntOrNull() ?: return@runCatching null
            val d = Calibration.DEFAULT
        // SANITIZED, not merely defaulted: an unsendable value (a control character, an absurd
        // length) must fall back to the compiled UA rather than reach OkHttp, which throws at
        // request-build time inside a runCatching that swallows it: one stray newline in a
        // pushed bundle would otherwise kill every scrape with no crash and no log.
        val ua = BrowserHeaders.sanitize((o["userAgent"] as? JsonPrimitive)?.content) ?: d.userAgent
            // Field-index paths: each value is a JSON array of ints; merge the remote
            // ones over the bundled defaults so a file can override just one path.
            fun intPaths(k: String): Map<String, List<Int>> = (o[k] as? JsonObject)?.mapNotNull { (key, v) ->
                val list = (v as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.content?.toIntOrNull() }
                if (!list.isNullOrEmpty()) key to list else null
            }?.toMap().orEmpty()
            val remotePaths = intPaths("paths")
            val remoteDirPaths = intPaths("directionsPaths")
            val remoteSuggestPaths = intPaths("suggestPaths")
            // Plain string maps (review words / selectors): blank values skipped, empty map = absent.
            fun strMap(k: String): Map<String, String>? =
                (o[k] as? JsonObject)?.mapNotNull { (key, v) ->
                    (v as? JsonPrimitive)?.content?.takeIf { it.isNotBlank() }?.let { key to it }
                }?.toMap()?.takeIf { it.isNotEmpty() }
            val notices = (o["notices"] as? JsonArray)?.mapNotNull { el -> (el as? JsonObject)?.let { Notice.fromJson(it) } }.orEmpty()
            val transformsJs = (o["transformsJs"] as? JsonPrimitive)?.content?.takeIf { it.isNotBlank() }
            // Word-table overrides, lenient like tuning: bad entries are skipped, an empty result
            // reads as absent (null = compiled tables) so a malformed block can't blank a language.
            // These fields existed in Calibration from day one but were never parsed here - every
            // remote bundle silently dropped them (found chasing the Hebrew openNow bug, 2026-07-19).
            fun wordMap(k: String): Map<String, List<String>>? =
                (o[k] as? JsonObject)?.mapNotNull { (lang, v) ->
                    val words = (v as? JsonArray)
                        ?.mapNotNull { w -> (w as? JsonPrimitive)?.content?.takeIf { it.isNotBlank() } }
                    if (!words.isNullOrEmpty()) lang to words else null
                }?.toMap()?.takeIf { it.isNotEmpty() }
            fun wordList(k: String): List<String>? =
                (o[k] as? JsonArray)
                    ?.mapNotNull { w -> (w as? JsonPrimitive)?.content?.takeIf { it.isNotBlank() } }
                    ?.takeIf { it.isNotEmpty() }
            val stopBoardIndices = (o["stopBoardIndices"] as? JsonObject)?.mapNotNull { (k, v) ->
                (v as? JsonPrimitive)?.content?.toIntOrNull()?.let { k to it }
            }?.toMap()?.takeIf { it.isNotEmpty() }
            // Line colors per agency: a value that is not a color is skipped, and an agency left
            // with none is absent, so a bad entry keeps the compiled colors.
            val remoteLineColors = (o["transitLineColors"] as? JsonObject)?.mapNotNull { (agency, v) ->
                val lines = (v as? JsonObject)?.mapNotNull { (line, c) ->
                    (c as? JsonPrimitive)?.content?.takeIf { line.isNotBlank() && app.vela.core.data.transit.LineColors.parse(it) != null }?.let { line to it }
                }?.toMap()
                if (agency.isNotBlank() && !lines.isNullOrEmpty()) agency to lines else null
            }?.toMap().orEmpty()
            Calibration(
                version = version,
                searchEndpoint = str("searchEndpoint", d.searchEndpoint),
                searchPb = str("searchPb", d.searchPb),
                directionsEndpoint = str("directionsEndpoint", d.directionsEndpoint),
                directionsPb = str("directionsPb", d.directionsPb),
                directionsPlaceGroup = str("directionsPlaceGroup", d.directionsPlaceGroup),
                reviewsEndpoint = str("reviewsEndpoint", d.reviewsEndpoint),
                reviewsPb = str("reviewsPb", d.reviewsPb),
                sessionWarmUrl = str("sessionWarmUrl", d.sessionWarmUrl),
                userAgent = ua,
                // DERIVED from the UA's major whenever it can be read, so the pair can never disagree
                // (Chrome computes the whole header from the major; see BrowserHeaders.secChUaFor).
                // The pushed field only matters for a UA that names no Chrome major.
                secChUa = BrowserHeaders.chromeMajor(ua)?.toIntOrNull()?.let { BrowserHeaders.secChUaFor(it) }
                    ?: BrowserHeaders.sanitize((o["secChUa"] as? JsonPrimitive)?.content)
                    ?: d.secChUa,
                chromeFullVersion = BrowserHeaders.sanitize((o["chromeFullVersion"] as? JsonPrimitive)?.content) ?: d.chromeFullVersion,
                photosEndpoint = str("photosEndpoint", d.photosEndpoint),
                photosProto = str("photosProto", d.photosProto),
                rpcContext = (o["rpcContext"] as? JsonPrimitive)?.content?.let { BrowserHeaders.sanitize(it) ?: "" } ?: d.rpcContext,
                reviewFeedProto = str("reviewFeedProto", d.reviewFeedProto),
                streetViewSearchUrl = str("streetViewSearchUrl", d.streetViewSearchUrl),
                streetViewSearchBody = str("streetViewSearchBody", d.streetViewSearchBody),
                streetViewPanoUrl = template("streetViewPanoUrl", d.streetViewPanoUrl),
                streetViewTileUrl = template("streetViewTileUrl", d.streetViewTileUrl),
                streetViewThumbUrl = template("streetViewThumbUrl", d.streetViewThumbUrl),
                reviewFeedEndpoint = str("reviewFeedEndpoint", d.reviewFeedEndpoint),
                searchReviewsUrl = template("searchReviewsUrl", d.searchReviewsUrl),
                searchReviewsPayload = template("searchReviewsPayload", d.searchReviewsPayload),
                searchPopularTimesUrl = template("searchPopularTimesUrl", d.searchPopularTimesUrl),
                trafficTileUrl = template("trafficTileUrl", d.trafficTileUrl),
                satelliteTileUrl = template("satelliteTileUrl", d.satelliteTileUrl),
                transitPageUrl = template("transitPageUrl", d.transitPageUrl),
                placePageUrl = template("placePageUrl", d.placePageUrl),
                cidPageUrl = template("cidPageUrl", d.cidPageUrl),
                homeWarmUrl = str("homeWarmUrl", d.homeWarmUrl),
                photoWarmUrl = str("photoWarmUrl", d.photoWarmUrl),
                myMapsKmlUrl = template("myMapsKmlUrl", d.myMapsKmlUrl),
                myMapsViewerUrl = template("myMapsViewerUrl", d.myMapsViewerUrl),
                paths = Calibration.DEFAULT_PATHS + remotePaths,
                notices = notices,
                transformsJs = transformsJs,
                defaultVoiceSpeaker = (o["defaultVoiceSpeaker"] as? JsonPrimitive)?.content?.toIntOrNull() ?: d.defaultVoiceSpeaker,
                defaultVoiceSpeed = (o["defaultVoiceSpeed"] as? JsonPrimitive)?.content?.toFloatOrNull() ?: d.defaultVoiceSpeed,
                defaultVoiceId = (o["defaultVoiceId"] as? JsonPrimitive)?.content?.takeIf { it.isNotBlank() } ?: d.defaultVoiceId,
                defaultMapPalette = (o["defaultMapPalette"] as? JsonPrimitive)?.content?.takeIf { it.isNotBlank() } ?: d.defaultMapPalette,
                defaultPlacesSource = (o["defaultPlacesSource"] as? JsonPrimitive)?.content?.takeIf { it == "open" || it == "both" || it == "google" } ?: d.defaultPlacesSource,
                classicRoutePicker = (o["classicRoutePicker"] as? JsonPrimitive)?.content?.toBooleanStrictOrNull() ?: d.classicRoutePicker,
                // Numbers only, leniently: a non-numeric value is skipped rather than failing the
                // bundle, so one bad dial can never take down the whole calibration.
                tuning = (o["tuning"] as? JsonObject)?.mapNotNull { (k, v) ->
                    (v as? JsonPrimitive)?.content?.toDoubleOrNull()?.let { k to it }
                }?.toMap() ?: d.tuning,
                tuningCanary = (o["tuningCanary"] as? JsonObject)?.mapNotNull { (k, v) ->
                    (v as? JsonPrimitive)?.content?.toDoubleOrNull()?.let { k to it }
                }?.toMap() ?: d.tuningCanary,
                statusClosedWords = wordMap("statusClosedWords"),
                statusOpenWords = wordMap("statusOpenWords"),
                transitCategoryWords = wordList("transitCategoryWords"),
                transitExcludeWords = wordList("transitExcludeWords"),
                transitNotStationWords = wordList("transitNotStationWords"),
                bikeShareSkip = wordList("bikeShareSkip"),
                nameFilterFoodWords = wordList("nameFilterFoodWords"),
                transitLineColors = Calibration.DEFAULT_TRANSIT_LINE_COLORS + remoteLineColors,
                stopBoardIndices = stopBoardIndices,
                directionsPaths = Calibration.DEFAULT_DIRECTIONS_PATHS + remoteDirPaths,
                suggestEndpoint = str("suggestEndpoint", d.suggestEndpoint),
                suggestPb = str("suggestPb", d.suggestPb),
                suggestPaths = Calibration.DEFAULT_SUGGEST_PATHS + remoteSuggestPaths,
                revealEndpoint = str("revealEndpoint", d.revealEndpoint),
                revealPb = template("revealPb", d.revealPb),
                revealPaths = Calibration.DEFAULT_REVEAL_PATHS + intPaths("revealPaths"),
                reviewWords = strMap("reviewWords"),
                reviewSelectors = strMap("reviewSelectors"),
                links = strMap("links") ?: emptyMap(),
                carApps = CarApp.parse(o["carApps"]) ?: d.carApps,
                overpassMirrors = (o["overpassMirrors"] as? JsonArray)
                    ?.mapNotNull { serviceUrl((it as? JsonPrimitive)?.content) }
                    ?.distinct()?.take(MAX_OVERPASS_MIRRORS)?.takeIf { it.isNotEmpty() }
                    ?: d.overpassMirrors,
                osrmBaseUrl = serviceUrl((o["osrmBaseUrl"] as? JsonPrimitive)?.content) ?: d.osrmBaseUrl,
                valhallaBaseUrl = serviceUrl((o["valhallaBaseUrl"] as? JsonPrimitive)?.content) ?: d.valhallaBaseUrl,
                transitousBaseUrl = serviceUrl((o["transitousBaseUrl"] as? JsonPrimitive)?.content) ?: d.transitousBaseUrl,
                openDataUrls = openDataUrls(o["openDataUrls"]),
                roadIncidentFeeds = (o["roadIncidentFeeds"] as? JsonObject)?.mapNotNull { (id, v) ->
                    // A list with nothing usable in it is a mistake, not "off": the compiled addresses stand.
                    val given = (v as? JsonArray) ?: return@mapNotNull null
                    val good = given.mapNotNull { app.vela.core.incident.IncidentFeeds.address((it as? JsonPrimitive)?.content) }
                    if (given.isEmpty() || good.isNotEmpty()) id to good else null
                }?.toMap() ?: d.roadIncidentFeeds,
            )
        }.getOrNull()

        /** Most moved or stopped open-data addresses a bundle's map keeps. */
        const val MAX_OPEN_DATA_URLS = 64

        /** `openDataUrls`: each key an address, each value an address or empty (that reader is
         *  stopped). A bad entry is dropped alone. */
        private fun openDataUrls(raw: JsonElement?): Map<String, String> =
            (raw as? JsonObject)?.entries.orEmpty().mapNotNull { (from, to) ->
                val key = serviceUrl(from) ?: return@mapNotNull null
                val value = (to as? JsonPrimitive)?.takeIf { it.isString }?.content ?: return@mapNotNull null
                if (value.isBlank()) key to "" else serviceUrl(value)?.let { key to it }
            }.take(MAX_OPEN_DATA_URLS).toMap()

        /** Most Overpass mirrors a bundle's list keeps. */
        const val MAX_OVERPASS_MIRRORS = 8

        /** A community service's address from a bundle: https with a host, printable ASCII, no
         *  query or fragment (the caller adds its own), no trailing slash. Null otherwise, and the
         *  compiled address stands. */
        internal fun serviceUrl(raw: String?): String? {
            val s = raw?.trim()?.trimEnd('/') ?: return null
            if (!s.startsWith("https://") || s.length > 300 || !s.all { it.code in 0x21..0x7E }) return null
            if ('?' in s || '#' in s) return null
            return s.takeIf { runCatching { !java.net.URI(it).host.isNullOrBlank() }.getOrDefault(false) }
        }

        /** The last applied bundle, readable WITHOUT an injected store - the view layer's
         *  tuning dials (zoom defaults, overlay threshold) live too deep in composables to
         *  plumb the store into. Set at init (cached bundle or compiled default) and on every
         *  accepted refresh; always signature-verified content or [Calibration.DEFAULT]. */
        @Volatile
        var latest: Calibration = Calibration.DEFAULT
            private set

        /** The hosts the compiled request URLs name, and `google.com`. Matched exactly. */
        internal val ALLOWED_HOSTS = setOf(
            "www.google.com", "google.com", "maps.googleapis.com", "streetviewpixels-pa.googleapis.com", "mt1.google.com",
        )

        // EC P-256 public key (SPKI, base64) — the private half lives only in
        // ~/.vela-signing/vela-calibration.key, never in the repo. Embedding the
        // PUBLIC key is safe; it just lets the app reject bundles we didn't sign.
        private const val PINNED_PUBLIC_KEY =
            "MFkwEwYHKoZIzj0CAQYIKoZIzj0DAQcDQgAEuz8/zxOJFhVqKco74fkmzrLlyPra4/pTEUm7lmue/Kig0T497fcs+hjhZkaSqVZAwloNrr0+0ILi7yATmU+d3g=="
    }
}
