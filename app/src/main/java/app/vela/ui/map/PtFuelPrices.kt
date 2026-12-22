package app.vela.ui.map

import app.vela.core.feed.Feed
import app.vela.core.feed.FuelPt
import app.vela.core.feed.OpenFeeds
import app.vela.core.model.Place
import app.vela.ui.FeedSwitches
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Portugal's fuel prices on gas stations among the results and on the open place ([FuelPt], SPEC 5.8),
 *  as [UkFuelPrices] fills the UK's: results show at once, the prices land when the list is in. */
internal class PtFuelPrices(feeds: OpenFeeds, private val scope: CoroutineScope, private val state: MutableStateFlow<MapUiState>) {
    private val source = FuelPt(feeds)
    private val gas: (Place) -> Boolean = { UkFuelPrices.isFuelByCategory(it) }

    fun bind() {
        scope.launch {
            state.map { it.results to it.selected }
                .distinctUntilChanged { a, b -> a.first === b.first && a.second === b.second }
                .collectLatest { (results, selected) ->
                    if (!FeedSwitches.isOn(Feed.DGEG) || (results + listOfNotNull(selected)).none { FuelPt.wants(it, gas) }) return@collectLatest
                    val all = source.stations() ?: return@collectLatest
                    val now = System.currentTimeMillis() / 1000
                    val (list, open) = withContext(Dispatchers.Default) { FuelPt.fill(results, all, now, gas) to selected?.let { FuelPt.fill(listOf(it), all, now, gas).single() } }
                    state.update { s ->
                        s.copy(results = if (s.results === results) list else s.results, selected = if (s.selected === selected) open else s.selected)
                    }
                }
        }
    }
}
