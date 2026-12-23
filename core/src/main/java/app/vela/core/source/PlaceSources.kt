package app.vela.core.source

import android.content.Context
import app.vela.core.config.Calibration
import app.vela.core.config.CalibrationStore
import app.vela.core.util.AtomicFiles
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import java.io.File
import java.security.MessageDigest
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Fills what a place page lacks from outside sources, one after the other: for the first thing missing, the first source in the calibrated
 * order that may be asked, then the rest from the next one. A paused source is passed over without a wait. Nothing here runs by itself.
 */
@Singleton
class PlaceSources internal constructor(
    private val http: SourceHttp,
    dir: File,
    private val now: () -> Long = System::currentTimeMillis,
    private val calibration: () -> Calibration = { CalibrationStore.latest },
    private val readers: List<PlaceReader> = READERS,
) {
    @Inject constructor(@ApplicationContext context: Context, client: OkHttpClient) : this(OkHttpSourceHttp(client), File(context.filesDir, "place_sources"))

    private val cache = SourceCache(File(dir, "places"))
    private val locks = readers.associate { it.key to Mutex() }

    init { SourceHealth.keepIn(File(dir, "health")) }

    /** Each source's answer as it arrives, only those that add something of [SourceAsk.need]. Ends by itself. */
    fun details(ask: SourceAsk): Flow<SourcePlace> = flow {
        SourceLog.skipped(ask.need.joinToString(",") { it.name.lowercase(Locale.ROOT) }, ask.place.category, leftOut(ask))
        val missing = ask.need.toMutableSet()
        val tried = HashSet<String>()
        while (tried.size < ask.most) {
            val reader = next(ask, missing, tried) ?: break
            tried += reader.key
            val new = answer(reader, ask)?.takeIf { a -> a.has().any { it in missing } } ?: continue
            if (!ask.every) missing.removeAll(new.has())
            emit(new)
        }
    }.flowOn(Dispatchers.IO)

    /** Forgets every kept answer (Settings, "clear data"). The sources' health stays. */
    fun clear() = cache.clear()

    /** What a source that may be asked now can still bring of [SourceAsk.need]: the page keeps room for exactly this. No request, no disk. */
    fun likely(ask: SourceAsk): Set<SourceNeed> = ask.need.filterTo(HashSet()) { next(ask, setOf(it), emptySet(), awake = true) != null }

    private fun ordered(need: SourceNeed): List<PlaceReader> = rules(SourceDefaults.SHARED).list("order." + need.name).mapNotNull { key -> readers.firstOrNull { it.key == key && need in it.gives } }

    private fun next(ask: SourceAsk, missing: Set<SourceNeed>, tried: Set<String>, awake: Boolean = false): PlaceReader? =
        SourceNeed.values().filter { it in missing }.firstNotNullOfOrNull { need ->
            ordered(need).firstOrNull { r ->
                r.key !in tried && ask.enabled(r.key) && !(ask.withoutGoogle && r.servesGoogle) && !(ask.lowData && r.heavy) &&
                    rules(r.key).let { !it.off && r.suits(ask, it) } && (!awake || SourceHealth.canTry(r.breaker, now()))
            }
        }

    /** The sources of this kind of place that are not asked, each with its reason. */
    private fun leftOut(ask: SourceAsk): List<String> = ask.need.flatMap(::ordered).distinct().mapNotNull { r ->
        val own = rules(r.key)
        val why = when {
            !r.suits(ask, own) -> null
            own.off -> "off"
            ask.withoutGoogle && r.servesGoogle -> "without Google"
            !ask.enabled(r.key) -> ask.why(r.key)
            ask.lowData && r.heavy -> "low data"
            !SourceHealth.canTry(r.breaker, now()) -> "pause"
            else -> null
        }
        why?.let { "${r.key}=$it" }
    }

    private fun rules(key: String) = SourceRules.of(key, calibration())

    /** One place at a time per site. Kept answer first, then the network, then the kept answer however old (its age is in it). */
    private suspend fun answer(reader: PlaceReader, ask: SourceAsk): SourcePlace? = locks.getValue(reader.key).withLock {
        val wanted = ask.need intersect reader.gives
        val began = now()
        fun say(got: SourcePlace?, outcome: String, requests: Int = 0): SourcePlace? = got.also { SourceLog.asked(reader.key, ask.place.category, wanted, outcome, now() - began, requests) }
        fun held(got: SourcePlace?) = if (got == null) "kept nothing" else "kept"
        val key = listOf(reader.key, ask.language, ask.place.featureId ?: "${ask.place.name}@${ask.place.location.lat},${ask.place.location.lng}").joinToString("|")
        val kept = cache.get(key)
        val age = now() - (kept?.at ?: 0L)
        val over = kept?.place?.until?.let { it <= now() } == true
        val old = kept?.place?.let { if (it.hoursOfWeek && age !in 0..KEEP_MS) it.copy(hours = emptyList()) else it }?.let { if (over) it.copy(facts = null) else it }
        if (kept != null && age in 0..KEEP_MS && !over && kept.asked.containsAll(wanted)) return@withLock say(old, held(old))
        if (!SourceHealth.canTry(reader.breaker, now())) return@withLock say(old, "paused, " + held(old))
        val net = SourceNet(http, rules(reader.key), rules(SourceDefaults.SHARED), ask.language, calibration().userAgent, ask.links)
        try {
            val got = reader.read(ask.place, wanted, net, now())
            val trouble = net.trouble
            if (trouble == null) SourceHealth.recordSuccess(reader.breaker) else failed(reader, trouble)
            // Half an answer never replaces a kept one, and is asked for again next time.
            if (trouble == null || kept?.place == null) cache.put(key, SourceCache.Kept(now(), if (trouble != null) emptySet() else if (reader.whole) reader.gives else wanted, got))
            say(got, if (got == null) "nothing" else "found", net.used)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val why = (e as? SourceStop)?.why ?: SourceTrouble.BROKEN
            failed(reader, why)
            say(old, "failed $why, " + held(old), net.used)
        }
    }

    private fun failed(reader: PlaceReader, why: SourceTrouble) {
        if (why == SourceTrouble.REFUSED || why == SourceTrouble.BROKEN) {
            SourceHealth.recordFailure(reader.breaker, now(), hardBlock = why == SourceTrouble.REFUSED)
        }
    }

    companion object {
        /** Six days: Wanderlog's hours are those of the next seven days, holidays included. */
        const val KEEP_MS = 6 * 86_400_000L
        val READERS: List<PlaceReader> = listOf(
            WanderlogSource, YandexMapsSource, KayakSource, TripadvisorSource, FreshaSource, NaverSource, KakaoSource, TripSource, KomootSource,
        ) + Directories.ALL
    }
}

/** Answers on disk, one small file each, the newest [MAX_FILES]; "the source does not have this place" is an answer too. */
internal class SourceCache(private val dir: File) {
    @Serializable
    class Kept(val at: Long, val asked: Set<SourceNeed>, val place: SourcePlace? = null)

    private val json = Json { ignoreUnknownKeys = true }

    private fun file(key: String) = File(dir, MessageDigest.getInstance("SHA-1").digest(key.toByteArray()).joinToString("") { "%02x".format(it) })

    @Synchronized
    fun get(key: String): Kept? = runCatching { file(key).takeIf { it.exists() }?.let { json.decodeFromString(Kept.serializer(), it.readText()) } }.getOrNull()

    @Synchronized
    fun put(key: String, kept: Kept) {
        runCatching {
            dir.mkdirs()
            AtomicFiles.writeText(file(key), json.encodeToString(Kept.serializer(), kept))
            val all = dir.listFiles().orEmpty()
            if (all.size > MAX_FILES) all.sortedBy { it.lastModified() }.take(all.size - MAX_FILES).forEach { it.delete() }
        }
    }

    @Synchronized
    fun clear() { dir.listFiles().orEmpty().forEach { it.delete() } }

    private companion object { const val MAX_FILES = 400 }
}
