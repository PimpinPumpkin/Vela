package app.vela.core.source

import app.vela.core.model.LatLng
import app.vela.core.model.Place
import app.vela.core.model.distanceTo
import app.vela.core.source.SourceText.at
import app.vela.core.source.SourceText.rows
import app.vela.core.source.SourceText.text
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonElement
import java.util.Locale
import kotlin.math.abs

/** One price at the pump in [currency] a liter; [name] is "Regular", "E10", "Midgrade", "Premium" or "Diesel", [atMs] when the station reported it, where the list says so. */
class PumpPrice(val name: String, val price: Double, val currency: String, val atMs: Long?) {
    /** "€1.869", "A$1.92", "DKK 13.49", "CLP 1508". */
    fun text(): String {
        val sign = when (currency) { "EUR" -> "\u20ac"; "AUD" -> "A$"; "NZD" -> "NZ$"; "MXN" -> "$"; else -> "$currency " }
        return sign + String.format(Locale.US, if (currency == "EUR") "%.3f" else if (currency == "CLP") "%.0f" else "%.2f", price)
    }
}

/** A gas station of a price list. */
data class Pump(val id: String, val name: String, val brand: String?, val address: String?, val location: LatLng, val prices: List<PumpPrice>) {
    private fun one(vararg names: String) = names.firstNotNullOfOrNull { n -> prices.firstOrNull { it.name == n } }

    /** The price most people look for and diesel: "€1.869/Regular · €2.129/Diesel". The map's bubble shows what stands before the slash. */
    fun line(): String? = shown().joinToString(" \u00b7 ") { it.text() + "/" + it.name }.ifEmpty { null }

    /** When the older of the two was reported, unix seconds. */
    fun atS(): Long? = shown().map { it.atMs ?: return null }.minOrNull()?.div(1000)

    private fun shown() = listOfNotNull(one("Regular", "E10", "Midgrade", "Premium"), one("Diesel"))
}

/** The stations around a point from the one list that covers it; [label] is who published it. */
class Pumps(val label: String, val stations: List<Pump>)

/** Whether any list covers [at]. */
fun LiveSources.hasPumps(at: LatLng, enabled: (String) -> Boolean = { true }): Boolean = LiveDefaults.FUEL_KEYS.any { serves(it, at, enabled) }

/** The stations with a price within 5 km of [at]: from the country's own list, or PetrolSpy (Australia, New Zealand). Which is which: [pumpAt]. */
suspend fun LiveSources.pumps(at: LatLng, enabled: (String) -> Boolean = { true }): Pumps? = withContext(Dispatchers.IO) {
    LiveDefaults.FUEL_KEYS.firstNotNullOfOrNull { key ->
        if (!serves(key, at, enabled)) null
        else ask(key) { FuelReaders.near(this, at) }?.filter { it.prices.isNotEmpty() }?.ifEmpty { null }?.let { Pumps(rules(key).text("label"), it) }
    }
}

/** Which of [stations] is [place]: by name or brand and the street or spot, and where a list has no brand (France, Chile, Mexico) by street or spot. */
fun pumpAt(place: Place, stations: List<Pump>): Pump? = FuelReaders.match(place, stations)

internal object FuelReaders {
    private const val NEAR_M = 5_000.0
    private const val DOOR_M = 300.0

    suspend fun near(ask: LiveAsk, at: LatLng): List<Pump>? {
        val r = ask.rules
        val got = if (r.key == "fuelmx") mexico(ask, at) else listOf("url", "url2").filter { r.text(it).isNotEmpty() }
            .mapNotNull { u -> ask.reply(ask.url(u, at), ask.keep(60)) { body, _ -> stations(body, r, at, ask.now()) } }.ifEmpty { return null }.flatten()
        return usual(merged(got))
    }

    /**
     * One entry a station: the lists have a row per fuel (Western Australia) or two prices for one (self and served): the lower one is
     * on the sign. Different stations on one and the same spot (three in the middle of Rome) were never placed at all: left out.
     */
    private fun merged(all: List<Pump>): List<Pump> = all.groupBy { it.location }.values.filter { g -> g.all { it.id == g[0].id } }.map { same ->
        same.first().copy(prices = same.flatMap { it.prices }.groupBy { it.name }.values.map { g -> g.minByOrNull { it.price }!! })
    }

    /** Drops a price more than a quarter off the middle one of its grade around it: a slip of the pen, or a station that stopped reporting. */
    private fun usual(all: List<Pump>): List<Pump> {
        val middle = all.flatMap { it.prices }.groupBy({ it.name }, { it.price }).filterValues { it.size >= 5 }.mapValues { (_, v) -> v.sorted()[v.size / 2] }
        return all.map { s -> s.copy(prices = s.prices.filter { g -> middle[g.name]?.let { abs(g.price - it) <= it / 4 } ?: true }) }
    }

