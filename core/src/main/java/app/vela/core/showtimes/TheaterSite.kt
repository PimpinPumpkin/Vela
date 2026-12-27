package app.vela.core.showtimes

import app.vela.core.VelaConfig
import okhttp3.CookieJar
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/** One answer of a theater's web server. [url] is where it came from after redirects. */
class SitePage(val code: Int, val url: String, val body: String)

/**
 * The screenings a theater publishes on its own web site, the place's website: that page, and one more
 * page of the same theater (its Veezi ticket shop, or its own "showtimes" page). robots.txt is obeyed,
 * no cookie is kept or sent, and a site that refuses (401, 403, 429) is not asked again for an hour.
 */
class TheaterSite(
    private val get: (String) -> SitePage?,
    private val nowMs: () -> Long = System::currentTimeMillis,
) {
    constructor(http: OkHttpClient) : this(getter(http))

    private val robots = ConcurrentHashMap<String, String>()
    private val refused = ConcurrentHashMap<String, Long>()

    /** Blocking: call off the main thread. Empty when the site publishes none or may not be asked. */
    fun shows(website: String): List<SiteShow> {
        val home = page(website.trim().replaceFirst(Regex("^http://", RegexOption.IGNORE_CASE), "https://")) ?: return emptyList()
        val own = SchemaShowtimes.events(home.body)
        val more = nextPage(home)?.let { page(it) }?.let { SchemaShowtimes.events(it.body) }.orEmpty()
        return if (more.size > own.size) more else own
    }

    /** One page under this source's rules; the listing sites ([ListingSites]) are asked through it too. */
    internal fun page(url: String): SitePage? {
        val u = url.toHttpUrlOrNull() ?: return null
        if ((refused[u.host] ?: 0L) > nowMs()) return null
        val rules = robots[u.host] ?: run {
            val r = get(u.newBuilder().encodedPath("/robots.txt").query(null).fragment(null).build().toString()) ?: return null
            when {
                r.code == 200 -> r.body
                // No robots file at all: nothing is forbidden. A refusal or a broken server is not that.
                r.code in 400..499 && r.code !in REFUSALS -> ""
                else -> return refuse(u.host, r.code)
            }.also { robots[u.host] = it }
        }
        val path = u.encodedPath + (u.encodedQuery?.let { "?$it" } ?: "")
        if (!RobotsTxt.allows(rules, AGENT, path)) return null
        val p = get(u.toString()) ?: return null
        if (p.code != 200) return refuse(u.host, p.code)
        return p
    }

    private fun refuse(host: String, code: Int): SitePage? {
        if (code in REFUSALS) refused[host] = nowMs() + REFUSED_MS
        return null
    }

    companion object {
        private const val AGENT = "velamaps"
        private val REFUSALS = setOf(401, 403, 429)
        private const val REFUSED_MS = 60L * 60 * 1_000
        private const val MAX_BYTES = 3L * 1024 * 1024

        private val HREF = Regex("""<a\b[^>]*?href\s*=\s*["']([^"'#]+)""", RegexOption.IGNORE_CASE)
        private val VEEZI = Regex("""^ticketing(\.[a-z]+)*\.veezi\.com$""")

        /** A page that lists a theater's screenings by its address: never one film's page. */
        private val LISTING = Regex(
            """(?i)^(show-?times|now-?playing|now-?showing|whats-?on|calendar|schedule|programme?|sessions|coming-soon|kinoprogramm|spielplan|programm|horaires|seances|agenda)(\.(html?|php|aspx))?$""",
        )

        /** The one more page worth asking from [home]: the list of the Veezi shop it links (whole, or one screening's
         *  ticket page), else its own listing page. */
        internal fun nextPage(home: SitePage): String? {
            val base = home.url.toHttpUrlOrNull() ?: return null
            val links = HREF.findAll(home.body).mapNotNull { base.resolve(it.groupValues[1].replace("&amp;", "&").trim()) }.toList()
            val shop = links.firstOrNull { VEEZI.matches(it.host) && it.queryParameter("siteToken") != null }?.let {
                it.newBuilder().encodedPath("/sessions/").query(null).addQueryParameter("siteToken", it.queryParameter("siteToken")).build()
            }
            val listing = links.filter { l -> l.host == base.host && l != base && l.pathSegments.lastOrNull { it.isNotEmpty() }?.let(LISTING::matches) == true }
                .minByOrNull { it.toString().length }
            return (shop ?: listing)?.toString()
        }

        private fun getter(base: OkHttpClient): (String) -> SitePage? {
            val http = base.newBuilder().cookieJar(CookieJar.NO_COOKIES).callTimeout(12, TimeUnit.SECONDS).build()
            return { url ->
                runCatching {
                    val req = Request.Builder().url(url).header("User-Agent", VelaConfig.VELA_UA)
                        .header("Accept", "text/html,application/xhtml+xml").build()
                    http.newCall(req).execute().use { r ->
                        val source = r.body.source()
                        source.request(MAX_BYTES)
                        SitePage(r.code, r.request.url.toString(), source.buffer.snapshot().utf8())
                    }
                }.getOrNull()
            }
        }
    }
}
