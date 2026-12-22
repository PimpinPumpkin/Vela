package app.vela.ui.place

import android.content.Context
import app.vela.R
import app.vela.core.currency.EcbRateClient
import app.vela.core.currency.EcbRateStore
import app.vela.core.currency.EcbRates
import app.vela.core.currency.FallbackRateClient
import app.vela.core.currency.FallbackRateStore
import app.vela.core.currency.PriceConverter
import app.vela.core.currency.PriceDetector
import app.vela.core.currency.PricePatch
import app.vela.core.currency.PricePlan
import app.vela.core.data.LowDataMode
import app.vela.core.phototext.PhotoText
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import java.io.File
import java.util.Locale

/**
 * The photo viewer's price conversion: the saved ECB rates, the place's country and the plan that turns a photo's text into price
 * patches. Rates are read only when the user turns the currency button on (the store asks the ECB at most once per 12 hours).
 */
internal object PhotoCurrency {
    private val client: OkHttpClient by lazy { OkHttpClient.Builder().build() }

    private fun store(context: Context) = EcbRateStore(File(context.cacheDir, "currency/ecb-rates.txt"), { EcbRateClient.fetch(client) })

    /** Called when the button goes on. Under Low data the saved copy is used and nothing is requested; null when no rates were ever saved. */
    suspend fun loadRates(context: Context): EcbRateStore.Saved? = withContext(Dispatchers.IO) {
        val s = store(context)
        if (LowDataMode.enabled) s.saved() else s.refresh()
    }

    private fun fxStore(context: Context) = FallbackRateStore(File(context.cacheDir, "currency/fx-rates.txt"), { FallbackRateClient.fetch(client) })

    /**
     * [have] plus the second source's rates for the currencies the ECB lacks; called only when a photo held such a price. One request a
     * day at most; under Low data only the saved copy is read; a failed fetch returns [have] unchanged (the "not converted" caption stays).
     */
    suspend fun withFallback(context: Context, have: EcbRateStore.Saved): EcbRateStore.Saved = withContext(Dispatchers.IO) {
        val s = fxStore(context)
        val fx = (if (LowDataMode.enabled) s.saved() else s.refresh())?.rates ?: return@withContext have
        have.copy(rates = have.rates.withFallback(fx))
    }

    /** The saved rates, never fetching (Settings lists their currencies); an IO call. */
    suspend fun savedRates(context: Context): EcbRateStore.Saved? = withContext(Dispatchers.IO) { store(context).saved() }

    fun plan(text: PhotoText, country: String?, rates: EcbRates, home: String, locale: Locale): PricePlan {
        val lines = text.lines.map { it.original }
        return PriceConverter.plan(lines, PriceDetector.detect(lines, country, text.sourceLanguage), rates, home, locale)
    }

    /** The caption; [viaFallback] names the currencies read from the second source, which the line credits with its own day. */
    fun caption(context: Context, rates: EcbRates, home: String, viaFallback: Set<String> = emptySet()): String {
        val day = rates.fallbackDate
        if (viaFallback.isEmpty() || day == null) return context.getString(R.string.place_photo_currency_caption, home, PriceConverter.shortDay(rates.date))
        return context.getString(R.string.place_photo_currency_caption_fx, home, PriceConverter.shortDay(rates.date), viaFallback.joinToString(", "), PriceConverter.shortDay(day))
    }

    /** Opens Settings on Appearance with the Home currency row lit up (the caption's tap). */
    fun openSetting(context: Context) {
        app.vela.ui.settings.SettingsOpener.open?.invoke(
            app.vela.ui.settings.SettingsSection.APPEARANCE, context.getString(R.string.settings_home_currency),
        )
    }
}

/**
 * The text the overlay draws: with [textOn] the translation, and on a price line the price swapped into it (or the line's own
 * text with the price swapped when the translation no longer carries the figures); without it only the price lines, each as its own
 * block so the existing fit rules apply to the price alone. Null when there is nothing to draw.
 */
internal fun composePricedText(text: PhotoText?, textOn: Boolean, patches: Map<Int, PricePatch>?): PhotoText? {
    if (text == null) return null
    if (patches == null) return if (textOn) text else null
    val lines = text.lines.mapIndexed { i, line ->
        val patch = patches[i]
        when {
            patch != null -> {
                val t = if (textOn && line.translated.isNotBlank()) swapPrices(line.translated, patch) ?: patch.lineText else patch.lineText
                line.copy(translated = t, paragraph = if (textOn) line.paragraph else -1)
            }
            textOn -> line
            else -> line.copy(translated = "", paragraph = -1)
        }
    }
    return text.copy(lines = lines)
}

/** [translated] with each original price replaced by its conversion; null when the translation no longer holds one of them. */
internal fun swapPrices(translated: String, patch: PricePatch): String? {
    var t = translated
    for ((orig, rep) in patch.swaps) {
        val i = t.indexOf(orig)
        if (i < 0) return null
        t = t.replaceRange(i, i + orig.length, rep)
    }
    return t
}

/** The Home currency picker's list: the currencies the saved ECB rates carry, by name; the pick itself stays listed even before any rates are saved. */
internal object PhotoCurrencyList {
    suspend fun codes(context: Context, chosen: String): List<String> {
        val have = PhotoCurrency.savedRates(context)?.rates?.codes.orEmpty()
        return (have + listOfNotNull(chosen.ifBlank { null })).distinct().sortedBy { name(it).lowercase() }
    }

    private fun name(code: String): String = runCatching { java.util.Currency.getInstance(code).getDisplayName(Locale.getDefault()) }.getOrDefault(code)

    /** "EUR Euro". */
    fun label(code: String): String = "$code ${name(code)}"
}
