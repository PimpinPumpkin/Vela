package app.vela.core.inspect

import app.vela.core.model.LatLng
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import java.text.Normalizer
import java.util.Locale

/*
 * Generic readers for official open-data inspection feeds. Four query shapes (Socrata, ArcGIS FeatureServer, Opendatasoft, CKAN
 * datastore) are driven by one small declarative entry per authority (see InspectionAuthorities.kt): adding an authority is a config
 * entry plus a fixture, not a new class. Light-client rules as the other sources: one request per lookup, capped body (InspectionHttp),
 * 6 s timeout, 6 h backoff on 403 or 429.
 */

@Serializable
internal class ColsDef(
    /** Fields that identify one premises (joined); empty = name + address. */
    val key: List<String> = emptyList(),
    /** Name fields; every distinct value is offered to the matcher (trade name and legal name). */
    val name: List<String>,
    val address: List<String> = emptyList(),
    val lat: String? = null,
    val lng: String? = null,
    /** A GeoJSON point, a {latitude, longitude} / {lat, lon} object, or "__geometry" (ArcGIS x/y). */
    val point: String? = null,
    /** The inspection date field; blank for a premises table that only locates (see [JoinDef]). */
    val date: String = "",
    /** A per-inspection violation count field. */
    val violations: String? = null,
    /** When every row is one violation: a field that is non-empty on violation rows. */
    val violationRows: String? = null,
)

@Serializable
internal class ScoreDef(val field: String, val passMin: Double, val okMin: Double, val label: String = "Score", val invert: Boolean = false)

@Serializable
internal class ClosedDef(val field: String, val values: List<String>)

@Serializable
internal class ScaleDef(
    val closed: ClosedDef? = null,
    /** Field whose value, folded to lower case without accents, maps to PASS / CONDITIONAL / FAIL / CLOSED; the raw words travel as the title. */
    val field: String? = null,
    val words: Map<String, String> = emptyMap(),
    val score: ScoreDef? = null,
    /** Folded raw word to the title shown ("he_fail" to "Failed inspection"); a word without a label shows as published. */
    val labels: Map<String, String> = emptyMap(),
    /** A feed where every row is one outcome (convictions): the status name and the title shown. */
    val fixed: String? = null,
    val fixedText: String? = null,
    /** A count-only feed: the numeric field and the noun ("critical violation"): shown as the authority's own fact with a neutral status, never a grade. */
    val countField: String? = null,
    /** The noun of a count; with no [countField] the violation rows of a visit are counted ("violation"). */
    val countNoun: String? = null,
    /** A numeric field the authority publishes without a grade (a 0 to 100 score): shown as [factText] with {n} replaced, neutral. */
    val factField: String? = null,
    val factText: String? = null,
    /** The words name a rating (stars) the authority gives without an outcome: the status is dropped, the sheet shows it neutral. */
    val neutral: Boolean = false,
)

/** The inspections table of a two-step authority: premises are found by position, the matched premises' key is looked up here. */
@Serializable
internal class JoinDef(
    /** socrata or arcgis. */
    val kind: String,
    val endpoint: String,
    /** The key field in the inspections table; equals the premises layer's first key field. */
    val on: String,
    val date: String,
    val violations: String? = null,
    val violationRows: String? = null,
    val limit: Int = 60,
    val scale: ScaleDef,
)

@Serializable
internal class AuthorityDef(
    val id: String,
    val authority: String,
    val url: String? = null,
    /** south, west, north, east boxes the authority covers. */
    val boxes: List<List<Double>>,
    /** socrata, arcgis, ods or ckan. */
    val kind: String,
    val endpoint: String,
    /** Location column (Socrata within_circle) or geo field (Opendatasoft within_distance); null = search by name. */
    val geo: String? = null,
    val nameCol: String? = null,
    /** Name search only: a column that also holds the house number, to narrow a chain's hits to this street address. */
    val addrCol: String? = null,
    val radius: Int = 80,
    /** ckansql: the datastore resource id the SQL reads. */
    val resource: String? = null,
    val limit: Int = 200,
    val where: String? = null,
    val cols: ColsDef,
    val scale: ScaleDef = ScaleDef(),
    val join: JoinDef? = null,
    /** RESULT, CLOSED_BY_ORDER (a published closure or disposition list) or CERTIFIED (a published list of premises that earned a rating). */
    val recordKind: String = "RESULT",
    /** ArcGIS position query: also sort newest first (a feed with a row per violation would otherwise cut the latest visit off at [limit]). */
    val order: Boolean = false,
    /** ISO code the point must also be in (a box that takes in a neighbor, as New York State's takes in Ontario); null = the boxes alone. */
    val country: String? = null,
)

