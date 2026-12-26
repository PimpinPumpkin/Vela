package app.vela.ui

import android.content.Context
import androidx.compose.runtime.mutableStateOf

/**
 * Whether place pages show reviews at all. OFF means the sheet renders no review
 * section and the app never fetches reviews for a selected place (no hidden
 * WebView scrape, no review traffic). Same process-wide reactive holder shape as
 * [LiveReviews] / [Traffic], persisted in vela_settings.
 */
object ShowReviews {
    val on = mutableStateOf(true)

    fun init(context: Context) {
        on.value = prefs(context).getBoolean(KEY, true)
    }

    fun set(context: Context, value: Boolean) {
        on.value = value
        prefs(context).edit().putBoolean(KEY, value).apply()
    }

    private fun prefs(c: Context) = c.getSharedPreferences("vela_settings", Context.MODE_PRIVATE)
    private const val KEY = "show_reviews"
}

/**
 * Whether place pages load photos. OFF means no hero strip, no gallery, and no
 * photo fetch at all (the WebView gallery scrape is the heaviest per-place
 * request, so this is also the data-saver switch).
 */
object LoadPhotos {
    val on = mutableStateOf(true)

    fun init(context: Context) {
        on.value = prefs(context).getBoolean(KEY, true)
    }

    fun set(context: Context, value: Boolean) {
        on.value = value
        prefs(context).edit().putBoolean(KEY, value).apply()
    }

    private fun prefs(c: Context) = c.getSharedPreferences("vela_settings", Context.MODE_PRIVATE)
    private const val KEY = "load_photos"
}

/**
 * Whether viewed places are cached for offline use. ON (default): every successful
 * online detail + review load is written to disk (tiny JSON), photos are prefetched
 * into Coil's disk cache, and opening a cached place with no network serves the
 * stored copy instead of an empty sheet. Text menus are not parsed anywhere yet,
 * so there is nothing of them to cache.
 */
object OfflinePlaces {
    val on = mutableStateOf(true)

    fun init(context: Context) {
        on.value = prefs(context).getBoolean(KEY, true)
    }

    fun set(context: Context, value: Boolean) {
        on.value = value
        prefs(context).edit().putBoolean(KEY, value).apply()
    }

    private fun prefs(c: Context) = c.getSharedPreferences("vela_settings", Context.MODE_PRIVATE)
    private const val KEY = "offline_places"
}

/**
 * Whether to hide adult / nightlife categories (bars, clubs, casinos, liquor stores, adult, smoking,
 * gambling, …) from search results and the ambient map. OFF by default (everything shown); ON drops
 * those places at the data-source seam via [app.vela.core.data.CategoryFilter]. Matches on Google's
 * free-text CATEGORY only, never the name, so a place categorized "Restaurant" is always kept. Same
 * process-wide reactive holder shape as [ShowReviews] / [LoadPhotos], persisted in vela_settings.
 */
object HideAdult {
    val on = mutableStateOf(false)

    fun init(context: Context) {
        on.value = prefs(context).getBoolean(KEY, false)
        app.vela.core.data.CategoryFilter.enabled = on.value
    }

    fun set(context: Context, value: Boolean) {
        on.value = value
        app.vela.core.data.CategoryFilter.enabled = value // gate the :core data-source seam
        prefs(context).edit().putBoolean(KEY, value).apply()
    }

    private fun prefs(c: Context) = c.getSharedPreferences("vela_settings", Context.MODE_PRIVATE)
    private const val KEY = "hide_adult"
}

/**
 * Whether to hide links that launch arbitrary EXTERNAL web content from a place: the Website pill/row,
 * the Street View pano (opens Google externally), and the Book online / Reserve / Order online action.
 * OFF by default (everything shown); ON suppresses those so no place-detail control opens an arbitrary
 * site. Internal actions (dial, directions, share a `geo:` pin) are unaffected. Same process-wide
 * reactive holder shape as [ShowReviews] / [LoadPhotos], persisted in vela_settings.
 */
