package app.vela.ui.map

import app.vela.core.data.FuelGb
import app.vela.core.model.Place
import app.vela.core.source.LiveSources
import app.vela.core.source.Pumps
import app.vela.core.source.hasPumps
import app.vela.core.source.pumpAt
import app.vela.core.source.pumps
import app.vela.data.LiveSites
import app.vela.data.OtherSiteSwitches
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Fuel prices of the countries whose stations report them, on gas stations among the results and on the open place (SPEC 5.16), as
 *  [PtFuelPrices] fills Portugal's: results show at once, the prices land when the list is in. */
internal class SiteFuelPrices(private val scope: CoroutineScope, private val state: MutableStateFlow<MapUiState>) {
    private val gas: (Place) -> Boolean = { UkFuelPrices.isFuelByCategory(it) }

    fun bind() {
        scope.launch {
            state.map { it.results to it.selected }
                .distinctUntilChanged { a, b -> a.first === b.first && a.second === b.second }
                .collectLatest { (results, selected) ->
                    val live = LiveSites.live ?: return@collectLatest
                    val list = fill(live, results)
                    val open = selected?.let { fill(live, listOf(it)).single() }
                    if (list === results && open === selected) return@collectLatest
                    state.update { s ->
                        s.copy(results = if (s.results === results) list else s.results, selected = if (s.selected === selected) open else s.selected)
                    }
                }
        }
    }

    /** [places] with their prices, from the list around the first station without one; the same list when there is nothing to fill. */
    private suspend fun fill(live: LiveSources, places: List<Place>): List<Place> {
        val first = places.firstOrNull { wants(it) && live.hasPumps(it.location, OtherSiteSwitches::on) } ?: return places
        val all = live.pumps(first.location, OtherSiteSwitches::on) ?: return places
        return withContext(Dispatchers.Default) { priced(places, all) }
    }

    private fun wants(p: Place) = p.fuelPrice == null && FuelGb.isGasStation(p, gas)

    private fun priced(places: List<Place>, all: Pumps): List<Place> {
        val out = places.map { p ->
            val s = if (wants(p)) pumpAt(p, all.stations) else null
            s?.line()?.let { p.copy(fuelPrice = it, fuelPriceAt = s.atS(), fuelSource = all.label) } ?: p
        }
        return if (out.indices.all { out[it] === places[it] }) places else out
    }
}
