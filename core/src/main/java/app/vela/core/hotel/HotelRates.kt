package app.vela.core.hotel

import app.vela.core.data.google.arr
import app.vela.core.data.google.at
import app.vela.core.data.google.int
import app.vela.core.data.google.str
import kotlinx.serialization.json.JsonElement
import kotlin.math.max

/** One booking partner's nightly rate. [perNight] is the rate before taxes and [withTaxes] the total, both as the reply wrote them. */
data class HotelRate(
    val partner: String,
    val perNight: String,
    val withTaxes: String?,
    val freeCancellation: Boolean,
    val url: String?,
    val logoUrl: String?,
    /** One of the first three free-cancellation rows in the reply's own order: the "Featured options" group. */
    val featured: Boolean = false,
)

/** The partner rates Google's place reply carries for a hotel, for the stay it chose ([checkIn] and [checkOut] are ISO dates). */
data class HotelRates(
    val checkIn: String,
    val checkOut: String,
    val guests: Int,
    val from: String?,
    val rates: List<HotelRate>,
    /** The header's first hotel line as the details reply writes it ("5-star hotel"), null from a dates reply. */
    val starLine: String? = null,
    /** The header's second hotel line, Google's one-line description ("Upmarket beachfront hotel with dining"). */
    val tagline: String? = null,
)

/**
 * Reads the hotel rate block off the focused place node `[0][1][0][14][35]`: `[0]` and `[1]` the stay's ISO dates,
 * `[7][3]` the guest count, `[9]` the lowest rate and `[44]` one row per partner (`[0]` name, `[1]` total with taxes,
 * `[2]` rate before taxes, `[5][0]` the click-through link, `[8]` the logo, `[19][0][0][3]` set when the rate cancels free).
 * Only the node of the asked feature id counts: a neighbor's rates are never shown on another hotel.
 */
object HotelRatesParser {
    fun parse(root: JsonElement?, featureId: String?): HotelRates? {
        val node = root.at(0, 1, 0, 14) ?: return null
        if (featureId != null && !node.at(10).str().equals(featureId, ignoreCase = true)) return null
        return parseBlock(node.at(35), allowEmpty = false)?.copy(
            starLine = node.at(64, 3).str()?.trim()?.takeIf { it.isNotEmpty() },
            tagline = node.at(32, 0, 1).str()?.trim()?.takeIf { it.isNotEmpty() },
        )
    }

    /** The answer of the dates request ([HotelRatesRequest]): `[0][0]` is the feature id and `[0][1]` the same block. An empty list is kept: the dates have no rooms. */
    fun parseUpdate(root: JsonElement?, featureId: String): HotelRates? {
        if (!root.at(0, 0, 0).str().equals(featureId, ignoreCase = true)) return null
        return parseBlock(root.at(0, 0, 1), allowEmpty = true)
    }

    private fun parseBlock(block: JsonElement?, allowEmpty: Boolean): HotelRates? {
        val checkIn = block.at(0).str()?.takeIf { isoDate(it) } ?: return null
        val checkOut = block.at(1).str()?.takeIf { isoDate(it) } ?: return null
        val replyRates = block.at(44).arr().orEmpty().mapNotNull { row ->
            val partner = row.at(0).str()?.trim()?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
            val perNight = row.at(2).str()?.trim()?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
            HotelRate(
                partner = partner,
                perNight = perNight,
                withTaxes = row.at(1).str()?.trim()?.takeIf { it.isNotEmpty() && it != perNight },
                freeCancellation = row.at(19, 0, 0, 3) != null,
                url = row.at(5, 0).str()?.takeIf { it.startsWith("https://") },
                logoUrl = row.at(8).str()?.let { if (it.startsWith("//")) "https:$it" else it }?.takeIf { it.startsWith("https://") },
            )
        }
        if (replyRates.isEmpty() && !allowEmpty) return null
        // One currency on the screen: the one most rows are written in (the headline figure's on a tie); a row in another stays out.
        val headline = block.at(9).str()?.trim()?.takeIf { it.isNotEmpty() }
        val currency = PriceCurrency.dominant(replyRates.map { PriceCurrency.of(it.perNight) }, PriceCurrency.of(headline))
        val rates = replyRates.filter { PriceCurrency.fits(it.perNight, currency) }
            .map { if (PriceCurrency.fits(it.withTaxes, currency)) it else it.copy(withTaxes = null) }
        // The reply marks no featured rows; Maps shows the first three that cancel free, in the reply's order.
        val featured = rates.filter { it.freeCancellation }.take(FEATURED_MAX).toSet()
        return HotelRates(
            checkIn = checkIn,
            checkOut = checkOut,
            guests = max(1, block.at(7, 3).int() ?: 2),
            from = headline?.takeIf { rates.isNotEmpty() && PriceCurrency.fits(it, currency) } ?: rates.minByOrNull { amount(it.perNight) }?.perNight,
            rates = rates.map { if (it in featured) it.copy(featured = true) else it }.sortedBy { amount(it.perNight) },
        )
    }

    private const val FEATURED_MAX = 3

    private fun isoDate(s: String) = Regex("""\d{4}-\d{2}-\d{2}""").matches(s)

    /** The number inside a price text ("CA$1,027" gives 1027.0), for ordering only; a text without one sorts last. */
    internal fun amount(text: String): Double =
        Regex("""[0-9][0-9,]*(\.[0-9]+)?""").find(text)?.value?.replace(",", "")?.toDoubleOrNull() ?: Double.MAX_VALUE
}
