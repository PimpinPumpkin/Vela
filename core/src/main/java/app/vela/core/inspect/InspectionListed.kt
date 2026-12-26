package app.vela.core.inspect

import app.vela.core.model.LatLng
import app.vela.core.model.distanceTo
import java.io.IOException
import java.io.InputStream
import java.util.zip.GZIPInputStream

/*
 * Lists that an authority publishes as a document, whose addresses are words ("Avenida Felipe II and Circunvalacion Sur", "House 34, Road 10, Banani") and carry no position and often no
 * house number. Each ships as a small table (name, town, place words, result code, date), built by tools/inspect/build_listed.py. A place is a listed one when the business name agrees, its
 * address names the town, and at least one word of the street, mall or neighborhood stands in both addresses. A chain has several branches in a town: the street tells them apart, and
 * without a shared street word nothing is shown.
 */
internal class ListedDef(
    val id: String,
    val authority: String,
    val resource: String,
    val covers: (Double, Double) -> Boolean,
    val page: String,
    /** Words of an address that say nothing about where: kinds of street and building, in the list's language, folded. */
    val plain: Set<String>,
    /** RESULT, or CERTIFIED for a list of the premises that earned something: a missing one says nothing. */
    val kind: String,
    /** True when the list has house numbers: a number in both addresses must be the same one, because a chain can have two houses on a long street. */
    val numbered: Boolean = false,
    /** True when the list holds hotels too. */
    val hotels: Boolean = false,
    /** The result code of a row to its level, headline and the letter or stars alone. */
    val result: (String) -> Triple<InspectionStatus?, String, String?>?,
)

