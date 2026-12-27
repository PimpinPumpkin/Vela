package app.vela.car.screen

import androidx.car.app.CarContext
import androidx.car.app.Screen
import androidx.car.app.model.Action
import androidx.car.app.model.ItemList
import androidx.car.app.model.Row
import androidx.car.app.model.Template
import androidx.car.app.model.SearchTemplate
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import app.vela.core.model.Place
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Dispatchers
import app.vela.data.ContactAddresses
import app.vela.car.appString

/** Destination search on the car. While typing, the provider's AUTOCOMPLETE ([app.vela.core.data.MapDataSource.suggest],
 *  one small request) answers, biased to the last known location; the full
 *  [app.vela.core.data.MapDataSource.search] runs only when the query is submitted or a bare
 *  query row is picked. Tapping a result previews a route to it.
 *
 *  It used to run the full search on every keystroke (2026-09-22, "spinning forever" on the
 *  head unit): three result pages plus the nearby pass per letter, and cancelling the coroutine
 *  never aborted the HTTP calls, so a typed word queued a dozen requests behind OkHttp's
 *  per-host limit and the spinner waited for the whole backlog. */
class SearchCarScreen(
    carContext: CarContext,
    private val deps: CarDeps,
    /** A query to search at once, from a NAVIGATE intent's place name; null opens an empty box. */
    private val initialQuery: String? = null,
) : Screen(carContext) {

    private var results: List<Place> = emptyList()
    /** Bare query rows from the autocomplete ("Starbucks"): picking one runs the full search. */
    private var queries: List<String> = emptyList()
    // Contact rows (issue #243, opt-in Settings > Search): matched on the phone against the
    // in-memory address list, shown above the search results; picking one geocodes the
    // address and previews a route under the person's name.
    private var contacts: List<ContactAddresses.Entry> = emptyList()
    private var searching = false
    // Google refused the search or it failed: [results] are open map data ([CarOpenSearch]).
    private var openData = false
    private var searchJob: Job? = null
    /** What is in the box now; blank shows the destinations. */
    private var typed = ""
    /** "Take me home" with no Home saved: the line the list shows instead of rows. */
    private var unset: String? = null


    init {
        // Searched once the screen exists, so the first invalidate reaches the host.
        initialQuery?.let { query ->
            searching = true
            lifecycle.addObserver(object : DefaultLifecycleObserver {
                override fun onCreate(owner: LifecycleOwner) = runSearch(query, submit = true)
            })
        }
    }

    override fun onGetTemplate(): Template {
        val callback = object : SearchTemplate.SearchCallback {
            override fun onSearchTextChanged(searchText: String) = runSearch(searchText, submit = false)
            override fun onSearchSubmitted(searchText: String) = runSearch(searchText, submit = true)
        }
        // With nothing typed the list is the destinations, as Google's car search opens on its
        // Recent tab: the keyboard waits for a tap on the box so they can be seen.
        val landing = if (initialQuery == null) MainCarScreen.destinations(deps) else emptyList()
        val builder = SearchTemplate.Builder(callback)
            .setHeaderAction(Action.BACK)
            .setShowKeyboardByDefault(initialQuery == null && landing.isEmpty())
        initialQuery?.let { builder.setInitialSearchText(it) }
        if (searching) {
            builder.setLoading(true)
        } else {
            val list = ItemList.Builder()
            if (results.isEmpty() && contacts.isEmpty() && queries.isEmpty() && typed.isBlank() && landing.isNotEmpty()) {
                landing.take(LANDING_ROWS - 1).forEach { d ->
                    list.addItem(
                        MainCarScreen.destinationRow(carContext, d, browsable = false) {
                            screenManager.push(RoutePreviewCarScreen(carContext, deps, d.name, d.location, address = d.address))
                        },
                    )
                }
                list.addItem(
                    Row.Builder()
                        .setTitle(carContext.appString(app.vela.R.string.car_more_nearby))
                        .setOnClickListener { screenManager.push(NearbyCarScreen(carContext, deps)) }
                        .build(),
                )
            } else if (results.isEmpty() && contacts.isEmpty() && queries.isEmpty()) {
                list.setNoItemsMessage(unset ?: carContext.appString(if (openData) app.vela.R.string.car_search_down else app.vela.R.string.car_search_hint))
            } else {
                // The rows are open map data: a note first, one of the six rows.
                val note = openData && results.isNotEmpty()
                if (note) list.addItem(Row.Builder().setTitle(carContext.appString(app.vela.R.string.car_open_data)).build())
                contacts.forEach { e ->
                    list.addItem(
                        Row.Builder()
                            .setTitle(e.name)
                            .addText(listOfNotNull(carContext.appString(app.vela.R.string.suggestion_contact_badge), e.type, e.address).joinToString(" · "))
                            .setOnClickListener { openContact(e) }
                            .build(),
                    )
                }
                val room = 6 - contacts.size - (if (note) 1 else 0)
                results.take(room).forEach { p ->
                    list.addItem(
                        Row.Builder()
                            .setTitle(p.name)
                            .apply { p.address?.let { addText(it) } }
                            // A gas station's price on its own line (Google's in the US, the UK
                            // government's Fuel Finder in the UK, SPEC 5.8).
                            .apply { p.fuelPrice?.let { addText(it) } }
                            // NOT browsable — SearchTemplate rows are plain clickable results (browsable
                            // implies a drill-in sublist and isn't valid here). onClick pushes preview.
                            .setOnClickListener {
                                screenManager.push(RoutePreviewCarScreen(carContext, deps, p.name, p.location, p))
                            }
                            .build(),
                    )
                }
                queries.take((room - results.size).coerceAtLeast(0)).forEach { q ->
                    list.addItem(
                        Row.Builder()
                            .setTitle(q)
                            .addText(carContext.appString(app.vela.R.string.car_search))
                            .setOnClickListener { runSearch(q, submit = true) }
                            .build(),
                    )
                }
            }
            builder.setItemList(list.build())
        }
        return builder.build()
    }

    private fun runSearch(raw: String, submit: Boolean) {
        searchJob?.cancel()
        typed = raw
        if (raw.isBlank()) {
            results = emptyList(); queries = emptyList(); contacts = emptyList(); unset = null; openData = false; searching = false; invalidate(); return
        }
        unset = null
        // Said into the host's mic, "drive to X" or "take me home" is a command, read as the
        // phone's search reads it (SPEC 9.5): the place is searched without the verb, and a
        // submitted Home, Work or "navigate to" opens the route preview.
        val intent = if (app.vela.core.config.CalibrationStore.latest.tune("carQueryIntents", 1.0) >= 0.5)
            app.vela.core.search.QueryIntents.parse(raw, app.vela.ui.AppLocale.effective().language) else null
        if (intent is app.vela.core.search.QueryIntent.Home || intent is app.vela.core.search.QueryIntent.Work) {
            val kind = if (intent is app.vela.core.search.QueryIntent.Home) app.vela.core.model.ShortcutKind.HOME else app.vela.core.model.ShortcutKind.WORK
            if (submit) { openShortcut(kind); return }
            // While typing, the saved place is the one row, not businesses named "Take Me Home".
            deps.shortcuts.get(kind)?.let { s ->
                results = listOf(s.toPlace()); queries = emptyList(); contacts = emptyList(); openData = false; searching = false
                invalidate()
                return
            }
        }
        val text = when (intent) {
            is app.vela.core.search.QueryIntent.NavigateTo -> intent.query
            is app.vela.core.search.QueryIntent.Search -> intent.query
            else -> raw
        }.ifBlank { raw }
        val openTop = submit && intent is app.vela.core.search.QueryIntent.NavigateTo
        // Only a submit shows the spinner: while typing the previous rows stay up and are
        // replaced when the next answer lands, the way the Google app's list behaves.
        if (submit) { searching = true; invalidate() }
        searchJob = lifecycleScope.launch {
            if (!submit) delay(300) // debounce
            val near = deps.locationProvider.lastKnown()
            val foundContacts = if (app.vela.ui.ContactsSearch.enabled.value && text.length >= 2) {
                withContext(Dispatchers.IO) { ContactAddresses.ensureLoaded(carContext) }
                ContactAddresses.matches(text, 2)
            } else emptyList()
            var foundQueries: List<String> = emptyList()
            var open = false
            var found: List<Place> = try {
                if (submit) {
                    deps.mapDataSource.search(text, near).places
                } else {
                    val auto = deps.mapDataSource.suggest(text, near, suggestSpanM(text))
                    foundQueries = auto.queries
                    // Nothing from the autocomplete (Google off): the online search answers instead.
                    if (auto.places.isEmpty() && auto.queries.isEmpty()) deps.mapDataSource.search(text, near).places else auto.places
                }
            } catch (e: CancellationException) {
                throw e // superseded by a newer keystroke: never publish its rows
            } catch (e: Exception) {
                // Google refused it, the reply failed or there is no signal: answered as the phone
                // answers it. While typing only the downloaded places archives are read.
                open = true
                CarOpenSearch.find(deps, text, near, stream = submit).also {
                    android.util.Log.i("VelaSearch", "car search: Google ${if (e is app.vela.core.data.google.GoogleRefusedException) "refused" else "failed"}; open map data has ${it.size}")
                }
            }
            // Google answered with nothing: the downloaded packs, the way the phone's offline
            // search reads them (a typed address leads, then places). The data source never reads
            // the packs itself.
            if (!open && found.isEmpty() && foundQueries.isEmpty()) {
                found = withContext(Dispatchers.IO) { offlineSearch(text, near) }
            }
            ensureActive()
            contacts = foundContacts
            results = found
            queries = foundQueries
            openData = open
            searching = false
            invalidate()
            fillFuelPrices(found)
            // "Navigate to X": the top hit's route preview, with the list behind it for a wrong one.
            if (openTop) found.firstOrNull()?.let { p -> screenManager.push(RoutePreviewCarScreen(carContext, deps, p.name, p.location, p)) }
        }
    }

    /** "Take me home" or "go to work": the saved shortcut's route preview, or a line saying it is not set. */
    private fun openShortcut(kind: app.vela.core.model.ShortcutKind) {
        val s = deps.shortcuts.get(kind)
        if (s == null) {
            results = emptyList(); queries = emptyList(); contacts = emptyList(); openData = false; searching = false
            unset = carContext.appString(if (kind == app.vela.core.model.ShortcutKind.HOME) app.vela.R.string.car_home_unset else app.vela.R.string.car_work_unset)
            invalidate()
            return
        }
        searching = false
        invalidate()
        screenManager.push(RoutePreviewCarScreen(carContext, deps, s.name, s.location, address = s.address))
    }

    /** UK gas stations get their price once the Fuel Finder file is ready (SPEC 5.8); the rows
     *  show first, and a newer search's rows are never overwritten. */
    private fun fillFuelPrices(shown: List<Place>) {
        lifecycleScope.launch {
            val filled = app.vela.ui.map.UkFuelPrices.fill(carContext, deps.http, shown)
            if (filled !== shown && results === shown) { results = filled; invalidate() }
        }
    }

    /** Geocode the contact's address (the one string that leaves the phone) and preview a route. */
    private fun openContact(e: ContactAddresses.Entry) {
        searchJob?.cancel()
        searching = true
        invalidate()
        searchJob = lifecycleScope.launch {
            val near = deps.locationProvider.lastKnown()
            val hit = try {
                deps.mapDataSource.search(e.address, near).places.firstOrNull()
            } catch (c: CancellationException) {
                throw c
            } catch (x: Exception) {
                // Google refused it or the reply failed: the open search knows addresses.
                CarOpenSearch.find(deps, e.address, near, stream = false).firstOrNull()
            }
            searching = false
            if (hit != null) {
                screenManager.push(RoutePreviewCarScreen(carContext, deps, e.name, hit.location, hit))
            } else {
                invalidate()
            }
        }
    }

    private fun offlineSearch(text: String, near: app.vela.core.model.LatLng?): List<Place> {
        val addrs = runCatching { deps.offlineAddresses.lookup(text, near, limit = 4) }.getOrDefault(emptyList())
        // Places around the car only, as for a search Google refused (CarOpenSearch.AREA_M).
        val pois = app.vela.core.data.OfflineRank.within(
            runCatching { deps.offlinePois.search(text, near, limit = 12) }.getOrDefault(emptyList()), near, CarOpenSearch.AREA_M,
        )
        return (if (app.vela.core.data.OfflineAddressStore.leads(text, pois)) addrs + pois else pois + addrs).distinctBy { it.id }
    }

    private companion object {
        /** The autocomplete window around the car: a town, like the phone's default. */
        const val ADDRESS_SPAN_M = 20_000.0

        /** The window asked around the car: the phone's around the user, wider for a house address. */
        fun suggestSpanM(text: String): Double =
            if (app.vela.core.util.AddressQuery.parse(text) != null) ADDRESS_SPAN_M else app.vela.ui.map.SuggestDials.aroundM()
        /** Rows with nothing typed, the last being nearby places: the six a result list shows. */
        const val LANDING_ROWS = 6
    }
}
