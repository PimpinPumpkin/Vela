package app.vela.ui

import app.vela.R
import java.util.Locale

/**
 * The search query behind a category chip. The chips send a STABLE English query, not their
 * localized label, because Google's search understands English category words in any locale.
 * "Gas" is the one word that is not stable English: in the UK, Ireland, Australia, New Zealand,
 * India and South Africa it means the utility, and searching it there returned gas suppliers and
 * car parks (issue #338). So the fuel chip asks for what that region calls it.
 */
object CategoryQuery {
    /** Regions whose English says "petrol"; the query and the en-GB label agree on it. */
    private val PETROL_REGIONS = setOf("GB", "IE", "AU", "NZ", "IN", "ZA", "SG", "MY", "PK", "KE", "NG")

    /** The country the user is in ([Units.country], from the live position), else the locale's. */
    fun usesPetrol(locale: Locale = AppLocale.effective(), country: String? = Units.country.value): Boolean =
        (country ?: locale.country).uppercase(Locale.ROOT) in PETROL_REGIONS

    fun fuel(locale: Locale = AppLocale.effective(), country: String? = Units.country.value): String =
        if (usesPetrol(locale, country)) "Petrol station" else "Gas station"

    /** The chip label. English says "Petrol" or "Gas" by where the user is (an en-GB phone in the US says "Gas");
     *  any other language keeps its translated [R.string.cat_gas]. */
    fun fuelLabel(locale: Locale = AppLocale.effective(), country: String? = Units.country.value): Int = when {
        locale.language != "en" -> R.string.cat_gas
        usesPetrol(locale, country) -> R.string.cat_gas_petrol
        else -> R.string.cat_gas_gas
    }
}
