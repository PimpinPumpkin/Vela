package app.vela.ui.place

import android.content.Context
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import app.vela.core.airport.AirportIdentity
import app.vela.core.airport.AirportWait
import app.vela.core.airport.AirportWaitRepository
import app.vela.core.airport.WaitFigure
import app.vela.core.airport.chipFigure
import app.vela.core.airport.isFresh
import app.vela.core.data.LowDataMode
import app.vela.core.model.Place

/**
 * Airport security wait times in the app (SPEC 5.6c): the process-wide switch (Settings > Places, pref
 * `airport_wait`, ON by default), the one [AirportWaitRepository] (3 minute cache, one request per airport at a
 * time), the offline mirror, and the gate every surface asks before it shows or fetches anything. The place sheet,
 * the map chip and the route chooser read [waits], so one fetch feeds all three.
 */
object AirportWaits {
    val on = mutableStateOf(true)

    /** Mirrors the connectivity state the view model tracks; nothing is fetched or shown while true. */
    val offline = mutableStateOf(false)

    /** The latest answer per IATA code, observable. Entries are never removed; [fresh] judges age. */
    val waits = mutableStateMapOf<String, AirportWait>()

    val repository: AirportWaitRepository by lazy { AirportWaitRepository() }

    fun init(context: Context) {
        on.value = prefs(context).getBoolean(KEY, true)
    }

    fun set(context: Context, value: Boolean) {
        on.value = value
        prefs(context).edit().putBoolean(KEY, value).apply()
    }

    private fun prefs(c: Context) = c.getSharedPreferences("vela_settings", Context.MODE_PRIVATE)
    private const val KEY = "airport_wait"

    /** No fetch and no row while the toggle is off, offline or under Low data. */
    fun allowed(): Boolean = allowed(on.value, offline.value, LowDataMode.enabled)

    internal fun allowed(on: Boolean, offline: Boolean, lowData: Boolean): Boolean = on && !offline && !lowData

    /** The registry airport [place] is, or null. Never a guess; see [AirportIdentity.iataFor]. */
    fun iataFor(place: Place): String? =
        AirportIdentity.iataFor(place.name, place.category, place.location.lat, place.location.lng)
            ?.takeIf { repository.isSupported(it) }

    /** Fetches (or reuses the 3 minute cache) and publishes to [waits]. Null when gated, unsupported or the source failed. */
    suspend fun load(iata: String): AirportWait? {
        if (!allowed() || !repository.isSupported(iata)) return null
        val wait = repository.forAirport(iata) ?: return null
        waits[iata.uppercase()] = wait
        return wait
    }

    /** The shown answer for [iata]: recent, and only while the gate is open. Reads [waits], so a composable re-reads on change. */
    fun fresh(iata: String, nowMs: Long = System.currentTimeMillis()): AirportWait? {
        if (!allowed()) return null
        return waits[iata.uppercase()]?.takeIf { it.isFresh(nowMs) }
    }

    /** The "Security ~5 min" figure for the chip and the planner line, or null. */
    fun figure(iata: String, nowMs: Long = System.currentTimeMillis()): WaitFigure? = fresh(iata, nowMs)?.chipFigure()
}
