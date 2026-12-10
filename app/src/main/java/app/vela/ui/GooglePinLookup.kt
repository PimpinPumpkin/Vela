package app.vela.ui

import android.content.Context
import androidx.compose.runtime.mutableStateOf
import app.vela.core.data.GooglePinAddresses

/**
 * "Look up dropped pins on Google", on by default. On, a dropped pin, a tapped house number or a
 * building takes the address Google's own pin card shows; off, the address comes from Nominatim
 * and the point never reaches Google ([GooglePinAddresses]).
 */
object GooglePinLookup {
    val on = mutableStateOf(true)

    fun init(context: Context) {
        on.value = prefs(context).getBoolean(KEY, true)
        GooglePinAddresses.on = on.value
    }

    fun set(context: Context, value: Boolean) {
        on.value = value
        GooglePinAddresses.on = value
        prefs(context).edit().putBoolean(KEY, value).apply()
    }

    private fun prefs(c: Context) = c.getSharedPreferences("vela_settings", Context.MODE_PRIVATE)
    private const val KEY = "google_pin_addresses"
}
