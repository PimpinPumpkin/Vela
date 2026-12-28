package app.vela.offline

import app.vela.core.config.VelaLinks
import okhttp3.HttpUrl
import okhttp3.Interceptor
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody

/**
 * Answers MapLibre's "is the copy I keep still good?" on the phone, at once, for addresses whose content never changes: the
 * basemap's tiles and sprites carry the date of their bake, an overlay archive its `rev`. A tile marked "ask again" is not drawn
 * before the answer has come, and a start can send dozens of such requests. The answer also gives the copy its long life back.
 *
 * Letters have no date in their address and a street tile waits for its letters: the kept ones are good while the app comes up
 * ([START_MS]) and are asked for again after that.
 */
internal object KeptIsGood : Interceptor {
    private const val START_MS = 20_000L
    private const val YEARS = "public, max-age=315360000"
    /** The host's own ten minutes: the next look, after the start, really asks. */
    private const val SHORT = "max-age=600"
    private const val OFM_FONTS = "https://tiles.openfreemap.org/fonts"
    private val DATED_TILE = Regex("""^/(?:backup_)?planet/[^/]+/\d+/\d+/\d+\.pbf$|^/natural_earth/.+\.png$|^/sprites/.+\.(?:png|json)$""")

    /** The `Cache-Control` of the answer given here for a conditional request to [url], or null when the server is to be asked. */
    internal fun lifeOf(url: HttpUrl, fontsBase: String, sinceStartMs: Long): String? = when {
        url.host == "tiles.openfreemap.org" && DATED_TILE.matches(url.encodedPath) -> YEARS
        url.encodedPath.endsWith(".pmtiles") && !url.queryParameter("rev").isNullOrEmpty() -> YEARS
        sinceStartMs < START_MS && url.encodedPath.endsWith(".pbf") &&
            listOf(fontsBase, OFM_FONTS).any { url.toString().startsWith("$it/") } -> SHORT
        else -> null
    }

    override fun intercept(chain: Interceptor.Chain): Response {
        val req = chain.request()
        val etag = req.header("If-None-Match")
        if (etag == null && req.header("If-Modified-Since") == null) return chain.proceed(req)
        val sinceStart = android.os.SystemClock.uptimeMillis() - android.os.Process.getStartUptimeMillis()
        val life = lifeOf(req.url, VelaLinks.mapFonts(), sinceStart) ?: return chain.proceed(req)
        return Response.Builder().request(req).protocol(Protocol.HTTP_1_1).code(304).message("Not Modified")
            .header("Cache-Control", life).apply { if (etag != null) header("ETag", etag) }
            .body(ByteArray(0).toResponseBody(null)).build()
    }
}
