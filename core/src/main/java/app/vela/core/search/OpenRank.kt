package app.vela.core.search

import app.vela.core.model.LatLng
import app.vela.core.model.Place
import app.vela.core.model.distanceTo
import java.text.Normalizer
import kotlin.math.log10

private val MARKS = Regex("\\p{Mn}+")
private val NON_WORD = Regex("[^\\p{L}\\p{N}\\p{Mc}]+")

/** Lowercase words without accents, in any script; numbers stay, so a house number counts. */
private fun wordsOf(s: String): List<String> =
    Normalizer.normalize(s.lowercase(), Normalizer.Form.NFD).replace(MARKS, "").split(NON_WORD).filter { it.isNotEmpty() }

/**
 * What kind of place a name says it is: "Northwestern Memorial Hospital" is no library and "Bondi Beach" no counselor, however exactly a
 * business there carries the name. Kinds only, in a few languages; a text without such a word, and a place without a kind, are never judged.
 */
object NameKind {
    /** [last]: the word ends the name ("... Hospital"); [first]: it begins it ("Teatro ..."); [kinds]: what a source calls such a place. */
    private class Kind(last: List<String>, val first: List<String>, val kinds: List<String>) {
        val last = last.map { wordsOf(it).first() } // folded as the names are
    }

    /** True when one of [kinds] begins a word of the source's kind [c] ("theat" both spellings, "park " no parking). */
    internal fun has(kinds: List<String>, c: String): Boolean = " $c ".let { t -> kinds.any { " $it" in t } }

    private val KINDS = listOf(
        Kind(listOf("hospital", "krankenhaus", "klinikum", "sykehus", "ziekenhuis", "病院"), listOf("hospital", "hopital", "ospedale", "klinikum"), listOf("hospital", "medical", "clinic", "health", "emergency")),
        Kind(listOf("beach", "strand", "ビーチ", "海水浴場"), listOf("playa", "plage", "praia", "spiaggia"), listOf("beach", "coast", "bay", "swimming")),
        Kind(listOf("museum", "美術館", "博物館", "ミュージアム"), listOf("museum", "musee", "museo", "museu"), listOf("museum", "gallery", "art ", "arts ", "exhibition", "historic")),
        Kind(listOf("airport", "flughafen", "空港"), listOf("aeropuerto", "aeroport", "aeroporto"), listOf("airport", "aerodrome", "airfield", "heliport")),
        Kind(listOf("university", "college", "大学"), listOf("universite", "universidad", "universidade", "universita", "universitat"), listOf("university", "college", "school", "education", "campus")),
        Kind(listOf("library", "bibliothek", "図書館"), listOf("biblioteca", "bibliotheque"), listOf("library")),
        Kind(listOf("theatre", "theater"), listOf("teatro", "theatre"), listOf("theat", "performing", "opera", "concert", "music venue", "cinema", "movie", "auditorium")),
        Kind(listOf("stadium", "arena"), listOf("stade", "estadio", "stadio"), listOf("stadium", "arena", "sport", "event")),
        Kind(listOf("cathedral", "church", "basilica"), listOf("cathedrale", "catedral", "basilica", "basilique", "iglesia", "eglise"), listOf("church", "cathedral", "basilica", "worship", "religi", "chapel")),
        Kind(listOf("zoo", "aquarium", "動物園", "水族館"), listOf("zoo", "aquarium"), listOf("zoo", "aquarium", "animal", "wildlife", "theme park")),
    )

    /** Words a source uses for anything worth a visit, and for a town or a district of the name: they contradict nothing. */
    private val ANYTHING = listOf("landmark", "attraction", "tourist", "point of interest", "suburb", "neighbo", "quarter", "city", "town", "village", "locality", "district", "yes ", "building", "park ", "monument")

    private fun of(name: String): Kind? {
        val w = wordsOf(name.substringBefore(',')).filter { it != "the" }
        if (w.isEmpty()) return null
        fun ends(k: Kind) = k.last.any { e -> if (e[0].code > 0x2E80) w.last().endsWith(e) else w.size > 1 && (w.last() == e || w.indexOf(e).let { i -> i >= 0 && w.getOrNull(i + 1) == "of" }) }
        return KINDS.firstOrNull(::ends) ?: if (w.size > 1) KINDS.firstOrNull { w.first() in it.first } else null
    }

    /** The kind [p] is known as, null when its source gave none. */
    private fun kindOf(p: Place) = p.category?.lowercase()?.takeIf { it.isNotBlank() && it != "address" }

    /** True when [name] says a kind and [p] is known to be of it. */
    fun agrees(name: String, p: Place): Boolean = of(name)?.let { k -> kindOf(p)?.let { c -> has(k.kinds, c) } } == true

    /** True when [name] says one kind and [p] is known to be of another. */
    fun against(name: String, p: Place): Boolean {
        val k = of(name) ?: return false
        val c = kindOf(p) ?: return false
        if (OpenFarName.isArea(p.osmKind) || has(k.kinds + ANYTHING, c)) return false
        return wordsOf(c).none { it in wordsOf(name) } // "Library Bar" is a bar
    }
}

/**
 * The order of the suggestions that come without Google (SPEC 5.6). A row's points, the fewest first: how the typed text fits its name (whole, as its
 * beginning, by every word, only together with its address), then how much of a place it is (the order its source gave, a landmark or a town
 * against a shop, a stop or a car park, sources that agree, rows named after it close by), then the distance as the weaker reason. For a
 * house number only number, street and distance count. Rows the text does not fit follow in their sources' order.
 */
