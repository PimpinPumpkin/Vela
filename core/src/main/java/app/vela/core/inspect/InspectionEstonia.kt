package app.vela.core.inspect

import app.vela.core.model.LatLng
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/*
 * Estonia. The Agriculture and Food Board (PTA) publishes its precepts, the orders it serves after a failed check, on the public list of its
 * register (jvis.agri.ee). It is a PENALTY-type list like Ireland's, Germany's and Hungary's: a premises on it shows a gray row, and every other premises shows
 * nothing (absence says nothing). The list's search is one JSON POST whose filter takes the premises name as a WHOLE word anywhere in the name (case does not
 * matter; a part of a word finds nothing) and a creation date range; the reply is 200 rows at most a page, one row per finding, newest first. The POST needs the
 * anti-forgery token the site sets as the XSRF-TOKEN cookie on a first bare POST, sent back as a header; it is kept [SESSION_MS] in memory.
 * A place is asked only inside Estonia and only with a street and house number: one POST filtered by the longest whole word of its name over the last 3 years,
 * a second page only when the first holds no match and the filter found more rows than it returned. The premises name AND the street and house number must
 * agree through [InspectionMatcher] (the register's address text is free text, read by [street]); a name alone never matches.
 * The reply also carries the register number of the person served and, for a private person, the name as initials, plus the finding text in Estonian: the model
 * below has no field for any of them, so they are never read, kept, logged or shown, and no row is built from the operator's name.
 */
@Serializable
internal class EePrecept(
    val tegevuskohaNimi: String? = null,
    val aadressTekst: String? = null,
    val ettekirjutuseDokumendiNr: String? = null,
    val ettekirjutuseLoomiseAeg: Long? = null,
)

@Serializable
internal class EeReply(val total: Int = 0, val data: List<EePrecept> = emptyList())

