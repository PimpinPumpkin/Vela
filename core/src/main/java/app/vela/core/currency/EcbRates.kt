package app.vela.core.currency

import app.vela.core.VelaConfig
import app.vela.core.data.CappedInputStream
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * The ECB's reference rates of one working day: units of each currency per one euro. The euro itself is implicit. [fallback] (the second
 * source's rates of [fallbackDate]) fills ONLY the currencies the ECB file lacks; a currency the ECB carries is never read from it.
 */
data class EcbRates(
    val date: String,
    val perEuro: Map<String, Double>,
    val fallback: Map<String, Double> = emptyMap(),
    val fallbackDate: String? = null,
) {
    private fun rate(code: String): Double? = if (code == "EUR") 1.0 else perEuro[code] ?: fallback[code]

    fun has(code: String): Boolean = rate(code) != null

    /** True when [code] is read from the second source (the ECB file lacks it). */
    fun fromFallback(code: String): Boolean = code != "EUR" && !perEuro.containsKey(code) && fallback.containsKey(code)

    /** These rates plus the second source's [extra] for the currencies the ECB lacks. */
    fun withFallback(extra: FallbackRates): EcbRates = copy(fallback = extra.perEuro, fallbackDate = extra.date)

    /** [amount] of [from] in [to] through the euro; null when neither source carries a currency (no guess). */
    fun convert(amount: Double, from: String, to: String): Double? {
        if (from == to) return amount
        val f = rate(from) ?: return null
        val t = rate(to) ?: return null
        return amount / f * t
    }

    /** Every currency the ECB file carries, the euro included, sorted (the Home currency list). */
    val codes: List<String> get() = (perEuro.keys + "EUR").sorted()
}

object EcbRatesParser {
    private val DAY = Regex("""<Cube\s+time=['"](\d{4}-\d{2}-\d{2})['"]""")
    private val RATE = Regex("""<Cube\s+currency=['"]([A-Z]{3})['"]\s+rate=['"]([0-9]+(?:\.[0-9]+)?)['"]""")

    /** The reference-rate file's day and rates; null when the day or every rate is missing (an error page, a changed layout). */
    fun parse(xml: String): EcbRates? {
        val date = DAY.find(xml)?.groupValues?.get(1) ?: return null
        val rates = LinkedHashMap<String, Double>()
        for (m in RATE.findAll(xml)) {
            val v = m.groupValues[2].toDoubleOrNull() ?: continue
            if (v > 0.0) rates[m.groupValues[1]] = v
        }
        return if (rates.isEmpty()) null else EcbRates(date, rates)
    }
}

/**
 * The saved rates and the one rule for asking again: [refresh] reads the file at most once per [REFRESH_MS] and only when called
 * (the viewer calls it when the user turns the currency button on, never at launch or in the background). A failed or unreadable
 * fetch returns the saved rates however old; the caller shows their date.
 */
class EcbRateStore(
    private val file: File,
    private val fetch: () -> String?,
    private val clock: () -> Long = { System.currentTimeMillis() },
) {
    data class Saved(val fetchedAtMs: Long, val rates: EcbRates)

    /** The saved copy: a header line `ecb1 <fetched ms>` then the file as received; null when absent or unreadable. */
    fun saved(): Saved? = runCatching {
        if (!file.isFile) return null
        val text = file.readText()
        val head = text.substringBefore('\n')
        if (!head.startsWith("ecb1 ")) return null
        val at = head.removePrefix("ecb1 ").trim().toLongOrNull() ?: return null
        val rates = EcbRatesParser.parse(text.substringAfter('\n')) ?: return null
        Saved(at, rates)
    }.getOrNull()

    fun refresh(): Saved? {
        val have = saved()
        val now = clock()
        if (have != null && now - have.fetchedAtMs in 0 until REFRESH_MS) return have
        val xml = runCatching(fetch).getOrNull() ?: return have
        val rates = EcbRatesParser.parse(xml) ?: return have
        if (have != null && rates.date < have.rates.date) return have // never step back to an older day
        runCatching {
            file.parentFile?.mkdirs()
            val tmp = File(file.path + ".tmp")
            tmp.writeText("ecb1 $now\n$xml")
            if (!tmp.renameTo(file)) { file.writeText("ecb1 $now\n$xml"); tmp.delete() }
        }
        return Saved(now, rates)
    }

    companion object {
        const val REFRESH_MS = 12L * 3_600_000L
    }
}

/** The one request: the ECB's daily file (about 2 KB, one request a refresh), read through a byte cap with a short timeout and no retry. */
object EcbRateClient {
    const val URL = "https://www.ecb.europa.eu/stats/eurofxref/eurofxref-daily.xml"
    private const val CAP_BYTES = 64L * 1024L

    fun fetch(base: OkHttpClient): String? = runCatching {
        val client = base.newBuilder().callTimeout(15, TimeUnit.SECONDS).connectTimeout(8, TimeUnit.SECONDS).readTimeout(12, TimeUnit.SECONDS).build()
        client.newCall(Request.Builder().url(URL).header("User-Agent", VelaConfig.VELA_UA).build()).execute().use { resp ->
            if (!resp.isSuccessful) return null
            val body = resp.body ?: return null
            CappedInputStream(body.byteStream(), CAP_BYTES).use { it.readBytes().toString(Charsets.UTF_8) }
        }
    }.getOrNull()
}