object HideExternalLinks {
    val on = mutableStateOf(false)

    fun init(context: Context) {
        on.value = prefs(context).getBoolean(KEY, false)
    }

    fun set(context: Context, value: Boolean) {
        on.value = value
        prefs(context).edit().putBoolean(KEY, value).apply()
    }

    private fun prefs(c: Context) = c.getSharedPreferences("vela_settings", Context.MODE_PRIVATE)
    private const val KEY = "hide_external_links"
}

/** Reviews load only when the user taps "Show reviews" on a place (pref `reviews_on_tap`, off). */
object ReviewsOnTap {
    val on = mutableStateOf(false)

    fun init(context: Context) {
        on.value = prefs(context).getBoolean(KEY, false)
    }

    fun set(context: Context, value: Boolean) {
        on.value = value
        prefs(context).edit().putBoolean(KEY, value).apply()
    }

    private fun prefs(c: Context) = c.getSharedPreferences("vela_settings", Context.MODE_PRIVATE)
    private const val KEY = "reviews_on_tap"
}

/** Routes ask Google for live traffic only after the user taps "Show traffic" (pref
 *  `route_traffic_on_tap`, off). Until then directions come from the open router alone. */
object RouteTrafficOnTap {
    val on = mutableStateOf(false)

    fun init(context: Context) {
        on.value = prefs(context).getBoolean(KEY, false)
    }

    fun set(context: Context, value: Boolean) {
        on.value = value
        prefs(context).edit().putBoolean(KEY, value).apply()
    }

    private fun prefs(c: Context) = c.getSharedPreferences("vela_settings", Context.MODE_PRIVATE)
    private const val KEY = "route_traffic_on_tap"
}

/** Place photos load only when the user taps Show photos (pref `photos_on_tap`, off). */
object PhotosOnTap {
    val on = mutableStateOf(false)

    fun init(context: Context) {
        on.value = prefs(context).getBoolean(KEY, false)
    }

    fun set(context: Context, value: Boolean) {
        on.value = value
        prefs(context).edit().putBoolean(KEY, value).apply()
    }

    private fun prefs(c: Context) = c.getSharedPreferences("vela_settings", Context.MODE_PRIVATE)
    private const val KEY = "photos_on_tap"
}

/** Retry a place's details while popular times are missing (pref `details_retry`, on). Off = one request. */
object DetailsRetry {
    val on = mutableStateOf(true)

    fun init(context: Context) {
        on.value = prefs(context).getBoolean(KEY, true)
    }

    fun set(context: Context, value: Boolean) {
        on.value = value
        prefs(context).edit().putBoolean(KEY, value).apply()
    }

    private fun prefs(c: Context) = c.getSharedPreferences("vela_settings", Context.MODE_PRIVATE)
    private const val KEY = "details_retry"
}

/** Settings > Privacy "Fill missing details from Bing" (SPEC 5.9, pref `bing_details`, on). On, a
 *  place page with no hours, phone, website or address asks Bing Maps for them. */
object BingDetailsPref {
    val on = mutableStateOf(true)

    fun init(context: Context) {
        on.value = prefs(context).getBoolean(KEY, true)
    }

    fun set(context: Context, value: Boolean) {
        on.value = value
        prefs(context).edit().putBoolean(KEY, value).apply()
    }

    private fun prefs(c: Context) = c.getSharedPreferences("vela_settings", Context.MODE_PRIVATE)
    private const val KEY = "bing_details"
}

/** Settings > Privacy "Reviews from other sites" (SPEC 5.10, pref `bing_reviews`, on). On, opening a
 *  place's reviews asks Bing Maps for the few it lists from Yelp or Tripadvisor. */
object BingReviewsPref {
    val on = mutableStateOf(true)

    fun init(context: Context) {
        on.value = prefs(context).getBoolean(KEY, true)
    }

    fun set(context: Context, value: Boolean) {
        on.value = value
        prefs(context).edit().putBoolean(KEY, value).apply()
    }