    /** The stations of one reply within [NEAR_M]; null when it has rows, but none with a position or none with a price where our rules look for them. */
    internal fun stations(body: String, r: SourceRules, at: LatLng, nowMs: Long): List<Pump>? {
        val fuels = table(body, r.text("fuelTable")); val brands = table(body, r.text("brandTable"))
        val names = r.list("grades").map { it.substringBefore('=') to it.substringAfter('=').split(';') }
        var rows = 0; var placed = 0; var priced = 0
        val out = ArrayList<Pump>()
        for (e in LiveText.rows(body, r.text("rows"))) {
            rows++
            val spot = LiveText.point(e, r) ?: continue
            placed++
            val offers = offers(e, r, names, fuels)
            if (offers.any { it.price != null }) priced++
            if (spot.distanceTo(at) > NEAR_M || !LiveText.inBoxes(r.text("boxes"), spot)) continue
            val brand = r.text("brandName").ifEmpty { null } ?: LiveText.plain(e, r.text("brand"))?.let { if (brands == null) it else brands[it] }?.trim()?.ifEmpty { null }
            val name = e.text(r.text("name")) ?: brand.orEmpty()
            val address = LiveText.joined(e, r.text("address"))
            out += Pump(
                "${spot.lat},${spot.lng},$name", name, brand, listOfNotNull(address, e.text(r.text("city"))).joinToString(", ").ifEmpty { null }, spot,
                offers.mapNotNull { grade(it, r, nowMs) },
            )
        }
        return if (rows > 0 && placed == 0 || rows >= 5 && priced == 0) null else out
    }

    private class Offer(val grade: String, val price: Double?, val time: Long?, val good: Boolean)

    /** Either a list of fuels (or a row that is one), told apart by their name, or a field of the station for each. */
    private fun offers(e: JsonElement, r: SourceRules, names: List<Pair<String, List<String>>>, fuels: Map<String, String>?): List<Offer> {
        fun time(x: JsonElement?) = LiveText.time(x, r.text("zone"), r.text("clock") == "local")
        if (r.text("fuel").isEmpty()) return names.flatMap { (grade, bases) ->
            bases.map { b ->
                val price = LiveText.number(e.at(b + r.text("price")))
                // The second reading, where the station has every price as text too: "@valeur": "1.989".
                val echoed = r.text("echo").ifEmpty { null }?.let { e.text(it) }?.let { t -> price != null && "\"${LiveText.plain(e, b + r.text("price"))}" in t } ?: true
                Offer(grade, price, time(e.at(b + r.text("time")).takeIf { r.text("time").isNotEmpty() }), echoed && (r.text("ok").isEmpty() || LiveText.plain(e, b + r.text("ok")) == "true"))
            }
        }
        return (if (r.text("list").isEmpty()) listOf(e) else e.rows(r.text("list"))).mapNotNull { f ->
            val said = LiveText.plain(f, r.text("fuel"))?.let { if (fuels == null) it else fuels[it] }
            names.firstOrNull { said in it.second }?.let { (grade, _) ->
                Offer(grade, LiveText.number(f.at(r.text("price"))), r.text("time").ifEmpty { null }?.let { time(f.at(it) ?: e.at(it)) }, true)
            }
        }
    }

    /** The price when it can be true: within what a liter costs, and its time (where the source gives any) neither ahead of the clock nor too old. */
    private fun grade(o: Offer, r: SourceRules, nowMs: Long): PumpPrice? {
        val price = (o.price ?: return null) * (r.text("scale").toDoubleOrNull() ?: 1.0)
        if (!o.good || price !in LIMITS.getValue(r.text("currency"))) return null
        if (r.text("time").isNotEmpty() && (o.time == null || nowMs - o.time !in -3 * 3_600_000L..r.number("days", 10L) * 86_400_000L)) return null
        return PumpPrice(o.grade, price, r.text("currency"), o.time?.coerceAtMost(nowMs))
    }

    private val LIMITS = mapOf("EUR" to 0.8..3.5, "AUD" to 0.9..4.0, "NZD" to 1.5..5.5, "DKK" to 7.0..25.0, "MXN" to 15.0..40.0, "CLP" to 700.0..3_000.0)

    /** A second list of the same reply as a table, "mark;key;value"; null when the source has none. */
    private fun table(body: String, rule: String): Map<String, String>? {
        val (mark, key, value) = rule.split(';').takeIf { it.size == 3 } ?: return null
        return LiveText.rows(body, mark).mapNotNull { e -> LiveText.plain(e, key)?.let { k -> LiveText.plain(e, value)?.let { k to it } } }.toMap()
    }

    private val PLACE = Regex("""<place place_id="(\d+)">(.*?)</place>""", RegexOption.DOT_MATCHES_ALL)
    private val SPOT = Regex("""<x>(-?[\d.]+)</x>\s*<y>(-?[\d.]+)</y>""")
    private val PRICE = Regex("""<gas_price type="(\w+)">([\d.]+)</gas_price>""")

