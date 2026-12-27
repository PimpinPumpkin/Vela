package app.vela.core.airport

import app.vela.core.util.scan
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull
import java.net.URI
import java.util.concurrent.TimeUnit

/**
 * Eleven airports' feeds answer only with the value their own web page hands every visitor's browser for its wait
 * display. None of those values is in the code. A [PageSource] says where a page carries its own, [PageReader] reads
 * it, and [PageValueAdapter] keeps it in memory and sends it to that airport's feed only.
 */
internal class PageSource(
    val page: String,
    /** Group 1 is the value. */
    val value: Regex,
    /** Empty when the value is in the page's own markup; else which of its script files to open, most likely first. */
    val scripts: List<Regex> = emptyList(),
)

// The request header as the airports' scripts write it: `"Api-Key":"…"`, also inside `.concat(…)` and after `x||`.
private val MOBI_VALUE = Regex(""""Api-Key":(?:[\w\$]+\|\|)?(?:""\.concat\()?(?:[\w\$]+\|\|)?"([0-9A-Fa-f]{32})"""")
private val APP_SCRIPT = Regex("""/pages/_app-\w+\.js""")

/** A numbered build file: [known] carried the value on 2026-12-26; a rebuild may renumber it, so the rest follow. */
private fun numbered(known: Int) = listOf(Regex("""/chunks/$known-\w+\.js"""), Regex("""/chunks/\d+-\w+\.js"""))

private fun zensors(code: String) = PageSource(
    if (code == "LAS") "https://www.harryreidairport.com/security-wait-times" else "https://iflychs.com/passengers/security-checkpoint/",
    Regex("""embed\.zensors\.live/$code/\w+/waitTimeExplorer\?token=(\w{16,64})"""),
)

/** IATA code to where its page carries the value. */
internal val PAGE_SOURCES: Map<String, PageSource> = mapOf(
    "DFW" to PageSource("https://www.dfwairport.com/security/", Regex("""\bAPI_KEY="([0-9A-Fa-f]{32})""""), listOf(APP_SCRIPT)),
    "CLT" to PageSource("https://www.cltairport.com/airport-info/security/", MOBI_VALUE, listOf(APP_SCRIPT)),
    "MCO" to PageSource("https://www.flymco.com/security/", MOBI_VALUE, numbered(330)),
    "IAH" to PageSource("https://www.fly2houston.com/iah/security/", MOBI_VALUE, numbered(2114)),
    "HOU" to PageSource("https://www.fly2houston.com/hou/security/", MOBI_VALUE, numbered(2114)),
    "CVG" to PageSource("https://www.cvgairport.com/security/", MOBI_VALUE, numbered(8743)),
    "DEN" to PageSource("https://www.flydenver.com/security/", Regex("""FLYFRU_TOKEN\s*=\s*['"]([\w-]{16,64})['"]""")),
    "PIT" to PageSource(
        "https://flypittsburgh.com/pittsburgh-international-airport/security/",
        Regex(""""Ocp-Apim-Subscription-Key"\s*:\s*"([0-9A-Fa-f]{32})""""),
    ),
    "MIA" to PageSource(
        "https://www.miami-airport.com/tsa-waittimes.asp",
        Regex(""""x-apikey":"([0-9A-Fa-f]{32})""""),
        listOf(Regex("""/wait-times/main\.\w+\.js""")),
    ),
    "LAS" to zensors("LAS"),
    "CHS" to zensors("CHS"),
)

/** One read of a page: the [value], or null, with [refused] when the site said no or answered without one. */
internal class PageRead(val value: String?, val refused: Boolean = false)

/**
 * Reads a [PageSource]'s value from the airport's page and, when it sits in a script, from the page's own script files
 * (same host only), first match wins. A page of a few MB needs longer and a larger cap than a feed.
 */
internal class PageReader(
    private val http: AirportHttp = OkHttpAirportHttp(pageClient(), MAX_BYTES),
    private val timeoutMs: Long = 10_000L,
) {
    /** A reply without the value (a human check, a changed page) counts as refused; a failed connection does not. */
    suspend fun read(source: PageSource): PageRead {
        val page = get(source.page) ?: return PageRead(null)
        val html = page.body ?: return PageRead(null, refused = true)
        if (source.scripts.isEmpty()) {
            val value = source.value.find(html)?.groupValues?.get(1)
            return PageRead(value, refused = value == null)
        }
        for (url in scriptUrls(html, source).take(MAX_SCRIPTS)) {
            val script = get(url) ?: return PageRead(null)
            if (script.status in REFUSALS) break
            source.value.find(script.body ?: continue)?.let { return PageRead(it.groupValues[1]) }
        }
        return PageRead(null, refused = true)
    }

    private suspend fun get(url: String): AirportHttpReply? = try {
        withTimeoutOrNull(timeoutMs) { http.get(url) }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        null
    }

    companion object {
        const val MAX_BYTES = 4L * 1024 * 1024
        const val MAX_SCRIPTS = 24
        private val REFUSALS = setOf(401, 403, 429, 503)
        private val SCRIPT = Regex("""(?:src|href)=["']([^"']+\.js(?:\?[^"']*)?)["']""")

        fun pageClient() = OkHttpAirportHttp.defaultClient().newBuilder()
            .connectTimeout(4, TimeUnit.SECONDS).readTimeout(8, TimeUnit.SECONDS).callTimeout(10, TimeUnit.SECONDS).build()

        /** The page's script files that [source] names, in the order to try them: per pattern, the last listed first. */
        fun scriptUrls(html: String, source: PageSource): List<String> {
            val base = URI(source.page)
            val own = SCRIPT.scan(html)
                .mapNotNull { hit -> runCatching { base.resolve(hit.groupValues[1]) }.getOrNull() }
                .filter { it.scheme == "https" && it.host.equals(base.host, ignoreCase = true) }
                .map { it.toString() }.toList().distinct()
            return source.scripts.flatMap { pattern -> own.filter { pattern.containsMatchIn(it) }.asReversed() }.distinct()
        }
    }
}

/**
 * An airport whose feed wants the value from its own page. The page is read when the airport is first asked, and the
 * value stays in memory. After a 401 or 403 the page is read once more; refused again, or a page that refuses or
 * carries no value, and the airport rests for [REST_MS]. A value in the remote settings (`airportWaitKeys`) is used
 * first, without reading the page.
 */
internal class PageValueAdapter(
    override val source: String,
    private val code: String,
    private val page: PageSource,
    private val reader: PageReader,
    private val fetcher: AirportFetcher,
    private val clock: () -> Long,
    private val requests: (value: String) -> List<KeyedRequest.Get>,
    private val parse: (bodies: List<String?>) -> List<Checkpoint>,
) : AirportAdapter {
    @Volatile private var held: String? = null
    @Volatile private var restUntil = 0L

    override fun needsPage(iata: String): Boolean = held == null && AirportKeys.of(code) == null

    override suspend fun fetch(iata: String): AirportWait? {
        if (clock() < restUntil) return null
        val value = held ?: AirportKeys.of(code) ?: read() ?: return null
        val bodies = ask(value) ?: run {
            held = null
            val again = read() ?: return null
            ask(again) ?: return rest()
        }
        val list = try {
            parse(bodies)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return null
        }
        return if (list.isEmpty()) null else AirportWait(code, list, source, clock())
    }

    /** The feed's replies, null for a call that failed; null altogether when the feed refused the value. */
    private suspend fun ask(value: String): List<String?>? = requests(value).map { req ->
        val reply = fetcher.reply(req.url, req.headers)
        if (reply?.status == 401 || reply?.status == 403) return null
        reply?.body
    }

    private suspend fun read(): String? {
        val result = reader.read(page)
        if (result.refused) rest()
        held = result.value
        return result.value
    }

    private fun rest(): Nothing? {
        held = null
        restUntil = clock() + REST_MS
        return null
    }

    companion object {
        const val REST_MS = 60 * 60_000L
    }
}