    private fun prefs(c: Context) = c.getSharedPreferences("vela_settings", Context.MODE_PRIVATE)
    private const val KEY = "bing_reviews"
}

/** Settings > Privacy "Restaurant Guru ratings and reviews" (SPEC 5.11, pref `restaurant_guru`, on).
 *  [google] (pref `restaurant_guru_google`, on) lets its copies of Google's rating and reviews stand
 *  in where Google gives none or only its limited view. */
object RestaurantGuruPref {
    val on = mutableStateOf(true)
    val google = mutableStateOf(true)

    fun init(context: Context) {
        on.value = prefs(context).getBoolean(KEY, true)
        google.value = prefs(context).getBoolean(KEY_GOOGLE, true)
    }

    fun set(context: Context, value: Boolean) {
        on.value = value
        prefs(context).edit().putBoolean(KEY, value).apply()
    }

    fun setGoogle(context: Context, value: Boolean) {
        google.value = value
        prefs(context).edit().putBoolean(KEY_GOOGLE, value).apply()
    }

    /** Whether the copies of Google's reviews are shown: with Google off, or in its limited view,
     *  which [placeLimited] says of the open place alone. */
    fun standsInForGoogle(placeLimited: Boolean): Boolean =
        google.value && (GoogleFree.on.value || placeLimited || app.vela.web.GoogleStanding.limited.value)

    private fun prefs(c: Context) = c.getSharedPreferences("vela_settings", Context.MODE_PRIVATE)
    private const val KEY = "restaurant_guru"
    private const val KEY_GOOGLE = "restaurant_guru_google"
}

/** The place page's "More reviews" for [RestaurantGuruPref]: a holder, so MapScreen takes no new callback. */
object RestaurantGuruActions {
    @Volatile var more: (() -> Unit)? = null
    val loading = mutableStateOf(false)
}

/** Settings > Search "Find other locations automatically" (discussion #656), default ON (the
 *  owner's call: the other locations are what a name search is for). Off, a name search that
 *  lands on one place offers them on a tap instead of asking Google with every such search. Mirrored into `:core` [app.vela.core.data.OtherLocations]. */
object OtherLocationsAuto {
    val on = mutableStateOf(true)

    fun init(context: Context) {
        on.value = prefs(context).getBoolean(KEY, true)
        app.vela.core.data.OtherLocations.auto = on.value
    }

    fun set(context: Context, value: Boolean) {
        on.value = value
        app.vela.core.data.OtherLocations.auto = value
        prefs(context).edit().putBoolean(KEY, value).apply()
    }

    private fun prefs(c: Context) = c.getSharedPreferences("vela_settings", Context.MODE_PRIVATE)
    private const val KEY = "other_locations_auto"
}

/** The place sheet's "Delete this drawing" action, set by the map's view model: the sheet is
 *  reached from MapScreen, which has no room for another callback (the verifier limit). */
/** The sheet's "Rename" for a saved place, set by the view model: a holder instead of one more
 *  PlaceSheet callback, since MapScreen cannot take another argument (the method size limit). */
object SavedActions {
    @Volatile var rename: ((place: app.vela.core.model.Place, name: String) -> Unit)? = null
}

/** The route pickers' "Avoid cameras" chip flips [FlockRouteAlert] itself and asks for the routes
 *  again through here; a holder so MapScreen takes no new callback (it is at the method limit). */