internal class ListedSource(
    private val def: ListedDef,
    private val open: () -> InputStream? = { ListedSource::class.java.getResourceAsStream(def.resource) },
) : FoodInspectionSource {
    override val id = def.id
    override val listsHotels get() = def.hotels
    override val inApp get() = true
    override fun covers(lat: Double, lng: Double, country: String?) = def.covers(lat, lng)

    /** [towns]: the names a map gives the town, each as its words; [at]: where the town lies, null when the list's table does not say; [reach]: how far around, in meters. */
    internal class Row(val name: String, val towns: List<Set<String>>, val address: String, val place: Set<String>, val code: String, val date: String, val at: LatLng? = null, val reach: Double = TOWN_M)

    private val rows: List<Row> by lazy {
        try {
            open()?.use { raw -> GZIPInputStream(raw).bufferedReader(Charsets.UTF_8).useLines { l -> l.mapNotNull(::row).toList() } } ?: emptyList()
        } catch (e: IOException) {
            emptyList()
        }
    }

    private fun row(line: String): Row? {
        val f = line.split('\t')
        if (f.size < 5) return null
        val towns = f[1].split('|').map(::words)
        val at = f.getOrNull(5)?.split(' ')?.mapNotNull { it.toDoubleOrNull() }.orEmpty()
        return Row(f[0], towns, f[2], placeWords(f[2]) - towns.flatten().toSet(), f[3], f[4], if (at.size >= 2) LatLng(at[0], at[1]) else null, at.getOrNull(2)?.times(1000) ?: TOWN_M)
    }

    private fun words(s: String): Set<String> = InspectionMatcher.fold(s).split(APART).filter { it.isNotEmpty() }.toSet()

    private fun placeWords(s: String): Set<String> = words(s).filter { w -> w !in def.plain && w.length >= 4 && !w.all(Char::isDigit) }.toSet()

    override suspend fun lookup(name: String, address: String?, lat: Double, lng: Double): InspectionRecord? {
        val here = words(address.orEmpty())
        val point = LatLng(lat, lng)
        // the town is named in the address, or the place lies in it
        val town = rows.filter { r -> r.towns.any { here.containsAll(it) } || (r.at != null && r.at.distanceTo(point) <= r.reach) }
        val inTown = town.filter { r -> r.address.isNotEmpty() && (namesItsBranch(name, r) || (r.place.any { it in here } && sameNumber(address.orEmpty(), r))) }
        // one word of the name must be the very same: the matcher forgives a letter, and "Toffee" is not "Sweet & Coffee"
        val mine = InspectionMatcher.nameTokens(name).toSet()
        val best = inTown.filter { InspectionMatcher.sameBusiness(name, it.name) && InspectionMatcher.nameTokens(it.name).any { w -> w in mine } }
            .maxWithOrNull(compareBy({ InspectionMatcher.nameSimilarity(name, it.name) }, { r -> r.place.count { it in here } }, { it.date })) ?: onlyOne(name, address.orEmpty(), town)
        InspectionMatcher.lastCandidates = town.size
        if (best == null) return null
        // the same restaurant in an older list too: every date is one line of the history
        val all = town.filter { it.name == best.name && it.address == best.address }.sortedByDescending { it.date }
        InspectionMatcher.noteMatch(name, best.name, best.address, "street")
        return toRecord(all)
    }

    /**
     * Without a street to compare: the list gives none (Guam), or the map does not ("GX6X+5V, Puyo"). Then the whole name must agree and fit one entry of the town only: a chain with two
     * houses there stays silent.
     */
    private fun onlyOne(name: String, address: String, town: List<Row>): Row? {
        val streetless = (placeWords(address.replace(PLUS_CODE, " ")) - rows.flatMap { it.towns }.flatten().toSet()).isEmpty()
        val same = town.filter { (it.address.isEmpty() || streetless) && wholeName(name, it) }
        return if (same.distinctBy { it.name to it.address }.size == 1) same.maxByOrNull { it.date } else null
    }

    /** "Mie Gacoan - Ambengan" is the listed "Mie Gacoan Ambengan" on Jl. Ambengan: the name itself says which house it is, whatever number the two addresses give. */
    private fun namesItsBranch(name: String, r: Row): Boolean = ownWords(name, r).let { mine -> mine == ownWords(r.name, r) && mine.any { it in r.place } }

    private fun sameNumber(address: String, r: Row): Boolean {
        if (!def.numbered) return true
        val here = NUMBER.findAll(address.substringBefore(',')).map { it.value }.toSet()
        val there = NUMBER.findAll(r.address).map { it.value }.toSet()
        return here.isEmpty() || there.isEmpty() || here.any { it in there }
    }

    /** The words that make the name: no town, no "restaurante". */
    private fun ownWords(s: String, r: Row): Set<String> = InspectionMatcher.nameTokens(s).toSet() - r.towns.flatten().toSet() - def.plain - NEUTRAL

    /**
     * Every word of the name agrees. One side may say more in two ways: what is cooked ("Olive Garden Italian Restaurant"), when two words are left to agree on, and a branch behind a dash,
     * when the branch is the entry's own town or street ("Olive Garden - Tamuning", never "Olive Garden - Some Mall").
     */
    private fun wholeName(name: String, r: Row): Boolean {
        val listed = ownWords(r.name, r)
        fun agree(mine: Set<String>): Boolean {
            val both = mine.intersect(listed)
            val more = (mine - listed) + (listed - mine)
            if (both.isEmpty()) return false
            return more.isEmpty() || (both.size >= 2 && more.all { it in KITCHEN } && (mine.containsAll(listed) || listed.containsAll(mine)))
        }
        if (agree(ownWords(name, r))) return true
        val parts = name.split(DASH, 2)
        return parts.size == 2 && ownWords(parts[1], r).all { it in r.place } && agree(ownWords(parts[0], r))
    }

    internal fun toRecord(list: List<Row>): InspectionRecord? {
        val top = list.firstOrNull() ?: return null
        val (status, headline, mark) = def.result(top.code) ?: return null
        val history = list.mapNotNull { r -> def.result(r.code)?.let { InspectionEntry(r.date, it.second, it.first, null) } }
        return InspectionRecord(def.authority, status, headline, headline, mark, top.date, history, def.page, null, def.kind)
    }

    internal fun size() = rows.size

    private companion object {
        val APART = Regex("[^\\p{L}\\p{M}\\p{N}]+")
        val NUMBER = Regex("\\d+")
        val PLUS_CODE = Regex("\\b[2-9CFGHJMPQRVWX]{4,8}\\+[2-9CFGHJMPQRVWX]{2,3}\\b", RegexOption.IGNORE_CASE)
        val DASH = Regex("\\s[-\u2013\u2014|]\\s|\\s?\\(")
        val NEUTRAL = setOf("restaurante", "resto", "restoran", "ristorante", "cafeteria")
        val KITCHEN = ("italian mexican chinese japanese korean thai indian vietnamese filipino american hawaiian seafood bar grill grille steakhouse steak pizzeria pizza kitchen bistro eatery family fast " +
            "food diner buffet bakery noodle sushi burger bbq barbecue").split(' ').toSet()
        /** A town of these lists ends about here. */
        const val TOWN_M = 6_000.0
    }
}

