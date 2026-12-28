package app.vela.core.feed

import app.vela.core.VelaConfig
import app.vela.core.config.CalibrationStore
import app.vela.core.data.LowDataMode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.security.MessageDigest
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneId
import java.util.concurrent.TimeUnit
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

/**
 * The feeds Vela reads live numbers from (SPEC 5.14). Each is published for reuse, and each asks to be
 * named: [credit] is shown wherever its numbers are, and links to [link]. A feed whose terms or robots
 * file say no to this does not belong here.
 */
enum class Feed(val credit: String, val link: String) {
    THEME_PARKS("Powered by ThemeParks.wiki", "https://themeparks.wiki/"),
    QUEUE_TIMES("Powered by Queue-Times.com", "https://queue-times.com/"),
    MOBIDATA_BW("MobiData BW, dl-de/by-2-0", "https://www.mobidata-bw.de/"),
    HONG_KONG("Transport Department, DATA.GOV.HK", "https://data.gov.hk/en/terms-and-conditions"),
    SINGAPORE("LTA, URA and HDB via data.gov.sg, Singapore Open Data Licence", "https://data.gov.sg/open-data-licence"),
    DGEG("Dire\u00e7\u00e3o-Geral de Energia e Geologia", "https://precoscombustiveis.dgeg.gov.pt/"),
}

/**
 * Asks the feeds. Nothing runs by itself: a card that is opened asks for what it shows. A reply is kept
 * on the phone for as long as its reader says, an address is asked by one caller at a time, and a
 * server that refuses is left alone for [QUIET_MS]. [enabled] is the person's switch for each feed.
 */
class OpenFeeds internal constructor(
    private val dir: File,
    private val enabled: (Feed) -> Boolean,
    private val clock: () -> Long,
    private val get: (String) -> Reply,
) {
    /** What a server said; [body] only with a success. */
    class Reply(val status: Int, val body: String?)

    constructor(http: OkHttpClient, dir: File, enabled: (Feed) -> Boolean) : this(dir, enabled, System::currentTimeMillis, overHttp(http))

    private val locks = HashMap<String, Mutex>()
    private val quietUntil = HashMap<Feed, Long>()

    fun now(): Long = clock()

    /** Not with "Use less data", and not while its dial (`feed...`) is 0. */
    fun on(feed: Feed): Boolean = enabled(feed) && !LowDataMode.enabled && CalibrationStore.latest.let { c ->
        when (feed) {
            Feed.THEME_PARKS -> c.tune("feedThemeParks", 1.0)
            Feed.QUEUE_TIMES -> c.tune("feedQueueTimes", 1.0)
            Feed.MOBIDATA_BW -> c.tune("feedMobidataBw", 1.0)
            Feed.HONG_KONG -> c.tune("feedHongKong", 1.0)
            Feed.SINGAPORE -> c.tune("feedSingapore", 1.0)
            Feed.DGEG -> c.tune("feedDgeg", 1.0)
        }
    } >= 0.5

    /**
     * What [parse] reads at [url]: in the kept reply while it is younger than [keepMs], else in a new
     * one. Null when the feed is off, does not answer or answers something else; an old reply is never
     * passed off as new.
     */
    suspend fun <T : Any> read(feed: Feed, url: String, keepMs: Long, parse: (JsonElement) -> T?): T? {
        if (!on(feed)) return null
        return synchronized(locks) { locks.getOrPut(url) { Mutex() } }.withLock {
            withContext(Dispatchers.IO) {
                kept(url, keepMs)?.let { body -> parsed(body, parse)?.let { return@withContext it } }
                if (clock() < (synchronized(quietUntil) { quietUntil[feed] } ?: 0L)) return@withContext null
                val r = try { get(url) } catch (e: CancellationException) { throw e } catch (e: Exception) { return@withContext null }
                if (r.status in REFUSED) synchronized(quietUntil) { quietUntil[feed] = clock() + QUIET_MS }
                val body = r.body ?: return@withContext null
                parsed(body, parse)?.also { keep(url, body) }
            }
        }
    }

    private fun <T> parsed(body: String, parse: (JsonElement) -> T?): T? = runCatching { parse(Json.parseToJsonElement(body)) }.getOrNull()

    private fun file(url: String) = File(dir, MessageDigest.getInstance("SHA-1").digest(url.toByteArray()).joinToString("") { "%02x".format(it) })

    private fun kept(url: String, keepMs: Long): String? = runCatching {
        val f = file(url).takeIf { it.isFile } ?: return null
        GZIPInputStream(f.inputStream()).bufferedReader().use { r ->
            if (clock() - r.readLine().toLong() in 0..keepMs) r.readText() else null
        }
    }.getOrNull()

    private fun keep(url: String, body: String) {
        runCatching {
            dir.mkdirs()
            GZIPOutputStream(file(url).outputStream()).bufferedWriter().use { it.write("${clock()}\n"); it.write(body) }
            val all = dir.listFiles().orEmpty().sortedBy { it.lastModified() }
            all.take((all.size - MAX_FILES).coerceAtLeast(0)).forEach { it.delete() }
        }
    }

    companion object {
        const val QUIET_MS = 30 * 60_000L
        private const val MAX_FILES = 60
        private const val MAX_BYTES = 6L * 1024 * 1024
        private val REFUSED = setOf(401, 403, 429, 503)

        private fun overHttp(client: OkHttpClient): (String) -> Reply {
            val http = client.newBuilder().cookieJar(okhttp3.CookieJar.NO_COOKIES).callTimeout(20, TimeUnit.SECONDS).build()
            return { url ->
                // The app's own name: every one of these servers may know who asks.
                http.newCall(Request.Builder().url(url).header("User-Agent", VelaConfig.VELA_UA).header("Accept", "application/json").build()).execute().use { r ->
                    val src = r.body?.source()
                    src?.request(MAX_BYTES + 1)
                    Reply(r.code, if (r.isSuccessful && src != null && src.buffer.size <= MAX_BYTES) src.readUtf8() else null)
                }
            }
        }
    }
}

internal fun JsonElement?.at(path: String): JsonElement? = path.split('.').fold(this) { e, k ->
    when (e) {
        is JsonObject -> e[k]
        is JsonArray -> k.toIntOrNull()?.let { e.getOrNull(it) }
        else -> null
    }
}?.takeIf { it !is JsonNull }

internal fun JsonElement?.rows(path: String = ""): List<JsonElement> = ((if (path.isEmpty()) this else at(path)) as? JsonArray).orEmpty()
internal fun JsonElement?.text(path: String): String? = (at(path) as? JsonPrimitive)?.content?.trim()?.ifEmpty { null }
internal fun JsonElement?.number(path: String): Double? = text(path)?.toDoubleOrNull()?.takeIf { it.isFinite() }

/** A time with its own offset, or the wall clock of [zone]; ms. */
internal fun timeOf(s: String?, zone: String): Long? {
    val t = s?.trim()?.replace(' ', 'T') ?: return null
    return runCatching { OffsetDateTime.parse(t).toInstant().toEpochMilli() }.getOrNull()
        ?: runCatching { LocalDateTime.parse(t).atZone(ZoneId.of(zone)).toInstant().toEpochMilli() }.getOrNull()
}
