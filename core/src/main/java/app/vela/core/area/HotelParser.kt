package app.vela.core.area

import app.vela.core.data.google.at
import app.vela.core.data.google.str
import app.vela.core.model.Place
import kotlinx.serialization.json.JsonElement
import kotlin.math.ln

data class PriceParts(val amount: Double, val currency: String?, val raw: String)

object HotelParser {
    private val priceRegex = Regex(
        """^\s*(CA\$|C\$|US\$|USD|CAD|EUR|GBP|AUD|NZD|CHF|JPY|[$€£¥])?\s*([0-9][0-9,]*(\.[0-9]+)?)\s*([A-Z]{3})?\s*$""",
    )

    fun parsePrice(text: String?): PriceParts? {
        val raw = text?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val match = priceRegex.matchEntire(raw) ?: return null
        val prefix = match.groupValues[1].takeIf { it.isNotEmpty() }
        val amountText = normalizeAmount(match.groupValues[2])
        val amount = amountText.toDoubleOrNull() ?: return null
        val suffix = match.groupValues[4].takeIf { it.isNotEmpty() }
        val currency = suffix ?: when (prefix?.uppercase()) {
            "CA$", "C$" -> "CAD"
            "US$" -> "USD"
            "$" -> "USD"
            "€" -> "EUR"
            "£" -> "GBP"
            "¥" -> "JPY"
            "USD", "CAD", "EUR", "GBP", "AUD", "NZD", "CHF", "JPY" -> prefix?.uppercase()
            else -> prefix?.uppercase()
        }
        return PriceParts(amount, currency, raw)
    }

    fun starCount(starClass: String?): Int? {
        val text = starClass?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        Regex("""(?<![\d.])(\d+)(?:\.\d+)?\s*[- ]?stars?""", RegexOption.IGNORE_CASE).find(text)?.let {
            return it.groupValues[1].toIntOrNull()?.takeIf { v -> v in 1..5 }
        }
        return text.toIntOrNull()?.takeIf { it in 1..5 }
    }

    /** Decimal-comma ("97,50") vs thousands-comma ("1,234"): trailing ,dd is decimal. */
    internal fun normalizeAmount(raw: String): String {
        if ("," !in raw) return raw
        if ("." in raw) return raw.replace(",", "")
        if (Regex("""^\d{1,3}(?:,\d{3})+$""").matches(raw)) return raw.replace(",", "")
        Regex("""^(.*),(\d{1,2})$""").matchEntire(raw)?.let { m ->
            return m.groupValues[1].replace(",", "") + "." + m.groupValues[2]
        }
        return raw.replace(",", "")
    }

    fun fromPlace(place: Place): HotelOffer {
        val priceText = place.hotelPriceText ?: place.priceText?.takeIf { parsePrice(it) != null }
        val parts = parsePrice(priceText)
        return HotelOffer(
            place = place,
            priceText = priceText,
            priceAmount = parts?.amount,
            priceCurrency = parts?.currency,
            starClass = place.hotelStarClass,
            starCount = starCount(place.hotelStarClass),
            checkIn = place.hotelCheckIn,
            checkOut = place.hotelCheckOut,
        )
    }

    fun offers(places: List<Place>): List<HotelOffer> = places.map { fromPlace(it) }
        .sortedWith(
            // Priced first, then the rating weighted by review count (finding 3):
            // a priced 4.2 leads an unpriced 4.8, and review depth breaks rating ties.
            compareByDescending<HotelOffer> { it.priceAmount != null }
                .thenByDescending { score(it.rating, it.reviewCount) }
                .thenBy { it.name.lowercase() },
        )

    internal fun score(rating: Double?, reviewCount: Int?): Double {
        if (rating == null) return -1.0
        return rating * ln(((reviewCount ?: 0).coerceAtLeast(0) + 2).toDouble())
    }
}

object AttractionRanking {
    const val minReviews = 50

    fun score(rating: Double, reviewCount: Int): Double = rating * ln(reviewCount.toDouble())

    fun rank(places: List<Place>, limit: Int = 10): List<Place> =
        places.asSequence()
            .filter { !it.permanentlyClosed }
            .filter { it.rating != null && (it.reviewCount ?: 0) >= minReviews }
            .sortedWith(
                compareByDescending<Place> { score(it.rating!!, it.reviewCount!!) }
                    .thenByDescending { it.reviewCount ?: 0 }
                    .thenByDescending { it.rating ?: 0.0 }
                    .thenBy { it.name.lowercase() },
            )
            .take(limit.coerceAtLeast(0))
            .toList()
}