internal fun listedSources(): List<FoodInspectionSource> = listOf(ListedSource(ECUADOR), ListedSource(GUAM), ListedSource(SURABAYA))

/**
 * Ecuador, ARCSA: restaurants rated for their hygiene, one PDF for each zone (2022 to October 2026; zone 8, Guayaquil, is missing on the site). The scale has categories, but only the
 * restaurants that reached A are listed, so the row is a certificate and a missing restaurant says nothing.
 */
private val ECUADOR = ListedDef(
    "ec-arcsa", "ARCSA (Agencia Nacional de Regulaci\u00f3n, Control y Vigilancia Sanitaria), Ecuador", "/app/vela/core/inspect/listed_ec.tsv.gz",
    // the coarse outline leaves out the shore at Guayaquil and some islands: no other country there is enough
    { lat, lng -> bbox(lat, lng, -5.1, -92.1, 1.7, -75.1) && app.vela.core.safety.SafetyCountryOutlines.isoAt(lat, lng).let { it == null || it == "EC" } }, "https://www.controlsanitario.gob.ec/calificate-con-arcsa/",
    ("calle avenida entre numero interseccion edificio barrio sector kilometro lote local planta alta baja esquina centro comercial shopping mall plaza piazza patio comidas bloque manzana villa " +
        "urbanizacion ciudadela canton parroquia norte este oeste frente junto cerca referencia isla nombre carretero panamericana principal paseo terminal terrestre restaurante santa ecuador general coronel doctor padre").split(' ').toSet(),
    "CERTIFIED", hotels = true,
    // one zone gives only the year: "A2024"
    result = { code -> if (code.startsWith("A")) Triple(InspectionStatus.PASS, "Rated A for hygiene" + if (code.length > 1) " in " + code.drop(1) else "", "A") else null },
)

/**
 * Guam, Division of Environmental Health: letter grades by demerits (A to 10, B to 20, C to 30) and suspended sanitary permits, July 2025 to April 2026. A handful of places, each with
 * its village only. A suspension is followed by the visit that gave the permit back, so the newest line says how it stands.
 */
private val GUAM = ListedDef(
    "gu-dph", "Guam Department of Public Health and Social Services", "/app/vela/core/inspect/listed_gu.tsv.gz",
    { lat, lng -> bbox(lat, lng, 13.2, 144.55, 13.7, 145.0) }, "https://dphss.guam.gov/useful-dphss-info/reports",
    setOf("guam"), "RESULT", hotels = true,
    result = { code ->
        val demerits = code.substringAfter('/', "").let { if (it.isEmpty()) "" else if (it == "1") ", 1 demerit" else ", $it demerits" }
        when (code[0]) {
            'A' -> Triple(InspectionStatus.PASS, "Grade A$demerits", "A")
            'B' -> Triple(InspectionStatus.CONDITIONAL, "Grade B$demerits", "B")
            'C' -> Triple(InspectionStatus.FAIL, "Grade C$demerits", "C")
            'S' -> Triple(InspectionStatus.CLOSED, "Sanitary permit suspended$demerits", null)
            else -> null
        }
    },
)

/** Indonesia, Surabaya: the city health office's list of restaurants that meet the hygiene and sanitation rules (January to June 2026). A list of the good ones: a missing one says nothing. */
private val SURABAYA = ListedDef(
    "id-surabaya", "Surabaya City Health Office (Dinas Kesehatan)", "/app/vela/core/inspect/listed_sby.tsv.gz",
    { lat, lng -> bbox(lat, lng, -7.36, 112.59, -7.18, 112.85) }, "https://ckan.surabaya.go.id/dataset/29152643-83a1-4a36-ba1b-c6330a055b1f",
    "jalan raya blok lantai ruko mall unit lower ground gedung pusat perbelanjaan pertokoan utara selatan timur barat tengah indah utama baru surabaya jawa lama".split(' ').toSet(), "CERTIFIED", numbered = true,
    result = { code -> if (code == "Y") Triple(InspectionStatus.PASS, "Meets the hygiene requirements (list of June 2026)", null) else null },
)
