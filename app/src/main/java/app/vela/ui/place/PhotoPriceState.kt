package app.vela.ui.place

import android.content.Context
import android.widget.Toast
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import app.vela.R
import app.vela.core.currency.CountryCurrency
import app.vela.core.currency.EcbRateStore
import app.vela.core.currency.PricePlan
import app.vela.core.phototext.PhotoText
import app.vela.ui.HomeCurrency
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * "Convert prices" in the photo viewer: stays on like Translate until it is pressed again or the viewer closes. The
 * rates are asked for only when it goes on. A photo says once why nothing, or not everything, was converted.
 */
internal class PhotoPriceState {
    var on by mutableStateOf(false)
        private set
    var rates by mutableStateOf<EcbRateStore.Saved?>(null)
        private set

    /** The second source of rates was asked, for a currency the first lacks. Once per viewer. */
    private var asked by mutableStateOf(false)
    private val said = mutableStateMapOf<Int, Boolean>()
    private val plans = mutableStateMapOf<Int, PricePlan>()

    fun toggle(context: Context, scope: CoroutineScope, then: () -> Unit) {
        if (on) { on = false; said.clear(); then(); return }
        if (HomeCurrency.resolve() == null) { say(context, context.getString(R.string.place_photo_currency_nohome)); return }
        scope.launch {
            val saved = PhotoCurrency.loadRates(context)
            if (saved == null) { say(context, context.getString(R.string.place_photo_currency_norates)); return@launch }
            rates = saved
            asked = false
            on = true
            then()
        }
    }

    /** What the prices were converted with, for the caption, or null. */
    fun caption(context: Context, page: Int): String? {
        val plan = plans[page]?.takeIf { on } ?: return null
        val home = HomeCurrency.resolve() ?: return null
        return when {
            plan.priced > 0 -> rates?.let { PhotoCurrency.caption(context, it.rates, home, plan.viaFallback) }
            plan.missing.isNotEmpty() -> context.getString(R.string.place_photo_currency_missing, plan.missing.joinToString(", "))
            else -> context.getString(R.string.place_photo_currency_none)
        }
    }

    /** The prices of [page]'s [text] in the home currency, or null while the button is off or the photo unread. */
    @Composable
    fun plan(page: Int, current: Boolean, text: PhotoText?, country: String?): PricePlan? {
        val context = LocalContext.current
        val home = HomeCurrency.resolve()
        val now = rates
        val plan = remember(text, now, on, home, country) {
            if (!on || text == null || now == null || home == null) null
            else PhotoCurrency.plan(text, country, now.rates, home, app.vela.ui.AppLocale.calendarLocale())
        }
        LaunchedEffect(plan) { if (plan == null) plans.remove(page) else plans[page] = plan }
        LaunchedEffect(plan?.missing) {
            val have = rates
            if (plan == null || plan.missing.isEmpty() || asked || have == null) return@LaunchedEffect
            rates = PhotoCurrency.withFallback(context, have)
            asked = true
        }
        LaunchedEffect(plan, current, asked) {
            if (plan == null || !current || said[page] == true || plan.missing.isNotEmpty() && !asked) return@LaunchedEffect
            said[page] = true
            if (plan.missing.isNotEmpty()) say(context, context.getString(R.string.place_photo_currency_missing, plan.missing.joinToString(", ")))
            else if (plan.priced == 0) say(context, context.getString(R.string.place_photo_currency_none))
        }
        return plan
    }

    private fun say(context: Context, text: String) = Toast.makeText(context, text, Toast.LENGTH_SHORT).show()

    companion object {
        /** No button for a photo of a place that already uses the home currency. */
        fun offered(country: String?): Boolean = CountryCurrency.of(country).let { it == null || it != HomeCurrency.resolve() }
    }
}