object OpenRank {
    /** The same name this close is one row, unless both state a house number and the two differ (branches of a chain). */
    const val ONE_ROW_M = 300.0
    private const val PART_M = 800.0
    private const val NO_FIT = 100.0
    private val BIG = listOf("landmark", "attraction", "museum", "theat", "monument", "castle", "palace", "cathedral", "stadium", "airport", "beach", "zoo", "aquarium", "tower", "gate", "national park", "university", "hospital")
    private val SMALL = listOf("shop", "store", "parking", "restaurant", "cafe", "coffee", "stop", "halt", "taxi", "office", "building", "pharmacy", "artwork", "address", "toilet", "atm")

    private class Row(val p: Place, val index: Int, val inSource: Int) {
        val name = wordsOf(p.name)
        val all = name + wordsOf(p.address.orEmpty())
        val joined = name.joinToString("")
        val source = p.id.substringBefore(':')
        val area = OpenFarName.isArea(p.osmKind)
        val kind = p.category.orEmpty().lowercase()
        val others = HashSet<String>()
    }

    private fun big(r: Row) = r.area || (NameKind.has(BIG, r.kind) && !NameKind.has(SMALL, r.kind))

    private fun house(p: Place) = wordsOf((p.address ?: p.name).substringBefore(',')).firstOrNull { w -> w[0].isDigit() }

    private fun oneRow(a: Place, b: Place): Boolean {
        val d = a.location.distanceTo(b.location)
        if (d > ONE_ROW_M || a.category == "Address" || b.category == "Address" || wordsOf(a.name) != wordsOf(b.name)) return false
        val ha = house(a); val hb = house(b)
        return ha == null || hb == null || ha == hb
    }

    /** [rows] (every source's, each in its own order) for [typed], seen from [origin]. Towns and countries named exactly so lead, in their source's order. */
    fun order(typed: String, rows: List<Place>, origin: LatLng?): List<Place> {
        val t = wordsOf(typed)
        if (t.isEmpty()) return rows
        val (cities, rest) = rows.partition { OpenFarName.isArea(it.osmKind) && wordsOf(it.name) == t }
        val seen = HashMap<String, Int>()
        val kept = ArrayList<Row>()
        for ((i, p) in rest.withIndex()) {
            val src = p.id.substringBefore(':')
            val n = (seen[src] ?: 0).also { seen[src] = it + 1 }
            val at = kept.indexOfFirst { oneRow(it.p, p) }
            val row = Row(p, i, n)
            if (at < 0) { kept += row; continue }
            val twin = kept[at]
            // Of "Marina Bay Sands" as a shop, a car park and a landmark, the landmark is the row.
            val stays = if (big(row) && !big(twin)) Row(p, twin.index, minOf(n, twin.inSource)).also { it.others += twin.others; kept[at] = it } else twin
            if (twin.source != src) stays.others += if (stays === twin) src else twin.source
        }
        val number = t.any { w -> w[0].isDigit() } && t.size > 1
        val score = kept.associateWith { points(typed, t, it, kept, origin, number) }
        return cities + kept.sortedWith(compareBy<Row>({ score.getValue(it) }, { it.index })).map { it.p }
    }

    private fun begins(t: List<String>, words: List<String>) = t.all { w -> words.any { it.startsWith(w) } }

    /** How [t] fits: 0 the whole name, 1 its beginning, 1.25 every word in the name, 2 to 3 with the address, null not at all. */
    private fun fit(t: List<String>, r: Row): Double? = when {
        t == r.name -> 0.0
        r.joined.startsWith(t.joinToString("")) -> 1.0
        begins(t, r.name) -> 1.25
        begins(t, r.all) -> 3.0 - t.count { w -> r.name.any { it.startsWith(w) } }.toDouble() / t.size
        else -> null
    }

    private fun points(typed: String, t: List<String>, r: Row, rows: List<Row>, origin: LatLng?, number: Boolean): Double {
        var s = fit(t, r) ?: return NO_FIT
        if (origin != null) {
            val km = r.p.location.distanceTo(origin) / 1000
            s += minOf(0.5, 0.25 * log10(1 + km)) + if (km > 500) 1.5 else if (km > 50) 0.75 else 0.0
        }
        if (number) return s
        // Branches of one name share the best place in their source's order, so the nearest of them leads.
        s -= maxOf(0.0, 0.6 - 0.2 * rows.filter { it.name == r.name }.minOf { it.inSource }) + 0.25 * r.others.size
        s += minOf(1.0, 0.25 * maxOf(0, r.name.size - t.size)) + 0.02 * minOf(10, maxOf(0, r.joined.length - t.sumOf { it.length }))
        if (r.area) s -= 1.25 else if (NameKind.has(SMALL, r.kind)) s += 0.5 else if (NameKind.has(BIG, r.kind)) s -= 0.75
        if (NameKind.against(typed, r.p)) s += 1.0
        // "Sydney Opera House - Forecourt" is a part of the row "Sydney Opera House", and each such row says how much of a place that is.
        fun partOf(a: Row, b: Row) = b.name.size > 1 && a.name.size > b.name.size && (a.name.take(b.name.size) == b.name || a.name.takeLast(b.name.size) == b.name) && a.p.location.distanceTo(b.p.location) <= PART_M
        if (rows.any { it !== r && partOf(r, it) }) s += 0.75
        return s - 0.25 * minOf(3, rows.count { it !== r && partOf(it, r) })
    }
    /** [rows] with those last whose name is the typed one but whose kind is not the one it says. */
    fun kindsLast(typed: String, rows: List<Place>): List<Place> {
        val t = wordsOf(typed)
        val (wrong, fine) = rows.partition { wordsOf(it.name) == t && NameKind.against(typed, it) }
        return fine + wrong
    }
}