internal class Verdict(val status: InspectionStatus?, val text: String, val grade: String?)

/** "No critical violations", "1 critical violation", "2 critical violations". */
internal fun countText(n: Int, noun: String): String = if (n == 0) "No ${noun}s" else if (n == 1) "1 $noun" else "$n ${noun}s"

private val MARKS = Regex("\\p{M}+")

internal fun foldWords(s: String): String =
    Normalizer.normalize(s.lowercase(Locale.ROOT), Normalizer.Form.NFD).replace(MARKS, "").replace("'", "").replace("’", "").replace(Regex("\\s+"), " ").trim()

internal fun JsonElement?.prim(): String? = (this as? JsonPrimitive)?.takeIf { it !is JsonNull }?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }

/** A dotted path into nested objects ("geores.lat"). */
internal fun JsonObject.at(path: String): JsonElement? {
    var cur: JsonElement = this
    for (p in path.split('.')) cur = (cur as? JsonObject)?.get(p) ?: return null
    return cur
}

private val LATLNG_TEXT = Regex("^\\(\\s*(-?\\d+\\.\\d+)\\s*,\\s*(-?\\d+\\.\\d+)\\s*\\)$")
private val ISO_DAY = Regex("^(\\d{4})-(\\d{2})-(\\d{2})")
private val COMPACT_DAY = Regex("^(\\d{4})(\\d{2})(\\d{2})$")
private val US_DAY = Regex("^(\\d{1,2})/(\\d{1,2})/(\\d{4})")

/** yyyy-MM-dd from an ISO stamp, "20251024", "10/24/2025" or epoch milliseconds (ArcGIS). */
internal fun dayOf(e: JsonElement?): String? {
    val s = e.prim() ?: return null
    ISO_DAY.find(s)?.let { return "${it.groupValues[1]}-${it.groupValues[2]}-${it.groupValues[3]}" }
    COMPACT_DAY.find(s)?.let { return "${it.groupValues[1]}-${it.groupValues[2]}-${it.groupValues[3]}" }
    US_DAY.find(s)?.let { return "%s-%02d-%02d".format(Locale.ROOT, it.groupValues[3], it.groupValues[1].toInt(), it.groupValues[2].toInt()) }
    val ms = s.toDoubleOrNull()?.toLong() ?: return null
    if (ms < 100_000_000_000L) return null
    return java.time.Instant.ofEpochMilli(ms).atOffset(java.time.ZoneOffset.UTC).toLocalDate().toString()
}

private fun nice(raw: String): String =
    if (raw.length > 3 && raw == raw.uppercase(Locale.ROOT)) raw.lowercase(Locale.ROOT).replaceFirstChar { it.titlecase(Locale.ROOT) } else raw

internal fun verdictOf(row: JsonObject, s: ScaleDef): Verdict? {
    s.closed?.let { c ->
        val v = row.at(c.field).prim()?.let(::foldWords)
        if (v != null && v in c.values) return Verdict(InspectionStatus.CLOSED, "Closed by inspector", null)
    }
    if (s.field != null) {
        val raw = row.at(s.field).prim()
        val code = raw?.let { s.words[foldWords(it)] }
        if (raw != null && code != null) return Verdict(if (s.neutral) null else InspectionStatus.valueOf(code), s.labels[foldWords(raw)] ?: nice(raw), null)
    }
    if (s.factField != null && s.factText != null) {
        val n = row.at(s.factField).prim()?.toDoubleOrNull() ?: return null
        val shown = if (n % 1.0 == 0.0) n.toLong().toString() else n.toString()
        return Verdict(null, s.factText.replace("{n}", shown), shown)
    }
    if (s.countField != null && s.countNoun != null) {
        val n = row.at(s.countField).prim()?.toDoubleOrNull()?.toInt() ?: return null
        return Verdict(null, countText(n, s.countNoun), n.toString())
    }
    s.score?.let { sc ->
        val n = row.at(sc.field).prim()?.toDoubleOrNull() ?: return@let
        val v = if (sc.invert) -n else n
        val pass = if (sc.invert) -sc.passMin else sc.passMin
        val ok = if (sc.invert) -sc.okMin else sc.okMin
        val st = if (v >= pass) InspectionStatus.PASS else if (v >= ok) InspectionStatus.CONDITIONAL else InspectionStatus.FAIL
        val shown = if (n % 1.0 == 0.0) n.toLong().toString() else n.toString()
        return Verdict(st, "${sc.label} $shown", shown)
    }
    s.fixed?.let { return Verdict(InspectionStatus.valueOf(it), s.fixedText ?: it, null) }
    return null
}

