package app.vela.core.currency

import java.util.Currency
import java.util.Locale

/** The currency a country uses (the JVM's own ISO 4217 table, so no list to keep here) and a few facts about writing amounts. */
object CountryCurrency {
    fun of(country: String?): String? {
        val cc = country?.trim()?.uppercase()?.takeIf { it.length == 2 } ?: return null
        return runCatching { Currency.getInstance(Locale.Builder().setRegion(cc).build()).currencyCode }.getOrNull()
    }

    /** The home currency of a locale that carries a country; null for a bare language. */
    fun ofLocale(locale: Locale): String? = of(locale.country)

    /**
     * The one country a language is spoken in as a menu language, for a photo whose place country is unknown. Languages that
     * several countries share (English, Spanish, German, Chinese, Portuguese, French) give nothing.
     */
    fun countryOfLanguage(language: String?): String? = when (language?.lowercase()?.substringBefore('-')?.substringBefore('_')) {
        "ja" -> "JP"; "ko" -> "KR"; "hu" -> "HU"; "cs" -> "CZ"; "pl" -> "PL"; "sv" -> "SE"; "da" -> "DK"
        "nb", "no", "nn" -> "NO"; "th" -> "TH"; "tr" -> "TR"; "he", "iw" -> "IL"; "ro" -> "RO"; "vi" -> "VN"; "id" -> "ID"
        else -> null
    }

    // Currencies whose everyday prices carry no decimals although ISO 4217 lists two (HUF, IDR, COP and the like).
    private val PRACTICAL_ZERO = setOf("HUF", "IDR", "COP", "IRR", "LBP", "LAK", "KHR", "MMK", "UZS", "TZS", "MGA")

    /** Digits shown after the point for prices in [code]: 0 for yen, forint and the like, else the currency's own count. */
    fun fractionDigits(code: String): Int {
        if (code in PRACTICAL_ZERO) return 0
        return runCatching { Currency.getInstance(code).defaultFractionDigits.coerceAtLeast(0) }.getOrDefault(2)
    }
}
