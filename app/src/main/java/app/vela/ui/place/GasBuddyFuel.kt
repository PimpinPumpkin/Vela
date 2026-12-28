package app.vela.ui.place

import android.content.Context
import androidx.compose.runtime.mutableStateOf
import app.vela.core.data.FuelGb
import app.vela.core.data.LowDataMode
import app.vela.core.fuel.FuelCard
import app.vela.core.fuel.FuelGrade
import app.vela.core.fuel.FuelPrice
import app.vela.core.fuel.FuelStation
import app.vela.core.fuel.FuelStationMatcher
import app.vela.core.fuel.GasBuddyClient
import app.vela.core.model.Place
import app.vela.ui.map.MapUiState
import app.vela.ui.map.UkFuelPrices
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * GasBuddy's fuel prices in the app (SPEC 5.8): the switch (Settings > Places, on by default), the client with
 * its 15 minute memory, the station that is the open gas station, and how a station's prices are put on a
 * result. The view model calls [bind] once.
 */
internal object GasBuddyFuel {
    val on = mutableStateOf(true)

    /** The open place's GasBuddy station, as (place id, station); read by the sheet's fuel card. */
    val open = mutableStateOf<Pair<String, FuelStation>?>(null)

    val client: GasBuddyClient by lazy { GasBuddyClient() }

    fun init(context: Context) {
        on.value = prefs(context).getBoolean(KEY, true)
    }

    fun set(context: Context, value: Boolean) {
        on.value = value
        prefs(context).edit().putBoolean(KEY, value).apply()
    }

    private fun prefs(c: Context) = c.getSharedPreferences("vela_settings", Context.MODE_PRIVATE)
    private const val KEY = "fuel_gasbuddy"

    /** No fetch while the toggle is off, offline or under Low data. */
    fun allowed(offline: Boolean, lowData: Boolean): Boolean = on.value && !offline && !lowData

    /** A place that sells fuel for a vehicle, not a charger. */
    fun isGasStation(p: Place): Boolean = FuelGb.isGasStation(p, UkFuelPrices::isFuelByCategory)

    /** The station that IS [place], from one GasBuddy call around it (cached by cell), or null. */
    suspend fun stationFor(place: Place): FuelStation? =
        FuelStationMatcher.match(place, client.stationsNear(place.location.lat, place.location.lng))
            ?.takeIf { it.grades.isNotEmpty() }

    /** A search is a gas search when at least half of its results sell fuel. */
    fun isGasList(places: List<Place>): Boolean {
        val gas = places.count { isGasStation(it) }
        return gas > 0 && gas * 2 >= places.size
    }

    private val ORDER = listOf("regular", "midgrade", "premium", "diesel")

    /** "$4.60" for 4.599: the dollar sign and two decimals ([FuelCard.amount]). */
    fun priceText(g: FuelGrade): String = FuelCard.amount(g)

    /** Every grade with a price, the usual four first, as card cells. */
    fun cells(station: FuelStation): List<FuelPrice> =
        station.grades.sortedBy { ORDER.indexOf(it.name.lowercase()).let { i -> if (i < 0) ORDER.size else i } }
            .map { FuelPrice(it.name, priceText(it)) }

    /** The newest time a driver or the owner reported any of the grades, epoch ms. */
    fun newestPosted(station: FuelStation): Long? = station.grades.mapNotNull { it.postedEpochMs }.maxOrNull()

    /** [place] with the station's prices, in the shape Google's own come in ("$4.59/Regular"). */
    fun withStation(place: Place, station: FuelStation): Place {
        val cells = cells(station).ifEmpty { return place }
        val lead = cells.firstOrNull { it.grade.equals("Regular", true) } ?: cells.first()
        return place.copy(fuelPrice = lead.price + "/" + lead.grade)
    }

    /** [results] with prices on the gas stations that have none and match one of [stations]; the same list when nothing changed. */
    fun priced(results: List<Place>, stations: List<FuelStation>): List<Place> {
        var changed = false
        val out = results.map { p ->
            if (p.fuelPrice != null || !isGasStation(p)) p
            else FuelStationMatcher.match(p, stations)?.let { withStation(p, it) }?.also { changed = true } ?: p
        }
        return if (changed) out else results
    }

    /**
     * Follows the results and the open place: a gas search gets one request for its area, which prices the
     * stations Google gives no price for, and an open gas station gets one for its own area (often the same,
     * from memory). [state] is the map's.
     */
    fun bind(scope: CoroutineScope, state: MutableStateFlow<MapUiState>) {
        scope.launch {
            state.map { it.results }.distinctUntilChanged { a, b -> a === b }.collectLatest { results ->
                if (!isGasList(results) || results.none { it.fuelPrice == null && isGasStation(it) } || !allowed(state.value)) return@collectLatest
                val at = results.first { isGasStation(it) }.location
                val stations = client.stationsNear(at.lat, at.lng)
                state.update { s ->
                    if (s.results !== results) return@update s
                    val priced = priced(results, stations)
                    if (priced === results) s else s.copy(results = priced)
                }
            }
        }
        scope.launch {
            state.map { it.selected }.distinctUntilChanged { a, b -> a?.id == b?.id && a?.placeType == b?.placeType && a?.category == b?.category && a?.address == b?.address }.collectLatest { p ->
                if (open.value?.first != p?.id) open.value = null
                if (p == null || !isGasStation(p) || !allowed(state.value)) return@collectLatest
                stationFor(p)?.let { open.value = p.id to it }
            }
        }
    }

    private fun allowed(s: MapUiState): Boolean = allowed(s.offline, s.lowData || LowDataMode.enabled)
}
