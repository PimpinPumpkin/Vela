package app.vela.web

import android.content.Context
import android.content.res.Resources
import android.telephony.TelephonyManager

/** Where Google is likely to think the phone is, for diagnostics lines: the cell network's country,
 *  else the SIM's, else the device locale's. A two-letter code, never a coordinate, so a report says
 *  which country without anyone asking for a location. The device locale comes from
 *  `Resources.getSystem()`: `Locale.getDefault()` is the in-app language once `AppLocale.wrap` has
 *  run, and the plain "English" choice has no country. */
object DiagRegion {
    fun of(ctx: Context): String = (runCatching {
        val tm = ctx.getSystemService(Context.TELEPHONY_SERVICE) as? TelephonyManager
        tm?.networkCountryIso?.takeIf { it.isNotBlank() } ?: tm?.simCountryIso?.takeIf { it.isNotBlank() }
    }.getOrNull() ?: Resources.getSystem().configuration.locales.get(0)?.country.orEmpty()).uppercase()
}