internal class EstoniaOrdersSource(
    private val http: InspectionHttp,
    private val clock: () -> Long = System::currentTimeMillis,
) : FoodInspectionSource {
    override val id = "ee-pta-orders"

    /** The Estonian rectangle cut by the country outline, so Helsinki, Riga and Ivangorod across the Narva river (inside or beside the rectangle) ask nothing. */
    override fun covers(lat: Double, lng: Double, country: String?) = bbox(lat, lng, 57.5, 21.7, 59.8, 28.3) && inCountry(lat, lng, "EE")

    private val lock = Mutex()
    private var token: Pair<String, Long>? = null

    override suspend fun lookup(name: String, address: String?, lat: Double, lng: Double): InspectionRecord? = lookupPlain(plainSpaces(name)!!, address, lat, lng)

    private suspend fun lookupPlain(name: String, address: String?, lat: Double, lng: Double): InspectionRecord? {
        val parts = split(address) ?: return null
        if (InspectionMatcher.addressKey(parts.first) == null) return null
        val word = queryWord(name) ?: return null
        val form = http as? InspectionForm ?: return null
        val cutoff = Instant.ofEpochMilli(clock()).atZone(ZONE).toLocalDate().minusYears(YEARS)
        val here = parts.first + parts.second.joinToString("") { ", $it" }
        val rows = ArrayList<EePrecept>()
        for (page in 1..2) {
            val reply = search(form, word, cutoff, page)
            rows += reply.data.filter { it.tegevuskohaNimi != null && it.ettekirjutuseDokumendiNr != null && dayOf(it) != null && dayOf(it)!! >= cutoff }
            InspectionMatcher.lastCandidates = rows.size
            pick(name, here, LatLng(lat, lng), rows)?.let { return toRecord(it) }
            if (page * PAGE_SIZE >= reply.total) break
        }
        return null
    }

    /** The rows of the premises the place is: its name AND its street and house number agree through the matcher. */
    internal fun pick(name: String, here: String, at: LatLng, rows: List<EePrecept>): List<EePrecept>? {
        val byKey = rows.mapNotNull { r ->
            val st = street(r.aadressTekst)?.first ?: return@mapNotNull null
            (r.tegevuskohaNimi!!.trim() + "|" + st) to r
        }.groupBy({ it.first }, { it.second })
        val cands = byKey.map { (k, v) -> Premises(v.first().tegevuskohaNimi!!.trim(), street(v.first().aadressTekst)!!.first, Double.NaN, Double.NaN, k) }
        val p = InspectionMatcher.match(name, here, at, cands) ?: return null
        return byKey[p.key]
    }

    private suspend fun session(form: InspectionForm): String = lock.withLock {
        token?.let { (t, at) -> if (clock() - at in 0 until SESSION_MS) return@withLock t }
        // A bare POST answers 404 and sets the XSRF-TOKEN cookie (measured 2026-12-03); any other answer that is not a refusal still sets it.
        try {
            form.post(URL, body("", LocalDate.of(2000, 1, 1), 1, 1), JSON_TYPE)
        } catch (e: CancellationException) {
            throw e
        } catch (e: InspectionFetchException) {
            if (e.message?.startsWith("backoff") == true) throw e
        }
        val t = form.cookie(URL, "XSRF-TOKEN")?.takeIf { it.isNotEmpty() } ?: throw InspectionFetchException("no token")
        token = t to clock()
        t
    }

    private suspend fun search(form: InspectionForm, word: String, cutoff: LocalDate, page: Int): EeReply {
        val t = session(form)
        val reply = try {
            form.postWith(URL, body(word, cutoff, page, PAGE_SIZE), JSON_TYPE, mapOf("X-Requested-With" to "XMLHttpRequest", "X-XSRF-TOKEN" to t), CAP)
        } catch (e: CancellationException) {
            throw e
        } catch (e: InspectionFetchException) {
            lock.withLock { token = null }
            throw e
        }
        if (reply.isNullOrBlank()) {
            lock.withLock { token = null }
            throw InspectionFetchException("search refused")
        }
        return parse(reply)
    }

    private fun body(word: String, cutoff: LocalDate, page: Int, size: Int) = buildJsonObject {
        put("filter", buildJsonObject {
            if (word.isNotEmpty()) put("tegevuskohaNimi", word)
            put("ettekirjutuseLoomiseAegAlgusKp", cutoff.atStartOfDay(ZONE).toInstant().toEpochMilli())
        })
        put("sort", JsonArray(listOf(buildJsonObject { put("field", "id"); put("direction", "descending") })))
        put("page", buildJsonObject { put("number", page); put("size", size) })
    }.toString()

    internal fun parse(reply: String): EeReply = try {
        JSON.decodeFromString<EeReply>(reply)
    } catch (e: IllegalArgumentException) {
        throw InspectionFetchException("bad json")
    }

    private fun dayOf(r: EePrecept): LocalDate? = r.ettekirjutuseLoomiseAeg?.let { Instant.ofEpochMilli(it).atZone(ZONE).toLocalDate() }

    /** One order per document number, newest first: the register lists a row per finding, so a document with three findings is one order. */
    internal fun toRecord(rows: List<EePrecept>): InspectionRecord? {
        val orders = rows.distinctBy { it.ettekirjutuseDokumendiNr }.mapNotNull { r -> dayOf(r)?.let { it to r.ettekirjutuseDokumendiNr!!.trim() } }.sortedByDescending { it.first }
        val newest = orders.firstOrNull() ?: return null
        val head = "Official order (Estonia, Agriculture and Food Board): " + newest.first.format(DAY)
        val count = orders.size
        val status = (if (count == 1) "1 official order" else "$count official orders") + " in the last $YEARS years, newest no. ${newest.second}"
        val entries = orders.map { (d, nr) -> InspectionEntry(d.toString(), "Official order no. $nr", null, null) }
        return InspectionRecord(AUTHORITY, null, status, head, null, newest.first.toString(), entries, PAGE, null, "PENALTY")
    }

    /** The longest whole word of the name that is no stop word and no plain kind-of-premises word, as written; the filter takes whole words only. */
    internal fun queryWord(name: String): String? {
        val keep = partWords(name).toSet() // "McDonald" of "McDonald's": whole words between the marks, or such a name was never asked
        val words = name.split(Regex("[^\\p{L}\\p{N}]+")).filter { it.length >= 3 && InspectionMatcher.fold(it) in keep }
        return words.filter { InspectionMatcher.fold(it) !in KINDS }.maxByOrNull { it.length } ?: words.maxByOrNull { it.length }
    }

    companion object {
        const val URL = "https://jvis.agri.ee/jvis/api/avalik/ettekirjutused/otsing"
        const val PAGE = "https://jvis.agri.ee/jvis/avalik.html"
        const val AUTHORITY = "Agriculture and Food Board of Estonia, precepts"
        const val SESSION_MS = 10L * 60 * 1000
        const val PAGE_SIZE = 100
        const val CAP = 3_000_000L
        const val YEARS = 3L
        private const val JSON_TYPE = "application/json;charset=utf-8"
        private val ZONE = ZoneId.of("Europe/Tallinn")
        private val DAY = DateTimeFormatter.ofPattern("d MMM yyyy", Locale.ENGLISH)
        private val JSON = Json { ignoreUnknownKeys = true; isLenient = true }
        private val POSTAL = Regex("^\\d{5}\\b")
        private val FLAT = Regex("(?<=\\d[A-Za-z]?)\\s*/\\s*\\w+")

        /** Plain Estonian words for the kind of premises: too common to pick the register's rows by. */
        private val KINDS = setOf("kohvik", "restoran", "pubi", "baar", "pood", "kauplus", "soogikoht", "sookla", "pizzeria", "toidupood", "toitlustus", "kohvikbaar", "bistroo", "ladu", "kook")

        /** The street word read as an English kind of street, so the matcher's own street-word handling applies: tn street, mnt road, pst boulevard, tee road. */
        private val TYPES = mapOf(
            "tn" to "street", "tanav" to "street", "mnt" to "road", "maantee" to "road", "pst" to "boulevard", "puiestee" to "boulevard", "tee" to "road",
            "valjak" to "square",
        )

        /**
         * The street part of an address as the register or the map writes it and the other parts, or null without a street and house number. Both orders are read:
         * "Telliskivi tn 61b, Põhja-Tallinna linnaosa, Tallinn, Harju maakond" and "Harju maakond, Tallinn, Mustamäe linnaosa, Sõpruse pst 201". The street is the first
         * part that has a digit and is no postcode; the county, municipality, district and village parts are the rest. Its words are normalized ("Telliskivi street 61b"):
         * kinds of street as English words and a flat after the house number ("60a/5") dropped.
         */
        internal fun street(address: String?): Pair<String, List<String>>? {
            val parts = address?.split(',')?.map { it.trim() }?.filter { it.isNotEmpty() } ?: return null
            val at = parts.indexOfFirst { p -> p.any { it.isDigit() } && !POSTAL.containsMatchIn(p) }
            if (at < 0) return null
            val words = parts[at].replace(FLAT, "").split(Regex("\\s+")).filter { it.isNotEmpty() }.map { w ->
                val bare = w.trimEnd('.')
                TYPES[InspectionMatcher.fold(bare)] ?: bare
            }
            if (words.none { it.first().isDigit() }) return null
            return words.joinToString(" ") to parts.filterIndexed { i, _ -> i != at }
        }

        private fun split(address: String?): Pair<String, List<String>>? = street(plainSpaces(address))
    }
}

/** The sources of this file for the catalog. */
internal fun estoniaOrdersSources(http: InspectionHttp): List<FoodInspectionSource> = listOf(EstoniaOrdersSource(http))