/** A feed that lists one row per violation and no outcome: "N violations" as the authority's own fact, neutral. */
internal fun rowCount(s: ScaleDef, n: Int?): Verdict? =
    if (s.countField == null && s.countNoun != null && n != null) Verdict(null, countText(n, s.countNoun), n.toString()) else null

internal fun authorityFields(a: AuthorityDef): List<String> {
    val c = a.cols
    val all = c.key + c.name + c.address + listOfNotNull(c.lat, c.lng, c.point, c.date, c.violations, c.violationRows, a.scale.closed?.field, a.scale.field, a.scale.score?.field, a.scale.countField, a.scale.factField)
    return all.map { it.substringBefore('.') }.filter { it.isNotEmpty() && it != "__geometry" }.distinct()
}

/** One declarative authority read through one of the four query shapes. */
internal class GenericInspectionSource(
    internal val a: AuthorityDef,
    private val http: InspectionHttp,
    /** The newest date accepted as a visit: feeds carry scheduled visits dated ahead (Douglas County: 2026-12-07 on 2026-11-30). */
    private val newest: () -> String = { java.time.LocalDate.now().plusDays(1).toString() },
) : FoodInspectionSource {
    override val id = a.id
    override fun covers(lat: Double, lng: Double, country: String?) = a.boxes.any { bbox(lat, lng, it[0], it[1], it[2], it[3]) } && (a.country == null || inCountry(lat, lng, a.country))

    override suspend fun lookup(name: String, address: String?, lat: Double, lng: Double): InspectionRecord? {
        val url = queryUrl(name, address, lat, lng) ?: return null
        val body = http.get(url) ?: return null
        val root = try {
            Json.parseToJsonElement(body)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            throw InspectionFetchException("bad json")
        }
        if (a.join != null) return lookupJoined(root, name, address, lat, lng)
        val list = parse(root)
        val p = InspectionMatcher.match(name, address, LatLng(lat, lng), list.map { it.first }) ?: return null
        return list.first { it.first === p }.second
    }

    /** Two-step authority: the premises found by position, then the matched premises' inspections by key (one more request, only on a match). */
    private suspend fun lookupJoined(root: JsonElement, name: String, address: String?, lat: Double, lng: Double): InspectionRecord? {
        val list = premises(root)
        val p = InspectionMatcher.match(name, address, LatLng(lat, lng), list) ?: return null
        val url = joinUrl(p.key) ?: return null
        val body = http.get(url) ?: return null
        val second = try {
            Json.parseToJsonElement(body)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            throw InspectionFetchException("bad json")
        }
        return joinedRecord(second)
    }

    /** The premises table's rows as matcher candidates, each name offered; the key is the join value. */
    internal fun premises(root: JsonElement): List<Premises> {
        val c = a.cols
        return rows(root, a.kind).flatMap { o ->
            val key = c.key.firstNotNullOfOrNull { o.at(it).prim() } ?: return@flatMap emptyList()
            val addr = c.address.mapNotNull { o.at(it).prim() }.joinToString(" ").takeIf { it.isNotEmpty() }
            val (la, lo) = position(o)
            c.name.mapNotNull { o.at(it).prim() }.distinct().map { Premises(it, addr, la, lo, key) }
        }
    }

    internal fun joinUrl(key: String): String? {
        val j = a.join ?: return null
        val k = key.replace("'", "''")
        val fields = enc(listOfNotNull(j.on, j.date, j.violations, j.violationRows, j.scale.closed?.field, j.scale.field, j.scale.score?.field, j.scale.countField, j.scale.factField).map { it.substringBefore('.') }.distinct().joinToString(","))
        return when (j.kind) {
            "socrata" -> j.endpoint + "?\$select=" + fields + "&\$where=" + enc("${j.on}='$k'") + "&\$order=" + enc("${j.date} DESC") + "&\$limit=${j.limit}"
            "arcgis" -> j.endpoint + "/query?f=json&where=" + enc("${j.on}='$k'") + "&outFields=" + fields + "&returnGeometry=false&orderByFields=" + enc("${j.date} DESC") + "&resultRecordCount=${j.limit}"
            else -> null
        }
    }

    /** The newest visits of one premises from the inspections table. */
    internal fun joinedRecord(root: JsonElement): InspectionRecord? {
        val j = a.join ?: return null
        val limitDay = newest()
        val entries = rows(root, j.kind).groupBy { dayOf(it.at(j.date)) }.mapNotNull { (d, g) ->
            d ?: return@mapNotNull null
            if (d > limitDay) return@mapNotNull null
            val n = when {
                j.violations != null -> g.mapNotNull { it.at(j.violations).prim()?.toDoubleOrNull()?.toInt() }.maxOrNull()
                j.violationRows != null -> g.count { it.at(j.violationRows).prim() != null }
                else -> null
            }
            val v = g.firstNotNullOfOrNull { verdictOf(it, j.scale) } ?: rowCount(j.scale, n) ?: return@mapNotNull null
            Triple(d, v, n)
        }
        val last = entries.maxByOrNull { it.first } ?: return null
        return record(a.authority, entries.map { (d, v, n) -> InspectionEntry(d, v.text, v.status, n) }, last.second.text, last.second.grade, a.url)?.copy(kind = a.recordKind)
    }

    private fun c6(v: Double) = "%.6f".format(Locale.ROOT, v)

    private fun joiner(url: String) = if ('?' in url) "&" else "?"

    /** The one request for this place, or null when the place has nothing to search by. */
    internal fun queryUrl(name: String, address: String?, lat: Double, lng: Double): String? {
        val fields = authorityFields(a)
        val dateCol = a.cols.date.substringBefore('.')
        val extra = a.where
        return when (a.kind) {
            "socrata" -> {
                val clause = if (a.geo != null) {
                    "within_circle(${a.geo},${c6(lat)},${c6(lng)},${a.radius})"
                } else {
                    val col = a.nameCol ?: a.cols.name.first()
                    val toks = nameWords(name).takeIf { it.isNotEmpty() } ?: return null
                    val num = a.addrCol?.let { InspectionMatcher.addressKey(address)?.first }
                    likeAny("upper($col)", toks, "%s like '%%%s%%'") + (if (num != null && a.addrCol != null) " AND upper(${a.addrCol}) like '%$num%'" else "")
                }
                a.endpoint + "?\$select=" + enc(fields.joinToString(",")) + "&\$where=" + enc(if (extra != null) "($clause) AND ($extra)" else clause) +
                    (if (dateCol.isEmpty()) "" else "&\$order=" + enc("$dateCol DESC")) + "&\$limit=${a.limit}"
            }
            "ods" -> {
                val clause = if (a.geo != null) {
                    "within_distance(${a.geo}, geom'POINT(${c6(lng)} ${c6(lat)})', ${a.radius}m)"
                } else {
                    val col = a.nameCol ?: a.cols.name.first()
                    val toks = nameWords(name).takeIf { it.isNotEmpty() } ?: return null
                    val num = a.addrCol?.let { InspectionMatcher.addressKey(address)?.first }
                    "search($col, \"${toks.first()}\")" + (if (num != null && a.addrCol != null) " AND search(${a.addrCol}, \"$num\")" else "")
                }
                a.endpoint + "?where=" + enc(if (extra != null) "($clause) AND ($extra)" else clause) + "&select=" + enc(fields.joinToString(",")) +
                    (if (dateCol.isEmpty()) "" else "&order_by=" + enc("$dateCol desc")) + "&limit=${a.limit}"
            }
            "arcgis" -> {
                val geometry = a.cols.point == "__geometry"
                if (a.geo == null && a.nameCol != null) {
                    val toks = nameWords(name).takeIf { it.isNotEmpty() } ?: return null
                    val num = a.addrCol?.let { InspectionMatcher.addressKey(address)?.first }
                    val clause = likeAny("UPPER(${a.nameCol})", toks, "%s LIKE '%%%s%%'") + (if (num != null && a.addrCol != null) " AND UPPER(${a.addrCol}) LIKE '%$num%'" else "")
                    return a.endpoint + "/query?f=json&where=" + enc(if (extra != null) "($clause) AND ($extra)" else clause) + "&outFields=" + enc(fields.joinToString(",")) +
                        "&returnGeometry=$geometry&outSR=4326" + (if (dateCol.isEmpty()) "" else "&orderByFields=" + enc("$dateCol DESC")) + "&resultRecordCount=${a.limit}"
                }
                a.endpoint + "/query?f=json&where=" + enc(extra ?: "1=1") + "&geometry=" + enc("${c6(lng)},${c6(lat)}") +
                    "&geometryType=esriGeometryPoint&inSR=4326&spatialRel=esriSpatialRelIntersects&distance=${a.radius}&units=esriSRUnit_Meter" +
                    "&outFields=" + enc(fields.joinToString(",")) + "&returnGeometry=$geometry&outSR=4326" +
                    (if (a.order && dateCol.isNotEmpty()) "&orderByFields=" + enc("$dateCol DESC") else "") + "&resultRecordCount=${a.limit}"
            }
            "ckansql" -> {
                val toks = nameWords(name).takeIf { it.isNotEmpty() } ?: return null
                val num = a.addrCol?.let { InspectionMatcher.addressKey(address)?.first }
                val sel = fields.joinToString(",") { "\"$it\"" }
                val nameCol = a.nameCol ?: a.cols.name.first()
                val sql = "SELECT $sel FROM \"${a.resource}\" WHERE " + likeAny("UPPER(\"$nameCol\")", toks, "%s LIKE '%%%s%%'") +
                    (if (num != null && a.addrCol != null) " AND UPPER(\"${a.addrCol}\") LIKE '%$num%'" else "") +
                    " AND \"$dateCol\" IS NOT NULL" + (if (extra != null) " AND ($extra)" else "") + " ORDER BY \"$dateCol\" DESC LIMIT ${a.limit}"
                a.endpoint + "?sql=" + enc(sql)
            }
            "ckan" -> {
                val words = InspectionMatcher.queryWords(name).filter { it.length >= 3 }.take(2).joinToString(" ")
                if (words.isEmpty()) return null
                a.endpoint + joiner(a.endpoint) + "q=" + enc(words) + "&limit=${a.limit}&sort=" + enc("$dateCol desc")
            }
            else -> null
        }
    }

    /** The two longest words of a name, upper case, letters and digits only (a feed may spell either; one word alone misses "Truluck's" against "TRULUCKS"). */
    internal fun nameWords(name: String): List<String> =
        InspectionMatcher.nameTokens(name).map { it.uppercase(Locale.ROOT).filter { c -> c.isLetterOrDigit() } }
            .filter { it.length >= (if (it.any { c -> c.code > 0x2E7F }) 2 else 3) || mixed(it) }.distinct().let { all ->
                // a letters-and-digits word ("5W", "O12") names the business far better than "bar": it is asked alone
                all.firstOrNull { mixed(it) }?.let { listOf(it) } ?: all.sortedByDescending { it.length }.take(2)
            }

    private fun mixed(t: String) = t.length >= 2 && t.any { it.isDigit() } && t.any { it.isLetter() }

    /** "(col LIKE '%A%' OR col LIKE '%B%')" for the words, one word without the parentheses. */
    private fun likeAny(col: String, words: List<String>, fmt: String): String {
        val parts = words.map { String.format(Locale.ROOT, fmt, col, it) }
        return if (parts.size == 1) parts[0] else parts.joinToString(" OR ", "(", ")")
    }

    internal fun rows(root: JsonElement, kind: String = a.kind): List<JsonObject> = when (kind) {
        "arcgis" -> ((root as? JsonObject)?.get("features") as? JsonArray)?.mapNotNull { f ->
            val o = f as? JsonObject ?: return@mapNotNull null
            val attrs = o["attributes"] as? JsonObject ?: return@mapNotNull null
            val g = o["geometry"] as? JsonObject
            if (g == null) attrs else JsonObject(attrs + ("__geometry" to g))
        }
        "ods" -> ((root as? JsonObject)?.get("results") as? JsonArray)?.mapNotNull { it as? JsonObject }
        "ckan", "ckansql" -> (((root as? JsonObject)?.get("result") as? JsonObject)?.get("records") as? JsonArray)?.mapNotNull { it as? JsonObject }
        else -> (root as? JsonArray)?.mapNotNull { it as? JsonObject }
    } ?: emptyList()

    private fun position(o: JsonObject): Pair<Double, Double> {
        val c = a.cols
        if (c.lat != null && c.lng != null) {
            val la = o.at(c.lat).prim()?.toDoubleOrNull()
            val lo = o.at(c.lng).prim()?.toDoubleOrNull()
            if (la != null && lo != null && la != 0.0 && lo != 0.0) return la to lo
        }
        val p = c.point?.let { o.at(it) }
        val txt = p.prim()?.let { LATLNG_TEXT.find(it) }
        if (txt != null) return txt.groupValues[1].toDouble() to txt.groupValues[2].toDouble()
        when (p) {
            is JsonObject -> {
                val coords = p["coordinates"] as? JsonArray
                if (coords != null && coords.size >= 2) {
                    val lo = coords[0].prim()?.toDoubleOrNull()
                    val la = coords[1].prim()?.toDoubleOrNull()
                    if (la != null && lo != null) return la to lo
                }
                val la = (p["latitude"] ?: p["lat"] ?: p["y"]).prim()?.toDoubleOrNull()
                val lo = (p["longitude"] ?: p["lon"] ?: p["lng"] ?: p["x"]).prim()?.toDoubleOrNull()
                if (la != null && lo != null) return la to lo
            }
            else -> Unit
        }
        return Double.NaN to Double.NaN
    }

    internal fun parse(root: JsonElement): List<Pair<Premises, InspectionRecord>> {
        val c = a.cols
        val limitDay = newest()
        return rows(root).groupBy { o -> if (c.key.isNotEmpty()) c.key.joinToString("|") { o.at(it).prim() ?: "" } else (c.name.firstNotNullOfOrNull { o.at(it).prim() } ?: "") + "|" + c.address.joinToString(" ") { o.at(it).prim() ?: "" } }
            .flatMap { (key, rs) ->
                val first = rs.first()
                val perDay = rs.groupBy { if (c.date.isEmpty()) "" else dayOf(it.at(c.date)) }.mapNotNull { (d, g) ->
                    d ?: return@mapNotNull null
                    if (d > limitDay) return@mapNotNull null
                    val n = when {
                        c.violations != null -> g.mapNotNull { it.at(c.violations).prim()?.toDoubleOrNull()?.toInt() }.maxOrNull()
                        c.violationRows != null -> g.count { it.at(c.violationRows).prim() != null }
                        else -> null
                    }
                    val v = g.firstNotNullOfOrNull { verdictOf(it, a.scale) } ?: rowCount(a.scale, n) ?: return@mapNotNull null
                    Triple(d, v, n)
                }
                if (perDay.isEmpty()) return@flatMap emptyList()
                val entries = perDay.map { (d, v, n) -> InspectionEntry(d, v.text, v.status, n) }
                val last = perDay.maxByOrNull { it.first }!!
                val rec = record(a.authority, entries, last.second.text, last.second.grade, a.url)?.copy(kind = a.recordKind) ?: return@flatMap emptyList()
                val addr = c.address.mapNotNull { first.at(it).prim() }.joinToString(" ").takeIf { it.isNotEmpty() }
                val (la, lo) = position(first)
                // a feed's own "(Closed)" twin at an address is the previous tenant, never the business there now
                c.name.mapNotNull { first.at(it).prim() }.filter { !CLOSED_TWIN.containsMatchIn(it) }.distinct().map { Premises(it, addr, la, lo, key) to rec }
            }
    }

    private val CLOSED_TWIN = Regex("""[(\[]\s*closed\s*[)\]]""", RegexOption.IGNORE_CASE)
}

/** The authorities as sources. Called once from the catalog. */
fun genericInspectionSources(http: InspectionHttp): List<FoodInspectionSource> =
    InspectionAuthorities.all.map { GenericInspectionSource(it, http) } + InspectionBulkFeeds.all.map { BulkInspectionSource(it) } + extraInspectionSources(http) + world2InspectionSources(http)