    private suspend fun mexico(ask: LiveAsk, at: LatLng): List<Pump> {
        val r = ask.rules
        val near = ask.reply(r.text("urlList"), 30 * 86_400_000L) { body, _ ->
            if ("</places>" !in body) return@reply null
            PLACE.findAll(body).mapNotNull { m ->
                val (x, y) = SPOT.find(m.groupValues[2])?.destructured ?: return@mapNotNull null
                val spot = LatLng(y.toDoubleOrNull() ?: return@mapNotNull null, x.toDoubleOrNull() ?: return@mapNotNull null)
                // The name in it is the company's, not the one on the sign.
                if (spot.distanceTo(at) > NEAR_M) null else Pump(m.groupValues[1], "", null, null, spot, emptyList())
            }.toList()
        }.orEmpty().ifEmpty { return emptyList() }
        val names = r.list("grades").associate { it.substringAfter('=') to it.substringBefore('=') }
        return ask.reply(ask.url("url", at), ask.keep(1_440)) { body, _ ->
            val prices = if ("</places>" in body) PLACE.findAll(body).groupBy({ it.groupValues[1] }, { it.groupValues[2] }) else return@reply null
            near.map { s ->
                s.copy(prices = prices[s.id].orEmpty().flatMap { PRICE.findAll(it) }.mapNotNull { p ->
                    names[p.groupValues[1]]?.let { grade(Offer(it, p.groupValues[2].toDoubleOrNull(), null, true), r, ask.now()) }
                })
            }
        }.orEmpty()
    }

    // --- which station it is

    fun match(place: Place, stations: List<Pump>): Pump? {
        named(place, stations)?.let { return it }
        named(place, stations.filter { it.brand != null }.map { it.copy(name = it.brand!!) })?.let { hit -> return stations.first { it.id == hit.id } }
        val near = stations.map { s -> s to place.location.distanceTo(s.location) }.filter { it.second <= DOOR_M }.sortedBy { it.second }
        near.filter { sameDoor(place.address, it.first.address) }.singleOrNull()?.let { return it.first }
        // Then the spot, when no other station is close enough to be meant.
        val (best, m) = near.firstOrNull() ?: return null
        if (m > 60 || near.size > 1 && near[1].second < 150 || !brandFits(place.name, best, stations)) return null
        return best
    }

    private const val SAME_M = 80.0
    private const val CLEAR = 0.1 // the best must beat the next by this much, else it is a guess
    private val GENERIC = setOf("gas", "station", "fuel", "fuels", "petrol", "gasoline", "service", "services")

    /** The station of the place's name within [SAME_M]; null when two fit about equally well. A street settles a tie that distance cannot. */
    private fun named(place: Place, stations: List<Pump>): Pump? {
        class Scored(val station: Pump, val sure: Double, val street: Boolean)
        fun key(name: String): String = PlaceMatcher.normalizeName(name).split(' ').filter { it.isNotEmpty() }.let { w -> w.filter { it !in GENERIC }.ifEmpty { w } }.joinToString(" ")
        val scored = stations.mapNotNull { s ->
            val ns = PlaceMatcher.nameScore(key(place.name), key(s.name)).takeIf { it > 0.0 } ?: return@mapNotNull null
            val m = place.location.distanceTo(s.location)
            val street = PlaceMatcher.sameAddress(place.address, s.address)
            if (m > SAME_M) null else Scored(s, 0.6 * ns + 0.4 * (if (street) 1.0 else 1.0 - m / (2 * SAME_M)), street)
        }.sortedByDescending { it.sure }
        val best = scored.firstOrNull() ?: return null
        val rival = scored.drop(1).firstOrNull { !(best.street && !it.street) } ?: return best.station
        return if (best.sure - rival.sure < CLEAR) null else best.station
    }

    private val STREETS = setOf("street", "road", "avenue", "highway", "route", "strasse", "avenida", "carretera", "cesta", "ulica", "viale", "corso", "chemin", "boulevard")

    /** The same house number and one word of the street, in whichever order and spelling the country writes them ("72 Cr Tolstoï", "Vivar 402"). */
    private fun sameDoor(a: String?, b: String?): Boolean {
        val (x, y) = listOf(a, b).map { s -> PlaceMatcher.normalizeName(s?.substringBefore(',')?.replace("ß", "ss") ?: return false).split(' ').toSet() }
        val both = x intersect y
        return both.any { it.any { c -> c.isDigit() } } && both.any { w -> w.length >= 4 && w.all { it.isLetter() } && w !in STREETS }
    }

    /** "AgipEni" is Eni's; a station of a known other brand is not the place, however near. */
    private fun brandFits(name: String, s: Pump, all: List<Pump>): Boolean {
        fun words(t: String?) = PlaceMatcher.normalizeName(t.orEmpty().replace(Regex("(?<=[a-z])(?=[A-Z])"), " ")).split(' ').filter { it.length >= 2 }.toSet()
        if (s.brand == null) return true
        val mine = words(name) intersect all.flatMap { words(it.brand) }.toSet()
        return mine.any { it in words(s.brand) + words(s.name) }
    }
}
