package app.vela.core.fuel

import app.vela.core.model.LatLng
import java.util.Locale

/** How a price is quoted: per US gallon or per litre. */
enum class FuelUnit { PER_GALLON, PER_LITER }

/**
 * One grade of one station. [price] is always in MAJOR currency units per [unit] (Canada's 137.9
 * cents per litre is 1.379 here); [rawPrice] and [rawUnit] keep what the source said ("137.9",
 * "cents_per_liter") so a display can follow Google's style. [currency] is an ISO code, null when the
 * country is not one we know. [postedEpochMs] is when a driver or the owner last reported it.
 */
data class FuelGrade(
    val name: String,
    val price: Double,
    val unit: FuelUnit,
    val currency: String?,
    val rawPrice: Double,
    val rawUnit: String,
    val postedEpochMs: Long?,
) {
    /** "$5.39", "CA$1.38": the currency sign Google uses, then the price at [decimals] places. */
    fun format(decimals: Int = 2): String {
        val sign = when (currency) {
            "USD" -> "$"
            "CAD" -> "CA$"
            "MXN" -> "MX$"
            null -> ""
            else -> "$currency "
        }
        return sign + String.format(Locale.US, "%.${decimals}f", price)
    }
}

data class FuelStation(
    val id: String,
    val name: String,
    val brand: String?,
    /** Street, city, region and postal code in one line, as the matcher reads it. */
    val address: String?,
    val location: LatLng?,
    val country: String?,
    /** Only grades that carry a real price; a station nobody reported on has none. */
    val grades: List<FuelGrade>,
) {
    fun grade(name: String): FuelGrade? = grades.firstOrNull { it.name.equals(name, ignoreCase = true) }
    val regular: FuelGrade? get() = grade("Regular")
}
