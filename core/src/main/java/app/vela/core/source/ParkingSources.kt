package app.vela.core.source

import app.vela.core.feed.SpaceCount
import app.vela.core.model.LatLng
import app.vela.core.model.distanceTo
import app.vela.core.source.SourceText.at
import app.vela.core.source.SourceText.text
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonElement
import java.time.Instant
import java.time.temporal.ChronoUnit
import kotlin.math.roundToInt

/** How long a stay the booking sites are asked for. */
const val PARKING_HOURS = 2

/**
 * Prices and free spaces of the car parks within 800 m of [dest], nearest first. The booking sites (US, Canada) answer for [PARKING_HOURS] from the
 * next half hour on; the cities' counters say how many spaces are free, never older than half an hour.
 */
suspend fun LiveSources.parking(dest: LatLng, enabled: (String) -> Boolean = { true }): List<SpaceCount> = withContext(Dispatchers.IO) {
    val start = Instant.ofEpochMilli((now() / 1_800_000L + 1) * 1_800_000L)
    val all = coroutineScope {
        LiveDefaults.PARKING_KEYS.filter { serves(it, dest, enabled) }.map { key -> async { ask(key) { ParkingReaders.near(this, dest, start, PARKING_HOURS) }.orEmpty() } }.awaitAll()
    }.flatten()
    ParkingReaders.distinct(all).map { it.count }.sortedBy { it.at.distanceTo(dest) }
}

/** [amount] in [currency] (ISO code); [text] as it is shown ("$12.50"). */
internal data class SourcePrice(val amount: Double, val currency: String, val text: String)

/** A car park in one site's reply, with what tells it from another site's. */
internal class LotOffer(val count: SpaceCount, val price: SourcePrice?, val address: String?)

internal object ParkingReaders {
    private const val REACH_M = 800.0
    private const val FRESH_MS = 30 * 60_000L

    suspend fun near(ask: LiveAsk, dest: LatLng, from: Instant, hours: Int): List<LotOffer>? {
        val r = ask.rules
        val start = from.truncatedTo(ChronoUnit.MINUTES)
        val url = ask.url("url", dest, "FROM" to start.toString(), "TO" to start.plus(hours.coerceIn(1, 72).toLong(), ChronoUnit.HOURS).toString())
        return ask.reply(url, ask.keep(5)) { body, _ -> offers(body, r, dest, hours, ask.now()) }
    }

    /** The car parks of one reply around [dest]; null when it has rows, but none with a position where our rules look for one. */
    internal fun offers(body: String, r: SourceRules, dest: LatLng, hours: Int, nowMs: Long): List<LotOffer>? {
        var rows = 0; var placed = 0
        val out = ArrayList<LotOffer>()
        for (e in LiveText.rows(body, r.text("rows"))) {
            rows++
            val spot = LiveText.point(e, r) ?: continue
            placed++
            val m = spot.distanceTo(dest)
            if (m > REACH_M || !LiveText.inBoxes(r.text("boxes"), spot) || !LiveText.holds(e, r.text("ok"))) continue
            val total = (LiveText.number(e.at(r.text("total"))))?.takeIf { it in 1.0..50_000.0 }?.toInt()
            val counted = LiveText.time(e.at(r.text("time")), r.text("zone"), r.text("clock") == "local")?.takeIf { nowMs - it in -300_000L..FRESH_MS }
            // More free than there is, or below nothing: not a count.
            val free = LiveText.number(e.at(r.text("free")))?.toInt()?.takeIf { counted != null && it >= 0 && (total == null || it <= total) }
            val booking = r.text("booking") == "1"
            val price = price(e, r, if (booking) hours else 1)
            if (free == null && price == null) continue
            out += LotOffer(
                SpaceCount(
                    e.text(r.text("name")) ?: continue, spot, free, total, counted.takeIf { free != null }, price?.text.takeIf { !booking },
                    site = r.text("label"), booking = price?.text.takeIf { booking },
                ),
                price, e.text(r.text("address")),
            )
        }
        return if (rows > 0 && placed == 0) null else out
    }

    private val CURRENCY = mapOf("US" to "USD", "CA" to "CAD")
    private val SIGN = mapOf("USD" to "$", "CAD" to "$", "EUR" to "€")

    private fun price(e: JsonElement, r: SourceRules, hours: Int): SourcePrice? {
        val currency = r.text("currency").ifEmpty { null } ?: e.text(r.text("currencyAt")) ?: return null
        val country = e.text(r.text("country"))
        if (country != null && CURRENCY[country] != currency) return null
        val sum = LiveText.number(e.at(r.text("price").replace("{CUR}", currency)))
        val amount = (sum ?: return null) * (r.text("scale").toDoubleOrNull() ?: 1.0)
        if (amount < 1 || amount > 100.0 * hours) return null
        val cents = (amount * 100).roundToInt()
        return SourcePrice(cents / 100.0, currency, (SIGN[currency] ?: "$currency ") + String.format(java.util.Locale.US, "%d.%02d", cents / 100, cents % 100))
    }

    /** One entry a car park where two sources have it (within 25 m, or 150 m at the same street and number): the cheaper one. */
    fun distinct(all: List<LotOffer>): List<LotOffer> {
        val out = ArrayList<LotOffer>()
        for (o in all.sortedBy { it.price?.amount ?: Double.MAX_VALUE }) if (out.none { it.count.site != o.count.site && same(it, o) }) out += o
        return out
    }

    private fun same(a: LotOffer, b: LotOffer): Boolean =
        a.count.at.distanceTo(b.count.at).let { it <= 25 || it <= 150 && PlaceMatcher.sameStreet(a.address, b.address) }
}
