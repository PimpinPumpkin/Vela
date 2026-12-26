package app.vela.ui

import android.content.Context
import android.content.res.Resources
import androidx.compose.runtime.mutableStateOf
import app.vela.core.currency.CountryCurrency
import java.util.Locale

/**
 * The currency the photo viewer's price toggle converts to (Settings > Appearance > Home currency). Blank follows the phone's region
 * (the device locale's currency); a code is the user's own pick from the currencies the saved ECB rates carry.
 */
object HomeCurrency {
    val choice = mutableStateOf("")

    private fun prefs(c: Context) = c.getSharedPreferences("vela_settings", Context.MODE_PRIVATE)

    fun init(context: Context) {
        choice.value = prefs(context).getString("home_currency", "").orEmpty()
    }

    fun set(context: Context, code: String) {
        choice.value = code
        prefs(context).edit().putString("home_currency", code).apply()
    }

    /** The phone's region currency; null when the device locale names no country. */
    fun phoneRegion(): String? = CountryCurrency.ofLocale(Resources.getSystem().configuration.locales.get(0) ?: Locale.getDefault())

    /** The currency prices convert to: the user's pick, else the phone's region; null when neither exists. */
    fun resolve(): String? = choice.value.ifBlank { null } ?: phoneRegion()
}
