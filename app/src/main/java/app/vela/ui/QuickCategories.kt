package app.vela.ui

import app.vela.ui.icons.Sym
import app.vela.ui.icons.SymOutlined

import android.content.Context
import androidx.compose.ui.graphics.vector.ImageVector
import app.vela.R

/**
 * The one list of quick-category chips. The map's chip row, the route chooser's "search along
 * route", the in-nav search, the place sheet and the car's lists all show these, in the same
 * order, so a chip means the same thing wherever it appears (2026-09-16: the three rows had
 * drifted to three different sets). Each chip sends a STABLE English query (Google understands
 * it in any locale, and OfflinePoiStore expands it offline); the label is what localizes.
 *
 * Which chips show and in what order is the user's (Settings > Search > Quick search buttons,
 * [QuickChipsPref]). [catalog] is every chip, [arranged] the catalog in the user's order and
 * [all] what the rows show.
 */
object QuickCategories {
    /** [key] names the chip in the saved order and hidden set: the query, except for the fuel
     *  chip, whose query says "Petrol station" in some regions and would not match its own
     *  saved key after a language change, and the groceries chip ([GROCERIES_KEY]). */
    data class Chip(val label: Int, val query: String, val icon: ImageVector, val key: String = query)

    const val FUEL_KEY = "Gas station"

    /** Every chip, most-used first, long tail at the end. Bars is left out while "Hide adult
     *  categories" is on: that filter drops every bar result, so the chip could only come back
     *  empty. Reading [HideAdult.on] here keeps the rows in step when the setting flips. */
    /** Whether [query] is a chip's own query or key: a kind of place by construction, so a search
     *  along a route never reads it as a name (`QueryNameFilter`). */
    fun isChipQuery(query: String): Boolean {
        val q = query.trim()
        return catalog().any { it.query.equals(q, ignoreCase = true) || it.key.equals(q, ignoreCase = true) }
    }

    /** The groceries chip's key, from when it asked "Groceries". It asks Google's category name,
     *  "Grocery store": Google ranks "Groceries" across the town whatever the window, and the
     *  store beside the user can miss every page (SPEC 5.6). */
    const val GROCERIES_KEY = "Groceries"

    fun catalog(): List<Chip> = listOfNotNull(
        Chip(R.string.cat_restaurants, "Restaurants", SymOutlined.Restaurant),
        Chip(R.string.cat_coffee, "Coffee", SymOutlined.LocalCafe),
        Chip(R.string.cat_gas, CategoryQuery.fuel(), Sym.LocalGasStation, key = FUEL_KEY),
        Chip(R.string.cat_groceries, "Grocery store", SymOutlined.LocalGroceryStore, key = GROCERIES_KEY),
        Chip(R.string.cat_things_to_do, "Things to do", SymOutlined.Attractions),
        Chip(R.string.cat_hotels, "Hotels", SymOutlined.Hotel),
        if (HideAdult.on.value) null else Chip(R.string.cat_bars, "Bars", SymOutlined.LocalBar),
        Chip(R.string.cat_ev, "EV charging station", SymOutlined.EvStation),
        Chip(R.string.cat_parking, "Parking", SymOutlined.LocalParking),
        Chip(R.string.cat_pharmacy, "Pharmacy", SymOutlined.LocalPharmacy),
        Chip(R.string.cat_atms, "ATMs", SymOutlined.LocalAtm),
        Chip(R.string.cat_parks, "Parks", SymOutlined.Park),
        Chip(R.string.cat_hospitals, "Hospitals", SymOutlined.LocalHospital),
        Chip(R.string.cat_banks, "Banks", SymOutlined.AccountBalance),
        Chip(R.string.cat_post_offices, "Post office", SymOutlined.LocalPostOffice),
        Chip(R.string.cat_campgrounds, "Campgrounds", SymOutlined.Cabin),
    )

    /** The catalog in the user's order, hidden chips included: the settings page and the map
     *  row's More menu. */
    fun arranged(): List<Chip> {
        val chips = catalog()
        val byKey = chips.associateBy { it.key }
        return QuickChipOrder.arrange(chips.map { it.key }, QuickChipsPref.order.value).mapNotNull { byKey[it] }
    }

    /** What the rows show: [arranged] minus the chips the user switched off. */
    fun all(): List<Chip> {
        val hidden = QuickChipsPref.hidden.value
        return arranged().filter { it.key !in hidden }
    }

    /** The same list for a drive in progress: fuel and charging lead, since those are what a
     *  driver stops for; the rest keep their order. */
    fun forDrive(): List<Chip> = all().let { list ->
        val first = setOf(R.string.cat_gas, R.string.cat_ev)
        list.filter { it.label in first } + list.filter { it.label !in first }
    }

    /** Moves the chip [key] by [delta] rows in the user's order (the settings page's handle). */
    fun move(context: Context, key: String, delta: Int) {
        val keys = arranged().map { it.key }
        val next = QuickChipOrder.moved(keys, key, delta)
        if (next != keys) QuickChipsPref.setOrder(context, next)
    }
}