object RouteActions {
    @Volatile var camerasChanged: (() -> Unit)? = null
    /** The Bike tab's "Bike share" chip flipped [BikeShareTrips]: the bike-share trips are asked
     *  for again, the bike routes are not. */
    @Volatile var bikeShareChanged: (() -> Unit)? = null
    /** Turn-by-turn cycling steps between a bike-share leg's two stations, from the bike router. */
    @Volatile var bikeDirections: (suspend (app.vela.core.model.LatLng, app.vela.core.model.LatLng) -> List<String>)? = null
    /** The same from the walk router, for a bike-share trip's walks on the Bike tab. */
    @Volatile var walkDirections: (suspend (app.vela.core.model.LatLng, app.vela.core.model.LatLng) -> List<String>)? = null
    /** Starts leg-by-leg guidance on a bike-share trip from the Bike tab. */
    @Volatile var startTransit: ((app.vela.core.model.TransitItinerary) -> Unit)? = null
    /** "Add to home screen" in the route card's menu: pins the trip on screen as a shortcut. */
    @Volatile var pinTrip: ((label: String, iconKey: String, themed: Boolean) -> Unit)? = null
    /** The current trip's travel mode as a shortcut glyph key, the dialog's starting pick. */
    @Volatile var modeKey: (() -> String)? = null
}

/** The parking spot, for surfaces away from the map's own parking button: the arrival card
 *  offers to save where a drive ended. Set by the view model. */
object ParkingActions {
    /** Saves the current position as the parking spot. False with no fix. */
    @Volatile var saveHere: (() -> Boolean)? = null
    /** Saves a given point as the parking spot: the car's arrival card, with the car's own fix. */
    @Volatile var saveAt: ((app.vela.core.model.LatLng) -> Unit)? = null
    /** Was the trip that just ended a drive? Walking to a place parks nothing. */
    @Volatile var arrivedByCar: (() -> Boolean)? = null
    /** When the current spot was saved, in epoch milliseconds. 0 with none. */
    @Volatile var parkedAt: (() -> Long)? = null
}

object ShapeActions {
    @Volatile var delete: (() -> Unit)? = null
    @Volatile var edit: (() -> Unit)? = null
}

/** The results list's "Open now" chip tells the view model through here, so the search can be
 *  asked again for open places: a holder, since MapScreen cannot take another callback. */
object SearchActions {
    @Volatile var openNow: ((on: Boolean) -> Unit)? = null
}

/** Settings > Search "Open now on by default" (#1027), default off. On, a search for a kind of
 *  place ([app.vela.core.search.SearchKind.isKindQuery]) is asked the way the results list's Open
 *  now chip asks it, and the list opens with the chip on. [soon] is "Include places opening soon",
 *  also default off: the chip also keeps a place that opens within [soonMinutes]. */
object OpenNowDefault {
    val on = mutableStateOf(false)
    val soon = mutableStateOf(false)

    fun init(context: Context) {
        on.value = prefs(context).getBoolean(KEY, false)
        soon.value = prefs(context).getBoolean(KEY_SOON, false)
    }

    fun set(context: Context, value: Boolean) {
        on.value = value
        prefs(context).edit().putBoolean(KEY, value).apply()
    }

    fun setSoon(context: Context, value: Boolean) {
        soon.value = value
        prefs(context).edit().putBoolean(KEY_SOON, value).apply()
    }

    /** Whether "Include places opening soon" is offered: the `openSoon` dial. Off, the row is
     *  hidden and the filter counts open places only. */
    fun soonOffered(): Boolean = AppTune.on("openSoon", true)

    /** How far ahead "Include places opening soon" looks, in minutes (`openSoonMin`). */
    fun windowMinutes(): Int = AppTune.value("openSoonMin", 30.0).coerceIn(5.0, 120.0).toInt()

    /** The minutes ahead a place may open in and still pass the Open now filter: [windowMinutes]
     *  while "Include places opening soon" is on and offered, else 0. */
    fun soonMinutes(): Int = if (soon.value && soonOffered()) windowMinutes() else 0

    /** With [soonMinutes] above 0: when fewer of Google's plain answer than this pass the Open now
     *  filter, Google's open now answer joins it (`openSoonFew`, 0 never). */
    fun fewBelow(): Int = AppTune.value("openSoonFew", 10.0).coerceIn(0.0, 60.0).toInt()

    private fun prefs(c: Context) = c.getSharedPreferences("vela_settings", Context.MODE_PRIVATE)
    private const val KEY = "open_now_default"
    private const val KEY_SOON = "open_now_soon"
}
