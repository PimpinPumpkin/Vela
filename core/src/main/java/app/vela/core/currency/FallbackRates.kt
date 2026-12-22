package app.vela.core.currency

import app.vela.core.VelaConfig
import app.vela.core.data.CappedInputStream
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.util.Currency
import java.util.concurrent.TimeUnit

/** The second source's day and rates: units of each ISO currency per one euro, for the currencies the ECB file lacks (the Taiwan dollar, the dong, the dirham). */
data class FallbackRates(val date: String, val perEuro: Map<String, Double>)

/** The wire shape of the fawazahmed0 currency API's `eur.json`: `{"date":"2026-12-04","eur":{"twd":35.6,...}}`, lowercase codes, crypto tokens included. */
@Serializable
private data class FxDto(val date: String = "", val eur: Map<String, Double?> = emptyMap())

object FallbackRatesParser {
    private val json = Json { ignoreUnknownKeys = true }

    /** Only codes the JVM knows as ISO 4217 currencies are kept (the file also lists crypto tokens); null for an error page or an empty file. */
    fun parse(text: String): FallbackRates? {
        val dto = runCatching { json.decodeFromString<FxDto>(text) }.getOrNull() ?: return null
        if (!Regex("""\d{4}-\d{2}-\d{2}""").matches(dto.date)) return null
        val rates = LinkedHashMap<String, Double>()
        for ((k, v) in dto.eur) {
            val code = k.uppercase()
            if (v == null || !v.isFinite() || v <= 0.0 || code == "EUR") continue
            if (code.length == 3 && runCatching { Currency.getInstance(code) }.isSuccess) rates[code] = v
        }
        return if (rates.isEmpty()) null else FallbackRates(dto.date, rates)
    }
}

/** The saved second-source rates, asked for again at most once per [REFRESH_MS]; a failed or unreadable fetch is never saved and returns the saved copy however old. */
class FallbackRateStore(
    private val file: File,
    private val fetch: () -> String?,
    private val clock: () -> Long = { System.currentTimeMillis() },
) {
    data class Saved(val fetchedAtMs: Long, val rates: FallbackRates)

    /** The saved copy: a header `fx1 <fetched ms> <day>` then one `CODE rate` line per currency; null when absent or unreadable. */
    fun saved(): Saved? = runCatching {
        if (!file.isFile) return null
        val lines = file.readLines()
        val head = lines.firstOrNull()?.split(' ') ?: return null
        if (head.size != 3 || head[0] != "fx1") return null
        val at = head[1].toLongOrNull() ?: return null
        val rates = LinkedHashMap<String, Double>()
        for (l in lines.drop(1)) {
            val p = l.split(' ')
            val v = p.getOrNull(1)?.toDoubleOrNull() ?: continue
            if (p[0].length == 3 && v > 0.0) rates[p[0]] = v
        }
        if (rates.isEmpty()) null else Saved(at, FallbackRates(head[2], rates))
    }.getOrNull()

    fun refresh(): Saved? {
        val have = saved()
        val now = clock()
        if (have != null && now - have.fetchedAtMs in 0 until REFRESH_MS) return have
        val text = runCatching(fetch).getOrNull() ?: return have
        val rates = FallbackRatesParser.parse(text) ?: return have
        if (have != null && rates.date < have.rates.date) return have // never step back to an older day
        runCatching {
            file.parentFile?.mkdirs()
            val body = "fx1 $now ${rates.date}\n" + rates.perEuro.entries.joinToString("\n") { "${it.key} ${it.value}" }
            val tmp = File(file.path + ".tmp")
            tmp.writeText(body)
            if (!tmp.renameTo(file)) { file.writeText(body); tmp.delete() }
        }
        return Saved(now, rates)
    }

    companion object {
        const val REFRESH_MS = 24L * 3_600_000L
    }
}

/** The one request: the public-domain currency API's euro file (about 7 KB, no key), the CDN first and its documented mirror when the CDN fails; byte cap, short timeouts, no retry. */
object FallbackRateClient {
    val URLS = listOf(
        "https://cdn.jsdelivr.net/npm/@fawazahmed0/currency-api@latest/v1/currencies/eur.json",
        "https://latest.currency-api.pages.dev/v1/currencies/eur.json",
    )
    private const val CAP_BYTES = 128L * 1024L

    fun fetch(base: OkHttpClient): String? {
        val client = base.newBuilder().callTimeout(15, TimeUnit.SECONDS).connectTimeout(8, TimeUnit.SECONDS).readTimeout(12, TimeUnit.SECONDS).build()
        for (url in URLS) {
            val text = runCatching {
                client.newCall(Request.Builder().url(url).header("User-Agent", VelaConfig.VELA_UA).build()).execute().use { resp ->
                    if (!resp.isSuccessful) return@use null
                    val body = resp.body ?: return@use null
                    CappedInputStream(body.byteStream(), CAP_BYTES).use { it.readBytes().toString(Charsets.UTF_8) }
                }
            }.getOrNull()
            if (text != null && FallbackRatesParser.parse(text) != null) return text
        }
        return null
    }
}
