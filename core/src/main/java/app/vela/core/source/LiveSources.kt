package app.vela.core.source

import android.content.Context
import app.vela.core.config.Calibration
import app.vela.core.config.CalibrationStore
import app.vela.core.data.LowDataMode
import app.vela.core.data.OsmChargers
import app.vela.core.model.LatLng
import app.vela.core.model.Place
import app.vela.core.source.SourceText.at
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.OkHttpClient
import java.io.File
import java.net.URI
import java.security.MessageDigest
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneId
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream
import javax.inject.Inject
import javax.inject.Singleton

/**
 * How busy a place is ([crowd], [week]), fuel prices ([pumps]) and parking prices and free spaces ([parking]) from other sites (SPEC 5.16), on
 * the rules, health record and refusal checks of [PlaceSources]. Nothing here runs by itself: each call asks the few sites that serve that point.
 */
@Singleton
class LiveSources internal constructor(
    private val http: SourceHttp,
    dir: File,
    internal val now: () -> Long = System::currentTimeMillis,
    private val calibration: () -> Calibration = { CalibrationStore.latest },
    internal val osmChargers: (Place) -> ChargerNow? = { null },
) {
    @Inject constructor(@ApplicationContext context: Context, client: OkHttpClient) :
        this(OkHttpSourceHttp(client, 6L * 1024 * 1024), File(context.filesDir, "place_sources"), osmChargers = { OsmChargers.fetch(client, it) })

    private val kept = KeptReplies(File(dir, "live"))
    private val locks = ConcurrentHashMap<String, Mutex>()

    init { SourceHealth.keepIn(File(dir, "health")) } // the same record as PlaceSources

    /** Forgets every kept reply (Settings, "clear data"). */
    fun clear() { kept.clear(); OsmChargers.clear() }

    /** The compiled rules of [key] with the calibration's on top; an address on a host the app was not built for is not taken over. */
    internal fun rules(key: String): SourceRules {
        val def = LiveDefaults.ALL.getValue(key)
        val hosts = def.getValue("hosts").split(',')
        return SourceRules(key, def + calibration().sources[key].orEmpty().filter { (k, v) ->
            k != "hosts" && (!k.startsWith("url") || runCatching { URI(v.substringBefore('{')).let { it.scheme == "https" && it.host in hosts } }.getOrDefault(false))
        })
    }

    /** Whether [key] may be asked about [at]: switched on, inside its part of the world, and never with "Use less data". */
    internal fun serves(key: String, at: LatLng, enabled: (String) -> Boolean): Boolean = !LowDataMode.enabled && rules(key).let {
        !it.off && enabled(it.text("switch").ifEmpty { key }) && LiveText.inBoxes(it.text("boxes"), at)
    }

    /** Runs [block] against source [key], one at a time per site, about a place of this [kind]. Whatever goes wrong inside is null, never an exception. */
    internal suspend fun <T> ask(key: String, kind: String? = null, block: suspend LiveAsk.() -> T?): T? {
        val r = rules(key)
        val breaker = SourceHealth.Site.valueOf(r.text("breaker"))
        val shared = SourceRules.of(SourceDefaults.SHARED, calibration())
        val own = SourceRules(SourceDefaults.SHARED, mapOf("walls" to shared.text("walls"), "timeoutMs" to r.text("timeoutMs").ifEmpty { shared.text("timeoutMs") }))
        // "Not for this one" can come as a 403 (a gym that switched its counter off): that is an answer, not a refusal.
        val none = r.text("none")
        val asked = SourceHttp { url, call ->
            http.get(url, call).let { if (it is SourceAnswer.Page && none.isNotEmpty() && none in it.body) SourceAnswer.Page(404, it.host, it.body) else it }
        }
        return locks.getOrPut(breaker.name) { Mutex() }.withLock {
            val net = SourceNet(asked, r, own, "en", calibration().userAgent)
            val began = now()
            val awake = SourceHealth.canTry(breaker, began)
            try {
                LiveAsk(r, net, breaker, kept, now).block().also { got ->
                    val found = if (got == null || (got as? Collection<*>)?.isEmpty() == true) "nothing" else "found"
                    SourceLog.asked(key, kind, emptyList(), net.trouble?.let { "failed $it, $found" } ?: if (awake) found else "paused, kept $found", now() - began, net.used)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                SourceLog.asked(key, kind, emptyList(), "failed ${e.javaClass.simpleName}", now() - began, net.used)
                null
            }
        }
    }
}

/** One source while it is being asked: kept replies first, then the network under the source's health record. */
internal class LiveAsk(val rules: SourceRules, private val net: SourceNet, private val breaker: SourceHealth.Site, private val kept: KeptReplies, val now: () -> Long) {
    /** How long a reply of this source answers again, [minutes] unless its rules say otherwise. */
    fun keep(minutes: Long): Long = rules.number("keepMin", minutes) * 60_000L

    /**
     * What [parse] reads in the reply behind [url]: the kept one while it is younger than [keepMs], else a new one, else the kept one however old
     * ([parse] gets the time it was read, and decides what is still worth showing). A reply [parse] gives null for has lost its shape: a failure.
     * What stands after a `#` in [url] is the JSON body of a question that has to be posted.
     */
    suspend fun <T : Any> reply(url: String, keepMs: Long, mark: String = rules.text("mark"), parse: (String, Long) -> T?): T? {
        val old = kept.get(url)
        fun read(body: String, at: Long): T? = try { parse(body, at) } catch (e: Exception) { null }
        if (old != null && now() - old.first in 0..keepMs) read(old.second, old.first)?.let { return it }
        if (SourceHealth.canTry(breaker, now())) {
            try {
                val body = net.page(url.substringBefore('#'), mark, mayMiss = true, json = url.substringAfter('#', "").ifEmpty { null })
                val got = body?.let { read(it, now()) ?: throw SourceStop(SourceTrouble.BROKEN) }
                SourceHealth.recordSuccess(breaker)
                if (body != null) kept.put(url, now(), body)
                return got
            } catch (e: SourceStop) {
                net.trouble = e.why
                if (e.why == SourceTrouble.REFUSED || e.why == SourceTrouble.BROKEN) {
                    SourceHealth.recordFailure(breaker, now(), hardBlock = e.why == SourceTrouble.REFUSED)
                }
            }
        }
        return old?.let { read(it.second, it.first) }
    }

    /** The address [name] around [at], rounded so that neighbors ask the same question (two decimals: about a kilometer). */
    fun url(name: String, at: LatLng, vararg more: Pair<String, String>): String {
        val digits = rules.number("digits", 2L).toInt(); val d = rules.text("reach").toDoubleOrNull() ?: 0.03
        fun n(x: Double) = String.format(Locale.US, "%.${digits}f", x)
        return rules.url(name, "LAT" to n(at.lat), "LNG" to n(at.lng), "S" to n(at.lat - d), "N" to n(at.lat + d), "W" to n(at.lng - d), "E" to n(at.lng + d), *more)
    }
}

/** Replies on disk by address, packed, with the time they were read; the newest [MAX_FILES]. */
internal class KeptReplies(private val dir: File) {
    private fun file(url: String) = File(dir, MessageDigest.getInstance("SHA-1").digest(url.toByteArray()).joinToString("") { "%02x".format(it) })

    @Synchronized
    fun get(url: String): Pair<Long, String>? = runCatching {
        file(url).takeIf { it.exists() }?.let { f -> GZIPInputStream(f.inputStream()).bufferedReader().use { it.readLine().toLong() to it.readText() } }
    }.getOrNull()

    @Synchronized
    fun put(url: String, at: Long, body: String) {
        runCatching {
            dir.mkdirs()
            val tmp = File(dir, "new"); val f = file(url)
            GZIPOutputStream(tmp.outputStream()).bufferedWriter().use { it.write("$at\n"); it.write(body) }
            if (!tmp.renameTo(f)) { f.delete(); tmp.renameTo(f) }
            val all = dir.listFiles().orEmpty()
            if (all.size > MAX_FILES) all.sortedBy { it.lastModified() }.take(all.size - MAX_FILES).forEach { it.delete() }
        }
    }

    @Synchronized
    fun clear() { dir.listFiles().orEmpty().forEach { it.delete() } }

    private companion object { const val MAX_FILES = 150 }
}

/** Small readings shared by the busy, fuel and parking readers. */
internal object LiveText {
    private val NUMBER = Regex("""-?\d+([.,]\d+)?""")

    /** [at] in one of the boxes "south,west,north,east;..."; no boxes = the whole world. */
    fun inBoxes(boxes: String, at: LatLng): Boolean = boxes.isEmpty() || boxes.split(';').any { b ->
        val (s, w, n, e) = b.split(',').map { it.trim().toDouble() }
        at.lat in s..n && at.lng in w..e
    }

    private fun broken(): Nothing = throw SourceStop(SourceTrouble.BROKEN)

    /** The rows of the list right after [mark] (`^` = the reply is the list), one at a time, so that a 4 MB list never stands in memory as a tree. A list that is not there, or that does not end, is an error. */
    fun rows(body: String, mark: String): Sequence<JsonElement> = sequence {
        var i = if (mark == "^") 0 else body.indexOf(mark).let { if (it < 0 || mark.isEmpty()) broken() else it + mark.length }
        while (i < body.length && (body[i].isWhitespace() || body[i] == ':' || body[i] == '\uFEFF')) i++
        if (body.getOrNull(i) != '[') broken()
        var depth = 0; var quoted = false; var start = i
        while (++i < body.length) {
            when (body[i]) {
                '\\' -> if (quoted) i++
                '"' -> quoted = !quoted
                '{', '[' -> if (!quoted && depth++ == 0) start = i
                '}', ']' -> if (!quoted) {
                    if (depth == 0) return@sequence
                    if (--depth == 0) yield(SourceText.json(body.substring(start, i + 1)) ?: broken())
                }
            }
        }
        broken()
    }

    /** The value at [path] as written, a number or `true` included. */
    fun plain(e: JsonElement?, path: String): String? = (e.at(path) as? JsonPrimitive)?.content

    /** Every condition of [ok] ("status=open;type!=TRUCK") holds for [e]. */
    fun holds(e: JsonElement?, ok: String): Boolean = ok.isEmpty() || ok.split(';').all { c ->
        if ("!=" in c) plain(e, c.substringBefore("!=")) != c.substringAfter("!=") else plain(e, c.substringBefore('=')) == c.substringAfter('=')
    }

    /** The texts at `a+b`, joined: a street and its number. */
    fun joined(e: JsonElement?, paths: String): String? = paths.split('+').mapNotNull { plain(e, it)?.trim() }.joinToString(" ").ifBlank { null }

    /** Plain degrees only: Croatia also has a few "45° 39.4112' N". */
    fun point(e: JsonElement?, r: SourceRules): LatLng? {
        val lat = e.at(r.text("lat")).num(); val lng = e.at(r.text("lng")).num()
        return if (lat == null || lng == null || lat !in -90.0..90.0 || lng !in -180.0..180.0) null else LatLng(lat, lng)
    }

    /** "1,595 €", "105" or a plain number. */
    fun number(e: JsonElement?): Double? = e.num() ?: e.str()?.let { NUMBER.find(it)?.value?.replace(',', '.')?.toDoubleOrNull() }

    /** A time in ms: epoch, ISO with an offset, or the wall clock of [zone]. With [local] the offset in the text is not believed (France, Bologna and Strasbourg call their local time UTC). */
    fun time(e: JsonElement?, zone: String, local: Boolean): Long? {
        e.num()?.let { return if (it > 1e11) it.toLong() else (it * 1000).toLong() }
        val s = e.str()?.trim()?.replace(' ', 'T')?.let { if (local) it.take(19) else it } ?: return null
        return runCatching { OffsetDateTime.parse(s).toInstant().toEpochMilli() }.getOrNull()
            ?: runCatching { LocalDateTime.parse(s).atZone(ZoneId.of(zone.ifEmpty { "UTC" })).toInstant().toEpochMilli() }.getOrNull()
    }
}
