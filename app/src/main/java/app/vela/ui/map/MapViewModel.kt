package app.vela.ui.map

import app.vela.ui.place.isListing
import app.vela.ui.place.LinkTrip
import android.content.Context
import app.vela.R
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.vela.core.config.CalibrationStore
import app.vela.core.config.Notice
import app.vela.core.data.CalibrationNeededException
import app.vela.core.data.MapDataSource
import app.vela.core.data.MapLink
import app.vela.core.data.MapLinkParser
import app.vela.core.data.OfflinePoiStore
import app.vela.core.data.RecentPlace
import app.vela.core.data.RecentQuery
import app.vela.core.data.RouteCorridor
import app.vela.core.data.OverpassPois
import app.vela.core.data.PlaceShortcutStore
import app.vela.core.data.RecentPlaceStore
import app.vela.core.data.RecentSearchStore
import app.vela.core.data.SavedPlaceStore
import app.vela.core.data.tiles.MapStyle
import app.vela.core.location.LocationProvider
import app.vela.core.model.LatLng
import app.vela.core.model.Place
import app.vela.core.model.areaZoom
import app.vela.core.model.Review
import app.vela.core.model.Route
import app.vela.core.model.SavedPlace
import app.vela.core.model.ShortcutKind
import app.vela.core.model.TravelMode
import app.vela.ui.formatDuration
import app.vela.ui.spokenDuration
import app.vela.core.model.bearingTo
import app.vela.core.model.distanceTo
import app.vela.core.nav.NavSession
import app.vela.core.nav.NavState
import app.vela.core.voice.PiperCatalog
import app.vela.core.voice.PiperVoice
import app.vela.core.voice.VelaPiper
import app.vela.core.voice.VoiceEngine
import app.vela.core.voice.VoiceGuide
import app.vela.voice.KokoroInstaller
import app.vela.voice.PiperSynth
import app.vela.voice.VoiceInstaller
import app.vela.service.NavigationService
import app.vela.core.model.TransitItinerary
import app.vela.core.model.TransitStep
import app.vela.web.WebDirectionsFetcher
import app.vela.web.WebPhotoFetcher
import app.vela.web.WebReviewsFetcher
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlin.coroutines.coroutineContext
import kotlin.math.abs
import kotlin.math.pow
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.sync.withPermit
import javax.inject.Inject

/** Which directions endpoint the "Choose on map" crosshair is currently setting. */
enum class MapPick { ORIGIN, STOP, DEST }

/** Live step-by-step guidance through a transit trip (Moovit-style): the itinerary + which leg
 *  you're on. Advances by GPS proximity to each leg's end (or manually). */
data class TransitNavState(
    val itinerary: TransitItinerary,
    val stepIndex: Int = 0,
    val arrived: Boolean = false,
) {
    val step: TransitStep? get() = itinerary.steps.getOrNull(stepIndex)
    val isLastStep: Boolean get() = stepIndex >= itinerary.steps.lastIndex
}

/** A match found in the user's OWN data (issue #180) as they type, surfaced above the network
 *  suggestions, instantly and offline. A recent QUERY re-runs the search; anything place-backed
 *  ([place] non-null: a saved-list place, a saved shortcut, or a recently-viewed place) opens
 *  that place directly. [removable] rows carry the X to drop them from history. */
data class LocalSuggestion(
    val kind: Kind,
    val label: String,
    val sublabel: String?,
    val place: Place? = null,
    val query: String? = null,
    val removable: Boolean = false,
    /** CONTACT rows: the address book's label for this address ("Home", "Work"), platform-localized. */
    val badge: String? = null,
    /** CONTACT rows: the contact's thumbnail content: URI, if they have a photo. */
    val photoUri: String? = null,
) {
    // CONTACT rows (issue #243) carry the contact's postal address as [query]. Picking one
    // geocodes that address and opens the result under the CONTACT'S name (see
    // MapViewModel.openContactAddress); the address string is the only thing that leaves the phone.
    enum class Kind { RECENT_QUERY, RECENT_PLACE, SAVED_PLACE, CONTACT }
}

data class MapUiState(
    val center: LatLng? = null,
    // Camera zoom requested by a deep link (geo:...?z=17); one-shot - any ordinary selection
    // (place tap, long-press, search) clears it back to the default framing zooms.
    val centerZoom: Double? = null,
    // The map opened on a view that is not the phone's position (app.vela.ui.StartView), so it
    // does not follow the fix. Cleared by the locate button, a drive, or the fix it waited for.
    val startHold: Boolean = false,
    // That view's zoom, for the map's creation only: cleared once the map has settled on it.
    val startZoom: Double? = null,
    // The satellite imagery's capture year for the viewport (Esri metadata), shown in the attribution.
    val imageryYear: String? = null,
    // Deep satellite imagery for this area (issues #244, #1018): 0 = none known, 20..22 = Esri
    // serves native tiles to that level here, -17..-19 = Esri tops out at that level so Google's
    // imagery covers past it ([SatDeep]). Probed per area from Esri's own tilemap availability index.
    val satDeep: Int = 0,
    val recenterTick: Int = 0, // bumped per recenter tap so the map force-moves even if "centered"
    val myLocation: LatLng? = null,
    val myBearing: Float? = null,
    val mySpeed: Float? = null, // meters/second, from GPS (spike-filtered, held briefly on speedless fixes)
    val myFixRaw: LatLng? = null, // the last ACCEPTED fix before the parked-hold low-pass; the free-drive follow integrates from this while moving
    val mySpeedRaw: Float? = null, // THIS fix's own measured speed (doppler or derived) — null when the
                                   // fix carried none. The puck's Kalman measures ONLY from this: feeding
                                   // it the held mySpeed re-injected a stale braking speed at high gain
                                   // every fix, which is what kept the puck "moving" at a red light.
    // Posted limit read STREAMING from the hosted maxspeed PMTiles overlay (the map queries the invisible
    // overlay layer under the puck). The "Speed B" online source used when the offline graph can't answer
    // ([speedLimitKmh] null) - so a limit shows anywhere online without a downloaded region.
    val maxspeedOverlays: List<String> = emptyList(), // pmtiles://https:// source URIs covering the view
    val placesOverlays: List<String> = emptyList(),   // open-data places layer (Overture PMTiles), file:// or streamed
    val hiddenOpenPlaceIds: Set<String> = emptySet(), // open places whose Google listing is permanently closed (persisted)
    val ambientClosed: List<Place> = emptyList(), // permanently closed places in the last nearby answer; Both mode hides their open twins
    val placesPending: Boolean = false, // the open places source is on and its first lookup has not answered
    // The covering places archive was baked with the one-set bake (parks, temples, schools and
    // museums inside it, ranked with the shops): the basemap's own point layers then hide.
    val placesOneSet: Boolean = false,
    val speedLimitOverlayKmh: Double? = null,
    val speedLimitKmh: Double? = null, // posted limit of the current road (OSM maxspeed via the obf engine),
                                       // km/h; null = unknown/untagged/no offline graph → badge hidden.
                                       // Converted to the display unit at the badge.
    val upcomingSpeedLimitKmh: Double? = null, // next posted limit change ahead on the active route (km/h)
    val upcomingSpeedLimitDistM: Double? = null, // distance ahead to that change (meters)
    val navStarved: Boolean = false, // navigating but guidance hasn't received a usable (GPS, ≤50 m
                                     // accuracy) fix in a while — drives the "Searching for GPS" chip
                                     // when coarse fixes keep the ordinary stale timer from firing
    val compassHeading: Float? = null, // device facing (rotation-vector sensor) — browse cone when stopped
    val myLocationStale: Boolean = true, // gray the dot until/unless a live fix is recent
    val myAccuracyM: Float? = null, // the last live fix's reported accuracy radius (m); null = unknown/simulated
    val parkingSpot: LatLng? = null, // one-tap "parked here" pin — survives restarts (prefs)
    val parkedAtMillis: Long = 0L,   // when it was saved (for the sheet/history labels)
    val parkingHistory: List<app.vela.core.model.ParkedSpot> = emptyList(), // recent saves, newest first — accidental-overwrite insurance
    val lists: List<app.vela.core.model.PlaceList> = emptyList(), // user place-lists (issue #1), newest first
    val openListId: String? = null, // the list currently shown as results (its name is in the bar)
    val pendingHiddenLayers: Set<String> = emptySet(), // layers of the unsaved custom map switched off
    val pendingImport: app.vela.core.model.ImportedList? = null, // an imported Google list shown but NOT yet saved
    val offline: Boolean = false, // no usable internet — drives the subtle offline indicator
    // Active network is satellite / bandwidth-constrained (issue #235): Vela declares itself
    // satellite-optimized in the manifest, so it also has to behave like it - photos and the
    // fat ambient fan-out step aside while this is true.
    val lowData: Boolean = false,
    val query: String = "",
    val results: List<Place> = emptyList(),
    // The query whose results can page further ("More results" row at the end of the list);
    // null when the list came from somewhere else or is exhausted. Compared against [query].
    val resultsMoreQuery: String? = null,
    val resultsLoadingMore: Boolean = false,
    /** The row under the results is "Show other locations" (a name search that landed on one
     *  place), not "More results". */
    val resultsBranches: Boolean = false,
    /** A shape being drawn on the map (DrawBar): map taps add its points. */
    val drawing: DrawState? = null,
    /** "Show other locations" was tapped for this search: the map frames all of them. */
    val resultsBranchesLoaded: Boolean = false,
    /** The search the "Open now on by default" setting asked with Open now (#1027), as typed,
     *  while the list holds its answer: the results list opens with the chip on for it. */
    val openNowAuto: String? = null,
    val ambientPois: List<Place> = emptyList(), // Google places for the visible area, shown on the bare browse map
    // True while the CURRENT viewport sits inside the area the ambient Google fetch covered —
    // the basemap OSM POIs hide only then, so panning/zooming past the fetched area blends the
    // OSM icons back in instead of leaving the outskirts iconless (user 2026-07-10).
    val ambientCoversView: Boolean = false,
    val suggestions: List<Place> = emptyList(),
    /** Bare query rows from the provider's autocomplete ("Starbucks" + "See locations"): run as a search. */
    val querySuggestions: List<String> = emptyList(),
    /** Counts the times [query] was set from outside the keyboard (fill-in arrow, voice); the search field moves its cursor to the end on each. */
    val queryEdits: Int = 0,
    // Matches from the user's OWN recents + lists (issue #180), shown above the network suggestions
    // as they type, instant and offline.
    val localSuggestions: List<LocalSuggestion> = emptyList(),
    val selected: Place? = null,
    /** Id of the tapped placeholder whose Google lookup is still in flight: the sheet shows its
     *  loading skeleton while [selected] still has this id. */
    val tapResolvingFor: String? = null,
    /** (resolved listing id, tapped placeholder id): the sheet keeps the placeholder's identity
     *  when the tap resolves to a listing, so the open sheet updates in place. */
    val sheetAlias: Pair<String, String>? = null,
    /** Id of a tapped placeholder whose Google lookup finished without a match: the sheet says so
     *  under the name, with where the map's row came from. */
    val tapUnlinkedFor: String? = null,
    val placesHere: List<Place> = emptyList(), // other Google listings at the selected spot
    val reviews: List<Review> = emptyList(),
    val reviewsLoading: Boolean = false,
    /** Google answered the review feed with its limited view (a short list, no more pages). */
    val reviewsLimited: Boolean = false,
    /** Place id whose reviews wait for a "Show reviews" tap ([app.vela.ui.ReviewsOnTap]). */
    val reviewsAwaitingTapFor: String? = null,
    /** The user asked for live traffic on this trip ([app.vela.ui.RouteTrafficOnTap]). */
    val routeTrafficRequested: Boolean = false,
    /** Feature id whose gallery was already walked for categories from the Photos tab. */
    val photoWalkedFor: String? = null,
    /** Feature id whose photos wait for a "Show photos" tap ([app.vela.ui.PhotosOnTap]). */
    val photosAwaitingTapFor: String? = null,
    /** Next page of the native review feed, when Google said there is one: "More reviews". */
    val reviewsNextToken: String? = null,
    val reviewsMoreLoading: Boolean = false,
    val reviewsFound: Int = 0, // live count streamed by the scrape while reviewsLoading (progress, not final)
    val photosLoading: Boolean = false, // the lazy WebView gallery scrape is in flight (more photos coming)
    /** Feature id whose photo strip holds only the FIRST BATCH: the sheet offers "More photos". */
    val morePhotosFor: String? = null,
    /** Cursor for the next native gallery page ("More photos" = one request of 50; a limited session gets 10). */
    val photosNextToken: String? = null,
    val loadingDetails: Boolean = false, // the lazy WebView detail fetch (popular times etc.) is in flight
    val routes: List<Route> = emptyList(),
    val activeRoute: Route? = null,
    // No connection for TRAFFIC_STALE_MS during a drive: the arrival time keeps its figure but
    // goes white, the color of no live traffic ([NavSession.trafficStale]).
    val trafficStale: Boolean = false,
    // The last same-course re-check's figures for the trip ahead (NavSession.State.tripAhead).
    val tripAhead: app.vela.core.nav.TripTraffic.Ahead? = null,
    // ALPR/Flock cameras counted near each route option (index-aligned with `routes`), for the route
    // picker's opt-in "passes N cameras" badge. Empty when the alert is off or not yet computed.
    val flockOnRoute: List<Int> = emptyList(),
    // Crowdsourced Waze alerts counted along each route option for the route picker indicator.
    val wazeOnRoute: List<app.vela.core.data.WazeRouteAlertCounts> = emptyList(),
    // Drive nav, "tap places while driving": the place a tap offered as a stop, waiting for the
    // confirm. Never acts on the first tap - a stray touch must not change the drive.
    val navTapCandidate: Place? = null,
    // What that stop would cost, in whole minutes, once the check comes back (null while it is in
    // flight, and whenever the two figures are too close or too far apart to mean anything).
    val navTapDetourMin: Int? = null,
    // Bumped by every offer, including a second tap on the same place: the card's countdown keys
    // on it, and an unchanged candidate would otherwise leave the old clock running.
    val navTapOfferTick: Int = 0,
    val buildingOverlays: List<String> = emptyList(), // full pmtiles:// URIs (file:// downloaded / https:// streamed for the view)
    val addressOverlays: List<String> = emptyList(), // pmtiles:// URIs streamed for house-number labels (OpenAddresses)
                                                      // .pmtiles — rendered beneath OSM to fill gaps
    val trafficControls: List<app.vela.core.data.TrafficControl> = emptyList(), // OSM lights+stop signs drawn at high zoom
    val flockCameras: List<app.vela.core.data.AlprCamera> = emptyList(), // ALPR/Flock cameras (DeFlock/OSM), high zoom
    // The route bar's model (issue #228): what is on the road AHEAD - congestion bands plus the
    // static road furniture already fetched along the corridor. Recomputed on progress, not per
    // frame; empty whenever the bar has nothing honest to show.
    val routeBar: app.vela.core.nav.RouteBar.Model? = null,
    val routeBarEnabled: Boolean = false,
    /** Pref `route_bar_hide_empty`: the bar hides while its window has nothing to show. */
    val routeBarHideEmpty: Boolean = false,
    val speedCameras: List<app.vela.core.data.SpeedCamera> = emptyList(), // fixed radar cameras (OSM), opt-in layer
    val wazePolice: List<app.vela.core.data.WazePoliceAlert> = emptyList(), // live police reports (Waze), opt-in layer
    val transitStops: List<app.vela.core.data.transit.Transitous.MapStop> = emptyList(), // canonical GTFS stops (Transitous), high zoom
    // Rail track around the view with each line's own color (Transitous map/routes), while
    // "Highlight transit lines" is on; empty where the service has none or the view is too wide.
    val transitLines: List<app.vela.core.data.transit.Transitous.MapLine> = emptyList(),
    // Docked bike-share stations around the view (Transitous rentals), while "Bike share" is on.
    val bikeStations: List<app.vela.core.data.transit.Transitous.BikeStation> = emptyList(),
    val directionsOpen: Boolean = false,
    val directionsReversed: Boolean = false, // route from the place back to you
    val directionsOrigin: Place? = null,     // custom "From" (null = your live location)
    val pickingOrigin: Boolean = false,      // the next search pick sets the origin, not a destination
    val pickingDest: Boolean = false,        // the next search pick REPLACES the destination (issue #170)
    val directionsWaypoints: List<Place> = emptyList(), // intermediate stops, in order (multi-stop)
    val pickingStop: Boolean = false,        // the next search pick is added as a stop
    val editingStops: Boolean = false,       // the dedicated stops editor sheet is open
    // Set while browsing search-along-route results: the trip's DESTINATION, stashed so the trip
    // survives the browse. A result pick adds a STOP to the trip (Google-style) instead of opening
    // the place's own sheet, and closing the results returns to the directions panel.
    val alongRouteDest: Place? = null,
    val pickOnMap: MapPick? = null,          // "Choose on map" crosshair mode is active for this endpoint, as shown (swapped trips flip it)
    val areaPicking: Boolean = false,        // the offline area picker's frame is over the map (issue #609)
    val areaPick: MapViewModel.AreaPlan? = null, // its live estimate for the framed area
    val travelMode: TravelMode = TravelMode.DRIVE,
    // Depart/arrive time for directions: 0 = leave now, 1 = depart at, 2 = arrive by, 3 = last available;
    // [directionsTimeEpochSec] is the chosen wall-clock (null when "now"). Drives the transit re-fetch at
    // that time (Google's board is time-dependent).
    val directionsTimeMode: Int = 0,
    val directionsTimeEpochSec: Long? = null,
    // Preferred transit vehicle kinds (issue #431): 0 bus, 1 subway, 2 train, 3 tram. Empty = any.
    val transitPrefer: Set<Int> = emptySet(),
    val transitRoutePref: Int = 0, // 0 best, 2 fewer transfers, 3 less walking (Google's numbering)
    val transit: List<TransitItinerary> = emptyList(),
    val transitLoading: Boolean = false,
    // One time per travel mode for the chooser's mode chips ("25 min" under the car glyph), the
    // way Google's chips read. The current mode's entry is its own route set; the others are
    // prefetched in the background by [MapViewModel.prefetchModeEtas]. Missing = not known yet.
    val modeEtas: Map<TravelMode, String> = emptyMap(),
    val transitNav: TransitNavState? = null,
    // The transit itinerary whose drill-down row is EXPANDED in the chooser — the map draws its
    // legs (issue #233: colored ride lines through the stops, dotted walk links) while it's open.
    val transitPreview: TransitItinerary? = null,
    // A transit stop's live departure board (keyless, from the station's own place page).
    val stopDepartures: app.vela.core.model.StopDepartures? = null,
    val stopDeparturesLoading: Boolean = false,
    val stopDeparturesCachedAt: Long? = null,   // set when the board is the OFFLINE copy (epoch ms it was seen)
    // The id of the place the board belongs to. The sheet renders the board ONLY when this matches
    // the selected place: writers are guarded, but selection paths that don't clear the board (a
    // saved/recent place open) let the previous stop's departures render on an unrelated place
    // (device report 2026-07-16: a house showing another region's intercity rail board).
    val stopDeparturesFor: String? = null,
    // Route detail (tap a route on the board -> its stop timeline with times, tap-through to stops).
    // Reuses a ride leg from a transit itinerary (its board/intermediate/alight stops carry the times).
    val routeDetail: TransitStep? = null,
    val routeDetailTitle: String? = null,
    val routeDetailLoading: Boolean = false,
    // In-app Street View: the resolved pano (null until metadata lands), the stitched equirect
    // bitmap (null while tiles load), and a loading flag covering both fetches. The full-screen
    // sphere viewer shows while streetView != null || streetViewLoading.
    val streetView: app.vela.core.model.StreetViewPano? = null,
    val streetViewBitmap: android.graphics.Bitmap? = null,
    val streetViewLoading: Boolean = false,
    // The date currently DISPLAYED (may differ from the base pano's when time-traveling), and
    // whether that's a historical capture (hides the walk arrows - you look around history, you
    // don't walk it).
    val streetViewShownYear: Int? = null,
    val streetViewShownMonth: Int? = null,
    val streetViewHistorical: Boolean = false,
    val navigating: Boolean = false,
    /** The drive is held: route and figures frozen, puck free, nothing spoken or rerouted. */
    val navPaused: Boolean = false,
    val resumeNavLabel: String? = null, // a nav session was interrupted (process killed mid-drive) and can
                                        // be resumed — drives the "Resume navigation to <label>?" prompt
    val navCameraDetached: Boolean = false,
    /** The camera is on the whole-route overview (a second Overview press returns to the follow, issue #631). */
    val inNavOverview: Boolean = false,
    // Nav camera orientation toggle (user 2026-07-15): false = heading-up (default, Google's),
    // true = north-up while still following the puck. Flipped by the in-nav compass button.
    val navNorthUp: Boolean = false,
    val voiceMuted: Boolean = false,
    val voiceAlertsOnly: Boolean = false, // muted, with the speeding and camera alerts as a chime (issue 735)
    val diagnosticsEnabled: Boolean = false,
    val tripRecordingEnabled: Boolean = false, // record nav GPS traces for replay (more invasive)
    val locationTestOn: Boolean = false, // Diagnostics > Record a location test is recording
    val locationTestEndsAt: Long = 0L, // when it stops by itself (wall clock, ms)
    val tripAutoClear: Boolean = false, // delete saved drives after TripRetention.KEEP_DAYS
    val nameTripsOnSave: Boolean = false, // ask for a name each time a recorded drive is saved
    // A drive just finished and the user asked to be prompted for its name; the prompt shows on
    // the map so it is answered while the drive is fresh, not found later in Settings.
    val tripToName: app.vela.replay.TripMeta? = null,
    val replaySpeed: Float = 3f,               // a trip replay's speed, times real time
    val replayPaused: Boolean = false,
    val replayProgress: Float = 0f,            // 0..1 through the replayed drive
    val replayTotalS: Int = 0,                 // the drive's length in seconds
    val replaying: Boolean = false,            // a recorded trip OR a demo drive is playing (drives the puck)
    val demoDriving: Boolean = false,          // replaying is a Settings→demo synthetic drive (not a recorded trip) — nav chrome only, no "Stop replay" pill
    val arrived: Boolean = false,
    val nav: NavState = NavState(),
    // Foreign road name -> its basemap Latin name (issue #184), grown from map tiles as the drive
    // proceeds; the banner/steps show the real romanized name where we have one. Empty otherwise.
    val roadNameLatin: Map<String, String> = emptyMap(),
    val maneuverText: String = "",
    val fasterRoute: Route? = null,
    val fasterSavingSeconds: Double = 0.0,
    val fasterPoliceAvoided: Int = 0,
    val arrivedLabel: String = "",
    /** The way the finished drive actually went, when it left the planned route ("save the way you
     *  drove", issue #622); null when there is nothing to offer. */
    val drivenRouteOffer: List<LatLng>? = null,
    // Destination address line for the ARRIVE step (banner + step list); blank when the
    // address adds nothing over arrivedLabel or is simply unknown (offline/partial data).
    val navDestAddress: String = "",
    val arrivedDistanceMeters: Double = 0.0,
    val arrivedSeconds: Double = 0.0,
    val status: String? = null,
    val statusVoiceAction: Boolean = false, // status is a voice problem -> show the Get-a-voice pill
    val statusOpensTtsSettings: Boolean = false, // the pill opens the SYSTEM voice settings, not Vela's library
    val statusVoiceDownloadId: String? = null, // the pill downloads THIS voice (the language's recommended one)
    val statusAutoMs: Long? = null, // the card's X counts this down and dismisses it; null = stays until dismissed
    val installingEngine: String? = null, // pkg of the voice engine currently downloading
    val voiceDownloadPct: Float? = null, // 0f..1f while the neural-voice model downloads; null = idle
    val installedVoiceIds: Set<String> = emptySet(), // Piper voices present on disk (the voice browser)
    val selectedVoiceId: String? = null, // the active Piper voice id (null = none installed)
    val voiceDownloadingId: String? = null, // the ONE voice currently downloading (one-at-a-time), else null
    val voiceInstalling: Boolean = false,   // download done, unpacking the archive (the map card shows "Installing…")
    val asrDownloadPct: Float? = null,      // 0f..1f while an on-device voice-search engine downloads; null = idle
    val asrInstalling: Boolean = false,     // ASR download done, unpacking
    val asrDownloadingId: String? = null,   // which AsrEngine.id is downloading (Settings row shows progress on it), else null
    val asrInstalledIds: Set<String> = emptySet(), // which voice-search engines are on disk (Whisper/SenseVoice/Moonshine)
    val asrActiveId: String = app.vela.voice.AsrEngine.DEFAULT.id, // the engine the mic will use
    val voiceSpeaker: Int = 0, // chosen speaker # for the multi-speaker Vela voice (playground stepper)
    val voiceSpeed: Float = 1.0f, // spoken-directions speed multiplier (1.0 = normal, >1 = faster)
    val showPsdsTip: Boolean = false,
    /** The no-fix tip should point at network location: the phone has none switched on. */
    val tipNetworkLocation: Boolean = false,
    val showSearchThisArea: Boolean = false,
    val showSteps: Boolean = false,
    val previewStepIndex: Int? = null,
    val styleUri: String = MapStyle.DEFAULT.uri,
    // Route preference toggles (drive): honored on-device where the region graph carries the
    // avoid profiles; online falls back to a normal route (the public OSRM can't exclude).
    val avoidTolls: Boolean = false,
    // avoidTolls is on for this trip only ("Avoid tolls this trip", issue #909), not saved.
    val avoidTollsTrip: Boolean = false,
    val avoidHighways: Boolean = false,
    val avoidFerries: Boolean = false,
    val styleName: String = MapStyle.DEFAULT.label,
    val selectedEngine: VoiceEngine? = null,
    val searching: Boolean = false,
    val resultsCollapsed: Boolean = false,
    val recents: List<RecentQuery> = emptyList(),
    val recentPlaces: List<RecentPlace> = emptyList(),
    val saved: List<SavedPlace> = emptyList(),
    /** The user's saved routes (issue #622), newest first. */
    val savedRoutes: List<app.vela.core.model.SavedRoute> = emptyList(),
    /** The saved route the chooser was opened from (to edit it: "Save changes"), null otherwise. */
    val openSavedRouteId: String? = null,
    val home: SavedPlace? = null,
    val work: SavedPlace? = null,
    val assigningShortcut: ShortcutKind? = null, // picking a place to pin as Home/Work
    val notices: List<Notice> = emptyList(), // pushed via the signed calibration channel
    val updateInfo: app.vela.update.SelfUpdater.UpdateInfo? = null, // newer release found (card on the bare map)
    /** A downloaded update held back because installing it would cost this phone its Android Auto
     *  listing (issue #179). The user chooses: save the file for AAEnabler, or install anyway. */
    val updateApkPending: java.io.File? = null,
    val updateDownloadPct: Int? = null, // non-null while the update APK downloads
    // Offline routing (downloadable per-region CH graphs — Settings → Offline routing)
    val routingRegions: List<app.vela.offline.RoutingRegion> = emptyList(),
    val routingInstalledIds: Set<String> = emptySet(), // region ids whose graphs are on disk
    val routingOffer: app.vela.offline.RoutingRegion? = null, // one-time "download routing for your area" prompt
    val regionExtrasMb: Map<String, Int> = emptyMap(), // places + offline map MB a region download adds, by routing region id
    val routingDownloadingId: String? = null,          // region id currently downloading, else null
    val routingDownloadPct: Int = 0,
    val regionDownloadName: String? = null,            // display name for the heads-up download card
    // "Download all of <country>": the pieces still waiting behind the one downloading, and the
    // total the batch started with, so the group row can say "3 of 16".
    // The installed offline basemap archive covering the view (pmtiles://file://...), or null: the
    // map swaps its tile source to it, so a downloaded region draws with no signal.
    val basemapArchive: String? = null,
    // Installed region data with a newer bake published: region id -> which pieces ("routing",
    // "places", "map"). The place pack's own rev check stays as it was (poiPackRegions).
    val regionUpdates: Map<String, List<String>> = emptyMap(),
    // A Takeout list import in flight: rows done and rows in all, for its row in Saved places
    // settings with the Cancel. Null when none runs.
    val takeoutProgress: Pair<Int, Int>? = null,
    // MB the row's Update downloads for those pieces: a patch's size where one fits the installed
    // revision, else the whole file. The place pack is added by regionUpdateMb.
    val regionUpdateMb: Map<String, Double> = emptyMap(),
    val regionQueueLeft: Int = 0,
    val regionQueueTotal: Int = 0,
    val areaDownloadPct: Int? = null,                  // non-null while a map-area tile download runs
    // Offline PLACE pack (whole-region POI/address db, pulled after the region's routing graph)
    val poiPackDownloadingId: String? = null,
    val poiPackDownloadPct: Int = 0,
    /** What a region download's card is doing: 0 downloading (percent), 1 an update is being
     *  checked and written into the installed file (no percent), 2 the whole file again after an
     *  update that could not be applied (percent). Place pack, places file and map alike. */
    val updateStage: Int = 0,
    // The last legs of a region download (2026-09-23): 1 = the places file, 2 = the map itself,
    // with its percent. Non-null keeps the region card up; the card used to vanish after the place
    // pack while the map (the biggest piece) kept downloading unseen.
    val regionFileStep: Int? = null,
    /** The region whose Update is running, whatever it contains (its row shows a spinner, Cancel
     *  and progress). Before this only a routing file or place pack download marked the row, so a
     *  places-only or map-only update left the Update button sitting there (user's head unit,
     *  2026-09-25). */
    val regionUpdatingId: String? = null,
    val storageMovePct: Int? = null, // offline data moving between internal storage and the SD card

    val regionFilePct: Int = 0,
    val poiPackInstalledIds: Set<String> = emptySet(),
    val cellsInstalled: List<app.vela.offline.CellStore.Installed> = emptyList(), // grid cells on the phone (SPEC 7.6)
    val cellUpdates: Map<String, List<app.vela.offline.CellStore.Cell>> = emptyMap(), // region id -> installed cells with a newer bake
    val poiPackRegions: List<app.vela.offline.RoutingRegion> = emptyList(), // the pack catalog (revs/deltas)
    val poiPackInstalledRevs: Map<String, Int> = emptyMap(),                // installed pack revision per region
) {
    /** The drive bar's traffic grade, of the trip still ahead ([app.vela.core.nav.TripTraffic],
     *  the car's too): none (a white arrival time) when the traffic is stale. */
    val etaTraffic: app.vela.core.model.TrafficGrade? get() = tripTraffic().grade

    /** [etaTraffic] with the figures it was graded from and their source, for the trip notes. */
    fun tripTraffic(nowMs: Long = android.os.SystemClock.elapsedRealtime()): app.vela.core.nav.TripTraffic.Graded =
        app.vela.core.nav.TripTraffic.grade(activeRoute, tripAhead, nav.traveledM, nav.remainingDistance, nowMs, trafficStale)

    /** The lists whose pins and shapes draw on the map: those switched on, and the open one
     *  ([app.vela.core.model.ListsOnMap.shown]). [lists] itself while every list is on. */
    val listsOnMap: List<app.vela.core.model.PlaceList> get() = app.vela.core.model.ListsOnMap.shown(lists, openListId)
}

/**
 * State holder for the map experience. Nav itself lives in the shared
 * [NavSession] (driven by the foreground service so it survives backgrounding);
 * this VM just starts/stops it and mirrors its state for the UI.
 */
/** The star on the open place: saved under its id, or under the map label's id it had when the
 *  star went on before the tap resolved ([MapUiState.sheetAlias]). The sheet takes Google's id
 *  when the tap resolves, and a check by its id alone un-filled the star. */
internal fun MapUiState.savedForSheet(): SavedPlace? {
    val id = selected?.id ?: return null
    val alias = sheetAlias?.takeIf { it.first == id }?.second
    return saved.firstOrNull { it.id == id } ?: alias?.let { a -> saved.firstOrNull { it.id == a } }
}

@HiltViewModel
class MapViewModel @Inject constructor(
    @ApplicationContext private val appContext: Context,
    private val dataSource: MapDataSource,
    private val locationProvider: LocationProvider,
    private val headingProvider: app.vela.core.location.HeadingProvider,
    private val voice: VoiceGuide,
    private val voiceInstaller: VoiceInstaller,
    private val kokoroInstaller: KokoroInstaller,
    private val piperSynth: PiperSynth,
    private val navSession: NavSession,
    private val recentStore: RecentSearchStore,
    private val recentPlaceStore: RecentPlaceStore,
    private val savedStore: SavedPlaceStore,
    private val parkingStore: app.vela.core.data.ParkingStore,
    private val listStore: app.vela.core.data.PlaceListStore,
    private val savedRouteStore: app.vela.core.data.SavedRouteStore,
    private val shortcutStore: PlaceShortcutStore,
    private val calibration: CalibrationStore,
    private val offlinePoiStore: OfflinePoiStore,
    private val addressStore: app.vela.core.data.OfflineAddressStore,
    private val webPhotos: WebPhotoFetcher,
    private val webReviews: WebReviewsFetcher,
    private val webDirections: WebDirectionsFetcher,
    private val webStopDepartures: app.vela.web.WebStopDeparturesFetcher,
    private val diag: app.vela.core.diag.DiagLog,
    private val diagExporter: app.vela.diag.DiagExporter,
    private val webPopularTimes: app.vela.web.WebPopularTimesFetcher,
    private val cidResolver: app.vela.web.WebCidResolver,
    private val tripStore: app.vela.replay.TripStore,
    private val regionCatalog: app.vela.offline.RegionCatalog,
    private val poiPackStore: app.vela.offline.PoiPackStore,
    private val obfStore: app.vela.offline.ObfStore,
    private val overlayStore: app.vela.offline.OverlayTileStore,
    private val maxspeedStore: app.vela.offline.MaxspeedOverlayStore,
    private val placesStore: app.vela.offline.PlacesTileStore,
    private val basemapStore: app.vela.offline.BasemapTileStore,
    private val cellStore: app.vela.offline.CellStore,
    private val routeEngine: app.vela.core.data.RouteEngine,
    private val http: okhttp3.OkHttpClient,
    private val selfUpdater: app.vela.update.SelfUpdater,
    private val asrRecognizer: app.vela.voice.AsrRecognizer,
) : ViewModel() {

    private val _state = MutableStateFlow(MapUiState())
    private val cameraRoutePlan = CameraRoutePlan()
    val state: StateFlow<MapUiState> = _state.asStateFlow()

    private val _regionDates = MutableStateFlow<Map<String, Int>>(emptyMap())

    /** Each installed region's "updated" date (yyyymmdd, [app.vela.offline.RegionBakeDate]): the
     *  newest bake among its routing file, place pack, places and basemap archives. Read from disk
     *  off the main thread by refreshRegionDates, never in a composable. Kept outside [MapUiState],
     *  whose constructor is near the JVM's parameter limit. */
    val regionDates: StateFlow<Map<String, Int>> = _regionDates.asStateFlow()

    private var destination: LatLng? = null
    /** How good the fix the last directions started from was, in meters, for the drive's start
     *  ([app.vela.core.nav.PoorStart]): infinite for a gray dot, null for a chosen start or a
     *  simulated position. Set by [route]. */
    @Volatile private var routeOriginAccM: Double? = null

    /** The last real fix's own accuracy, in meters, before the position filter: the dot's
     *  filtered accuracy is capped at 200 m and narrows as the same coarse network fix repeats,
     *  so a start with only network fixes (a parking garage) read as a good fix. Null for a fix
     *  with none. */
    @Volatile private var lastFixRawAccM: Double? = null

    /** How good the fix a route from the live location starts from is: the worse of the dot's
     *  filtered accuracy and the last fix's own ([lastFixRawAccM]). */
    private fun originFixAccuracyM(s: MapUiState): Double? =
        listOfNotNull(s.myAccuracyM?.toDouble(), lastFixRawAccM).maxOrNull()
    private var mapCenter: LatLng? = null
    private var locationJob: Job? = null
    /** The phone feed was stopped (or not started) because nothing reads it: no map on screen, no
     *  drive, no transit guidance, no location test. Restarted when one of them comes back. */
    private var liveFixesParked = false

    /** The dot's FreeFused while no drive is on: GPS, Wi-Fi and cell fixes and the steps between
     *  them ([app.vela.core.location.DotFix]). Main thread only: the location collector and the
     *  step collector both run on it. */
    private val dotFix = app.vela.core.location.DotFix()
    private var staleTimerJob: Job? = null
    @Volatile private var lastVoiceLangHinted: String? = null // last language we told the user they lack a
                                                              // voice for — so the hint shows once, not per prompt
    @Volatile private var lastLimitLoc: LatLng? = null // last fix the road speed-limit was computed at —
                                                       // the snap is only re-run after moving ~a road-segment
    @Volatile private var lastLimitHitLoc: LatLng? = null // last fix that RESOLVED a limit — drives the
                                                          // "forget a stale limit after driving far off it" clear
    @Volatile private var lastOverlayLimitHitLoc: LatLng? = null
    private var limitJob: Job? = null // single-flight the off-thread maxspeed snap
    private val noticePrefs = appContext.getSharedPreferences("vela_notices", Context.MODE_PRIVATE)
    // Notices shown by the adb `notice` command (DevCommands), to see one before it is pushed. Never
    // persisted; dismissing one does not record its id. Above init: refreshNotices runs there.
    private var previewNotices: List<Notice> = emptyList()
    // When the settings file was last asked for its notices (the launch fetch counts). Above init:
    // the recheck loop there reads it on its first pass.
    private var noticesCheckedAt = android.os.SystemClock.elapsedRealtime()

    // The nav side (start/stop/demo/replay, the nav-state observer, dead reckoning, the corridor
    // fetches, the route bar, resume) lives in NavController; the view model keeps the shared
    // state and forwards. Declared ABOVE the init block: the controller's observer runs its first
    // pass inline inside init (issue #474 rule).
    private val navHost = object : NavController.Host {
        override var destination: LatLng?
            get() = this@MapViewModel.destination
            set(v) { this@MapViewModel.destination = v }
        override val routeOriginAccuracyM: Double? get() = this@MapViewModel.routeOriginAccM
        override fun liveOriginAccuracyM(s: MapUiState): Double? = this@MapViewModel.originFixAccuracyM(s)
        override var controlsBox: DoubleArray?
            get() = this@MapViewModel.controlsBox
            set(v) { this@MapViewModel.controlsBox = v }
        override fun cancelViewportControls() { this@MapViewModel.controlsJob?.cancel() }
        override fun cancelChooserPrefetch() {
            this@MapViewModel.modeEtaJob?.cancel()
            this@MapViewModel.cancelRouteAlternatives()
        }
        override var autoStartOnRoute: Boolean
            get() = this@MapViewModel.autoStartOnRoute
            set(v) { this@MapViewModel.autoStartOnRoute = v }
        override fun startLocation() = this@MapViewModel.startLocation()
        override fun pauseLiveLocation() {
            locationJob?.cancel(); locationJob = null
            staleTimerJob?.cancel(); staleTimerJob = null
        }
        override fun restartStaleTimer() = this@MapViewModel.restartStaleTimer()
        override fun flashStatus(msg: String, millis: Long) = this@MapViewModel.flashStatus(msg, millis)
        override fun showStatus(msg: String, voiceAction: Boolean) = this@MapViewModel.showStatus(msg, voiceAction)
        override fun pruneOldTrips() = this@MapViewModel.pruneOldTrips()
        override fun endLocationTest() { if (_state.value.locationTestOn) this@MapViewModel.endLocationTest(forDrive = true) }
        override fun updateSpeedLimit(here: LatLng) = this@MapViewModel.updateSpeedLimit(here)
        override fun passAlert(here: LatLng, speedMps: Double?) =
            this@MapViewModel.passAlert(here, speedMps, android.os.SystemClock.elapsedRealtime())
        override fun clearSpeedLimit() = this@MapViewModel.clearSpeedLimit()
        override fun clearSelection() = this@MapViewModel.clearSelection()
        override fun neuralSynthFor(engineId: String?): PiperSynth? = this@MapViewModel.neuralSynthFor(engineId)
        override suspend fun nameIfNeeded(route: Route): Route = this@MapViewModel.nameIfNeeded(route)
        override suspend fun roadFeaturesCoverRoute(poly: List<LatLng>): RoadCover = this@MapViewModel.roadFeaturesCoverRoute(poly)
        override fun sanePosition(here: LatLng, prev: LatLng?, lastSpeed: Float?, dt: Double, outlierStreak: IntArray): LatLng =
            this@MapViewModel.sanePosition(here, prev, lastSpeed, dt, outlierStreak)
        override fun gateMeasuredSpeed(raw: Float, dt: Double): Float? = this@MapViewModel.gateMeasuredSpeed(raw, dt)
        override fun onNavRoadLatin(map: Map<String, String>) = this@MapViewModel.onNavRoadLatin(map)
        override fun onRouteRoadLatin(map: Map<String, String>) = this@MapViewModel.onRouteRoadLatin(map)
        override fun clearRouteLatin() = this@MapViewModel.clearRouteLatin()
        override suspend fun roadLimitLookup(near: LatLng): (LatLng) -> Double? = this@MapViewModel.roadLimitLookup(near)
    }
    private val nav = NavController(appContext, viewModelScope, _state, navSession, locationProvider, dataSource, tripStore, voice, diag, http, navHost)
    // UK gas stations get their price from the Fuel Finder file (SPEC 5.8). Above init like nav.
    private val ukFuel = UkFuelPrices(appContext, viewModelScope, _state, http)
    // Bike-share stations while their layer is on (SPEC 8). Above init like ukFuel.
    private val bikeShare = BikeShareStations(appContext, viewModelScope, _state, http)
    // Bike-share trips beside the bike routes while the Bike tab's chip is on (SPEC 8).
    private val bikeShareTrips = BikeShareTripSearch(http)
    private var bikeShareJob: Job? = null
    /** The last directions' ends and whether it had stops, for [researchBikeShare]. */
    private var bikeShareEnds: Triple<LatLng, LatLng, Boolean>? = null

    // The voice mode written from outside this model (the car's on/off switch, CarVoice):
    // followed here so the phone's state and the drive button agree with it. A strong reference,
    // held above init: the prefs keep listeners weakly.
    private val voicePrefListener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { p, key ->
        if (key == "spoken_directions" || key == "spoken_alerts_only") {
            val muted = !p.getBoolean("spoken_directions", true)
            val alerts = muted && p.getBoolean("spoken_alerts_only", false)
            if (muted != _state.value.voiceMuted || alerts != _state.value.voiceAlertsOnly) setVoiceMode(muted, alerts)
        }
    }

    /** The Latin names the routes shown and driven brought (`Route.roadNamesLatin`: an obf route's
     *  `name:en`, Google's names for streets the map has in another script). They win over the
     *  tiles' aliases in [MapUiState.roadNameLatin], and go at the drive's end. Above init: its
     *  collector below adds to it. */
    private var routeLatin: Map<String, String> = emptyMap()

    init {
        // The route on screen brings its Latin names, in the preview as on the drive, so the step
        // list, the card and the prepared opener show and say them from the start.
        viewModelScope.launch {
            _state.map { it.activeRoute?.roadNamesLatin.orEmpty() }
                .distinctUntilChanged { a, b -> a === b }
                .collect { onRouteRoadLatin(it) }
        }
        // The drive's opening line is synthesized while its route preview is up (settled for
        // 1.5 s), so Start plays it instead of synthesizing during the fly-in: two voice threads
        // on the 4a's fast cores held the map to 5-7 fps in seconds 3-4 of every drive start.
        // A finished drive's route behind the arrival card is no preview: nothing will start it.
        viewModelScope.launch {
            _state.map { s -> if (!s.navigating && !s.arrived && s.directionsOpen && s.travelMode != TravelMode.TRANSIT) s.activeRoute else null }
                .distinctUntilChanged { a, b -> a === b }
                .collectLatest { r ->
                    if (r != null) { kotlinx.coroutines.delay(1500); runCatching { navSession.prepareStart(r, app.vela.ui.Units.imperial.value) } }
                }
        }
        loadAmbientCacheFromDisk() // ambient LRU survives restarts (paint-then-refine)
        warmWebViewsWhenQuiet() // boot the WebView ENGINE at a quiet moment (no Google page), not at the first place tap
        loadOpenPlaceLinks() // Overture -> Google links remembered from earlier sessions
        // Privacy toggle (Settings -> Navigation, live re-checks): periodic in-drive traffic re-checks send
        // the CURRENT position to Google; the opt-out lives on the session so :core enforces it.
        // (Raw prefs read: the settingsPrefs property is declared below this init block.)
        navSession.liveRechecks = appContext
            .getSharedPreferences("vela_settings", Context.MODE_PRIVATE)
            .getBoolean("nav_live_rechecks", true)
        // Trip flight recorder (all no-ops unless a trip is recording): every line the voice
        // actually speaks, a 30 s UI frame-pacing sample, and battery every ~2 min - so a shared
        // trip answers "what did it say", "was it actually dropping frames" and "what did the
        // drive cost" by itself.
        voice.onSpoken = { tripStore.note("S", it) }
        voice.onMuted = { tripStore.note("S", "(muted) $it") }
        navSession.onNote = { // nav decisions (rechecks, reroutes, swaps); a replay's to logcat
            tripStore.note("K", it); app.vela.diag.NavTrace.event(it)
            if (_state.value.replaying) android.util.Log.i("VelaTrip", it)
        }
        navSession.onLeftPlannedWay = { name -> flashStatus(appContext.getString(R.string.nav_left_your_route, name), 8_000L) }
        navSession.onStandInReplaced = { flashStatus(appContext.getString(R.string.nav_route_updated_traffic), 6_000L) }
        // A stop reached mid-drive (issue #955): the card the voice's "You've reached" line goes
        // with, shown with the voice muted too. Called on the location thread, so posted to main.
        navSession.onStopReached = { label ->
            val msg = if (label.isBlank()) appContext.getString(R.string.nav_reached_your_stop)
            else appContext.getString(R.string.nav_reached_stop, label)
            viewModelScope.launch { flashStatus(msg, 8_000L) }
        }
        // The GraphHopper graphs retired 2026-09-15: reclaim any old install and say so once.
        viewModelScope.launch(Dispatchers.IO) {
            val gone = app.vela.offline.LegacyGraphs.purge(appContext.filesDir)
            if (gone.isNotEmpty()) withContext(Dispatchers.Main) { showStatus(appContext.getString(R.string.mapvm_graphs_retired)) }
        }
        // EVERYTHING ELSE A DRIVE'S RECORDING NEEDS (2026-10-04): notes from outside the nav
        // code reach the trip through TripNote (the voice's timing, the network, heat, memory, the
        // app leaving the screen, GPS going quiet), only while a real drive is on.
        // The routers' answers and the turn cards' lines (TripLines, CardLog): the same rule, a
        // real drive's file only.
        app.vela.core.diag.TripLines.sink = { tag, line ->
            val s = _state.value
            if (s.navigating) {
                // A replay's (a re-drive's) answers reach logcat only: the summary always, the
                // routes when asked for (adb shell setprop log.tag.VelaRC DEBUG).
                if (tag == "K") android.util.Log.i("VelaTrip", line)
                else if (tag == "RC" && android.util.Log.isLoggable("VelaRC", android.util.Log.DEBUG)) android.util.Log.d("VelaRC", line)
                if (!s.replaying || s.demoDriving) tripStore.note(tag, line)
            }
        }
        app.vela.diag.TripNote.sink = { n ->
            val s = _state.value
            // Logged for every drive, a replay included (a replay is how a drive gets looked at
            // again, and its own frame rate and fetches matter); written to the trip file only
            // for a real one, or replaying a trip would append to it.
            if (s.navigating) {
                android.util.Log.i("VelaTrip", n)
                if (!s.replaying || s.demoDriving) { tripStore.note("K", n); app.vela.diag.NavTrace.event(n) }
            }
        }
        // What the map was doing: a line for each bad second, a summary every ten, and each time
        // the camera leaves or rejoins the car (MapPerf). Asleep until a drive starts.
        viewModelScope.launch {
            while (true) {
                if (!_state.value.navigating) {
                    if (stillHeld) { app.vela.core.location.Stillness.release(); stillHeld = false } // the drive ended
                    app.vela.ui.map.MapPerf.reset(); _state.first { it.navigating }
                    // The drive's first note: what it ran on. No account, no place.
                    app.vela.diag.TripNote.add(
                        "build: Vela ${app.vela.BuildConfig.VERSION_NAME} (${app.vela.BuildConfig.VERSION_CODE}), Android ${android.os.Build.VERSION.RELEASE}, " +
                            "${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL}, voice ${_state.value.selectedEngine?.packageName ?: "system"}, " +
                            "places ${app.vela.ui.MapPoiPrefs.effectiveSource}, icon ${app.vela.ui.PuckStyle.key()}",
                    )
                    app.vela.diag.TripNote.add("settings: " + app.vela.diag.SettingsDump.line(appContext))
                    app.vela.diag.TripNote.add(
                        app.vela.core.replay.TripLog.routingNote(
                            app.vela.ui.Units.imperial.value, app.vela.core.data.RoutingPrefs.avoidTollsNow,
                            app.vela.core.data.RoutingPrefs.avoidHighwaysNow, app.vela.core.data.RoutingPrefs.avoidFerriesNow,
                            app.vela.core.data.RoutingPrefs.googleTraffic, navSession.liveRechecks, _state.value.travelMode.name,
                        ),
                    )
                    app.vela.diag.TripNote.add("location: " + app.vela.diag.SettingsDump.location(appContext))
                    app.vela.diag.TripNote.add("guidance: " + if (app.vela.core.location.GuidanceFix.rawWhen()) "raw fix (FreeFused off)" else "FreeFused")
                    // What the driver could see as the drive began; the notes below say each change.
                    app.vela.diag.TripNote.add(if (app.vela.ui.AppVisibility.screenOn.value) "screen: on" else "screen: off")
                    app.vela.diag.TripNote.add(
                        app.vela.ui.AppVisibility.view(app.vela.ui.AppVisibility.settingsOver.value, app.vela.ui.LockScreenNav.glance.value, app.vela.ui.PipMode.active.value),
                    )
                    if (app.vela.car.CarBridge.live) app.vela.diag.TripNote.add("car: screen up")
                    app.vela.core.location.Stillness.hold(appContext); stillHeld = true // the at-rest sensor, for the drive
                    app.vela.diag.NetCount.drain(); netTick = 0; lastDataNote = null
                }
                kotlinx.coroutines.delay(1_000)
                if (!_state.value.navigating) continue
                app.vela.ui.map.MapPerf.sample(android.os.SystemClock.elapsedRealtime()).forEach { app.vela.diag.TripNote.add(it) }
                // What the drive is running on, said again whenever it changes: two phones on the
                // same road differ by what is downloaded, and nobody thinks to ask.
                driveDataNote().let { if (it != lastDataNote) { lastDataNote = it; app.vela.diag.TripNote.add(it) } }
                // And what the map fetched in the last ten seconds, when it fetched anything.
                if (++netTick >= 10) { netTick = 0; app.vela.diag.NetCount.drain()?.let { app.vela.diag.TripNote.add("net 10 s: $it") } }
                // What the driver was being told about the trip, every half minute.
                if (++etaTick >= 30) {
                    etaTick = 0
                    val s = _state.value
                    app.vela.diag.TripNote.add(
                        "eta: ${(s.nav.remainingDuration / 60).toInt()} min and ${(s.nav.remainingDistance / 1000).toInt()} km left, step ${s.nav.stepIndex}" +
                            s.tripTraffic().let { g ->
                                // The figures the time left is graded from, and their source (TripTraffic).
                                g.ratio?.let { ratio ->
                                    ", traffic x%.2f, %d s added, %s, from the %s".format(
                                        java.util.Locale.US, ratio, (g.delaySeconds ?: 0.0).toInt(), g.grade?.name?.lowercase() ?: "stale", g.source,
                                    )
                                } ?: ", no traffic figure"
                            } +
                            ", ${s.activeRoute?.stretchesAhead(s.nav.traveledM) ?: 0} congestion stretches, source ${s.activeRoute?.source?.name}",
                    )
                }
            }
        }
        // Real-time Waze polling loop: keeps live alerts fresh every 45 s while visible or navigating,
        // and prunes expired alerts on every tick even when the camera stays stationary.
        viewModelScope.launch {
            while (true) {
                kotlinx.coroutines.delay(45_000L)
                if (!app.vela.ui.AppVisibility.foreground.value && !_state.value.navigating) continue
                val allowed = app.vela.ui.WazeAlertsPrefs.enabledCategories()
                if (app.vela.ui.GoogleFree.on.value || allowed.isEmpty()) {
                    if (_state.value.wazePolice.isNotEmpty()) _state.update { it.copy(wazePolice = emptyList()) }
                    continue
                }
                val nowMs = System.currentTimeMillis()
                _state.update { st ->
                    val pruned = st.wazePolice.filter { !it.isExpired(nowMs) && it.category() in allowed }
                    if (pruned.size == st.wazePolice.size) st else st.copy(wazePolice = pruned)
                }
                lastFlockViewport?.let { refreshWazePolice(it[0], it[1], it[2], it[3], it[4], force = true) }
            }
        }
        viewModelScope.launch { app.vela.ui.AppVisibility.foreground.collect { app.vela.diag.TripNote.add(if (it) "app: on screen" else "app: off screen") } }
        // The phone feed runs only while something reads it (SPEC 4.6, Fixes). Left running
        // off screen it kept a 1 s GPS request registered for as long as the activity lived.
        viewModelScope.launch {
            kotlinx.coroutines.flow.combine(
                app.vela.ui.AppVisibility.foreground,
                navSession.state.map { it.navigating }.distinctUntilChanged(),
                _state.map { it.transitNav != null || it.locationTestOn }.distinctUntilChanged(),
            ) { fg, driving, other -> fg || driving || other }.distinctUntilChanged().collect { wanted ->
                if (!wanted && locationJob != null) {
                    locationJob?.cancel(); locationJob = null
                    liveFixesParked = true
                } else if (wanted && liveFixesParked) {
                    liveFixesParked = false
                    startLocation(resume = true)
                }
            }
        }
        // The screen going off and on, and what covers the map (Settings, the turn wake's glance
        // screen, picture in picture): what the driver could see, for the recorded drive.
        viewModelScope.launch { app.vela.ui.AppVisibility.screenOn.drop(1).collect { app.vela.diag.TripNote.add(if (it) "screen: on" else "screen: off") } }
        viewModelScope.launch {
            kotlinx.coroutines.flow.combine(
                app.vela.ui.AppVisibility.settingsOver,
                androidx.compose.runtime.snapshotFlow { app.vela.ui.LockScreenNav.glance.value },
                androidx.compose.runtime.snapshotFlow { app.vela.ui.PipMode.active.value },
            ) { settings, glance, pip -> app.vela.ui.AppVisibility.view(settings, glance, pip) }
                .distinctUntilChanged().drop(1).collect { app.vela.diag.TripNote.add(it) }
        }
        startAutoParking()
        // "Place icons" picked in the Layers menu applies at once, not at the next pan: the
        // other place switches reach onPoiPrefsChanged from the screen, this one had no caller.
        // "Use Vela without Google" changes what the map draws from too (MapPoiPrefs.effectiveSource).
        viewModelScope.launch {
            androidx.compose.runtime.snapshotFlow { app.vela.ui.MapPoiPrefs.placesSource.value to app.vela.ui.GoogleFree.on.value }
                .drop(1).collect { onPoiPrefsChanged() }
        }
        viewModelScope.launch {
            _state.map { it.navStarved }.distinctUntilChanged().collect { app.vela.diag.TripNote.add(if (it) "gps: no usable fix" else "gps: fixes back") }
        }
        if (android.os.Build.VERSION.SDK_INT >= 29) runCatching {
            (appContext.getSystemService(Context.POWER_SERVICE) as android.os.PowerManager).addThermalStatusListener { st ->
                app.vela.diag.TripNote.add("heat: " + listOf("normal", "light", "moderate", "severe", "critical", "emergency", "shutdown").getOrElse(st) { "$st" })
                app.vela.ui.map.HeatCap.hot.value = st >= android.os.PowerManager.THERMAL_STATUS_SEVERE
            }
        }
        viewModelScope.launch {
            var beat = 0
            while (true) {
                // Idle until a drive starts (it woke every 30 s forever, audit 2026-09-29).
                if (!_state.value.navigating) { app.vela.ui.map.FrameJank.sampleAndReset(); _state.first { it.navigating } }
                kotlinx.coroutines.delay(30_000)
                if (!_state.value.navigating) { app.vela.ui.map.FrameJank.sampleAndReset(); continue }
                tripStore.note("J", app.vela.ui.map.FrameJank.sampleAndReset())
                if (beat++ % 4 == 0) {
                    val bm = appContext.getSystemService(Context.BATTERY_SERVICE) as? android.os.BatteryManager
                    val pct = bm?.getIntProperty(android.os.BatteryManager.BATTERY_PROPERTY_CAPACITY) ?: -1
                    if (pct in 0..100) tripStore.note("B", "$pct")
                }
            }
        }
        // Region bias for the scrape (gl=): the cell network's country is the honest "where is
        // the phone" signal (roaming-aware, no GPS wait, no permission), falling back to the
        // device locale's region. Refreshed each launch. Fixes the US-shaped results a non-US user got
        // regardless of language (the gl half of issue #71); a US phone is byte-identical. The device
        // locale is Resources.getSystem()'s: Locale.getDefault() is the in-app language by now.
        (dataSource as? app.vela.core.data.google.GoogleMapsDataSource)?.glRegion = runCatching {
            val tm = appContext.getSystemService(Context.TELEPHONY_SERVICE) as? android.telephony.TelephonyManager
            tm?.networkCountryIso?.takeIf { it.isNotBlank() } ?: tm?.simCountryIso?.takeIf { it.isNotBlank() }
        }.getOrNull() ?: android.content.res.Resources.getSystem().configuration.locales.get(0)?.country?.takeIf { it.isNotBlank() }
        // A point's address (SPEC 3.1, Reverse geocoding): earlier answers in the cache folder, the
        // downloaded address packs before Nominatim, and no service asked while offline.
        (dataSource as? app.vela.core.data.google.GoogleMapsDataSource)?.let { ds ->
            if (ds.pinCache == null) {
                ds.pinCache = app.vela.core.data.PinAddressCache(java.io.File(appContext.cacheDir, app.vela.core.data.PinAddressCache.FILE_NAME))
            }
            ds.addressPacks = addressStore::reverseHit
            ds.online = { !offlineNow() }
        }
        // A simulated location (Settings → demo) wins the seed so the app opens "there".
        val seed = app.vela.ui.SimLocation.point.value ?: locationProvider.lastKnown()
        _state.update { it.copy(center = seed, myLocation = it.myLocation ?: seed) }
        // Decide the offline basemap BEFORE the first style load: a process that starts with no
        // signal and loads the remote style first leaves the engine's glyph and sprite managers
        // with requests that never answer, and a local style loaded afterwards never completes a
        // labeled tile (device, 2026-09-14). Starting on the local style avoids that entirely.
        refreshBasemapArchive(seed)
        app.vela.offline.GlyphPackStore.ensureSprite(appContext)
        nav.maybeOfferResume() // a drive that was cut off by a process-kill → offer to pick it back up
        // Warm the contacts-address cache (issue #243) so the first keystroke's synchronous local
        // match has data — the per-keystroke path must never hit the contacts provider itself.
        viewModelScope.launch(Dispatchers.IO) {
            if (app.vela.ui.ContactsSearch.enabled.value) app.vela.data.ContactAddresses.ensureLoaded(appContext)
        }
        restoreParkingSpot() // a saved "parked here" pin survives restarts
        _state.update { it.copy(lists = listStore.lists()) } // user place-lists (issue #1)
        refreshBuildingOverlays() // surface any installed open building overlays for the map to render
        observeConnectivity() // drive the subtle offline indicator (globe-slash + "Offline" in the bar)
        // Open any downloaded offline place packs so the POI/address stores can query them right away.
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            runCatching {
                poiPackStore.registerPacks()
                _state.update { it.copy(poiPackInstalledIds = poiPackStore.installedIds(), cellsInstalled = cellStore.installed()) }
            }
        }
        // Reclaim disk from the removed Kokoro/Matcha voices (up to ~500 MB of dead model files after
        // the Piper-only switch). Off the main thread; a no-op once the dirs are gone.
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            runCatching {
                java.io.File(appContext.filesDir, "kokoro").deleteRecursively()
                java.io.File(appContext.filesDir, "matcha").deleteRecursively()
            }
        }
        // When guidance can't speak the app/system language (the neural voice is a different
        // language AND no system TTS voice exists for it) — e.g. the user set the app language to
        // Russian but only has the English voice — VoiceGuide stays silent (never mangles it) and
        // tells us the language so we can nudge, once per language.
        voice.langUnavailable = { lang ->
            if (lang != lastVoiceLangHinted) {
                lastVoiceLangHinted = lang
                val endonym = app.vela.ui.AppLocale.endonym(lang)
                // Two fixes for two causes. A language Vela CAN train a voice for (fr, ru, …) →
                // nudge to the voice library. One it CAN'T (Japanese: no Piper/espeak voice) → the
                // library is a dead end, so point at the phone's own voice settings to add a system
                // voice, which is where ja guidance is spoken from.
                val hasVela = app.vela.core.voice.PiperCatalog.hasVoiceFor(lang)
                val msg = appContext.getString(
                    if (hasVela) R.string.mapvm_voice_lang_missing else R.string.mapvm_voice_lang_system,
                    endonym,
                )
                // The pill downloads the language's recommended voice in one tap (2026-09-28: a
                // phone switched to Russian mid-session went silent with a hint that only opened the
                // library). Once it is installed the guide switches to it by itself (voiceFor).
                val voiceId = if (hasVela) app.vela.core.voice.PiperCatalog.defaultFor(lang).id else null
                // It stays until it is answered: without the voice the drive is silent, and the card
                // shows once per language.
                viewModelScope.launch(Dispatchers.Main) {
                    statusJob?.cancel()
                    _state.update {
                        it.copy(status = msg, statusVoiceAction = true, statusOpensTtsSettings = !hasVela, statusVoiceDownloadId = voiceId, statusAutoMs = null)
                    }
                }
            }
        }
        // The saved voice, its synth, init, speed and volume: shared with the car screen, which can
        // start the process without this view model (GuidanceVoiceSetup). Null is the system TTS.
        val savedEngine = app.vela.voice.GuidanceVoiceSetup.ensure(appContext, voice, piperSynth)
        if (savedEngine != null) {
            val label = velaLabel(savedEngine)
                ?: voice.availableEngines().firstOrNull { it.packageName == savedEngine }?.label ?: savedEngine
            _state.update { it.copy(selectedEngine = VoiceEngine(savedEngine, label)) }
        }
        // The neural voice loads when the route chooser opens (warmVoiceForRoute), not at launch: it
        // holds its model for the whole session, and a drive always passes through the chooser a few
        // seconds before the first spoken prompt.
        val voicePrefs = appContext.getSharedPreferences("vela_settings", Context.MODE_PRIVATE)
        val savedSpeed = voicePrefs.getFloat("voice_speed", calibration.current().defaultVoiceSpeed).coerceIn(0.5f, 2.0f) // PiperSynth.speed's range
        // Spoken directions on/off is PERSISTENT: the Settings toggle and the in-nav mute
        // button share the one pref, so a muted choice survives restarts.
        if (!voicePrefs.getBoolean("spoken_directions", true)) {
            voice.muted = true
            val alerts = voicePrefs.getBoolean("spoken_alerts_only", false)
            voice.alertsOnly = alerts
            app.vela.ui.VoiceAlertsOnly.on.value = alerts
            _state.update { it.copy(voiceMuted = true, voiceAlertsOnly = alerts) }
        }
        voicePrefs.registerOnSharedPreferenceChangeListener(voicePrefListener)
        val installedVoices = VelaPiper.installedVoiceIds(appContext)
        val activeVoice = VelaPiper.effectiveVoiceId(appContext)
        // A Home or Work set before the street was moved into the address shows only the
        // locality on its chip (issue 736): mended once, here, so nobody has to set it again.
        ShortcutKind.values().forEach { kind -> shortcutStore.get(kind)?.labelMended()?.let { shortcutStore.set(kind, it) } }
        _state.update {
            it.copy(
                installedVoiceIds = installedVoices.toSet(),
                selectedVoiceId = activeVoice,
                voiceSpeaker = savedSpeakerFor(activeVoice),
                voiceSpeed = savedSpeed,
                recents = recentStore.recent(), saved = savedStore.saved(), savedRoutes = savedRouteStore.all(),
                recentPlaces = recentPlaceStore.recent(),
                home = shortcutStore.get(ShortcutKind.HOME), work = shortcutStore.get(ShortcutKind.WORK),
            )
        }
        refreshNotices() // any cached notices, shown immediately
        // Notices pushed while Vela is open (SPEC 11, `notices`): while it is on screen the settings
        // file is asked again every `noticeCheckMin` minutes, and at once on coming back when that
        // long has passed. Only the notices are taken from it before the next launch.
        viewModelScope.launch {
            app.vela.ui.AppVisibility.foreground.collectLatest { front ->
                while (front) {
                    val every = noticeCheckMs()
                    if (every <= 0L) break
                    kotlinx.coroutines.delay((noticesCheckedAt + every - android.os.SystemClock.elapsedRealtime()).coerceAtLeast(0L))
                    noticesCheckedAt = android.os.SystemClock.elapsedRealtime()
                    val changed = calibration.recheckNotices()
                    android.util.Log.i("VelaNotice", "settings file asked again for notices: ${if (changed) "changed" else "same"}")
                    if (changed) refreshNotices()
                }
            }
        }
        // A language change keeps this view model (the activity is re-created around it), so the
        // notices are put in the language the new screen shows.
        viewModelScope.launch {
            androidx.compose.runtime.snapshotFlow { app.vela.ui.AppLocale.shown.value }.drop(1).collect { refreshNotices() }
        }
        // Fleet default map color set (a user's own Settings pick always wins - see MapColors).
        app.vela.ui.MapColors.remoteDefault.value = calibration.current().defaultMapPalette
        app.vela.ui.MapPoiPrefs.setRemoteDefault(calibration.current().defaultPlacesSource)
        app.vela.ui.RoutePicker.setRemoteDefault(calibration.current().classicRoutePicker)
        adoptKeywordTables()
        // Pull the latest scraper calibration from the repo (non-blocking, once),
        // then surface any freshly-pushed notices.
        viewModelScope.launch {
            runCatching { calibration.refresh() }
            refreshNotices()
            app.vela.ui.MapColors.remoteDefault.value = calibration.current().defaultMapPalette
            app.vela.ui.MapPoiPrefs.setRemoteDefault(calibration.current().defaultPlacesSource)
            app.vela.ui.RoutePicker.setRemoteDefault(calibration.current().classicRoutePicker)
            adoptKeywordTables()
        }
        maybeCheckForUpdate()

        // Returning to the app mid-drive re-attaches the follow camera (Google's behavior). A
        // stray pan while backgrounding often left it detached, so the map sat wherever it was
        // until a manual Re-center tap.
        viewModelScope.launch {
            app.vela.ui.AppVisibility.foreground.collect { fg ->
                if (fg && _state.value.navigating && _state.value.previewStepIndex == null &&
                    _state.value.navCameraDetached
                ) {
                    // The overview goes with it: left set, the map kept its overview layers hidden
                    // and refit to the whole route every few seconds under the follow camera.
                    _state.update { it.copy(navCameraDetached = false, inNavOverview = false) }
                }
            }
        }

        // The streamed speed limit is read through the shared client, counted with the map's own requests.
        app.vela.data.StreamedSpeedLimit.useClient(http)
        nav.bind()
        ukFuel.bind()
        pruneOldTrips() // saved drives past their days, when that setting is on
        bikeShare.bind()
        // Turning the transit lines on (or off) acts at once, not at the next pan.
        viewModelScope.launch {
            androidx.compose.runtime.snapshotFlow { app.vela.ui.TransitLayer.on.value }.collect {
                viewport?.let { v -> refreshTransitLines(v[0], v[1], v[2], v[3], v[4]) }
            }
        }
    }

    /** Decide the displayed position from a new fix. Rejects GPS OUTLIERS — a coarse NETWORK /
     *  multipath fix that leaps hundreds of meters (the "every ~8 s the dot + distance + mph jump
     *  to a crazy number" jitter) — by capping the move to what's physically plausible for the
     *  elapsed time, and HOLDS the dot at a standstill so a parked car's GPS noise doesn't make it
     *  hop (Google keeps it still). Reused by the live collector and the replay collector. */
    private fun sanePosition(here: LatLng, prev: LatLng?, lastSpeed: Float?, dt: Double, outlierStreak: IntArray): LatLng {
        // No baseline, or the FIRST fix of a session (dt < 0) → anchor here. Without this, a
        // replay that starts away from your live position rejected EVERY fix as an "outlier" vs
        // the stale start point, so the dot never moved ("replay thinks I'm stationary").
        if (prev == null || dt < 0.0) { outlierStreak[0] = 0; return here }
        val moved = prev.distanceTo(here)
        val sp = lastSpeed ?: 0f
        // Outlier: farther than (last speed + accel headroom) × elapsed + GPS slack is implausible
        // for one step → a NETWORK/multipath leap; keep the prior position. BUT if the leap
        // PERSISTS a couple of fixes it's the new reality (a real teleport), so accept + re-anchor
        // instead of getting stuck rejecting forever against a stale point.
        val plausible = (sp + 12f) * dt + 35.0
        if (moved > plausible) {
            if (outlierStreak[0] >= 2) { outlierStreak[0] = 0; return here }
            outlierStreak[0]++
            return prev
        }
        outlierStreak[0] = 0
        // Speed-adaptive LOW-PASS on the position: heavy smoothing at low speed (so parked/idle
        // GPS jitter barely nudges the dot — Google smooths this, OsmAnd doesn't), easing to a 1:1
        // follow by ~10 m/s where real movement dominates the noise. Replaces a binary standstill
        // hold whose hard speed cliff the GPS speed-noise kept tripping (the "still jumps at idle").
        val k = (sp / 10f).coerceIn(0.12f, 1f).toDouble()
        return LatLng(prev.lat + (here.lat - prev.lat) * k, prev.lng + (here.lng - prev.lng) * k)
    }

    /** Something reads the phone feed: the map on screen, a drive (one started on the car counts),
     *  transit guidance, or a location test. */
    private fun liveFixesWanted(): Boolean = app.vela.ui.AppVisibility.foreground.value ||
        navSession.state.value.navigating || _state.value.transitNav != null || _state.value.locationTestOn

    fun startLocation(resume: Boolean = false) {
        if (locationJob != null) return
        // Don't resurrect the live GPS collector mid-replay: replayTrip cancels+nulls locationJob so the
        // trace owns the puck, but a permission callback / MapScreen effect can re-call startLocation while
        // replaying — and a real fix would then overwrite myLocation+center, snapping the puck back to the
        // user's actual position. Replay's own `finally` calls startLocation() again once replaying=false.
        if (_state.value.replaying) return
        // Nothing reads the feed: start it when something does (the observer in init).
        if (!liveFixesWanted()) { liveFixesParked = true; return }
        // Simulated location (Settings → demo): pin the puck to the chosen point and DON'T collect real
        // GPS, so nothing leaks the real position. stopSimulateLocation() restarts the collector.
        app.vela.ui.SimLocation.point.value?.let { sim ->
            // Kill any stale-timer armed by the last REAL fix: the pinned demo dot gets no fresh
            // fixes, so a leftover timer grayed it ~30 s in and nothing ever turned it blue again.
            staleTimerJob?.cancel(); staleTimerJob = null
            _state.update { it.copy(myLocation = sim, center = it.center ?: sim, myLocationStale = false, showPsdsTip = false, myAccuracyM = null) }
            return
        }
        // Permission granted during the session (the locate button's ask, "Only this time"): that
        // was a request to see where the phone is, so the first fix takes the camera whatever the
        // start view.
        // A restart on coming back is not that request: the camera stays where the user left it.
        if (!resume && !startHadPermission && _state.value.startHold) startAwaitsFix = true
        locationJob = viewModelScope.launch {
            launch {
                delay(8_000)
                // No fix after eight seconds: say what usually helps. With no network location on,
                // that is the thing to turn on (indoors GPS may never lock, issue 699); with it on,
                // the wait is the GPS's own and PSDS shortens it.
                if (_state.value.myLocation == null) {
                    val noNetwork = !locationProvider.networkLocationOn()
                    _state.update { it.copy(showPsdsTip = true, tipNetworkLocation = noNetwork) }
                }
            }
            // Device-facing compass for the browse-mode heading cone (GPS bearing is junk at a
            // standstill). Pushed to state ONLY in browse and ONLY on a real change (>=2°), so it
            // can't spam recomposition during nav — there the heading comes from the matched road.
            // The sensor is REGISTERED only while it can be shown: not during a drive (it was on
            // for the whole drive with every reading thrown away, and the nav service kept it
            // delivering with the screen off) and not while the app is in the background.
            launch {
                var last = Float.NaN
                var lastPushMs = 0L
                // A walk being navigated keeps it: the dot's steps go the way the compass points.
                kotlinx.coroutines.flow.combine(
                    _state.map { it.navigating && it.travelMode != TravelMode.WALK }.distinctUntilChanged(),
                    app.vela.ui.AppVisibility.foreground,
                ) { nav, fg -> !nav && fg }.distinctUntilChanged().collectLatest { wanted ->
                    if (!wanted) return@collectLatest
                    last = Float.NaN
                    headingProvider.headings().collect { az ->
                    // AUDIT FIX 5 (2026-07-15): a wall-clock floor beside the 2-degree gate. A
                    // hand-held phone crosses 2 degrees many times a second, and each push
                    // recomposes the WHOLE MapScreen off this one field - 5-16 recompositions/s
                    // during exactly the pan gestures that stutter. ~5/s is invisible on the
                    // heading cone (the map ticker eases it anyway) and caps the churn.
                    val now = android.os.SystemClock.elapsedRealtime()
                    val moved = if (last.isNaN()) 999f else kotlin.math.abs(((az - last + 540f) % 360f) - 180f)
                    if (moved >= 2f && now - lastPushMs >= 200) {
                        last = az
                        lastPushMs = now
                        _state.update { it.copy(compassHeading = az) }
                    }
                    }
                }
            }
            // Steps for the dot's FreeFused (DotFix.step): the accelerometer at game rate, registered
            // only while the map shows in the foreground with FreeFused on and no drive or replay, as
            // the compass is. Each step moves the dot between fixes.
            launch {
                kotlinx.coroutines.flow.combine(
                    _state.map { it.replaying || (it.navigating && it.travelMode != TravelMode.WALK) }.distinctUntilChanged(),
                    app.vela.ui.AppVisibility.foreground,
                    androidx.compose.runtime.snapshotFlow { app.vela.ui.FreeFused.on.value },
                ) { busy, fg, on -> !busy && fg && on }.distinctUntilChanged().collectLatest { wanted ->
                    if (!wanted) return@collectLatest
                    app.vela.core.location.WalkSense.steps(appContext).collect { st ->
                        if (app.vela.ui.SimLocation.point.value != null || app.vela.core.location.GuidanceFix.rawWhen()) return@collect
                        dotFix.compassDeg = _state.value.compassHeading?.toDouble()
                        val o = dotFix.step(st.tSec, st.intervalS) ?: return@collect
                        // A walk being navigated records its steps (TripLog `W`), so it can be replayed.
                        if (_state.value.navigating || _state.value.locationTestOn) tripStore.recordStep(st.intervalS, dotFix.compassDeg, dotFix.stepLengthM)
                        if (_state.value.locationTestOn && !_state.value.navigating) tripStore.recordInput('w', o.position, null, dotFix.accuracyM, dotFix.compassDeg)
                        _state.update { it.copy(myLocation = o.position, myAccuracyM = dotFix.accuracyM.toFloat()) }
                    }
                }
            }
            var lastFixRtNanos = 0L
            var lastGpsMs = 0L
            var lastSpeedEvidenceMs = 0L
            // Field, not a local: the tunnel dead-reckon loop reads it to detect a quiet feed.
            nav.lastNavFedMs = android.os.SystemClock.elapsedRealtime()
            var prevWasGps = false
            val posOutlierStreak = intArrayOf(0)
            var lastAccM = Float.NaN // accuracy of the last fix the dot took, and when (issue #630)
            var lastAccRtNanos = 0L
            locationProvider.updates().collect { loc ->
                // Belt-and-suspenders with the startLocation guard: if this collector was already in
                // flight when a replay began (cancel hadn't landed yet), drop every real fix while the
                // trace is playing so it can't snap the puck back to the user's actual location.
                if (_state.value.replaying) return@collect
                // A location test records every fix as it came, before anything below drops one.
                val testRec = _state.value.locationTestOn && !navSession.state.value.navigating
                if (testRec) tripStore.record(loc, still = app.vela.core.location.Stillness.still)
                val nowMs = android.os.SystemClock.elapsedRealtime()
                val isGps = loc.provider == android.location.LocationManager.GPS_PROVIDER
                // Provider gating, OsmAnd-style (useOnlyGPS): a NETWORK (BeaconDB wifi/cell) fix
                // is routinely 100-1000 m off — trusted blindly it teleported the dot onto a
                // parallel street, fired a spurious reroute, then teleported back when GPS
                // recovered ("GPS thinking I am somewhere else"). A network fix may paint the
                // DOT only when GPS has been quiet a while (cold start / garage / dead antenna —
                // a GPS-less phone still deserves a coarse position), and it NEVER steers
                // guidance: the navSession feed below is GPS-only.
                // With FreeFused on and no drive, DotFix weighs every network fix against the GPS
                // itself (DotFix.network); a drive keeps the rule above.
                val navNow = navSession.state.value.navigating
                // A walk being navigated steers by the dot's FreeFused too: steps carry it between
                // fixes, and the walking corridor is narrow enough that their lead matters.
                val walkNav = navNow && _state.value.travelMode == TravelMode.WALK
                val dotFused = !app.vela.core.location.GuidanceFix.rawWhen() && (!navNow || walkNav)
                if (!isGps) {
                    if (!dotFused && nowMs - lastGpsMs < NETWORK_FIX_QUIET_MS && lastGpsMs > 0L) return@collect
                } else {
                    lastGpsMs = nowMs
                }
                val rawHere = LatLng(loc.latitude, loc.longitude)
                val prev = _state.value.myLocation
                // Inter-fix dt from the MONOTONIC boot clock: loc.time mixes GNSS UTC (GPS fixes)
                // with the system clock (NETWORK fixes), and an out-of-order timestamp made
                // dt<0 — which sanePosition treated as "first fix" and re-anchored to a raw
                // outlier with no gating at all (a one-fix mid-drive teleport). Mock providers
                // on old APIs can leave elapsedRealtimeNanos at 0 — fall back to loc.time then.
                val fixRtNanos = if (loc.elapsedRealtimeNanos != 0L) loc.elapsedRealtimeNanos else loc.time * 1_000_000L
                val dt = if (lastFixRtNanos > 0L) (fixRtNanos - lastFixRtNanos) / 1e9 else -1.0
                if (lastFixRtNanos > 0L && dt <= 0.0) return@collect // duplicate/reordered delivery — drop it
                if (isGps && (!loc.hasAccuracy() || loc.accuracy <= 50f)) {
                    app.vela.ui.AutoParking.onFix(fixRtNanos / 1e9, LatLng(loc.latitude, loc.longitude), if (loc.hasSpeed()) loc.speed.toDouble() else null)
                }
                // A NETWORK fix must also be better than the last fix, aged (Organic Maps'
                // isLocationBetterThanLast): the last fix's accuracy radius grows 5 m (or the speed)
                // per second, and the new one has to beat it. Before GPS locks the network feed
                // alternates a 40 m Wi-Fi fix with a 1500 m cell one, and taking every one of them
                // walked the dot around the neighborhood (issue #630). GPS fixes are always taken.
                val accM = if (loc.hasAccuracy()) loc.accuracy else if (isGps) 10f else 1000f
                if (!isGps && !lastAccM.isNaN() && !dotFused) {
                    val ageS = (fixRtNanos - lastAccRtNanos) / 1e9
                    val sp = ((_state.value.mySpeed ?: 0f) + (if (loc.hasSpeed()) loc.speed else 0f)) / 2.0
                    if (!app.vela.core.location.FixRules.betterThanLast(accM, lastAccM, ageS, sp)) return@collect
                }
                // A fix at least twice as accurate as the one showing (itself 50 m or worse) is an
                // UPGRADE, not an outlier: the first GPS lock after a coarse network position lands
                // at once instead of being held for two fixes and then crept toward at 12% a fix.
                // GPS after GPS is one only when it refines the fix showing (FixRules.isUpgrade).
                val upgrade = app.vela.core.location.FixRules.isUpgrade(
                    _state.value.myAccuracyM, accM, shownIsGps = prevWasGps, newIsGps = isGps,
                    movedM = prev?.distanceTo(rawHere) ?: 0.0,
                )
                // Guidance's fused position for this fix (PositionFilter through GuidanceFix, the
                // filter the car screen's feed shares; while this feed runs, that one stands down),
                // taken once: the engine steers by it below, and while navigating the dot does too.
                val fused = if (isGps && (!loc.hasAccuracy() || loc.accuracy <= 50f)) {
                    app.vela.core.location.GuidanceFix.phoneFed(nowMs)
                    app.vela.core.location.GuidanceFix.take(
                        rawHere, fixRtNanos / 1e9, if (loc.hasAccuracy()) loc.accuracy.toDouble() else null,
                        if (loc.hasSpeed()) loc.speed.toDouble() else null,
                        if (loc.hasSpeedAccuracy()) loc.speedAccuracyMetersPerSecond.toDouble() else null,
                        if (loc.hasBearing()) loc.bearing.toDouble() else null,
                        if (loc.hasBearingAccuracy()) loc.bearingAccuracyDegrees.toDouble() else null,
                        still = app.vela.core.location.Stillness.still,
                    )
                } else null
                // The dot's FreeFused (DotFix) takes every fix while FreeFused is on, so it is current
                // when a drive ends; a network fix it does not take (fresh, better GPS) changes nothing.
                val dot = if (app.vela.core.location.GuidanceFix.rawWhen()) null else if (isGps) {
                    dotFix.compassDeg = _state.value.compassHeading?.toDouble()
                    dotFix.gps(
                        rawHere, fixRtNanos / 1e9, if (loc.hasAccuracy()) loc.accuracy.toDouble() else null,
                        if (loc.hasSpeed()) loc.speed.toDouble() else null,
                        if (loc.hasSpeedAccuracy()) loc.speedAccuracyMetersPerSecond.toDouble() else null,
                        if (loc.hasBearing()) loc.bearing.toDouble() else null,
                        if (loc.hasBearingAccuracy()) loc.bearingAccuracyDegrees.toDouble() else null,
                        still = app.vela.core.location.Stillness.still,
                    )
                } else {
                    dotFix.network(rawHere, fixRtNanos / 1e9, if (loc.hasAccuracy()) loc.accuracy.toDouble() else null)
                        ?: if (dotFused) return@collect else null
                }
                // While navigating the dot is guidance's fused position: the nav arrow is placed from
                // the dot, and the old low-pass trailed a car slowing for a turn by 3 to 6 m (a real
                // drive, 2026-11-17). With no drive it is the dot's own FreeFused, which follows a
                // walker without the low-pass's lag (up to 9 m at walking pace) and takes the steps
                // between fixes. FreeFused off: the low-pass with its outlier hold (sanePosition).
                val navigatingNow = navNow && !_state.value.replaying
                // adb only (`setprop debug.vela.tune.dotLog 1`): how far the dot sits from the fix, in
                // meters, never a position.
                if (dot != null && app.vela.ui.AppTune.localOn("dotLog")) android.util.Log.d(
                    "VelaDot", String.format(java.util.Locale.US, "%s fix (%.0f m): dot moved %.1f m, %.1f m from the fix, circle %.1f m, %s, step %.2f m, signal %s",
                        if (isGps) "gps" else "network", accM, prev?.distanceTo(dot.position) ?: 0.0, dot.position.distanceTo(rawHere), dotFix.accuracyM,
                        if (dotFix.walkingAt(fixRtNanos / 1e9)) "walking" else "not walking", dotFix.stepLengthM,
                        app.vela.core.location.GnssSignal.latest(android.os.SystemClock.elapsedRealtime())?.let { String.format(java.util.Locale.US, "%.0f dB-Hz from %d", it.first, it.second) } ?: "none"),
                )
                val here = when {
                    navigatingNow && fused != null && !fused.raw && !walkNav -> { posOutlierStreak[0] = 0; fused.out.position }
                    dotFused && dot != null -> { posOutlierStreak[0] = 0; dot.position }
                    upgrade -> { posOutlierStreak[0] = 0; rawHere }
                    else -> sanePosition(rawHere, prev, _state.value.mySpeed, dt, posOutlierStreak)
                }
                lastAccM = accM
                lastAccRtNanos = fixRtNanos
                val movedM = prev?.distanceTo(here) ?: 0.0
                // A long inter-fix gap while navigating is where the dead-reckon carries the
                // puck — log it (opt-in, no-op otherwise) so a tuning trace shows where GPS
                // dropped and for how long.
                if (dt > 3.0 && _state.value.navigating) {
                    diag.record(
                        "gps",
                        String.format(java.util.Locale.US, "fix gap %.1fs while navigating", dt),
                        String.format(java.util.Locale.US, "puck dead-reckons at %.0f m/s", _state.value.mySpeed ?: 0f),
                    )
                }
                // Prefer the fix's own bearing/speed; otherwise DERIVE them from movement.
                // Derivation needs two GPS fixes and real movement past an ACCURACY-scaled noise
                // floor — deriving across a GPS→NETWORK pair minted phantom 16 mph readouts at a
                // red light from a 30 m BeaconDB hop (and re-armed the puck's creep).
                val accFloor = maxOf(3.0, (if (loc.hasAccuracy()) loc.accuracy else 10f) * 0.7).toFloat()
                val canDerive = prev != null && prevWasGps && isGps && movedM > accFloor && dt in 0.3..10.0
                // fixBearing = a course THIS fix actually measured or derived; null when stopped.
                // The dot keeps the last one, but guidance gets only a fresh one: a reroute pins
                // its departure heading, and a stale heading from before a stop is worse than none.
                // A wide fix (ACC_TRUST_M) under SLOW_MPS says nothing about direction: its course
                // wandered 20 degrees on a straight approach to a light (issue #818).
                val wide = accM > app.vela.core.location.Stillness.ACC_TRUST_M
                val slow = app.vela.core.location.Stillness.SLOW_MPS.toFloat()
                val fixBearing = when {
                    loc.hasBearing() && loc.speed > 0.5f && (!wide || loc.speed >= slow) -> loc.bearing
                    canDerive && movedM > 3.0 && (!wide || movedM / dt >= slow) -> bearingBetween(prev!!, here)
                    else -> null
                }
                val bearing = fixBearing ?: _state.value.myBearing
                // Speed EVIDENCE = this fix measured it (doppler) or real GPS movement derived it.
                // A speedless fix used to hold the previous speed FOREVER — each one re-froze a
                // stale nonzero mph through a whole stop. Hold at most SPEED_HOLD_MS; past that,
                // no evidence of motion = not moving, show 0.
                val hasEvidence = loc.hasSpeed() || canDerive
                if (hasEvidence) lastSpeedEvidenceMs = nowMs
                val rawSpeed = when {
                    loc.hasSpeed() -> loc.speed
                    canDerive -> (movedM / dt).toFloat().coerceIn(0f, 70f)
                    nowMs - lastSpeedEvidenceMs > SPEED_HOLD_MS -> 0f
                    else -> _state.value.mySpeed
                }?.let { s ->
                    // A crawl on a wide fix, or any crawl while the phone is at rest, is a parked car:
                    // 0.7 m/s on a parked car read as 1.5 mph on the tile (issue #819).
                    if (s < slow && (wide || app.vela.core.location.Stillness.still)) 0f else s
                }
                // Plausibility-gate the measured speed (shared with replay): symmetric and
                // accel-bounded — the old one-sided +15 m/s check let a single doppler down-glitch
                // to 0 through at 67 mph, then REJECTED every real 30 m/s fix against the held 0
                // (the speedo-latched-at-0 lockout). The gate compares against the last ACCEPTED
                // measurement and yields to a persistent change on the 2nd consecutive fix.
                val measured = if (hasEvidence && rawSpeed != null) gateMeasuredSpeed(rawSpeed, dt) else null
                val speed = when {
                    measured != null -> measured
                    hasEvidence -> _state.value.mySpeed // one-off glitch rejected: hold the shown value
                    else -> rawSpeed                    // held / timed-out-to-0 path from above
                }
                lastFixRtNanos = fixRtNanos
                prevWasGps = isGps
                // Feed the day/night theme a position (rounded to ~1 km inside the holder). Sunset
                // varies by hours across a country, so a theme that guesses from the clock alone is
                // wrong for most of the world most of the year.
                app.vela.ui.theme.AppTheme.rememberLocation(appContext, here.lat, here.lng)
                // A start view that stood in for the phone's position gives way to the first fix,
                // like the locate button, unless the map has been panned or put to use since.
                val awaited = startAwaitsFix
                val arrive = awaited && !userPannedSinceLaunch &&
                    _state.value.let { s -> !s.navigating && s.selected == null && !s.directionsOpen && s.results.isEmpty() }
                startAwaitsFix = false
                FixAge.set(here, loc.elapsedRealtimeNanos)
                lastFixRawAccM = if (loc.hasAccuracy()) loc.accuracy.toDouble() else null
                _state.update {
                    it.copy(
                        myLocation = here, myBearing = bearing, mySpeed = speed,
                        myFixRaw = if (here === prev) it.myFixRaw else rawHere, // an outlier hold keeps the old raw too
                        // The fix's OWN accepted measurement, null when it had none (or the gate
                        // rejected it) — the puck Kalman's measurement stream must never see a
                        // held display value or a rejected glitch.
                        mySpeedRaw = measured,
                        // Drives the map's accuracy halo: a coarse-permission or network fix reports
                        // hundreds-to-thousands of meters and gets an honest circle; GPS won't.
                        myAccuracyM = if (dotFused && dot != null) dotFix.accuracyM.toFloat() else if (loc.hasAccuracy()) loc.accuracy else null,
                        showPsdsTip = false, myLocationStale = false,
                        center = if (arrive) here else it.center ?: here.takeUnless { userPannedSinceLaunch },
                        recenterTick = if (arrive) it.recenterTick + 1 else it.recenterTick,
                        startHold = it.startHold && !awaited,
                    )
                }
                restartStaleTimer()
                // Advance transit step-by-step guidance when we reach the current leg's end (no-op off transit).
                maybeAdvanceTransitNav(here)
                if (_state.value.transitNav != null) publishTransitNotice(here)
                // Save the fix to the active trip (no-op unless one is recording).
                if (testRec) tripStore.recordInput(
                    if (dotFused && dot != null) 'w' else 'o', here, speed?.toDouble(),
                    (if (dotFused && dot != null) dotFix.accuracyM else accM.toDouble()), _state.value.compassHeading?.toDouble(),
                ) else tripStore.record(loc, offRoute = _state.value.nav.offRoute, offRouteHits = _state.value.nav.offRouteHits, still = app.vela.core.location.Stillness.still)
                passAlert(here, speed?.toDouble(), nowMs)
                // Drive turn-by-turn from here so navigation works even if the
                // foreground NavigationService can't start (Android-14 FGS-location
                // restrictions / GrapheneOS). No-op unless a session is active. GUIDANCE IS
                // GPS-ONLY, and a coarse fix (accuracy worse than ~50 m) updates the dot but
                // must not steer it — OsmAnd's ACCURACY_FOR_ROUTING does the same. When
                // guidance is starved of usable fixes for a while (urban canyon at 60-80 m
                // accuracy for minutes), SAY so — the frozen banner used to be indistinguishable
                // from working nav (the stale timer never fires while coarse fixes keep coming).
                if (isGps && (!loc.hasAccuracy() || loc.accuracy <= 50f)) {
                    // Guidance steers by Vela's own fused position (PositionFilter): the fix and its
                    // Doppler velocity, with the accelerometer's at-rest flag. The dot's low-pass
                    // trails a slow car by up to 12 m; the raw fix takes a reflection off a building
                    // at a red light as the car. A fix the filter does not take steers with the
                    // model's position and never starts a recheck. It was taken above ([fused]).
                    val take = fused ?: return@collect
                    // On foot with FreeFused on, the engine gets the dot's position (steps included).
                    val walkSteer = dot?.takeIf { walkNav && dotFused }
                    val steerAt = walkSteer?.position ?: take.out.position
                    val held = if (walkSteer != null) !walkSteer.accepted else !take.out.accepted
                    // The drive's record of what the engine is handed (TripLog `N`), after the
                    // route it runs against, so a replay feeds the engine the same.
                    if (!_state.value.replaying && navSession.state.value.navigating) {
                        nav.syncTripRoute()
                        tripStore.recordInput(
                            if (walkSteer != null) 'w' else if (take.raw) 'r' else if (held) 'h' else 'f', steerAt, speed?.toDouble(),
                            if (loc.hasAccuracy()) loc.accuracy.toDouble() else null, fixBearing?.toDouble(),
                        )
                    }
                    // A fix the car's feed already handed the engine (before this feed's first) is not
                    // handed again: the engine would count its off-route hit twice.
                    if (take.fresh) navSession.onLocation(
                        steerAt, app.vela.ui.Units.imperial.value, speed?.toDouble(),
                        accuracyM = if (loc.hasAccuracy()) loc.accuracy.toDouble() else null,
                        // Course for the engine's heading-vs-route off-route term and the
                        // reroute's departure heading. Fresh only: stopped = null.
                        bearingDeg = fixBearing?.toDouble(),
                        // A fix the filter did not take steers with its model; it never starts a recheck.
                        fromFix = !held,
                    )
                    nav.lastNavFedMs = nowMs
                    nav.recordDriveFix(steerAt)
                    updateSpeedLimit(here) // posted-limit badge for the road under the puck (off-thread)
                    // The alerts that run from the fixes (driving mode, the car screen with no route,
                    // issues #727 and #1096): the holder decides whether this fix runs them.
                    app.vela.ui.DriveAlerts.onPhoneFix(
                        here, fixRtNanos / 1e9, speed?.toDouble(), fixBearing?.toDouble(),
                        _state.value.let { it.speedLimitKmh ?: it.speedLimitOverlayKmh },
                    )
                    if (_state.value.navStarved) _state.update { it.copy(navStarved = false) }
                } else if (_state.value.navigating && nowMs - nav.lastNavFedMs > NAV_STARVED_MS && !_state.value.navStarved) {
                    _state.update { it.copy(navStarved = true) }
                }
            }
        }
    }

    // Speed plausibility-gate state: the baseline is the last ACCEPTED measurement — never a
    // held/zeroed display value (comparing against state.mySpeed is what created the
    // speedo-latched-at-0 lockout: the zeroer wrote 0 as the baseline and every real 30 m/s
    // doppler was then "a spike" forever).
    private var speedGateBase: Float? = null
    private var speedGateStreak = 0

    /** Gate a MEASURED speed (doppler or derived): symmetric (up AND down — a one-fix doppler
     *  glitch to 0 at 67 mph is as bogus as a hop to 157), accel-bounded (|Δv| ≤ 8 m/s² × dt +
     *  slack, matching SpeedKalman.MAX_ACCEL), and self-healing — the 2nd consecutive
     *  out-of-band fix is the new reality (hard brake, replay jump) and is accepted. Returns the
     *  accepted measurement, or null when this fix's value is rejected (hold the display,
     *  don't feed the Kalman). Shared by the live and replay collectors. */
    private fun gateMeasuredSpeed(raw: Float, dt: Double): Float? {
        val base = speedGateBase
        val bound = (8.0 * dt.coerceIn(0.5, 3.0) + 5.0).toFloat()
        return if (base != null && dt > 0.0 && dt <= 3.0 && kotlin.math.abs(raw - base) > bound && speedGateStreak == 0) {
            speedGateStreak = 1
            null
        } else {
            speedGateStreak = 0
            speedGateBase = raw
            raw
        }
    }

    /** Great-circle bearing (deg, 0 = N) from [a] to [b] — used to synthesize a heading
     *  when a GPS fix doesn't carry one. */
    private fun bearingBetween(a: LatLng, b: LatLng): Float {
        val dLng = Math.toRadians(b.lng - a.lng)
        val la1 = Math.toRadians(a.lat)
        val la2 = Math.toRadians(b.lat)
        val y = Math.sin(dLng) * Math.cos(la2)
        val x = Math.cos(la1) * Math.sin(la2) - Math.sin(la1) * Math.cos(la2) * Math.cos(dLng)
        return ((Math.toDegrees(Math.atan2(y, x)) + 360.0) % 360.0).toFloat()
    }

    /** Gray the location dot if no live fix arrives for a while (Google-style) — the
     *  seeded last-known position starts stale and turns blue on the first real fix. */
    // --- tunnel dead reckoning (route-constrained) --------------------------------------------
    // GPS dies in a tunnel and the whole nav stack used to freeze with it: the view's puck reckons
    // ~3 s blind then decays, and the ENGINE only advances on fixes, so the banner/ETA/voice all
    // stopped (real drive 2026-07-14; Google keeps estimating along the route). When the feed goes
    // quiet mid-drive while solidly ON route, this loop synthesizes fixes ALONG THE ROUTE at the
    // last speed (decaying, tau DR_DECAY_S) and feeds them through the normal navSession path, so
    // guidance keeps counting down and turns still announce. Honesty: navStarved stays true, so
    // the "Searching for GPS" chip shows over the moving arrow. Never in replays/demos, never
    // off-route, never from a standstill, bounded by DR_MAX_M; the first real fix re-anchors
    // everything (synthetic positions are route-plausible, so the outlier gate passes it).

    private fun restartStaleTimer() {
        staleTimerJob?.cancel()
        staleTimerJob = viewModelScope.launch {
            // With a 0 m distance filter, "no fixes at all for a few seconds" means the GPS went
            // quiet (engine throttled / signal lost while parked) — not that we're moving. Zero
            // the speedometer instead of freezing it at the last (braking) speed; the puck's
            // dead-reckoning already stops at 2 s, so this keeps the readout consistent with it.
            delay(SPEED_ZERO_MS)
            _state.update { if ((it.mySpeed ?: 0f) != 0f) it.copy(mySpeed = 0f, mySpeedRaw = null) else it }
            delay(STALE_LOCATION_MS - SPEED_ZERO_MS)
            _state.update { it.copy(myLocationStale = true) }
        }
    }

    /**
     * Update the posted speed-limit badge for the road under the puck (OSM `maxspeed` from the on-device
     * obf region file). Cheap-gated: the snap is only re-run once you've moved ~a road segment ([here] >
     * ~18 m from the last computed fix), single-flighted ([limitJob]), and off the main thread. `null`
     * (untagged road / no offline graph / pre-`max_speed` graph) hides the badge; a stale non-null is kept
     * until a new road resolves so it doesn't flicker off between snaps.
     */
    private fun updateSpeedLimit(here: LatLng) {
        val last = lastLimitLoc
        if (last != null && last.distanceTo(here) < 18.0) return
        if (limitJob?.isActive == true) return
        lastLimitLoc = here
        limitJob = viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            val kmh = runCatching { routeEngine.currentRoadLimit(here.lat, here.lng) }.getOrNull()
            coroutineContext.ensureActive() // canceled mid-snap by clearSpeedLimit (stopNav/replay teardown)?
                                            // throw rather than resurrect the badge the teardown just cleared (audit 2026-07-06)
            if (kmh != null) {
                lastLimitHitLoc = here
                if (kmh != _state.value.speedLimitKmh) _state.update { it.copy(speedLimitKmh = kmh) }
            } else if (_state.value.speedLimitKmh != null) {
                // Untagged snap. Keep the last limit across a brief gap between tagged segments, but
                // CLEAR it once we've driven far past where it was last resolved — else turning off a
                // tagged 45 onto an untagged residential street would show a stale 45 forever (worse
                // than blank, since it actively misinforms).
                val hit = lastLimitHitLoc
                if (hit == null || hit.distanceTo(here) > SPEED_LIMIT_FORGET_M) {
                    _state.update { it.copy(speedLimitKmh = null) }
                }
            }
        }
    }

    private var suggestJob: Job? = null
    // Single-flight the search so a slow earlier query can't land AFTER (and overwrite) a newer query's
    // results. Shared by runSearch + searchAlongRoute so a plain and an along-route search cancel each
    // other (audit 2026-07-06). Both cancel it and rethrow CancellationException before their generic catch,
    // else the canceled coroutine would run the offline-fallback/error state update.
    private var searchJob: Job? = null
    // Single-flight directions so a late reply can't overwrite newer state / resurrect a route the user
    // backed out of. Each route() supersedes the previous; a directionsOpen/mode guard is the belt-and-
    // suspenders for the back-out (audit 2026-07-06). Canceled by clearRoute/clearSelection.
    private var routeJob: Job? = null
    private var modeEtaJob: Job? = null
    private var modeEtaKey: String? = null // the trip the chips currently describe
    private val modeEtaCache = HashMap<String, MutableMap<TravelMode, String>>()
    // Whether the directions chooser is collapsed to its Start bar. UI-owned (the panel's drag
    // physics live in DirectionsPanel), mirrored here by MapScreen so the route-through-here
    // long-press can gate on it - only read while directionsOpen, so a stale value between
    // sessions is harmless (the panel re-reports on composition).
    private var directionsMinimized = false

    /** MapScreen mirrors the chooser's collapsed state (DirectionsPanel onCollapsedChange). */
    fun onDirectionsCollapsed(minimized: Boolean) { directionsMinimized = minimized }

    /** The user has grabbed the map at least once this launch. The FIRST fix flies the camera to
     *  the phone only while this is false: a cold GPS start can take 30 s indoors, and a fix that
     *  lands after the user has started looking around used to yank the camera back and zoom in
     *  (issue #362, and the same complaint on the 4a; 2026-09-13). */
    @Volatile private var userPannedSinceLaunch = false
    fun onUserPanned() { userPannedSinceLaunch = true }

    // --- where the map opens (app.vela.ui.StartView) -------------------------------------------
    private var startDecided = false
    // An intent opened a place, a search or a route before the start view was decided.
    @Volatile private var launchLink = false
    // The start view stands in for the phone's position: the first fix takes the camera.
    @Volatile private var startAwaitsFix = false
    private var startHadPermission = true

    /**
     * Puts the map on its start view (Settings > Map, "Where the map opens"). The activity calls
     * this once, after it has handled the launch intent and before the map is composed: the map
     * is then created on that view, and a link that opened a place or a route keeps the camera,
     * as does a drive already running (the activity reopened from its notification).
     * It reads the permission and stored values only. It asks for nothing and fetches nothing.
     */
    fun openStartView() {
        if (startDecided) return
        startDecided = true
        startHadPermission = locationProvider.hasPermission()
        val s = _state.value
        val start = app.vela.ui.startFor(
            mode = app.vela.ui.StartView.mode.value,
            taken = launchLink || s.navigating,
            locationOn = locationProvider.canLocate(),
            fix = s.myLocation,
            last = app.vela.ui.StartView.last(appContext),
            home = s.home?.let { LatLng(it.lat, it.lng) },
            place = app.vela.ui.StartView.place.value,
        ) ?: return
        // "Driving mode": the map opens in the drive's layout with no route (issue #727).
        if (start.drive) app.vela.ui.DrivingMode.on.value = true
        if (!start.hold) return // the last known fix, or nothing: what init already set up
        startAwaitsFix = start.untilFix
        _state.update { it.copy(center = start.center, startZoom = start.zoom ?: app.vela.ui.StartView.HOME_ZOOM, startHold = true) }
        refreshBasemapArchive(start.center) // the offline map is picked for where the map opens
        // A drive takes the camera, and the map follows the car again when it ends.
        viewModelScope.launch {
            _state.first { it.navigating || !it.startHold }
            _state.update { it.copy(startHold = false) }
        }
    }

    /** As the user types, fetch live place suggestions (debounced) so the search
     *  page shows real matches — name + address — to tap, like Google's
     *  autocomplete. Google's own autocomplete (`dataSource.suggest`) answers
     *  first; only when it fails or comes back empty does the older race run
     *  (the calibrated search endpoint plus Photon and the local address pack).
     *  Best-effort, and a stale response is dropped if the query moved on. */
    fun onQueryChange(q: String) {
        _state.update { it.copy(query = q) }
        suggestJob?.cancel()
        val term = q.trim()
        if (term.length < 2) {
            _state.update { it.copy(suggestions = emptyList(), querySuggestions = emptyList(), localSuggestions = emptyList()) }
            return
        }
        // Match the user's OWN history + lists FIRST, synchronous, no network, so these land
        // instantly (and are the only thing that shows offline). Independent of the debounced
        // Google fetch below, which appends behind them.
        _state.update { it.copy(localSuggestions = localMatches(term)) }
        // Google is asked from `suggestMinChars` characters (dial, default 2) only.
        if (term.length < SuggestDials.minChars()) {
            _state.update { it.copy(suggestions = emptyList(), querySuggestions = emptyList()) }
            return
        }
        suggestJob = viewModelScope.launch {
            delay(SuggestDials.debounceMs()) // only fire once typing pauses (dial `suggestDebounceMs`)
            val near = plausibleBias(mapCenter) ?: plausibleBias(_state.value.myLocation) // suggestions near the viewport, like search
            val vp0 = viewport
            val spanM0 = vp0?.let { LatLng(it[0], it[1]).distanceTo(LatLng(it[2], it[1])) }
            // ADDRESS queries ("123 main st") get a parallel Photon (OSM) lookup: it honors the
            // location bias properly, which is where Google's keyless suggest falls down. The two
            // fetches race concurrently; Photon's nearby addresses lead, Google's places follow.
            val photonDeferred: kotlinx.coroutines.Deferred<List<Place>>? = if (app.vela.core.data.PhotonGeocoder.looksLikeAddress(term)) {
                async(Dispatchers.IO) {
                    runCatching {
                        app.vela.core.data.PhotonGeocoder.suggest(
                            http, term, near, app.vela.ui.AppLocale.effective().language,
                        )
                    }.getOrDefault(emptyList())
                }
            } else null
            // The ON-DEVICE address geocoder joins the race too (user 2026-07-15: local house
            // numbers Photon can't fuzzy-match - numbered streets with directional suffixes -
            // resolve fine from the downloaded pack's exact/interpolate/street-fallback layers).
            // It was online-gated to the Google-failed path before, so a wrong-but-nonempty
            // Google result set blocked it entirely.
            val localDeferred: kotlinx.coroutines.Deferred<List<Place>>? = if (app.vela.core.data.OfflineAddressStore.looksLikeAddress(term)) {
                async(Dispatchers.IO) {
                    runCatching { addressStore.geocode(term, near, limit = 3) }.getOrDefault(emptyList())
                }
            } else null
            // Google's OWN autocomplete leads (2026-09-22): it honors the location bias for a
            // partial address, which the search endpoint below never did. A bare five-digit house
            // number answered with a same-looking ZIP code in another state and "459 Ralston"
            // typed far from San Francisco found nothing, while the Google app lists the houses
            // with that number on the nearby streets and the San Francisco street with its city. When it answers,
            // its rows are the suggestions (the local pack's exact hits still lead, deduped by
            // house number) and the Photon + search-endpoint race below is skipped; when it
            // fails or is off (offline, Google off), the old pipeline runs unchanged.
            val suggestSpan = if (app.vela.core.util.AddressQuery.parse(term) != null) maxOf(spanM0 ?: 0.0, ADDRESS_SEARCH_SPAN_M) else spanM0
            val autoAsked = runCatching { dataSource.suggest(term, near, suggestSpan) }
            val auto = autoAsked.getOrNull()
            if (auto != null && (auto.places.isNotEmpty() || auto.queries.isNotEmpty())) {
                val localAddrs = localDeferred?.await().orEmpty()
                photonDeferred?.cancel()
                if (_state.value.query.trim() == term) {
                    val parsedAddr = app.vela.core.util.AddressQuery.parse(term)
                    val houseNo = parsedAddr?.first ?: LEADING_DIGITS.find(term)?.groupValues?.get(1)
                    // A house number alone (issue #746): the keyless autocomplete mixes the same
                    // number on streets abroad into its rows (two of four from a view over Paris),
                    // so the rows near the view are kept when there are any.
                    val autoPlaces = if (term.trim().all { it.isDigit() } && near != null) {
                        auto.places.filter { it.location.distanceTo(near) <= SUGGEST_NEAR_M }.ifEmpty { auto.places }
                    } else auto.places
                    // A house address none of the rows is, near the view (AddressSuggest): the
                    // autocomplete ranks it by its words and listed a town of a similar name in
                    // another state. The search endpoint, which Enter asks, is asked once and its
                    // rows that are the address near the view lead.
                    val exactLocal = localAddrs.filterNot { app.vela.core.data.OfflineAddressStore.isApproximate(it) }
                    val searched = if (AddressSuggest.missing(term, near, autoPlaces + exactLocal, SUGGEST_NEAR_M)) {
                        val found = runCatching { dataSource.search(term, near, suggestSpan, rankFrom = rankBias(near)).places }.getOrDefault(emptyList())
                        AddressSuggest.hits(term, near, found, SUGGEST_NEAR_M).also {
                            android.util.Log.i("VelaSuggest", "address: no autocomplete row is it near the view, the search added ${it.size}")
                        }
                    } else emptyList()
                    if (_state.value.query.trim() != term) return@launch // typed on while the search was out
                    val googleRows = searched + autoPlaces
                    fun carries(p: Place) = parsedAddr != null && app.vela.core.util.AddressQuery.matches(term, p.name, p.address)
                    fun coveredByGoogle(p: Place): Boolean {
                        // An approximate OSM estimate (interpolated, a neighbor house, or the street's
                        // centerline) goes when a Google row is the address itself, so a fallback
                        // point 200 m off at an intersection never leads Google's exact house. Rows
                        // that are only nearby places do not count: for a house Google does not
                        // know, the estimate is the one answer.
                        if (app.vela.core.data.OfflineAddressStore.isApproximate(p)) return googleRows.any(::carries)
                        return houseNo != null && googleRows.any { g ->
                            g.location.distanceTo(p.location) < 120.0 &&
                                (carries(g) || g.name.contains(houseNo) || g.address?.contains(houseNo) == true)
                        }
                    }
                    val addrLead = localAddrs
                        .filter { p -> near == null || p.location.distanceTo(near) <= SUGGEST_NEAR_M }
                        .filter { p -> !coveredByGoogle(p) }
                    val localPlaces = _state.value.localSuggestions.mapNotNull { it.place }
                    val localNameLoc = localPlaces.map { nameLocKey(it) }.toHashSet()
                    val localFids = localPlaces.mapNotNull { it.featureId }.toHashSet()
                    // Looking far away and nothing here starts with the typed name: the place you
                    // mean is probably near you (user 2026-09-22), so its rows lead.
                    val home = homeSuggestions(term, near, autoPlaces)
                    val deduped = (addrLead + searched + home + autoPlaces.filterNot { a -> home.any { h -> h.featureId != null && h.featureId == a.featureId } }).filterNot {
                        nameLocKey(it) in localNameLoc || (it.featureId != null && it.featureId in localFids)
                    }
                    _state.update { it.copy(suggestions = deduped.take(8), querySuggestions = auto.queries.take(3)) }
                }
                return@launch
            }
            // Google refusing search (`SearchRefusal`): the open search answers, as with Google off,
            // for as long as `openSearchWaitMs` allows.
            suspend fun open() = app.vela.data.OpenSearchWait.places(dataSource, term, near, rankBias(near))
            val res = runCatching {
                if (autoAsked.exceptionOrNull() is app.vela.core.data.google.GoogleRefusedException) open()
                else try {
                    dataSource.search(term, near, spanM0, rankFrom = rankBias(near)).places
                } catch (e: app.vela.core.data.google.GoogleRefusedException) {
                    open()
                }
            }.getOrDefault(emptyList())
            val photon = photonDeferred?.await().orEmpty()
            val localAddrs = localDeferred?.await().orEmpty()
            if (_state.value.query.trim() == term) { // ignore if the query changed meanwhile
                // Google gets the viewport bias, but keyless ranking for a PARTIAL address is
                // weak - "123 main st" happily led with matches states away while the one in
                // town sat below (user report). Bucket by metro distance (stable sort: within
                // each bucket Google's own relevance order is preserved) so nearby matches
                // surface first and a famous far match still shows, just lower.
                // ...but never demote Google's TOP suggestion or an exact name match: for a
                // plain entity query ("fresno") the #1 result IS the entity - the city itself -
                // and bucketing it under every nearby Fresno-named business pushed it off the
                // list entirely (user report 2026-07-13). Addresses are unaffected: Photon still
                // leads those, so a famous far "123 Main Street" at #1 sits below the local hits.
                val ranked = if (near == null) res else res.withIndex().sortedBy { (i, p) ->
                    val entity = i == 0 || p.name.equals(term, ignoreCase = true)
                    if (entity || p.location.distanceTo(near) <= SUGGEST_NEAR_M) 0 else 1
                }.map { it.value }
                // Address hits lead: the local pack's geocode first (exact house-number layers),
                // then Photon's nearby OSM hits, then Google. Drop far strays (a metro away isn't
                // what a partial address means). The old "Google within 120 m covers it" dedupe
                // was the reported vanishing act - on a commercial road SOME business always sits
                // within a block of the house, and the ADDRESS suggestion got eaten by it. Only a
                // Google entry that carries the same HOUSE NUMBER actually covers an address hit.
                val parsedAddr = app.vela.core.util.AddressQuery.parse(term)
                val houseNo = parsedAddr?.first ?: LEADING_DIGITS.find(term)?.groupValues?.get(1)
                fun carries(p: Place) = parsedAddr != null && app.vela.core.util.AddressQuery.matches(term, p.name, p.address)
                fun coveredByGoogle(p: Place): Boolean {
                    if (app.vela.core.data.OfflineAddressStore.isApproximate(p)) {
                        return ranked.any(::carries) || photon.any(::carries)
                    }
                    return houseNo != null && ranked.any { g ->
                        g.location.distanceTo(p.location) < 120.0 &&
                            (carries(g) || g.name.contains(houseNo) || g.address?.contains(houseNo) == true)
                    }
                }
                val addrLead = (localAddrs + photon)
                    .filter { p -> near == null || p.location.distanceTo(near) <= SUGGEST_NEAR_M }
                    .filter { p -> !coveredByGoogle(p) }
                    .distinctBy { "${(it.location.lat * 2e4).toInt()},${(it.location.lng * 2e4).toInt()}" }
                // Drop any network suggestion the user's OWN data already surfaced above, so a
                // saved/recent place doesn't appear twice. Match on BOTH keys: recents/saved
                // usually lack a feature id (they're SavedPlace-backed), so a feature-id-only
                // compare misses them - name + coarse location catches those.
                val localPlaces = _state.value.localSuggestions.mapNotNull { it.place }
                val localNameLoc = localPlaces.map { nameLocKey(it) }.toHashSet()
                val localFids = localPlaces.mapNotNull { it.featureId }.toHashSet()
                val deduped = (addrLead + ranked).filterNot {
                    nameLocKey(it) in localNameLoc || (it.featureId != null && it.featureId in localFids)
                }
                _state.update { it.copy(suggestions = deduped.take(8), querySuggestions = emptyList()) }
            }
        }
    }

    /** The search box takes this text without searching: the arrow on a suggestion row (Google's
     *  "put it in the box" arrow), so a long address or a name can be finished by hand. */
    fun fillQuery(text: String) {
        onQueryChange(text)
        _state.update { it.copy(queryEdits = it.queryEdits + 1) }
    }

    private fun placeKey(p: Place): String =
        p.featureId ?: nameLocKey(p)

    /** Feature-id-independent identity: lowercased name + ~5 m rounded location. The dedup key
     *  that works for SavedPlace-backed local suggestions, which carry no feature id. */
    private fun nameLocKey(p: Place): String =
        "${p.name.lowercase()}|${(p.location.lat * 2e4).toInt()},${(p.location.lng * 2e4).toInt()}"

    /** Substring-match the typed [term] against the user's recents (searches + viewed places) and
     *  saved lists (issue #180): no network, so it's instant and works offline. Recent SEARCHES
     *  lead (that's what "search your history" most means), then places, deduped and capped so the
     *  network suggestions still get room below. */
    private fun localMatches(term: String): List<LocalSuggestion> {
        val t = term.lowercase()
        val out = ArrayList<LocalSuggestion>()

        // Recent SEARCHES containing the term (skip an exact echo of what's being typed).
        recentStore.recent().asSequence()
            .filter { it.query.lowercase().contains(t) && !it.query.equals(term, ignoreCase = true) }
            .take(3)
            .forEach { out.add(LocalSuggestion(LocalSuggestion.Kind.RECENT_QUERY, it.query, null, query = it.query, removable = true)) }

        // CONTACTS with a saved postal address (issue #243, opt-in toggle, matched on-device
        // against the in-memory cache). Picking one searches the ADDRESS like any typed query —
        // that string reaches the geocoder; the contact list itself never leaves the phone.
        if (app.vela.ui.ContactsSearch.enabled.value) {
            app.vela.data.ContactAddresses.matches(t).forEach {
                out.add(
                    LocalSuggestion(
                        LocalSuggestion.Kind.CONTACT, it.name, it.address, query = it.address,
                        badge = it.type, photoUri = it.photoUri,
                    ),
                )
            }
        }

        // Places from the user's own data, deduped across sources by stable key.
        val seen = HashSet<String>()
        fun addPlace(kind: LocalSuggestion.Kind, p: Place, removable: Boolean) {
            if (!p.name.lowercase().contains(t) && p.address?.lowercase()?.contains(t) != true) return
            if (!seen.add(placeKey(p))) return
            out.add(LocalSuggestion(kind, p.name, p.address, place = p, removable = removable))
        }
        // Recently-VIEWED places (history) first, then saved-list places, then the saved shortlist.
        _state.value.recentPlaces.forEach { addPlace(LocalSuggestion.Kind.RECENT_PLACE, it.place.toPlace(), removable = true) }
        listStore.lists().flatMap { it.places }.forEach { addPlace(LocalSuggestion.Kind.SAVED_PLACE, it.toPlace(), removable = false) }
        savedStore.saved().forEach { addPlace(LocalSuggestion.Kind.SAVED_PLACE, it.toPlace(), removable = false) }

        return out.take(6)
    }

    /** Open (place-backed) or re-run (recent query) a local suggestion tapped in the search page. */
    fun pickLocalSuggestion(s: LocalSuggestion) {
        when {
            s.kind == LocalSuggestion.Kind.CONTACT && s.query != null -> openContactAddress(s.label, s.query)
            // A history or saved row opens the way the Recents list opens it. Sent through
            // selectPlace, the stored stub (a name and a point) went straight to the details
            // fetch, which searches "name address" and merges what it finds: a contact's address
            // came up with the description of the supermarket beside it, and the reopened row
            // was written back to history without its contact mark.
            s.kind == LocalSuggestion.Kind.RECENT_PLACE && s.place != null ->
                selectSaved(_state.value.recentPlaces.firstOrNull { it.place.id == s.place.id }?.place ?: SavedPlace.of(s.place))
            s.kind == LocalSuggestion.Kind.SAVED_PLACE && s.place != null && savedStore.saved().any { it.id == s.place.id } ->
                selectSaved(savedStore.saved().first { it.id == s.place.id })
            s.place != null -> selectPlace(s.place)
            s.query != null -> searchRecent(s.query)
        }
    }

    /**
     * A contact row was picked: geocode the address, then open it under the PERSON'S name with
     * the address beneath, the way Home and Work open (a labeled place, not a bare address).
     * Until 2026-09-06 the pick just searched the address string, so the sheet, Save and Recents
     * all read "1451 W Covell Blvd" with no trace of whose house it was, and typing the name
     * again a week later found nothing in history. Honors the directions endpoint and stop
     * pickers like any other pick, so a contact works in the "To" field. Only the address string
     * goes to the geocoder (the offline address store first when the phone is offline); the
     * name never leaves the phone. Falls back to the plain search when nothing geocodes, so the
     * usual no-results / offline handling shows.
     */
    fun openContactAddress(name: String, address: String) {
        val near = plausibleBias(_state.value.myLocation) ?: plausibleBias(mapCenter)
        searchJob?.cancel()
        suggestJob?.cancel()
        _state.update { it.copy(searching = true, suggestions = emptyList(), querySuggestions = emptyList(), localSuggestions = emptyList()) }
        searchJob = viewModelScope.launch {
            // Prefer the ADDRESS feature over a business that happens to sit at it: searching a
            // house number where a shop is returns the shop first, and its rating, hours and
            // price would otherwise dress up the contact's home (device-checked 2026-09-06).
            fun pickAddressHit(hits: List<Place>): Place? =
                hits.take(3).firstOrNull { it.rating == null && it.category == null } ?: hits.firstOrNull()
            val online = runCatching { if (isOnline()) pickAddressHit(dataSource.search(address, near).places) else null }.getOrNull()
            val hit = online ?: withContext(Dispatchers.IO) {
                runCatching { addressStore.geocode(address, near, 1).firstOrNull() }.getOrNull()
            } ?: runCatching { if (!isOnline()) pickAddressHit(dataSource.search(address, near).places) else null }.getOrNull()
            _state.update { it.copy(searching = false) }
            if (hit == null) { searchRecent(address); return@launch }
            // A bare place on purpose: whatever else the geocoder knew about that spot is not
            // the contact's, so the sheet shows the person, the address and the actions.
            selectContactPlace(Place(id = hit.id, name = name, location = hit.location, address = app.vela.core.model.contactAddressLine(address, hit.address)))
        }
    }

    /** Open a geocoded contact address as a labeled place. Same branches as [selectSaved]
     *  (assign-as-Home/Work, stop and endpoint pickers, a stop on a live drive), minus the
     *  search-by-name enrichment: searching "John Snow" near a house finds nothing useful. */
    private fun selectContactPlace(base: Place) {
        val sp = SavedPlace.of(base).copy(bare = true)
        if (consumeAssign(sp)) return
        if (_state.value.pickingStop) { addStop(base); return }
        if (_state.value.pickingDest) { setDirectionsDestination(base); return }
        if (_state.value.pickingOrigin) { setDirectionsOrigin(base); return }
        if (_state.value.navigating) { addStopDuringNav(base); return }
        routeJob?.cancel()
        _state.update {
            it.copy(
                selected = base, center = base.location, placesHere = emptyList(), reviews = emptyList(),
                reviewsLoading = false, reviewsFound = 0, photosLoading = false, loadingDetails = false,
                stopDepartures = null, stopDeparturesLoading = false, stopDeparturesFor = null,
                directionsOpen = false, routes = emptyList(), activeRoute = null,
                transit = emptyList(), transitLoading = false, showSteps = false,
            )
        }
        rememberRecentPlace(sp)
    }

    /** Drop a local suggestion from history via its X (recent search or recently-viewed place);
     *  saved-list rows aren't removable here. Refreshes the live local matches for the current query. */
    fun removeLocalSuggestion(s: LocalSuggestion) {
        when (s.kind) {
            LocalSuggestion.Kind.RECENT_QUERY -> s.query?.let { recentStore.remove(it) }
            LocalSuggestion.Kind.RECENT_PLACE -> s.place?.let { recentPlaceStore.remove(it.id) }
            LocalSuggestion.Kind.SAVED_PLACE -> return
            LocalSuggestion.Kind.CONTACT -> return // remove it by turning the toggle off / editing the contact
        }
        val term = _state.value.query.trim()
        _state.update {
            it.copy(
                recents = recentStore.recent(),
                recentPlaces = recentPlaceStore.recent(),
                localSuggestions = if (term.length >= 2) localMatches(term) else emptyList(),
            )
        }
    }

    /** The X in the search bar: wipe the query, results and selection. Closing an ALONG-ROUTE
     *  browse instead returns to the trip it belongs to (restore the destination + panel) —
     *  the user was hunting for a stop, not abandoning the drive. */
    fun clearSearch() {
        openDirectionsOnResult = false
        linkMode = null
        suggestJob?.cancel()
        val backToTrip = _state.value.alongRouteDest
        if (backToTrip != null) {
            _state.update {
                it.copy(
                    query = "", results = emptyList(), suggestions = emptyList(), querySuggestions = emptyList(), localSuggestions = emptyList(),
                    selected = backToTrip, alongRouteDest = null, directionsOpen = true,
                    resultsCollapsed = false, showSearchThisArea = false,
                )
            }
            return
        }
        _state.update {
            it.copy(
                query = "", results = emptyList(), suggestions = emptyList(), querySuggestions = emptyList(), localSuggestions = emptyList(), selected = null,
                resultsCollapsed = false, showSearchThisArea = false, openListId = null, pendingImport = null, openNowAuto = null,
            )
        }
    }

    /** Hide the results list (swipe-up / back) to browse the map; pins stay. */
    fun collapseResults() = _state.update { it.copy(resultsCollapsed = true) }

    fun expandResults() = _state.update { it.copy(resultsCollapsed = false) }

    fun searchRecent(q: String) {
        onQueryChange(q)
        search()
    }

    /** The X on a single recent row - remove just that entry. */
    fun removeRecentQuery(query: String) {
        recentStore.remove(query)
        _state.update { it.copy(recents = recentStore.recent()) }
    }

    fun removeRecentPlace(placeId: String) {
        recentPlaceStore.remove(placeId)
        _state.update { it.copy(recentPlaces = recentPlaceStore.recent()) }
    }

    fun clearRecents() {
        recentStore.clear()
        recentPlaceStore.clear()
        _state.update { it.copy(recents = emptyList(), recentPlaces = emptyList()) }
    }

    /** Settings > Data and privacy > Clear history (issue #425): recent searches, recent places,
     *  parking history and every recorded trip in one go. Saved places and lists are untouched. */
    fun clearAllHistory() {
        clearViewedPlaces()
        clearRecents()
        clearParkingHistory()
        tripStore.list().forEach { runCatching { tripStore.delete(it.id) } }
    }

    /** Show notices pushed via the signed calibration channel, minus dismissed ones, in the app's
     *  language when the notice has it (`Notice.inLanguage`), else in English. */
    private fun refreshNotices() {
        val dismissed = noticePrefs.getStringSet(KEY_DISMISSED, emptySet()).orEmpty()
        val tag = app.vela.core.i18n.NavStringsRegistry.tagOf(app.vela.ui.AppLocale.shown.value ?: app.vela.ui.AppLocale.effective())
        val shown = (calibration.current().notices.filterNot { it.id in dismissed } + previewNotices)
            .map { it.inLanguage(tag) }
        _state.update { st -> st.copy(notices = shown) }
    }

    /** Dial `noticeCheckMin`: minutes between two looks at the settings file for new notices while
     *  Vela is on screen, 0 to 1440; 0 leaves it at the launch fetch. */
    private fun noticeCheckMs(): Long =
        (calibration.current().tune("noticeCheckMin", NOTICE_CHECK_MIN).coerceIn(0.0, 1440.0) * 60_000).toLong()

    /** The adb `notice` command: show [notice] as if pushed, over the pushed ones. */
    fun previewNotice(notice: Notice) {
        previewNotices = previewNotices.filterNot { it.id == notice.id } + notice
        refreshNotices()
    }

    /** The adb `notice clear` command. */
    fun clearPreviewNotices() {
        previewNotices = emptyList()
        refreshNotices()
    }

    /** The search page's one-time note on where saved places went (SavedPinTip), dismissed. */
    val savedPinTipDone = androidx.compose.runtime.mutableStateOf(noticePrefs.getBoolean(KEY_SAVED_PIN_TIP, false))
    fun dismissSavedPinTip() {
        savedPinTipDone.value = true
        noticePrefs.edit().putBoolean(KEY_SAVED_PIN_TIP, true).apply()
    }

    fun dismissNotice(id: String) {
        if (previewNotices.any { it.id == id }) previewNotices = previewNotices.filterNot { it.id == id }
        else noticePrefs.edit().putStringSet(KEY_DISMISSED, noticePrefs.getStringSet(KEY_DISMISSED, emptySet()).orEmpty() + id).apply()
        _state.update { st -> st.copy(notices = st.notices.filterNot { it.id == id }) }
    }

    // --- Self-updater (GitHub releases) ------------------------------------------------------

    /** Launch check, at most ~daily, gated by the Settings toggle. "Not now" on a version
     *  silences that version (a NEWER release shows the card again).
     *  NB called from init{}, which runs BEFORE the later-declared `settingsPrefs` field
     *  initializer — resolve the prefs locally or this NPEs on launch (it did). */
    private fun maybeCheckForUpdate() {
        val prefs = appContext.getSharedPreferences("vela_settings", Context.MODE_PRIVATE)
        if (!prefs.getBoolean("self_update_check", true)) return
        val now = System.currentTimeMillis()
        if (now - prefs.getLong("last_update_check_ms", 0L) < 20 * 60 * 60_000L) return
        prefs.edit().putLong("last_update_check_ms", now).apply()
        val channel = app.vela.update.SelfUpdater.channel(prefs)
        viewModelScope.launch {
            val info = selfUpdater.check(app.vela.BuildConfig.VERSION_CODE, channel) ?: return@launch
            if (info.versionCode <= prefs.getInt("update_dismissed_code", 0)) return@launch
            _state.update { it.copy(updateInfo = info) }
        }
    }

    /** Settings "Check for updates" button — unthrottled, reports back via [onResult]
     *  (true = an update was found and the card is up; false = already current / check failed). */
    fun checkForUpdateNow(onResult: (Boolean) -> Unit) {
        val channel = app.vela.update.SelfUpdater.channel(settingsPrefs)
        viewModelScope.launch {
            val info = selfUpdater.check(app.vela.BuildConfig.VERSION_CODE, channel)
            if (info != null) _state.update { it.copy(updateInfo = info) }
            onResult(info != null)
        }
    }

    /** Download the offered update and hand it to the system installer. */
    /** Launch a long download OUTSIDE viewModelScope so it survives the UI (issue #212): the work
     *  rides the app-lifetime [app.vela.download.DownloadWork] scope and [app.vela.download.DownloadService]
     *  holds a dataSync foreground service (quiet notification) for its duration - backgrounding or
     *  swiping the app away no longer kills an in-flight voice/region/update download. Progress
     *  writes to a cleared ViewModel's state are inert; installed-ness is derived from disk at the
     *  next init, so a download that outlives the UI still lands. */
    private fun downloadLaunch(label: String, block: suspend () -> Unit) {
        app.vela.download.DownloadWork.scope.launch {
            app.vela.download.DownloadService.begin(appContext, label)
            try {
                block()
            } finally {
                app.vela.download.DownloadService.end(appContext, label)
            }
        }
    }

    // Per-kind cancel flags (user 2026-07-23: every download gets a Cancel). The store loops poll
    // these per chunk (`active` param) and abort into their normal failure cleanup; the flag is
    // reset at the START of each download so a stale cancel can't kill the next one. Canceled
    // downloads suppress the "failed" toast - the card disappearing IS the feedback.
    private val voiceCancel = java.util.concurrent.atomic.AtomicBoolean(false)
    private val asrCancel = java.util.concurrent.atomic.AtomicBoolean(false)
    private val regionCancel = java.util.concurrent.atomic.AtomicBoolean(false)
    private val updateCancel = java.util.concurrent.atomic.AtomicBoolean(false)

    fun cancelVoiceDownload() = voiceCancel.set(true)
    fun cancelAsrDownload() = asrCancel.set(true)
    fun cancelRegionDownload() {
        regionQueue.clear()
        _state.update { it.copy(regionQueueLeft = 0, regionQueueTotal = 0) }
        regionCancel.set(true) // covers the graph AND its chained place pack
    }

    /** The pieces of a split country waiting their turn: [downloadRoutingGraphs] fills it, the end
     *  of each region download pops the next. One download at a time keeps the progress card and
     *  the cancel button honest. */
    private val regionQueue = ArrayDeque<app.vela.offline.RoutingRegion>()

    /** Download every region in [regions] that is not installed yet, one after another (a whole
     *  country from its state or province pieces). */
    fun downloadRoutingGraphs(regions: List<app.vela.offline.RoutingRegion>) {
        if (_state.value.routingDownloadingId != null) return
        val todo = regions.filter { it.id !in _state.value.routingInstalledIds }
        if (todo.isEmpty()) return
        regionQueue.clear()
        regionQueue.addAll(todo.drop(1))
        _state.update { it.copy(regionQueueLeft = regionQueue.size, regionQueueTotal = todo.size) }
        downloadRoutingGraph(todo.first())
    }

    private fun startNextQueuedRegion() {
        val next = if (regionCancel.get()) null else regionQueue.removeFirstOrNull()
        if (next == null) {
            regionQueue.clear()
            _state.update { it.copy(regionQueueLeft = 0, regionQueueTotal = 0) }
            return
        }
        _state.update { it.copy(regionQueueLeft = regionQueue.size) }
        downloadRoutingGraph(next)
    }
    fun cancelUpdateDownload() = updateCancel.set(true)

    // The map-area tile download is MapLibre's own machinery, so its cancel is region-based, not
    // flag-based: detach the observer (no stray onDone), stop, delete the partial region.
    @Volatile private var areaRegion: org.maplibre.android.offline.OfflineRegion? = null

    fun cancelAreaDownload() {
        val r = areaRegion ?: return
        areaRegion = null
        runCatching { r.setObserver(null) }
        runCatching { r.setDownloadState(org.maplibre.android.offline.OfflineRegion.STATE_INACTIVE) }
        runCatching {
            r.delete(object : org.maplibre.android.offline.OfflineRegion.OfflineRegionDeleteCallback {
                override fun onDelete() {}
                override fun onError(error: String) {}
            })
        }
        app.vela.download.DownloadService.end(appContext, appContext.getString(R.string.download_label_map_data))
        _state.update { it.copy(areaDownloadPct = null) }
    }

    fun downloadUpdate() {
        val info = _state.value.updateInfo ?: return
        if (_state.value.updateDownloadPct != null) return // already downloading
        updateCancel.set(false)
        _state.update { it.copy(updateDownloadPct = 0) }
        downloadLaunch(appContext.getString(R.string.download_label_update)) {
            val apk = selfUpdater.download(info, active = { !updateCancel.get() }) { pct ->
                _state.update { it.copy(updateDownloadPct = pct) }
            }
            _state.update { it.copy(updateDownloadPct = null) }
            if (apk != null) {
                // Installing here takes over the install source, and on a phone set up for the car
                // that is what the head unit keys on - so ask instead of quietly breaking it.
                if (app.vela.update.InstallSource.setForCar(appContext)) {
                    _state.update { it.copy(updateApkPending = apk) }
                } else {
                    selfUpdater.install(apk)
                }
            } else if (!updateCancel.get()) { // canceled = quiet
                showStatus(appContext.getString(app.vela.R.string.update_download_failed))
            }
        }
    }

    /** Install the held-back update anyway; the car will stop listing Vela until it is installed
     *  again the way it was the first time. */
    fun installPendingUpdate() {
        val apk = _state.value.updateApkPending ?: return
        _state.update { it.copy(updateApkPending = null, updateInfo = null) }
        selfUpdater.install(apk)
    }

    /** Hand the held-back APK out as a file, which is what AAEnabler and its siblings take. The
     *  card stays: nothing is installed until the user comes back through that tool. */
    fun sharePendingUpdate() {
        val apk = _state.value.updateApkPending ?: return
        _state.update { it.copy(updateApkPending = null) }
        runCatching { app.vela.update.InstallSource.shareApk(appContext, apk) }
    }

    fun dismissPendingUpdate() {
        _state.update { it.copy(updateApkPending = null) }
    }

    /** "Not now": hide the card and stay quiet about THIS version (a newer one re-offers). */
    fun dismissUpdate() {
        _state.value.updateInfo?.let {
            settingsPrefs.edit().putInt("update_dismissed_code", it.versionCode).apply()
        }
        _state.update { it.copy(updateInfo = null, updateDownloadPct = null) }
    }

    /** Record an opened place so the search page can offer one-tap return to it. */
    private fun rememberRecentPlace(sp: SavedPlace) {
        // A business that hides its address would come back from the recents at Google's stand-in point.
        if (app.vela.core.search.UnlocatedPlaces.has(sp.featureId)) return
        recentPlaceStore.add(sp)
        _state.update { it.copy(recentPlaces = recentPlaceStore.recent()) }
    }

    // --- Home / Work shortcuts -------------------------------------------------

    /** Arm "pick a place to pin as Home/Work"; the next selected place is consumed
     *  by [consumeAssign] instead of opening its sheet. */
    fun beginAssignShortcut(kind: ShortcutKind) =
        _state.update { it.copy(assigningShortcut = kind, selected = null) }

    fun cancelAssign() = _state.update { it.copy(assigningShortcut = null) }

    /** Whether [p], picked as Home or Work, is an address rather than a listing. A search result
     *  says so itself (no category, rating or reviews). A row from a list never carries those, so
     *  for one of them it goes by the entry: a house number in a name its address lacks. */
    private fun isAddressPick(p: Place): Boolean {
        if (p.isListing()) return false
        val entry = listStore.lists().asSequence().flatMap { it.places.asSequence() }.firstOrNull { it.matches(p.id, p.featureId) } ?: return true
        val street = entry.name.trim()
        return street.any { it.isDigit() } && entry.address?.contains(street, ignoreCase = true) != true
    }

    /** If a shortcut is being assigned, store [sp] in it and return true (handled). */
    private fun consumeAssign(sp: SavedPlace): Boolean {
        val kind = _state.value.assigningShortcut ?: return false
        shortcutStore.set(kind, sp.copy(address = sp.addressKeepingStreet(), streetKept = sp.streetKept || sp.isPoint)) // the chip shows the label, so the street goes in the address (issue 736)
        _state.update {
            it.copy(
                assigningShortcut = null, selected = null, suggestions = emptyList(), querySuggestions = emptyList(), localSuggestions = emptyList(),
                results = emptyList(), query = "",
                home = shortcutStore.get(ShortcutKind.HOME), work = shortcutStore.get(ShortcutKind.WORK),
                status = appContext.getString(R.string.mapvm_shortcut_set, kind.label, sp.name),
            )
        }
        return true
    }

    /** Open the place pinned to [kind] (like tapping a saved place). */
    /** The Home or Work chip. A BARE place under the shortcut's own name, the way the typed
     *  "home" opens it: selectSaved enriched it by searching its address, which dressed Home as
     *  the business at that address, and a stop picked from the chip was named for that
     *  business. As a stop, an origin or a destination it now reads "Home". */
    fun openShortcut(kind: ShortcutKind) {
        val sp = _state.value.let { if (kind == ShortcutKind.HOME) it.home else it.work } ?: return
        val label = appContext.getString(if (kind == ShortcutKind.HOME) R.string.shortcut_home else R.string.shortcut_work)
        // The contact path: the same pickers and stop branches, and no lookup. The plain path
        // searched "Home <address>" to fill the sheet, which sends the address out and can bring
        // back a business's phone and hours under the name Home.
        selectContactPlace(Place(id = sp.id, name = label, location = sp.location, address = sp.address))
    }

    fun clearShortcut(kind: ShortcutKind) {
        shortcutStore.set(kind, null)
        _state.update {
            it.copy(home = shortcutStore.get(ShortcutKind.HOME), work = shortcutStore.get(ShortcutKind.WORK))
        }
    }

    /** Pin the currently-open place straight to Home/Work from its sheet. */
    fun setSelectedAsShortcut(kind: ShortcutKind) {
        val p = _state.value.selected ?: return
        pinSavedAs(SavedPlace.of(p).copy(bare = !p.isListing()), kind)
    }

    /** Pin an already-saved place straight to Home/Work (no assign hop needed). */
    fun pinSavedAs(sp: SavedPlace, kind: ShortcutKind) {
        shortcutStore.set(kind, sp.copy(address = sp.addressKeepingStreet(), streetKept = sp.streetKept || sp.isPoint))
        _state.update {
            it.copy(
                home = shortcutStore.get(ShortcutKind.HOME), work = shortcutStore.get(ShortcutKind.WORK),
                status = appContext.getString(R.string.mapvm_shortcut_set, kind.label, sp.name),
            )
        }
    }

    /** Remove a place from the saved list (toggle removes an existing entry). */
    fun removeSaved(sp: SavedPlace) {
        savedStore.toggle(sp)
        _state.update { it.copy(saved = savedStore.saved()) }
    }

    /** Rename a place from its sheet (issues #434 and 736): the saved record when it is saved, and
     *  its entry in every list that holds it. The open sheet follows. */
    fun renamePlace(p: Place, name: String) {
        val trimmed = name.trim()
        if (trimmed.isEmpty()) return
        // An address saved from a search has its street as the name and only the locality as
        // the address (the parser takes the name off the front): the rename moves the street into
        // the address so the row, Copy and Share keep it (issue 736), once. Whether the place is
        // such a point is read off the stored record, never off [p]: a Place built from a list or
        // a recents row carries no listing fields, and reading it as a point put a listing's
        // name in front of its address at every rename.
        val rec = savedStore.saved().firstOrNull { it.id == p.id }
        val entry = if (rec == null) listStore.lists().asSequence().flatMap { it.places.asSequence() }.firstOrNull { it.matches(p.id, p.featureId) } else null
        val kept: String? = when {
            rec != null -> rec.addressKeepingStreet()
            entry != null -> {
                // A list-only entry has no point mark: a street with a house number as the name,
                // not yet in the address, is the address saved from a search.
                val street = entry.name.trim()
                val rest = entry.address?.trim()?.ifBlank { null }
                if (rest != null && street.any { it.isDigit() } && !rest.contains(street, ignoreCase = true)) "$street, $rest" else entry.address
            }
            else -> p.address
        }
        rec?.let {
            // A pin or an address keeps the new name as its name (bare: opening it never searches
            // the name); a starred listing keeps its lookups.
            if (it.isPoint) savedStore.setBare(p.id, true)
            savedStore.rename(p.id, trimmed, kept)
        }
        val lists = listStore.rename(p.id, trimmed, p.featureId, kept)
        _state.update {
            it.copy(
                saved = savedStore.saved(), lists = lists,
                results = refreshedOpenList(it, lists) ?: it.results,
                selected = it.selected?.let { s -> if (s.id == p.id) s.copy(name = trimmed, address = kept ?: s.address) else s },
            )
        }
        // The search page's own rows (a snapshot per keystroke) show the new name at once too.
        val q = _state.value.query.trim()
        if (q.length >= 2 && _state.value.localSuggestions.isNotEmpty()) _state.update { it.copy(localSuggestions = localMatches(q)) }
    }

    /** Rename a saved place (issue #434). The open sheet follows if it is showing that place. */
    fun renameSaved(sp: SavedPlace, name: String) {
        if (!savedStore.rename(sp.id, name)) return
        val trimmed = name.trim()
        _state.update {
            it.copy(
                saved = savedStore.saved(),
                selected = it.selected?.let { p -> if (p.id == sp.id) p.copy(name = trimmed) else p },
            )
        }
    }

    fun toggleSave() {
        val p = _state.value.selected ?: return
        // The star already on the open place, under the label's id when the tap resolved after it
        // was put on (sheetAlias): a second tap takes that one off instead of adding another.
        val held = _state.value.savedForSheet()
        // A pin or an address is kept as a label on its point; reopening it never looks up a listing.
        // A map label starred before its listing loaded gets the same mark, and is told apart by
        // its id (SavedPlace.awaitsListing): that one is looked up when it is next opened online.
        savedStore.toggle(held ?: SavedPlace.of(p).copy(bare = !p.isListing()))
        _state.update { it.copy(saved = savedStore.saved()) }
    }

    fun selectSaved(sp: SavedPlace) {
        if (consumeAssign(sp)) return
        // Starred from a suggestion or a list row before its details loaded: kept as a point, but
        // it carries its Google id, so it opens as that listing (selectPlace looks it up by the
        // id), and the mark comes off when its details land.
        if (sp.listingAwaitingDetails) { selectPlace(sp.toPlace()); return }
        // A contact's address from history opens as it was saved: the person's name and the address.
        // So does a saved pin or address (discussion #681): searching "505 2nd Street" on its own
        // point found a business in the same building and opened that under the saved row.
        if (sp.isPoint) {
            val point = sp.toPlace()
            val opens = _state.value.let { !it.pickingStop && !it.pickingDest && !it.pickingOrigin && !it.navigating }
            selectContactPlace(point)
            // Starred from a map label before its listing was known: looked up now that it is open.
            if (opens && sp.awaitsListing) relinkKept(point, detailsOnMiss = false)
            // A pin or an address stays itself, and the businesses at that spot go under "Also at
            // this location", so a saved address that has become a shop still leads to its page.
            else if (opens) listingsAtPoint(point)
            return
        }
        val base = Place(id = sp.id, name = sp.name, location = sp.location)
        if (_state.value.pickingStop) { addStop(base); return }
        if (_state.value.pickingDest) { setDirectionsDestination(base); return }
        if (_state.value.pickingOrigin) { setDirectionsOrigin(base); return }
        routeJob?.cancel()
        _state.update {
            it.copy(
                selected = base, center = base.location, placesHere = emptyList(), reviews = emptyList(),
                reviewsLoading = false, reviewsFound = 0, photosLoading = false, loadingDetails = false,
                stopDepartures = null, stopDeparturesLoading = false, stopDeparturesFor = null,
                // Same cohesion rule as selectPlace: a new destination closes the old chooser.
                directionsOpen = false, routes = emptyList(), activeRoute = null,
                transit = emptyList(), transitLoading = false, showSteps = false,
            )
        }
        rememberRecentPlace(sp)
        _state.value.selected?.let { showViewedCopy(it) } // offline: the copy kept from its last online visit
        // A saved place has no feature id, so it used to open with no photos/reviews.
        // Enrich it via a search (like a POI tap) to pull them; keep the saved id so
        // the star stays filled.
        viewModelScope.launch {
            // The listing has to BE this place: the same name, close by. The nearest hit for the
            // name used to be taken whatever it was called and however far, so a contact's address
            // kept under the contact's name (or a labeled pin) opened a business in the same part
            // of town.
            val full = runCatching {
                dataSource.search(sp.name, sp.location).places
                    .filter {
                        val d = it.location.distanceTo(sp.location)
                        // On the saved point itself the name may differ (a saved place can be renamed).
                        d <= SAVED_ENRICH_SAME_SPOT_M || (d <= SAVED_ENRICH_MAX_M && app.vela.core.util.PlaceNames.agree(it.name, sp.name))
                    }
                    .minByOrNull { it.location.distanceTo(sp.location) }
            }.getOrNull()
            if (full == null && sp.address != null && _state.value.selected?.id == sp.id) {
                _state.update { st -> if (st.selected?.id == sp.id && st.selected.address.isNullOrBlank()) st.copy(selected = st.selected.copy(address = sp.address)) else st }
            }
            if (full != null && _state.value.selected?.id == sp.id) {
                // A name of your own stays on the sheet; the listing's fills in when they agree.
                val enriched = fromHere(full.copy(id = sp.id, name = if (app.vela.core.util.PlaceNames.agree(full.name, sp.name)) full.name else sp.name))
                _state.update { it.copy(selected = enriched) }
                requestReviews(enriched)
                fetchPhotos(enriched)
                // The enriched place now has an address, so the WebView detail fetch can
                // do its specific name+address query — without this, popular times +
                // editorial/owner never loaded for saved/recent places (only via search).
                // (It searches by name, so not under a name of your own.)
                if (enriched.name == full.name) fetchPlaceDetails(enriched)
                fetchStopDepartures(enriched) // a saved/recent transit stop shows its board too
            }
        }
    }

    // Bias to what the user is LOOKING at (the panned viewport), Google-style — so searching after
    // panning to another area returns results THERE, not back at your GPS location. Falls back to GPS
    // before the map has settled a center.
    fun search() {
        val q = _state.value.query.trim()
        val near = plausibleBias(mapCenter) ?: plausibleBias(_state.value.myLocation)
        if (handleQueryIntent(q, near)) return
        runSearch(q, near, kindOpenNow = true)
    }

    // ---- Query intents (discussion #365, 2026-09-13) ------------------------------------------
    // Typed or spoken, "take me home", "Davis to San Francisco", "nearest pharmacy" and "what is
    // my ETA" are ACTIONS, not search strings. `QueryIntents` (:core, per app language, English as
    // the fallback) reads the shape; anything it does not recognize runs as a plain search, so a
    // business called "Home Depot" still searches. Rule-based and on-device: no server, no model.

    /** One-shot: the next search result set opens the route chooser on its top hit. */
    @Volatile private var openDirectionsOnResult = false

    /** True when [q] was an intent and has been acted on; false = run it as a search. */
    private fun handleQueryIntent(q: String, near: LatLng?): Boolean {
        val lang = app.vela.ui.AppLocale.effective().language
        val intent = app.vela.core.search.QueryIntents.parse(q, lang) ?: return false
        diag.record("search", "intent ${intent::class.simpleName} for \"$q\" ($lang)")
        when (intent) {
            is app.vela.core.search.QueryIntent.Home -> {
                val home = _state.value.home ?: run { showStatus(appContext.getString(R.string.intent_home_unset)); return true }
                _state.update { it.copy(query = q, suggestions = emptyList(), querySuggestions = emptyList(), localSuggestions = emptyList()) }
                // A BARE place under the shortcut's own name, with no lookup, as the chip opens it:
                // a lookup searches "Home <address>" on Google and can dress Home as a business.
                selectPlace(Place(id = home.id, name = appContext.getString(R.string.shortcut_home), location = home.location, address = home.address), lookup = false); routeToSelected()
            }
            is app.vela.core.search.QueryIntent.Work -> {
                val work = _state.value.work ?: run { showStatus(appContext.getString(R.string.intent_work_unset)); return true }
                _state.update { it.copy(query = q, suggestions = emptyList(), querySuggestions = emptyList(), localSuggestions = emptyList()) }
                selectPlace(Place(id = work.id, name = appContext.getString(R.string.shortcut_work), location = work.location, address = work.address), lookup = false); routeToSelected()
            }
            is app.vela.core.search.QueryIntent.NavigateTo -> {
                openDirectionsOnResult = true
                _state.update { it.copy(query = intent.query) }
                runSearch(intent.query, near)
            }
            is app.vela.core.search.QueryIntent.Search -> {
                _state.update { it.copy(query = intent.query) }
                runSearch(intent.query, near, kindOpenNow = true)
            }
            is app.vela.core.search.QueryIntent.Route -> routeBetween(intent.from, intent.to, near)
            is app.vela.core.search.QueryIntent.Eta -> {
                val s = _state.value
                if (s.navigating && s.nav.remainingDuration > 0.0) {
                    showStatus(appContext.getString(R.string.intent_eta_reply, formatDuration(s.nav.remainingDuration)))
                    // Spoken in words: the voice read the card's "6 h 16 min" letter by letter.
                    voice.speak(appContext.getString(R.string.intent_eta_reply, spokenDuration(s.nav.remainingDuration)), interrupt = true)
                } else showStatus(appContext.getString(R.string.intent_eta_not_navigating))
            }
        }
        return true
    }

    /** "A to B": the destination becomes the selected place with the chooser open, then the
     *  origin is geocoded and set as a custom From (which re-routes). Best-effort; a miss on
     *  either end says so instead of silently routing from the wrong place. */
    private fun routeBetween(from: String, to: String, near: LatLng?) {
        _state.update { it.copy(query = "$from → $to", searching = true, suggestions = emptyList(), querySuggestions = emptyList(), localSuggestions = emptyList()) }
        viewModelScope.launch {
            val bias = rankBias(near)
            // GUARD: a name that merely contains "to" ("Road to Hana", "Flights to Denver") is a
            // place, not a trip. If the whole phrase matches a real listing by name, show the
            // plain results instead of routing between its halves.
            val whole = runCatching { dataSource.search("$from to $to", near, rankFrom = bias).places }.getOrDefault(emptyList())
            if (whole.any { it.name.contains("$from to $to", ignoreCase = true) }) {
                _state.update { it.copy(query = "$from to $to", results = whole, searching = false, resultsCollapsed = false, selected = null) }
                return@launch
            }
            // A route ENDPOINT is usually a town or an address, not the nearest business whose
            // name contains the word (on-device test: "Davis" picked "Davis Built Homes" next to
            // the phone). Prefer an exact name match, then a result with no rating (a locality or
            // an address), then whatever ranked first.
            // ...and among equally exact matches, the NEAREST to the other end of the trip. A
            // province and its capital share a name ("Montréal à Québec" drove to the label point
            // of the province, hundreds of km past the city, discussion #365), and the label point
            // of a region is not a place anyone drives to.
            fun endpoint(q: String, places: List<Place>, anchor: LatLng?): Place? {
                val exact = places.filter { it.name.equals(q, ignoreCase = true) }
                if (exact.isNotEmpty()) {
                    return if (anchor == null) exact.first() else exact.minByOrNull { anchor.distanceTo(it.location) }
                }
                return places.firstOrNull { it.rating == null && it.category == null } ?: places.firstOrNull()
            }
            // The ORIGIN is resolved first so it can anchor the destination: with the start known,
            // Google ranks the destination around it too, which is what a person means by "A to B".
            val origin = runCatching { endpoint(from, dataSource.search(from, near, rankFrom = bias).places, bias ?: near) }.getOrNull()
            val destNear = origin?.location ?: near
            val dest = runCatching { endpoint(to, dataSource.search(to, destNear, rankFrom = origin?.location ?: bias).places, origin?.location) }.getOrNull()
            if (dest == null) { _state.update { it.copy(searching = false) }; showStatus(appContext.getString(R.string.intent_place_not_found, to)); return@launch }
            _state.update { it.copy(searching = false) }
            selectPlace(dest)
            routeToSelected()
            if (origin != null) setDirectionsOrigin(origin)
            else showStatus(appContext.getString(R.string.intent_place_not_found, from))
        }
    }

    /** Rank results from the USER when they are searching where they are (within ~50 km of the
     *  viewport), else from the viewport center. Fixes the "results ordered around some weird
     *  point" feel: the viewport stays the SEARCH AREA, but the order no longer reshuffles around
     *  wherever the screen happens to be centered. The distances it measures are what a card shows
     *  only without a live fix ([shownFromYou]). */
    private fun rankBias(near: LatLng?): LatLng? {
        val me = plausibleBias(_state.value.myLocation) ?: return null
        return me.takeIf { near == null || it.distanceTo(near) < 50_000.0 }
    }

    /** Autocomplete rows near the user whose name starts with [term], when [near] is far from the
     *  user and none of [far] does. One extra suggest request, only in that case. */
    private suspend fun homeSuggestions(term: String, near: LatLng?, far: List<Place>): List<Place> {
        val me = plausibleBias(_state.value.myLocation) ?: return emptyList()
        if (near == null || me.distanceTo(near) < 50_000.0) return emptyList()
        val t = app.vela.core.util.PlaceNames.normalized(term)
        if (t.length < 4 || app.vela.core.data.OfflineAddressStore.looksLikeAddress(term)) return emptyList()
        fun starts(p: Place) = app.vela.core.util.PlaceNames.normalized(p.name).startsWith(t)
        if (far.any(::starts)) return emptyList()
        val home = runCatching { dataSource.suggest(term, me, 20_000.0) }.getOrNull()?.places.orEmpty()
        return home.filter(::starts).take(3)
    }

    /** Places near the user whose name matches [q] (exact or generic-word variant), when the search
     *  window [near] is far from the user and none of [far] already matches. Empty otherwise, so
     *  it costs one extra request only in that case. */
    private suspend fun homeNameHits(q: String, near: LatLng?, far: List<Place>): List<Place> {
        val me = plausibleBias(_state.value.myLocation) ?: return emptyList()
        if (near == null || me.distanceTo(near) < 50_000.0) return emptyList()
        val query = q.trim()
        if (query.length < 4 || app.vela.core.data.OfflineAddressStore.looksLikeAddress(query)) return emptyList()
        // The whole catalog: a chip switched off the rows is still a category when typed.
        if (app.vela.ui.QuickCategories.isChipQuery(query)) return emptyList()
        // The Open now default's wording is only ever a kind of place's (#1027).
        if (_state.value.openNowAuto?.let { openNowAsked(it) == query } == true) return emptyList()
        fun named(p: Place) = app.vela.core.util.PlaceNames.match(p.name, query).let {
            it == app.vela.core.util.PlaceNames.Match.EXACT || it == app.vela.core.util.PlaceNames.Match.VARIANT
        }
        if (far.any(::named)) return emptyList()
        val home = runCatching { withContext(Dispatchers.IO) { dataSource.searchOnce(query, me) } }.getOrDefault(emptyList())
        // "Near you" has to mean it: a same-named place 66 miles off, permanently closed, replaced
        // the results once (2026-10-04).
        return home.filter { named(it) && !it.permanentlyClosed && it.location.distanceTo(me) <= HOME_NAME_MAX_M }
            .sortedBy { it.location.distanceTo(me) }.take(5)
    }

    /** Re-run the current query biased to the area the user has panned to. */
    /**
     * The results list's "Open now" chip, on or off. The chip's own filter only thins the 60 or
     * so results already fetched, and late at night nearly all of those are closed: three left
     * of sixty, one of them miles away, with open places nearby. So turning it on asks Google
     * for the same search with "open now" added, which it answers with open places, and turning
     * it off asks for the plain search again. The search box keeps the user's words and the
     * reworded search stays out of the recents. Nothing is asked for a saved or imported list,
     * offline, or with Google off: there the chip filters what is shown, as before.
     */
    fun searchOpenNow(on: Boolean) {
        // Off is off for this search, also where the chip only filters (#1027).
        if (!on && _state.value.openNowAuto != null) _state.update { it.copy(openNowAuto = null) }
        val s = _state.value
        val base = openNowBase ?: s.query.trim()
        if (base.isEmpty() || googleOff() || app.vela.core.data.google.SearchRefusal.held() || s.openListId != null || s.pendingImport != null || s.navigating || s.results.isEmpty()) return
        if (MapLinkParser.parseBareCoordinate(base) != null || MapLinkParser.isMapsUrl(base) || MapLinkParser.isShareLink(base)) return
        // The same spot the search it narrows was made around (#916). The map center moved when
        // the results were framed, and searching there again lost the nearest places. "Search this
        // area" makes a new search, so a moved view is taken through that.
        val near = moreSearch?.takeIf { it.first.startsWith(base) || it.first == openNowAsked(base) }?.second?.let { plausibleBias(it) }
            ?: plausibleBias(mapCenter) ?: plausibleBias(s.myLocation)
        // On by hand marks the list as the setting does: "Search this area" keeps Open now, and
        // the chip is still on when the list comes back after a place is opened.
        if (on && s.openNowAuto != base) _state.update { it.copy(openNowAuto = base) }
        // "Include places opening soon" (#1027): the chip filters the plain answer the list holds,
        // and Google's open now answer joins it only when too few of its places pass, once per
        // search. Its places follow the list, which keeps its order: this list can be a name's.
        if (app.vela.ui.OpenNowDefault.soonMinutes() > 0 && openNowBase == null) {
            val plain = moreSearch?.takeIf { it.first == base }
            if (on && plain != null && isOnline() && soonAsked != (base to near) && openSoonFew(s.results)) {
                val view = narrowedTo
                searchJob?.cancel()
                searchJob = viewModelScope.launch {
                    val have = _state.value.results
                    _state.update { it.copy(searching = true) }
                    val joined = openSoonJoin(base, near, plain.third, have, spread = app.vela.core.search.SearchKind.isKindQuery(base)) { extra ->
                        app.vela.core.search.OpenSoon.join(have, extra, view, rank = false)
                    }
                    // A list that changed meanwhile ("More results") is left as it is, and the memo
                    // goes with the dropped merge so a later toggle can top that list up.
                    var dropped = false
                    _state.update {
                        dropped = it.results !== have
                        it.copy(searching = false, results = if (!dropped) shownFromYou(it, joined.places) else it.results)
                    }
                    if (dropped) soonAsked = null
                }
            }
            return
        }
        if (on) {
            // Set first: the search reads it to know it asks the open now words.
            openNowBase = base
            // The words after what is wanted, as the setting asks them, so "pizza near sacramento"
            // still looks the town up alone.
            runSearch(openNowAsked(base), near, remember = false)
        } else if (openNowBase != null) {
            openNowBase = null
            runSearch(base, near, remember = false)
        }
    }
    /** The user's search while the list shows the "open now" wording of it, else null. */
    private var openNowBase: String? = null
    init { app.vela.ui.SearchActions.openNow = ::searchOpenNow }

    /** The words the "Open now on by default" setting asks for [q] (#1027). */
    private fun openNowAsked(q: String): String =
        app.vela.core.search.SearchKind.withOpenNow(q, appContext.getString(R.string.search_open_now_phrase))

    /**
     * Whether a search of the user's own starts with Open now on: Settings > Search "Open now on
     * by default" is on and [q] asks for a kind of place (`SearchKind.isKindQuery`). Only where the
     * chip would ask Google again (online, Google on, no drive), and not for a "Navigate to"
     * whose top hit opens directions.
     */
    private fun startsOpenNow(q: String): Boolean =
        app.vela.ui.OpenNowDefault.on.value && asksOpenNow() && app.vela.core.search.SearchKind.isKindQuery(q)

    /** Whether a search can ask Google's open now answer: online, Google on and not refusing, no
     *  drive, and not a "Navigate to" whose top hit opens directions. */
    private fun asksOpenNow(): Boolean =
        !googleOff() && !app.vela.core.data.google.SearchRefusal.held() && isOnline() && !_state.value.navigating && !openDirectionsOnResult

    /** Whether fewer of [places] than `openSoonFew` pass the Open now filter with "Include places
     *  opening soon" on (`OpenSoon.keeps`). */
    private fun openSoonFew(places: List<Place>): Boolean {
        val now = java.time.LocalDateTime.now()
        val w = app.vela.ui.OpenNowDefault.soonMinutes()
        return places.count { app.vela.core.search.OpenSoon.keeps(it, now, w) } < app.vela.ui.OpenNowDefault.fewBelow()
    }

    /** [places] for the Open now filter with "Include places opening soon" on, and how many pass. */
    private class SoonJoin(val places: List<Place>, val kept: Int)

    /**
     * "Include places opening soon" (#1027) over [listed], what the list shows for Google's plain
     * answer to [base]: the chip filters it, counting a place that opens within the window. When
     * fewer than `openSoonFew` of its places pass (late at night most are closed), Google's open
     * now answer (the words the chip asks without the setting) is asked once for this search and
     * point ([soonAsked]) and [merge] joins it (`OpenSoon.join`). A failed or refused second
     * search leaves [listed] as it was.
     */
    private suspend fun openSoonJoin(base: String, near: LatLng?, spanM: Double?, listed: List<Place>, spread: Boolean, merge: (List<Place>) -> List<Place>): SoonJoin {
        val now = java.time.LocalDateTime.now()
        val w = app.vela.ui.OpenNowDefault.soonMinutes()
        fun kept(list: List<Place>) = list.count { app.vela.core.search.OpenSoon.keeps(it, now, w) }
        val have = kept(listed)
        if (have >= app.vela.ui.OpenNowDefault.fewBelow() || soonAsked == (base to near)) return SoonJoin(listed, have)
        val extra = try {
            dataSource.search(openNowAsked(base), near, spanM, rankFrom = rankBias(near)).places
                .also { soonAsked = base to near }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            emptyList()
        }
        var merged = if (extra.isEmpty()) listed else merge(extra)
        // Still short: the open now words around the view too, for a kind of place ([spreadOpenNow]).
        if (spread && soonAsked == (base to near) && openSpreadWanted(merged)) {
            val around = spreadOpenNow(openNowAsked(base), near, viewport, spanM)
            if (around.isNotEmpty()) merged = merge(extra + around)
        }
        val joined = kept(merged)
        // Counts only: how many of the plain answer passed, and what the open now answer added.
        android.util.Log.i("VelaSearch", "open soon: $have of ${listed.size} pass, open now added ${merged.size - listed.size}, $joined pass")
        return SoonJoin(merged, joined)
    }
    /** The search and point whose open now answer a list already joined ([openSoonJoin]); a new
     *  answer published clears it. */
    private var soonAsked: Pair<String, LatLng?>? = null

    /** Whether fewer of [places] than `openSpreadFew` pass the Open now filter (with "Include places
     *  opening soon", its window counts), so Google's open now answer is asked around the view. */
    private fun openSpreadWanted(places: List<Place>): Boolean {
        val now = java.time.LocalDateTime.now()
        val w = app.vela.ui.OpenNowDefault.soonMinutes()
        val few = app.vela.ui.AppTune.value("openSpreadFew", 10.0).toInt().coerceIn(1, 60)
        return places.count { app.vela.core.search.OpenSoon.keeps(it, now, w) } < few
    }

    /**
     * The open now [words] asked again around [near] (`OpenNowSpread`): one page at each of up to
     * `openSpreadCells` spots on a grid of `openSpreadCellKm` cells inside [view], three at a
     * time, ranked from where the search ranks. Google's open now answer is the open places among
     * its best 60 or so for the window, and those sit near the window's middle, so late at night
     * open places a few kilometers out were never in it. A spot that fails or is refused adds
     * nothing. The grid covers [view] and the window [spanM] tall the search was asked over
     * (`OpenNowSpread.area`). Empty when there is no other spot inside, or the dial is 0.
     */
    private suspend fun spreadOpenNow(words: String, near: LatLng?, view: DoubleArray?, spanM: Double?): List<Place> {
        val at = near ?: return emptyList()
        val max = app.vela.ui.AppTune.value("openSpreadCells", 8.0).toInt().coerceIn(0, 12)
        val cellM = app.vela.ui.AppTune.value("openSpreadCellKm", 10.0).coerceIn(2.0, 50.0) * 1000
        val area = app.vela.core.search.OpenNowSpread.area(view, at, spanM)
        val cells = app.vela.core.search.OpenNowSpread.cells(area, at, cellM, max)
        if (cells.isEmpty()) {
            // Sizes only.
            android.util.Log.i("VelaSearch", "open now spread: no spot (view ${view != null}, window ${spanM?.div(1000)?.toInt()} km, area ${area?.let { (it[2] - it[0]) * 111 }?.toInt()} km tall)")
            return emptyList()
        }
        val rank = rankBias(at)
        val gate = kotlinx.coroutines.sync.Semaphore(3)
        val got = kotlinx.coroutines.coroutineScope {
            cells.map { c ->
                async {
                    gate.withPermit {
                        try {
                            dataSource.searchMore(words, c.center, c.spanM, rank, fromPage = 0, pages = 1)
                        } catch (e: kotlinx.coroutines.CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            emptyList()
                        }
                    }
                }
            }.awaitAll()
        }
        val places = app.vela.core.data.CategoryFilter.applyIfEnabled(got.flatten().distinctBy { it.featureId ?: it.id })
        // Counts only.
        android.util.Log.i("VelaSearch", "open now spread: ${cells.size} spots of ${(cells.first().spanM / 1000).toInt()} km, ${got.count { it.isNotEmpty() }} answered, ${places.size} places")
        return places
    }
    /** The view the list a search published was narrowed to ("Search this area"), else null. */
    private var narrowedTo: DoubleArray? = null

    fun searchThisArea() {
        val here = plausibleBias(mapCenter)
        // The results are narrowed to this view (AreaNarrow), and the camera's remembered center
        // becomes this view's: with the old one the map flew back to where the first search was
        // made before moving to the new results (issue #670). It is the camera's own target at
        // the view's own zoom, so the map stays put: a new center flies at the browse zoom, and
        // the view jumped to street level while the search ran (#891).
        narrowToView = viewport?.copyOf(4)
        narrowAskedMs = android.os.SystemClock.elapsedRealtime()
        val zoom = viewport?.getOrNull(4)
        val target = idleTarget ?: here
        if (here != null) _state.update { it.copy(center = target, centerZoom = zoom) }
        // A list a pan minimized stays down until this search answers (#891): opened at once,
        // with the old results still in it, the map framed the old area first and then the new.
        // A list with Open now on, by the default or by hand, keeps it in the new area (#1027).
        runSearch(_state.value.query.trim(), here, expand = false, keepOpenNow = _state.value.openNowAuto != null)
        val job = searchJob
        viewModelScope.launch {
            job?.join()
            if (searchJob === job) _state.update {
                // The zoom was for that one move; a later fly to a new center takes its own.
                it.copy(resultsCollapsed = false, centerZoom = if (it.center == target && it.centerZoom == zoom) null else it.centerZoom)
            }
        }
    }
    /** Set by [searchThisArea] for the one search it starts: the view to keep the results to. */
    private var narrowToView: DoubleArray? = null
    /** The camera's target after the last pan (the viewport's middle differs under a sheet or tilt). */
    private var idleTarget: LatLng? = null
    private var narrowAskedMs = 0L

    // "More results" (2026-09-13): the search fetches three pages; this pulls the next three of
    // the SAME request (query, window, ranking point) and appends what is new. The row disappears
    // when a pull adds fewer than a handful, or when the query changes.
    private var moreSearch: Triple<String, LatLng?, Double?>? = null
    private var moreFromPage = 3
    private var moreJob: Job? = null
    private var branchFocus: Place? = null
    private var branchStripped = false
    fun loadMoreResults() {
        val (q, near, spanM) = moreSearch ?: return
        val s = _state.value
        val focus = branchFocus
        if (s.resultsBranches && focus != null) {
            if (s.resultsLoadingMore || s.query != q) return
            _state.update { it.copy(resultsLoadingMore = true) }
            moreJob?.cancel()
            moreJob = viewModelScope.launch {
                val merged = runCatching { dataSource.searchBranches(q, focus, _state.value.results, near, spanM, rankBias(near), stripped = branchStripped) }.getOrNull()
                branchFocus = null
                _state.update {
                    if (it.query != q) it.copy(resultsLoadingMore = false)
                    else it.copy(results = merged?.let { m -> shownFromYou(it, m) } ?: it.results, resultsLoadingMore = false, resultsMoreQuery = null, resultsBranches = false, resultsBranchesLoaded = merged != null)
                }
            }
            return
        }
        if (s.resultsLoadingMore || s.resultsMoreQuery != q || s.query != q) return
        _state.update { it.copy(resultsLoadingMore = true) }
        moreJob?.cancel()
        moreJob = viewModelScope.launch {
            val asked = runCatching { dataSource.searchMore(q, near, spanM, rankBias(near), moreFromPage) }
            // Google refusing search: the row stays for a later try and a card says why.
            val refused = asked.exceptionOrNull() is app.vela.core.data.google.GoogleRefusedException
            val got = asked.getOrDefault(emptyList())
            val have = _state.value.results
            val key = { p: Place -> p.featureId ?: "${p.name.lowercase()}|${(p.location.lat * 2000).toInt()}|${(p.location.lng * 2000).toInt()}" }
            val seen = have.map(key).toHashSet()
            val fresh = got.filter { seen.add(key(it)) }
            if (!refused) moreFromPage += 3
            _state.update {
                if (it.query != q) it.copy(resultsLoadingMore = false)
                else it.copy(results = it.results + shownFromYou(it, fresh), resultsLoadingMore = false, resultsMoreQuery = if (fresh.size >= 5 || refused) q else null)
            }
            if (refused && _state.value.query == q) showStatus(appContext.getString(R.string.mapvm_google_refused))
        }
    }

    // A point within ~50 km of 0,0 is MapLibre's virgin camera (a no-GPS device that never got a
    // fix or a fly-to) or a bogus provider fix, open ocean, never a real position. Passing it as
    // search bias skews ranking toward null island; no bias at all lets gl/hl regional ranking win.
    private fun plausibleBias(l: LatLng?): LatLng? =
        l?.takeUnless { kotlin.math.abs(it.lat) < 0.5 && kotlin.math.abs(it.lng) < 0.5 }

    /** [p] with its distance measured from the user, or none without a fix. For a place found by
     *  a lookup centered on the place itself (a tapped icon, a saved place): that lookup's
     *  distance is to its own center, and read "10 ft" on every such place. */
    private fun fromHere(p: Place): Place =
        p.copy(distanceMeters = plausibleBias(_state.value.myLocation)?.distanceTo(p.location))

    /** [places] with the distance their cards show: from the user while the fix is live, wherever
     *  the search ranked from (issue #916). Without a live fix each keeps its search's own. The
     *  order is the search's. */
    private fun shownFromYou(st: MapUiState, places: List<Place>): List<Place> =
        app.vela.core.search.ShownDistance.of(places, app.vela.core.search.ShownDistance.from(st.myLocation, st.myLocationStale))

    /** Map settled after a user pan: offer "Search this area" while results show. */
    fun onCameraIdle(center: LatLng) {
        mapCenter = center
        idleTarget = center
        maybeOfferRouting()
        if (_state.value.results.isNotEmpty() && _state.value.selected == null) {
            _state.update { it.copy(showSearchThisArea = true) }
        }
        warmWebViewsWhenQuiet()
    }

    private var webWarmScheduled = false

    /** Boot the hidden WebViews once, at a quiet moment a few seconds after the map first settles,
     *  and only when the main thread is idle. Chromium's first start is a good half second of
     *  main-thread work plus a sandbox process, and it used to land at the first place tap of a
     *  fresh app, right under the sheet's open animation (the 4a dropped frames "like crazy",
     *  2026-09-14). Searching warms them anyway; this covers the map-tap-first session. */
    private fun warmWebViewsWhenQuiet() {
        if (webWarmScheduled || app.vela.ui.MemoryPressure.lowRam || app.vela.ui.GoogleFree.on.value) return
        webWarmScheduled = true
        viewModelScope.launch {
            // Keep looking for a quiet moment on our own: the first idle often comes with a sheet
            // already up (a geo: link opens straight onto a place), and the map may never move
            // again to hand us another idle. A plain delayed run, not an idle handler: the main
            // looper is rarely idle for long with a live map and a fix a second.
            repeat(12) {
                kotlinx.coroutines.delay(4_000)
                val st = _state.value
                if (!st.navigating && st.selected == null && st.results.isEmpty()) {
                    // ENGINE ONLY (2026-09-22): this used to load google.com and Google Maps in two
                    // hidden views at every launch, ~300 MB of renderer for pages nobody asked for
                    // (and a Google contact carrying the app's package name). The expensive part
                    // for the first tap is Chromium's own start, which a throwaway view pays here;
                    // the Google pages load only when a place actually needs one (2026-09-23).
                    android.util.Log.i("VelaWarm", "webviews: booting the engine at a quiet moment")
                    runCatching { android.webkit.WebView(appContext).destroy() }
                    return@launch
                }
            }
            android.util.Log.i("VelaWarm", "webviews: no quiet moment found, leaving it to the first search")
            webWarmScheduled = false
        }
    }

    /** Track connectivity so the UI can show a quiet offline indicator (no more banner). Seeds now and
     *  updates on every network change; fails safe to "online" so a quirk never falsely grays the app. */
    private var offlineLatchJob: Job? = null

    private var lastValidated: Boolean? = null
    /** The default network allowed whole region files at the last callback: Wi-Fi taking over
     *  from mobile data changes this without the network ever losing its validation. */
    private var lastWholeOk: Boolean? = null
    /** The default network the system last handed the callback. getActiveNetwork() answers null
     *  while the app's network access is BLOCKED (backgrounding, doze, app standby) even though the
     *  phone is online, which latched "offline" and stuck there (user 2026-10-03). */
    @Volatile private var lastDefaultNetwork: android.net.Network? = null
    private var refreshConnectivity: (() -> Unit)? = null

    private fun observeConnectivity() {
        val cm = appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? android.net.ConnectivityManager ?: return
        fun refresh() {
            // Constrained-link check rides the same callback (it already fires on capability
            // changes, which is exactly when a handset falls back to satellite).
            val constrained = app.vela.ui.ConstrainedNetwork.isConstrained(cm)
            if (constrained != _state.value.lowData) {
                app.vela.core.data.LowDataMode.enabled = constrained
                _state.update { it.copy(lowData = constrained) }
            }
            // The SYSTEM's view decides whether to start counting toward offline; Vela's own traffic
            // (NetHealth) decides whether the count ends there. Asking isOnline() here, which says yes
            // on recent traffic, meant a real dropout never started the count at all.
            val off = !systemOnline()
            // A network that starts or stops reaching the internet re-decides the map picture
            // (refreshBasemapArchive treats an unvalidated network as offline).
            val validated = isValidated()
            if (validated != lastValidated) {
                lastValidated = validated
                refreshBasemapArchive()
                if (validated) viewModelScope.launch { delay(AUTO_PATCH_NET_DELAY_MS); maybeAutoPatch("network") }
            }
            // Wi-Fi joining while mobile data stays up: a file left waiting goes now.
            val wholeOk = app.vela.ui.RegionUpdates.allowedNow(appContext).whole
            if (wholeOk != lastWholeOk) {
                val was = lastWholeOk
                lastWholeOk = wholeOk
                if (wholeOk && was == false && validated && settingsPrefs.getBoolean(KEY_AUTO_WHOLE_OWED, false)) {
                    viewModelScope.launch { delay(AUTO_PATCH_NET_DELAY_MS); maybeAutoPatch("wifi") }
                }
            }
            if (!off) {
                // Online applies IMMEDIATELY (and cancels a pending offline latch).
                offlineLatchJob?.cancel()
                val was = _state.value.offline
                _state.update { if (it.offline) it.copy(offline = false) else it }
                // Coming back online re-decides a shallow installed basemap (see refreshBasemapArchive).
                if (was) refreshBasemapArchive()
            } else if (offlineLatchJob?.isActive != true) {
                // DEBOUNCE the offline latch (user 2026-07-18, "thinks it's offline too often"):
                // a WiFi-to-cellular handoff or a doze wake routinely passes through a moment
                // with no active network, and latching instantly flashed the indicator and gated
                // fetches on a device that is actually online. Only call it offline if it is
                // STILL offline ~3 s later.
                offlineLatchJob = viewModelScope.launch {
                    // Held off while Vela's own traffic says online; re-checked when that runs out.
                    delay(maxOf(3_000L, app.vela.core.net.NetHealth.freshForMs()))
                    // Vela's own traffic outranks the system's word: a response in the last 20 s
                    // means the internet is there, whatever getActiveNetwork() says.
                    val stillOff = !systemOnline() && !app.vela.core.net.NetHealth.recentlyOnline()
                    if (stillOff) diag.record("net", "offline: system has no network and nothing answered for ${app.vela.core.net.NetHealth.FRESH_MS / 1000} s")
                    val changed = _state.value.offline != stillOff
                    _state.update { if (it.offline != stillOff) it.copy(offline = stillOff) else it }
                    if (changed) refreshBasemapArchive()
                }
            }
        }
        refresh()
        refreshConnectivity = { refresh() }
        // A drive offline for TRAFFIC_STALE_MS shows its arrival time white; back online, it asks
        // for fresh traffic on the next fix instead of waiting for the next re-check.
        viewModelScope.launch {
            var staleJob: kotlinx.coroutines.Job? = null
            _state.map { it.offline }.distinctUntilChanged().collect { off ->
                navSession.offline = off
                staleJob?.cancel()
                if (off) {
                    staleJob = launch {
                        delay(TRAFFIC_STALE_MS)
                        navSession.trafficStale = true
                        _state.update { it.copy(trafficStale = true) }
                    }
                } else if (navSession.trafficStale) {
                    navSession.trafficStale = false
                    _state.update { it.copy(trafficStale = false) }
                    navSession.onNetworkBack(staleTraffic = true)
                }
            }
        }
        // Any response Vela gets clears a latched offline flag at once.
        app.vela.core.net.NetHealth.onResponse = {
            // A response IS the internet: clear the flag even if the system still says no network.
            if (_state.value.offline) viewModelScope.launch {
                offlineLatchJob?.cancel()
                _state.update { if (it.offline) it.copy(offline = false) else it }
                refreshBasemapArchive()
                refresh()
            }
        }
        // Coming back to the app re-checks: the network may have been blocked while we were away,
        // and unblocking does not always arrive as a callback this app hears.
        (appContext as? android.app.Application)?.registerActivityLifecycleCallbacks(object : android.app.Application.ActivityLifecycleCallbacks {
            override fun onActivityResumed(a: android.app.Activity) { refresh() }
            override fun onActivityCreated(a: android.app.Activity, b: android.os.Bundle?) {}
            override fun onActivityStarted(a: android.app.Activity) {}
            override fun onActivityPaused(a: android.app.Activity) {}
            override fun onActivityStopped(a: android.app.Activity) {}
            override fun onActivitySaveInstanceState(a: android.app.Activity, b: android.os.Bundle) {}
            override fun onActivityDestroyed(a: android.app.Activity) {}
        })
        // Diagnostics breadcrumbs for the link itself (issue #397, 2026-09-15: an export showed
        // both routers empty for four minutes and nothing said whether the phone had a network).
        // No pinging: the system's own default-network callback already says which transport is
        // up and whether it VALIDATED (reached the internet). Recorded only when the summary
        // changes, so a moving car logs handoffs and dropouts, not signal-strength ticks.
        var lastNet = ""
        // Signal and bandwidth ticks keep the network validated: only a connection coming back asks.
        val backEdge = app.vela.core.net.ValidatedEdge()
        fun note(event: String, caps: android.net.NetworkCapabilities?) {
            val summary = if (caps == null) "none" else buildString {
                if (caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_WIFI)) append("wifi ")
                if (caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_CELLULAR)) append("cellular ")
                if (caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_ETHERNET)) append("ethernet ")
                if (caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_VPN)) append("vpn ")
                append(if (caps.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_VALIDATED)) "validated" else "not validated")
                if (!caps.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_NOT_METERED)) append(" metered")
            }
            val line = "$event: $summary"
            if (line != lastNet) { lastNet = line; diag.record("net", line); app.vela.diag.TripNote.add("net: $line") }
            // A working connection again: a drive on a route planned without one asks now.
            val validated = caps != null && caps.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_VALIDATED)
            val blocked = when (event) { "blocked" -> true; "unblocked" -> false; else -> null }
            if (backEdge.back(validated, blocked)) viewModelScope.launch { navSession.onNetworkBack() }
        }
        runCatching {
            cm.registerDefaultNetworkCallback(object : android.net.ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: android.net.Network) { lastDefaultNetwork = network; app.vela.core.net.NetHealth.networkChanged(); note("available", runCatching { cm.getNetworkCapabilities(network) }.getOrNull()); refresh() }
                override fun onLost(network: android.net.Network) {
                    if (lastDefaultNetwork == network) lastDefaultNetwork = null
                    note("lost", null)
                    refresh()
                    // Android can still name the lost network as active while this runs, so the
                    // check above reads online and nothing asks again: Wi-Fi turned off mid-drive
                    // never latched offline. Ask once more when the change has settled.
                    viewModelScope.launch { delay(LOST_RECHECK_MS); refresh() }
                }
                override fun onCapabilitiesChanged(network: android.net.Network, caps: android.net.NetworkCapabilities) { lastDefaultNetwork = network; note("link", caps); refresh() }
                // Blocked and unblocked (doze, standby, background limits): the network did not change,
                // only whether this app may use it. Unhandled, an unblock never cleared "offline".
                override fun onBlockedStatusChanged(network: android.net.Network, blocked: Boolean) { note(if (blocked) "blocked" else "unblocked", runCatching { cm.getNetworkCapabilities(network) }.getOrNull()); refresh() }
            })
        }
    }

    /** Is there a usable internet connection right now? Used to skip the Google scrape when offline (it
     *  would only hang to the socket timeout). Fails OPEN - if the check itself errors, assume online so a
     *  quirk can never block search. */
    /** No usable connection right now: the latched offline flag, or the system saying so. Every
     *  Google-side fetch for a place (listing, reviews, photos, details, boards) checks this first,
     *  so an offline tap shows what is on the phone and never a spinner waiting on a host that
     *  cannot answer (user 2026-09-14). */
    private fun offlineNow(): Boolean = _state.value.offline || !isOnline()

    private var netTick = 0
    private var stillHeld = false // the at-rest sensor is held while the phone guides a drive
    private var etaTick = 0
    private var lastDataNote: String? = null

    /** Which of the drive's data is read from the phone and which is streamed. Counts and
     *  sources only: no region is named. */
    private fun driveDataNote(): String {
        val s = _state.value
        fun split(uris: List<String>) = uris.count { "file://" in it }.let { local -> "$local on phone, ${uris.size - local} streamed" }
        val here = s.myLocation
        val routing = here != null && limitsOnPhone(here)
        return "data: routing " + (if (routing) "on phone" else "online only") +
            ", map " + (if (app.vela.offline.BasemapPick.mounts(s.basemapArchive)) "on phone" else if (s.basemapArchive != null) "map cache" else "streamed") +
            ", places " + split(s.placesOverlays) +
            ", buildings " + split(s.buildingOverlays) +
            ", addresses " + split(s.addressOverlays) +
            ", speed limits " + (if (routing) "on phone" else if (s.maxspeedOverlays.isNotEmpty()) "streamed" else "none") +
            ", signs " + (if (nav.corridorControlsActive) "route set" else "view fallback") +
            ", " + (if (s.offline) "offline" else "online")
    }

    /** Offline, or the user turned Google off (Settings > Privacy): the Google-only fetches take
     *  the same "nothing to ask" path either way. NOT [offlineNow] itself: that one also decides
     *  routing and basemap fallbacks, which must keep using the open services while online. */
    private fun googleOff(): Boolean = offlineNow() || app.vela.ui.GoogleFree.on.value

    /** The default network has actually reached the internet (Android's VALIDATED). A head unit on
     *  a car Wi-Fi or a hotspot with no data has INTERNET capability without it. */
    private fun isValidated(): Boolean = runCatching {
        val cm = appContext.getSystemService(android.content.Context.CONNECTIVITY_SERVICE) as android.net.ConnectivityManager
        val caps = cm.getNetworkCapabilities(cm.activeNetwork ?: return false) ?: return false
        caps.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_VALIDATED)
    }.getOrDefault(true)

    /** Test dial `debug.vela.tune.offline 1` (adb only) answers no, so the offline search and
     *  geocoder can be run on a phone that is online, without touching its network settings. */
    private fun isOnline(): Boolean = !app.vela.ui.AppTune.localOn("offline") &&
        (app.vela.core.net.NetHealth.recentlyOnline() || systemOnline())

    /** What Android says about the network, nothing else. */
    private fun systemOnline(): Boolean = runCatching {
        val cm = appContext.getSystemService(android.content.Context.CONNECTIVITY_SERVICE) as android.net.ConnectivityManager
        // activeNetwork is null while this app's access is blocked; the callback's network is the
        // phone's real default, and its capabilities still answer.
        val net = cm.activeNetwork ?: lastDefaultNetwork ?: return false
        val caps = cm.getNetworkCapabilities(net) ?: return false
        caps.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }.getOrDefault(true)

    /** The offline globe was tapped (user 2026-10-03): ask Android to re-check the network, try one
     *  small request to Vela's own config host, and clear the flag if anything answers. */
    fun recheckConnectivity() {
        viewModelScope.launch {
            runCatching {
                val cm = appContext.getSystemService(android.content.Context.CONNECTIVITY_SERVICE) as android.net.ConnectivityManager
                (cm.activeNetwork ?: lastDefaultNetwork)?.let { cm.reportNetworkConnectivity(it, false) }
            }
            showStatus(appContext.getString(R.string.mapvm_rechecking_connection))
            val ok = withContext(Dispatchers.IO) {
                runCatching {
                    http.newBuilder().callTimeout(6, java.util.concurrent.TimeUnit.SECONDS).build()
                        .newCall(okhttp3.Request.Builder().url(app.vela.core.config.VelaLinks.calibration()).head().build()).execute().use { true }
                }.getOrDefault(false)
            }
            refreshConnectivity?.invoke()
            flashStatus(appContext.getString(if (ok) R.string.mapvm_back_online else R.string.mapvm_still_offline))
        }
    }

    /** A dropped/absent connection (DNS, no route, timeout) as opposed to a real Google/parse failure —
     *  so search can show the friendly "download an area" offline guidance instead of a raw host error. */
    private fun isConnectivityError(e: Throwable?): Boolean {
        var t = e
        while (t != null) {
            if (t is java.net.UnknownHostException || t is java.net.ConnectException ||
                t is java.net.SocketTimeoutException || t is java.net.NoRouteToHostException ||
                t is javax.net.ssl.SSLException
            ) return true
            t = t.cause
        }
        return false
    }

    // (warmPlaceWebViews is gone, 2026-09-23: after every search it loaded google.com and Google
    // Maps in two hidden views on the chance a place got tapped, two whole web apps per search.
    // A tap's photos and reviews are single RPCs now; the pages load only when actually needed.)

    /** [kindOpenNow]: a search of the user's own, which the "Open now on by default" setting may
     *  start with Open now on ([startsOpenNow]). Links, shares and other callers pass false.
     *  [keepOpenNow]: the list had Open now on ("Search this area"), so the search keeps it,
     *  whatever the words and the setting. */
    private fun runSearch(q: String, near: LatLng?, remember: Boolean = true, expand: Boolean = true, kindOpenNow: Boolean = false, keepOpenNow: Boolean = false) {
        if (q.isEmpty()) return
        // The open now words of a search for a kind of place ([openNowBase] is what was typed),
        // whose answer is spread over the view when it is short ([spreadOpenNow]). The words
        // decide: with "open now" added, Google's answer can read as a name's list.
        val openKind = !remember && openNowBase.let { it != null && it != q && app.vela.core.search.SearchKind.isKindQuery(it) }
        // The window the user's own search was asked over: the camera framed its results since.
        val searchedOver = if (openKind) openNowBase?.let { b -> moreSearch?.takeIf { it.first == b || it.first == openNowAsked(b) }?.third } else null
        // A search of any shape ends the typing. The autocomplete still out is dropped before the
        // coordinate and link branches, or it lands after them and fills the suggestions of a
        // query already answered.
        suggestJob?.cancel()
        // Pasted coordinates ("37.77, -122.42" or a geo: string) drop a reverse-geocoded pin
        // there instead of going to the search endpoint as text - same handling a bare external
        // geo: link gets. Strict whole-string match, so addresses with numbers still search.
        // A whole Google Maps address pasted from a browser (a place, a search, or a trip planned
        // on a desktop with its stops) opens like the same link tapped in another app. It used to
        // be searched as text, which finds nothing.
        if (MapLinkParser.isMapsUrl(q) && !MapLinkParser.isShareLink(q)) {
            MapLinkParser.parse(q)?.let { link ->
                _state.update { it.copy(suggestions = emptyList(), querySuggestions = emptyList(), localSuggestions = emptyList(), searching = false, query = "") }
                openDeepLink(link)
                return
            }
        }
        MapLinkParser.parseBareCoordinate(q)?.let { link ->
            val at = LatLng(link.lat!!, link.lng!!)
            recentStore.add(q)
            _state.update { it.copy(recents = recentStore.recent(), suggestions = emptyList(), querySuggestions = emptyList(), localSuggestions = emptyList(), searching = false, center = at) }
            onMapLongPress(at)
            return
        }
        // Re-poll connectivity per search: the registered callback alone proved able to
        // wedge `offline` on (missed onAvailable after doze) until an app relaunch. HEAL ONLY:
        // clear a stale offline when the poll says online, but never LATCH offline here - a
        // search fired mid network-handoff read as offline for a beat and falsely grayed the
        // app (the observer's debounced latch owns the offline verdict; the search's own
        // failure path shows the offline guidance if the scrape really can't connect).
        if (isOnline()) {
            offlineLatchJob?.cancel()
            _state.update { if (it.offline) it.copy(offline = false) else it }
        }
        // The Open now default's search with "Include places opening soon" on (#1027): Google's
        // plain answer, which the chip filters ([openSoonJoin]). The mark stays on while it is
        // asked, so the chip and the pins hold, and goes when nothing at all passes.
        var soonFor: String? = null
        if (remember) {
            openNowBase = null // a search of the user's own: the chip's reworded one is over
            recentStore.add(q)
            // Settings > Search "Open now on by default" (#1027): a kind of place is asked the way
            // the Open now chip asks it, and the list opens with the chip on. The box and the
            // recents keep the user's words.
            val openNow = !MapLinkParser.isShareLink(q) && (if (keepOpenNow) asksOpenNow() else kindOpenNow && startsOpenNow(q))
            val soon = openNow && app.vela.ui.OpenNowDefault.soonMinutes() > 0
            _state.update { it.copy(recents = recentStore.recent(), openNowAuto = if (openNow) q else null) }
            if (soon) {
                soonFor = q
            } else if (openNow) {
                openNowBase = q
                runSearch(openNowAsked(q), near, remember = false, expand = expand)
                return
            }
        }
        // A search strongly predicts opening a place — warm the detail WebViews now so
        // popular times AND the photo gallery land faster when the user taps a result
        // (both idempotent; the photo warm primes the renderer + HTTP/2 sockets + cache
        // so the first place page skips the cold start).
        // Skipped on low-RAM devices: each warm spins up a Chromium renderer SPECULATIVELY, on
        // the guess that a search predicts a place tap. When memory is the scarce resource that
        // trade is backwards - two renderers paid on every search whether or not a place opens
        // (ported from vela-dpad, 2026-07-23). Those phones build the WebView on first real use.
        // Since 2026-09-23 there is no page warm-up at all: a tap's photos and reviews are single
        // RPCs, and the hidden pages load only for "More photos", the All reviews page or a
        // details fetch the search reply could not answer.
        searchJob?.cancel()
        searchJob = viewModelScope.launch {
            // A fresh typed search leaves any along-route browse: picks open places normally again.
            _state.update { it.copy(openListId = null, searching = true, suggestions = emptyList(), querySuggestions = emptyList(), localSuggestions = emptyList(), showSearchThisArea = false, resultsCollapsed = if (expand) false else it.resultsCollapsed, alongRouteDest = null) }
            // A pasted Google Maps SHARE LINK: try the shared-list import (issue #1). The link
            // resolves keylessly to the list's places, each carrying the owner's note; they land
            // as results (title in the bar) and each is savable/openable like any search hit.
            if (MapLinkParser.isShareLink(q)) {
                // A short link says nothing until Google's shortener is asked where it points. A
                // single place is then opened from the link itself (name + pin, read on the phone,
                // searched like any deep link); only a shared LIST needs the Google import below.
                // With "Use Vela without Google" on, the shortener is asked only while "Open shared
                // Google Maps links" is on (the default; off = a toast, user 2026-09-22).
                val googleOff = app.vela.ui.GoogleFree.on.value
                fun toast(res: Int) = android.widget.Toast.makeText(appContext, res, android.widget.Toast.LENGTH_LONG).show()
                // A Google My Maps custom map (issue #669): its pins become a list to look at and
                // save, its lines and areas are drawn on the map. Google serves the map as KML.
                MapLinkParser.myMapId(q)?.let { mid ->
                    if (googleOff) { _state.update { it.copy(searching = false) }; toast(R.string.map_import_needs_google); return@launch }
                    val map = withContext(Dispatchers.IO) { runCatching { dataSource.importMyMap(mid) }.getOrNull() }?.copy(sourceId = "mymap:$mid")
                    android.util.Log.i("VelaLink", "custom map: ${map?.places?.size ?: -1} pins, ${map?.shapes?.size ?: -1} shapes")
                    if (map == null) { _state.update { it.copy(searching = false, status = appContext.getString(R.string.map_mymap_failed)) }; return@launch }
                    _state.update {
                        it.copy(
                            results = map.places + routeRows(map.shapes), query = map.title, pendingImport = map, pendingHiddenLayers = emptySet(),
                            searching = false, selected = null, status = null, resultsCollapsed = false, openListId = null,
                            // A map of only lines and areas has no pins to frame: go to its first shape.
                            center = if (map.places.isEmpty()) map.shapes.firstOrNull()?.pts?.takeIf { p -> p.size >= 2 }?.let { p -> LatLng(p[0], p[1]) } ?: it.center else it.center,
                        )
                    }
                    return@launch
                }
                if (googleOff && app.vela.core.data.ShortLinks.isShortener(q) && !app.vela.ui.GoogleFree.resolveLinks.value) {
                    _state.update { it.copy(searching = false) }
                    toast(R.string.map_link_needs_google)
                    return@launch
                }
                val target = if (app.vela.core.data.ShortLinks.isShortener(q)) withContext(Dispatchers.IO) {
                    runCatching {
                        app.vela.core.data.ShortLinks.resolve(http, q, app.vela.core.config.CalibrationStore.latest.userAgent)
                    }.getOrNull()
                } else q
                android.util.Log.i("VelaLink", "short link -> ${target?.substringBefore('?')?.substringBefore("/@")?.take(60) ?: "no redirect"}")
                val single = target?.takeUnless { app.vela.core.data.ShortLinks.isList(it) }
                    ?.let { MapLinkParser.parse(it) }?.takeIf { it.hasTarget }
                if (single != null) {
                    _state.update { it.copy(searching = false) }
                    openDeepLink(single)
                    return@launch
                }
                if (googleOff) {
                    _state.update { it.copy(searching = false) }
                    toast(if (target != null && app.vela.core.data.ShortLinks.isList(target)) R.string.map_import_needs_google else R.string.map_link_unreadable)
                    return@launch
                }
                // The resolved target, so the import can read the list id off it; the saved
                // list keeps the link as typed.
                val imported = withContext(Dispatchers.IO) { runCatching { dataSource.importList(target ?: q) }.getOrNull() }?.copy(sourceId = "list:${q.trim()}")
                if (imported != null && imported.places.isNotEmpty()) {
                    // Show the places as results and OFFER to save (a banner over the results),
                    // rather than silently persisting a list on every peeked link — user choice
                    // 2026-07-09. Nothing lands in Your lists until they tap Save.
                    _state.update {
                        it.copy(
                            results = imported.places, query = imported.title, pendingImport = imported,
                            searching = false, selected = null, status = null, resultsCollapsed = false,
                            openListId = null,
                        )
                    }
                } else {
                    _state.update { it.copy(searching = false, status = appContext.getString(R.string.map_import_failed)) }
                }
                return@launch
            }
            // No connection → skip the Google scrape entirely (it would just hang to the socket timeout,
            // the "search does nothing offline" report) and search the on-device OSM index straight away.
            // Empty index = no area downloaded yet, so point the user at the download (issue #3).
            if (!isOnline()) {
                if (soonFor != null) _state.update { it.copy(openNowAuto = null) } // offline: no chip by default (SPEC 5.6)
                val (offline, haveArea) = withContext(Dispatchers.IO) {
                    val rawPois = runCatching { offlinePoiStore.search(q, near, extra = archivePlaces(q, near)) }.getOrDefault(emptyList())
                    // A pack POI usually carries no address of its own (OSM tags few), so the rows
                    // read as bare names; fill the shown ones from the address index, the same
                    // lookup the sheet runs on select (user 2026-09-19, "does not show the POI
                    // address"). Bounded to what the list shows first.
                    // Then the city, state and ZIP a bare "123 Main St" lacks, from the places around it
                    // (user 2026-09-23: OSM rows read as a street line only).
                    val pois = rawPois.mapIndexed { i, p ->
                        if (i >= OFFLINE_ADDR_FILL) return@mapIndexed p // fill only the first rows, the ones on screen
                        val street = if (!p.address.isNullOrBlank()) p.address
                        else runCatching { addressStore.reverseGeocode(p.location) }.getOrNull() ?: p.address
                        p.copy(address = runCatching { addressStore.completeAddress(street, p.location) }.getOrNull() ?: street)
                    }
                    // If it looks like a street address, geocode it too and lead with the address matches,
                    // and with the BUSINESSES standing at that address ahead of the bare house point:
                    // a typed address is usually a way of naming the shop on it.
                    val addrs = runCatching { addressStore.lookup(q, near) }.getOrDefault(emptyList())
                    // A name and a number that is also a house here goes after a place of that name.
                    val leads = app.vela.core.data.OfflineAddressStore.leads(q, pois)
                    val atAddr = addrs.take(3).flatMap { a ->
                        runCatching { offlinePoiStore.near(a.location, OFFLINE_AT_ADDR_M) }.getOrDefault(emptyList())
                            .map { p -> if (p.address.isNullOrBlank()) p.copy(address = a.address ?: a.name) else p }
                    }
                    val merged = (if (leads) atAddr + addrs + pois else pois + addrs + atAddr).distinctBy { it.id }
                    // Counts only, never the query: which source answered an offline search.
                    android.util.Log.i("VelaOffline", "search: ${pois.size} places, ${addrs.size} addresses, ${atAddr.size} at the address")
                    val have = merged.isNotEmpty() ||
                        runCatching { offlinePoiStore.count() > 0 || addressStore.count() > 0 || addressStore.streetCount() > 0 }.getOrDefault(false)
                    merged to have
                }
                _state.update {
                    when {
                        // No "Offline results" banner — the quiet offline indicator (globe-slash + the
                        // grayed "Offline" in the search bar) already says we're offline.
                        offline.isNotEmpty() ->
                            it.copy(results = shownFromYou(it, offline), selected = if (it.pickingOrigin || it.pickingDest || it.pickingStop) it.selected else null, status = null, searching = false)
                        // Has a downloaded area but nothing matched — don't tell them to download again.
                        haveArea ->
                            it.copy(results = emptyList(), status = appContext.getString(R.string.mapvm_offline_no_match, q), searching = false)
                        else ->
                            it.copy(results = emptyList(), status = appContext.getString(R.string.mapvm_offline_no_data), searching = false)
                    }
                }
                return@launch
            }
            try {
                // Widen the request to the REAL viewport: the pb template bakes a ~25 km span, so
                // a zoomed-out search only ever covered a city-sized window however far you could
                // see (user 2026-07-11). Span = the visible box's vertical extent.
                val vp = viewport
                val viewSpanM = vp?.let { LatLng(it[0], it[1]).distanceTo(LatLng(it[2], it[1])) }
                // A typed ADDRESS is looked for across the surrounding metro, however far in the
                // map is zoomed: a 50 ft view asks about a 1 km window, and an address a few
                // miles off then lost to one of the same name in another state (issue #638).
                val isAddress = app.vela.core.util.AddressQuery.parse(q) != null
                val spanM = if (isAddress) maxOf(viewSpanM ?: 0.0, ADDRESS_SEARCH_SPAN_M) else viewSpanM
                var landmarkTop: Place? = null
                // Google refusing search (`SearchRefusal`: HTTP 429, its sorry page, its consent
                // wall), now or a moment ago: the open search answers, as with Google off, and a
                // card says why. The Open now wording means nothing to it: it gets the plain words.
                var refused = false
                val google = if (app.vela.ui.GoogleFree.on.value) null else try {
                    unlessLinkDown { dataSource.search(q, near, spanM, rankFrom = rankBias(near)) }
                } catch (e: app.vela.core.data.google.GoogleRefusedException) {
                    refused = true
                    null
                }
                val plain = if (refused) openNowBase?.takeIf { it != q } else null
                if (plain != null || (refused && soonFor != null)) { openNowBase = null; _state.update { it.copy(openNowAuto = null) } }
                if (refused) android.util.Log.i("VelaSearch", "google refused: the open search answers")
                val asked = google ?: openSearch(plain ?: q, near, viewSpanM, isAddress) { landmarkTop = it }
                // Google's open now answer reaches a few kilometers from the window's middle. When
                // too few of its places pass the filter, the same words are asked around the view.
                val res = if (openKind && google != null && openSpreadWanted(asked.places)) {
                    val around = spreadOpenNow(q, near, vp, maxOf(spanM ?: 0.0, searchedOver ?: 0.0))
                    if (around.isEmpty()) asked
                    else asked.copy(places = app.vela.core.search.OpenSoon.join(asked.places, around, view = null, rank = true), nameOrder = false, focus = null, focusedSingle = false)
                } else asked
                // A typed house address whose results carry no such house number: the search
                // endpoint ranks by prominence over the window and answered "459 Ralston" typed
                // from another state with businesses named Ralston. Google's autocomplete
                // geocodes it (2026-09-22); its rows with that house number lead the results.
                // "Carries" is a whole-word test on the number AND the street (AddressQuery): the
                // old substring test found the digits in a ZIP code or a neighbor's number, took
                // a list of nearby businesses for the address, and never asked (issue #638).
                fun carries(p: Place) = app.vela.core.util.AddressQuery.matches(q, p.name, p.address)
                lastAddressQuery = q
                // Asked whenever no result is the address NEAR the view: a match in another state
                // does not count, or the nearby one would never be looked up.
                val geocoded = if (!refused && isAddress && res.places.none { carries(it) && (near == null || it.location.distanceTo(near) < ADDRESS_SEARCH_SPAN_M) }) {
                    runCatching { dataSource.suggest(q, near, spanM).places.filter(::carries).take(3) }.getOrDefault(emptyList())
                } else emptyList()
                if (isAddress) android.util.Log.i("VelaSearch", "address query: ${res.places.count(::carries)} of ${res.places.size} result(s) are it, geocoder added ${geocoded.size}")
                // A NAME TYPED WHILE LOOKING FAR AWAY (user 2026-09-22: a local restaurant's name
                // typed with the map over another country opened a fuzzy match over there). When
                // the view is more than RANK_NEAR_M from you and nothing in it carries the typed
                // name, ask once around YOU; a close name match there replaces the far results.
                // Category words never trigger it ("coffee" over Tokyo means Tokyo's coffee).
                val homeHits = if (refused || soonFor != null) emptyList() else homeNameHits(q, near, res.places)
                if (homeHits.isNotEmpty()) {
                    android.util.Log.i("VelaSearch", "far view: ${homeHits.size} name match(es) near you replace ${res.places.size} far result(s)")
                    _state.update {
                        it.copy(
                            results = shownFromYou(it, homeHits), selected = if (it.pickingOrigin || it.pickingDest || it.pickingStop) it.selected else null,
                            status = null, searching = false, offline = false, resultsMoreQuery = null, resultsLoadingMore = false, resultsBranches = false, resultsBranchesLoaded = false,
                        )
                    }
                    moreSearch = null
                    if (openDirectionsOnResult) {
                        openDirectionsOnResult = false
                        homeHits.first().let { top -> selectPlace(top); routeToSelected() }
                    }
                    return@launch
                }
                // A business that hides its address (Place.locationHidden) is listed last for its
                // phone, site and reviews, with no pin; never while picking a stop, an end or Home.
                val unlocatedShown = _state.value.let { st ->
                    if (st.pickingOrigin || st.pickingDest || st.pickingStop || st.assigningShortcut != null || st.navigating) emptyList() else res.unlocated
                }
                if (res.places.isNotEmpty() || geocoded.isNotEmpty() || unlocatedShown.isNotEmpty()) {
                    // ADDRESS queries: the on-device geocoder's exact house-number hits lead even
                    // when Google returned results (user 2026-07-15) - Google's keyless ranking
                    // for a local house number is weak, and a wrong-but-nonempty result set used
                    // to block the local geocoder entirely. Same house (within a block, same
                    // number) dedupes in Google's favour - its entry is richer.
                    val localAddrs = if (app.vela.core.data.OfflineAddressStore.looksLikeAddress(q)) {
                        withContext(Dispatchers.IO) {
                            runCatching { addressStore.geocode(q, near, limit = 3) }.getOrDefault(emptyList())
                        }.filter { a ->
                            // An ESTIMATE goes whenever any other result has the address, wherever it
                            // is: an estimate between two stretches of a street sat 200 m off in a
                            // park beside the real house and showed as a second pin (user 2026-10-02).
                            if (app.vela.core.data.OfflineAddressStore.isApproximate(a)) (geocoded + res.places).none { carries(it) }
                            else (geocoded + res.places).none { g -> g.location.distanceTo(a.location) < 120.0 && carries(g) }
                        }
                    } else emptyList()
                    // NEARBY MERGE (user 2026-07-18): even with pagination, Google's keyless
                    // ranking is prominence-heavy over the whole viewport, so a modest place
                    // right next to the user can miss every page of a category search. The
                    // ambient pool (the category fan-out at a tight span) usually already holds
                    // it - append matching ambient places the search missed, nearest first.
                    // APPENDED, never reshuffled: the distance re-rank experiment on the dot
                    // layer taught us not to touch Google's ordering. Zero extra network.
                    val ambientExtra = if (near != null && !app.vela.core.data.OfflineAddressStore.looksLikeAddress(q)) {
                        val qn = q.trim().lowercase().trimEnd('s')
                        if (qn.length < 3) emptyList()
                        else _state.value.ambientPois
                            .filter { p ->
                                val cat = p.category?.lowercase() ?: ""
                                (cat.isNotEmpty() && (cat.contains(qn) || (cat.length >= 4 && qn.contains(cat)))) ||
                                    p.name.lowercase().contains(qn)
                            }
                            .filterNot { a -> res.places.any { g -> g.name.equals(a.name, ignoreCase = true) && g.location.distanceTo(a.location) < 150.0 } }
                            .sortedBy { it.location.distanceTo(near) }
                            .take(20)
                    } else emptyList()
                    // Only for the search that asked: a failed one must not narrow a later search.
                    val viewBox = narrowToView.takeIf { android.os.SystemClock.elapsedRealtime() - narrowAskedMs < 30_000 }.also { narrowToView = null }
                    val shownPlaces = app.vela.core.search.AreaNarrow.inView(res.places, viewBox)
                    val shownExtra = if (viewBox == null) ambientExtra else app.vela.core.search.AreaNarrow.inView(ambientExtra, viewBox).takeIf { shownPlaces.size < res.places.size || it.size < ambientExtra.size } ?: ambientExtra
                    if (viewBox != null) android.util.Log.i("VelaSearch", "this area: ${shownPlaces.size} of ${res.places.size} result(s) are in the view")
                    val google = addressFirst(geocoded, shownPlaces, near, ::carries)
                    val listed = localAddrs + google + shownExtra + (if (viewBox == null) unlocatedShown else emptyList())
                    // "Include places opening soon": Google's open now answer joins when too few pass,
                    // inside the view this search was narrowed to, ranked as this answer was.
                    soonAsked = null
                    narrowedTo = viewBox
                    val soon = if (soonFor != null && !refused) openSoonJoin(q, near, spanM, listed, spread = app.vela.core.search.SearchKind.isKindQuery(q)) { extra ->
                        localAddrs + app.vela.core.search.OpenSoon.join(google, extra, viewBox, rank = !res.nameOrder, after = shownExtra)
                    } else null
                    if (soon != null && soon.kept == 0) {
                        android.widget.Toast.makeText(appContext, R.string.search_open_now_none, android.widget.Toast.LENGTH_LONG).show()
                    }
                    _state.update {
                        // Keep the directions DESTINATION (held in `selected`) while picking an origin/stop —
                        // else typing the origin query wiped the "To" and the panel showed an empty
                        // "Destination" with stale routes (the from-here edit cleared where you were going).
                        // A live scrape succeeding is definitive proof we're online — clear a stuck
                        // offline flag (the network callback can miss an event after doze and leave
                        // `offline` latched until relaunch; seen on-device 2026-07-09).
                        it.copy(
                            // Rows that ARE the typed address come nearest-first, ahead of everything else.
                            results = shownFromYou(it, soon?.places ?: listed), selected = if (it.pickingOrigin || it.pickingDest || it.pickingStop) it.selected else null, status = null, searching = false, offline = false,
                            // The chip opens on unless nothing at all is open or opening soon.
                            // The mark was set as the search started; a chip turned off meanwhile stays off.
                            openNowAuto = if (soon == null) it.openNowAuto else it.openNowAuto.takeIf { soon.kept > 0 },
                            // Three full pages back = the window holds more; offer the next three.
                            resultsMoreQuery = if (!refused && (asked.places.size >= 40 || res.focus != null)) q else null, resultsLoadingMore = false,
                            resultsBranches = res.focus != null, resultsBranchesLoaded = false,
                        )
                    }
                    if (refused) showStatus(appContext.getString(R.string.mapvm_google_refused_open))
                    moreSearch = Triple(q, near, spanM); moreFromPage = 3; branchFocus = res.focus; branchStripped = res.strippedFocus
                    // "Navigate to X": the top hit is the destination, straight into the chooser.
                    if (openDirectionsOnResult) {
                        openDirectionsOnResult = false
                        (localAddrs + addressFirst(geocoded, res.places, near, ::carries)).firstOrNull()?.let { top -> selectPlace(top); routeToSelected() }
                    } else landmarkTop?.let { top ->
                        val s = _state.value
                        // A city, a state or a country is framed whole, as Google flies to it (OpenFarName.frame).
                        val cfg = appContext.resources.configuration
                        val frame = app.vela.core.search.OpenFarName.let { f -> f.frame(top, f.on(), cfg.screenWidthDp.toDouble(), cfg.screenHeightDp.toDouble()) }
                        if (!s.pickingOrigin && !s.pickingDest && !s.pickingStop) selectPlace(top, frame = frame)
                    }
                } else {
                    // The Open now default found nothing open (#1027): the plain search instead, with
                    // the chip off, so the list is not empty with no chip to turn off.
                    val auto = _state.value.openNowAuto
                    if (!refused && auto != null && openNowBase == auto && q == openNowAsked(auto)) {
                        openNowBase = null
                        _state.update { it.copy(openNowAuto = null) }
                        android.widget.Toast.makeText(appContext, R.string.search_open_now_none, android.widget.Toast.LENGTH_LONG).show()
                        runSearch(auto, near, remember = false, expand = expand)
                        return@launch
                    }
                    // Nothing to filter: the chip the opening-soon search kept on goes.
                    if (soonFor != null) _state.update { it.copy(openNowAuto = null) }
                    openDirectionsOnResult = false
                    linkMode = null
                    // Online SUCCEEDED but found nothing. Don't leave a blank screen (the "POI list just
                    // isn't showing up" report): try the on-device OSM index (it may hold a small local
                    // place Google misses), and if that's empty too, say "No results" plainly.
                    val offline = offlineSearch(plain ?: q, near)
                    _state.update {
                        if (offline.isNotEmpty())
                            it.copy(results = shownFromYou(it, offline), selected = if (it.pickingOrigin || it.pickingDest || it.pickingStop) it.selected else null, status = null, searching = false, offline = false)
                        else
                            it.copy(
                                results = emptyList(), selected = if (it.pickingOrigin || it.pickingDest || it.pickingStop) it.selected else null, searching = false, offline = false,
                                status = appContext.getString(if (refused) R.string.mapvm_google_refused_none else R.string.mapvm_no_results, plain ?: q),
                            )
                    }
                    if (refused && offline.isNotEmpty()) showStatus(appContext.getString(R.string.mapvm_google_refused_open))
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e // superseded by a newer search — don't run the fallback/error update on a dead job
            } catch (e: CalibrationNeededException) {
                if (soonFor != null) _state.update { it.copy(openNowAuto = null) }
                _state.update { it.copy(status = appContext.getString(R.string.mapvm_search_needs_recalibration, e.message), statusVoiceAction = false, statusOpensTtsSettings = false, statusVoiceDownloadId = null, searching = false) }
            } catch (e: Exception) {
                // The opening-soon search failed: what follows is not its answer, so its chip goes.
                if (soonFor != null) _state.update { it.copy(openNowAuto = null) }
                // Network/Google failure → fall back to the offline OSM index (POIs + address geocode, same
                // as the straight-offline branch so an address still resolves when the scrape times out).
                val offline = offlineSearch(q, near)
                if (offline.isNotEmpty()) {
                    _state.update { it.copy(results = shownFromYou(it, offline), selected = if (it.pickingOrigin || it.pickingDest || it.pickingStop) it.selected else null, status = null, searching = false) }
                } else if (isConnectivityError(e)) {
                    // A dead connection: if there's a downloaded area the query just didn't match it, else
                    // point the user at the offline download instead of a raw "Unable to resolve host".
                    val haveArea = withContext(Dispatchers.IO) {
                        runCatching { offlinePoiStore.count() > 0 || addressStore.count() > 0 || addressStore.streetCount() > 0 }.getOrDefault(false)
                    }
                    val msg = if (haveArea) appContext.getString(R.string.mapvm_offline_no_match, q) else appContext.getString(R.string.mapvm_offline_no_data)
                    _state.update { it.copy(status = msg, statusVoiceAction = false, statusOpensTtsSettings = false, statusVoiceDownloadId = null, searching = false) }
                } else {
                    _state.update { it.copy(status = appContext.getString(R.string.mapvm_search_failed_reason, e.message), statusVoiceAction = false, statusOpensTtsSettings = false, statusVoiceDownloadId = null, searching = false) }
                }
            }
        }
    }

    /** The on-device OSM fallback for a query: matched POIs plus, when the text looks like an address,
     *  interpolated address hits (addresses first so a typed street resolves). Used both when the online
     *  scrape throws AND when it succeeds with zero results, so a small local place Google misses still
     *  surfaces instead of a blank screen. */
    /** The downloaded places archives around [near], the ones the map draws (issue: offline
     *  "restaurants" found only the OSM pack's rows, far off, while closer places were on the map). */
    private suspend fun archivePlaces(q: String, near: LatLng?, stream: Boolean = false): List<Place> {
        val at = near ?: return emptyList()
        return app.vela.offline.PlacesArchiveSearch.around(placesStore, archiveHttp, q, at, stream)
    }

    /** For streamed archive reads: bounded, so a stalled range never holds a search up for long. */
    private val archiveHttp by lazy { http.newBuilder().callTimeout(8, java.util.concurrent.TimeUnit.SECONDS).build() }

    /** The open search ([MapDataSource.searchOpen], Photon) beside Vela's own places data: a search
     *  with Google off, and one Google refuses (SPEC 5.6). Photon is waited for only as long as
     *  `openSearchWaitMs` allows (`OpenSearchWait`). [onLandmark] gets a top hit named exactly as
     *  typed over a wide view, or a far city named as typed close in (`OpenFarName`), which opens
     *  on its own. */
    private suspend fun openSearch(q: String, near: LatLng?, viewSpanM: Double?, isAddress: Boolean, onLandmark: (Place) -> Unit): app.vela.core.model.SearchResult = kotlinx.coroutines.coroutineScope {
        // Without Google the online answer is Photon (OSM names and addresses, no
        // categories), so the downloaded places the map draws (Overture, AllThePlaces,
        // OSM) and the place packs are searched too: "Restaurants" with Google
        // off used to return whatever Photon matched by name (issue #626).
        // A CATEGORY search without Google is answered by Vela's data alone when it has
        // anything; Photon is asked only for names and addresses, or when Vela has nothing.
        // Without Google, over a wide view, a top hit NAMED exactly what was typed opens on
        // its own, as Google's does ("eiffel tower" from the whole world goes to Paris,
        // issue #652) instead of framing pins on three continents.
        val category = app.vela.core.data.OfflineRank.isCategoryQuery(q)
        // A NAME asks Photon at once, beside Vela's own data (dial `openNameLead`, issue #1151):
        // one after the other, the two took seconds each, and Vela's partial matches near the
        // view ("Air Berlin Technik" for "Berlin") answered alone and hid the city.
        val nameLeads = app.vela.ui.AppTune.on("openNameLead", true)
        val t0 = android.os.SystemClock.elapsedRealtime()
        var openMs = -1L
        val early = if (nameLeads && !category) async {
            app.vela.data.OpenSearchWait.places(dataSource, q, near, rankBias(near)).also { openMs = android.os.SystemClock.elapsedRealtime() - t0 }
        } else null
        val local = googleFreeLocal(q, near, viewSpanM)
        val localMs = android.os.SystemClock.elapsedRealtime() - t0
        // With `openNameLead` off, a NAME that Vela's own data finds near the view is answered
        // from it alone (issue #647). "Near" is capped at a city (issue #652): from a whole-world
        // view every hit was "inside the view", so any business named for the Eiffel Tower
        // answered alone and the open geocoder, which knows the real one, was never asked.
        val nearM = maxOf(viewSpanM ?: 0.0, GOOGLE_FREE_NEAR_M).coerceAtMost(GOOGLE_FREE_NEAR_CAP_M)
        val wideView = (viewSpanM ?: 0.0) > GOOGLE_FREE_WIDE_M
        val localNear = if (near == null) 0 else local.count { it.location.distanceTo(near) <= nearM }
        val alone = local.isNotEmpty() && (category || (early == null && !isAddress && localNear > 0))
        if (alone) {
            android.util.Log.i("VelaSearch", "without google: own data ${local.size} hit(s), ${localNear} near, in $localMs ms; open geocoder not asked")
            return@coroutineScope app.vela.core.model.SearchResult(q, local)
        }
        val asked = early?.await() ?: app.vela.data.OpenSearchWait.places(dataSource, q, near, rankBias(near)).also { openMs = android.os.SystemClock.elapsedRealtime() - t0 - localMs }
        android.util.Log.i(
            "VelaSearch",
            "without google: own data ${local.size} hit(s), ${localNear} near, in $localMs ms; open geocoder ${asked.size} hit(s) in $openMs ms " +
                "(${if (early != null) "beside" else "after"} own data); answered in ${android.os.SystemClock.elapsedRealtime() - t0} ms",
        )
        // A kind of place keeps to the area searched, the open search's hits too.
        val areaM = maxOf(app.vela.core.data.OfflineRank.CATEGORY_MAX_M, (viewSpanM ?: 0.0) / 2)
        val inArea = if (category) app.vela.core.data.OfflineRank.within(asked, near, areaM) else asked
        if (wideView && !category) {
            // Zoomed out, the geocoder's ranking (fame, importance) leads: a landmark is
            // what a name typed over a continent means. Over a wide view Vela's own hits are
            // matches near the PHONE, not the place meant; only those carrying every typed word
            // stay, five at most.
            val open = inArea.filterNot { p -> local.any { l -> l.name.equals(p.name, ignoreCase = true) && l.location.distanceTo(p.location) < 120.0 } }
            val words = q.lowercase().split(Regex("\\W+")).filter { it.length > 1 }
            val localWide = local.filter { l -> words.all { w -> l.name.lowercase().contains(w) } }.take(5)
            fun norm(s: String) = s.lowercase().replace(Regex("[^\\p{L}\\p{N}]+"), " ").trim()
            open.firstOrNull()?.takeIf { norm(it.name) == norm(q) }?.let(onLandmark)
            return@coroutineScope app.vela.core.model.SearchResult(q, open + localWide)
        }
        // Close in: Photon's first hit and its hits named as typed, then Vela's own places, then
        // Photon's other hits (OpenSearchMerge). A kind of place keeps Vela's own places first.
        val merged = app.vela.core.search.OpenSearchMerge.close(q, inArea, local, nameLeads && !category)
        // A city named as typed, far from the view, opens on its own as over a wide view
        // (OpenFarName, dial `openFarNameAlone`, issue #1151): listed, the camera framed the rows
        // near the view. The lead row is that hit, or Vela's own copy of it.
        val far = if (category) null else app.vela.core.search.OpenFarName.let { f ->
            f.alone(q, inArea, local, near, viewSpanM, f.on(), f.minKm())
        }
        if (far != null) {
            android.util.Log.i("VelaSearch", "without google: the open geocoder's first hit is a far place named as typed; it opens on its own")
            onLandmark(if (nameLeads) merged.first().let { if (it.osmKind == null) it.copy(osmKind = far.osmKind) else it } else far)
        }
        app.vela.core.model.SearchResult(q, merged)
    }

    /** Search without Google: Vela's own places (downloaded, or streamed where nothing is) and the
     *  place packs, ranked together, within the area searched: `OfflineRank.CATEGORY_MAX_M` (100 km)
     *  of the search point, or half the view when that is wider, a name as a kind of place. The
     *  archive and the packs are read side by side. */
    private suspend fun googleFreeLocal(q: String, near: LatLng?, viewSpanM: Double? = null): List<Place> = withContext(Dispatchers.IO) {
        val areaM = maxOf(app.vela.core.data.OfflineRank.CATEGORY_MAX_M, (viewSpanM ?: 0.0) / 2)
        val t0 = android.os.SystemClock.elapsedRealtime()
        var archiveMs = 0L
        val archive = async { runCatching { archivePlaces(q, near, stream = true) }.getOrDefault(emptyList()).also { archiveMs = android.os.SystemClock.elapsedRealtime() - t0 } }
        val packs = runCatching { offlinePoiStore.search(q, near) }.getOrDefault(emptyList())
        val packMs = android.os.SystemClock.elapsedRealtime() - t0
        val streamed = archive.await()
        android.util.Log.i("VelaSearch", "own data: packs ${packs.size} in $packMs ms, places archive ${streamed.size} in $archiveMs ms")
        // Ranked together as the pack search ranks its extra rows, the archive's first.
        app.vela.core.data.OfflineRank.within(app.vela.core.data.OfflineRank.rank(q, near, streamed + packs, OWN_SEARCH_LIMIT), near, areaM)
    }

    /** [ask], or a timeout once Vela's own requests have been failing with nothing answering
     *  ([app.vela.core.net.NetHealth.linkDown]) for `deadLinkSearchMs` (2.5 s) of the wait: the
     *  search's failure path then answers from the downloaded places, as with no connection,
     *  instead of waiting out the call timeout behind a firewall that drops packets. The link is
     *  checked through the wait, so a search started before the first failure (right after
     *  launch) still leaves early. Only with a region downloaded: with nothing on the phone a
     *  slow link is waited out as before. [ask] runs on its own scope so the wait can leave a
     *  blocking request behind, and is canceled with the search. */
    private suspend fun <T> unlessLinkDown(ask: suspend () -> T): T {
        val waitMs = app.vela.ui.AppTune.value("deadLinkSearchMs", DEAD_LINK_SEARCH_MS.toDouble()).toLong()
        val s = _state.value
        if (waitMs <= 0 || (s.poiPackInstalledIds.isEmpty() && s.routingInstalledIds.isEmpty())) return ask()
        val wait = waitMs.coerceIn(1_000L, 12_000L)
        val asked = kotlinx.coroutines.CoroutineScope(Dispatchers.IO).async { ask() }
        try {
            var downMs = 0L
            while (true) {
                kotlinx.coroutines.withTimeoutOrNull(LINK_POLL_MS) { asked.await() }?.let { return it }
                downMs = if (app.vela.core.net.NetHealth.linkDown()) downMs + LINK_POLL_MS else 0L
                if (downMs >= wait) throw java.net.SocketTimeoutException("no answer while requests are failing")
            }
        } finally {
            if (!asked.isCompleted) asked.cancel()
        }
    }

    private suspend fun offlineSearch(q: String, near: LatLng?): List<Place> = withContext(Dispatchers.IO) {
        val pois = runCatching { offlinePoiStore.search(q, near, extra = archivePlaces(q, near)) }.getOrDefault(emptyList())
        val addrs = runCatching { addressStore.lookup(q, near) }.getOrDefault(emptyList())
        val leads = app.vela.core.data.OfflineAddressStore.leads(q, pois)
        // A loose match from another downloaded region far away is left out (OfflineFar).
        app.vela.core.search.OfflineFar.keep(q, (if (leads) addrs + pois else pois + addrs).distinctBy { it.id }, near, app.vela.core.search.OfflineFar.maxKm())
    }

    /** "Search along route": search [query] in windows along the route ([searchAlongWindows]),
     *  then keep only results near the route line (ordered start→destination). Closes
     *  the directions panel to reveal the pins, but keeps the route drawn. */
    fun searchAlongRoute(query: String) {
        val full = _state.value.activeRoute?.polyline
        if (full == null || full.size < 2) { runSearch(query, _state.value.myLocation); return }
        // During a drive only the road ahead counts: places already passed used to lead the list,
        // each a few feet "along" because distances ran from where the trip started.
        val route = if (_state.value.navigating) RouteCorridor.ahead(full, _state.value.nav.traveledM) else full
        suggestJob?.cancel()
        recentStore.add(query)
        searchJob?.cancel()
        searchJob = viewModelScope.launch {
            _state.update {
                it.copy(
                    openListId = null,
                    query = query, searching = true, directionsOpen = false, suggestions = emptyList(), querySuggestions = emptyList(), localSuggestions = emptyList(), openNowAuto = null,
                    resultsCollapsed = false, recents = recentStore.recent(),
                    // Stash the trip's destination: browsing stop candidates must not lose the trip.
                    // While this is set, picking a result ADDS IT AS A STOP and returns to the panel.
                    alongRouteDest = if (it.navigating) null else (it.selected ?: it.alongRouteDest),
                )
            }
            try {
                val res = searchAlongWindows(query, route)
                // A brand or a chain typed by name ("Shell") keeps only places with that name.
                // A kind of place ("pizza", "gas station") keeps every result, and a chip's query
                // always is one: "EV charging station" read as a name kept only an EVgo.
                val named = if (app.vela.ui.QuickCategories.isChipQuery(query)) res.places else app.vela.core.search.QueryNameFilter.apply(query, res.places)
                val along = RouteCorridor.alongRoute(named, route)
                // "Searched and nothing happened" has three different causes (the search came back
                // empty, the corridor filter dropped everything, or the results arrived and the
                // sheet did not show) and none of them used to leave a trace.
                android.util.Log.d(
                    "VelaNavSearch",
                    "'$query' along ${route.size} points: ${res.places.size} results, ${along.size} in the corridor",
                )
                // The corridor can only measure a straight-line gap to the road. The open router
                // prices each place with the drive time it really adds, and the list goes least
                // detour first. No answer in time leaves the list in travel order.
                // Unstructured, so the wait really ends at DETOUR_WAIT_MS: the pricing is a blocking
                // read, which a timeout cannot interrupt, and it retries once.
                val priced = if (along.isEmpty()) null else {
                    val d = kotlinx.coroutines.CoroutineScope(Dispatchers.IO).async { dataSource.detourAlongRoute(route, along) }
                    withTimeoutOrNull(DETOUR_WAIT_MS) { d.await() } ?: run { d.cancel(); null }
                }
                val shown = priced ?: along
                _state.update {
                    it.copy(
                        results = shown,
                        selected = null,
                        searching = false,
                        status = if (along.isEmpty()) appContext.getString(R.string.mapvm_none_found_along_route, query) else null, statusVoiceAction = false, statusOpensTtsSettings = false, statusVoiceDownloadId = null,
                    )
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e // superseded — don't run the error update on a dead job
            } catch (e: Exception) {
                _state.update { it.copy(searching = false, status = appContext.getString(R.string.mapvm_search_failed), statusVoiceAction = false, statusOpensTtsSettings = false, statusVoiceDownloadId = null) }
            }
        }
    }

    /** The places for a search along [route]: one search at the middle of a short route, and on a
     *  long one a window every 20 km ([RouteCorridor.searchCenters]), since the one window at the
     *  middle never saw the places near either end. The windows run together and merge by place
     *  id. One failing only thins the list; all failing is a failed search. */
    private suspend fun searchAlongWindows(query: String, route: List<LatLng>): app.vela.core.model.SearchResult {
        val windows = app.vela.ui.AppTune.value("alongWindows", RouteCorridor.MAX_WINDOWS.toDouble()).toInt()
            .coerceIn(1, RouteCorridor.MAX_WINDOWS)
        val centers = RouteCorridor.searchCenters(route, windows)
        if (centers.size == 1) return dataSource.search(query, centers[0])
        val gate = kotlinx.coroutines.sync.Semaphore(RouteCorridor.WINDOWS_AT_ONCE)
        val pages = kotlinx.coroutines.coroutineScope {
            centers.map { c ->
                async {
                    try { Result.success(gate.withPermit { dataSource.searchOnce(query, c) }) }
                    catch (e: kotlinx.coroutines.CancellationException) { throw e }
                    catch (e: Exception) { Result.failure(e) }
                }
            }.awaitAll()
        }
        if (pages.none { it.isSuccess }) throw pages.first().exceptionOrNull()!!
        return app.vela.core.model.SearchResult(query, pages.flatMap { it.getOrDefault(emptyList()) }.distinctBy { it.id })
    }

    /** Handle an external `geo:` / Google-Maps link (Vela as the system maps
     *  handler): a query runs a search biased to any coordinates in the link; a
     *  bare point drops a reverse-geocoded pin there. */
    /** Text SHARED to Vela (the system share sheet): a Google Maps share link imports like a
     *  pasted one, a geo:/maps URL opens like a deep link, and anything else - an address, a
     *  place name - just searches. Share payloads are usually "Check out X! https://..." so the
     *  link is fished out of the prose first. */
    fun openSharedText(raw: String) {
        if (raw.isNotBlank()) launchLink = true // read once, by openStartView
        val token = raw.trim().split(Regex("\\s+")).firstOrNull {
            MapLinkParser.isShareLink(it) || it.startsWith("http", ignoreCase = true) || it.startsWith("geo:", ignoreCase = true)
        }
        when {
            token != null && MapLinkParser.isShareLink(token) -> {
                _state.update { it.copy(query = token) }
                runSearch(token, _state.value.myLocation ?: _state.value.center)
            }
            token != null -> {
                val link = MapLinkParser.parse(token)
                if (link != null) openDeepLink(link)
                else runSearch(raw.trim(), _state.value.myLocation ?: _state.value.center)
            }
            raw.isNotBlank() -> {
                _state.update { it.copy(query = raw.trim()) }
                runSearch(raw.trim(), _state.value.myLocation ?: _state.value.center)
            }
        }
    }

    fun openDeepLink(link: MapLink) {
        launchLink = true
        linkMode = null
        // A trip still being looked up from an earlier link gives way to this one.
        linkTripJob?.cancel()
        clearLinkTrip()
        // A run's stop list fills the screen above everything a link opens, the Street View viewer
        // included, so the link closes it.
        closeRouteDetail()
        if (link.streetView && openStreetViewLink(link)) return
        // A `?cid=` link names a place without saying where or what it is (Vela's own share
        // links among them): Google's page rewrites it to the place's own URL, which opens like
        // any place link. Unresolved, a link with a point (`ll=`) opens that point.
        val cid = link.cid
        if (cid != null && link.query.isNullOrBlank() && link.featureId == null) {
            linkTripJob = viewModelScope.launch {
                val href = runCatching { cidResolver.resolve(cid) }.getOrNull()
                val place = href?.let { MapLinkParser.parse(it) }?.takeIf { !it.query.isNullOrBlank() || it.lat != null }
                diag.record("search", "link: cid ${if (place != null) "resolved" else "not resolved"}")
                linkTripJob = null // the link opened below must not cancel this job, which is its caller
                when {
                    place != null -> openDeepLink(place.copy(zoom = link.zoom ?: place.zoom, cid = null))
                    link.lat != null && link.lng != null -> openDeepLink(link.copy(cid = null))
                    // Unresolved: Google's pages are off ("Use Vela without Google") or did not answer.
                    else -> android.widget.Toast.makeText(appContext, R.string.map_link_unreadable, android.widget.Toast.LENGTH_LONG).show()
                }
            }
            return
        }
        // The user's choice for links (LinkAction): a plain location link can open directions,
        // and either kind can start the drive once its route lands (the one-tap Start path, so
        // the precise-location and notification gates still apply).
        val action = app.vela.ui.LinkAction.mode.value
        val hasTarget = (link.lat != null && link.lng != null) || !link.query.isNullOrBlank()
        if (link.directions || (action != app.vela.ui.LinkAction.PLACE && hasTarget)) {
            if (action == app.vela.ui.LinkAction.START) { autoStartOnRoute = true; autoStartAsksTolls = true }
            diag.record("search", "link: ${if (link.directions) "directions" else "location"}, action $action")
            openDirectionsLink(link)
            return
        }
        // A place link with no coordinate carries its feature id, whose first half is an S2 cell
        // near the place (issue #796): the search is biased there, not to the phone, so a link to
        // another city finds its place, and the hit whose id matches is the one that opens.
        val cell = if (link.lat == null || link.lng == null) MapLinkParser.featureCell(link.featureId) else null
        val near = link.lat?.let { la -> link.lng?.let { ln -> LatLng(la, ln) } } ?: cell
        val q = link.query
        when {
            !q.isNullOrBlank() -> {
                _state.update { it.copy(query = q, center = near ?: it.center, centerZoom = link.zoom) }
                runSearch(q, near ?: _state.value.myLocation ?: _state.value.center)
                val key = app.vela.core.data.TakeoutCsv.featureKey(link.featureId)
                if (key != null) pickLinkHit(q, key) else if (near != null) anchorLinkSearch(q, near, link.pinned)
            }
            near != null -> {
                onMapLongPress(near)
                // A long-press is always at an on-screen point, so it never moves the camera. A
                // deep link's point can be anywhere: fly there too (honoring its z= when given),
                // or the sheet opens for a place the map isn't showing (the camera stayed home on
                // every geo: URI, cold or warm).
                // The zoom goes in AFTER the pin: dropping a pin clears it, and a second pin
                // drop that once followed this line threw every link's z= away.
                _state.update { it.copy(center = near, centerZoom = link.zoom) }
            }
        }
    }

    /**
     * A Street View link (issue #847): the map moves to its point and the in-app viewer opens on
     * the panorama it names, or on the nearest one, facing the link's heading. False when Street
     * View is not offered (Google turned off) or the link has neither a point nor a panorama, so
     * the caller opens it as a plain point instead.
     */
    private fun openStreetViewLink(link: MapLink): Boolean {
        if (app.vela.ui.GoogleFree.on.value) return false
        val at = link.lat?.let { la -> link.lng?.let { ln -> LatLng(la, ln) } }
        val pano = link.panoId
        if (at == null && pano == null) return false
        diag.record("search", "link: street view${if (pano != null) " by pano" else ""}")
        if (at != null) _state.update { it.copy(center = at, centerZoom = 18.0) }
        val heading = link.heading?.let { ((it % 360.0) + 360.0) % 360.0 }
        loadStreetView(faceHeading = heading, panoIdHint = pano, nearLocation = at) {
            pano?.let { dataSource.streetViewByPano(it) } ?: at?.let { dataSource.streetView(it) }
        }
        return true
    }

    /** A place link carries the place's feature id: once the search by its name lands, the hit whose
     *  id matches opens, so a chain's other branches are passed over. Nothing matching leaves the
     *  results as they are. */
    private fun pickLinkHit(label: String, key: String) {
        val job = searchJob ?: return
        viewModelScope.launch {
            job.join()
            val s = _state.value
            if (s.query != label || s.navigating || s.directionsOpen) return@launch
            val hit = app.vela.core.data.TakeoutCsv.byKey(s.results, key) ?: return@launch
            android.util.Log.i("VelaLink", "place link: opened the hit by feature id among ${s.results.size}")
            if (s.selected?.id != hit.id) selectPlace(hit)
        }
    }

    /**
     * A link that names something at a point (`geo:lat,lng?q=Name`, what contacts, calendars and
     * messengers send). The name is searched near the point; when nothing found is anywhere
     * near it, the point itself opens under the link's name. The sender gave a position, and a
     * namesake across the world is not what it meant. A category ("restaurants" near a point)
     * finds places close by and is left alone. A [pinned] link (`q=lat,lng(Label)`) named the
     * point itself: it opens there even when places of that name are nearby.
     */
    private fun anchorLinkSearch(label: String, at: LatLng, pinned: Boolean = false) {
        val job = searchJob ?: return
        viewModelScope.launch {
            job.join()
            val s = _state.value
            if (s.query != label || s.navigating || s.directionsOpen) return@launch
            // The place itself: a hit of exactly the link's name at its point (a shared place, whose
            // point is the place's own) opens over the list of the name's other branches.
            val named = s.results.filter { app.vela.core.util.PlaceNames.same(it.name, label) && it.location.distanceTo(at) <= LINK_NAMED_HIT_M }
                .minByOrNull { it.location.distanceTo(at) }
            if (named != null) {
                if (s.selected?.id != named.id) selectPlace(named)
                return@launch
            }
            if (!pinned && s.results.any { it.location.distanceTo(at) <= LINK_ANCHOR_MAX_M }) return@launch
            // The search may have opened its far top hit already: only that, or nothing, is replaced.
            if (!pinned && s.selected != null && s.results.none { it.id == s.selected.id }) return@launch
            android.util.Log.i("VelaLink", "named point${if (pinned) " (pinned)" else ""}: ${s.results.size} result(s), no place of that name at it; showing the point")
            _state.update { it.copy(results = emptyList(), status = null, resultsMoreQuery = null, query = "") }
            selectContactPlace(Place(id = "pin:${at.lat},${at.lng}", name = label, location = at))
        }
    }

    // A DIRECTIONS link from another app (issue #632: Telegram's Directions button, Google's Maps
    // URLs, google.navigation:) opens the route chooser on its destination. The travel mode it
    // names rides to the next routeToSelected as a one-shot; the mode is not made sticky, since
    // the link chose it, not the user. A link with a start or stops is a trip (openTripLink).
    @Volatile private var linkMode: TravelMode? = null

    /** The trip of a link that carried points dragged onto its route: every point between start
     *  and end in travel order, the stops and the dragged ones, for the trip to [dest] (from
     *  [origin], or from here when null). [route] goes through all of them while the trip is
     *  still the link's, and they ride on as the route's plan, so a drive passes the dragged
     *  points as silent stops. */
    private class LinkPlan(val points: List<LatLng>, val dest: LatLng, val origin: LatLng?)
    @Volatile private var linkPlan: LinkPlan? = null

    private fun openDirectionsLink(link: MapLink) {
        val me = _state.value.myLocation
        linkMode = link.mode
        // A start at (or near) where the user is means "from here", which is the chooser's default.
        val start = link.origin?.takeUnless { o ->
            val la = o.lat; val ln = o.lng
            la != null && ln != null && me != null && me.distanceTo(LatLng(la, ln)) < LINK_ORIGIN_HERE_M
        }
        var places = 0; var dragged = 0
        val stops = link.stops.filter { if (it.via) dragged++ < LINK_VIAS_MAX else places++ < app.vela.core.nav.SavedRoutes.MAX_STOPS }
        if (places > app.vela.core.nav.SavedRoutes.MAX_STOPS) flashStatus(appContext.getString(R.string.stops_max, app.vela.core.nav.SavedRoutes.MAX_STOPS))
        diag.record("search", "directions link: dest ${if (link.lat != null) "point" else "name"}, " +
            "start ${if (start == null) "here" else "given"}, ${stops.count { !it.via }} stop(s), ${stops.count { it.via }} dragged point(s), mode ${link.mode ?: "sticky"}")
        // A trip, not just a place to go: every place of it is shown and looked up at once.
        if (start != null || stops.isNotEmpty()) { openTripLink(link, start, stops); return }
        val la = link.lat; val ln = link.lng
        if (la != null && ln != null) {
            val pt = LatLng(la, ln)
            _state.update { it.copy(center = pt, centerZoom = link.zoom) }
            viewModelScope.launch {
                // Only a directions link or a pinned one (a name given with its own point) pairs a
                // name with that place's own coordinate. Another place or geo: link's point can be
                // the sharer's map center or a "near here" hint.
                val place = (if (link.directions || link.pinned) linkPin(link) else null)
                    ?: runCatching { dataSource.reverseGeocode(pt) }.getOrNull()?.copy(location = pt)
                    ?: Place(id = "pin:$la,$ln", name = appContext.getString(R.string.mapvm_dropped_pin), location = pt)
                selectPlace(place)
                routeToSelected()
            }
        } else {
            val q = link.query ?: return
            openDirectionsOnResult = true
            _state.update { it.copy(query = q) }
            runSearch(q, me ?: _state.value.center)
        }
    }

    /** A place of a directions link that came with its name and its own coordinate (the link's
     *  data blob): used as it is, with no lookup. */
    private fun linkPin(o: MapLink): Place? {
        val la = o.lat ?: return null; val ln = o.lng ?: return null
        val name = o.query?.takeIf { it.isNotBlank() } ?: return null
        return Place(id = "pin:$la,$ln", name = name, location = LatLng(la, ln))
    }

    /** One place of a directions link: a name with its own coordinate is used as it is, a bare
     *  coordinate becomes a pin with its address looked up, and a name or address is searched
     *  near [near] and its first hit taken. An address the search does not carry is asked of
     *  Google's autocomplete, which geocodes it, and with no connection the downloaded places and
     *  addresses answer. Null when a name finds nothing. */
    private suspend fun linkPlace(o: MapLink, near: LatLng?): Place? {
        linkPin(o)?.let { return it }
        val la = o.lat; val ln = o.lng
        if (la != null && ln != null) {
            val pt = LatLng(la, ln)
            // A trip of many bare points can wait for each name (Nominatim, when it answers, can
            // be spaced a second apart): a point not named by LINK_PIN_NAME_MS is a dropped pin,
            // still found.
            return runCatching { kotlinx.coroutines.withTimeoutOrNull(LINK_PIN_NAME_MS) { dataSource.reverseGeocode(pt) } }.getOrNull()?.copy(location = pt)
                ?: Place(id = "pin:$la,$ln", name = appContext.getString(R.string.mapvm_dropped_pin), location = pt)
        }
        val q = o.query?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val bias = plausibleBias(near)
        val hits = runCatching { dataSource.search(q, bias, rankFrom = bias).places }.getOrNull().orEmpty()
        val address = app.vela.core.data.OfflineAddressStore.looksLikeAddress(q)
        fun carries(p: Place) = app.vela.core.util.AddressQuery.matches(q, p.name, p.address)
        if (address) {
            hits.firstOrNull(::carries)?.let { return it }
            runCatching { dataSource.suggest(q, bias).places.firstOrNull(::carries) }.getOrNull()?.let { return it }
        }
        return hits.firstOrNull() ?: runCatching { offlineSearch(q, bias).firstOrNull() }.getOrNull()
    }

    private var linkTripJob: Job? = null

    /** [linkPlace] with a deadline, so a name nothing answers for cannot hold the whole trip: an
     *  unfindable stop took 20 s on a Pixel 4a. The lookup runs unstructured, because a deadline
     *  only interrupts at a suspension point and a blocked request would outlive it. */
    private suspend fun linkPlaceWithin(o: MapLink, near: LatLng?): Place? {
        val lookup = kotlinx.coroutines.CoroutineScope(Dispatchers.IO).async { runCatching { linkPlace(o, near) }.getOrNull() }
        return kotlinx.coroutines.withTimeoutOrNull(LINK_PLACE_TIMEOUT_MS) { lookup.await() }.also { if (it == null) lookup.cancel() }
    }

    /** Where each of the trip's stops sat among the link's stops, while the trip is still the
     *  link's own. A stop found later ([findLinkStop]) goes back in at its place. */
    private var linkStopSlots: List<Int> = emptyList()
    /** The link stop being searched for, -1 when none. */
    private var linkFindSlot = -1

    init { LinkTrip.find = ::findLinkStop; LinkTrip.pickStart = ::beginPickOrigin }

    /** "Search for it" on a stop the link named and nothing answered for: the stop search opens
     *  on the link's own words, and the pick lands where the link had the stop ([addStop]). */
    fun findLinkStop(slot: Int) {
        val row = LinkTrip.view.value?.stops?.getOrNull(slot)?.takeIf { it.lookup == LinkTrip.Lookup.NOT_FOUND } ?: return
        beginPickStop()
        linkFindSlot = slot
        onQueryChange(row.label)
    }

    /** The destination and stops a link's trip ended up with, so [route] can drop the card's
     *  not-found note as soon as the trip is edited into something else. */
    private var linkTripFor: Pair<LatLng, List<LatLng>>? = null

    /** The endpoints card goes back to the trip as it is: no loading rows, no not-found note. */
    private fun clearLinkTrip() {
        app.vela.ui.place.LinkTrip.view.value = null
        app.vela.ui.place.LinkTrip.asking.value = null
        linkTripFor = null
        linkStopSlots = emptyList()
        linkFindSlot = -1
    }

    /**
     * A directions link with a start or stops, a trip planned elsewhere (most often on a desktop).
     * It used to open on the destination alone, searched like a typed "navigate to", and the start
     * and stops were looked up one after another once that route was on screen, so the trip
     * arrived in pieces seconds apart and looked like it had not worked. Now the chooser opens at
     * once on the whole trip, every place shown by what the link calls it, each looking itself up
     * (the destination first, so the rest are searched near it, then all the others together),
     * and the trip is routed ONCE when every place has answered. A place that finds nothing stays
     * on the card as not found, and the route goes on through the rest; with no destination there
     * is no trip, and the status says which name found nothing.
     */
    private fun openTripLink(link: MapLink, start: MapLink?, all: List<MapLink>) {
        linkMode = null // this trip sets its own mode; a later Directions must not inherit it
        // A drive is under way: the trip's chooser would open under the nav bar and its card over
        // the turn banner. It says so instead.
        if (_state.value.navigating) { flashStatus(appContext.getString(R.string.link_trip_while_navigating)); return }
        linkTripJob?.cancel(); routeJob?.cancel(); searchJob?.cancel(); suggestJob?.cancel()
        openDirectionsOnResult = false
        linkPlan = null
        val mids = all.filter { !it.via }
        LinkTrip.view.value = LinkTrip.View(start?.let { LinkTrip.Row(it.label) }, mids.map { LinkTrip.Row(it.label) }, LinkTrip.Row(link.label))
        linkTripFor = null
        val mode = link.mode ?: stickyTravelMode()
        val (avTolls, avHighways, avFerries) = stickyAvoid()
        _state.update {
            it.copy(
                selected = null, query = "", results = emptyList(), suggestions = emptyList(), querySuggestions = emptyList(), localSuggestions = emptyList(),
                status = null, searching = false,
                directionsOpen = true, directionsReversed = false, directionsOrigin = null, directionsWaypoints = emptyList(),
                pickingOrigin = false, pickingDest = false, pickingStop = false, pickOnMap = null, alongRouteDest = null,
                editingStops = false, showSteps = false, previewStepIndex = null,
                routes = emptyList(), activeRoute = null, transit = emptyList(), transitLoading = false, modeEtas = emptyMap(),
                travelMode = mode, avoidTolls = avTolls, avoidTollsTrip = false, avoidHighways = avHighways, avoidFerries = avFerries,
                routeTrafficRequested = false, openSavedRouteId = null,
            )
        }
        syncRoutingAvoid()
        syncRouteTraffic()
        voice.neural?.warmUp() // the drive's opener should not wait on the voice loading
        fun mark(update: (LinkTrip.View) -> LinkTrip.View) { LinkTrip.view.value = LinkTrip.view.value?.let(update) }
        fun found(p: Place?) = if (p != null) LinkTrip.Lookup.FOUND else LinkTrip.Lookup.NOT_FOUND
        linkTripJob = viewModelScope.launch {
            val t0 = android.os.SystemClock.elapsedRealtime()
            val dest = linkPlaceWithin(link, _state.value.myLocation ?: _state.value.center)
            mark { it.copy(destination = it.destination.copy(lookup = found(dest))) }
            if (dest == null) {
                clearLinkTrip()
                _state.update { it.copy(directionsOpen = false) }
                showStatus(appContext.getString(R.string.intent_place_not_found, link.label))
                return@launch
            }
            val near = dest.location
            val startJob = start?.let { o -> async { linkPlaceWithin(o, near).also { p -> mark { it.copy(origin = it.origin?.copy(lookup = found(p))) } } } }
            val midJobs = mids.mapIndexed { i, o ->
                async {
                    linkPlaceWithin(o, near).also { p ->
                        mark { v -> v.copy(stops = v.stops.mapIndexed { j, r -> if (j == i) r.copy(lookup = found(p)) else r }) }
                    }
                }
            }
            val startPlace = startJob?.await()
            val midPlaces = midJobs.map { it.await() }
            // Backed out while it looked: nothing to open.
            if (!_state.value.directionsOpen || LinkTrip.view.value == null) return@launch
            val stops = midPlaces.filterNotNull()
            android.util.Log.i("VelaLink", "trip link: ${stops.size} of ${mids.size} stop(s) found, start ${if (start == null) "here" else if (startPlace != null) "found" else "not found"}, in ${android.os.SystemClock.elapsedRealtime() - t0} ms")
            val chosenMode = _state.value.travelMode // the mode tabs work while the places load
            // The destination's sheet behind the chooser, as any directions has (Back returns to it).
            selectPlace(dest)
            _state.update {
                it.copy(
                    directionsOpen = true, directionsReversed = false, directionsOrigin = startPlace, directionsWaypoints = stops,
                    travelMode = chosenMode, routeTrafficRequested = false, openSavedRouteId = null,
                )
            }
            // Points dragged onto the route on a desktop ride along in travel order with the
            // stops that were found, so the route goes the way it was drawn.
            if (all.any { it.via }) {
                var k = 0
                val points = all.mapNotNull { m ->
                    if (m.via) m.lat?.let { la -> m.lng?.let { ln -> LatLng(la, ln) } } else midPlaces.getOrNull(k++)?.location
                }
                linkPlan = LinkPlan(points, dest.location, startPlace?.location)
            }
            val v = LinkTrip.view.value
            if (v == null || v.notFound.isEmpty()) clearLinkTrip()
            else {
                LinkTrip.view.value = v.copy(resolving = false)
                linkTripFor = dest.location to stops.map { it.location }
                linkStopSlots = midPlaces.withIndex().filter { it.value != null }.map { it.index }
                // A place of the planned trip is missing: say so in a dialog, one place at a time.
                LinkTrip.asking.value = v.nextMissing()
            }
            route(chosenMode)
        }
    }

    /** Open [p]. [lookup] false opens it as it is, asking nothing about it (Home and Work). [frame]
     *  aims the camera there in place of [p]'s point and `Place.areaZoom` (an area a search opens
     *  on its own, `OpenFarName.frame`). */
    fun selectPlace(p: Place, lookup: Boolean = true, frame: app.vela.core.search.OpenFarName.Frame? = null) {
        // A custom map's planned route, picked from the list: its line's own sheet.
        if (p.id.startsWith(ROUTE_ROW_ID)) {
            shapeForRow(p)?.let { openShape(it, p.location); _state.update { s -> s.copy(center = p.location) } }
            return
        }
        // A business that hides its address has no point to go to: never a stop, an end or Home.
        if (app.vela.core.search.UnlocatedPlaces.has(p)) {
            val st = _state.value
            if (st.navigating || st.alongRouteDest != null || st.pickingStop || st.pickingDest || st.pickingOrigin || st.assigningShortcut != null) return
        }
        // A saved place's own pin on the map is only its id, name and point. It opens the way the
        // saved list opens it, which finds its listing: it opened as a name and an address, with
        // no rating, hours or photos (issue #1039).
        if (lookup && p.featureId == null && !_state.value.navigating && _state.value.alongRouteDest == null) {
            _state.value.saved.firstOrNull { it.id == p.id && it.location == p.location }?.let { selectSaved(it); return }
        }
        // An address picked as Home or Work is a point, like one starred from its sheet: its
        // street is its name, and the label's line needs it in the address (issue 736).
        if (_state.value.assigningShortcut != null && consumeAssign(SavedPlace.of(p).copy(bare = isAddressPick(p)))) return
        // NAVIGATING: a pick from the in-nav search-along-route list becomes a stop on the
        // LIVE drive - the normal selection path below would null activeRoute/open sheets
        // that nav's bottom slot doesn't render. Google's in-nav pick does the same. ONLY
        // a results pick though: every map tap during a drive funnels here too (ambient
        // dots, resolved POIs), and a stray tap used to silently pin itself onto the route
        // (user 2026-07-14). With no results list open, a tap during nav does nothing.
        if (_state.value.navigating) {
            when {
                _state.value.results.isNotEmpty() -> addStopDuringNav(p)
                // Tap-to-stop (off by default): the first tap only OFFERS the place; the card's
                // button is the second tap that changes the drive.
                app.vela.ui.MapPoiPrefs.navTapPlaces.value -> offerNavTapStop(p)
            }
            return
        }
        // Search-along-route pick: the tapped place becomes a STOP on the stashed trip (Google's
        // flow), not a new destination — tapping "Directions" on it used to silently replace the
        // whole trip. Restore the destination first so the panel reopens showing the real trip;
        // picking the destination itself just returns to the panel (a stop AT the destination is
        // nonsense).
        _state.value.alongRouteDest?.let { dest ->
            _state.update { it.copy(selected = dest, alongRouteDest = null) }
            if (p.id != dest.id && p.location != dest.location) addStop(p)
            else _state.update { it.copy(directionsOpen = true, results = emptyList(), query = "") }
            return
        }
        if (_state.value.pickingStop) { addStop(p); return }
        if (_state.value.pickingDest) { setDirectionsDestination(p); return }
        if (_state.value.pickingOrigin) { setDirectionsOrigin(p); return }
        suggestJob?.cancel()
        routeJob?.cancel() // a directions fetch in flight must not resurrect the stale panel
        _state.update {
            it.copy(
                // The sheet's distance is from the user while the fix is live (ShownDistance): a map
                // dot's own is from the point the dots were fetched around. A result along the route
                // keeps its distance along the route (RouteCorridor), the number its card showed.
                // A business that hides its address leaves the map where it is: its point is a stand-in.
                selected = withListNote(app.vela.core.search.ShownDistance.of(p, if (it.navigating || it.alongRouteDest != null) null else app.vela.core.search.ShownDistance.from(it.myLocation, it.myLocationStale))), center = frame?.center ?: if (app.vela.core.search.UnlocatedPlaces.has(p)) it.center else p.location, centerZoom = frame?.zoom ?: p.areaZoom(), reviews = emptyList(), suggestions = emptyList(), querySuggestions = emptyList(), localSuggestions = emptyList(),
                placesHere = placesAt(p, it.results), loadingDetails = false, photosLoading = false,
                // Picking a NEW place while a route chooser is open closes it: the chooser
                // belonged to the previous destination and kept covering the fresh place
                // (the along-route / pick-origin / pick-stop flows early-return above).
                directionsOpen = false, routes = emptyList(), activeRoute = null,
                transit = emptyList(), transitLoading = false, showSteps = false,
                stopDepartures = null, stopDeparturesLoading = false, stopDeparturesFor = null,
            )
        }
        if (lookup) {
            requestReviews(p)
            fetchPhotos(p)
            // A star or a list entry kept from a map label before its listing was known looks the
            // listing up first; the details fetch follows with it, or without it on a miss.
            if (!(p.featureId == null && keptAwaiting(p.id, p.location) && relinkKept(p, detailsOnMiss = true))) fetchPlaceDetails(p)
            fetchStopDepartures(p)
        }
        backfillOfflineAddress(p)
        rememberRecentPlace(SavedPlace.of(p).let { if (lookup) it else it.copy(bare = true) })
        showViewedCopy(p)
    }

    /** Whether a star or a list entry kept from the map label [id] at [at] still has no listing. */
    private fun keptAwaiting(id: String, at: LatLng): Boolean {
        if (!app.vela.core.model.LabelPlace.isLabel(id)) return false
        val st = _state.value
        return st.saved.any { it.awaitsListing && app.vela.core.model.LabelPlace.same(it.id, it.location, id, at) } ||
            st.lists.any { l -> l.places.any { it.awaitsListing && app.vela.core.model.LabelPlace.same(it.id, it.location, id, at) } }
    }

    /** [listing] goes onto the star and the list entries kept from the label [heldId] at [at]
     *  ([app.vela.core.data.linkSaved], [app.vela.core.data.linkListing]). The name kept for the
     *  place is not touched. */
    private fun linkKept(heldId: String, at: LatLng, listing: Place) {
        if (!keptAwaiting(heldId, at)) return
        val starred = savedStore.link(heldId, at, listing)
        val lists = listStore.link(heldId, at, listing)
        _state.update {
            it.copy(
                saved = if (starred) savedStore.saved() else it.saved,
                lists = lists, results = if (lists !== it.lists) refreshedOpenList(it, lists) ?: it.results else it.results,
            )
        }
    }

    /**
     * Looks up the listing of an open place that was kept from a map label before its listing
     * was known: starred or put in a list while the tap was still resolving, or with no
     * connection ([app.vela.core.model.LabelPlace]). Without it such a place reopens as a name
     * on a point every time. A listing that agrees by name ([app.vela.core.data.keptLabelListing])
     * fills the sheet and is written back ([linkKept]); the kept id and name stay on the sheet,
     * so the star and the list marks hold. Nothing is asked offline or with Google off, and the
     * lookup runs only when the place is opened. True when it started.
     */
    /**
     * What Google lists on a saved point, for the sheet's "Also at this location": the point's
     * address is searched and the listings within [SAVED_ENRICH_SAME_SPOT_M] of it kept. The point
     * itself stays the place that is open (discussion #681); a tap on a row opens the listing.
     */
    private fun listingsAtPoint(p: Place) {
        if (googleOff() || !isOnline()) return
        val query = p.address?.takeIf { it.isNotBlank() } ?: p.name
        if (query.isBlank()) return
        viewModelScope.launch {
            fun onSpot(hits: List<Place>) = hits.filter { c -> c.isListing() && c.location.distanceTo(p.location) <= SAVED_ENRICH_SAME_SPOT_M }.take(6)
            // The address search answers with the address itself more often than with the shop
            // on it, so the places around the spot are asked next.
            val searched = runCatching { dataSource.searchOnce(query, p.location) }.getOrDefault(emptyList())
            val around = if (onSpot(searched).isEmpty()) runCatching { dataSource.nearbyPlaces(p.location, 150.0) }.getOrDefault(emptyList()) else emptyList()
            val here = onSpot(searched).ifEmpty { onSpot(around) }
            fun nearest(l: List<Place>) = l.minOfOrNull { it.location.distanceTo(p.location) }?.toInt() ?: -1
            android.util.Log.i("VelaTap", "saved point reopened: ${here.size} listings at the spot; search ${searched.size} hits (${searched.count { it.isListing() }} listings, nearest ${nearest(searched)} m), around ${around.size} (${around.count { it.isListing() }} listings, nearest ${nearest(around)} m)") // never a name
            if (here.isEmpty()) return@launch
            _state.update { s -> if (s.selected?.id == p.id) s.copy(placesHere = here) else s }
        }
    }

    private fun relinkKept(p: Place, detailsOnMiss: Boolean): Boolean {
        if (googleOff() || p.name.isBlank()) return false
        // "Look up tapped places on Google" off covers an open-data place opened from a list too.
        if (p.id.startsWith(app.vela.core.model.LabelPlace.OPEN) && !app.vela.ui.MapPoiPrefs.lookupTappedPlaces.value) return false
        viewModelScope.launch {
            val hit = runCatching {
                // A stop or a junction is never the listing of a business label (see onPoiTap).
                val listings = dataSource.searchOnce(p.name, p.location).filter { c ->
                    c.isListing() && c.category?.let { isTransitCategory(it) || it.lowercase() in JUNCTION_CATEGORIES } != true
                }
                app.vela.core.data.keptLabelListing(p.name, p.location, p.address, listings)
            }.getOrNull()
            android.util.Log.i("VelaTap", "kept label reopened: " + if (hit != null) "listing found" else "no listing agreed") // never the name
            if (hit == null) {
                if (detailsOnMiss && isPlaceholder(_state.value.selected, p)) fetchPlaceDetails(p)
                return@launch
            }
            linkKept(p.id, p.location, hit)
            if (!isPlaceholder(_state.value.selected, p)) return@launch
            val shown = withListNote(fromHere(hit.copy(id = p.id, name = p.name)))
            _state.update { if (isPlaceholder(it.selected, p)) it.copy(selected = shown) else it }
            requestReviews(shown)
            fetchPhotos(shown)
            fetchPlaceDetails(shown)
            fetchStopDepartures(shown)
        }
        return true
    }

    /** Transit-station category words (English + a few common ones). The board fetch is gated on
     *  these to avoid a WebView load on every ordinary place; the parser returns null anyway for a
     *  place with no board, so a miss here just means no board, never a wrong one. */
    private val TRANSIT_CAT_COMPILED = Regex(
        """station|stop|subway|metro|transit|transport|\bhub\b|\bbus\b|train|\brail\b|tram|light rail|terminal|ferry|""" +
            """bahnhof|haltestelle|gare|estaci|estaç|stazione|fermata|estação|estação|halte|stanice|""" +
            """지하철|driehoek|û|вокзал|станц|остановка|停|駅|车站|車站|""" +
            // The gaps issue #71 exposed (a Hebrew-locale stop's category is "תחנת אוטובוס" and
            // nothing here matched): Hebrew stems + the app languages that were missing entirely.
            """תחנ|אוטובוס|רכבת|מסוף|רציף|""" + // he: stop/station stem, bus, rail, terminal, platform
            """arrêt|parada|paragem|hållplats|przystanek|dworzec|зупинка|станція|megálló|állomás|pályaudvar|""" +
            """stație|statie|gară|autogară""", // ro
        RegexOption.IGNORE_CASE,
    )

    // Categories that must NOT count as transit even though a gate word matches - "Gas station" /
    // "Charging station" / "Fire station" all contain "station", and the board fetch is by
    // PROXIMITY now, so a fuel stop beside a bus stop showed that stop's departures (device report
    // 2026-07-13). Localized like the gate: fuel/EV/emergency/broadcast words across the app
    // languages.
    private val NON_TRANSIT_CAT_COMPILED = Regex(
        """gas|fuel|petrol|filling|gasolin|benzin|essence|carburant|paliw|бензин|заправ|азс|tank|""" +
            """station-service|servicio|serviço|servizio|加油|ガソリン|주유|דלק|""" +
            """charging|laadstation|ladestation|recharge|recarga|ricarica|зарядн|טעינה|充电|充電|benzinărie|benzinarie|încărcare|incarcare|""" +
            """fire|police|power|pumping|weigh|radio|television|\btv\b|pompiers|bomberos|feuerwehr""",
        RegexOption.IGNORE_CASE,
    )

    /** Category words of a stop that is not a station: a bus, coach or ferry stop. Such a place's
     *  board comes from the nearest stop of its own kind, and any other transit place's from the
     *  nearest station ([Transitous.stopAt]), so a bus stop beside a station keeps its own board. */
    private val NOT_STATION_CAT_COMPILED = Regex(
        """bus|coach|otobüs|otobûs|автобус|λεωφορ|אוטובוס|حافل|اتوبوس|バス|公交|公車|巴士|버스|बस|รถเมล์|รถบัส|strætó|karozz|""" +
            """ferry|fähr|färja|ferje|ferge|veerpont|traghett|паром|מעבורת|フェリー|渡轮|渡輪|페리""",
        RegexOption.IGNORE_CASE,
    )

    // Remote-overridable via the signed calibration bundle (transitCategoryWords /
    // transitExcludeWords / transitNotStationWords - each term joins one case-insensitive
    // alternation): a missing or wrong word in some language becomes a config edit, not an app
    // release. Falls back to the compiled regexes when absent or unbuildable.
    @Volatile private var TRANSIT_CAT = TRANSIT_CAT_COMPILED
    @Volatile private var NON_TRANSIT_CAT = NON_TRANSIT_CAT_COMPILED
    @Volatile private var NOT_STATION_CAT = NOT_STATION_CAT_COMPILED

    /** Whether a transit place of this category is a station rather than a bus, coach or ferry stop.
     *  No category counts as a station. */
    private fun isStationCategory(cat: String?): Boolean = cat == null || !NOT_STATION_CAT.containsMatchIn(cat)

    /** The Transitous stop or station a place at [at] stands for, with its board; null when
     *  Transitous has no board there. The stop goes to [startBoardRefresh], which asks it again. */
    private suspend fun transitousBoardAt(at: LatLng, station: Boolean): Pair<app.vela.core.data.transit.Transitous.MapStop, app.vela.core.model.StopDepartures>? =
        withContext(Dispatchers.IO) {
            runCatching {
                val stop = app.vela.core.data.transit.Transitous.stopAt(http, at.lat, at.lng, station)
                stop?.let { s -> app.vela.core.data.transit.Transitous.boardFor(http, s, app.vela.ui.DemoClock.epochSec())?.let { s to it } }
            }.getOrNull()
        }

    /** The ONE transit-category predicate: a gate word must match AND no exclusion word may. A
     *  bike-share or bike rental category is never a stop, whatever the published lists hold
     *  ([BikeShareStations.isBikeCategory]). */
    private fun isTransitCategory(cat: String): Boolean =
        TRANSIT_CAT.containsMatchIn(cat) && !NON_TRANSIT_CAT.containsMatchIn(cat) && !BikeShareStations.isBikeCategory(cat)

    /** Push the calibration bundle's keyword-table overrides into their consumers (called at init
     *  and again after the remote refresh). Absent fields leave the compiled tables in place. */
    private fun adoptKeywordTables() {
        val cal = calibration.current()
        app.vela.core.data.google.parse.SearchParser.remoteClosedWords = cal.statusClosedWords
        app.vela.core.data.google.parse.SearchParser.remoteOpenWords = cal.statusOpenWords
        app.vela.core.data.google.parse.StopDeparturesParser.remoteIndices = cal.stopBoardIndices
        TRANSIT_CAT = cal.transitCategoryWords?.takeIf { it.isNotEmpty() }?.let { words ->
            runCatching { Regex(words.joinToString("|"), RegexOption.IGNORE_CASE) }.getOrNull()
        } ?: TRANSIT_CAT_COMPILED
        NON_TRANSIT_CAT = cal.transitExcludeWords?.takeIf { it.isNotEmpty() }?.let { words ->
            runCatching { Regex(words.joinToString("|"), RegexOption.IGNORE_CASE) }.getOrNull()
        } ?: NON_TRANSIT_CAT_COMPILED
        NOT_STATION_CAT = cal.transitNotStationWords?.takeIf { it.isNotEmpty() }?.let { words ->
            runCatching { Regex(words.joinToString("|"), RegexOption.IGNORE_CASE) }.getOrNull()
        } ?: NOT_STATION_CAT_COMPILED
        app.vela.core.data.transit.Transitous.bikeShareSkip = cal.bikeShareSkip.orEmpty().map { it.trim() }.filter { it.isNotEmpty() }.toSet()
    }

    /** The nearest LIVE transit-category listing to [at] among [results], within [radiusM]. Shared by the
     *  stop-icon tap and the intersection board re-resolve - the one predicate for "the operating stop". */
    private fun nearestLiveStop(results: List<Place>, at: LatLng, radiusM: Double = 250.0): Place? =
        results.asSequence()
            .filter { !it.permanentlyClosed && it.location.distanceTo(at) < radiusM }
            .filter { p -> p.category?.let { isTransitCategory(it) } == true }
            .minByOrNull { it.location.distanceTo(at) }

    /** A transit stop's live departure board, from the station's own place page (keyless, anonymous).
     *  Only fired for places whose category reads like a transit stop AND that carry a feature id
     *  (needed for the `?cid=` deep-link); guarded to the still-selected place when it returns. */
    private var boardRefreshJob: kotlinx.coroutines.Job? = null

    /** Keep a Transitous board fresh while its sheet is open: re-query the open feed every 30 s
     *  (one small JSON call, same cadence as the countdown clock) and swap the board in place.
     *  It asks for the very [stop] the first board came from, so a station keeps every line its
     *  board opened with. Ends itself the moment the selection changes. Google-page boards are NOT
     *  refreshed - that path is a full WebView load, and its realtime drift is the price of the
     *  fallback. */
    private fun startBoardRefresh(selId: String, stop: app.vela.core.data.transit.Transitous.MapStop) {
        boardRefreshJob?.cancel()
        boardRefreshJob = viewModelScope.launch {
            while (true) {
                kotlinx.coroutines.delay(30_000)
                // Backgrounding with a stop sheet open used to keep this polling every 30 s
                // (viewModelScope outlives the screen). Park until the app is visible again;
                // the first tick after coming back refreshes immediately.
                app.vela.ui.AppVisibility.foreground.first { it }
                if (_state.value.selected?.id != selId) return@launch
                val fresh = withContext(Dispatchers.IO) {
                    runCatching { app.vela.core.data.transit.Transitous.boardFor(http, stop, app.vela.ui.DemoClock.epochSec()) }.getOrNull()
                }
                android.util.Log.i("VelaDepartures", "refresh lines=${fresh?.lines?.size ?: -1} ids=${app.vela.core.data.transit.Transitous.boardIds(stop).size}")
                if (fresh != null && fresh.lines.isNotEmpty()) {
                    _state.update { st ->
                        if (st.selected?.id == selId) st.copy(stopDepartures = fresh, stopDeparturesFor = selId) else st
                    }
                }
            }
        }
    }

    private fun fetchStopDepartures(p: Place) {
        // A bike-share station's category says "station", which reads as transit: it has no board.
        if (p.id.startsWith(BikeShareStations.ID_PREFIX)) return
        val cat = p.category ?: ""
        val isTransit = isTransitCategory(cat)
        val isIntersection = cat.contains("intersection", ignoreCase = true)
        if (!isTransit && !isIntersection) return
        if (offlineNow()) { showCachedBoard(p); return }
        // A place with no Google listing (an open-data stop, any tap with Google off) still gets its
        // board: Transitous needs only the coordinate. Only the Google-page fallbacks need the id
        // (user 2026-09-22: the id check used to come first, so those places never got a board).
        val fid = p.featureId?.takeIf { it.contains(":") }
        fun owns(st: MapUiState) = if (fid != null) st.selected?.featureId == fid else st.selected?.id == p.id
        // PRIMARY: Transitous (open GTFS + realtime, keyless). One proximity lookup at the place's own
        // coordinate - no name correlation against Google/OSM at all - and unlike Google's anonymous
        // page it returns EVERY route at the stop (a hub's parent station merges all its bays). The
        // Google blob paths below stay as the fallback where Transitous has no coverage.
        _state.update { if (owns(it)) it.copy(stopDeparturesLoading = true, stopDeparturesFor = p.id) else it }
        viewModelScope.launch {
            // A stop named for its corner can be Google's "Intersection": a street stop, never a station.
            val found = transitousBoardAt(p.location, station = isTransit && isStationCategory(cat))
            val board = found?.second
            android.util.Log.i("VelaDepartures", "transitous lines=${board?.lines?.size ?: -1} ids=${found?.first?.let { app.vela.core.data.transit.Transitous.boardIds(it).size } ?: 0}")
            if (found != null && board != null && board.lines.isNotEmpty()) {
                withContext(Dispatchers.IO) { transitBoardCache.put(p.location.lat, p.location.lng, board) }
                _state.update { st ->
                    if (!owns(st)) st
                    else st.copy(stopDepartures = board, stopDeparturesLoading = false, stopDeparturesFor = p.id, stopDeparturesCachedAt = null)
                }
                startBoardRefresh(p.id, found.first)
                return@launch
            }
            // The Google fallbacks need a Google listing and Google itself.
            if (fid == null || googleOff()) {
                _state.update { st -> if (owns(st)) st.copy(stopDeparturesLoading = false) else st }
                return@launch
            }
            // FALLBACK: the Google place-page blob (agency-dependent, one route at hubs - but better
            // than nothing where the open feeds lack the agency).
            when {
                isTransit -> fetchBoardFrom(fid, selectedFid = fid, ownerId = p.id)
                // A stop named by its corner resolves to Google's "Intersection" entity, whose own page
                // has no board - re-resolve to the co-located stop listing (device 2026-07-13).
                else -> resolveIntersectionStopBoard(p)
            }
        }
    }

    /** No connection: show the board this stop had the last time it was fetched, marked with when,
     *  so the routes, headsigns and colors are there and nobody reads an old time as a live one. */
    private fun showCachedBoard(p: Place) {
        viewModelScope.launch {
            val hit = withContext(Dispatchers.IO) { runCatching { transitBoardCache.get(p.location.lat, p.location.lng) }.getOrNull() }
            _state.update { st ->
                if (st.selected?.id != p.id) st
                else if (hit == null) st.copy(stopDeparturesLoading = false)
                else st.copy(stopDepartures = hit.board, stopDeparturesLoading = false, stopDeparturesFor = p.id, stopDeparturesCachedAt = hit.at)
            }
        }
    }

    /** Fetch a transit stop's board from its own [boardFid] and attach it to the still-selected place
     *  ([selectedFid]). Feature-id-gated so a slow fetch can't land on a place the user has moved off. */
    private fun fetchBoardFrom(boardFid: String, selectedFid: String?, ownerId: String) {
        _state.update { if (it.selected?.featureId == selectedFid) it.copy(stopDeparturesLoading = true, stopDeparturesFor = ownerId) else it }
        viewModelScope.launch {
            val board = runCatching { webStopDepartures.fetch(boardFid) }.getOrNull()
            android.util.Log.i("VelaDepartures", "board lines=${board?.lines?.size ?: -1}")
            _state.update { st ->
                if (st.selected?.featureId != selectedFid) st
                else st.copy(stopDepartures = board?.takeIf { it.lines.isNotEmpty() }, stopDeparturesLoading = false, stopDeparturesFor = ownerId, stopDeparturesCachedAt = null)
            }
        }
    }

    /** [p] resolved to an "Intersection", but a bus stop usually sits at the same corner as its own Google
     *  listing. Search "<name> bus stop" near the corner (the transit-hint trick onPoiTap uses), take the
     *  nearest LIVE transit-category listing within 80 m, and pull its board onto [p]'s sheet. No stop -> no
     *  board (a plain intersection just shows nothing, as before). */
    private fun resolveIntersectionStopBoard(p: Place) {
        val selectedFid = p.featureId
        _state.update { if (it.selected?.featureId == selectedFid) it.copy(stopDeparturesLoading = true, stopDeparturesFor = p.id) else it }
        viewModelScope.launch {
            val stopFid = runCatching {
                // A junction's own point sits back from the stops on each approach, so use a generous radius
                // (~250 m): a REAL co-located stop measured 89 m from its junction point (device 2026-07-13,
                // just past the old 80 m cut - exactly why boards never showed), while another junction's
                // stops sit ~575 m out. 250 m catches the right one without grabbing a neighbor's.
                // Name-first, then a bare proximity query: OSM and Google often NAME the same stop
                // differently ("A & B" vs "B & A", Hwy vs the road's name), and a name-keyed search
                // can miss even when the listing is right there.
                val byName = nearestLiveStop(dataSource.search("${p.name} bus stop", p.location).places, p.location)
                val stop = byName ?: nearestLiveStop(dataSource.search("bus stop", p.location).places, p.location)
                stop?.featureId?.takeIf { it.contains(":") }
            }.getOrNull()
            if (stopFid == null) {
                _state.update { st -> if (st.selected?.featureId == selectedFid) st.copy(stopDeparturesLoading = false) else st }
                return@launch
            }
            val board = runCatching { webStopDepartures.fetch(stopFid) }.getOrNull()
            android.util.Log.i("VelaDepartures", "intersection stop board lines=${board?.lines?.size ?: -1}")
            _state.update { st ->
                if (st.selected?.featureId != selectedFid) st
                else st.copy(stopDepartures = board?.takeIf { it.lines.isNotEmpty() }, stopDeparturesLoading = false, stopDeparturesFor = p.id)
            }
        }
    }

    /** Tap a route on the departure board -> show its stop timeline with times (issue #71 follow-up).
     *  Reuses the PROVEN transit-itinerary parser: a directions query from this stop toward the route's
     *  destination returns a ride leg whose board/intermediate/alight stops already carry per-stop times.
     *  No new keyless scraping. Needs the line's headsign (its destination) to aim the query. */
    fun openRouteDetail(line: app.vela.core.model.StopDepartureLine) {
        val origin = _state.value.selected?.location ?: return
        val title = listOfNotNull(line.label, line.headsign?.takeIf { it.isNotBlank() }).joinToString(" · ")
        _state.update { it.copy(routeDetailLoading = true, routeDetailTitle = title, routeDetail = null) }
        routeDetailJob?.cancel()
        routeDetailJob = viewModelScope.launch {
            // PRIMARY: the GTFS trip itself. Transitous boards stamp each departure with its tripId,
            // and /trip returns that run's REAL stop sequence with per-stop realtime and CANCELED
            // flags straight from the agency feed - exact where the itinerary reuse below has to
            // guess at a matching leg, and no headsign geocode at all. Google-fallback boards carry
            // no tripId, and a failed trip fetch falls through to the itinerary path.
            val tapped = line.upcoming.firstOrNull { it.tripId != null }
            val tripId = tapped?.tripId
            val gtfs = tripId?.let {
                withContext(Dispatchers.IO) {
                    runCatching {
                        app.vela.core.data.transit.Transitous.tripStops(http, it, origin.lat, origin.lng, tapped.epochSec)
                    }.getOrNull()
                }
            }
            android.util.Log.d("VelaRouteDetail", "gtfs=${gtfs != null} tripId=${tripId != null}")
            val step = gtfs ?: itineraryStep(line, origin)
            _state.update {
                if (step == null) { flashStatus(appContext.getString(R.string.route_detail_unavailable)); it.copy(routeDetailLoading = false) }
                else it.copy(routeDetail = step, routeDetailLoading = false)
            }
        }
    }

    /** The pre-GTFS fallback for the stop timeline: geocode the line's headsign near the stop and
     *  reuse a transit itinerary's ride leg of the same line (`BoardRide`). Used for Google-fallback
     *  boards (their departures carry no tripId) and when the trip fetch fails. Null when no leg is
     *  the tapped line: no stop list beats another line's. */
    private suspend fun itineraryStep(line: app.vela.core.model.StopDepartureLine, origin: LatLng): TransitStep? {
        val dest = line.headsign?.takeIf { it.isNotBlank() } ?: return null
        // Aim at the route's destination (geocode the headsign near the stop), then ride transit there.
        // A bare headsign is often ambiguous ("Richmond" is a city district AND a far-off city), so
        // prefer a candidate that is itself a transit place (station/airport/terminal) and, among
        // those, the one nearest the tapped stop - a sanity filter that rejects a same-named place
        // across the country. (The ride-leg match below is what pins the tapped line.)
        val cands = runCatching { dataSource.search(dest, origin).places }.getOrDefault(emptyList())
        val transitish = cands.filter { it.category?.let { c ->
            listOf("station", "transit", "stop", "airport", "terminal", "bart", "metro", "rail")
                .any { k -> c.contains(k, ignoreCase = true) }
        } == true }
        val destLoc = (transitish.minByOrNull { it.location.distanceTo(origin) }
            ?: cands.minByOrNull { it.location.distanceTo(origin) })?.location ?: return null
        val trips = transitTrips(origin, destLoc)
        val rides = trips.flatMap { it.steps }.filter { it.line != null && it.intermediateStops.isNotEmpty() }
        val step = app.vela.core.data.transit.BoardRide.pick(line.label, origin, rides)
        android.util.Log.d("VelaRouteDetail", "rides=${rides.size} matched=${step != null} (${step?.intermediateStops?.size} stops)")
        return step
    }

    fun closeRouteDetail() {
        // Cancel the in-flight lookup too: without this, dismissing the sheet (Back) mid-load lets the
        // fetch complete and set routeDetail = step, springing the full-screen sheet back open over
        // whatever the user moved on to (or flashing "unavailable" after they already left).
        routeDetailJob?.cancel()
        _state.update { it.copy(routeDetail = null, routeDetailLoading = false, routeDetailTitle = null) }
    }

    /** Tap a stop in the route timeline -> open THAT stop (its own departure board), so you can keep
     *  tapping through the network. Closes the route detail and selects the stop as a place. */
    fun openRouteStop(stop: app.vela.core.model.TransitStopTime) {
        val loc = stop.location ?: return
        closeRouteDetail()
        // Pass a transit KIND (not just name+coord): without it, onPoiTap searched the bare stop name,
        // which Google resolves to the road JUNCTION - so tap-through kept throwing you to a corner
        // (device 2026-07-13). The hint makes it search "<name> transit stop" and prefer the live
        // stop listing, same as a map tap on the stop; its board then fires and the tap-through continues.
        onPoiTap(stop.name, loc, "transit stop")
    }

    private var routeDetailJob: kotlinx.coroutines.Job? = null

    private var streetViewJob: kotlinx.coroutines.Job? = null

    /** Open the in-app Street View for a place: resolve the nearest pano (keyless metadata), then
     *  stitch its tiles into the equirect the GL viewer textures. No coverage → a brief toast, no
     *  viewer. Two-stage state so the viewer can show a spinner while tiles load. */
    fun openStreetView(place: Place) {
        // COPY GOOGLE when we can: the search response's own SV thumbnail carries the exact pano id
        // + camera yaw the Google app opens (svPanoId/svYawDeg). Using them verbatim lands on the
        // same imagery, facing the same way - no picking, no aiming. The heuristics below are only
        // the fallback for places whose response ships no thumbnail.
        val pid = place.svPanoId
        if (pid != null) {
            loadStreetView(faceHeading = place.svYawDeg, panoIdHint = pid, nearLocation = place.location) { dataSource.streetViewByPano(pid) }
            return
        }
        loadStreetView(faceToward = place.location, nearLocation = place.location) {
            dataSource.streetView(place.location, preferStreet = svStreet(place))
        }
    }

    /** The street a place's panorama should stand on, so a mid-block geocode does not snap to the
     *  alley pano behind the building. For a business the street is in `address`; for a plain
     *  address result it is the `name` ("2005 5th Ave") and `address` is just the locality, so
     *  whichever actually parses to a street. */
    private fun svStreet(place: Place): String? = listOfNotNull(place.address, place.name)
        .firstOrNull { app.vela.core.data.google.StreetViewParser.streetOf(it) != null }

    /** Walk to a neighboring pano (arrow tap): fetch it BY ID so it's epoch-exact - a
     *  nearest-location lookup snapped to a different-year capture (green May imagery under a
     *  "December 2022" label). The new pano carries its own neighbors + history, so you keep
     *  walking. Face the way you walked (the link's bearing) so it reads as moving forward. */
    fun moveStreetView(link: app.vela.core.model.StreetViewLink) =
        loadStreetView(faceHeading = link.bearingDeg, panoIdHint = link.panoId, nearLocation = LatLng(link.lat, link.lng)) { dataSource.streetViewByPano(link.panoId) }

    /** Tap on the mini-map while Street View is open: jump the viewer to the nearest pano at the
     *  tapped point (pegman-drop), looking toward what was tapped. */
    fun moveStreetViewTo(location: LatLng) =
        loadStreetView(faceToward = location, nearLocation = location) { dataSource.streetView(location) }

    /**
     * @param faceToward when set, the initial camera faces from the resolved pano TOWARD this point
     *   (the place we opened Street View on), so you look at the address, not the pano's capture
     *   heading. @param faceHeading an explicit initial heading (used when walking).
     */
    private fun loadStreetView(
        faceToward: app.vela.core.model.LatLng? = null,
        faceHeading: Double? = null,
        // Offline cache routing: an id open (thumbnail/walk/time-travel) hits the
        // stored pano directly; a location open (place/pegman) takes the nearest
        // cached pano. Both are just hints - a miss falls through to the fetch.
        panoIdHint: String? = null,
        nearLocation: app.vela.core.model.LatLng? = null,
        fetch: suspend () -> app.vela.core.model.StreetViewPano?,
    ) {
        streetViewJob?.cancel()
        _state.value.streetViewBitmap?.recycle()
        _state.update {
            it.copy(streetViewLoading = true, streetViewHistorical = false,
                // keep the old pano/bitmap on screen under the spinner while moving; a fresh open
                // has none anyway.
                )
        }
        streetViewJob = viewModelScope.launch {
            // The network is always asked first. The saved copy is only for when it gives nothing:
            // deciding "offline" up front and skipping the request showed "no imagery" on streets
            // that have it whenever the phone's offline guess was wrong.
            val fetched = runCatching { fetch() }.getOrNull()
            val cachedMeta = if (fetched != null) null else withContext(Dispatchers.IO) {
                val dir = svCacheDir()
                panoIdHint?.let { app.vela.core.data.StreetViewCache.loadMeta(dir, it) }
                    ?: nearLocation?.let { app.vela.core.data.StreetViewCache.nearest(dir, it) }
            }
            val raw = fetched ?: cachedMeta
            if (raw == null) {
                _state.update { it.copy(streetViewLoading = false, streetView = null, streetViewBitmap = null) }
                flashStatus(appContext.getString(if (offlineNow()) R.string.street_view_offline else R.string.street_view_none))
                return@launch
            }
            // Aim the opening view like Google: look ACROSS the street at the building, not down the
            // road. The metadata heading is the street's direction, so snap to the road-PERPENDICULAR
            // on the target's side, then let the real bearing nudge it toward the facade - clamped to
            // +-40 deg so a road-snapped geocode (bearing points down the street) can't swing the view
            // down the road. On a move we just face the way we walked (faceHeading).
            val facing = faceToward?.let { target ->
                // Tapped (nearly) the pano's own spot - a bearing to a coincident point is noise;
                // fall through to the capture heading (down the street), the pegman-drop default.
                if (LatLng(raw.lat, raw.lng).distanceTo(target) < 8.0) return@let null
                val toTarget = LatLng(raw.lat, raw.lng).bearingTo(target)
                val perpA = (raw.headingDeg + 90.0).mod(360.0)
                val perpB = (raw.headingDeg + 270.0).mod(360.0)
                val perp = if (angleDiff(perpA, toTarget) <= angleDiff(perpB, toTarget)) perpA else perpB
                val nudge = (((toTarget - perp + 540.0) % 360.0) - 180.0).coerceIn(-40.0, 40.0)
                (perp + nudge).mod(360.0)
            } ?: faceHeading
            // initialFacingDeg carries the desired view; headingDeg must STAY the capture heading -
            // it's the texture's compass reference (overwriting it skewed the whole compass frame).
            val pano = if (facing != null) raw.copy(initialFacingDeg = facing) else raw
            _state.update {
                it.copy(streetView = pano, streetViewBitmap = null,
                    streetViewShownYear = pano.captureYear, streetViewShownMonth = pano.captureMonth,
                    streetViewHistorical = false)
            }
            // A two-tile picture first, so the next spot shows at once and sharpens when the full
            // level lands (32 tiles on a modern pano); the walk can go on from the preview.
            val full = if (fetched != null) async { runCatching { app.vela.streetview.StreetViewTiles.load(dataSource, pano) }.getOrNull() } else null
            if (full != null) launch {
                val quick = runCatching { app.vela.streetview.StreetViewTiles.load(dataSource, pano, app.vela.streetview.StreetViewTiles.PREVIEW_W) }.getOrNull()
                if (quick == null || full.isCompleted) { quick?.recycle(); return@launch }
                _state.update { it.copy(streetViewBitmap = quick, streetViewLoading = false) }
            }
            val live = full?.await()
            val bmp = live ?: savedStreetViewImage(pano.panoId)
            if (bmp == null) {
                _state.update { it.copy(streetViewLoading = false, streetView = null) }
                flashStatus(appContext.getString(if (offlineNow()) R.string.street_view_offline else R.string.street_view_none))
                return@launch
            }
            if (live != null) saveStreetView(pano, live)
            // The preview goes once the GPU has surely copied it (the upload runs on the next GL
            // frame; recycling under it would crash).
            val preview = _state.value.streetViewBitmap?.takeIf { it !== bmp }
            _state.update { it.copy(streetViewBitmap = bmp, streetViewLoading = false) }
            if (preview != null) viewModelScope.launch { kotlinx.coroutines.delay(2_000); preview.recycle() }
        }
    }

    private fun svCacheDir(): java.io.File = java.io.File(appContext.filesDir, "svcache")

    /** The stitched picture kept from an earlier visit, or null. */
    private suspend fun savedStreetViewImage(panoId: String): android.graphics.Bitmap? = withContext(Dispatchers.IO) {
        app.vela.core.data.StreetViewCache.loadImage(svCacheDir(), panoId)?.let { bytes ->
            runCatching { android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size) }.getOrNull()
        }
    }

    /** Keep a viewed pano on the phone (metadata + stitched equirect) so reopening
     *  it offline serves disk instead of an empty viewer. Same toggle as places. */
    private fun saveStreetView(pano: app.vela.core.model.StreetViewPano, bmp: android.graphics.Bitmap) {
        if (!app.vela.ui.OfflinePlaces.on.value) return
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                val dir = svCacheDir()
                app.vela.core.data.StreetViewCache.saveMeta(dir, pano)
                val out = java.io.ByteArrayOutputStream()
                if (!bmp.isRecycled && bmp.compress(android.graphics.Bitmap.CompressFormat.JPEG, 85, out))
                    app.vela.core.data.StreetViewCache.saveImage(dir, pano.panoId, out.toByteArray())
            }
        }
    }

    /** Go back (or forward) in time: load a historical capture's tiles by pano id, keeping the base
     *  pano's metadata (so the date picker + walk arrows return when you come back to the present). */
    fun timeTravelStreetView(time: app.vela.core.model.StreetViewTime) {
        val base = _state.value.streetView ?: return
        // Back to the capture already on screen: nothing to load, just relabel (and keep
        // the bitmap - the shared path below recycles it before fetching).
        if (!_state.value.streetViewHistorical && time.panoId == base.panoId) {
            _state.update { it.copy(streetViewLoading = false, streetViewHistorical = false, streetViewShownYear = time.year, streetViewShownMonth = time.month) }
            return
        }
        streetViewJob?.cancel()
        _state.value.streetViewBitmap?.recycle()
        val historical = time.panoId != base.panoId
        _state.update {
            it.copy(streetViewLoading = true, streetViewBitmap = null,
                streetViewShownYear = time.year, streetViewShownMonth = time.month,
                streetViewHistorical = historical)
        }
        streetViewJob = viewModelScope.launch {
            // The old capture has its OWN pyramid shape (pre-2016 = 416·2^z, not 512·2^z, and
            // sometimes fewer levels) and its OWN heading (epochs differ by up to 180 deg) -
            // loading its tiles on the base pano's grid left BLACK BANDS over part of the sphere,
            // and keeping the base heading rotated the historical view. Fetch its metadata by id;
            // if that fails, the base pyramid is the best remaining guess.
            val histLive = if (time.panoId == base.panoId) base else runCatching { dataSource.streetViewByPano(time.panoId) }.getOrNull()
            val hist = histLive ?: withContext(Dispatchers.IO) { app.vela.core.data.StreetViewCache.loadMeta(svCacheDir(), time.panoId) }
            val live = runCatching {
                if (hist != null) app.vela.streetview.StreetViewTiles.load(dataSource, hist)
                else app.vela.streetview.StreetViewTiles.load(dataSource, time.panoId, base.tileSize, base.levelDims)
            }.getOrNull()
            val bmp = live ?: savedStreetViewImage(time.panoId)
            if (bmp == null) {
                // Fall back to the present rather than a black screen.
                _state.update {
                    it.copy(streetViewLoading = false, streetViewHistorical = false,
                        streetViewShownYear = base.captureYear, streetViewShownMonth = base.captureMonth)
                }
                flashStatus(appContext.getString(R.string.street_view_none))
                return@launch
            }
            _state.update {
                // Keep the BASE metadata (arrows/dates come back with the present) but adopt the
                // DISPLAYED capture's heading - it's the texture's compass reference. Guard on
                // identity: a close/reopen mid-fetch must not get the old heading stamped on it.
                val sv = it.streetView?.takeIf { cur -> cur.panoId == base.panoId }
                    ?.copy(headingDeg = (hist ?: base).headingDeg) ?: it.streetView
                it.copy(streetView = sv, streetViewBitmap = bmp, streetViewLoading = false)
            }
            // A capture loaded from the network is kept for offline time travel. A metadata-less
            // load still goes under the time id so a revisit finds it.
            if (live != null) {
                saveStreetView(hist ?: base.copy(panoId = time.panoId, captureYear = time.year, captureMonth = time.month), live)
            }
        }
    }

    fun closeStreetView() {
        streetViewJob?.cancel()
        _state.value.streetViewBitmap?.recycle()
        _state.update {
            it.copy(streetView = null, streetViewBitmap = null, streetViewLoading = false,
                streetViewShownYear = null, streetViewShownMonth = null, streetViewHistorical = false)
        }
    }

    /** A place with no street line (a POI that OSM or Overture gave no address, most US chains, or a
     *  saved place kept without one) shows a bare sheet. Reverse-geocode its location against the
     *  on-device address index (nearest mapped house, else nearest street) so it still shows an
     *  address. Never asks Google: online, a Google listing gets its address from the detail fetch,
     *  and a saved place's location is not sent anywhere for this. Only when the place lacks one,
     *  and only if it's still the selected place when the lookup returns. */
    private fun backfillOfflineAddress(p: Place) {
        // Fire when there's no real street line, not only when address is fully blank: OSM often tags a POI
        // with just `addr:state`/`addr:city` (a chain came back as bare state initials), which is useless. Treat an
        // address with no digit (no house number) as "needs a street".
        // A street line with no city, state or ZIP gets those from the places around it too.
        val hasStreet = !p.address.isNullOrBlank() && p.address!!.any { it.isDigit() }
        if (hasStreet && !app.vela.core.data.OfflineAddressStore.needsLocality(p.address!!)) return
        if (isOnline() && p.featureId != null) return
        viewModelScope.launch {
            val addr = withContext(Dispatchers.IO) {
                val street = if (hasStreet) p.address else runCatching { addressStore.reverseGeocode(p.location) }.getOrNull()
                runCatching { addressStore.completeAddress(street, p.location) }.getOrNull() ?: street
            } ?: return@launch
            if (addr == p.address) return@launch
            _state.update { st ->
                val sel = st.selected
                if (sel?.id == p.id && sel.address == p.address) st.copy(selected = sel.copy(address = addr)) else st
            }
        }
    }

    /** Open a "People also search for" card: build a minimal Place from it and select it —
     *  reviews / photos / the full detail re-fetch then fill the rest in (we have its
     *  feature id + location, so the same enrichment that backfills any place applies). */
    fun openSimilar(s: app.vela.core.model.SimilarPlace) {
        selectPlace(
            Place(
                id = "g:" + s.name.hashCode() + ":" + (s.location.lat * 1e4).toInt(),
                name = s.name,
                location = s.location,
                rating = s.rating,
                featureId = s.featureId,
            ),
        )
    }

    /** Pull the rich details the keyless/list search trims — popular times, the
     *  editorial one-liner, and the owner's "From the owner" blurb — via a hidden
     *  WebView (the keyless OkHttp search is bot-degraded and strips them; a real
     *  browser engine isn't — see [WebPopularTimesFetcher]). Best-effort, applied
     *  only to fields we don't already have and only if it's still selected. */
    private fun fetchPlaceDetails(p: Place) {
        if (p.name.isBlank() || googleOff()) return
        // Fetch unless the place already looks complete. Beyond the three rich fields, a
        // missing review count / full weekly hours / address means this is a sparse summary
        // node (a suite/multi-tenant address snap) worth enriching from the focused re-fetch.
        // 2026-09-23: the editorial blurb and owner description used to be required too, and most
        // businesses have no owner description, so this hidden page loaded on nearly every tap.
        // The search reply already carries both when Google has them.
        val complete = p.popularTimes != null && p.reviewCount != null && !p.address.isNullOrBlank() && p.hours.size >= 2
        if (complete) { if (p.isListing()) app.vela.ui.PopularTimesHint.answered(true); thumbPano(p); return }
        _state.update { if (it.selected?.id == p.id) it.copy(loadingDetails = true) else it }
        viewModelScope.launch {
            // The details page is a search for "name address" run inside a warmed Google page. Sent
            // plainly the SAME search answers in full too, just not the first time: Google answers a
            // place's first request stripped (no review count, no popular times, one hours line) and
            // the same request seconds later complete (4a, 2026-09-23: 45 KB stripped, then 93 KB
            // with popular times, count and 7 hours lines, through OkHttp and Cronet alike). So: one
            // plain request, one retry if the reply is the stripped kind, and the page only when
            // both come back stripped. A complete reply without popular times means the place has
            // none; the page would not find any either.
            val missing = listOfNotNull(
                "popularTimes".takeIf { p.popularTimes == null }, "reviewCount".takeIf { p.reviewCount == null },
                "address".takeIf { p.address.isNullOrBlank() }, "hours".takeIf { p.hours.size < 2 },
            )
            suspend fun focusedSearch() = runCatching { dataSource.placeDetails(p) }.getOrNull()
            // A reply can carry the count and still lack popular times the place has (seen on the 4a).
            // With `searchPopularTimes` off that retries whenever popular times are missing; on, the
            // Search page fills them in, so only a stripped reply (no count) is retried.
            fun complete(f: app.vela.core.model.PlaceDetails?) = f != null && (f.popularTimes != null || f.reviewCount != null)
            val fidKey = p.featureId
            val cachedDetails = fidKey?.let { placeCacheGet(detailsCache, it, PlaceCacheDials.detailsMs()) }
            // Each reply is shown as it lands; only popular times wait on the retries.
            var focused = if (cachedDetails == null && tuneOn("nativeDetails")) focusedSearch()?.also { mergeDetails(p, it) } else null
            // Popular times come from the Search page below, so a reply with its count and no week is
            // final for the retries: they exist for a stripped reply, and each is a request plus a wait.
            fun retryFor(f: app.vela.core.model.PlaceDetails?) = f?.popularTimes == null && (!searchWeekOn() || !complete(f))
            if (placeTries() >= 2 && cachedDetails == null && tuneOn("nativeDetails") && retryFor(focused)) {
                delay(placeRetryWait(1))
                if (_state.value.selected?.id != p.id) return@launch
                focused = focusedSearch()?.also { mergeDetails(p, it) } ?: focused
            }
            if (placeTries() >= 3 && cachedDetails == null && tuneOn("nativeDetails") && retryFor(focused)) { // third and last
                delay(placeRetryWait(2))
                if (_state.value.selected?.id != p.id) return@launch
                focused = focusedSearch()?.also { mergeDetails(p, it) } ?: focused
            }
            val native = focused?.takeIf { complete(it) }
            android.util.Log.i("VelaPlaceLoad", "details: missing $missing; ${when { cachedDetails != null -> "cache"; native != null -> "plain search${if (native.popularTimes == null) " (no popular times at this place)" else ""}"; else -> "details page" }}${(cachedDetails ?: focused)?.atThisPlace?.size?.takeIf { it > 0 }?.let { "; $it at this place" } ?: ""}")
            // The details PAGE is a hidden WebView: its boot alone held the main thread 757 ms on a
            // 4a right after Start (a drive started from the sheet, Perfetto 2026-09-28). Not while
            // navigating; the sheet is behind the drive by then. Not with the route chooser up
            // either: the sheet is behind that too, a drive is the likely next tap, and the page
            // goes on working for some 20 s after its answer (two bursts of two to three cores'
            // worth on a 4a, which landed in the first seconds of a drive started promptly).
            val pageWanted = _state.value.let { !it.navigating && !it.directionsOpen }
            // Maps' limited view leaves popular times out of a complete reply too: the Search page
            // fills in the week (WebPopularTimesFetcher, `searchPopularTimes`).
            val shownWeek = cachedDetails?.popularTimes ?: native?.popularTimes ?: p.popularTimes
            val weekMissing = cachedDetails == null && native != null && shownWeek == null
            val searchWeek = weekMissing && searchWeekOn()
            val searchTimes = if (searchWeek && pageWanted) {
                runCatching { webPopularTimes.fetch(p, popularOnly = true) }.getOrNull()?.popularTimes
            } else null
            // Details still waiting on a week from the Search page (skipped during a drive or with the
            // route chooser up, failed, or none) are not kept: the next open asks the page again, and
            // the page's own cache holds a real "none" (PopularTimesCache).
            val keep = !(searchWeek && searchTimes == null)
            val d = cachedDetails
                ?: (native?.let { n -> searchTimes?.let { n.copy(popularTimes = it) } ?: n }
                    ?: (if (!pageWanted) null else runCatching { webPopularTimes.fetch(p) }.getOrNull()))
                    ?.also { if (fidKey != null && keep) placeCachePut(detailsCache, fidKey, it) }
            if (d != null) mergeDetails(p, d)
            // Only an answer counts: a fetch that failed or was skipped says nothing about charts.
            if (d != null && p.isListing() && !(searchWeek && !pageWanted)) app.vela.ui.PopularTimesHint.answered(d.popularTimes != null || p.popularTimes != null)
            _state.update { st -> if (st.selected?.id != p.id) st else st.copy(loadingDetails = false) }
            thumbPano(p)
        }
    }

    /**
     * The Street View thumbnail above the card, for a listing neither of whose search replies
     * named a panorama (some businesses had a thumbnail and some none, 2026-10-18): the nearest
     * panorama on the place's street, the lookup the Street View button makes, faced at the
     * place. Only for a Google listing, which Google was already asked about by name, so its
     * point tells Google nothing new; never for a tapped building or a dropped pin. Follows the
     * thumbnail's own gates (photos on, not on tap, Google on, online).
     */
    private fun thumbPano(p: Place) {
        val sel = _state.value.selected ?: return
        if (sel.id != p.id || sel.svPanoId != null || !sel.isListing() || sel.featureId?.contains(':') != true) return
        if (!app.vela.ui.LoadPhotos.on.value || app.vela.ui.PhotosOnTap.on.value || googleOff()) return
        viewModelScope.launch {
            val pano = runCatching { dataSource.streetView(sel.location, preferStreet = svStreet(sel)) }.getOrNull() ?: return@launch
            val yaw = LatLng(pano.lat, pano.lng).bearingTo(sel.location)
            _state.update { st ->
                val s = st.selected
                if (s?.id != p.id || s.svPanoId != null) st else st.copy(selected = s.copy(svPanoId = pano.panoId, svYawDeg = yaw))
            }
        }
    }

    /** Fill what the selected place is missing from [d]; the fuller hours list wins. */
    private fun mergeDetails(p: Place, d: app.vela.core.model.PlaceDetails) {
        _state.update { st ->
            val sel = st.selected
            if (sel?.id != p.id) st else st.copy(
                selected = sel.copy(
                    popularTimes = sel.popularTimes ?: d.popularTimes,
                    editorialSummary = sel.editorialSummary ?: d.editorialSummary,
                    ownerDescription = sel.ownerDescription ?: d.ownerDescription,
                    // Backfill only what the summary left blank; take the fuller hours list.
                    rating = sel.rating ?: d.rating,
                    reviewCount = sel.reviewCount ?: d.reviewCount,
                    ratingHistogram = sel.ratingHistogram ?: d.ratingHistogram,
                    hours = if (d.hours.size > sel.hours.size) d.hours else sel.hours,
                    // Google's address wins when it has a house number and the one showing has
                    // not: the on-device fill (backfillOfflineAddress) can land first with the
                    // nearest street alone, and on a numbered street that read as an address.
                    address = sel.address?.ifBlank { null }
                        ?.takeUnless { !app.vela.core.model.hasHouseNumber(it) && app.vela.core.model.hasHouseNumber(d.address) }
                        ?: d.address ?: sel.address,
                    phone = sel.phone ?: d.phone,
                    website = sel.website ?: d.website,
                    statusText = sel.statusText ?: d.statusText,
                    openNow = sel.openNow ?: d.openNow,
                    priceText = sel.priceText ?: d.priceText,
                    priceLevel = sel.priceLevel ?: d.priceLevel,
                    about = sel.about.ifEmpty { d.about },
                    featuredReview = sel.featuredReview ?: d.featuredReview,
                    updates = sel.updates.ifEmpty { d.updates },
                    // The pano and its heading travel together, so the yaw is never another view's.
                    svPanoId = sel.svPanoId ?: d.svPanoId,
                    svYawDeg = if (sel.svPanoId != null) sel.svYawDeg else d.svYawDeg,
                    // A map label opens on a summary that may lack both (issue #930).
                    category = sel.category ?: d.category,
                    temporarilyClosed = sel.temporarilyClosed || d.temporarilyClosed,
                ),
                // An address's own reply lists the businesses at it ("At this place"), ahead of
                // the search rows already shown there.
                placesHere = if (d.atThisPlace.isNotEmpty() && !sel.isListing()) app.vela.core.search.AddressBusinesses.merge(d.atThisPlace, st.placesHere) else st.placesHere,
            )
        }
        // A star put on this very sheet (same id, same name) before its details loaded was kept
        // as a point. The sheet is a listing now, so the mark comes off and it reopens as one.
        // Only a sheet with a feature id: a saved point reopened is a stub without one, and must
        // stay a point whatever lands on it.
        val open = _state.value.selected ?: return
        if (open.id != p.id) return
        if (!open.featureId.isNullOrBlank() && open.isListing() && _state.value.saved.any { it.isStarOf(open) }) {
            if (savedStore.setBare(open.id, false)) _state.update { it.copy(saved = savedStore.saved()) }
        }
        // A sparse autocomplete suggestion or map label lacked listing fields at tap time. Once
        // details fill those fields, arm the ReviewsOnTap prompt, or ask the feed now when the
        // Reviews tab is already on screen, instead of falling through to the hidden page.
        if (reviewsPendingFor?.let { it.id == open.id || it.featureId == open.featureId } == true &&
            (app.vela.ui.ReviewsOnTap.on.value || reviewsTabOpen) &&
            ReviewLoadPolicy.tryFeedFirst(
                fullSetting = app.vela.ui.FullPlaceLoad.on.value,
                nativeReviewFeed = reviewFeedOn(),
                feedAttempted = lightReviews != LightReviews.NONE,
                feedEligible = open.reviewFeedEligible(),
            )
        ) {
            if (app.vela.ui.ReviewsOnTap.on.value) {
                _state.update { st ->
                    if (st.selected?.id == open.id && st.reviews.isEmpty() && !st.reviewsLoading) {
                        st.copy(reviewsAwaitingTapFor = open.id)
                    } else st
                }
            } else {
                _state.update { st ->
                    if (st.selected?.id == open.id && st.reviews.isEmpty()) st.copy(reviewsLoading = true) else st
                }
                fetchReviewsLight(open)
            }
        }
    }

    /** Pull the full photo gallery by scraping the place's own Google Maps page
     *  ([WebPhotoFetcher]) and swap it in for the search response's ~1-photo preview.
     *  Sets [MapState.photosLoading] while in flight so the sheet can show "more coming".
     *  Best-effort: an empty/failed scrape leaves the preview untouched (no regression). */
    /** "More photos": the next gallery page, one request of 50 (a limited session gets 10; 2026-09-23). When the first batch
     *  came from the page walk instead (the RPC gave nothing), it walks the whole gallery. */
    fun loadAllPhotos() {
        val st = _state.value
        val p = st.selected ?: return
        val fid = p.featureId ?: return
        val token = st.photosNextToken
        if (token == null) {
            _state.update { it.copy(morePhotosFor = null) }
            fetchPhotos(p, full = true, force = true)
            return
        }
        if (st.photosLoading) return
        _state.update { it.copy(photosLoading = true) }
        viewModelScope.launch {
            var page = runCatching { dataSource.placePhotoPage(fid, token) }.getOrNull()
            if (page?.photos.isNullOrEmpty()) { // the same first-answer emptiness as the first page
                delay(placeRetryWait(1))
                if (_state.value.selected?.featureId != fid) { _state.update { it.copy(photosLoading = false) }; return@launch }
                page = runCatching { dataSource.placePhotoPage(fid, token) }.getOrNull()
            }
            android.util.Log.i("VelaPlaceLoad", "photos: next page ${page?.photos?.size ?: -1}${if (page?.photos.isNullOrEmpty()) ", walking the page" else ""}")
            if (page?.photos.isNullOrEmpty()) {
                // Asked for more and the RPC will not page: the page walk it is (a tap, not unasked).
                _state.update { it.copy(photosLoading = false, photosNextToken = null, morePhotosFor = null) }
                if (_state.value.selected?.featureId == fid) fetchPhotos(p, full = true, force = true)
                return@launch
            }
            _state.update {
                val sel = it.selected
                if (sel?.featureId != fid) it.copy(photosLoading = false)
                else {
                    val have = sel.photoUrls.toSet()
                    val add = page?.photos.orEmpty().filter { ph -> ph.url !in have }
                    it.copy(
                        selected = sel.copy(
                            photoUrls = sel.photoUrls + add.map { ph -> ph.url },
                            photoDates = sel.photoDates + add.map { ph -> ph.postedText },
                            photoCategories = sel.photoCategories + add.map { null },
                        ),
                        photosLoading = false,
                        photosNextToken = page?.nextToken,
                        morePhotosFor = if (page?.nextToken != null) fid else null,
                    )
                }
            }
        }
    }

    /** The Photos tab's Menu chip: walk the gallery for its categories, on tap only. */
    fun loadPhotoCategories() {
        val p = _state.value.selected ?: return
        if (_state.value.photosLoading) return
        _state.update { it.copy(morePhotosFor = null, photoWalkedFor = p.featureId) }
        fetchPhotos(p, full = true, force = true)
    }

    /** "Show photos" tapped ([app.vela.ui.PhotosOnTap]). */
    fun loadPhotosNow() {
        val p = _state.value.selected ?: return
        fetchPhotos(p, force = true)
    }

    private fun fetchPhotos(p: Place, full: Boolean = app.vela.ui.FullPlaceLoad.on.value, force: Boolean = false) {
        // "Load photos" off: never start the gallery scrape (it's the heaviest per-place
        // request); the sheet also hides the photo strip, so no loading flag either.
        if (!app.vela.ui.LoadPhotos.on.value || googleOff()) return
        // Satellite / bandwidth-constrained link (issue #235): the gallery walk is the single
        // heaviest per-place transfer, so it is the first thing to go. Everything else on the
        // sheet still loads - the place is still usable, just without photos.
        if (_state.value.lowData) return
        val fid = p.featureId
        if (fid.isNullOrBlank() || !fid.contains(":")) return
        if (app.vela.ui.PhotosOnTap.on.value && !force) {
            _state.update { if (it.selected?.featureId == fid) it.copy(photosAwaitingTapFor = fid, photosLoading = false) else it }
            return
        }
        _state.update { if (it.photosAwaitingTapFor == fid) it.copy(photosAwaitingTapFor = null) else it }
        // Only flash the loading shimmer for places LIKELY to have photos — a rated/reviewed
        // business or one with a preview already. A residential address (no rating, reviews, or
        // preview) shouldn't show a photo placeholder for a gallery it'll never have. We still
        // run the scrape silently in case it surprises us; we just don't promise photos.
        val photoWorthy = p.rating != null || p.reviewCount != null || p.photoUrls.isNotEmpty()
        _state.update { it.copy(photosNextToken = null) } // never page place B with place A's cursor
        if (photoWorthy) _state.update { if (it.selected?.featureId == fid) it.copy(photosLoading = true) else it }
        viewModelScope.launch {
            // FIRST BATCH = ONE REQUEST (2026-09-23): the gallery RPC (hspqX) answers a plain request
            // once it carries Calibration.rpcContext, with each photo's date. The page walk (a whole
            // Google web app) runs only for "More photos" (it adds the Menu tab), or when the RPC
            // gives nothing.
            if (!full && tuneOn("nativePlacePhotos")) {
                // A brand-new Google session answers its first seconds stripped (the slim flavor
                // nearbyPlaces heals too): one short, jittered retry of the ONE request beats
                // falling through to a whole page load (seen on the 4a: 0 photos, then 10).
                val cached = placeCacheGet(photoCache, fid, PlaceCacheDials.photosMs())
                var page = cached ?: runCatching { dataSource.placePhotoPage(fid) }.getOrNull()
                if (placeTries() >= 2 && page?.photos.isNullOrEmpty()) {
                    delay(placeRetryWait(1))
                    if (_state.value.selected?.featureId != fid) return@launch
                    page = runCatching { dataSource.placePhotoPage(fid) }.getOrNull()
                }
                if (placeTries() >= 3 && page?.photos.isNullOrEmpty()) { // a third try, later, before any page load
                    delay(placeRetryWait(2))
                    if (_state.value.selected?.featureId != fid) return@launch
                    page = runCatching { dataSource.placePhotoPage(fid) }.getOrNull()
                }
                val native = page?.photos.orEmpty()
                if (cached == null && page != null) app.vela.web.GoogleStanding.onPhotoPage(appContext, native.size, page.nextToken != null)
                android.util.Log.i("VelaPlaceLoad", "photos: ${if (cached != null) "cache" else "rpc"} ${native.size}${if (native.isEmpty()) ", nothing yet (More photos walks the page)" else ""}")
                if (native.isEmpty()) {
                    // Three empty answers: keep the search's hero photo and leave the page walk (a whole
                    // Google web app) to a tap on "More photos" rather than loading it unasked.
                    _state.update { st -> if (st.selected?.featureId == fid) st.copy(photosLoading = false, morePhotosFor = fid, photosNextToken = null) else st }
                    return@launch
                }
                if (page != null && native.isNotEmpty()) {
                    if (cached == null) placeCachePut(photoCache, fid, page)
                    _state.update { st ->
                        val sel = st.selected
                        if (sel?.featureId == fid) st.copy(
                            selected = sel.copy(photoUrls = native.map { it.url }, photoDates = native.map { it.postedText }, photoCategories = native.map { null }),
                            photosLoading = false,
                            morePhotosFor = if (page.nextToken != null) fid else null,
                            photosNextToken = page.nextToken,
                        ) else st
                    }
                    return@launch
                }
            }
            // The gallery has TWO keyless sources with complementary halves: the WebView page
            // walk carries the CATEGORY tags (the Menu tab) but no per-photo dates, while the
            // hspqX RPC carries each photo's POSTED DATE but no categories. Fire the cheap RPC
            // alongside the walk and join its dates onto the streamed photos by the stable
            // image id (the URL up to the size suffix both pipelines share), so a menu tile
            // can say how old the menu shot is (user 2026-07-11). No author anywhere keyless:
            // the RPC documents it's absent, and mining the page DOM for it isn't worth the
            // extra walking. Best-effort like everything else here.
            var rpcDates: Map<String, String> = emptyMap()
            // The RPC has answered zero photos to every keyless client since 2026-07-11 (bot-gated,
            // not drifted), so it is NOT sent by default: a request per place tap that can only
            // come back empty is Google contact for nothing. The `photoDatesRpc` tuning dial (1 =
            // on) revives it from the signed calibration if Google ever answers again.
            val datesJob = if (app.vela.ui.AppTune.value("photoDatesRpc", 1.0) < 0.5) null else launch {
                val rpc = runCatching { dataSource.placePhotos(fid) }.getOrDefault(emptyList())
                rpcDates = rpc.mapNotNull { ph -> ph.postedText?.let { ph.url.substringBefore('=') to it } }.toMap()
                // Join diagnostics (menu dates weren't showing, user 2026-07-11): how many photos
                // the RPC returned, how many carried dates, and a sample key from each side so a
                // key-namespace mismatch (gps-cs-s vs /p/) is visible at a glance in logcat.
                android.util.Log.i(
                    "VelaPhotoDates",
                    "rpc=${rpc.size} dated=${rpcDates.size} rpcKey=${rpc.firstOrNull()?.url?.substringBefore('=')?.takeLast(40)}",
                )
            }
            fun datesFor(photos: List<app.vela.core.model.Photo>): List<String?> {
                val joined = photos.map { it.postedText ?: rpcDates[it.url.substringBefore('=')] }
                android.util.Log.i(
                    "VelaPhotoDates",
                    "join walk=${photos.size} matched=${joined.count { it != null }} walkKey=${photos.firstOrNull()?.url?.substringBefore('=')?.takeLast(40)}",
                )
                return joined
            }
            // Photos STREAM in: the scraper reports the accumulated set whenever it grows, so the
            // strip fills progressively (first partial = the page's hero photos, ~1s after load)
            // instead of waiting ~20s for the full category walk. Monotonic (a partial never
            // shrinks the strip below the search preview) + feature-id/loading gated (a stale
            // partial can't touch the next place; the final result clears the flag in the same
            // atomic copy, so a straggler can't overwrite it — same pattern as review streaming).
            val gallery = runCatching {
                webPhotos.fetch(fid, count = if (full) 80 else FIRST_PHOTOS, early = !full, onPhotoDates = { pairs ->
                    // The walk mined per-photo dates from the place page itself (the dead RPC's
                    // replacement). Absolute Y-M-D entries get a localized short date; relative
                    // "N ago" strings pass through. Merged INTO the join map - the final apply
                    // (after the walk) restamps everything with whatever arrived.
                    val mined = pairs.mapNotNull { (u, d) ->
                        val text = if (Regex("^\\d{4}-\\d{1,2}-\\d{1,2}$").matches(d)) {
                            runCatching {
                                val p3 = d.split("-").map { it.toInt() }
                                java.time.LocalDate.of(p3[0], p3[1], p3[2])
                                    .format(java.time.format.DateTimeFormatter.ofLocalizedDate(java.time.format.FormatStyle.MEDIUM))
                            }.getOrNull()
                        } else d
                        text?.let { u.substringBefore('=') to it }
                    }.toMap()
                    if (mined.isNotEmpty()) rpcDates = mined + rpcDates // RPC (if ever revived) wins ties
                }, onHistogram = { counts ->
                    // The page's [5-star..1-star] review counts, grabbed in passing by the walk -
                    // drives the native histogram on the inline Reviews tab. Feature-id gated.
                    _state.update { st ->
                        val sel = st.selected
                        if (sel?.featureId == fid) st.copy(selected = sel.copy(ratingHistogram = counts)) else st
                    }
                }, onPartial = { part ->
                    if (part.isNotEmpty()) _state.update { st ->
                        val sel = st.selected
                        if (sel?.featureId == fid && st.photosLoading && part.size > sel.photoUrls.size) st.copy(
                            selected = sel.copy(photoUrls = part.map { it.url }, photoDates = datesFor(part), photoCategories = part.map { it.category }),
                        ) else st
                    }
                })
            }.getOrDefault(emptyList())
            // Wait for the date fetch before the final apply so the settled gallery is dated
            // even when the RPC was slower than the walk (partials may have gone out dateless).
            datesJob?.join()
            _state.update { st ->
                val sel = st.selected
                if (sel?.featureId == fid) st.copy(
                    selected = if (gallery.isNotEmpty()) sel.copy(photoUrls = gallery.map { it.url }, photoDates = datesFor(gallery), photoCategories = gallery.map { it.category }) else sel,
                    photosLoading = false,
                    // A first batch that filled up means there is more to walk.
                    morePhotosFor = if (!full && gallery.size >= FIRST_PHOTOS) fid else null,
                ) else st
            }
        }
    }

    // PER-PLACE CACHE (2026-09-23): reopening a place within a few hours costs Google nothing.
    // Photos and the review feed keep 6 h; details 15 min, because popular times carry the live
    // "busy right now". Process lifetime only, 80 places each, access order.
    private class PlaceCacheEntry<T>(val value: T, val at: Long)
    private fun <T> lru() = object : LinkedHashMap<String, PlaceCacheEntry<T>>(96, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, PlaceCacheEntry<T>>?) = size > 80
    }
    private val photoCache = lru<app.vela.core.data.google.parse.PhotoPage>()
    private val feedCache = lru<app.vela.core.data.google.parse.ReviewFeed>()
    private val detailsCache = lru<app.vela.core.model.PlaceDetails>()
    private fun <T> placeCacheGet(m: LinkedHashMap<String, PlaceCacheEntry<T>>, key: String, ttlMs: Long): T? = synchronized(m) {
        m[key]?.takeIf { System.currentTimeMillis() - it.at < ttlMs }?.value
    }
    private fun <T> placeCachePut(m: LinkedHashMap<String, PlaceCacheEntry<T>>, key: String, v: T) = synchronized(m) {
        m[key] = PlaceCacheEntry(v, System.currentTimeMillis())
    }

    /** Wait before retry [n] of a one-request place load (calibration `placeRetryMs`, default
     *  2500, plus `placeRetryStepMs` (1000) per later try), jittered. Google answers a place's first
     *  request stripped and the repeat in full; how long it takes to warm is Google's to change. */
    private fun placeRetryWait(n: Int): Long {
        return app.vela.core.util.Jitter.around((app.vela.ui.AppTune.value("placeRetryMs", 2500.0) + (n - 1) * app.vela.ui.AppTune.value("placeRetryStepMs", 1000.0)).toLong().coerceIn(0L, 20_000L))
    }

    /** How many tries a one-request place load gets before the page fallback (`placeTries`, 3). */
    private fun placeTries(): Int =
        if (!app.vela.ui.DetailsRetry.on.value) 1 else app.vela.ui.AppTune.value("placeTries", 3.0).toInt().coerceIn(1, 5)

    /** A remote kill switch in calibration `tuning` (1 = on, the compiled default; 0 = the old
     *  hidden-page path). The rollback lever for the one-request place loads. */
    private fun tuneOn(key: String, default: Boolean = true) = app.vela.ui.AppTune.on(key, default)

    /** "More reviews": the next page of the native feed, appended. */
    fun loadMoreReviews() {
        val st = _state.value
        val p = st.selected ?: return
        val fid = p.featureId ?: return
        val token = st.reviewsNextToken ?: return
        if (st.reviewsMoreLoading) return
        _state.update { it.copy(reviewsMoreLoading = true) }
        viewModelScope.launch {
            val page = runCatching { dataSource.reviewFeed(fid, app.vela.web.WebReviewsFetcher.reviewsHl(), token) }.getOrNull()
            android.util.Log.i("VelaPlaceLoad", "reviews: next page ${page?.reviews?.size ?: -1}")
            // The feed has no next page to give (a limited view): the page is the only way to more.
            // Search pages to the end, so its empty page is the end of the list.
            val sel = _state.value.selected
            // An answer with no reviews, not a failed request (that one keeps the token for a retry).
            if (page != null && page.reviews.isEmpty() && sel?.featureId == fid &&
                !app.vela.core.data.google.parse.SearchReviewParser.isSearchToken(token) &&
                ReviewLoadPolicy.scrape(ReviewLoadPolicy.Trigger.MORE, app.vela.ui.FullPlaceLoad.on.value, lightGave = false, alreadyScraped = fid in scrapedReviewsFor, reviewCount = sel.reviewCount)
            ) {
                _state.update { it.copy(reviewsMoreLoading = false, reviewsNextToken = null) }
                fetchReviews(sel, force = true)
                return@launch
            }
            _state.update {
                if (it.selected?.featureId != fid) it.copy(reviewsMoreLoading = false)
                else it.copy(
                    reviews = (it.reviews + page?.reviews.orEmpty()).distinctBy { r -> r.author to r.text },
                    reviewsNextToken = if (page == null) it.reviewsNextToken else page.nextToken,
                    reviewsMoreLoading = false,
                )
            }
        }
    }

    /** Pull full reviews for a place by its Google feature id (best-effort,
     *  applied only if it's still the selected place when they arrive). */
    private var reviewsJob: Job? = null
    /** The place whose page scrape is running now, until it has answered. */
    private var reviewsScrapeFid: String? = null
    /** Cancel the running review load. A scrape cut off before it answered did not read its place, so
     *  that place may be scraped again (the once-per-process mark is for a place the page has read). */
    private fun cancelReviewsJob() {
        reviewsJob?.cancel()
        reviewsScrapeFid?.let { scrapedReviewsFor.remove(it) }
        reviewsScrapeFid = null
    }

    /**
     * The reviews for [p], loaded only once the Reviews tab is on screen (2026-09-25): most taps
     * never scroll down to them. A tap arms [reviewsPendingFor] (shown as loading) and
     * [ensureReviews], called when the tab's area comes into view, starts it: the one-request review
     * feed ([fetchReviewsLight]) when [reviewFeedOn], else the hidden Google page (~137 Google
     * requests), which also runs when the feed comes back empty or limited ([ReviewLoadPolicy]).
     * Settings > Performance "Load all photos and reviews" ([app.vela.ui.FullPlaceLoad]) keeps the
     * eager hidden-page load.
     */
    private fun requestReviews(p: Place) {
        val onTap = app.vela.ui.ReviewsOnTap.on.value
        beginPlaceLoadTally(p)
        lightReviews = LightReviews.NONE
        lightLimited = false
        reviewsTabOpen = false
        if (ReviewLoadPolicy.scrape(ReviewLoadPolicy.Trigger.TAP, app.vela.ui.FullPlaceLoad.on.value, lightGave = false, alreadyScraped = false) && !onTap) {
            placeLoadFull = true
            reviewsPendingFor = null; fetchReviews(p); return
        }
        if (!app.vela.ui.ShowReviews.on.value || googleOff()) return
        cancelReviewsJob()
        reviewsPendingFor = p
        // Only a place the feed and the page both read: an address or a bare stop would spin forever.
        val google = !p.featureId.isNullOrBlank() && p.isListing() && !(p.rating == null && p.category?.let { isTransitCategory(it) } == true)
        // Loading, not empty: the tab must never flash "no reviews" before it has asked.
        _state.update { it.copy(reviews = emptyList(), reviewsLoading = google && !onTap, reviewsAwaitingTapFor = p.id.takeIf { google && onTap }, reviewsFound = 0, reviewsLimited = false, reviewsNextToken = null, reviewsMoreLoading = false) }
    }

    /** The one-request review feed is on: Google Search's pages (`searchReviews`) or Maps' `qv9Egd`
     *  feed (`nativeReviewFeed`). Both default 0; the Reviews tab then runs the hidden page. */
    private fun reviewFeedOn(): Boolean = tuneOn("searchReviews", default = false) || tuneOn("nativeReviewFeed", default = false)

    /** Popular times from Google Search's result page when Maps leaves them out (`searchPopularTimes`, default 0). */
    private fun searchWeekOn(): Boolean = tuneOn("searchPopularTimes", default = false)

    /** What the one-request feed did for the open place. */
    private enum class LightReviews { NONE, PENDING, OK, EMPTY }
    private var lightReviews = LightReviews.NONE
    /** The feed's list was a limited view (end flag, fewer reviews than the place has): opening the
     *  Reviews tab runs the full page once ([ReviewLoadPolicy]). */
    private var lightLimited = false
    /** The Reviews tab has come into view for the open place. */
    private var reviewsTabOpen = false
    /** Feature ids whose reviews the hidden page already scraped in this process. */
    private val scrapedReviewsFor = mutableSetOf<String>()
    /** What the hidden page scraped, per feature id, for [PlaceCacheDials.reviewsMs]: a reopened
     *  place shows it instead of scraping again. */
    private val scrapeCache = lru<List<Review>>()

    // One log line per tap: how many Google requests the load made, and which kind it was.
    private var placeLoadBase = 0
    private var placeLoadKinds: Map<String, Int> = emptyMap()
    private var placeLoadId: String? = null
    @Volatile private var placeLoadFull = false
    private var placeLoadJob: Job? = null

    private fun googleRequestsToday(): Int =
        app.vela.core.net.GoogleUsage.snapshot()[app.vela.core.net.GoogleUsage.today()]?.values?.sum() ?: 0

    private fun googleKindsToday(): Map<String, Int> =
        app.vela.core.net.GoogleUsage.snapshot()[app.vela.core.net.GoogleUsage.today()].orEmpty()

    /** Arm the tap's request tally; [logPlaceLoadTally] reads it once the loads have settled. */
    private fun beginPlaceLoadTally(p: Place) {
        placeLoadBase = googleRequestsToday()
        placeLoadKinds = googleKindsToday()
        placeLoadId = p.id
        placeLoadFull = false
        placeLoadJob?.cancel()
        placeLoadJob = viewModelScope.launch {
            delay(PLACE_LOAD_TALLY_MS)
            logPlaceLoadTally(p.id)
        }
    }

    /** `VelaPlaceLoad google requests: N (light|full)`: everything sent to Google since the tap
     *  (the app's own count, so a map settle in the same seconds is inside it). */
    private fun logPlaceLoadTally(placeId: String) {
        if (placeLoadId != placeId) return
        // The total stays first (tools read it); the kinds after it say where the requests went.
        android.util.Log.i("VelaPlaceLoad", "google requests: ${googleRequestsToday() - placeLoadBase} (${if (placeLoadFull) "full" else "light"})" +
            PlaceLoadTally.kindsSuffix(placeLoadKinds, googleKindsToday()))
    }

    private fun Place.reviewFeedEligible(): Boolean =
        app.vela.ui.ShowReviews.on.value && !googleOff() && !featureId.isNullOrBlank() && isListing() &&
            !(rating == null && category?.let { isTransitCategory(it) } == true)

    /** "Show reviews" tapped ([app.vela.ui.ReviewsOnTap]). */
    fun loadReviewsNow() {
        _state.update { it.copy(reviewsAwaitingTapFor = null, reviewsLoading = true) }
        reviewsTabOpen = true
        val p = _state.value.selected?.takeIf { sel ->
            reviewsPendingFor?.let { it.id == sel.id || it.featureId == sel.featureId } == true
        } ?: reviewsPendingFor
        if (p != null && ReviewLoadPolicy.tryFeedFirst(
                fullSetting = app.vela.ui.FullPlaceLoad.on.value,
                nativeReviewFeed = reviewFeedOn(),
                feedAttempted = lightReviews != LightReviews.NONE,
                feedEligible = p.reviewFeedEligible(),
            )
        ) {
            fetchReviewsLight(p)
        } else {
            startPendingReviews()
        }
    }

    /** The Reviews tab is on screen: start the reviews armed by [requestReviews] for the place still
     *  open. Idempotent; a place that changed in between is dropped. */
    fun ensureReviews() {
        // No hidden Google page while a drive is running: the sheet is behind the nav screen and
        // the page's WebView boot and script were on the drive's first seconds (Perfetto 2026-09-28).
        if (_state.value.navigating) return
        if (app.vela.ui.ReviewsOnTap.on.value) return
        reviewsTabOpen = true
        startPendingReviews()
    }

    private fun startPendingReviews() {
        val p = reviewsPendingFor ?: return
        // The tap's one-request feed is still out: the tab waits for it and the feed's own
        // finish calls back here if it came up empty or limited.
        if (lightReviews == LightReviews.PENDING) return
        // The feed can answer after a drive began: the page waits (still armed) for the tab to open again.
        if (_state.value.navigating) return
        val sel = _state.value.selected
        if (sel == null || (sel.id != p.id && sel.featureId != p.featureId)) { reviewsPendingFor = null; return }
        if (ReviewLoadPolicy.tryFeedFirst(
                fullSetting = app.vela.ui.FullPlaceLoad.on.value,
                nativeReviewFeed = reviewFeedOn(),
                feedAttempted = lightReviews != LightReviews.NONE,
                feedEligible = sel.reviewFeedEligible(),
            )
        ) {
            _state.update { st ->
                if (st.selected?.id == sel.id && st.reviews.isEmpty()) st.copy(reviewsLoading = true) else st
            }
            fetchReviewsLight(sel)
            return
        }
        val kept = sel.featureId?.let { placeCacheGet(scrapeCache, it, PlaceCacheDials.reviewsMs()) }
        // The feed was refused or held a moment ago: the page would be refused too, and would add to
        // the count that caused it. The tab stays armed and tries again once the hold is over.
        if (kept == null && reviewFeedOn() && app.vela.core.data.google.SearchRefusal.held()) {
            _state.update { if (it.selected?.featureId == sel.featureId && it.reviewsLoading) it.copy(reviewsLoading = false) else it }
            return
        }
        val scrape = ReviewLoadPolicy.scrape(
            ReviewLoadPolicy.Trigger.TAB, app.vela.ui.FullPlaceLoad.on.value,
            lightGave = lightReviews == LightReviews.OK, alreadyScraped = kept != null,
            lightLimited = lightLimited, reviewCount = sel.reviewCount,
        )
        reviewsPendingFor = null
        if (scrape) fetchReviews(sel)
        // No scrape (the page already read this place, or it has 0 reviews): show what the page
        // found, and the tab must not keep spinning on whatever the empty feed left.
        else _state.update {
            if (it.selected?.featureId != sel.featureId) it
            else if (kept != null && kept.size > it.reviews.size) it.copy(reviews = kept, reviewsLoading = false, reviewsLimited = false, reviewsNextToken = null)
            else if (it.reviewsLoading) it.copy(reviewsLoading = false) else it
        }
    }

    /**
     * The Reviews tab's first page as ONE feed request (a second after an empty first answer, which
     * is what a fresh Google session gives). The hidden page that costs about 137 requests is not
     * started here: it runs when the feed comes back empty or limited, or when "More reviews" gets
     * an empty page from Maps' feed ([ReviewLoadPolicy]). With [reviewFeedOn] false the tab scrapes
     * the page on arrival.
     */
    private fun fetchReviewsLight(p: Place) {
        if (!reviewFeedOn()) return
        // Same gates as the page: no section, no feed.
        if (!app.vela.ui.ShowReviews.on.value || googleOff()) return
        if (p.rating == null && p.category?.let { isTransitCategory(it) } == true) return
        if (!p.isListing()) return
        val fid = p.featureId?.takeIf { it.isNotBlank() } ?: return
        lightReviews = LightReviews.PENDING
        reviewsJob = viewModelScope.launch {
            val hl = app.vela.web.WebReviewsFetcher.reviewsHl()
            val cached = placeCacheGet(feedCache, fid, PlaceCacheDials.reviewsMs())
            // A canceled job must stop here, not read as "no feed" and write state over the new load.
            suspend fun feedOrNull() = try { dataSource.reviewFeed(fid, hl) } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (_: Throwable) { null }
            var feed = cached ?: feedOrNull()
            if (placeTries() >= 2 && feed?.reviews.isNullOrEmpty() && p.reviewCount != 0) {
                delay(placeRetryWait(1))
                if (_state.value.selected?.featureId != fid) return@launch
                feed = feedOrNull()
            }
            coroutineContext.ensureActive()
            if (_state.value.selected?.featureId != fid) return@launch
            // Limited view = the feed ends after a short list for a place that has more. The count
            // is read now: a tapped label's place gets its review count from the details that
            // arrive while the feed loads.
            val expected = _state.value.selected?.reviewCount ?: p.reviewCount ?: 0
            val limited = feed != null && ReviewLoadPolicy.feedLimited(feed.end, feed.reviews.size, expected, FIRST_REVIEWS)
            android.util.Log.i("VelaPlaceLoad", "reviews: ${if (cached != null) "cache" else "feed"} ${feed?.reviews?.size ?: -1}${if (limited) " (limited view)" else ""}")
            if (feed != null && feed.reviews.isNotEmpty()) {
                if (cached == null) placeCachePut(feedCache, fid, feed)
                lightReviews = LightReviews.OK
                lightLimited = limited
                // A limited list stays armed: the Reviews tab, once opened, runs the full page.
                if (!limited) reviewsPendingFor = null
                _state.update { it.copy(reviews = feed.reviews, reviewsLoading = false, reviewsFound = 0, reviewsLimited = limited, reviewsNextToken = feed.nextToken) }
                if (limited && reviewsTabOpen) startPendingReviews()
            } else {
                lightReviews = LightReviews.EMPTY
                // The tab is already on screen: it needs reviews now, so the page runs.
                if (reviewsTabOpen) startPendingReviews()
            }
        }
    }

    private var reviewsPendingFor: Place? = null

    private fun fetchReviews(p: Place, force: Boolean = false) {
        // "Show reviews" off: no review section is rendered, so don't scrape either.
        if (!app.vela.ui.ShowReviews.on.value || googleOff()) return
        // BARE transit stops: never scrape reviews. A bus stop's content is its departure board, not
        // reviews (the WebView grind competed with the board load and rendered awkwardly). But gate on
        // "transit-category AND UNRATED", not category alone - a rated transit CENTER (a real building
        // people review) must KEEP its reviews (user 2026-07-13: broad category gate wrongly killed
        // them). Real buildings carry a Google rating; bare stops don't.
        if (p.rating == null && p.category?.let { isTransitCategory(it) } == true) return
        // A bare address or dropped pin has no reviews to scrape.
        if (!p.isListing()) return
        // Supersede any in-flight scrape: the fetcher serializes on a Mutex, so an abandoned
        // 40 s Taco Bell grind would otherwise make the NEXT place's reviews queue behind it
        // (~90 s worst case to first review). Canceling frees the mutex immediately, and this
        // fetch's page navigation kills the old page's scraper script.
        cancelReviewsJob()
        if (lightReviews == LightReviews.PENDING) lightReviews = LightReviews.NONE // the page replaces the feed
        // The INLINE reviews are now the native scraped list (smooth, no nested WebView) - always
        // run the scrape. The live Google panel is a separate FULL-SCREEN "read all" view that
        // loads its own reviews on demand, so it no longer suppresses this. ([force] is now moot
        // but kept for the retry path's call sites.)
        val fid = p.featureId
        if (fid.isNullOrBlank()) {
            _state.update { it.copy(reviews = emptyList(), reviewsLoading = false, reviewsFound = 0) }
            return
        }
        // Reviews already on screen (the feed's first page) stay until the page has at least as many,
        // and then so do the feed's next-page token and limited flag.
        val feedToken = _state.value.reviewsNextToken.takeIf { _state.value.selected?.featureId == fid }
        val feedLimitedFlag = _state.value.reviewsLimited && _state.value.selected?.featureId == fid
        _state.update { it.copy(reviewsLoading = true, reviewsFound = 0, reviewsLimited = false, reviewsNextToken = null, reviewsMoreLoading = false) }
        scrapedReviewsFor.add(fid)
        reviewsScrapeFid = fid
        placeLoadFull = true
        val scrapeBase = googleRequestsToday()
        // Live progress off the scrape (arrives on a WebView thread; StateFlow.update is
        // thread-safe). Feature-id-gated so a slow scrape can't tick a different place's counter.
        val onProgress: (Int) -> Unit = { n ->
            _state.update { if (it.selected?.featureId == fid) it.copy(reviewsFound = n) else it }
        }
        // Stream the accumulated reviews into the list AS THEY'RE SCRAPED, under the progress bar
        // (30 s of bar-only was a dead wait). Also gated on reviewsLoading inside the atomic
        // update: the final result clears that flag in the same copy, so a straggler partial
        // racing past the finish line can't overwrite the complete list with a prefix.
        var streamed: List<Review> = emptyList()
        val onPartial: (List<Review>) -> Unit = { list ->
            streamed = list
            _state.update {
                // Never a shorter list than the one already shown (the feed's first page).
                if (it.selected?.featureId == fid && it.reviewsLoading && list.size >= it.reviews.size) it.copy(reviews = list) else it
            }
        }
        reviewsJob = viewModelScope.launch {
            // The reviews RPC intermittently comes back empty (a bot-degraded reply / rate
            // blip), which used to show "no reviews" permanently until you reopened the place.
            // When the place's OWN count says it HAS reviews but the fetch returned none, treat
            // that mismatch as a transient miss and retry a couple times with backoff. A place
            // that genuinely has no reviews (count 0/unknown) stops after the first try, so we
            // never hammer the endpoint for places with nothing to fetch.
            val expected = p.reviewCount ?: 0
            // A Kotlin-side timeout returns EMPTY even after partials streamed: keep the streamed
            // set rather than wiping the list the user is already reading (empty < partial < full).
            fun settle(r: List<Review>) = if (r.isEmpty()) streamed else r
            // Retry when the attempt produced nothing OR only a suspicious sliver of a place that
            // clearly has more (the wedged-scrape signature: a couple of overview cards streamed,
            // then the timeout). Without the sliver test, settle() would present 3-of-612 as the
            // final list AND disable both recovery paths at once (this loop, and the tap-to-retry
            // row, which only shows for an EMPTY list).
            fun tooFew(r: List<Review>) = r.size < minOf(4, expected)
            // First page only unless the full-load setting is on: every page past the first is
            // another feed request, and the All reviews page has the rest.
            val fullLoad = app.vela.ui.FullPlaceLoad.on.value || force
            val reviewCap = if (fullLoad) 50 else FIRST_REVIEWS
            val onHist: (List<Int>) -> Unit = { counts ->
                _state.update { st -> val sel = st.selected; if (sel?.featureId == fid && sel.ratingHistogram == null) st.copy(selected = sel.copy(ratingHistogram = counts)) else st }
            }
            var revs = settle(runCatching { webReviews.fetch(fid, onProgress, onPartial, reviewCap, onHistogram = onHist) }.getOrDefault(emptyList()))
            coroutineContext.ensureActive() // superseded by a newer fetch; don't touch state below
            var attempt = 1
            // A fresh fetch clears the flake within a few seconds (confirmed: a manual tap-to-
            // retry succeeds), so auto-retry across a ~3 s window before falling back to the
            // manual retry: most flakes self-heal without the user touching anything.
            while (tooFew(revs) && expected > 0 && attempt <= 2) {
                delay(app.vela.core.util.Jitter.around(500L * attempt)) // the WebView fetch is thorough (internal polling); one retry covers a page-load miss
                if (_state.value.selected?.featureId != fid) return@launch // user moved on
                // The dead attempt's last count would otherwise sit frozen on the bar through the
                // retry's page-load window, then visibly snap backward when its first tick lands.
                _state.update { it.copy(reviewsFound = 0) }
                revs = settle(runCatching { webReviews.fetch(fid, onProgress, onPartial, reviewCap, onHistogram = onHist) }.getOrDefault(emptyList()))
                coroutineContext.ensureActive()
                attempt++
            }
            android.util.Log.i("VelaPlaceLoad", "google requests: ${googleRequestsToday() - scrapeBase} (full, reviews page)")
            if (reviewsScrapeFid == fid) reviewsScrapeFid = null // answered: the place counts as scraped
            if (revs.isNotEmpty()) placeCachePut(scrapeCache, fid, revs)
            if (_state.value.selected?.featureId == fid) {
                // A page that found fewer than the feed's first page keeps what is on screen.
                _state.update {
                    if (revs.size >= it.reviews.size) it.copy(reviews = revs, reviewsLoading = false, reviewsFound = 0)
                    else it.copy(reviewsNextToken = feedToken, reviewsLimited = feedLimitedFlag, reviewsLoading = false, reviewsFound = 0)
                }
            }
        }
    }

    /** User tapped "retry" on the reviews tab after a transient empty fetch: re-run it for
     *  the open place. (The reviews RPC flakes intermittently; the auto-retry covers a quick
     *  blip, this covers one that's stuck for longer than the place sheet's first try.) */
    fun retryReviews() {
        val p = _state.value.selected ?: return
        fetchReviews(p, force = true)
    }

    fun clearSelection() {
        cancelReviewsJob() // free the scrape WebView/mutex; nothing is reading its result now
        routeJob?.cancel() // a directions fetch in flight must not resurrect routes after we clear them
        cancelRouteAlternatives()
        // Remember what the user just had open: the close-triggered ambient repaint re-cuts the
        // pool to the zoom-tiered cap, and a modest place could lose its slot to ranking jitter -
        // the icon you were JUST looking at vanished on back-out (user 2026-07-17). The pin below
        // (withRecentlyViewed) force-keeps it in the next paints. A place the LIVE details fetch
        // found permanently closed gets the opposite treatment: never pinned (the pin bypasses
        // keepAmbientForView's closed filter), and the verdict is written back into the ambient
        // store so its cached dot stops painting from now on - cache renders, network verifies.
        _state.value.selected?.let {
            if (it.permanentlyClosed) {
                markClosedInAmbient(it)
            } else if (!app.vela.core.search.UnlocatedPlaces.has(it)) {
                recentlyViewed = it
                recentlyViewedAtMs = android.os.SystemClock.elapsedRealtime()
            }
        }
        _state.update {
            it.copy(
                selected = null, placesHere = emptyList(), reviews = emptyList(), reviewsLoading = false, reviewsFound = 0, loadingDetails = false,
                routes = emptyList(), activeRoute = null, directionsOpen = false, flockOnRoute = emptyList(),
                transit = emptyList(), transitLoading = false,
                showSteps = false, previewStepIndex = null,
                directionsWaypoints = emptyList(), pickingStop = false,
            )
        }
        // Opening a place pans the camera to center it, so the ambient POIs (loaded for the previous
        // center) can be off-screen once we're back on the bare map. Closing no longer moves the camera
        // (that was the "camera spazz"), so nothing fires a camera-idle to reload them. Do it here.
        refreshAmbientForCurrentView()
    }

    /** Re-evaluate the ambient POIs for whatever the map is currently showing. Used when returning to
     *  the bare map without a camera move (e.g. closing a place). No-op if there's no viewport yet, and
     *  [maybeLoadAmbientPois] keeps its own gates (skips while results/nav/a place are up, only refetches
     *  on a real pan/zoom). */
    /** Ambient pool minus parks/schools/civic when that toggle is off (user 2026-07-15) -
     *  filtered IN STATE (not display-side) so the map layer's tap indices stay aligned with
     *  state.ambientPois. */
    private fun civicFiltered(list: List<app.vela.core.model.Place>): List<app.vela.core.model.Place> =
        if (app.vela.ui.MapPoiPrefs.showCivic.value) list
        else list.filter { PoiIcons.groupFor(it) !in CIVIC_GROUPS }

    /** POI prefs changed in Settings: drop the current pool/stops and re-resolve for the view,
     *  so toggles act immediately instead of on the next pan. */
    fun onPoiPrefsChanged() {
        lastAmbientCenter = null
        if (!app.vela.ui.MapPoiPrefs.showTransit.value && _state.value.transitStops.isNotEmpty()) {
            _state.update { it.copy(transitStops = emptyList()) }
        }
        refreshAmbientForCurrentView()
        // The open places layer is driven by its own state, so the switch has to reach it here or
        // it would only take effect on the next camera idle (issue #597).
        refreshPlacesOverlays()
    }

    private fun refreshAmbientForCurrentView() {
        val vp = viewport ?: return
        val c = mapCenter ?: LatLng((vp[0] + vp[2]) / 2, (vp[1] + vp[3]) / 2)
        val radius = c.distanceTo(LatLng(vp[2], vp[3]))
        maybeLoadAmbientPois(c, vp[4], radius)
    }

    /** Back out of the directions preview to the place sheet: drop the route,
     *  keep the place selected (so back peels one layer at a time). */
    fun clearRoute() {
        cancelRouteAlternatives()
        _state.update { it.copy(openSavedRouteId = null) }
        // Backing out of a GPX track's trip unloads the track: a later bike trip to the same place
        // is routed as usual, and the track is no longer drawn.
        app.vela.core.data.TrackRide.clear()
        // Backing out of a link's trip while its places load stops the lookups too.
        linkTripJob?.cancel()
        clearLinkTrip()
        autoStartOnRoute = false // backing out of directions cancels a pending auto-start (issue #272)
        destination = null
        routeJob?.cancel() // an in-flight directions fetch must not repopulate the route we're backing out of
        modeEtaJob?.cancel(); modeEtaKey = null
        _state.update {
            it.copy(
                routes = emptyList(), activeRoute = null, directionsOpen = false, flockOnRoute = emptyList(),
                transit = emptyList(), transitLoading = false, modeEtas = emptyMap(),
                showSteps = false, previewStepIndex = null,
                directionsOrigin = null, pickingOrigin = false, pickingDest = false, directionsReversed = false,
                directionsWaypoints = emptyList(), pickingStop = false, pickOnMap = null,
                alongRouteDest = null, editingStops = false,
            )
        }
    }

    fun openSteps() { stepPickedInList = false; _state.update { it.copy(showSteps = true) } }

    /** Closing the step list ends a step preview, except the close that follows picking a step in
     *  it: the list dropped so the map can show that step. */
    fun closeSteps() {
        val picked = stepPickedInList
        stepPickedInList = false
        _state.update { if (picked) it.copy(showSteps = false) else it.copy(showSteps = false, previewStepIndex = null) }
    }
    private var stepPickedInList = false

    /** Tapped a step in the list → preview that maneuver's spot on the map. From the route
     *  overview the preview takes the camera, and resuming goes back to the car. */
    fun previewStep(index: Int) {
        if (_state.value.showSteps) stepPickedInList = true
        _state.update {
            if (it.inNavOverview) it.copy(previewStepIndex = index, inNavOverview = false, navCameraDetached = false)
            else it.copy(previewStepIndex = index)
        }
    }

    /** Leave step-preview (the banner swipe / steps list) and return to live nav. */
    fun clearPreview() = _state.update { it.copy(previewStepIndex = null) }

    /** Tapped a POI on the map: show it immediately, then enrich with full
     *  details (hours, rating, …) from a search for that name nearby. */
    /** OpenMapTiles `place` classes: a tapped label of these is a settlement, whose search hit
     *  may legitimately sit kilometers from the label point (the label marks the center). */
    private val SETTLEMENT_KINDS = setOf(
        "city", "town", "village", "hamlet", "suburb", "neighbourhood", "quarter", "locality",
        "borough", "island", "islet", "state", "province", "country", "continent",
    )

    /** A tap on the open places layer (Overture tile feature): the tile's own attributes seed the
     *  sheet at once, so offline it already shows the category, address, phone and website, and the
     *  Google correlation in [onPoiTap] upgrades it to the listing when online. */
    fun onOpenPlaceTap(p: Place) = onPoiTap(p.name, p.location, p.category, seed = p)

    /** Open-places id -> the Google listing it resolved to, so a second tap on the same pin is
     *  instant. Local to the device only (a published crosswalk would redistribute Google ids).
     *  Persisted to `open_place_links.json` so the link survives a restart: a place you tapped once
     *  opens straight to its listing next week, and offline it opens to the last listing seen. */
    private val openPlaceCache = object : LinkedHashMap<String, Place>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Place>?) = size > 500
    }
    private fun openLinksFile() = java.io.File(appContext.filesDir, "open_place_links.json")
    private var openLinksPersistJob: Job? = null

    private fun loadOpenPlaceLinks() {
        // Launched on Main (dispatched, so it runs after the constructor has finished initializing
        // every property below this one), with only the file work on IO: an IO launch straight from
        // init raced the constructor and hit the cache before its initializer ran (crash, 2026-09-14).
        viewModelScope.launch {
            val loaded = withContext(Dispatchers.IO) {
                // AN UPDATE DROPS THE REMEMBERED LINKS (user 2026-09-18). The cache exists so a
                // second tap on the same pin is instant, but it also means a link resolved by an
                // OLDER, worse rule survives the fix for it: a supermarket that once resolved to
                // the fuel station beside it kept opening the fuel station after the ranking bug
                // was fixed, because the tap never reached the ranking again. A new build is
                // exactly the moment those answers stop being trustworthy, and re-resolving costs
                // one search on the next tap.
                val prefs = appContext.getSharedPreferences("vela_settings", android.content.Context.MODE_PRIVATE)
                val seen = prefs.getInt("open_links_build", 0)
                if (seen != app.vela.BuildConfig.VERSION_CODE) {
                    val had = openLinksFile().length()
                    openLinksFile().delete()
                    prefs.edit().putInt("open_links_build", app.vela.BuildConfig.VERSION_CODE).apply()
                    android.util.Log.d("VelaPlaces", "build changed ($seen -> ${app.vela.BuildConfig.VERSION_CODE}), dropped $had bytes of remembered place links")
                }
                val raw = runCatching { openLinksFile().readText() }.getOrNull() ?: return@withContext emptyList()
                val arr = runCatching { org.json.JSONArray(raw) }.getOrNull() ?: return@withContext emptyList()
                val out = ArrayList<Pair<String, Place>>()
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val id = o.optString("o").takeIf { it.isNotBlank() } ?: continue
                    val p = app.vela.core.config.PlaceJson.decode(o.optString("p"))?.firstOrNull() ?: continue
                    out += id to p
                }
                out
            }
            val closed = withContext(Dispatchers.IO) {
                runCatching { org.json.JSONArray(closedOpenPlacesFile().readText()) }.getOrNull()
                    ?.let { a -> (0 until a.length()).mapNotNull { i -> a.optString(i).takeIf { it.isNotBlank() } }.toSet() }
                    .orEmpty()
            }
            if (closed.isNotEmpty()) _state.update { it.copy(hiddenOpenPlaceIds = closed) }
            if (loaded.isEmpty()) return@launch
            synchronized(openPlaceCache) { loaded.forEach { (id, p) -> if (id !in openPlaceCache) openPlaceCache[id] = p } }
            android.util.Log.d("VelaPlaces", "open place links: loaded ${loaded.size}, closed ${closed.size}")
        }
    }

    /** Drop the remembered open-place-to-Google links. The rebaked data may have moved, renamed or
     *  merged the rows those links were keyed on, so keeping them would pin answers to places that
     *  no longer exist in that form. The closures list is NOT dropped: that is a correction, not a
     *  cache. */
    private fun forgetOpenPlaceLinks(why: String) {
        synchronized(openPlaceCache) { openPlaceCache.clear() }
        openLinksFile().delete()
        android.util.Log.d("VelaPlaces", "dropped remembered place links: $why")
    }

    private fun closedOpenPlacesFile() = java.io.File(appContext.filesDir, "open_place_closed.json")

    /** The tapped open place resolved to a Google listing that is permanently closed: Overture lags
     *  Google by months, so hide the pin now and remember it (the closed shops still on the map,
     *  user 2026-09-15). [seedId] is the seeded Place id ("overture:<id>"). */
    /** The map matched an open place to a permanently closed place in Google's nearby answer. */
    fun onOpenPlaceClosed(id: String) = hideClosedOpenPlace(id)

    private fun hideClosedOpenPlace(seedId: String) {
        val raw = seedId.removePrefix("overture:")
        if (raw.isBlank() || raw in _state.value.hiddenOpenPlaceIds) return
        // Capped (oldest dropped): the map matches closures automatically, the set only grew, and
        // every id rides a filter the places layers evaluate per feature (audit 2026-09-29).
        val grown = _state.value.hiddenOpenPlaceIds + raw
        val next = if (grown.size > CLOSED_OPEN_PLACES_CAP) grown.drop(grown.size - CLOSED_OPEN_PLACES_CAP).toSet() else grown
        _state.update { it.copy(hiddenOpenPlaceIds = next) }
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                val tmp = java.io.File(appContext.filesDir, "open_place_closed.json.tmp")
                tmp.writeText(org.json.JSONArray(next.toList()).toString())
                tmp.renameTo(closedOpenPlacesFile())
            }
        }
    }

    private fun rememberOpenPlaceLink(id: String, full: Place) {
        synchronized(openPlaceCache) { openPlaceCache[id] = full }
        openLinksPersistJob?.cancel()
        openLinksPersistJob = viewModelScope.launch(Dispatchers.IO) {
            delay(2_000) // coalesce a burst of taps into one write
            val snapshot = synchronized(openPlaceCache) { openPlaceCache.entries.map { it.key to it.value } }
            val arr = org.json.JSONArray()
            snapshot.forEach { (id, p) ->
                arr.put(org.json.JSONObject().put("o", id).put("p", app.vela.core.config.PlaceJson.encode(listOf(p))))
            }
            runCatching {
                val tmp = java.io.File(appContext.filesDir, "open_place_links.json.tmp")
                tmp.writeText(arr.toString())
                tmp.renameTo(openLinksFile())
            }
        }
    }

    fun onPoiTap(name: String, location: LatLng, poiKind: String? = null, seed: Place? = null) {
        // Dead during a live drive: the map is carpeted with tappable POIs at nav zoom, the
        // sheet this would build can't render under nav's bottom slot, and the stale selection
        // popped up when the drive ended. In-nav picks go through the search results instead...
        // ...unless "tap places while driving" is on, where the tap OFFERS the place as a stop
        // (and only the card's button acts on it). No sheet, no selection, no Google lookup.
        if (_state.value.navigating) {
            if (app.vela.ui.MapPoiPrefs.navTapPlaces.value) {
                val p = seed ?: Place(id = "poi:" + name.hashCode(), name = name, location = location)
                offerNavTapStop(p)
            }
            return
        }
        if (consumeAssign(SavedPlace(id = "poi:" + name.hashCode(), name = name, lat = location.lat, lng = location.lng))) return
        // Picking the route origin (or a stop) by tapping the map → adopt this POI, don't open it.
        if (_state.value.pickingStop) {
            addStop(Place(id = "poi:" + name.hashCode(), name = name, location = location))
            return
        }
        if (_state.value.pickingOrigin) {
            setDirectionsOrigin(Place(id = "poi:" + name.hashCode(), name = name, location = location))
            return
        }
        // Tapping a POI brings it to the FRONT — close the directions chooser so the place sheet
        // isn't loaded invisibly underneath it (it's gated on !directionsOpen). Google does the same.
        reviewsJob?.cancel() // the old place's scrape holds the WebView/mutex — free it for this one
        // Capture the placeholder so the async resolve can gate on FULL equality (name AND location) — two
        // same-named POIs tapped in quick succession (a chain's two branches) otherwise let the slower
        // resolve for the first hijack the second's sheet, since the old gate matched name only (audit 2026-07-06).
        val placeholder = seed ?: Place(id = app.vela.core.model.LabelPlace.basemapId(name), name = name, location = location)
        // A transit STOP is usually named by its intersection ("Main St & 1st Ave"), and Google resolves
        // that bare string to the road JUNCTION, not the stop - so a tapped stop opened as an "Intersection"
        // with no board (issue #71 follow-up; verified in a live capture: "<x> & <y>" -> Intersection,
        // "<x> & <y> bus stop" -> the Stop). When the TAPPED POI's kind says transit (its class/subclass,
        // not its name, so a business called "Salt & Straw" is untouched), append a mode word to the lookup
        // so the search returns the stop. Non-transit POIs search by name exactly as before.
        // ...but only for a TRANSIT kind. The open places layer seeds the tap with Overture's
        // category ("Gas station", "Fire station", "Electric vehicle charging station"), and the
        // bare "station" below took every one of those for a stop (user 2026-09-22: a fuel
        // station never linked; its lookup searched "<name> transit stop", kept only transit
        // listings, found none, and the unlimited transit cap hid that). The same exclusion list
        // the results use for "is this a stop" decides it here.
        val transitHint = poiKind?.lowercase()?.takeUnless { NON_TRANSIT_CAT.containsMatchIn(it) || "service station" in it }?.let { k ->
            when {
                "bus" in k -> "bus stop"
                "tram" in k || "light_rail" in k -> "tram stop"
                "subway" in k || "metro" in k -> "station"
                "railway" in k || "train" in k || "rail" in k -> "station"
                "ferry" in k -> "ferry terminal"
                "station" in k || "halt" in k || "platform" in k || "stop" in k || "transit" in k -> "transit stop"
                else -> null
            }
        }
        val searchQuery = if (transitHint != null && !name.lowercase().contains(transitHint)) "$name $transitHint" else name
        // The sheet shows its loading skeleton while the tap is looked up (user 2026-09-22): only
        // when a lookup will actually run, and not for a transit stop, whose board has its own
        // loading state and which usually has no photos or rating to wait for.
        val willResolve = transitHint == null && !googleOff() &&
            (seed == null || app.vela.ui.MapPoiPrefs.lookupTappedPlaces.value)
        _state.update {
            it.copy(
                selected = placeholder,
                tapResolvingFor = if (willResolve) placeholder.id else null,
                sheetAlias = null,
                tapUnlinkedFor = null,
                results = emptyList(),
                center = location,
                placesHere = emptyList(),
                reviews = emptyList(),
                // Clear any previous stop's departure board so it never lingers under a new POI.
                stopDepartures = null,
                stopDeparturesLoading = false,
                // Also clear the loading flag + live counter: a still-in-flight scrape for the
                // PREVIOUS place would otherwise leave its count showing under THIS one (its
                // completion update is feature-id-gated, so the stale flag never self-heals).
                reviewsLoading = false,
                reviewsFound = 0,
                loadingDetails = false,
                photosLoading = false,
                pickingOrigin = false, pickingDest = false,
                pickingStop = false,
                directionsOpen = false,
            )
        }
        // What the map's own data knows, shown while Google is asked (user 2026-09-22): a matching
        // OSM row from a downloaded place pack fills the fields the tap did not bring (a basemap
        // label brings only its name; an open-data row may lack hours the OSM row has). Google's
        // listing replaces the whole sheet when it lands; offline, this is what stays.
        viewModelScope.launch {
            val twin = offlineTwin(name, location) ?: return@launch
            _state.update { st ->
                val cur = st.selected
                if (!isPlaceholder(cur, placeholder) || cur == null) st
                else st.copy(selected = cur.copy(
                    category = cur.category ?: twin.category,
                    address = cur.address ?: twin.address,
                    phone = cur.phone ?: twin.phone,
                    website = cur.website ?: twin.website,
                    hours = cur.hours.ifEmpty { twin.hours },
                ))
            }
        }
        // "Look up tapped places on Google" off (Settings > Map): an open place stays on what the
        // tile carries, nothing about the tap reaches Google. Basemap taps have no seed and still
        // resolve (they have nothing else to show).
        if (seed != null && !app.vela.ui.MapPoiPrefs.lookupTappedPlaces.value) {
            rememberRecentPlace(SavedPlace.of(placeholder))
            fetchStopDepartures(placeholder) // Transitous is not Google
            return
        }
        // Offline, or Google off: no search, no reviews, no photos. An open place shows its tile
        // data, or the Google listing remembered from an earlier online tap; a basemap tap keeps
        // its name.
        if (googleOff()) {
            val remembered = seed?.let { synchronized(openPlaceCache) { openPlaceCache[it.id] } }
            if (remembered != null && isPlaceholder(_state.value.selected, placeholder)) {
                _state.update { it.copy(selected = withListNote(remembered)) }
            }
            rememberRecentPlace(SavedPlace.of(remembered ?: placeholder))
            // Transitous needs no Google. A basemap stop has only its tile class, which the transit
            // hint already read, so the hint stands in for the category here.
            (_state.value.selected ?: placeholder).let { p ->
                fetchStopDepartures(if (p.category == null && transitHint != null) p.copy(category = transitHint) else p)
            }
            return
        }
        val uiLang = app.vela.ui.AppLocale.language.value.ifBlank { java.util.Locale.getDefault().language }
        // A lookup that hangs must not leave the sheet pulsing: after a few seconds the tapped
        // label's own data shows, and a late listing still swaps in (faded) when it lands.
        fun stopResolving() = _state.update { if (it.tapResolvingFor == placeholder.id) it.copy(tapResolvingFor = null) else it }
        if (willResolve) viewModelScope.launch { delay(TAP_RESOLVE_WATCHDOG_MS); stopResolving() }
        viewModelScope.launch {
          try {
            val remembered = seed?.let { synchronized(openPlaceCache) { openPlaceCache[it.id] } }
            val tTap = android.os.SystemClock.elapsedRealtime()
            var tSearch = 0L
            val resolved = if (remembered != null) (remembered to emptyList<Place>()) else runCatching {
                val results = dataSource.searchOnce(searchQuery, location)
                tSearch = android.os.SystemClock.elapsedRealtime() - tTap
                var tapWhy = "" // filled by the business branch below, printed with the tap line
                val pick = if (transitHint != null) {
                    // Transit tap: pick the OPERATING stop, not the nearest/most-reviewed thing at the
                    // coordinate. A stop's spot usually ALSO has a road junction (Google's "Intersection")
                    // and can carry a stale PERMANENTLY-CLOSED old shelter; nearest/most-reviewed lands on
                    // those (device 2026-07-13: a suburban highway-and-boulevard corner opened a
                    // Permanently-closed old stop; the route tap-through threw you to a corner). Take the nearest LIVE
                    // transit-category listing near the tap, and SKIP the most-reviewed override (a
                    // defunct-but-reviewed shelter must not beat the live stop). No such listing -> null,
                    // so the lightweight name+location placeholder set above stays (a stop name beats a
                    // corner; there's no board without a real stop listing anyway).
                    // 250 m, not 80: the OSM icon and Google's stop listing routinely sit on different
                    // corners of the junction (a real pair measured 89 m apart, past the old 80 m cut -
                    // device 2026-07-13). Nearest-wins keeps the wide radius safe. Name-first, then a bare
                    // proximity query - OSM and Google often name the same stop differently, so the
                    // name-keyed search can miss a listing that's right at the icon.
                    nearestLiveStop(results, location)
                        ?: runCatching { dataSource.searchOnce(transitHint, location) }.getOrNull()
                            ?.let { nearestLiveStop(it, location) }
                } else {
                    // NAME AGREEMENT with the tapped label comes FIRST (user 2026-07-14: tapping a
                    // sushi restaurant in a strip mall opened the dessert shop two doors down). We
                    // searched for the tapped POI's own name, but the pick then ignored it: in a
                    // shared building Google's per-listing pins are loose enough that a NEIGHBOR
                    // can sit nearer the tapped icon than the business the icon belongs to, and the
                    // 35 m most-reviewed override (built for co-branded DUPLICATES of one business)
                    // cemented the wrong shop whenever the neighbor was more popular. So the pick
                    // pool is the listings whose name shares the tapped name's words; only when
                    // NOTHING agrees (a renamed or closed business) does the full result set - the
                    // old behavior - apply. Within the pool, nearest still wins and the clear-
                    // dominance override still promotes the rich profile of a true duplicate
                    // (a "SpeeDee Midas" tap matches both the SpeeDee and the Midas listings).
                    // A NON-TRANSIT tap must never resolve INTO a transit stop or a road junction
                    // (user 2026-09-18: a fuel station on a corner opened as the bus stop beside
                    // it). Google lists stops and intersections as places, they sit meters from the
                    // businesses on the same corner, and the pool below falls back to "everything"
                    // when no listing agrees by name - so the nearest answer, the stop, became the
                    // place. A stop is only ever the right answer for a tap that came FROM a stop,
                    // which the transit branch above already handles.
                    val answerable = results.filterNot { p ->
                        p.category?.let { isTransitCategory(it) || it.lowercase() in JUNCTION_CATEGORIES } == true
                    }
                    // Nothing agrees by name (a renamed or closed business): the old behavior was
                    // the nearest of everything, which is how a neighbor across the road could
                    // claim the tap. Keep it, but only on the same lot; past that the tapped label's
                    // own name and point stay, which for an open-data place still has its address,
                    // phone and hours.
                    // A PERMANENTLY CLOSED listing never beats a live one (user 2026-09-19: a
                    // chain store that had moved across the road kept resolving to its old,
                    // closed listing, which then hid the open pin for good). Google keeps the
                    // closed profile beside the live one for months; the live one is the answer
                    // whenever there is one.
                    val tappedKind = PoiIcons.groupFor(name, seed?.category ?: poiKind, seed?.placeType)
                    // THE ADDRESS, where both sides have one (user 2026-09-22: "are we gating by
                    // actual address?"). Distances alone cannot tell a station from the one
                    // across the junction, 40-80 m apart; the house number can. The tapped row's
                    // number (the open-data address, or the pack twin's) against the listing's:
                    // a clash rules the listing out of every fallback that has no name match and
                    // out of name matches beyond the lot, and an agreeing number wins on the lot.
                    // Either side without a number decides nothing.
                    val tappedHouse = app.vela.core.util.PlaceNames.houseNumber(
                        _state.value.selected?.takeIf { isPlaceholder(it, placeholder) }?.address ?: seed?.address,
                    )
                    fun houseClash(p: Place): Boolean {
                        val a = tappedHouse ?: return false
                        val b = app.vela.core.util.PlaceNames.houseNumber(p.address) ?: return false
                        return a != b
                    }
                    fun houseAgrees(p: Place) = tappedHouse != null && app.vela.core.util.PlaceNames.houseNumber(p.address) == tappedHouse
                    // Words shared by three or more of the listings around the tap are the area's
                    // (a neighborhood, a mall, a landmark), generic for the comparison.
                    val localGeneric = app.vela.core.util.PlaceNames.localGeneric(results.map { it.name })
                    // Only a name match within reach of the tap counts (user 2026-09-22: a pin named
                    // for the brand on the pumps agreed with seventeen of that brand's stations
                    // miles away, which kept every nearby fallback from running while the right
                    // listing, under the seller's own name, sat 11 m from the pin; the far ones
                    // were then dropped by the distance cap and the tap linked to nothing).
                    val agreeing = answerable.filter { it.location.distanceTo(location) <= BUSINESS_TAP_CAP_M }
                        .filter { it.location.distanceTo(location) <= SAME_LOT_M || !houseClash(it) }
                        .filter { p ->
                        app.vela.core.util.PlaceNames.sameBusiness(
                            name, tappedKind, p.name, PoiIcons.groupFor(p),
                            app.vela.core.util.PlaceNames.cityWords(p.address) + localGeneric,
                        )
                    }
                    // A label in another script than the app's answer (a Japanese map under an
                    // English phone) gets a second search in the script's own language when
                    // nothing agreed; see crossScriptCandidates.
                    val crossScript = if (agreeing.isEmpty()) crossScriptCandidates(name, location, searchQuery, tappedKind, localGeneric, uiLang) else emptyList()
                    // The tapped kind, found BESIDE the building the name found (user 2026-09-22:
                    // an open-data fuel row named for the site, "<Station> <Pizza counter>", sat
                    // out on the highway; the name search found the pizza counter inside the
                    // station and no gas listing, and the kind rule rightly refused the pizza).
                    // A listing of the tapped KIND on the same spot is the next best thing to a name
                    // match, and costs nothing: it is already in the results.
                    val sameKindNear = if (tappedKind == "default") emptyList() else answerable.filter {
                        it.location.distanceTo(location) <= NO_NAME_MATCH_M && PoiIcons.groupFor(it) == tappedKind &&
                            !houseClash(it)
                    }
                    var kindRescue: List<Place> = emptyList()
                    val pool = agreeing.ifEmpty { crossScript }
                        .ifEmpty { sameKindNear }
                        .ifEmpty {
                            if (tappedKind != "default") kindRescue = kindBesideAnchor(name, location, seed?.category ?: poiKind, tappedKind, answerable)
                                .filterNot(::houseClash)
                            kindRescue
                        }
                        .ifEmpty { answerable.filter { it.location.distanceTo(location) <= NO_NAME_MATCH_M && !houseClash(it) } }
                        .let { p -> p.filter(::houseAgrees).ifEmpty { p } }
                        .let { p -> p.filterNot { it.permanentlyClosed }.ifEmpty { p } }
                    // THE SAME NAME BEATS A NEARER ONE (user 2026-09-18: tapping a supermarket
                    // opened the brand's fuel station, and tapping it opened a counter inside the
                    // store). `nameAgrees` is deliberately loose - it has to match "SpeeDee" to
                    // "SpeeDee Midas" - so a brand's other listings all qualify, and the pick was
                    // then whichever happened to sit nearest the tapped point. A listing whose name
                    // IS the tapped name is what the tap asked for; only when none exists does the
                    // looser pool decide. Store numbers are dropped so "SHOP #1561" still counts.
                    // ...but ONLY AMONG CANDIDATES ON THE SAME LOT (device 2026-09-18). The rule
                    // exists to separate a store from its own forecourt, which are metres apart;
                    // applied to the whole result set it instead preferred a listing with the
                    // exactly-matching name ANYWHERE over the business under the finger, because a
                    // brand's listing is often its name plus a word ("Starbucks Coffee Company" is
                    // not "Starbucks" once normalized). A tap on one landed on a branch 4 km away,
                    // which the distance cap then threw out, so the tap opened NOTHING while the
                    // right listing sat 6 m from it.
                    val local = pool.filter { it.location.distanceTo(location) <= SAME_LOT_M }
                    val exact = local.filter { app.vela.core.util.PlaceNames.same(name, it.name) }
                    // AND THE SAME KIND BEATS THE SAME NAME (user 2026-09-18, second report: the
                    // store still opened as the fuel station). Some brands name their forecourt
                    // listing exactly what they name the store, so the exact-name filter keeps both
                    // and the nearest one wins - and the tapped feature's point is the parcel, which
                    // can sit nearer the pumps than the doors. The tapped feature knows what KIND of
                    // place it is (the tile's own class, or the basemap's), so a candidate of that
                    // kind is preferred over one that merely shares the name: a supermarket tap
                    // takes the supermarket, a fuel tap takes the fuel.
                    val tappedGroup = PoiIcons.groupFor(name, seed?.category ?: poiKind, seed?.placeType)
                    val sameKind = exact.filter { PoiIcons.groupFor(it) == tappedGroup }
                        .takeIf { tappedGroup != "default" }
                        .orEmpty()
                    val ranked = sameKind.ifEmpty { exact.ifEmpty { pool } }
                    val poolNearest = ranked.minByOrNull { it.location.distanceTo(location) }
                    // Which gate emptied the pool, and what the three nearest answers actually
                    // were. Counts and distances only.
                    tapWhy = "agree=" + answerable.count { nameAgrees(name, it.name, it.address) } +
                        " near60=" + answerable.count { it.location.distanceTo(location) <= NO_NAME_MATCH_M } +
                        " cross=" + crossScript.size + " kindNear=" + sameKindNear.size + " kind=" + kindRescue.size + " pool=" + pool.size + " exact=" + exact.size +
                        " local=" + local.size + " group=" + tappedGroup + " sameKind=" + sameKind.size +
                        " house=" + (tappedHouse ?: "-") + " clash=" + answerable.count(::houseClash) +
                        " nearest=[" + answerable.sortedBy { it.location.distanceTo(location) }.take(3)
                            .joinToString("; ") { it.name + " " + "%.0f".format(it.location.distanceTo(location)) + "m/" + (it.category ?: "-") } + "]"
                    val canonical = ranked
                        .filter { it.location.distanceTo(location) < 35.0 }
                        .maxByOrNull { it.reviewCount ?: 0 }
                    if (canonical != null && poolNearest != null &&
                        (canonical.reviewCount ?: 0) >= 2 * (poolNearest.reviewCount ?: 0) + 5
                    ) canonical else poolNearest
                }
                // The pick must be NEAR THE TAP (issue #429): a town label for Salem, Arkansas
                // searched "Salem" and Google's nearest answer was Salem, Massachusetts, 1191 mi
                // away, which then opened as the place. A settlement label may resolve within a
                // town's radius, anything else within walking distance; farther than that the
                // tap keeps the bare label at its own coordinates instead of a stranger.
                val maxM = when {
                    transitHint != null -> Double.MAX_VALUE
                    poiKind?.lowercase() in SETTLEMENT_KINDS -> 30_000.0
                    else -> BUSINESS_TAP_CAP_M
                }
                val kept = pick?.takeIf { it.location.distanceTo(location) <= maxM }
                val preCap = pick?.let { it.name + " " + "%.0f".format(it.location.distanceTo(location)) + "m" } ?: "none"
                // WHY A TAP DID NOT LINK (user 2026-09-18: "more and more POIs that aren't
                // linking"). Three very different causes look identical on screen - the search
                // came back empty (a throttled session), nothing agreed by name or sat on the same
                // lot (a tile row whose name or point is off), or the pick was dropped for being
                // too far - and none of them left a trace. One line, no coordinates: the name is
                // the map's own label and the rest are counts.
                android.util.Log.d(
                    "VelaTap",
                    "tapped='" + name + "' kind=" + (seed?.category ?: poiKind) +
                        " seeded=" + (seed != null) + " results=" + results.size +
                        " answerable=" + results.count { p ->
                            p.category?.let { isTransitCategory(it) || it.lowercase() in JUNCTION_CATEGORIES } != true
                        } +
                        " " + tapWhy + " beforeCap=" + preCap +
                        " picked=" + (kept?.name ?: "NOTHING") +
                        " at=" + (kept?.let { "%.0f".format(it.location.distanceTo(location)) + "m" } ?: "-") +
                        " cap=" + maxM.toInt() + "m" +
                        " ms=" + tSearch + "/" + (android.os.SystemClock.elapsedRealtime() - tTap)
                )
                kept to results
            }.getOrNull()
            // Google answers with the local-script name even under hl=en (a Hebrew title over an
            // English app's Latin pin, user 2026-09-15): keep the map's own label when it is in
            // the app language's script and Google's is not (core NameScript, unit-tested).
            val full = resolved?.first?.let { f -> fromHere(f.copy(name = app.vela.core.util.NameScript.prefer(uiLang, f.name, placeholder.name))) }
            // A star or a list entry kept from this label before its listing was known takes it
            // now. Only a live listing that agrees by name: the pick's last resorts (the nearest
            // thing on the lot) are good enough to show, not to write into what the user saved.
            if (full != null && full.isListing() && !full.permanentlyClosed && nameAgrees(placeholder.name, full.name, full.address)) {
                linkKept(placeholder.id, placeholder.location, full)
            }
            // Remember the listing for an instant second tap, unless the session was still on the
            // slim flavor (no review count, no hours) and would pin a stripped listing for the
            // rest of the session. A later tap then resolves it again, fuller.
            if (full != null && seed != null && (full.reviewCount != null || full.hours.isNotEmpty())) {
                rememberOpenPlaceLink(seed.id, full)
            }
            // Hide the open pin for a closed listing ONLY when Google has no live listing of that
            // name nearby: a closure is a correction, a move is not (the same 150 m rule the
            // ambient purge uses). Before this a slow session that surfaced the old profile
            // first buried a business that was open across the street.
            if (full != null && seed != null && full.permanentlyClosed &&
                resolved.second.none { !it.permanentlyClosed && nameAgrees(name, it.name, it.address) && it.location.distanceTo(location) <= 150.0 }
            ) hideClosedOpenPlace(seed.id)
            if (full != null && isPlaceholder(_state.value.selected, placeholder)) {
                // One update: the listing, the end of loading and the sheet identity together, so
                // the open sheet recomposes once, in place.
                _state.update {
                    it.copy(
                        selected = withListNote(full), placesHere = othersAt(full, resolved.second),
                        tapResolvingFor = null, sheetAlias = full.id to placeholder.id,
                    )
                }
                requestReviews(full)
                fetchStopDepartures(full) // issue #71: a bus stop / station tapped on the MAP gets its board too
                // Photos and popular times are two more Chromium page loads; a beat later, so they
                // do not land under the sheet's open animation together with the reviews scrape.
                launch {
                    kotlinx.coroutines.delay(app.vela.core.util.Jitter.around(700))
                    if (_state.value.selected?.id != full.id) return@launch
                    fetchPhotos(full)
                    fetchPlaceDetails(full) // popular times + editorial/owner, like a search-result tap
                }
                rememberRecentPlace(SavedPlace.of(full))
            } else if (transitHint != null && isPlaceholder(_state.value.selected, placeholder)) {
                // Issue #71 (Jerusalem): a tapped stop with NO resolvable Google stop listing used to
                // dead-end as a name-only sheet - no category, no board, nothing to swipe to. The TAP
                // ITSELF says this is a transit stop (the basemap class, language-independent), and
                // Transitous needs only the coordinate - so fetch the board by proximity regardless
                // of what Google resolution did. The Google-page fallback is impossible here anyway
                // (no feature id), so this is Transitous-or-nothing, which is correct.
                _state.update { if (isPlaceholder(it.selected, placeholder)) it.copy(stopDeparturesLoading = true, stopDeparturesFor = placeholder.id) else it }
                val found = transitousBoardAt(location, station = isStationCategory(transitHint))
                val board = found?.second
                android.util.Log.i("VelaDepartures", "hinted-tap fallback lines=${board?.lines?.size ?: -1} ids=${found?.first?.let { app.vela.core.data.transit.Transitous.boardIds(it).size } ?: 0}")
                _state.update {
                    if (isPlaceholder(it.selected, placeholder)) {
                        it.copy(
                            stopDepartures = board?.takeIf { b -> b.lines.isNotEmpty() },
                            stopDeparturesLoading = false,
                            stopDeparturesFor = placeholder.id,
                        )
                    } else it
                }
                if (found != null && board != null && board.lines.isNotEmpty()) {
                    startBoardRefresh(placeholder.id, found.first)
                }
            }
          } finally {
            stopResolving() // nothing resolved, an error, or a cancel: the label's own data shows
            // Still the tapped label after a real lookup: Google had nothing that matched.
            if (willResolve) {
                _state.update {
                    if (isPlaceholder(it.selected, placeholder)) it.copy(tapUnlinkedFor = placeholder.id) else it
                }
                if (isPlaceholder(_state.value.selected, placeholder)) fillUnlinkedAddress(_state.value.selected ?: placeholder, placeholder)
            }
          }
        }
    }

    /** A tapped map place Google could not match keeps the open data's address, often only a city
     *  ("San Francisco, CA") or nothing. Give it the address at its point: the on-device address
     *  index first, then the same reverse geocode a dropped pin gets. Google was just asked about
     *  this place by name and location, so the second ask tells it nothing new. */
    private fun fillUnlinkedAddress(shown: Place, placeholder: Place) {
        val hasStreet = !shown.address.isNullOrBlank() && shown.address!!.any { it.isDigit() }
        if (hasStreet && !app.vela.core.data.OfflineAddressStore.needsLocality(shown.address!!)) return
        viewModelScope.launch {
            val addr = withContext(Dispatchers.IO) {
                val local = runCatching { addressStore.reverseGeocode(shown.location) }.getOrNull()
                    ?.let { runCatching { addressStore.completeAddress(it, shown.location) }.getOrNull() ?: it }
                local ?: if (isOnline()) runCatching { dataSource.reverseGeocode(shown.location, packs = false) }.getOrNull()?.address
                    ?.takeIf { a -> a.any { it.isDigit() } } else null
            } ?: return@launch
            _state.update { st ->
                val sel = st.selected
                if (isPlaceholder(sel, placeholder) && sel != null && sel.address == shown.address) st.copy(selected = sel.copy(address = addr)) else st
            }
        }
    }

    /** Whether [cur] is still the tapped [placeholder]: the same id at the same point. Not full
     *  equality, because the sheet's placeholder is filled in from the offline packs while the
     *  lookup runs, and the filled-in copy is still the tap's own place. */
    private fun isPlaceholder(cur: Place?, placeholder: Place): Boolean =
        cur != null && cur.id == placeholder.id && cur.location == placeholder.location

    /** The downloaded place packs' row for a tapped label: within 80 m and agreeing by name. */
    private suspend fun offlineTwin(name: String, at: LatLng): Place? = withContext(Dispatchers.IO) {
        runCatching { offlinePoiStore.near(at, 80.0, limit = 12) }.getOrDefault(emptyList())
            .firstOrNull { app.vela.core.util.PlaceNames.same(name, it.name) || nameAgrees(name, it.name, it.address) }
    }

    /** How long a tapped place's sheet may show its loading skeleton before the label's own data
     *  shows anyway. A healthy lookup lands in well under 2 s. */
    private val TAP_RESOLVE_WATCHDOG_MS = 6_000L

    /** Does a Google [listing] name agree with the [tapped] basemap label? Word-set overlap on
     *  normalized tokens, needing the SHORTER name's words (capped at 2) to appear in the other:
     *  "Wild Wasabi Signature" agrees with "Wild Wasabi" (2 shared) but not "Belletreats Dessert"
     *  (0); "SpeeDee Midas" agrees with both the "SpeeDee" and "Midas" listings (a co-brand's
     *  duplicate profiles both stay in the pick pool). Single-character tokens are dropped so
     *  "&"/initials can't fake agreement. */
    /** How near a listing that does NOT agree with the tapped name may be and still become the
     *  place: the same lot, not the far side of the junction. */
    private val NO_NAME_MATCH_M = 60.0

    /** How far a tapped business's listing may be from the tapped point (issue #429). */
    private val BUSINESS_TAP_CAP_M = 1_500.0

    /** How far the "a listing named exactly what I tapped wins" rule may reach. It separates a
     *  store from its own forecourt, which share a lot, so it must not be able to prefer a branch
     *  across town over the business under the finger. Wider than [NO_NAME_MATCH_M] because a big
     *  store and its pumps can sit that far apart. */
    private val SAME_LOT_M = 120.0

    /**
     * The tap resolve's kind pass, for a tapped place whose NAME is the site's rather than the
     * listing's: the open-data row for a fuel station called "<Station> <Pizza counter>" while
     * Google lists the pumps as "<Brand> <Town>". The name search then finds only the other
     * business in the same building, which the kind rule refuses, and the tap linked to nothing.
     *
     * The name still says WHERE: the nearest listing that agrees by name, on the same lot as the
     * tap, is the anchor (the tap's own point when there is none). A search for the tapped kind
     * ([kindText]: the tile's category, "Gas station", or the basemap class) around it returns the
     * candidates, and the nearest one of the same icon group within [NO_NAME_MATCH_M] of the
     * anchor is kept. One extra request, only on a tap that would otherwise not link.
     */
    private suspend fun kindBesideAnchor(name: String, location: LatLng, kindText: String?, group: String?, answerable: List<Place>): List<Place> {
        val q = kindText?.trim()?.takeIf { it.length >= 3 } ?: return emptyList()
        val anchor = answerable
            .filter { nameAgrees(name, it.name, it.address) && it.location.distanceTo(location) <= SAME_LOT_M }
            .minByOrNull { it.location.distanceTo(location) }
        val center = anchor?.location ?: location
        val hits = runCatching { dataSource.searchOnce(q, center) }.getOrDefault(emptyList())
        return hits
            .filter { p ->
                !p.permanentlyClosed && p.location.distanceTo(center) <= NO_NAME_MATCH_M &&
                    PoiIcons.groupFor(p) == group &&
                    p.category?.let { isTransitCategory(it) || it.lowercase() in JUNCTION_CATEGORIES } != true
            }
            .sortedBy { it.location.distanceTo(center) }
            .take(1)
    }

    /** Google categories that are map FURNITURE, never the answer to tapping a business. */
    private val JUNCTION_CATEGORIES = setOf("intersection", "junction", "crossroads", "road", "highway")

    /** The shared same-business rule (`core/util/PlaceNames`, 2026-09-21): descriptor tails, spelling
     *  variants and agreeing identifying words count, shared generic words do not. The town out of
     *  the listing's address is generic for the comparison, so "FIT House Davis" is "FIT House". */
    /**
     * The tap resolve's second pass when nothing agreed by name and the tapped label is written in
     * a script Google answers differently under the app's language: a Japanese label against an
     * English-localized reply reads "東京ミッドタウン" against "Tokyo Midtown", and no name rule
     * bridges that (Tokyo, 2026-09-22: 19% of Google's places linked to the archive under hl=en,
     * 32% under hl=ja, and the tap has only the label). The same search runs in the script's own
     * language ([NameScript.scriptLanguage]), the listings that agree are kept, and the nearest
     * one's English-localized copy is fetched by its own name so the sheet keeps the app language's
     * category and hours; the copy replaces it when the feature ids match, else the foreign
     * listing stands. Two requests at most, only on a cross-script miss.
     */
    private suspend fun crossScriptCandidates(name: String, location: LatLng, query: String, tappedKind: String?, localGeneric: Set<String>, uiLang: String): List<Place> {
        val hl = app.vela.core.util.NameScript.scriptLanguage(name, location.lat, location.lng) ?: return emptyList()
        if (app.vela.core.util.NameScript.sameLanguage(hl, uiLang)) return emptyList()
        val foreign = runCatching { dataSource.searchOnce(query, location, lang = hl) }.getOrDefault(emptyList())
        val agreeing = foreign.filter { p ->
            p.category?.let { isTransitCategory(it) || it.lowercase() in JUNCTION_CATEGORIES } != true &&
                app.vela.core.util.PlaceNames.sameBusiness(
                    name, tappedKind, p.name, PoiIcons.groupFor(p),
                    app.vela.core.util.PlaceNames.cityWords(p.address) + localGeneric,
                )
        }
        if (agreeing.isEmpty()) return emptyList()
        val best = agreeing.minByOrNull { it.location.distanceTo(location) }!!
        val localized = runCatching { dataSource.searchOnce(best.name, best.location) }.getOrDefault(emptyList())
        return agreeing.map { f -> localized.firstOrNull { it.featureId != null && it.featureId == f.featureId } ?: f }
    }

    private fun nameAgrees(tapped: String, listing: String?, address: String? = null): Boolean =
        app.vela.core.util.PlaceNames.agree(tapped, listing, app.vela.core.util.PlaceNames.cityWords(address))

    /** Other Google listings essentially at the same spot as [place] (within ~40 m) —
     *  e.g. a co-branded shop's duplicate profile, or a different unit at the address.
     *  Drawn from search results we already have, so it's free; empty for a place
     *  with nothing co-located. Powers the "Also here" section of the place sheet. */
    /** The street line of an address ("239 G St" out of "239 G St, Davis, CA 95616"),
     *  normalized and with any suite/unit/floor dropped, so two listings in the same
     *  building match even if one carries "Ste A". Null when there's no usable line. */
    private fun streetKey(addr: String?): String? {
        val line = addr?.substringBefore(",")?.lowercase()?.trim()?.takeIf { it.isNotBlank() } ?: return null
        return line
            .replace(Regex("\\s+(ste|suite|unit|apt|apartment|bldg|building|fl|floor|#).*$"), "")
            .replace(Regex("[^a-z0-9 ]"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
            .takeIf { it.isNotBlank() }
    }

    /** The listings under [place] on its sheet, from [rows]: for a house address the businesses
     *  at it ("At this place", `AddressBusinesses.inResults`), else [othersAt]. */
    private fun placesAt(place: Place, rows: List<Place>): List<Place> =
        (if (app.vela.core.search.AddressBusinesses.on()) app.vela.core.search.AddressBusinesses.inResults(place, rows) else null)
            ?: othersAt(place, rows)

    /** Other Google listings genuinely AT [place]'s address — same street line (the
     *  common case), or, when an address is missing, the same building footprint
     *  (tight radius). Pure proximity was too loose: a shop across the street is well
     *  within 40 m but is NOT "also at this location". */
    private fun othersAt(place: Place, candidates: List<Place>): List<Place> {
        val key = streetKey(place.address)
        return candidates.filter { c ->
            val notSelf =
                if (c.featureId != null && place.featureId != null) c.featureId != place.featureId
                else c.name != place.name
            if (!notSelf) return@filter false
            val ck = streetKey(c.address)
            val dist = c.location.distanceTo(place.location)
            if (key != null && ck != null) ck == key && dist < 60.0 // same address + sanity radius
            else dist < 15.0 // no address to compare → same footprint only
        }.take(6)
    }

    /** Long-press the map (or a building) → drop a pin and reverse-geocode it
     *  to an address, like Google's press-and-hold. */
    fun onMapLongPress(location: LatLng) {
        // Dead during a live drive, same as onPoiTap: building/unnamed-POI taps route here too,
        // and an invisible dropped pin surfacing after the drive read as a ghost selection.
        if (_state.value.navigating) return
        // Drawing a shape: a long press is one more point, like a tap.
        if (_state.value.drawing != null) { drawAddPoint(location); return }
        // "Choose on map" is active → a long-press sets that endpoint directly (the quick half of the
        // crosshair flow) instead of dropping a destination pin.
        val pick = _state.value.pickOnMap
        if (pick != null) {
            viewModelScope.launch {
                val place = runCatching { dataSource.reverseGeocode(location) }.getOrNull()
                    ?: Place(id = "pin:${location.lat},${location.lng}", name = appContext.getString(R.string.mapvm_dropped_pin), location = location)
                applyMapPick(pick, place)
            }
            return
        }
        // While planning a trip, a long-press means "route THROUGH here": grab an arbitrary point and
        // add it as a via-stop (then the route reroutes through it). This is the manual way to steer a
        // route around an area/camera - Google's keyless directions and OSRM can't be told "avoid this
        // region", but a hand-placed waypoint forces the detour. The point itself is what matters, so
        // the stop sits at the exact spot pressed; the reverse-geocode only names it.
        if (_state.value.directionsOpen && !_state.value.pickingOrigin && !_state.value.pickingDest && !_state.value.pickingStop) {
            // Only when the chooser is MINIMIZED to its Start bar and the steps viewer is closed
            // (user 2026-07-15). Plain building/unnamed-POI taps funnel into this handler too, so
            // with the full picker (or the step list) covering the map, a stray tap on the visible
            // strip of map silently added a stop and rerouted the trip. Minimized, the map is the
            // primary surface and routing through a pressed point is plausibly deliberate. A
            // suppressed press does nothing at all: dropping a pin instead would load a place
            // sheet invisibly under the chooser (the ghost-selection class of bug).
            if (_state.value.showSteps || !directionsMinimized) return
            viewModelScope.launch {
                val geo = runCatching { dataSource.reverseGeocode(location) }.getOrNull()
                val stop = (geo ?: Place(id = "pin:${location.lat},${location.lng}", name = appContext.getString(R.string.mapvm_dropped_pin), location = location))
                    .copy(location = location)
                addStop(stop)
                // No flash banner: the route refetch that addStop triggers resets `status` a beat later
                // anyway (the banner blinked for a few frames, user 2026-07-13), and the stop appearing in
                // the chooser + the route redrawing through it IS the feedback.
            }
            return
        }
        reviewsJob?.cancel() // a pin never fetches reviews — free the old scrape's WebView/mutex
        _state.update {
            it.copy(
                selected = Place(id = "pin:${location.lat},${location.lng}", name = appContext.getString(R.string.mapvm_dropped_pin), location = location),
                // Frame the PIN, not the last named place. Every other selection path sets center
                // to the picked location; this one didn't, so the sheet-lift camera re-framed on
                // the stale center (the previously selected store/home) and the map jumped THERE
                // when you dropped a pin (dpad-vela user report 2026-07-16, reproduced upstream).
                center = location, centerZoom = null,
                results = emptyList(),
                resultsCollapsed = false,
                showSearchThisArea = false,
                placesHere = emptyList(),
                reviews = emptyList(),
                // A dropped pin never fetches reviews OR photos, and the previous place's in-flight
                // fetches complete behind feature-id gates that no longer match — so any stale
                // loading flag would show (shimmer tiles on a bare road / a spinning review row)
                // FOREVER. Clear them all, like the POI-tap block does.
                reviewsLoading = false,
                reviewsFound = 0,
                photosLoading = false,
                loadingDetails = false,
                pickingOrigin = false, pickingDest = false,
                pickingStop = false,
                // A pin dropped right after viewing a transit stop kept that stop's departure
                // board (and its loading spinner) on the pin sheet - the board fields were the
                // one pair this reset missed (device 2026-07-13).
                stopDepartures = null,
                stopDeparturesLoading = false,
            )
        }
        viewModelScope.launch {
            val place = runCatching { dataSource.reverseGeocode(location) }.getOrNull()
            if (place != null && _state.value.selected?.location == location) {
                _state.update { it.copy(selected = place) }
            }
        }
    }

    /** Tap on a house-number LABEL (the map's own `addr:housenumber` or the address overlay's
     *  `number`). Unlike a long-press we KNOW the number the user aimed at, so we LEAD the pin with
     *  that exact number and use the reverse geocode (Google's, else Nominatim's) only for the
     *  street/city ([HouseNumberPin]). */
    fun onAddressLabelTap(number: String, location: LatLng, tileStreet: String? = null) {
        if (_state.value.navigating) return // dead during a live drive, like onPoiTap
        if (_state.value.pickOnMap != null) { onMapLongPress(location); return } // pick-mode reuses the endpoint flow
        // While planning a trip, a tapped house number behaves like any other pressed point:
        // route-through-here when the chooser is minimized, suppressed otherwise (the gate lives
        // in onMapLongPress). Selecting the address here instead set `selected` under the open
        // chooser - an invisible sheet that popped up when the chooser closed.
        if (_state.value.directionsOpen && !_state.value.pickingOrigin && !_state.value.pickingDest && !_state.value.pickingStop) {
            onMapLongPress(location); return
        }
        reviewsJob?.cancel()
        val id = "addr:$number@${location.lat},${location.lng}"
        val immediate = Place(id = id, name = number, location = location)
        _state.update {
            it.copy(
                selected = immediate,
                results = emptyList(),
                resultsCollapsed = false,
                showSearchThisArea = false,
                placesHere = emptyList(),
                reviews = emptyList(),
                reviewsLoading = false,
                reviewsFound = 0,
                photosLoading = false,
                loadingDetails = false,
                pickingOrigin = false, pickingDest = false,
                pickingStop = false,
            )
        }
        viewModelScope.launch {
            val geo = runCatching { dataSource.reverseGeocode(location) }.getOrNull()
            val place = HouseNumberPin.of(immediate, number, geo, tileStreet)
            if (_state.value.selected?.id == id) _state.update { it.copy(selected = place) }
        }
    }

    fun quickSearch(category: String) {
        _state.update { it.copy(query = category) }
        search()
    }

    /**
     * Set when Directions was entered via the place sheet's START pill (issue #272): the moment a
     * route lands, begin guidance instead of parking on the picker. Consumed once - a later route
     * refetch (a mode change, an added stop) must not re-launch nav behind the user.
     */
    @Volatile var autoStartOnRoute = false
        private set(v) { field = v; if (v) autoStartArmedAtMs = android.os.SystemClock.elapsedRealtime() }
    @Volatile private var autoStartArmedAtMs = 0L

    /** The pending start came from the place sheet's Start or a link set to start a drive, so it
     *  asks about tolls like the chooser's Start (issue #909). False for the re-plan from here that
     *  a chooser Start, which already asked, sets off. */
    @Volatile var autoStartAsksTolls = false
        private set

    /** A start is waiting for its route. It lapses after [AUTO_START_TTL_MS]: a link that found
     *  no place, or a search that failed, must not start the next route the user opens. */
    fun autoStartPending(): Boolean =
        autoStartOnRoute && android.os.SystemClock.elapsedRealtime() - autoStartArmedAtMs < AUTO_START_TTL_MS

    fun consumeAutoStart(): Boolean {
        val pending = autoStartPending()
        autoStartOnRoute = false
        return pending
    }

    /** Directions for the selected place, launching guidance as soon as a route exists. */
    fun startNavToSelected() {
        autoStartOnRoute = true
        autoStartAsksTolls = true
        routeToSelected()
    }

    /** Point the routing flag at this trip's traffic choice ([app.vela.ui.RouteTrafficOnTap]). */
    fun syncRouteTraffic() {
        app.vela.core.data.RoutingPrefs.googleTraffic = !app.vela.ui.RouteTrafficOnTap.on.value || _state.value.routeTrafficRequested
    }

    /** "Show traffic" tapped: ask Google for this trip and refetch the routes. */
    fun requestRouteTraffic() {
        _state.update { it.copy(routeTrafficRequested = true) }
        syncRouteTraffic()
        modeEtaCache.clear()
        route(_state.value.travelMode)
    }

    /** A result card's Directions pill. While the list is a pick for a trip already being
     *  planned (a stop, a new start or end, a stop along the way) or for a live drive, the pick
     *  is the whole action: [selectPlace] makes it, and routing to "the selected place" after it
     *  would start a fresh trip to the old destination and drop every stop. */
    fun directionsTo(p: Place) {
        val s = _state.value
        val picking = s.navigating || s.alongRouteDest != null || s.pickingStop || s.pickingDest || s.pickingOrigin
        selectPlace(p)
        if (!picking) routeToSelected()
    }

    fun routeToSelected() = routeToSelectedFrom(null)

    /** Directions to the selected place from [from], null for your location. */
    private fun routeToSelectedFrom(from: Place?) {
        // A fresh trip is no longer the saved route it may have been opened from (openSavedRoute
        // sets the id again after calling this).
        _state.update { it.copy(routeTrafficRequested = false, openSavedRouteId = null) }
        syncRouteTraffic()
        val sel = _state.value.selected ?: return
        // A business that hides its address: Google's point for it is a stand-in.
        if (app.vela.core.search.UnlocatedPlaces.has(sel)) return
        // A custom map's planned route: Directions opens the trip through its stops.
        if (sel.id.startsWith("shape:")) openedShape?.takeIf { it.stops.size >= 2 }?.let { openShapeTrip(it); return }
        // The chooser opens seconds before Start: load the neural voice now (it no longer loads at
        // launch), so the "Starting navigation" opener is not waiting on it.
        voice.neural?.warmUp()
        // Start each directions session clean — don't inherit a custom origin, stops, or
        // pick-mode left over from a previous place's directions.
        _state.update { it.copy(directionsOpen = true, directionsReversed = false, directionsOrigin = from, pickingOrigin = false, pickingDest = false, directionsWaypoints = emptyList(), pickingStop = false) }
        // Walking back to the car is the parking spot's whole point — default to WALK there.
        // Otherwise every session opens on the STICKY last-used mode (user 2026-07-11).
        val (avTolls, avHighways, avFerries) = stickyAvoid()
        _state.update { it.copy(avoidTolls = avTolls, avoidTollsTrip = false, avoidHighways = avHighways, avoidFerries = avFerries) }
        syncRoutingAvoid()
        val fromLink = linkMode.also { linkMode = null }
        val mode = fromLink ?: if (sel.id.startsWith("parking:")) TravelMode.WALK else stickyTravelMode()
        // A fresh trip carries no link's dragged points or not-found note: a link's trip sets
        // those itself (openTripLink) and never comes through here.
        linkPlan = null
        clearLinkTrip()
        when {
            fromLink != null -> { _state.update { it.copy(travelMode = fromLink) }; route(fromLink) }
            mode != _state.value.travelMode -> setTravelMode(mode)
            else -> route(mode)
        }
    }

    // ---- Parking spot ----------------------------------------------------------------
    // Long-press the locate button: remember where the car is. Persisted so it survives
    // app restarts; the map shows a small "Parked" chip while one is set.

    /** Saves the current fix as the parking spot. False when there's no location yet.
     *  Every save also lands in the HISTORY (newest first, capped), so an accidental
     *  overwrite is recoverable from the P button's long-press or Settings. */
    fun saveParkingSpot(): Boolean {
        saveParkingAt(_state.value.myLocation ?: return false)
        return true
    }

    /** Saves [here] as the parking spot, into the history too: [saveParkingSpot], and the car's
     *  arrival card with the car's own fix ([app.vela.car.CarParking]). */
    private fun saveParkingAt(here: LatLng) {
        val now = System.currentTimeMillis()
        val history = parkingStore.save(app.vela.core.model.ParkedSpot(here.lat, here.lng, now))
        _state.update { it.copy(parkingSpot = here, parkedAtMillis = now, parkingHistory = history) }
    }

    fun clearParkingSpot() {
        // Only the CURRENT spot clears — history stays (it's the safety net).
        parkingStore.clearCurrent()
        _state.update { it.copy(parkingSpot = null, parkedAtMillis = 0L) }
    }

    /** Makes a history entry the current spot again (accidental-overwrite recovery). */
    fun restoreParkingFromHistory(entry: app.vela.core.model.ParkedSpot) {
        parkingStore.restore(entry)
        _state.update { it.copy(parkingSpot = entry.location, parkedAtMillis = entry.savedAtMillis) }
    }

    fun deleteParkingHistoryEntry(entry: app.vela.core.model.ParkedSpot) {
        val history = parkingStore.deleteFromHistory(entry)
        _state.update { it.copy(parkingHistory = history) }
    }

    fun clearParkingHistory() {
        parkingStore.clearHistory()
        _state.update { it.copy(parkingHistory = emptyList()) }
    }

    // ---- Place lists (issue #1) -------------------------------------------------------

    /** Creates a list and returns its id (so the caller can immediately add a place to it). */
    fun createList(name: String, icon: String = "bookmark", color: Long = 0xFF1A73E8): String {
        val id = "list:" + name.hashCode().toString(16) + ":" + _state.value.lists.size
        _state.update { it.copy(lists = listStore.create(app.vela.core.model.PlaceList(id, name.trim(), icon, color))) }
        return id
    }

    fun updateList(list: app.vela.core.model.PlaceList) {
        _state.update { it.copy(lists = listStore.update(list)) }
    }

    /** Custom list order (issue #343): nudge a list up or down; the store's order is the display order. */
    fun moveList(listId: String, delta: Int) {
        _state.update { it.copy(lists = listStore.move(listId, delta)) }
    }

    fun deleteList(listId: String) {
        _state.update {
            it.copy(
                lists = listStore.delete(listId),
                // If we were viewing it, drop back to the map.
                results = if (it.openListId == listId) emptyList() else it.results,
                openListId = if (it.openListId == listId) null else it.openListId,
                query = if (it.openListId == listId) "" else it.query,
            )
        }
    }

    fun addPlaceToList(listId: String, place: Place) {
        _state.update { it.copy(lists = listStore.addPlace(listId, app.vela.core.model.ListPlace.of(place))) }
    }

    fun removePlaceFromList(listId: String, place: Place) {
        val lists = listStore.removePlace(listId, place.id, place.featureId)
        _state.update { it.copy(lists = lists, results = refreshedOpenList(it, lists) ?: it.results) }
    }

    // ---- A list's sound when a drive passes one of its places (PassAlerts) ----

    private val passTracker = app.vela.core.nav.PassAlerts.Tracker()
    private var passTargetsFor: List<app.vela.core.model.PlaceList>? = null
    private var passTargets: List<app.vela.core.nav.PassAlerts.Target> = emptyList()

    private fun passAlert(here: LatLng, speedMps: Double?, nowMs: Long) {
        val lists = _state.value.lists
        if (lists !== passTargetsFor) {
            passTargetsFor = lists
            passTargets = lists.filter { !it.alert.isNullOrBlank() }.flatMap { l ->
                l.places.map { p -> app.vela.core.nav.PassAlerts.Target("${l.id}|${p.id}", p.name, LatLng(p.lat, p.lng), l.alert!!, l.name) }
            }
        }
        if (passTargets.isEmpty()) return
        val goingTo = if (navSession.state.value.navigating) listOfNotNull(destination) + navSession.remainingStops().map { it.location } else emptyList()
        val hit = passTracker.onFix(here, speedMps, nowMs, passTargets, goingTo) ?: return
        android.util.Log.i("VelaPassAlert", "passing a listed place: ${hit.sound}, ${passTargets.size} place(s) watched") // never the name
        playListSound(hit.sound, hit.name)
        flashStatus(if (hit.list.isBlank()) hit.name else "${hit.name} · ${hit.list}", 5_000L)
    }

    /** Plays a list sound: its tone, or [name] spoken for the "say its name" choice. Also the
     *  list editor's preview. */
    fun playListSound(sound: String, name: String) {
        val notes = app.vela.core.nav.PassAlerts.notes(sound)
        if (notes != null) voice.placeTone(notes) else if (sound == app.vela.core.nav.PassAlerts.NAME && name.isNotBlank()) voice.speak(name)
    }

    // Several places at once.

    /** Rename one entry of a list from its selection bar (issue #736): the same rename as the
     *  sheet's, so a saved record and the entry in every other list follow. */
    fun renameListEntry(listId: String, placeId: String, name: String) {
        val entry = _state.value.lists.firstOrNull { it.id == listId }?.places?.firstOrNull { it.id == placeId } ?: return
        renamePlace(entry.toPlace(), name)
    }

    fun removePlacesFromList(listId: String, ids: Set<String>) {
        val lists = listStore.removePlaces(listId, ids)
        _state.update { it.copy(lists = lists, results = refreshedOpenList(it, lists) ?: it.results) }
    }

    fun movePlacesToList(fromListId: String, ids: Set<String>, toListId: String) {
        val lists = listStore.movePlaces(fromListId, ids, toListId)
        _state.update { it.copy(lists = lists, results = refreshedOpenList(it, lists) ?: it.results) }
        lists.firstOrNull { it.id == toListId }?.let { flashStatus(appContext.getString(R.string.bulk_moved, ids.size, it.name)) }
    }

    /** Saved places (the starred ones outside any list). */
    fun removeSavedPlaces(ids: Set<String>) {
        val saved = savedStore.removeAll(ids)
        _state.update { it.copy(saved = saved) }
    }

    fun moveSavedPlacesToList(ids: Set<String>, toListId: String) {
        val moving = _state.value.saved.filter { it.id in ids }
        if (moving.isEmpty() || _state.value.lists.none { it.id == toListId }) return
        // The place's own icon goes with it (the list copy has the same field).
        val lists = listStore.addPlaces(toListId, moving.map { app.vela.core.model.ListPlace.of(it.toPlace()).copy(icon = it.icon) })
        val saved = savedStore.removeAll(ids)
        _state.update { it.copy(lists = lists, saved = saved, results = refreshedOpenList(it, lists) ?: it.results) }
        lists.firstOrNull { it.id == toListId }?.let { flashStatus(appContext.getString(R.string.bulk_moved, moving.size, it.name)) }
    }

    /** When the results sheet is showing an open list, rebuild it from [lists] so a
     *  note edit / removal shows immediately (the rows are a snapshot from openList()). */
    private fun refreshedOpenList(st: MapUiState, lists: List<app.vela.core.model.PlaceList>): List<Place>? =
        st.openListId?.let { id -> lists.firstOrNull { it.id == id }?.let { listRows(it) } }

    /** The rows an open list shows: its places and planned routes, less the layers switched off. */
    private fun listRows(list: app.vela.core.model.PlaceList): List<Place> =
        list.places.filter { it.layer == null || it.layer !in list.hiddenLayers }.map { it.toPlace() } +
            routeRows(list.shapes.filter { it.layer == null || it.layer !in list.hiddenLayers })

    /** Sets/clears the owner's note on a place across every list, and reflects it on the
     *  open sheet so the change shows immediately. Keyed by feature id AND place id — the
     *  volatile id alone lost notes on re-resolved chain listings (the Safeway bug). */
    fun setPlaceNote(place: Place, note: String?) {
        val lists = listStore.setNote(place.id, note, place.featureId)
        _state.update {
            it.copy(
                lists = lists,
                results = refreshedOpenList(it, lists) ?: it.results,
                selected = it.selected?.let { s ->
                    if (s.id == place.id || (place.featureId != null && s.featureId == place.featureId)) {
                        s.copy(savedNote = note?.ifBlank { null })
                    } else s
                },
            )
        }
    }

    /** Sets/clears the place's own map icon (issue #629) wherever it is saved: every list holding
     *  it and the quick-saves. Null goes back to the list's icon (or the default bookmark). */
    fun setPlaceIcon(place: Place, icon: String?) {
        val lists = listStore.setIcon(place.id, icon, place.featureId)
        savedStore.setIcon(place.id, icon)
        _state.update { it.copy(lists = lists, saved = savedStore.saved()) }
    }

    /** The icon the place has now: its own, if it has one (issue #629). */
    fun placeIcon(place: Place): String? =
        _state.value.lists.asSequence().flatMap { it.places.asSequence() }.firstOrNull { it.matches(place.id, place.featureId) }?.icon
            ?: _state.value.saved.firstOrNull { it.id == place.id }?.icon

    /** Which lists a place is in (drives the sheet's "Saved in <list>" + checkmarks). */
    fun listsContaining(place: Place): List<app.vela.core.model.PlaceList> =
        _state.value.lists.filter { l -> l.places.any { it.matches(place.id, place.featureId) } }

    /** Carry the user's saved list note onto a freshly opened place: a place opened from the
     *  map or search is rebuilt from Google data (savedNote = null) even when a list holds a
     *  note for it, so without this the note only ever showed when opened FROM the list. */
    private fun withListNote(p: Place): Place {
        if (p.savedNote != null) return p
        val note = _state.value.lists.asSequence()
            .flatMap { it.places.asSequence() }
            .firstOrNull { it.matches(p.id, p.featureId) }
            ?.note
        return if (note != null) p.copy(savedNote = note) else p
    }

    /** Saves the currently-previewed imported Google list into Your lists (the Save banner).
     *  Saving the same import again refreshes its list and keeps the name, icon, color and sound
     *  set on it. Returns the new/updated list id. */
    fun saveImportedList(): String? {
        val imp = _state.value.pendingImport ?: return null
        val (existing, listId) = app.vela.core.data.importTarget(listStore.lists(), imp.title, imp.sourceId)
        val places = imp.places.map { app.vela.core.model.ListPlace.of(it) }
        val hidden = _state.value.pendingHiddenLayers.toList()
        val list = existing?.copy(description = imp.description, places = places, shapes = imp.shapes, hiddenLayers = hidden)
            ?: app.vela.core.model.PlaceList(
                id = listId, name = imp.title, icon = "bookmark",
                description = imp.description, places = places, shapes = imp.shapes, hiddenLayers = hidden,
            )
        val lists = if (existing != null) listStore.update(list) else listStore.create(list)
        _state.update { it.copy(lists = lists, pendingImport = null, openListId = listId) }
        return listId
    }

    // ---- Drawing on the map (2026-10-04): lines and areas of your own, kept in "My drawings" ----
    fun startDrawing() {
        if (_state.value.navigating) return
        clearSearch()
        _state.update { it.copy(selected = null, drawing = DrawState()) }
    }
    /** The ruler (issue #910): the drawing bar in measure mode, which saves nothing. */
    fun startMeasure() {
        if (_state.value.navigating) return
        clearSearch()
        _state.update { it.copy(selected = null, drawing = DrawState(measure = true, color = DRAW_COLORS[1])) }
    }
    fun drawAddPoint(p: LatLng) = _state.update { s -> s.drawing?.let { d -> if (d.pts.size >= 4000) s else s.copy(drawing = d.add(p.lat, p.lng)) } ?: s }
    fun drawMovePoint(index: Int, to: LatLng) = _state.update { s ->
        s.drawing?.takeIf { index * 2 + 1 < it.pts.size }?.let { d ->
            s.copy(drawing = d.copy(pts = d.pts.toMutableList().also { it[index * 2] = to.lat; it[index * 2 + 1] = to.lng }))
        } ?: s
    }
    fun drawRemovePoint(index: Int) = _state.update { s -> s.drawing?.let { d -> s.copy(drawing = d.remove(index)) } ?: s }
    /** Opens the shape whose sheet is up in the drawing bar: move, add or remove its points,
     *  change its kind, color or name; Save puts it back where it was kept. */
    fun editOpenedShape() {
        val shape = openedShape ?: return
        if (_state.value.navigating || listStore.lists().none { shape in it.shapes }) return
        clearSearch()
        _state.update { it.copy(selected = null, drawing = DrawState(pts = shape.pts, closed = shape.closed, color = shape.color, editOf = shape, name = shape.name)) }
    }
    fun drawUndo() = _state.update { s -> s.drawing?.let { d -> s.copy(drawing = d.undo()) } ?: s }
    /** The name typed in the drawing bar, kept with the drawing so it outlives the bar. */
    fun drawSetName(name: String) = _state.update { s -> s.drawing?.let { d -> s.copy(drawing = d.copy(name = name)) } ?: s }
    fun drawSetClosed(closed: Boolean) = _state.update { s -> s.drawing?.let { d -> s.copy(drawing = d.copy(closed = closed)) } ?: s }
    fun drawSetColor(color: Long) = _state.update { s -> s.drawing?.let { d -> s.copy(drawing = d.copy(color = color)) } ?: s }
    fun cancelDrawing() = _state.update { it.copy(drawing = null) }

    /** Keeps the drawn shape in the "My drawings" list (made on first use). */
    fun saveDrawing(name: String) {
        val d = _state.value.drawing ?: return
        if (d.pts.size / 2 < (if (d.closed) 3 else 2)) return
        // A changed shape goes back into the list it came from, in its old place; what the
        // drawing bar does not show (description, layer, a route's stops) is kept.
        d.editOf?.let { old ->
            val home = listStore.lists().firstOrNull { old in it.shapes } ?: return@let
            val changed = old.copy(
                name = name.trim().ifBlank { old.name }, pts = d.pts, closed = d.closed, color = d.color,
                fill = if (d.closed) (old.fill?.takeIf { old.closed && old.color == d.color } ?: ((d.color and 0x00FFFFFFL) or 0x40000000L)) else null,
            )
            val lists = listStore.update(home.copy(shapes = home.shapes.map { if (it == old) changed else it }))
            _state.update { it.copy(lists = lists, drawing = null) }
            flashStatus(appContext.getString(R.string.draw_changed, changed.name))
            return
        }
        val existing = listStore.lists().firstOrNull { it.id == DRAWINGS_LIST_ID }
        val n = (existing?.shapes?.size ?: 0) + 1
        val shape = app.vela.core.model.MapShape(
            name = name.trim().ifBlank { appContext.getString(if (d.closed) R.string.shape_area else R.string.shape_line) + " " + n },
            pts = d.pts, closed = d.closed, color = d.color, width = 4f,
            fill = if (d.closed) (d.color and 0x00FFFFFFL) or 0x40000000L else null,
        )
        val lists = if (existing != null) listStore.update(existing.copy(shapes = existing.shapes + shape))
            else listStore.create(app.vela.core.model.PlaceList(id = DRAWINGS_LIST_ID, name = appContext.getString(R.string.draw_list_name), icon = "bookmark", shapes = listOf(shape)))
        _state.update { it.copy(lists = lists, drawing = null) }
        flashStatus(appContext.getString(R.string.draw_saved, shape.name))
    }

    /** The shape whose sheet is open (see [openShape]), for the sheet's Delete action. */
    private var openedShape: app.vela.core.model.MapShape? = null
    fun deleteOpenedShape() {
        val shape = openedShape ?: return
        val list = listStore.lists().firstOrNull { shape in it.shapes } ?: return
        val lists = listStore.update(list.copy(shapes = list.shapes - shape))
        openedShape = null
        _state.update { it.copy(lists = lists, selected = null) }
    }

    init {
        app.vela.ui.ParkingActions.saveHere = ::saveParkingSpot
        app.vela.ui.ParkingActions.saveAt = ::saveParkingAt
        app.vela.ui.ParkingActions.arrivedByCar = { _state.value.travelMode == TravelMode.DRIVE }
        app.vela.ui.ParkingActions.parkedAt = { _state.value.parkedAtMillis }
    }
    init { app.vela.ui.SavedActions.rename = ::renamePlace; app.vela.ui.ShapeActions.delete = ::deleteOpenedShape; app.vela.ui.ShapeActions.edit = ::editOpenedShape; app.vela.ui.RouteActions.pinTrip = ::pinTripShortcut; app.vela.ui.RouteActions.modeKey = { app.vela.ui.TripShortcut.defaultIcon(_state.value.travelMode) }; app.vela.ui.RouteActions.camerasChanged = { cameraRoutePlan.chipTapped(app.vela.ui.FlockRouteAlert.on.value || app.vela.ui.WazeAlertsPrefs.evadePoliceOn.value); if (_state.value.directionsOpen) route(_state.value.travelMode) }; app.vela.ui.RouteActions.policeEvadeChanged = { cameraRoutePlan.chipTapped(app.vela.ui.FlockRouteAlert.on.value || app.vela.ui.WazeAlertsPrefs.evadePoliceOn.value); if (_state.value.directionsOpen) route(_state.value.travelMode) }; app.vela.ui.RouteActions.bikeShareChanged = ::researchBikeShare; app.vela.ui.RouteActions.bikeDirections = ::bikeDirections; app.vela.ui.RouteActions.walkDirections = ::walkDirections; app.vela.ui.RouteActions.startTransit = ::startTransitNav
        // The camera chip's ask for this trip ends with the directions.
        viewModelScope.launch {
            _state.map { it.directionsOpen }.distinctUntilChanged().collect { open -> if (!open) cameraRoutePlan.clearAsk() }
        }
        // The Bike tab's bike-share trips leave with it: another tab, a closed sheet or a drive.
        viewModelScope.launch {
            _state.map { it.directionsOpen && it.travelMode == TravelMode.BICYCLE && !it.navigating }.distinctUntilChanged().collect { shown ->
                if (!shown) { bikeShareJob?.cancel(); BikeShareTripsShown.clear() }
            }
        }
    }

    // ---- Viewed places, kept for offline (PlaceCache; the storage and the setting are from PR #658) ----
    private fun placeCacheDir(): java.io.File = java.io.File(appContext.filesDir, "placecache")

    /** Viewed places, viewed Street View and the kept pin addresses all go: each says where the
     *  owner has been looking. */
    fun clearViewedPlaces() {
        viewModelScope.launch(Dispatchers.IO) {
            app.vela.core.data.PlaceCache.clear(placeCacheDir())
            app.vela.core.data.StreetViewCache.clear(svCacheDir())
            clearPinAddresses()
            runCatching { webPopularTimes.clearCache() }
        }
    }

    /** The reverse geocode's earlier answers ([app.vela.core.data.PinAddressCache]). */
    private fun clearPinAddresses() {
        runCatching { (dataSource as? app.vela.core.data.google.GoogleMapsDataSource)?.pinCache?.clear() }
    }

    /** Saves the open place a few seconds after it stops changing: what was actually loaded for
     *  it and nothing more (no extra request is made so that there is something to store). */
    init {
        viewModelScope.launch {
            _state.map { Triple(it.selected, it.reviews, it.offline) }.distinctUntilChanged().collectLatest { (sel, reviews, off) ->
                if (sel == null || sel.featureId == null || off || !app.vela.ui.OfflinePlaces.on.value || app.vela.ui.GoogleFree.on.value) return@collectLatest
                delay(4_000)
                withContext(Dispatchers.IO) {
                    val dir = placeCacheDir()
                    // A reopened place may not have its reviews or gallery loaded this time: keep the fuller copy.
                    val prev = app.vela.core.data.PlaceCache.load(dir, sel)
                    val place = if ((prev?.place?.photoUrls?.size ?: 0) > sel.photoUrls.size) sel.copy(photoUrls = prev!!.place.photoUrls) else sel
                    app.vela.core.data.PlaceCache.save(dir, place, reviews.ifEmpty { prev?.reviews.orEmpty() }.take(40))
                    app.vela.core.data.PlaceCache.trim(dir)
                }
            }
        }
    }

    /** No network: fill the open sheet from the copy saved when the place was last seen online.
     *  The open-or-closed line is left out, so the sheet works it out from the hours for now. */
    private fun showViewedCopy(p: Place) {
        if (!offlineNow() || !app.vela.ui.OfflinePlaces.on.value) return
        viewModelScope.launch {
            val rec = withContext(Dispatchers.IO) { app.vela.core.data.PlaceCache.load(placeCacheDir(), p) } ?: return@launch
            _state.update { st ->
                val cur = st.selected
                if (cur?.id != p.id) st else st.copy(
                    selected = rec.place.copy(
                        id = cur.id, location = cur.location, savedNote = cur.savedNote ?: rec.place.savedNote,
                        statusText = null, openNow = null,
                        // The kept copy's distance is from wherever it was measured on that visit.
                        distanceMeters = cur.distanceMeters ?: plausibleBias(st.myLocation)?.distanceTo(cur.location),
                    ),
                    reviews = st.reviews.ifEmpty { rec.reviews },
                )
            }
        }
    }

    /** One results row per planned route among [shapes] (a custom map's directions layers). */
    private fun routeRows(shapes: List<app.vela.core.model.MapShape>): List<Place> =
        shapes.filter { it.stops.size >= 2 }.map { s ->
            Place(
                id = ROUTE_ROW_ID + (s.name + s.pts.take(4)).hashCode().toString(16),
                name = s.name.ifBlank { s.layer ?: appContext.getString(R.string.shape_line) },
                location = LatLng(s.stops.first().lat, s.stops.first().lng),
                category = appContext.getString(R.string.shape_route_measure, app.vela.ui.formatDistance(app.vela.core.util.ShapeMeasure.lengthM(s.pts)), s.stops.size),
            )
        }

    private fun shapeForRow(p: Place): app.vela.core.model.MapShape? {
        val s = _state.value
        val all = s.pendingImport?.shapes.orEmpty() + s.lists.flatMap { it.shapes }
        return all.firstOrNull { ROUTE_ROW_ID + (it.name + it.pts.take(4)).hashCode().toString(16) == p.id }
    }

    /** Opens a planned route in the route chooser: its last stop as the destination, the others as
     *  stops. Near its first stop the trip starts from you; far from it, it is shown as planned. */
    private fun openShapeTrip(shape: app.vela.core.model.MapShape) {
        val stops = shape.stops.mapIndexed { i, st -> Place(id = "shape-stop:$i:" + st.name.hashCode().toString(16), name = st.name, location = LatLng(st.lat, st.lng)) }
        val dest = stops.last()
        val me = _state.value.myLocation
        val toFirst = me?.distanceTo(stops.first().location)
        val pts = when {
            toFirst == null || toFirst > TRIP_NEAR_M -> stops.map { app.vela.ui.place.TripPoint(it) }
            toFirst <= TRIP_AT_START_M -> listOf(app.vela.ui.place.TripPoint(null)) + stops.drop(1).map { app.vela.ui.place.TripPoint(it) }
            else -> listOf(app.vela.ui.place.TripPoint(null)) + stops.map { app.vela.ui.place.TripPoint(it) }
        }
        _state.update { it.copy(selected = dest, routeTrafficRequested = false, openSavedRouteId = null) }
        // routeToSelected does the chooser's setup (voice, sticky mode, traffic choice); the trip
        // through the stops then replaces its plain route.
        routeToSelected()
        applyTrip(pts)
    }

    /** A tapped line or area of a custom map (issue #669): a sheet at the tapped point with its
     *  name, what it measures (a line's length; an area's size and perimeter) and its description. */
    fun openShape(shape: app.vela.core.model.MapShape, at: LatLng) {
        if (_state.value.navigating) return
        openedShape = shape
        val len = app.vela.core.util.ShapeMeasure.lengthM(shape.pts, shape.closed)
        val measure = if (shape.closed) appContext.getString(R.string.shape_area_measure, app.vela.ui.formatArea(app.vela.core.util.ShapeMeasure.areaM2(shape.pts)), app.vela.ui.formatDistance(len))
            else if (shape.stops.size >= 2) appContext.getString(R.string.shape_route_measure, app.vela.ui.formatDistance(len), shape.stops.size)
            else appContext.getString(R.string.shape_line_measure, app.vela.ui.formatDistance(len))
        // A planned route lists what it runs through, in order, under its own description.
        val stopsNote = shape.stops.takeIf { it.size >= 2 }?.mapIndexed { i, st -> "${i + 1}. ${st.name}" }?.joinToString("\n")
        val place = Place(
            id = "shape:" + (shape.name + shape.pts.take(4)).hashCode().toString(16),
            name = shape.name.ifBlank { shape.layer ?: appContext.getString(if (shape.closed) R.string.shape_area else R.string.shape_line) },
            // The measure rides the address line: a category would make the sheet treat the shape as
            // a business listing ("Hours not listed", a reviews tab).
            location = at, address = measure, savedNote = listOfNotNull(shape.description, stopsNote).joinToString("\n\n").ifBlank { null }, mapLayer = shape.layer,
        )
        reviewsJob?.cancel()
        _state.update {
            it.copy(
                selected = place, placesHere = emptyList(), reviews = emptyList(), reviewsLoading = false, reviewsFound = 0,
                photosLoading = false, loadingDetails = false, stopDepartures = null, stopDeparturesLoading = false, stopDeparturesFor = null,
            )
        }
    }

    /** Show or hide one layer of a saved custom map (issue #669); the open list follows. */
    /** Shows or hides one layer of the custom map being looked at before it is saved. */
    fun togglePendingLayer(layer: String) {
        val imp = _state.value.pendingImport ?: return
        val hidden = _state.value.pendingHiddenLayers.let { if (layer in it) it - layer else it + layer }
        _state.update {
            it.copy(
                pendingHiddenLayers = hidden, selected = null,
                results = imp.places.filter { p -> p.mapLayer == null || p.mapLayer !in hidden } + routeRows(imp.shapes.filter { sh -> sh.layer == null || sh.layer !in hidden }),
            )
        }
    }

    fun toggleListLayer(listId: String, layer: String) {
        val list = listStore.lists().firstOrNull { it.id == listId } ?: return
        val hidden = if (layer in list.hiddenLayers) list.hiddenLayers - layer else list.hiddenLayers + layer
        val lists = listStore.update(list.copy(hiddenLayers = hidden))
        _state.update { it.copy(lists = lists) }
        if (_state.value.openListId == listId) openList(listId)
    }

    /** Opens a list as search results (its places), the list name in the search bar. Opened
     *  while picking a stop or a trip end, the list offers its places only (a saved route is no
     *  stop) and the trip being planned stays selected, so a tap on a row adds it (issue #1186). */
    fun openList(listId: String) {
        val list = _state.value.lists.firstOrNull { it.id == listId } ?: return
        val picking = _state.value.let { it.pickingStop || it.pickingDest || it.pickingOrigin }
        val places = if (picking) {
            list.places.filter { it.layer == null || it.layer !in list.hiddenLayers }.map { it.toPlace() }
        } else listRows(list)
        _state.update {
            it.copy(
                results = places, query = list.name, openListId = listId,
                selected = if (picking) it.selected else null, resultsCollapsed = false, searching = false, status = null,
            )
        }
    }

    /** Opens the parked car as a place sheet (tap the map pin, or the P button while a
     *  spot is set). Sets `selected` directly — a synthetic place must not trigger the
     *  Google detail fetches [selectPlace] runs. [label] is the localized "Parked car". */
    fun showParkedCar(label: String) {
        val spot = _state.value.parkingSpot ?: return
        val p = fromHere(Place(id = "parking:${spot.lat},${spot.lng}", name = label, location = spot))
        // A parked car never fetches reviews/photos/details — but the PREVIOUS place's in-flight
        // scrape (and its reviews/shimmer flags) would otherwise bleed onto the parking sheet
        // ("loading reviews on the parked car" bug). Cancel + clear them, like the pin/POI paths.
        reviewsJob?.cancel()
        routeJob?.cancel()
        // Frame the spot too — opened from the P button while browsing another city, the
        // sheet alone doesn't tell you WHERE the car is.
        _state.update {
            it.copy(
                selected = p, results = emptyList(), query = "", directionsOpen = false,
                placesHere = emptyList(), reviews = emptyList(), reviewsLoading = false,
                reviewsFound = 0, photosLoading = false, loadingDetails = false,
                stopDepartures = null, stopDeparturesLoading = false, stopDeparturesFor = null,
                routes = emptyList(), activeRoute = null, showSteps = false, previewStepIndex = null,
                transit = emptyList(), transitLoading = false,
                center = spot, recenterTick = it.recenterTick + 1,
            )
        }
    }

    /** "Save where I park" ([app.vela.ui.AutoParking]): a spot saved anywhere shows on the map;
     *  steps are counted while the car stands still after a drive with Vela on screen; Vela leaving
     *  the screen near a drive's destination, or a drive ending on foot, is the phone leaving the
     *  car. Leaving the screen anywhere else (at a light) is not. */
    private fun startAutoParking() {
        val ap = app.vela.ui.AutoParking
        viewModelScope.launch {
            ap.saved.collect {
                restoreParkingSpot()
                if (app.vela.ui.AppVisibility.foreground.value) {
                    android.widget.Toast.makeText(appContext, app.vela.R.string.map_parking_auto_saved, android.widget.Toast.LENGTH_SHORT).show()
                }
            }
        }
        viewModelScope.launch {
            app.vela.ui.AppVisibility.foreground.collect { fg ->
                if (fg) return@collect
                val s = navSession.state.value
                val dest = s.route?.polyline?.lastOrNull() ?: return@collect
                val here = _state.value.myLocation ?: return@collect
                if ((s.navigating || s.arrived) && here.distanceTo(dest) <= PARK_NEAR_DEST_M) ap.leave("off screen at the destination")
            }
        }
        viewModelScope.launch {
            kotlinx.coroutines.flow.combine(
                ap.parked,
                app.vela.ui.AppVisibility.foreground,
                androidx.compose.runtime.snapshotFlow { ap.on.value },
                _state.map { it.replaying }.distinctUntilChanged(),
            ) { parked, fg, on, replaying -> parked && fg && on && !replaying }.distinctUntilChanged().collectLatest { wanted ->
                if (!wanted) return@collectLatest
                app.vela.core.location.WalkSense.steps(appContext).collect { ap.onStep(it.tSec) }
            }
        }
        navSession.onWalkedOff = { ap.leave("drive ended on foot") }
    }

    private fun restoreParkingSpot() {
        val history = parkingStore.history()
        val current = parkingStore.current()
        _state.update {
            it.copy(
                parkingHistory = history,
                parkingSpot = current?.let { c -> LatLng(c.lat, c.lng) },
                parkedAtMillis = current?.savedAtMillis ?: 0L,
            )
        }
    }


    /** Swap origin and destination — route the other way (you ⇄ the place). The stop list is
     *  physically reversed too, so STORED order always == DISPLAYED order == TRAVEL order — otherwise
     *  the panel would list stops opposite to how they're driven and the reorder arrows would act
     *  inverted on a reversed trip. */
    fun swapDirections() {
        _state.update {
            it.copy(
                directionsReversed = !it.directionsReversed,
                directionsWaypoints = it.directionsWaypoints.reversed(),
            )
        }
        route(_state.value.travelMode)
    }

    /** Tapped the directions "From" row → the next search pick becomes the origin
     *  (not a destination). The UI opens the search overlay; [setDirectionsOrigin] or
     *  [cancelPickOrigin] ends the mode. */
    // Every pick starts CLEAN (issue #405, 2026-09-13): the destination search's results were
    // still in state, so the picker's first keystroke flipped the overlay off the entry page,
    // the field lost focus after one character, and a stale list sat under the picker.
    fun beginPickOrigin() = _state.update { it.copy(pickingOrigin = true, pickingDest = false, query = "", suggestions = emptyList(), querySuggestions = emptyList(), localSuggestions = emptyList(), results = emptyList(), resultsCollapsed = false) }

    fun cancelPickOrigin() = _state.update { it.copy(pickingOrigin = false, pickingDest = false) }

    /** Tapped the directions DESTINATION row → the next search pick replaces the destination,
     *  keeping the origin, stops and travel mode (issue #170 — Google lets you edit both ends;
     *  backing out and retyping lost the custom origin). [setDirectionsDestination] or
     *  [cancelPickDestination] ends the mode. */
    fun beginPickDestination() = _state.update {
        it.copy(pickingDest = true, pickingOrigin = false, pickingStop = false, query = "", suggestions = emptyList(), querySuggestions = emptyList(), localSuggestions = emptyList(), results = emptyList(), resultsCollapsed = false)
    }

    fun cancelPickDestination() = _state.update { it.copy(pickingDest = false) }

    /** Swap the destination for [p] and re-route: the chooser stays open, origin + stops stay.
     *  The per-place content (reviews/photos/boards) resets like a fresh selection so closing
     *  the chooser later shows [p]'s own sheet, not the old destination's leftovers. */
    fun setDirectionsDestination(p: Place) {
        routeJob?.cancel()
        _state.update {
            it.copy(
                selected = withListNote(p), pickingDest = false, pickOnMap = null,
                directionsOpen = true, results = emptyList(), query = "", suggestions = emptyList(), querySuggestions = emptyList(), localSuggestions = emptyList(),
                reviews = emptyList(), reviewsLoading = false, reviewsFound = 0, photosLoading = false,
                loadingDetails = false, placesHere = emptyList(),
                stopDepartures = null, stopDeparturesLoading = false, stopDeparturesFor = null,
            )
        }
        route(_state.value.travelMode)
    }

    fun chooseDestOnMap() = _state.update { it.copy(pickingDest = false, pickOnMap = shownPick(MapPick.DEST, it)) }

    /** [pickOnMap] holds the end as the user sees it, which a swapped trip turns around: there the
     *  row labeled End edits [MapUiState.directionsOrigin], and its crosshair asked for "the starting
     *  point" (issue #839). [role] is the end being edited; the answer is the one on screen. The
     *  same flip takes a shown end back to the one to set ([applyMapPick]). */
    private fun shownPick(role: MapPick, s: MapUiState = _state.value): MapPick = when {
        !s.directionsReversed -> role
        role == MapPick.ORIGIN -> MapPick.DEST
        role == MapPick.DEST -> MapPick.ORIGIN
        else -> role
    }

    /** A tap on a saved place's or a list's pin: the place opens, or while "Choose on map" is up it
     *  is the end being set, with its own name and address (a plain selection closed the trip). */
    fun onSavedPin(p: Place) {
        val pick = _state.value.pickOnMap
        if (pick != null) applyMapPick(pick, p) else selectPlace(p)
    }

    /** Set the end the crosshair was showing, [shown], to [place]. */
    private fun applyMapPick(shown: MapPick, place: Place) = when (shownPick(shown)) {
        MapPick.ORIGIN -> setDirectionsOrigin(place)
        MapPick.STOP -> addStop(place)
        MapPick.DEST -> setDirectionsDestination(place)
    }

    /** Set a custom directions origin (a place other than your live location) and
     *  re-route. Clears with [clearRoute]. */
    fun setDirectionsOrigin(p: Place) {
        _state.update { it.copy(directionsOrigin = p, pickingOrigin = false, pickingDest = false, pickOnMap = null) }
        route(_state.value.travelMode)
    }

    /** "Choose on map" for an endpoint — leave the search overlay, show a center crosshair over the
     *  live map, and set that endpoint from wherever the map is centered (or a long-press) on confirm. */
    fun chooseOriginOnMap() = _state.update { it.copy(pickingOrigin = false, pickingDest = false, pickOnMap = shownPick(MapPick.ORIGIN, it)) }
    fun chooseStopOnMap() = _state.update { it.copy(pickingStop = false, pickOnMap = MapPick.STOP) }
    fun cancelChooseOnMap() = _state.update { it.copy(pickOnMap = null) }

    /** Confirm the crosshair pick: reverse-geocode the map's current center and set it as the
     *  origin/stop (falls back to a bare pin if the geocode misses so the endpoint is still set). */
    fun confirmMapPick() {
        val target = _state.value.pickOnMap ?: return
        val at = mapCenter ?: return
        viewModelScope.launch {
            val place = runCatching { dataSource.reverseGeocode(at) }.getOrNull()
                ?: Place(id = "pin:${at.lat},${at.lng}", name = appContext.getString(R.string.mapvm_dropped_pin), location = at)
            applyMapPick(target, place)
        }
    }

    /** Drop a custom origin → route from your live location again. Also exits
     *  pick-mode (it's offered as the top row of the origin picker). */
    fun useMyLocationAsOrigin() {
        _state.update { it.copy(directionsOrigin = null, pickingOrigin = false, pickingDest = false) }
        route(_state.value.travelMode)
    }

    /** Tapped "Add stop" → the next search pick becomes an intermediate stop (multi-stop routing).
     *  [addStop]/[cancelPickStop] ends the mode. */
    fun beginPickStop() {
        stopPickFromEditor = false
        linkFindSlot = -1 // an ordinary Add stop goes last; findLinkStop sets its place after this
        _state.update { it.copy(pickingStop = true, pickingDest = false, editingStops = false, query = "", suggestions = emptyList(), querySuggestions = emptyList(), localSuggestions = emptyList(), results = emptyList(), resultsCollapsed = false) }
    }

    /** "Add stop" in the trip editor. The pick ends back in the editor, with the new stop as
     *  the last row to drag into place: reordering took a trip through the menu (issue 702). */
    fun beginPickStopFromEditor() {
        beginPickStop()
        stopPickFromEditor = true
    }
    private var stopPickFromEditor = false

    /** The dedicated stops editor (reorder / remove / add in one sheet, one reroute on Done).
     *  During nav (issue #402) it opens over the ETA bar; the step sheet closes first so Done
     *  lands back on the bar, not on a list you were not reading. */
    fun openStopsEditor() = _state.update {
        if (it.navigating) it.copy(editingStops = true, showSteps = false, previewStepIndex = null)
        else it.copy(editingStops = true)
    }

    fun closeStopsEditor() = _state.update { it.copy(editingStops = false) }

    /** The stops still ahead on the drive, as the editor's rows: the chooser's Place where the
     *  session's stop came from one (same coordinates), else a bare Place carrying the label. */
    fun navStopsForEditor(): List<Place> = nav.navStopsForEditor()

    /** Issue #604: take the NEXT stop out of the drive (the step sheet's "Remove next"). One
     *  replan from here, the same path as the stops editor's Done. */
    fun removeNextStop() {
        val stops = navStopsForEditor()
        if (stops.isNotEmpty()) applyStops(stops.drop(1))
    }

    /** True when the place offered by a tap during the drive is already one of the stops ahead. */
    fun navTapCandidateIsStop(): Boolean {
        val c = _state.value.navTapCandidate ?: return false
        return navStopsForEditor().any { it.location.distanceTo(c.location) < NAV_STOP_MATCH_M }
    }

    /** Issue #604: the tap card's "Remove stop" on a place that is already a stop. The next
     *  occurrence goes (the same place added twice keeps its later visit); the editor reorders. */
    fun removeNavTapStop() {
        val c = _state.value.navTapCandidate ?: return
        clearNavTapStop()
        val stops = navStopsForEditor()
        val i = stops.indexOfFirst { it.location.distanceTo(c.location) < NAV_STOP_MATCH_M }
        if (i >= 0) applyStops(stops.filterIndexed { j, _ -> j != i })
    }
    fun navRemainingStopLabels(): List<String> = nav.navRemainingStopLabels()
    fun navRemainingStops(): List<app.vela.core.nav.NavSession.NavStop> = nav.navRemainingStops()


    /** Apply the editor's final ordering in ONE shot — a single reroute per visit, not one per
     *  micro-edit like the old inline arrows. Mid-drive (issue #402) the session replans through
     *  the new list from where you are; the chooser's list becomes the remaining stops, so
     *  ending nav back into the panel shows the trip as it stands. */
    fun applyStops(stops: List<Place>) {
        if (_state.value.navigating) {
            val loc = _state.value.myLocation
            val remaining = navSession.remainingStops()
            val next = stops.map { app.vela.core.nav.NavSession.NavStop(it.location, it.name) }
            _state.update { it.copy(directionsWaypoints = stops, editingStops = false) }
            if (loc != null && next != remaining) navSession.setStops(next, loc, "stops edited mid-nav → ${next.size} ahead")
            return
        }
        val changed = stops != _state.value.directionsWaypoints
        _state.update { it.copy(directionsWaypoints = stops, editingStops = false) }
        if (changed) route(_state.value.travelMode)
    }

    /** The planning trip as the full-trip editor's rows (issue #516): start, stops, destination in
     *  travel order, with null meaning "your location". A round trip's end ([applyTrip]) reads as
     *  "your location" again, so the editor and a pinned shortcut keep it a round trip. */
    fun tripPointsForEditor(): List<app.vela.ui.place.TripPoint> {
        val s = _state.value
        val place = s.selected
        fun point(p: Place?) = app.vela.ui.place.TripPoint(p?.takeUnless { it.id == ROUND_TRIP_END_ID })
        val start = if (s.directionsReversed) place else s.directionsOrigin
        val end = if (s.directionsReversed) s.directionsOrigin else place
        return listOf(point(start)) +
            s.directionsWaypoints.map { app.vela.ui.place.TripPoint(it) } +
            point(end)
    }

    /** Apply a full-trip edit (issue #516): the first point becomes the start and the last the
     *  destination, whatever they were before; "your location" in the middle becomes a stop at the
     *  current fix. Maps back onto the chooser's model (selected / directionsOrigin / reversed, with
     *  stops always in travel order) and reroutes once. A trip from "your location" back to it
     *  with a place between is a round trip (issue #929): its end is the current fix, held as a
     *  fixed point, while the start follows you as any trip from your location does. */
    fun applyTrip(points: List<app.vela.ui.place.TripPoint>) {
        if (points.size < 2) return
        val s = _state.value
        val me = s.myLocation
        val start = points.first().place
        val roundTrip = start == null && points.subList(1, points.size - 1).any { it.place != null }
        val end = points.last().place
            ?: if (roundTrip) me?.let { Place(id = ROUND_TRIP_END_ID, name = appContext.getString(R.string.trip_start_point), location = it) } else null
        if (start == null && end == null) return // both ends "you" and nothing between, or no fix yet
        val mids = points.subList(1, points.size - 1).mapNotNull { p ->
            p.place ?: me?.let { Place(id = "me", name = appContext.getString(R.string.mapscreen_your_location), location = it) }
        }.take(app.vela.core.nav.SavedRoutes.MAX_STOPS)
        _state.update {
            if (end == null) {
                it.copy(selected = start, directionsOrigin = null, directionsReversed = true, directionsWaypoints = mids, editingStops = false)
            } else {
                it.copy(selected = end, directionsOrigin = start, directionsReversed = false, directionsWaypoints = mids, editingStops = false)
            }
        }
        route(_state.value.travelMode)
    }

    /** Pin the trip the route picker shows to the home screen (issue #675). */
    private fun pinTripShortcut(label: String, iconKey: String, themed: Boolean) {
        val s = _state.value
        val points = tripPointsForEditor().map { it.place }
        val ok = app.vela.ui.TripShortcut.pin(appContext, points, s.travelMode, appContext.getString(R.string.mapscreen_your_location), label, iconKey, themed)
        if (!ok) flashStatus(appContext.getString(R.string.trip_shortcut_unsupported))
    }

    /** A GPX file opened in Vela (TrackRide): its track becomes a bicycle trip from its start to its
     *  end, answered by the track itself, and the chooser opens on it. */
    fun openGpxFile(uri: android.net.Uri) {
        viewModelScope.launch {
            val text = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                runCatching {
                    appContext.contentResolver.openInputStream(uri)?.use { input ->
                        // A long ride's track is a few MB; a bigger file is not a track to ride.
                        val out = java.io.ByteArrayOutputStream(); val buf = ByteArray(64 * 1024)
                        while (out.size() <= GPX_MAX_BYTES) { val n = input.read(buf); if (n < 0) break; out.write(buf, 0, n) }
                        if (out.size() > GPX_MAX_BYTES) null else out.toString("UTF-8")
                    }
                }.getOrNull()
            }
            if (text == null || !app.vela.core.data.GpxTrack.looksLikeGpx(text)) { flashStatus(appContext.getString(R.string.mapvm_gpx_unreadable)); return@launch }
            // Parsed off the main thread: a long track is megabytes of XML.
            val (name, line) = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) { app.vela.core.data.GpxTrack.parse(text) }
            val label = name ?: appContext.getString(R.string.mapvm_gpx_track)
            val t = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) { app.vela.core.data.TrackRide.start(label, line) }
            if (t == null) { flashStatus(appContext.getString(R.string.mapvm_gpx_unreadable)); return@launch }
            flashStatus(appContext.getString(R.string.mapvm_gpx_matching, label), 6000L)
            // The trip runs from the track's start to its end, and Start begins it on the track
            // from wherever the rider is (startNav skips its plan-from-here step for a track).
            val start = t.line.first(); val end = t.line.last()
            openTripShortcut(listOf(
                Place(id = "pin:${start.lat},${start.lng}", name = appContext.getString(R.string.mapvm_gpx_start, label), location = start),
                Place(id = "pin:${end.lat},${end.lng}", name = appContext.getString(R.string.mapvm_gpx_end, label), location = end),
            ), TravelMode.BICYCLE)
        }
    }

    /** A home-screen trip shortcut was tapped: open the route picker on that trip. */
    fun openTripShortcut(points: List<Place?>, mode: TravelMode?) {
        // A round trip has "your location" at both ends: it opens on its first stop.
        val anchor = points.last() ?: points.first() ?: points.firstNotNullOfOrNull { it } ?: return
        launchLink = true
        linkMode = mode
        selectPlace(anchor)
        routeToSelected()
        // "Your location" to one place is what routeToSelected already set up; anything else (a
        // fixed start, stops, or a trip that ends where you are) goes through the trip editor's path.
        if (points.size > 2 || points.first() != null || points.last() == null) {
            applyTrip(points.map { app.vela.ui.place.TripPoint(it) })
        }
    }

    fun cancelPickStop() {
        if (!_state.value.pickingStop) return
        linkFindSlot = -1
        val editor = stopPickFromEditor
        stopPickFromEditor = false
        _state.update { it.copy(pickingStop = false, editingStops = editor || it.editingStops) }
    }

    fun addStopDuringNav(p: Place) = nav.addStopDuringNav(p)

    /** Offer the tapped place as a stop and start pricing the detour. The card shows at once;
     *  the minutes land when the check comes back, so a slow answer never delays the offer. */
    private fun offerNavTapStop(p: Place) {
        _state.update { it.copy(navTapCandidate = p, navTapDetourMin = null, navTapOfferTick = it.navTapOfferTick + 1) }
        priceNavTapDetour(p)
    }

    /** One route through the candidate, compared with the drive's own live remaining time. The
     *  fetch is bounded and nothing about the drive is touched by it: the session keeps routing on
     *  what it already has, and a failed or slow check simply leaves the card without a figure. */
    private fun priceNavTapDetour(p: Place) {
        navTapDetourJob?.cancel()
        val s = _state.value
        val loc = s.myLocation ?: return
        // The same fallback the session uses: a trip started from a deep link or a restored drive
        // can be routing without the view model's own destination field set.
        val dest = destination ?: s.activeRoute?.polyline?.lastOrNull() ?: return
        val baseline = s.nav.remainingDuration
        if (baseline <= 0.0) return
        navTapDetourJob = viewModelScope.launch {
            // The candidate goes last, where addStopDuringNav puts it: the figure has to price the
            // drive the button would actually build.
            val stops = nav.navRemainingStops().map { it.location } + p.location
            val route = withTimeoutOrNull(NAV_DETOUR_TIMEOUT_MS) {
                runCatching {
                    dataSource.directions(
                        loc, dest, s.travelMode, stops,
                        s.avoidTolls, s.avoidHighways, s.avoidFerries,
                    )
                }.getOrNull()?.firstOrNull()
            }
            val via = route?.let { it.durationInTrafficSeconds ?: it.durationSeconds }
            val minutes = via?.let { app.vela.core.nav.DetourEstimate.minutesAdded(baseline, it) }
            // Visible on a device when the card shows no figure: whether the check answered at all,
            // and whether the rule dropped the answer. No place name, no coordinates.
            android.util.Log.d(
                "VelaStopOffer",
                "detour check: baseline=${baseline.toInt()}s via=${via?.toInt() ?: -1}s -> ${minutes?.let { "+$it min" } ?: "nothing"}",
            )
            // A newer tap (or a dismissal) owns the card by now; this answer is stale.
            if (_state.value.navTapCandidate?.id != p.id) return@launch
            _state.update { it.copy(navTapDetourMin = minutes) }
        }
    }

    /** The tapped place joins the drive as a stop (the confirm on the in-drive card). */
    fun confirmNavTapStop() {
        val p = _state.value.navTapCandidate ?: return
        clearNavTapStop()
        addStopDuringNav(p)
    }

    fun dismissNavTapStop() {
        if (_state.value.navTapCandidate != null) clearNavTapStop()
    }

    private fun clearNavTapStop() {
        navTapDetourJob?.cancel()
        navTapDetourJob = null
        _state.update { it.copy(navTapCandidate = null, navTapDetourMin = null) }
    }

    /** Append an intermediate stop and re-route through it. */
    fun addStop(p: Place) {
        val editor = stopPickFromEditor && _state.value.let { it.pickingStop || it.pickOnMap == MapPick.STOP }
        stopPickFromEditor = false
        // A stop a link named, found by hand: it goes back where the link had it.
        val slot = linkFindSlot.also { linkFindSlot = -1 }
        val had = _state.value.directionsWaypoints
        val at = if (slot >= 0 && linkStopSlots.size == had.size) LinkTrip.insertAt(linkStopSlots, slot) else had.size
        if (_state.value.directionsWaypoints.size >= app.vela.core.nav.SavedRoutes.MAX_STOPS) {
            _state.update { it.copy(pickingStop = false, pickOnMap = null, directionsOpen = true, results = emptyList(), query = "", editingStops = editor) }
            flashStatus(appContext.getString(R.string.stops_max, app.vela.core.nav.SavedRoutes.MAX_STOPS))
            return
        }
        _state.update {
            it.copy(
                directionsWaypoints = it.directionsWaypoints.toMutableList().apply { add(at.coerceAtMost(size), p) }, pickingStop = false, pickOnMap = null,
                // A stop pick always belongs to an open trip: return to the directions panel and
                // drop the pick UI (query/results) so the route is what's on screen. Setting
                // directionsOpen BEFORE route() also keeps its stillWanted() guard satisfied.
                directionsOpen = true, results = emptyList(), query = "", resultsCollapsed = false,
                editingStops = editor,
            )
        }
        // The card's note drops this stop; it stays for any other the link named and nothing found.
        if (slot >= 0) LinkTrip.view.value?.let { v ->
            val now = v.copy(stops = v.stops.mapIndexed { j, r -> if (j == slot) r.copy(lookup = LinkTrip.Lookup.FOUND) else r })
            val dest = linkTripFor?.first
            if (now.notFound.isEmpty() || dest == null) clearLinkTrip()
            else {
                LinkTrip.view.value = now
                linkStopSlots = linkStopSlots.toMutableList().apply { add(at.coerceAtMost(size), slot) }
                linkTripFor = dest to _state.value.directionsWaypoints.map { it.location }
                LinkTrip.asking.value = now.nextMissing(after = slot) // on to the next missing place
            }
        }
        route(_state.value.travelMode)
    }

    /** Pick one of the alternate routes (drawn grayed on the map / listed in the
     *  directions panel) as the active one. A provisional Google alternate (polyline + ETA only) is
     *  NAMED here — the moment you pick it — so its turn-by-turn is ready by the time you hit Start. */
    fun selectRoute(index: Int) {
        val picked = _state.value.routes.getOrNull(index) ?: return
        _state.update { it.copy(activeRoute = picked) }
        if (!picked.provisional) return
        namingJob?.cancel()
        namingJob = viewModelScope.launch {
            val result = nameIfNeeded(picked)
            ensureActive()
            val before = _state.value
            val at = cameraRoutePlan.indexOfRoute(picked, before.routes)
            if (at < 0) return@launch
            val current = before.routes[at]
            val named = result.copy(savedName = current.savedName, tolls = current.tolls)
            val restart = recountCameras?.takeIf { cameraRoutePlan.invalidateForResnap(current, named) }
            val routes = before.routes.toMutableList().apply { this[at] = named }
            _state.update { st ->
                st.copy(
                    routes = routes,
                    activeRoute = if (st.activeRoute === current) named else st.activeRoute,
                    flockOnRoute = if (restart == null) st.flockOnRoute else emptyList(),
                )
            }
            restart?.invoke()
        }
    }

    private var namingJob: kotlinx.coroutines.Job? = null

    /** Turn a provisional route's placeholder steps into real named turn-by-turn (map-matched / snapped
     *  on-device). Its own polyline endpoints are the origin + destination. Best-effort. */
    private suspend fun nameIfNeeded(route: app.vela.core.model.Route): app.vela.core.model.Route {
        if (!route.provisional) return route
        val o = route.polyline.firstOrNull() ?: return route.copy(provisional = false)
        val d = route.polyline.lastOrNull() ?: return route.copy(provisional = false)
        return runCatching { dataSource.nameRoute(route, o, d, _state.value.travelMode, _state.value.avoidTolls, _state.value.avoidHighways, _state.value.avoidFerries) }
            .getOrNull() ?: route.copy(provisional = false)
    }

    fun setTravelMode(mode: TravelMode) {
        if (_state.value.travelMode == mode) return
        // Sticky: the pick becomes the default for the NEXT directions session too (a cyclist
        // shouldn't re-tap Bike every trip; Google remembers the same way). No Settings row -
        // the habit IS the setting (user 2026-07-11).
        appContext.getSharedPreferences("vela_settings", android.content.Context.MODE_PRIVATE)
            .edit().putString("travel_mode", mode.name).apply()
        _state.update { it.copy(travelMode = mode) }
        route(mode)
    }

    /** Mirror the chooser's avoid toggles into [app.vela.core.data.RoutingPrefs] so the nav
     *  session's own fetches (reroutes, rechecks) honor them too. */
    private fun syncRoutingAvoid() {
        val st = _state.value
        // The chip shows the saved toggle or this trip's; only the saved one is the pref. The
        // trip's reaches the drive at its start (NavController.startNav).
        app.vela.core.data.RoutingPrefs.avoidTolls = st.avoidTolls && !st.avoidTollsTrip
        app.vela.core.data.RoutingPrefs.avoidHighways = st.avoidHighways
        app.vela.core.data.RoutingPrefs.avoidFerries = st.avoidFerries
    }

    /** "Avoid tolls this trip" ([app.vela.ui.place.tollCheckedStart], issue #909): the trip is
     *  planned again without tolls and the drive's reroutes keep avoiding them, but the saved
     *  Avoid tolls toggle is not written. The next trip opens on the saved toggle. */
    fun avoidTollsThisTrip() {
        if (_state.value.avoidTolls) return
        _state.update { it.copy(avoidTolls = true, avoidTollsTrip = true) }
        syncRoutingAvoid()
        route(_state.value.travelMode)
    }

    fun setAvoidTolls(on: Boolean) {
        // The chip turned off while this trip avoids tolls ends the trip's choice; on, it saves.
        if (_state.value.avoidTolls == on && !_state.value.avoidTollsTrip) return
        appContext.getSharedPreferences("vela_settings", android.content.Context.MODE_PRIVATE)
            .edit().putBoolean("avoid_tolls", on).apply()
        _state.update { it.copy(avoidTolls = on, avoidTollsTrip = false) }
        syncRoutingAvoid()
        route(_state.value.travelMode) // re-route with the new preference
    }

    fun setAvoidHighways(on: Boolean) {
        if (_state.value.avoidHighways == on) return
        appContext.getSharedPreferences("vela_settings", android.content.Context.MODE_PRIVATE)
            .edit().putBoolean("avoid_highways", on).apply()
        _state.update { it.copy(avoidHighways = on) }
        syncRoutingAvoid()
        route(_state.value.travelMode)
    }

    fun setAvoidFerries(on: Boolean) {
        if (_state.value.avoidFerries == on) return
        appContext.getSharedPreferences("vela_settings", android.content.Context.MODE_PRIVATE)
            .edit().putBoolean("avoid_ferries", on).apply()
        _state.update { it.copy(avoidFerries = on) }
        syncRoutingAvoid()
        route(_state.value.travelMode)
    }

    init {
        app.vela.ui.nav.DriveActions.setAvoid = ::setDriveAvoid
        app.vela.ui.nav.DriveActions.rememberNow = ::rememberDriveOptions
        app.vela.ui.nav.DriveActions.satelliteToggled = ::onSatelliteToggled
        app.vela.ui.nav.DriveActions.setVolume = { setVoiceVolume(it, interrupt = false) }
        // The step list's Drive options start each drive closed.
        viewModelScope.launch {
            _state.map { it.navigating }.distinctUntilChanged().collect { app.vela.ui.nav.DriveOptionsOpen.expanded.value = false }
        }
    }

    /** The step list's Drive options changed an avoid chip mid-drive (issue #1121). With [remember]
     *  it is saved as the route picker's chip saves it; without, it holds for this drive only
     *  (`RoutingPrefs` trip fields, cleared when the drive ends). Then one replan from here. */
    fun setDriveAvoid(kind: app.vela.ui.nav.DriveAvoid, on: Boolean, remember: Boolean) {
        val p = app.vela.core.data.RoutingPrefs
        if (remember) saveAvoid(kind, on) else when (kind) {
            app.vela.ui.nav.DriveAvoid.TOLLS -> p.tripTolls = on
            app.vela.ui.nav.DriveAvoid.HIGHWAYS -> p.tripHighways = on
            app.vela.ui.nav.DriveAvoid.FERRIES -> p.tripFerries = on
            app.vela.ui.nav.DriveAvoid.CAMERAS -> p.tripCameras = on
            app.vela.ui.nav.DriveAvoid.POLICE -> p.tripEvadePolice = on
        }
        if (kind == app.vela.ui.nav.DriveAvoid.POLICE) {
            nav.resetPoliceEvade()
        }
        if (!_state.value.navigating) return
        val loc = _state.value.myLocation ?: return
        val cameras = p.tripCameras ?: app.vela.ui.FlockRouteAlert.on.value
        val police = p.tripEvadePolice ?: app.vela.ui.WazeAlertsPrefs.evadePoliceEffective()
        val alertsSnapshot = _state.value.wazePolice
        val rank: ((List<Route>) -> List<Route>)? = if (_state.value.travelMode == TravelMode.DRIVE && (cameras || police)) {
            { routes ->
                var out = if (cameras) app.vela.ui.nav.DriveCameraRank.rank(routes) else routes
                if (police) out = app.vela.ui.nav.DrivePoliceRank.rank(out, alertsSnapshot)
                out
            }
        } else null
        navSession.replanForOptions(loc, "drive options: ${kind.name.lowercase()} ${if (on) "on" else "off"}${if (remember) ", saved" else ""}", rank, keepVias = cameras || police)
    }

    /** "Remember for next time" turned on mid-drive: the drive's avoid choices become the saved
     *  ones. The route already avoids them, so nothing is asked again. */
    fun rememberDriveOptions() {
        val p = app.vela.core.data.RoutingPrefs
        val now = listOf(
            app.vela.ui.nav.DriveAvoid.TOLLS to p.avoidTollsNow,
            app.vela.ui.nav.DriveAvoid.HIGHWAYS to p.avoidHighwaysNow,
            app.vela.ui.nav.DriveAvoid.FERRIES to p.avoidFerriesNow,
            app.vela.ui.nav.DriveAvoid.CAMERAS to (p.tripCameras ?: app.vela.ui.FlockRouteAlert.on.value),
            app.vela.ui.nav.DriveAvoid.POLICE to (p.tripEvadePolice ?: app.vela.ui.WazeAlertsPrefs.evadePoliceEffective()),
        )
        now.forEach { (kind, on) -> saveAvoid(kind, on) }
    }

    /** Saves one avoid as the route picker's chips do and ends this drive's own choice for it. */
    private fun saveAvoid(kind: app.vela.ui.nav.DriveAvoid, on: Boolean) {
        val p = app.vela.core.data.RoutingPrefs
        val prefs = appContext.getSharedPreferences("vela_settings", android.content.Context.MODE_PRIVATE)
        when (kind) {
            app.vela.ui.nav.DriveAvoid.TOLLS -> {
                prefs.edit().putBoolean("avoid_tolls", on).apply()
                _state.update { it.copy(avoidTolls = on, avoidTollsTrip = false) }
                p.tripAvoidTolls = false
                p.tripTolls = null
            }
            app.vela.ui.nav.DriveAvoid.HIGHWAYS -> {
                prefs.edit().putBoolean("avoid_highways", on).apply()
                _state.update { it.copy(avoidHighways = on) }
                p.tripHighways = null
            }
            app.vela.ui.nav.DriveAvoid.FERRIES -> {
                prefs.edit().putBoolean("avoid_ferries", on).apply()
                _state.update { it.copy(avoidFerries = on) }
                p.tripFerries = null
            }
            app.vela.ui.nav.DriveAvoid.CAMERAS -> {
                app.vela.ui.FlockRouteAlert.set(appContext, on)
                p.tripCameras = null
            }
            app.vela.ui.nav.DriveAvoid.POLICE -> {
                app.vela.ui.WazeAlertsPrefs.setEvadePolice(appContext, on)
                p.tripEvadePolice = null
            }
        }
        syncRoutingAvoid()
    }

    /** The persisted avoid toggles (sticky like the travel mode - the habit is the setting):
     *  tolls, highways, ferries. */
    private fun stickyAvoid(): Triple<Boolean, Boolean, Boolean> = runCatching {
        val p = appContext.getSharedPreferences("vela_settings", android.content.Context.MODE_PRIVATE)
        Triple(p.getBoolean("avoid_tolls", false), p.getBoolean("avoid_highways", false), p.getBoolean("avoid_ferries", false))
    }.getOrDefault(Triple(false, false, false))

    /** The remembered last-used travel mode (see [setTravelMode]); DRIVE until first changed. */
    private fun stickyTravelMode(): TravelMode = runCatching {
        TravelMode.valueOf(
            appContext.getSharedPreferences("vela_settings", android.content.Context.MODE_PRIVATE)
                .getString("travel_mode", null) ?: return TravelMode.DRIVE,
        )
    }.getOrDefault(TravelMode.DRIVE)

    /** Set the depart/arrive time for directions (mode 0=now, 1=depart at, 2=arrive by, 3=last available;
     *  [epochSec] null for now) and re-route so transit shows departures at that time. */
    fun setDirectionsTime(mode: Int, epochSec: Long?) {
        val s = _state.value
        if (s.directionsTimeMode == mode && s.directionsTimeEpochSec == epochSec) return
        _state.update { it.copy(directionsTimeMode = mode, directionsTimeEpochSec = if (mode == 0) null else epochSec) }
        // Only TRANSIT re-routes on a time change: the schedule board is genuinely
        // time-dependent. The keyless drive/walk/bike request has no departure field at all,
        // so refetching those returned identical routes and just flickered the list while the
        // chooser's own arrival-window arithmetic was the only thing that changed (the "kinda
        // janky" report, user 2026-07-11). Bike share is for leaving now: on the Bike tab its trips
        // alone are asked for again, or give way to a line saying so.
        if (_state.value.travelMode == TravelMode.TRANSIT) route(TravelMode.TRANSIT)
        else if (_state.value.travelMode == TravelMode.BICYCLE) researchBikeShare()
    }

    private fun route(mode: TravelMode) {
        val s = _state.value
        val place = s.selected?.location ?: return
        // The "from" endpoint: a custom origin if set, else your live location.
        val fromPoint = s.directionsOrigin?.location ?: s.myLocation
        // reversed → from the place back to the from-point; else → from-point to the place.
        val origin = (if (s.directionsReversed) place else fromPoint) ?: return
        val dest = (if (s.directionsReversed) fromPoint else place) ?: return
        destination = dest
        // A route from the live location keeps how good that fix was: a drive started on a route
        // planned from a poor fix waits for a good one before it speaks (PoorStart).
        routeOriginAccM = when {
            s.directionsReversed || s.directionsOrigin != null -> null
            app.vela.ui.SimLocation.point.value != null -> null
            s.myLocationStale -> Double.POSITIVE_INFINITY
            else -> originFixAccuracyM(s)
        }
        // A Google place is asked for as the place, so the route ends at its entrance point
        // (DestinationPlaces); reroutes and rechecks to the same point ask the same way.
        (if (s.directionsReversed) s.directionsOrigin else s.selected)?.let { p ->
            app.vela.core.data.DestinationPlaces.rememberPlace(dest, p.name, p.address, p.featureId)
        }
        // Stops are ALWAYS stored in travel order (swapDirections physically reverses the list), so no
        // per-call reversal here — display, reorder arrows and routing all agree on one order.
        val stops = s.directionsWaypoints.map { it.location }
        // The not-found note of a link's trip stays only while the trip is still the one it opened.
        linkTripFor?.let { (d, st) -> if (d != dest || st != stops) clearLinkTrip() }
        // A start chosen by hand answers a start the link named and nothing found.
        if (s.directionsOrigin != null) LinkTrip.view.value?.takeIf { it.missingStart != null }?.let { v ->
            val now = v.copy(origin = v.origin?.copy(lookup = LinkTrip.Lookup.FOUND))
            if (now.notFound.isEmpty()) clearLinkTrip() else LinkTrip.view.value = now
        }
        // A link's dragged points apply while the trip is still the link's: the same end, the
        // same start when it gave one, and its stops in its order. Any edit lets go of them.
        val plan = linkPlan?.takeIf { lp ->
            lp.dest == dest && (lp.origin == null || lp.origin == origin) && lp.points.filter { it in stops } == stops
        }?.points
        if (plan == null) linkPlan = null
        val etaKey = modeEtaKeyOf(origin, dest, stops, s.avoidTolls, s.avoidHighways, s.avoidFerries, s.directionsTimeMode, s.directionsTimeEpochSec)
        beginModeEtas(etaKey)
        routeJob?.cancel()
        cancelRouteAlternatives()
        cameraRoutePlan.resetDetourBudget()
        searchBikeShare(origin, dest, mode, s.directionsTimeMode, hasStops = stops.isNotEmpty())
        if (mode == TravelMode.TRANSIT) { routeTransit(origin, dest, s.directionsTimeMode, s.directionsTimeEpochSec, etaKey); return }
        // Guard: this reply is only applied if directions is still open for the SAME mode (the user hasn't
        // backed out or switched away while it was fetching). Mirrors routeTransit's stale-load guard.
        fun stillWanted() = _state.value.directionsOpen && _state.value.travelMode == mode
        routeJob = viewModelScope.launch {
            try {
                val routes = if (plan == null) dataSource.directions(origin, dest, mode, stops, s.avoidTolls, s.avoidHighways, s.avoidFerries)
                    else dataSource.directions(origin, dest, mode, plan, s.avoidTolls, s.avoidHighways, s.avoidFerries).map { it.copy(detourPlan = plan) }
                ensureActive()
                if (!stillWanted()) return@launch // backed out / switched mode mid-fetch — don't resurrect it
                _state.update {
                    it.copy(
                        routes = routes,
                        activeRoute = routes.firstOrNull(),
                        flockOnRoute = emptyList(), // recomputed below when the alert's on
                        wazeOnRoute = emptyList(),
                        transit = emptyList(), transitLoading = false,
                        status = if (routes.isEmpty()) appContext.getString(R.string.mapvm_no_mode_route_found, mode.name.lowercase()) else null,
                    )
                }
                // A fetch that found nothing must not leave the Start-pill auto-start armed for
                // the next, unrelated Directions request.
                if (routes.isEmpty()) autoStartOnRoute = false
                shownDuration(routes)?.let { publishModeEta(etaKey, mode, formatDuration(it)) }
                prefetchModeEtas(etaKey, origin, dest, stops, s.avoidTolls, s.avoidHighways, s.avoidFerries, s.directionsTimeMode, s.directionsTimeEpochSec, except = mode)
                val flockEpoch = cameraRoutePlan.epoch
                policeRouteCtx = if (routes.isNotEmpty()) PoliceRouteCtx(flockEpoch, origin, dest, mode, stops, s.avoidTolls, s.avoidHighways, s.avoidFerries) else null
                if (routes.isNotEmpty()) {
                    refreshFlockOnRoute(routes, flockEpoch, origin, dest, mode, stops, s.avoidTolls, s.avoidHighways, s.avoidFerries)
                    refreshPoliceOnRoute(routes, allowEvade = true)
                }
                // Warm the region's road-features file while the chooser is up: its first parse
                // (176k features, 1.5 s on a 4a) used to land in the drive's first seconds beside
                // the tile workers and the voice (Perfetto 2026-09-28).
                if (routes.isNotEmpty()) roadFeaturesJob = viewModelScope.launch(Dispatchers.Default) { runCatching { roadFeaturesCoverRoute(routes.first().polyline) } }
                // The default active route can be a PROVISIONAL Google alternate (it sorts to the
                // top when it has the fastest live ETA). A provisional route carries Google's
                // ABBREVIATED steps + an ETA over un-snapped geometry — so the pre-nav preview showed
                // wrong turns/ETA that only "corrected" when Start named it. Name it NOW (OSRM snap +
                // re-applied traffic), exactly as picking an alternate does, so preview == nav.
                if (routes.firstOrNull()?.provisional == true) selectRoute(0)
                if (routes.isNotEmpty() && stops.isEmpty() && plan == null) offerSavedRoutes(origin, dest, mode, s.avoidTolls, s.avoidHighways, s.avoidFerries, ::stillWanted)
                if (routes.isNotEmpty() && plan == null && mode == TravelMode.DRIVE && !s.avoidTolls && app.vela.ui.TollOption.on.value) {
                    offerNoTollRoute(origin, dest, mode, stops, s.avoidHighways, s.avoidFerries, ::stillWanted)
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e // superseded by a newer route()/cleared — don't touch state on a dead job
            } catch (e: CalibrationNeededException) {
                if (stillWanted()) _state.update { it.copy(status = appContext.getString(R.string.mapvm_directions_need_recalibration, e.message), statusVoiceAction = false, statusOpensTtsSettings = false, statusVoiceDownloadId = null) }
            } catch (e: Exception) {
                if (stillWanted()) _state.update { it.copy(status = appContext.getString(R.string.mapvm_routing_failed_reason, e.message), statusVoiceAction = false, statusOpensTtsSettings = false, statusVoiceDownloadId = null) }
            }
        }
    }

    /**
     * Bike-share trips beside the bike routes (SPEC 8, Bike share in directions): asked for on the
     * Bike tab while its "Bike share" chip is on and the trip leaves now, since the planner places
     * bikes and docks as of the request. Any other tab, or no chip, empties what was shown. The
     * stations' counts follow the trips, except with "Use less data". A trip with stops asks for
     * nothing: the planner takes no stop that is not a transit stop, so its trips would skip
     * them, and the sheet says bike share does not take stops yet. A trip that does not leave now
     * says so too.
     */
    private fun searchBikeShare(origin: LatLng, dest: LatLng, mode: TravelMode, timeMode: Int, hasStops: Boolean) {
        bikeShareEnds = Triple(origin, dest, hasStops)
        bikeShareJob?.cancel()
        BikeShareTripsShown.clear()
        if (mode != TravelMode.BICYCLE || !app.vela.ui.BikeShareTrips.on.value || offlineNow()) return
        if (hasStops || timeMode != 0) {
            BikeShareTripsShown.notice.value = if (hasStops) R.string.place_bike_share_no_stops else R.string.place_bike_share_now_only
            return
        }
        BikeShareTripsShown.loading.value = true
        bikeShareJob = viewModelScope.launch {
            val trips = bikeShareTrips.search(origin, dest)
            // The search swallows its own cancel: a newer search or a chip turned off must not
            // be overwritten by this one's late reply.
            ensureActive()
            if (!_state.value.directionsOpen || _state.value.travelMode != TravelMode.BICYCLE) return@launch
            BikeShareTripsShown.trips.value = trips
            BikeShareTripsShown.loading.value = false
            if (trips.isNotEmpty() && !app.vela.core.data.LowDataMode.enabled) {
                val counts = bikeShareTrips.counts(trips)
                ensureActive()
                counts?.let { BikeShareCounts.replace(it) }
            }
        }
    }

    /** The bike-share trips asked for again for the last trip's ends, without asking for the
     *  bike routes again: the chip flipped or the departure time changed on the Bike tab. */
    private fun researchBikeShare() {
        val s = _state.value
        if (!s.directionsOpen || s.travelMode != TravelMode.BICYCLE) return
        val (origin, dest, hasStops) = bikeShareEnds ?: return
        searchBikeShare(origin, dest, TravelMode.BICYCLE, s.directionsTimeMode, hasStops)
    }

    private var flockRouteJob: kotlinx.coroutines.Job? = null
    private var recountCameras: (() -> Unit)? = null
    private var roadFeaturesJob: kotlinx.coroutines.Job? = null

    // ---- Saved routes (issue #622) ----------------------------------------------------------
    // A saved route is the user's own way to a place. When the chooser asks for the same trip
    // (same mode, start near its start, end near its end) it joins the list with a live time: the
    // router is asked for the trip through a few via points where the saved line leaves the
    // router's own answer (SavedRoutes.viasAgainst), and the vias ride as the route's detourPlan
    // so a drive's traffic re-checks keep to it (leaving it lets go of it, NavSession.reroute).
    // The saved route moves to the front, and camera counts follow the new order.

    private var savedRoutesJob: kotlinx.coroutines.Job? = null

    private fun offerSavedRoutes(
        origin: LatLng, dest: LatLng, mode: TravelMode,
        avoidTolls: Boolean, avoidHighways: Boolean, avoidFerries: Boolean,
        stillWanted: () -> Boolean,
    ) {
        savedRoutesJob?.cancel()
        val matching = _state.value.savedRoutes.filter { app.vela.core.nav.SavedRoutes.matches(it, origin, dest, mode) }
        if (matching.isEmpty()) return
        savedRoutesJob = viewModelScope.launch {
            var liftedSaved = false
            // Oldest first: each one is lifted to the top, so the most recently saved ends up
            // leading the list and selected.
            for (saved in matching.asReversed()) {
                val line = app.vela.core.data.google.PolylineCodec.decode(saved.polyline)
                val current = _state.value.routes
                if (current.isEmpty() || !stillWanted()) return@launch
                // Already one of the routes on offer: name that row, nothing to fetch.
                val same = withContext(Dispatchers.Default) {
                    current.indexOfFirst { app.vela.core.nav.SavedRoutes.sameWay(line, it.polyline) && app.vela.core.nav.SavedRoutes.sameWay(it.polyline, line) }
                }
                if (!stillWanted()) return@launch
                if (same >= 0) {
                    val latest = _state.value.routes
                    val index = cameraRoutePlan.indexOfRoute(current[same], latest)
                    if (index < 0) continue
                    val named = latest[index].copy(savedName = saved.name)
                    invalidateCameraPlan()
                    _state.update { it.copy(routes = listOf(named) + latest.filterIndexed { i, _ -> i != index }, activeRoute = named, flockOnRoute = emptyList()) }
                    liftedSaved = true
                    continue
                }
                val vias = withContext(Dispatchers.Default) { app.vela.core.nav.SavedRoutes.viasAgainst(line, current.first().polyline) }
                if (vias.isEmpty()) continue
                val r = runCatching { dataSource.directions(origin, dest, mode, vias, avoidTolls, avoidHighways, avoidFerries) }
                    .getOrDefault(emptyList()).firstOrNull() ?: continue
                // Still the same route set (a mode switch or an edit replaces it)?
                ensureActive()
                if (!stillWanted()) return@launch
                if (_state.value.routes.firstOrNull()?.polyline !== current.first().polyline) break
                // A saved route LEADS the list, selected (user 2026-09-30): it is the way you chose.
                val mine = r.copy(detourPlan = vias, savedName = saved.name)
                invalidateCameraPlan()
                _state.update { it.copy(routes = listOf(mine) + it.routes, activeRoute = mine, flockOnRoute = emptyList()) }
                liftedSaved = true
                android.util.Log.i("VelaSavedRoute", "offered a saved route through ${vias.size} via(s)")
            }
            // The list changed order: the camera and Waze counts are index-aligned, so count again.
            if (liftedSaved && stillWanted()) {
                val now = _state.value.routes
                policeRouteCtx = policeRouteCtx?.copy(epoch = cameraRoutePlan.epoch)
                policeEvadeDoneEpoch = -1
                refreshFlockOnRoute(now, cameraRoutePlan.epoch, origin, dest, mode, emptyList(), avoidTolls, avoidHighways, avoidFerries)
                refreshPoliceOnRoute(now, allowEvade = true)
            }
        }
    }

    private var noTollJob: kotlinx.coroutines.Job? = null

    /** Ask Google for the same trip with tolls avoided and set the answer beside the routes on
     *  offer: the fastest says it may have tolls, the avoiding route says it has none, and each
     *  row already shows its time and distance ([app.vela.core.nav.TollCompare]). The avoiding
     *  route joins the list at the END when it is not one of the routes. A route set that changed
     *  while this ran (a mode switch, an edit, a saved route lifted to the top) is left alone. */
    private fun offerNoTollRoute(
        origin: LatLng, dest: LatLng, mode: TravelMode, stops: List<LatLng>,
        avoidHighways: Boolean, avoidFerries: Boolean, stillWanted: () -> Boolean,
    ) {
        noTollJob?.cancel()
        noTollJob = viewModelScope.launch {
            val avoiding = runCatching { dataSource.directions(origin, dest, mode, stops, true, avoidHighways, avoidFerries) }
                .getOrDefault(emptyList()).firstOrNull() ?: return@launch
            ensureActive()
            val latest = _state.value.routes
            if (latest.isEmpty() || !stillWanted()) return@launch
            val plan = withContext(Dispatchers.Default) {
                app.vela.core.nav.TollCompare.plan(latest, avoiding, app.vela.core.nav.SavedRoutes::sameWay)
            } ?: return@launch
            val out = app.vela.core.nav.TollCompare.apply(latest, plan, avoiding)
            val appended = plan.avoidingIdx == null
            _state.update { st ->
                if (st.routes !== latest || !stillWanted()) st
                else {
                    val active = st.routes.indexOfFirst { it === st.activeRoute }.takeIf { it >= 0 }?.let { out[it] } ?: st.activeRoute
                    st.copy(
                        routes = out, activeRoute = active,
                        flockOnRoute = if (appended) emptyList() else st.flockOnRoute,
                    )
                }
            }
            if (_state.value.routes !== out) return@launch
            // The list grew: the camera and Waze counts are index-aligned, so count again.
            if (appended) {
                invalidateCameraPlan()
                policeRouteCtx = policeRouteCtx?.copy(epoch = cameraRoutePlan.epoch)
                refreshFlockOnRoute(out, cameraRoutePlan.epoch, origin, dest, mode, stops, false, avoidHighways, avoidFerries)
                refreshPoliceOnRoute(out, allowEvade = true)
            }
            android.util.Log.i("VelaToll", "tolls: fastest may have tolls, avoiding route ${if (plan.avoidingIdx == null) "added" else "already on offer"}")
        }
    }

    /** Save the route picked in the chooser under [name]. [keepStops] makes it a RUN: the trip's
     *  stops are saved as stops, in order (at most `SavedRoutes.MAX_STOPS`); otherwise they only
     *  bent the line and the route is a shape. */
    fun saveActiveRoute(name: String, keepStops: Boolean = false) {
        val s = _state.value
        val route = s.activeRoute ?: return
        if (route.polyline.size < 2) return
        val destLabel = if (s.directionsReversed) (s.directionsOrigin?.name ?: appContext.getString(R.string.mapscreen_your_location))
            else (s.selected?.name ?: "")
        val saved = app.vela.core.model.SavedRoute(
            id = java.util.UUID.randomUUID().toString(),
            name = name.trim().ifEmpty { defaultSavedRouteName() },
            originLabel = savedRouteOriginLabel(),
            mode = s.travelMode.name,
            originLat = route.polyline.first().lat, originLng = route.polyline.first().lng,
            destLat = route.polyline.last().lat, destLng = route.polyline.last().lng,
            destLabel = destLabel,
            polyline = app.vela.core.data.google.PolylineCodec.encode(route.polyline),
            createdAt = System.currentTimeMillis(),
            stops = if (!keepStops) emptyList() else s.directionsWaypoints.take(app.vela.core.nav.SavedRoutes.MAX_STOPS)
                .map { app.vela.core.model.SavedStop(it.name, it.location.lat, it.location.lng) },
        )
        val all = savedRouteStore.add(saved)
        _state.update { st ->
            val idx = st.routes.indexOf(route)
            val named = route.copy(savedName = saved.name)
            st.copy(
                savedRoutes = all,
                routes = if (idx >= 0) st.routes.mapIndexed { i, r -> if (i == idx) named else r } else st.routes,
                activeRoute = named,
            )
        }
        flashStatus(appContext.getString(R.string.route_saved_toast))
    }

    /** "Hamburg to Berlin" when the trip starts at a named place, else "Route to Berlin" (issue #815). */
    fun defaultSavedRouteName(): String {
        val s = _state.value
        val dest = if (s.directionsReversed) (s.directionsOrigin?.name ?: appContext.getString(R.string.mapscreen_your_location)) else s.selected?.name
        val from = savedRouteOriginLabel()
        return if (from.isNotBlank()) appContext.getString(R.string.route_save_default_from, from, dest ?: "")
        else appContext.getString(R.string.route_save_default, dest ?: "")
    }

    /** The planned start's name, blank when the trip starts where the phone is. */
    private fun savedRouteOriginLabel(): String {
        val s = _state.value
        return (if (s.directionsReversed) s.selected?.name else s.directionsOrigin?.name).orEmpty()
    }

    /** Open a saved route in the chooser, from the place it was planned from, or from where you
     *  are when it was planned from your location (`SavedRoutes.startOf`): a RUN loads its stops
     *  in order; a shape asks for its trip, where it is then offered beside the router's routes.
     *  Its own travel mode, without touching the sticky one. */
    fun openSavedRoute(r: app.vela.core.model.SavedRoute) {
        val dest = Place(id = "saved-route:${r.id}", name = r.destLabel.ifBlank { r.name }, location = r.dest)
        val start = app.vela.core.nav.SavedRoutes.startOf(r)
        linkMode = runCatching { TravelMode.valueOf(r.mode) }.getOrNull()
        cameraRoutePlan.clearAsk()
        selectPlace(dest)
        routeToSelectedFrom(start)
        if (r.isRun) {
            val stops = r.stops.take(app.vela.core.nav.SavedRoutes.MAX_STOPS).mapIndexed { i, st ->
                Place(id = "saved-route:${r.id}:$i", name = st.name, location = st.location)
            }
            applyTrip(listOf(app.vela.ui.place.TripPoint(start)) + stops.map { app.vela.ui.place.TripPoint(it) } + app.vela.ui.place.TripPoint(dest))
        }
        _state.update { it.copy(openSavedRouteId = r.id) }
    }

    /** Overwrite the saved route the chooser was opened from with what it shows now: the picked
     *  route's line and, for a run (or when [keepStops]), the current stops. Name and pin stay. */
    fun updateOpenSavedRoute(keepStops: Boolean) {
        val s = _state.value
        val id = s.openSavedRouteId ?: return
        val old = s.savedRoutes.firstOrNull { it.id == id } ?: return
        val route = s.activeRoute ?: return
        if (route.polyline.size < 2) return
        val updated = old.copy(
            mode = s.travelMode.name,
            // The start goes with its line: a start changed in the chooser (or set back to your
            // location) is the one the route opens from next time.
            originLabel = savedRouteOriginLabel(),
            originLat = route.polyline.first().lat, originLng = route.polyline.first().lng,
            destLat = route.polyline.last().lat, destLng = route.polyline.last().lng,
            destLabel = (if (s.directionsReversed) s.directionsOrigin?.name else s.selected?.name) ?: old.destLabel,
            polyline = app.vela.core.data.google.PolylineCodec.encode(route.polyline),
            stops = if (!keepStops) emptyList() else s.directionsWaypoints.take(app.vela.core.nav.SavedRoutes.MAX_STOPS)
                .map { app.vela.core.model.SavedStop(it.name, it.location.lat, it.location.lng) },
        )
        _state.update { st ->
            val idx = st.routes.indexOf(route)
            val named = route.copy(savedName = updated.name)
            st.copy(
                savedRoutes = savedRouteStore.add(updated),
                routes = if (idx >= 0) st.routes.mapIndexed { i, r -> if (i == idx) named else r } else st.routes,
                activeRoute = named,
            )
        }
        flashStatus(appContext.getString(R.string.route_updated_toast, updated.name))
    }

    /** Save the finished drive's own way as a saved route (a shape) under [name]. */
    fun saveDrivenRoute(name: String) {
        val s = _state.value
        val trace = s.drivenRouteOffer ?: return
        if (trace.size < 2) return
        val saved = app.vela.core.model.SavedRoute(
            id = java.util.UUID.randomUUID().toString(),
            name = name.trim().ifEmpty { defaultDrivenRouteName() },
            mode = s.travelMode.name,
            originLat = trace.first().lat, originLng = trace.first().lng,
            destLat = trace.last().lat, destLng = trace.last().lng,
            destLabel = s.arrivedLabel,
            polyline = app.vela.core.data.google.PolylineCodec.encode(trace),
            createdAt = System.currentTimeMillis(),
        )
        _state.update { it.copy(savedRoutes = savedRouteStore.add(saved), drivenRouteOffer = null) }
        flashStatus(appContext.getString(R.string.route_saved_toast))
    }

    fun defaultDrivenRouteName(): String = appContext.getString(R.string.route_save_default, _state.value.arrivedLabel)

    fun setSavedRoutePinned(id: String, pinned: Boolean) { _state.update { it.copy(savedRoutes = savedRouteStore.setPinned(id, pinned)) } }
    fun setSavedPlacePinned(id: String, pinned: Boolean) {
        if (savedStore.setPinned(id, pinned)) _state.update { it.copy(saved = savedStore.saved()) }
    }

    fun renameSavedRoute(id: String, name: String) { _state.update { it.copy(savedRoutes = savedRouteStore.rename(id, name)) } }
    fun deleteSavedRoute(id: String) { _state.update { it.copy(savedRoutes = savedRouteStore.delete(id)) } }

    /** Wait (at most [capMs]) for the work that follows a route's arrival: the road features along
     *  it, the camera count and the camera detours. A one-tap Start from the place sheet waits for
     *  it, so the drive's fly-in does not share the CPU with it. */
    suspend fun awaitRouteWork(capMs: Long = 3000L) {
        kotlinx.coroutines.withTimeoutOrNull(capMs) { roadFeaturesJob?.join(); flockRouteJob?.join(); policeRouteJob?.join() }
    }
    private fun cancelRouteAlternatives() {
        savedRoutesJob?.cancel()
        noTollJob?.cancel()
        namingJob?.cancel()
        policeRouteCtx = null
        invalidateCameraPlan()
    }

    private fun invalidateCameraPlan() {
        cameraRoutePlan.invalidate()
        flockRouteJob?.cancel()
        policeRouteJob?.cancel()
        recountCameras = null
        policeEvadeDoneEpoch = -1
    }

    private fun currentCameraPlan(epoch: Int, mode: TravelMode): Boolean =
        cameraRoutePlan.isCurrent(epoch, mode, _state.value) && app.vela.ui.FlockRouteAlert.on.value

    /** When "Avoid surveillance cameras" is on, count the ALPR cameras near each route option (the bundled
     *  FlockCameras set; keyless Overpass only until it loads; index-aligned with [routes]) so the picker can badge "passes N cameras" AND auto-prefer
     *  the fewest-camera alternate - but only for a MODEST detour (never send you an hour around a camera
     *  on a 15-minute trip). Off the hot path; a failure just shows no badge and no reroute. */
    private fun refreshFlockOnRoute(
        routes: List<Route>,
        epoch: Int,
        origin: LatLng,
        dest: LatLng,
        mode: TravelMode,
        stops: List<LatLng>,
        avoidTolls: Boolean,
        avoidHighways: Boolean,
        avoidFerries: Boolean,
    ) {
        flockRouteJob?.cancel()
        if (!currentCameraPlan(epoch, mode)) return
        cameraRoutePlan.bindAsk(dest)
        recountCameras = {
            refreshFlockOnRoute(_state.value.routes, cameraRoutePlan.epoch, origin, dest, mode, stops, avoidTolls, avoidHighways, avoidFerries)
        }
        flockRouteJob = viewModelScope.launch {
            val counts = withContext(Dispatchers.Default) {
                val local = app.vela.data.FlockCameras.isLoaded
                routes.map { r ->
                    // Bundled dataset: instant + reliable, so the auto-avoid re-rank always has real counts to
                    // work with (the live Overpass fan-out per tile was slow and often returned 0 = nothing to
                    // avoid). Fall back to Overpass only until the bundled set finishes loading.
                    // Both paths are direction-aware (nav/CameraFacing): a camera aimed across
                    // the road is not counted against a route it cannot read.
                    if (local) app.vela.data.FlockCameras.along(r.polyline).size
                    else runCatching { app.vela.core.data.OverpassAlprCameras.fetchAlong(http, r.polyline).size }.getOrDefault(0)
                }
            }
            android.util.Log.i("VelaFlockRoute", "counts=$counts")
            // A saved-route reorder or a provisional route's resnap starts a new comparison epoch.
            val cur = _state.value.routes
            if (!currentCameraPlan(epoch, mode) || cur.size != counts.size) return@launch
            _state.update { it.copy(flockOnRoute = counts) }
            // A saved route can lead the list. Compare camera counts to the leader and measure the
            // extra time against the fastest ETA in the list.
            val eta = { r: Route -> r.durationInTrafficSeconds ?: r.durationSeconds }
            val eta0 = shownDuration(cur) ?: return@launch
            if (!eta0.isFinite() || eta0 < 0) return@launch
            val cap = minOf(eta0 * 0.25, 600.0)
            // A saved route keeps the lead and its row keeps its count (CameraRoutePlan.keepsSavedLead).
            val keepSaved = cameraRoutePlan.keepsSavedLead(cur, dest)
            if (counts.any { it > 0 } && !keepSaved) {
                // One rule for the pick (`CameraDetour.choose`), shared with the side-street pass below
                // so the two stages cannot disagree about what "better" means.
                val best = app.vela.core.nav.CameraDetour.choose(cur.indices.map { app.vela.core.nav.CameraDetour.Option(counts[it], eta(cur[it])) }, eta0, cap)
                // No heads-up flash for the swap (removed 2026-07-13): the reorder below makes
                // the pick visible at the top of the list; the banner was noise on the card.
                if (best != null) {
                    // The avoided route LEADS the list (user 2026-07-14): with avoid-cameras on
                    // the ranking is augmented by camera counts, not pure ETA - the low-camera
                    // pick moves to the top for visibility and its count badge moves with it.
                    // The "Fastest" tag still lands on the true fastest row (it keys off the
                    // shown ETA, not list position), so the tradeoff stays legible.
                    val order = listOf(best) + counts.indices.filter { it != best }
                    _state.update {
                        it.copy(
                            routes = order.map { i -> cur[i] },
                            flockOnRoute = order.map { i -> counts[i] },
                            wazeOnRoute = if (it.wazeOnRoute.size == cur.size) order.map { i -> it.wazeOnRoute[i] } else it.wazeOnRoute,
                        )
                    }
                    selectRoute(0)
                }
            }
            // SIDE STREETS (issue #600, opt-in): the leading route still passes cameras, so try the
            // reporter's own workaround for them - a point a little way to either side of the road
            // at each camera cluster, routed through like a stop. Google routes and prices every
            // candidate through its stops with traffic (the 2026-09-21 waypoint work), so the
            // compare against the same cap as the re-rank is an honest one.
            // EVERY candidate route gets the pass, not only the leader (the re-rank and the pass used
            // to disagree: a route whose three cameras sit on an arterial with a parallel street beside
            // it detours to zero, while the one-camera route whose camera sits on a bridge won the
            // re-rank and was the only one tried). One request budget for the trip, shared in list
            // order (the leader first), and a cluster already tried from another route is skipped,
            // since routes share arterials and the same corner gets the same side streets.
            if (app.vela.ui.FlockDetour.on.value && mode == TravelMode.DRIVE) {
                val routesNow = _state.value.routes
                val countsNow = _state.value.flockOnRoute
                if (routesNow.size == countsNow.size && countsNow.any { it > 0 }) {
                    val tried = ArrayList<LatLng>()
                    val results = ArrayList<Pair<Route, Int>>()
                    for (i in routesNow.indices) {
                        if (cameraRoutePlan.detourRequestsLeft == 0) break
                        if (countsNow[i] <= 0 || routesNow[i].detourPlan.isNotEmpty() || (keepSaved && routesNow[i].savedName != null)) continue
                        val r = tryCameraDetour(routesNow[i], countsNow[i], eta0, cap, epoch, origin, dest, mode, stops, avoidTolls, avoidHighways, avoidFerries, tried)
                        if (!currentCameraPlan(epoch, mode)) return@launch
                        if (r != null) results += r
                    }
                    if (results.isNotEmpty()) {
                        // The leader now against every detour found: fewest cameras, then time, inside the cap.
                        val options = listOf(app.vela.core.nav.CameraDetour.Option(countsNow[0], eta(routesNow[0]))) +
                            results.map { (r, n) -> app.vela.core.nav.CameraDetour.Option(n, eta(r)) }
                        val pick = app.vela.core.nav.CameraDetour.choose(options, eta0, cap)
                        android.util.Log.i("VelaFlockRoute", "detour pick: ${results.size} result(s), cameras ${results.map { it.second }}, leader ${countsNow[0]} -> ${pick?.let { options[it].cameras } ?: countsNow[0]}")
                        if (pick != null && currentCameraPlan(epoch, mode) && app.vela.ui.FlockDetour.on.value) {
                            val (kept, n) = results[pick - 1]
                            // Under a saved route that keeps the lead, the detour is the next row, not selected.
                            val at = if (keepSaved) 1 else 0
                            _state.update {
                                it.copy(
                                    routes = it.routes.toMutableList().apply { add(minOf(at, size), kept) },
                                    flockOnRoute = it.flockOnRoute.toMutableList().apply { add(minOf(at, size), n) },
                                )
                            }
                            refreshPoliceOnRoute(_state.value.routes)
                            if (!keepSaved) selectRoute(0)
                        }
                    }
                }
            }
        }
    }

    /** One greedy pass over the camera clusters of [route]: for each, its left then right point is
     *  added to the trip and the trip re-routed; a candidate that passes fewer cameras inside
     *  [cap] is kept and the next cluster builds on it. Clusters within `SAME_CLUSTER_M` of one in
     *  [tried] are skipped and the ones tried here are added to it. Each request spends one of
     *  the trip's requests, and at most `MAX_REQUESTS_PER_ROUTE` are spent
     *  here. Returns the best route found with its camera count, carrying its waypoint plan
     *  ([Route.detourPlan]) so a drive keeps the detour; null when nothing beat [routeCount]. */
    /** Shared greedy pass over alert/camera clusters on [route]: probes left then right off-road points
     *  via [CameraDetour] and keeps each side-street detour that lowers [countOn] inside [cap]. */
    private suspend fun tryClusterDetour(
        logTag: String,
        route: Route, routeCount: Int, eta0: Double, cap: Double,
        origin: LatLng, dest: LatLng, mode: TravelMode, stops: List<LatLng>,
        avoidTolls: Boolean, avoidHighways: Boolean, avoidFerries: Boolean,
        tried: MutableList<LatLng>,
        stillValid: () -> Boolean,
        alongMeters: suspend (List<LatLng>) -> List<Double>,
        countOn: suspend (List<LatLng>) -> Int,
        tryWiderUpstream: Boolean = false,
    ): Pair<Route, Int>? {
        val eta = { r: Route -> r.durationInTrafficSeconds ?: r.durationSeconds }
        val poly = route.polyline
        val cum = app.vela.core.nav.RouteProjection.cumulative(poly)
        val cands = withContext(Dispatchers.Default) {
            app.vela.core.nav.CameraDetour.untried(app.vela.core.nav.CameraDetour.candidates(poly, alongMeters(poly)), tried)
        }
        if (cands.isEmpty()) return null
        val stopAt = stops.map { app.vela.core.nav.RouteProjection.alongMeters(poly, cum, it, 250.0) to it }
        var vias = emptyList<Pair<Double, LatLng>>()
        var best: Route? = null
        var bestCount = routeCount
        var requests = 0
        outer@ for (c in cands) {
            tried += c.at
            val probes = ArrayList<LatLng>(4).apply {
                add(c.left); add(c.right)
                if (tryWiderUpstream) {
                    app.vela.core.nav.CameraDetour.widerPair(poly, cum, c.atM)?.let { (wl, wr) -> add(wl); add(wr) }
                }
            }
            for (via in probes) {
                if (!stillValid()) return null
                if (requests >= app.vela.core.nav.CameraDetour.MAX_REQUESTS_PER_ROUTE || !cameraRoutePlan.takeDetourRequest()) break@outer
                val trial = vias + (c.atM to via)
                val plan = app.vela.core.nav.CameraDetour.mergePlan(stopAt, trial)
                requests++
                val r = runCatching { dataSource.directions(origin, dest, mode, plan, avoidTolls, avoidHighways, avoidFerries) }
                    .getOrDefault(emptyList()).firstOrNull() ?: continue
                if (!stillValid()) return null
                if (app.vela.core.data.RouteGeometry.doublesBack(r.polyline, r.legs.firstOrNull()?.distanceMeters ?: 1500.0)) continue
                val n = withContext(Dispatchers.Default) { countOn(r.polyline) }
                if (n < bestCount && app.vela.core.nav.CameraDetour.withinBudget(eta(r), eta0, cap)) {
                    vias = trial
                    best = r.copy(detourPlan = plan)
                    bestCount = n
                    break
                }
            }
        }
        android.util.Log.i(logTag, "detour: clusters=${cands.size} requests=$requests kept=${best != null} count $routeCount -> $bestCount")
        return best?.let { it to bestCount }
    }

    private suspend fun tryCameraDetour(
        route: Route, routeCount: Int, eta0: Double, cap: Double, epoch: Int,
        origin: LatLng, dest: LatLng, mode: TravelMode, stops: List<LatLng>,
        avoidTolls: Boolean, avoidHighways: Boolean, avoidFerries: Boolean,
        tried: MutableList<LatLng>,
    ): Pair<Route, Int>? = tryClusterDetour(
        logTag = "VelaFlockRoute",
        route = route, routeCount = routeCount, eta0 = eta0, cap = cap,
        origin = origin, dest = dest, mode = mode, stops = stops,
        avoidTolls = avoidTolls, avoidHighways = avoidHighways, avoidFerries = avoidFerries,
        tried = tried,
        stillValid = { currentCameraPlan(epoch, mode) && app.vela.ui.FlockDetour.on.value },
        alongMeters = { poly ->
            val cum = app.vela.core.nav.RouteProjection.cumulative(poly)
            app.vela.data.FlockCameras.along(poly).mapNotNull { app.vela.core.nav.RouteProjection.alongMeters(poly, cum, it.loc, 45.0) }
        },
        countOn = { poly -> app.vela.data.FlockCameras.along(poly).size },
    )

    /** Turn-by-turn walking steps between two points (for a transit trip's walk legs), via the
     *  normal walk router. Returns the maneuver instructions, or empty on failure. */
    suspend fun walkDirections(from: LatLng, to: LatLng): List<String> = runCatching {
        dataSource.directions(from, to, TravelMode.WALK).firstOrNull()
            ?.maneuvers?.mapNotNull { it.instruction.takeIf { s -> s.isNotBlank() } }.orEmpty()
    }.getOrDefault(emptyList())

    /** The same for a bike-share leg, from its pickup station to its return station, via the
     *  normal bike router. Reached through [app.vela.ui.RouteActions.bikeDirections]. */
    private suspend fun bikeDirections(from: LatLng, to: LatLng): List<String> = runCatching {
        dataSource.directions(from, to, TravelMode.BICYCLE).firstOrNull()
            ?.maneuvers?.mapNotNull { it.instruction.takeIf { s -> s.isNotBlank() } }.orEmpty()
    }.getOrDefault(emptyList())

    /** Transit can't self-route (no traffic-free open transit graph) and Google
     *  only serves it to a real browser engine, so it goes through the hidden
     *  WebView ([WebDirectionsFetcher]) rather than the OkHttp data source. We
     *  clear the driving route line while it loads — transit shows a results
     *  board, not a single drawn path. */
    /** A drill-down row expanded/collapsed in the transit chooser — the map draws the expanded
     *  itinerary's legs (issue #233). Collapsing only clears the preview if that row still owns
     *  it, so expanding B then collapsing A can't blank B's drawing. */
    fun onTransitRowExpanded(itin: TransitItinerary, expanded: Boolean) {
        _state.update {
            when {
                expanded -> it.copy(transitPreview = itin)
                it.transitPreview === itin -> it.copy(transitPreview = null)
                else -> it
            }
        }
        if (expanded) shapeTransitLegs(itin)
    }

    private var transitShapeJob: Job? = null

    /** Look up the real path of each leg in the previewed trip: a walk's from the open router's
     *  foot routes (issue #1200), at most [TRANSIT_WALK_SHAPE_MAX_LEGS], then each ride's from the
     *  open transit planner (issue #677), one request per ride, at most [TRANSIT_SHAPE_MAX_LEGS].
     *  The trip is already drawn with straight lines; each path replaces its line as it lands.
     *  Skipped on a constrained link and offline; a leg with no path found keeps its line. */
    private fun shapeTransitLegs(itin: TransitItinerary) {
        transitShapeJob?.cancel()
        if (offlineNow() || _state.value.lowData) return
        val walks = itin.steps.filter {
            val a = it.walkFrom; val b = it.walkTo
            it.mode == app.vela.core.model.TransitMode.WALK && a != null && b != null &&
                a.distanceTo(b) >= TRANSIT_WALK_SHAPE_MIN_M && app.vela.ui.map.TransitShapes.of(it) == null
        }.take(TRANSIT_WALK_SHAPE_MAX_LEGS)
        // A bike-share leg comes with its own path, and the planner has no "ride" of it to look up.
        val rides = itin.steps.filter {
            it.mode != app.vela.core.model.TransitMode.WALK && it.mode != app.vela.core.model.TransitMode.BIKE_SHARE &&
                app.vela.ui.map.TransitShapes.of(it) == null
        }
            .take(TRANSIT_SHAPE_MAX_LEGS)
        if (walks.isEmpty() && rides.isEmpty()) return
        transitShapeJob = viewModelScope.launch {
            var walked = 0
            for (s in walks) {
                val a = s.walkFrom ?: continue
                val b = s.walkTo ?: continue
                val path = withContext(Dispatchers.IO) {
                    runCatching {
                        app.vela.core.data.RouteGeometry.route(http, a, b, TravelMode.WALK, tries = 1, callTimeoutMs = 8_000L)
                            .firstOrNull()?.polyline?.takeIf { it.size >= 2 }
                    }.getOrNull()
                } ?: continue
                // The router starts and ends on the nearest path: the line still reaches the leg's
                // own ends, the trip's start or the stop.
                app.vela.ui.map.TransitShapes.put(s, listOf(a) + path + listOf(b))
                walked++
            }
            if (walks.isNotEmpty()) android.util.Log.i("VelaTransit", "walk paths: $walked of ${walks.size}")
            if (rides.isEmpty()) return@launch
            var found = 0
            for (s in rides) {
                val a = s.boardStop?.location ?: continue
                val b = s.alightStop?.location ?: continue
                // The trip's own start time: a ride later in the trip may come back as an earlier run
                // of the same line, whose path is the same.
                val depart = itin.departureEpochSec
                val path = withContext(Dispatchers.IO) {
                    runCatching { app.vela.core.data.transit.Transitous.legShape(http, a, b, depart) }.getOrNull()
                        ?: if (s.mode == app.vela.core.model.TransitMode.BUS) busRoadPath(s) else null
                } ?: continue
                app.vela.ui.map.TransitShapes.put(s, path)
                found++
            }
            android.util.Log.i("VelaTransit", "ride paths: $found of ${rides.size}")
        }
    }

    /** Prefer bus / subway / train / tram on transit trips (issue #431): the pick rides along on
     *  Google's request, so a bus-only rider gets the slower all-bus itinerary instead of the train. */
    fun setTransitPrefer(modes: Set<Int>) {
        if (_state.value.transitPrefer == modes) return
        _state.update { it.copy(transitPrefer = modes) }
        if (_state.value.travelMode == TravelMode.TRANSIT) route(TravelMode.TRANSIT)
    }

    /** Fewer transfers (2) or less walking (3) on transit trips; 0 = Google's best route. */
    fun setTransitRoutePref(pref: Int) {
        if (_state.value.transitRoutePref == pref) return
        _state.update { it.copy(transitRoutePref = pref) }
        if (_state.value.travelMode == TravelMode.TRANSIT) route(TravelMode.TRANSIT)
    }

    /** Transit itineraries: Google's page first (traffic-aware and history-aware times), Transitous'
     *  own planner when Google is off, answered nothing, or answered with walking only. One shape
     *  either way. */
    private suspend fun transitTrips(origin: LatLng, dest: LatLng, timeModeIn: Int = 0, timeEpochSecIn: Long? = null, prefer: Set<Int> = emptySet(), routePref: Int = 0): List<app.vela.core.model.TransitItinerary> {
        // The screenshot clock dial turns "leave now" into "depart at" the pinned time.
        val demo = app.vela.ui.DemoClock.epochSec()
        val timeMode = if (timeModeIn == 0 && demo != null) 1 else timeModeIn
        val timeEpochSec = if (timeModeIn == 0 && demo != null) demo else timeEpochSecIn
        val google = if (googleOff()) emptyList() else runCatching { webDirections.transit(origin, dest, timeMode, timeEpochSec, prefer, routePref) }.getOrDefault(emptyList())
        val walkOnly = app.vela.core.data.transit.TransitOrder.walkOnly(google)
        if (google.isNotEmpty() && !walkOnly) return google
        val planned = withContext(Dispatchers.IO) {
            runCatching { app.vela.core.data.transit.Transitous.plan(http, origin, dest, timeMode, timeEpochSec, prefer) }.getOrDefault(emptyList())
        }
        if (walkOnly) {
            val out = app.vela.core.data.transit.TransitOrder.ridesBeforeWalk(google, planned, routePref)
            android.util.Log.i("VelaTransit", "google walk only: planner rides ${out.size - google.size}")
            return out
        }
        // The open planner has no such flag here: order its answers by the same preference.
        return app.vela.core.data.transit.TransitOrder.byPreference(planned, routePref)
    }

    private fun routeTransit(origin: LatLng, dest: LatLng, timeMode: Int = 0, timeEpochSec: Long? = null, etaKey: String? = null) {
        _state.update { it.copy(routes = emptyList(), activeRoute = null, transit = emptyList(), transitLoading = true, transitPreview = null, status = null) }
        val prefer = _state.value.transitPrefer
        val routePref = _state.value.transitRoutePref
        viewModelScope.launch {
            val trips = transitTrips(origin, dest, timeMode, timeEpochSec, prefer, routePref)
            _state.update {
                if (it.travelMode != TravelMode.TRANSIT) it // user switched away mid-load
                // No trips is said in the sheet's transit list. No banner: it stayed over the search
                // and the map after the sheet closed (issue #1132).
                else it.copy(transit = trips, transitLoading = false)
            }
            if (etaKey != null) {
                trips.firstOrNull()?.durationText?.let { publishModeEta(etaKey, TravelMode.TRANSIT, transitChipText(it)) }
                val s = _state.value
                prefetchModeEtas(etaKey, origin, dest, s.directionsWaypoints.map { it.location }, s.avoidTolls, s.avoidHighways, s.avoidFerries, timeMode, timeEpochSec, except = TravelMode.TRANSIT)
            }
        }
    }

    // ---- Per-mode ETAs for the mode chips ------------------------------------------------------
    // Google's chips carry the time and the glyph carries the mode; ours read the same way. The
    // current mode's time is its own route set (the picker's "Fastest" figure); the other three
    // are fetched in the background, one after another, through the SAME directions()/transit()
    // calls the picker makes when that chip is tapped, so a chip never shows a number the list
    // then contradicts (an OSRM free-flow guess reads minutes under the traffic-aware time on a
    // signaled arterial, see the #227 calibration). Cached per trip in 5-minute buckets so
    // flipping between modes refetches nothing.

    private fun modeEtaKeyOf(origin: LatLng, dest: LatLng, stops: List<LatLng>, avoidTolls: Boolean, avoidHighways: Boolean, avoidFerries: Boolean, timeMode: Int, timeEpochSec: Long?): String {
        val pts = (listOf(origin) + stops + dest).joinToString(";") { "%.5f,%.5f".format(java.util.Locale.US, it.lat, it.lng) }
        return "$pts|$avoidTolls|$avoidHighways|$avoidFerries|$timeMode|$timeEpochSec|${System.currentTimeMillis() / 300_000L}"
    }

    /** Google's transit summary says "21 hr 6 min" where formatDuration says "21 h 6 min"; the chips
     *  sit side by side, so the English form is folded to ours. Other languages pass through. */
    private fun transitChipText(t: String): String = t.replace(Regex("(\\d+) hr\\b"), "$1 h")
    /** The picker's shown time for a route set: the fastest route's live ETA, free-flow when no traffic. */
    private fun shownDuration(routes: List<Route>): Double? =
        routes.minOfOrNull { it.durationInTrafficSeconds ?: it.durationSeconds }

    /** A new trip is being routed: publish whatever the cache already knows for it. */
    private fun beginModeEtas(key: String) {
        if (modeEtaCache.size > 16) modeEtaCache.clear()
        modeEtaKey = key
        _state.update { it.copy(modeEtas = modeEtaCache[key].orEmpty().toMap()) }
    }

    private fun publishModeEta(key: String, mode: TravelMode, eta: String) {
        modeEtaCache.getOrPut(key) { mutableMapOf() }[mode] = eta
        if (modeEtaKey == key) _state.update { it.copy(modeEtas = modeEtaCache[key].orEmpty().toMap()) }
    }

    private fun prefetchModeEtas(
        key: String, origin: LatLng, dest: LatLng, stops: List<LatLng>,
        avoidTolls: Boolean, avoidHighways: Boolean, avoidFerries: Boolean, timeMode: Int, timeEpochSec: Long?, except: TravelMode,
    ) {
        modeEtaJob?.cancel()
        val known = modeEtaCache[key].orEmpty()
        // Drive from Google's reply alone (MapDataSource.driveEta), the open router's modes next;
        // transit last because it is a hidden-WebView page load.
        val missing = listOf(TravelMode.DRIVE, TravelMode.WALK, TravelMode.BICYCLE, TravelMode.TRANSIT)
            .filter { it != except && it !in known }
            .filter { it != TravelMode.TRANSIT || app.vela.core.data.RoutingPrefs.googleTraffic || googleOff() } // a Google page load, unless the planner answers
            .filter { ModeEtaDials.on(it) } // a mode's dial can turn its prefetch off
        if (missing.isEmpty()) return
        modeEtaJob = viewModelScope.launch {
            for (m in missing) {
                if (!_state.value.directionsOpen || modeEtaKey != key) return@launch
                if (_state.value.travelMode == m) continue // the user tapped it; route() is on it
                val eta = runCatching {
                    when (m) {
                        TravelMode.TRANSIT -> transitTrips(origin, dest, timeMode, timeEpochSec).firstOrNull()?.durationText?.let(::transitChipText)
                        // One number: not the whole route build (the matcher, the tiles, the turn-ban probes).
                        TravelMode.DRIVE -> dataSource.driveEta(origin, dest, stops, avoidTolls, avoidHighways, avoidFerries)?.let { formatDuration(it) }
                        else -> shownDuration(dataSource.directions(origin, dest, m, stops, avoidTolls, avoidHighways, avoidFerries))?.let { formatDuration(it) }
                    }
                }.getOrNull() ?: continue
                publishModeEta(key, m, eta)
            }
        }
    }

    // Auto-advance ARMING: a leg only auto-advances once GPS has been FAR from its end (armed) and
    // then reaches it — so standing at a transfer hub (two leg-ends <40 m apart) can't cascade through
    // legs, a short final walk can't fire a premature "arrived", and it can't double-fire with Next.
    private var transitLegArmed = false
    private val TRANSIT_ARRIVE_M = 40.0
    /** A bus with no published path runs on roads: the road route through its stops, in order,
     *  stands in. Refused when it comes out much longer than the stops' own straight-line chain
     *  (a stop the router put on the wrong side of a barrier), so a wrong path is never drawn
     *  in place of honest straight lines. Rail gets no such guess. */
    private fun busRoadPath(s: app.vela.core.model.TransitStep): List<LatLng>? {
        val stops = buildList {
            s.boardStop?.location?.let { add(it) }
            s.intermediateStops.forEach { st -> st.location?.let { add(it) } }
            s.alightStop?.location?.let { add(it) }
        }
        if (stops.size < 2) return null
        // The router takes a bounded number of points: keep the ends and an even spread between.
        val pts = if (stops.size <= TRANSIT_ROAD_MAX_STOPS) stops
        else (0 until TRANSIT_ROAD_MAX_STOPS).map { stops[it * (stops.size - 1) / (TRANSIT_ROAD_MAX_STOPS - 1)] }
        val route = app.vela.core.data.RouteGeometry.routeVia(http, pts, TravelMode.DRIVE, tries = 1, callTimeoutMs = 8_000L)
            .firstOrNull()?.polyline?.takeIf { it.size >= 2 } ?: return null
        var chain = 0.0
        for (i in 1 until stops.size) chain += stops[i - 1].distanceTo(stops[i])
        var len = 0.0
        for (i in 1 until route.size) len += route[i - 1].distanceTo(route[i])
        return route.takeIf { len <= chain * 1.8 + 300 }
    }

    private val TRANSIT_ROAD_MAX_STOPS = 20
    private val TRANSIT_SHAPE_MAX_LEGS = 5
    private val TRANSIT_WALK_SHAPE_MAX_LEGS = 4
    /** A walk shorter than this (a stop across the street, a transfer on one platform) keeps its
     *  straight line. */
    private val TRANSIT_WALK_SHAPE_MIN_M = 40.0
    private val TRANSIT_ARM_M = 90.0 // must have been at least this far from the leg end to arm

    /** Begin guiding through [itin] leg by leg. Speaks the first instruction; GPS auto-advances. */
    fun startTransitNav(itin: TransitItinerary) {
        if (itin.steps.isEmpty()) return
        transitLegArmed = false
        _state.update { it.copy(transitNav = TransitNavState(itin, 0), directionsOpen = false, selected = null) }
        startLocation()
        itin.steps.firstOrNull()?.let { voice.speak(transitStepSpoken(it), interrupt = true) }
        // The notification that carries the trip with the phone in a pocket (issue #880).
        transitAlertedLeg = -1
        app.vela.service.TransitGuide.onEnd = { endTransitNav() }
        publishTransitNotice(_state.value.myLocation)
        app.vela.service.TransitGuide.start(appContext)
    }

    fun advanceTransitNav() {
        val tn = _state.value.transitNav ?: return
        transitLegArmed = false // the new leg must re-arm (leave its end zone) before auto-advancing
        if (tn.isLastStep) {
            _state.update { it.copy(transitNav = tn.copy(arrived = true)) }
            voice.speak(appContext.getString(R.string.transit_nav_arrived), interrupt = true)
            publishTransitNotice(_state.value.myLocation)
            return
        }
        val ni = tn.stepIndex + 1
        _state.update { it.copy(transitNav = tn.copy(stepIndex = ni)) }
        tn.itinerary.steps.getOrNull(ni)?.let { voice.speak(transitStepSpoken(it), interrupt = true) }
        publishTransitNotice(_state.value.myLocation)
    }

    fun backTransitNav() {
        val tn = _state.value.transitNav ?: return
        transitLegArmed = false
        _state.update { it.copy(transitNav = tn.copy(stepIndex = (tn.stepIndex - 1).coerceAtLeast(0), arrived = false)) }
        publishTransitNotice(_state.value.myLocation)
    }

    fun endTransitNav() {
        _state.update { it.copy(transitNav = null) }
        app.vela.service.TransitGuide.end(appContext)
    }

    /** The leg [transitAlertedLeg] said "get off at the next stop" for, -1 for none yet. */
    private var transitAlertedLeg = -1

    /**
     * The transit guidance notification for the leg in hand at [here] (issue #880): a ride shows
     * its line and where to get off with the stops left, a walk where it goes, and the stop before
     * the rider's raises a heads-up and says it once. Unchanged content is not re-posted (the
     * holder is a state flow).
     */
    private fun publishTransitNotice(here: LatLng?) {
        val tn = _state.value.transitNav ?: run { app.vela.service.TransitGuide.notice.value = null; return }
        if (tn.arrived) {
            app.vela.service.TransitGuide.notice.value =
                app.vela.service.TransitGuide.Notice(appContext.getString(R.string.transit_nav_arrived), "", arrived = true)
            return
        }
        val step = tn.step ?: return
        // A bike-share leg names its two stations, like its spoken line; a return station is not
        // a stop to be told about one stop ahead.
        val notice = if (step.mode == app.vela.core.model.TransitMode.BIKE_SHARE) {
            app.vela.service.TransitGuide.Notice(
                title = step.boardStop?.name?.let { appContext.getString(R.string.transit_nav_bike_take, it) }.orEmpty(),
                text = step.alightStop?.name?.let { appContext.getString(R.string.transit_nav_bike_return, it) }.orEmpty(),
            )
        } else if (step.line != null) {
            val title = buildString {
                append(appContext.getString(R.string.transit_nav_take, step.line?.name.orEmpty()))
                step.headsign?.let { append(" ").append(appContext.getString(R.string.transit_nav_towards, it)) }
            }
            val left = app.vela.core.nav.TransitProgress.stopsLeft(step, here)
            val text = listOfNotNull(
                step.alightStop?.name?.let { appContext.getString(R.string.transit_nav_get_off, it) },
                left?.takeIf { it > 0 }?.let { appContext.resources.getQuantityString(R.plurals.transit_notice_stops_left, it, it) },
            ).joinToString(" · ")
            val yours = app.vela.core.nav.TransitProgress.nextIsYours(step, here)
            val alert = if (yours) step.alightStop?.name?.let { appContext.getString(R.string.transit_notice_next_is_yours, it) } else null
            app.vela.service.TransitGuide.Notice(title, text, alert, alertKey = alert?.let { "leg${tn.stepIndex}" })
        } else {
            val next = tn.itinerary.steps.getOrNull(tn.stepIndex + 1)
            app.vela.service.TransitGuide.Notice(
                appContext.getString(R.string.transit_nav_walk, step.durationText.orEmpty()).trim(),
                next?.boardStop?.name?.let { appContext.getString(R.string.transit_notice_to, it) }
                    ?: appContext.getString(R.string.transit_notice_to_destination),
            )
        }
        app.vela.service.TransitGuide.notice.value = notice
        if (notice.alert != null && transitAlertedLeg != tn.stepIndex) {
            transitAlertedLeg = tn.stepIndex
            voice.speak(notice.alert, interrupt = false)
        }
    }

    /** Auto-advance transit guidance when GPS reaches the current leg's end (board/alight stop or the
     *  leg's walk destination). Latched: the leg must first be ARMED by being >TRANSIT_ARM_M from its
     *  end, then advances on entering the TRANSIT_ARRIVE_M radius — one advance per leg, no cascade. */
    private fun maybeAdvanceTransitNav(here: LatLng) {
        val tn = _state.value.transitNav ?: return
        if (tn.arrived) return
        val step = tn.step ?: return
        val end = (if (step.line != null) step.alightStop?.location else step.walkTo) ?: return
        val d = here.distanceTo(end)
        if (d > TRANSIT_ARM_M) transitLegArmed = true
        else if (transitLegArmed && d < TRANSIT_ARRIVE_M) advanceTransitNav()
    }

    /** The spoken cue for a transit leg. A bike-share leg names its two stations, not a line
     *  to take and a stop to get off at (SPEC 8, Bike share in directions). */
    private fun transitStepSpoken(step: TransitStep): String =
        if (step.mode == app.vela.core.model.TransitMode.BIKE_SHARE) {
            listOfNotNull(
                step.boardStop?.name?.let { appContext.getString(R.string.transit_nav_bike_take, it) },
                step.alightStop?.name?.let { appContext.getString(R.string.transit_nav_bike_return, it) },
            ).joinToString(" ")
        } else if (step.line == null) {
            // durationText is Google's own abbreviated string ("10 min"), which TTS read
            // literally as "min" (user 2026-08-08). English guidance expands the units to words;
            // other languages carry their own hl= abbreviations and pass through unchanged.
            val dur = (step.durationText ?: "").let {
                if (app.vela.core.i18n.NavStringsRegistry.current().locale.language == "en") {
                    app.vela.core.voice.SpeechText.spokenEnUnits(it)
                } else it
            }
            appContext.getString(R.string.transit_nav_walk, dur).trim()
        } else {
            val s = StringBuilder(appContext.getString(R.string.transit_nav_take, step.line?.name.orEmpty()))
            step.headsign?.let { s.append(" ").append(appContext.getString(R.string.transit_nav_towards, it)) }
            step.boardStop?.name?.let { s.append(" ").append(appContext.getString(R.string.transit_nav_from, it)) }
            step.alightStop?.name?.let { s.append(". ").append(appContext.getString(R.string.transit_nav_get_off, it)) }
            s.toString()
        }

    /** Start the drive. With a CUSTOM start that is not where you are (issue #463: "from this gas
     *  station to that city"), the planned line is one you are not standing on, and nav would begin
     *  by deciding you are off route and re-planning from your position a few seconds later - which
     *  reads as the app throwing your trip away for an older one. Re-plan from your position first,
     *  keeping the destination and the stops, and start on that. Near the chosen start (you really
     *  are there), nothing changes. A simulated drive has no position of its own to start from: it
     *  drives the planned line from the chosen start (issue #835). */
    fun startNav() {
        // A bike-share trip picked on the Bike tab is what the map shows, so Start guides it
        // (SPEC 8, Bike share in directions).
        // The bike route it stood in for goes with it, or its dotted line stays on the map through
        // the guidance and after it.
        BikeShareTripsShown.preview.value?.takeIf { _state.value.travelMode == TravelMode.BICYCLE }?.let { trip ->
            routeJob?.cancel()
            _state.update { it.copy(routes = emptyList(), activeRoute = null, flockOnRoute = emptyList()) }
            startTransitNav(trip)
            return
        }
        val s = _state.value
        val start = if (s.directionsReversed) null else s.directionsOrigin
        val me = s.myLocation
        val demo = settingsPrefs.getBoolean("demo_drive", false)
        // A GPX track ride (TrackRide) starts on the track as it is: planned from here it would be
        // the same track, so the plan-from-here step is skipped.
        val trackRide = app.vela.core.data.TrackRide.isTrack(s.activeRoute)
        if (!demo && !trackRide && start != null && me != null && me.distanceTo(start.location) > START_FROM_ME_M) {
            autoStartOnRoute = true
            autoStartAsksTolls = false // the chooser's Start asked already
            _state.update { it.copy(directionsOrigin = null) }
            showStatus(appContext.getString(R.string.mapvm_start_from_here))
            route(_state.value.travelMode)
            return
        }
        nav.startNav()
    }
    fun stopNav() = nav.stopNav()
    fun onNavPanned() = nav.onNavPanned()
    fun recenterNav() = nav.recenterNav()
    fun navOverview() = nav.navOverview()
    fun toggleNavNorthUp() = nav.toggleNavNorthUp()

    /** Reset the speed-limit badge + its throttle state (shared by nav-stop and replay-teardown so the
     *  next drive/replay starts clean - else a stale limit could flash near the last drive's end point). */
    private fun clearSpeedLimit() {
        limitJob?.cancel()
        lastLimitLoc = null
        lastLimitHitLoc = null
        lastOverlayLimitHitLoc = null
    }

    /** VelaMapView reports romanized road names (local -> basemap Latin) as nav tiles load (issue
     *  #184). Merge them into state (banner/steps consult it) and hand the full map to VoiceGuide so
     *  guidance SAYS "Rehov Herzl" instead of the ICU skeleton. A route's own name for a road
     *  ([routeLatin]) stays over the tiles'. Only grows during a drive; reset on nav end. */
    fun onNavRoadLatin(map: Map<String, String>) {
        if (map.isEmpty()) return
        val merged = if (_state.value.roadNameLatin.isEmpty() && routeLatin.isEmpty()) map
        else _state.value.roadNameLatin + map + routeLatin
        if (merged.size == _state.value.roadNameLatin.size) return
        voice.roadNameLatin = merged
        _state.update { it.copy(roadNameLatin = merged) }
    }

    /** A route shown or driven brings its own Latin names (`Route.roadNamesLatin`): merged over the
     *  tiles' (Google's "King Fahd Branch Rd" over a machine romanization of the Arabic). */
    fun onRouteRoadLatin(map: Map<String, String>) {
        if (map.isEmpty() || map.all { (k, v) -> routeLatin[k] == v }) return
        routeLatin = routeLatin + map
        val merged = _state.value.roadNameLatin + routeLatin
        if (merged == _state.value.roadNameLatin) return
        voice.roadNameLatin = merged
        _state.update { it.copy(roadNameLatin = merged) }
    }

    /** The drive is over: the next one starts with no route names ([routeLatin]). */
    fun clearRouteLatin() { routeLatin = emptyMap() }

    /** Mute / unmute spoken guidance (the in-nav speaker button). Persisted. */
    /** Hold the drive where it is, or let it go again (the nav Pause button). The route, the
     *  stops and the figures stay put; the puck keeps following you. Resuming reroutes from here
     *  if the stop took us off the route, and driving on resumes it by itself. */
    fun toggleNavPause() {
        val s = _state.value
        if (!s.navigating) return
        navSession.setPaused(!s.navPaused)
    }

    /** The drive's speaker button: On, then Alerts only, then Off, then On again (issue 735). */
    fun toggleVoice() = when {
        !voice.muted -> setVoiceMode(muted = true, alertsOnly = true)
        voice.alertsOnly -> setVoiceMode(muted = true, alertsOnly = false)
        else -> setVoiceMode(muted = false, alertsOnly = false)
    }

    /** Spoken directions on or off (the car's toggle). Off is the voice off entirely. */
    fun setSpokenDirections(on: Boolean) = setVoiceMode(muted = !on, alertsOnly = false)

    /** The voice's mode, persisted: on; alerts only (muted, with the speeding and camera alerts
     *  as a chime); or off. Settings > Voice and the drive's speaker button share it. */
    fun setVoiceMode(muted: Boolean, alertsOnly: Boolean) {
        val alerts = muted && alertsOnly
        voice.muted = muted
        voice.alertsOnly = alerts
        app.vela.ui.VoiceAlertsOnly.on.value = alerts
        // State before the prefs: the prefs listener runs inline on the main thread and compares
        // the two, so the other order called this once more for nothing.
        val changed = muted != _state.value.voiceMuted || alerts != _state.value.voiceAlertsOnly
        _state.update { it.copy(voiceMuted = muted, voiceAlertsOnly = alerts) }
        settingsPrefs.edit().putBoolean("spoken_directions", !muted).putBoolean("spoken_alerts_only", alerts).apply()
        // A drive that goes quiet reads the same in its trip as a voice that broke. Say which.
        if (changed) tripStore.note("K", "voice: " + when { !muted -> "on"; alerts -> "alerts only"; else -> "off" })
    }

    /** Settings -> Data & privacy: periodic in-drive traffic re-checks (they send the current
     *  position to Google every couple of minutes while navigating). Off kills the faster-route
     *  offers, the live ETA recalibration and the abbreviated-steps self-heal; off-course
     *  reroutes still work. */
    fun liveRechecksOn() = settingsPrefs.getBoolean("nav_live_rechecks", true)
    fun setLiveRechecks(on: Boolean) {
        settingsPrefs.edit().putBoolean("nav_live_rechecks", on).apply()
        navSession.liveRechecks = on
    }

    /** Reflect the persisted opt-in diagnostics flag into UI state (Settings reads it). */
    fun refreshDiagnostics() = _state.update { it.copy(diagnosticsEnabled = diag.isEnabled()) }

    /** Opt in/out of the local diagnostics log. Off clears anything collected. */
    fun setDiagnostics(on: Boolean) {
        diag.setEnabled(on)
        _state.update { it.copy(diagnosticsEnabled = on) }
    }

    private val settingsPrefs = appContext.getSharedPreferences("vela_settings", Context.MODE_PRIVATE)

    // Seeded HERE, not in the main init block above: Kotlin runs property initializers and init
    // blocks in DECLARATION order, and `settingsPrefs` is declared this far down the class, so an
    // early caller reads it as null and the app dies on launch before the map ever draws. Any
    // future pref read that has to happen at construction belongs after this line too.
    init { refreshRouteBar(); scheduleAutoRegionPatches() }

    /**
     * "Update downloaded regions" doing what it says. When the setting allows the current
     * connection, a minute after start and at most once a day, every installed places archive,
     * basemap archive, place pack and routing file with a newer bake is brought up to date: by the
     * published patch when one starts from the installed revision, else by downloading the whole
     * file the way the Update button does, which waits for an unmetered network
     * ([app.vela.ui.AutoUpdate]). Grid cells with a newer bake come whole again. Skipped mid-drive.
     */
    private fun scheduleAutoRegionPatches() {
        viewModelScope.launch {
            delay(AUTO_PATCH_DELAY_MS)
            // The wall clock, checked every minute: a delay counts uptime, which stops while the
            // device sleeps, and a head unit sleeps whenever the car is off, so a 3 h delay could
            // take days of driving.
            var last = 0L
            while (true) {
                val now = System.currentTimeMillis()
                if (now - last >= AUTO_PATCH_POLL_MS || now < last) {
                    last = now
                    maybeAutoPatch("timer")
                }
                delay(60_000L)
            }
        }
        // No pass runs during a drive, and a head unit is on mostly during drives: each drive's end
        // is a chance. The daily gate still holds.
        viewModelScope.launch {
            _state.map { it.navigating }.distinctUntilChanged().drop(1).collectLatest { nav ->
                if (!nav) { delay(AUTO_PATCH_DRIVE_END_DELAY_MS); maybeAutoPatch("drive end") }
            }
        }
    }

    private var autoPatchJob: Job? = null

    /** A region download, a region update or a storage move is running. */
    private fun regionWorkBusy(): Boolean = _state.value.let {
        it.routingDownloadingId != null || it.poiPackDownloadingId != null || it.regionUpdatingId != null || it.storageMovePct != null
    }

    /** One installed file an automatic pass found behind its manifest row. [patch] applies the
     *  published patch when one starts from the installed revision. [whole] is the step when there
     *  is none or it does not apply. [download] is the Update button's own whole download. */
    private class AutoItem(
        val key: String,
        val rev: Int,
        val needMb: Double,
        val patch: (suspend () -> Boolean)?,
        val whole: app.vela.ui.AutoUpdate.Step,
        val download: suspend () -> Boolean,
    )

    /** A change to Update downloaded regions may open networks the pass skipped: try one now. */
    fun regionUpdateSettingChanged() {
        viewModelScope.launch { delay(AUTO_PATCH_SETTING_DELAY_MS); maybeAutoPatch("setting") }
    }

    /** One automatic pass: at start, every [AUTO_PATCH_POLL_MS] while the process lives (a head
     *  unit never restarts the app), and when a validated network appears. The daily gate is
     *  stamped only after the manifests were actually read, so a pass on a dead link retries. A
     *  pass that left a whole file waiting lets the next pass on a network that allows it through. */
    private fun maybeAutoPatch(reason: String) {
        if (autoPatchJob?.isActive == true) return
        autoPatchJob = viewModelScope.launch {
            val updates = app.vela.ui.RegionUpdates
            val auto = app.vela.ui.AutoUpdate
            val net = updates.allowedNow(appContext)
            if (!net.pass || !isValidated() || _state.value.navigating || regionWorkBusy()) return@launch
            val wholeOk = net.whole
            val now = System.currentTimeMillis()
            val owed = wholeOk && settingsPrefs.getBoolean(KEY_AUTO_WHOLE_OWED, false)
            if (now - settingsPrefs.getLong(KEY_AUTO_PATCH_AT, 0L) < AUTO_PATCH_EVERY_MS && !owed) return@launch
            val note: (String) -> Unit = { line ->
                updates.lastResult.value = line
                diag.record("delta", "auto ($reason): $line")
                android.util.Log.d("VelaDelta", "auto ($reason): $line")
            }
            val links = app.vela.core.config.VelaLinks
            // The step for a file no patch fits: WHOLE, WAIT_FOR_WIFI or HELD.
            fun whole(key: String, have: Int, rev: Int) = auto.step(have, rev, null, wholeOk, updates.tries(appContext, key), now)
            fun patchFits(have: Int, rev: Int, from: Int?) = auto.step(have, rev, from, wholeOk) == app.vela.ui.AutoUpdate.Step.PATCH
            var read = false
            // A manifest that could not be read leaves the daily gate open, so the next pass checks it.
            var missed = false
            // The routing catalog also names the region a pack updates through. Its disk copy answers
            // with no signal, so it does not count as a manifest read.
            val catalog = runCatching { regionCatalog.manifest(links.obfManifest()) }.getOrDefault(emptyList())
            if (catalog.isNotEmpty() && _state.value.routingRegions.isEmpty()) _state.update { it.copy(routingRegions = catalog) }
            val items = withContext(Dispatchers.IO) {
                val out = ArrayList<AutoItem>()
                val archiveRows = HashMap<Int, List<app.vela.offline.PmtilesRegionStore.Region>>()
                for ((store, url, fileStep) in listOf(Triple(placesStore, links.placesManifest(), 1), Triple(basemapStore, links.basemapManifest(), 2))) {
                    val rows = runCatching { store.manifestOrNull(url) }.getOrNull() ?: emptyList<app.vela.offline.PmtilesRegionStore.Region>().also { missed = true }
                    if (rows.isNotEmpty()) read = true
                    archiveRows[fileStep] = rows
                    for (r in store.updatable(rows)) {
                        val key = (if (fileStep == 1) "places:" else "map:") + r.id
                        val have = store.installedRev(r.id)
                        out += AutoItem(
                            key, r.rev, r.sizeMb,
                            patch = if (!patchFits(have, r.rev, r.delta?.fromRev)) null else suspend {
                                store.updateWithDelta(r, onProgress = { }, log = note).also { if (it) forgetOpenPlaceLinks("${r.id} patched") }
                            },
                            whole = whole(key, have, r.rev),
                            download = {
                                _state.update { it.copy(regionUpdatingId = r.id, regionDownloadName = r.name, regionFileStep = fileStep, regionFilePct = 0, updateStage = 0) }
                                try { wholeArchive(store, r, fileStep, note) } finally {
                                    _state.update { it.copy(regionUpdatingId = null, regionDownloadName = null, regionFileStep = null, updateStage = 0) }
                                }
                            },
                        )
                    }
                }
                val packRows = runCatching { poiPackStore.manifestOrNull(links.poiPackManifest()) }.getOrNull() ?: emptyList<app.vela.offline.RoutingRegion>().also { missed = true }
                if (packRows.isNotEmpty()) read = true
                val packIds = poiPackStore.installedIds()
                val obfIds = obfStore.installedIds()
                for (p in packRows) {
                    val have = poiPackStore.installedRev(p.id)
                    if (p.id !in packIds || p.rev <= have) continue
                    // A shared parent pack updates through any installed piece it serves.
                    val region = catalog.firstOrNull { it.id == p.id }
                        ?: catalog.firstOrNull { r -> r.id in obfIds && app.vela.offline.RegionPacks.packFor(r, listOf(p)) != null }
                        ?: continue
                    val key = "pack:${p.id}"
                    out += AutoItem(
                        key, p.rev, app.vela.ui.settings.sections.packInstalledMb(p).toDouble(),
                        patch = if (p.deltaUrl == null || !patchFits(have, p.rev, p.deltaFromRev)) null else suspend {
                            downloadPoiPack(region, update = true, tryWhole = false)
                        },
                        whole = whole(key, have, p.rev),
                        download = { downloadPoiPack(region, update = true, tryDelta = false) },
                    )
                }
                // A routing file with no recorded rev was installed before revs existed: older than any bake.
                for (r in catalog) {
                    val have = obfStore.installedRev(r.id)
                    if (r.id !in obfIds || r.rev <= have) continue
                    val key = "routing:${r.id}"
                    out += AutoItem(
                        key, r.rev, (if (r.installedMb > 0) r.installedMb else r.sizeMb).toDouble(),
                        patch = null, // routing files publish no patches
                        whole = whole(key, have, r.rev),
                        download = { try { replaceRoutingFile(r) } finally { _state.update { it.copy(regionDownloadName = null) } } },
                    )
                }
                // An archive a region should have and lacks (a download cut short, or one made before
                // that kind of file existed) is an update on the region's row, so the pass fetches it
                // too, whole, under the same rule as any whole file.
                val queued = out.mapTo(HashSet()) { it.key }
                for (r in catalog) {
                    if (r.id !in obfIds) continue
                    for ((store, fileStep) in listOf(placesStore to 1, basemapStore to 2)) {
                        if (fileStep == 1 && !app.vela.ui.MapPoiPrefs.placesWithDownloads.value) continue
                        val have = store.installedIds()
                        for (p in archivesFor(r, archiveRows[fileStep].orEmpty())) {
                            val key = (if (fileStep == 1) "places:" else "map:") + p.id
                            if (p.id in have || !queued.add(key)) continue
                            out += AutoItem(
                                key, p.rev, p.sizeMb,
                                patch = null,
                                whole = whole(key, 0, p.rev),
                                download = {
                                    _state.update { it.copy(regionUpdatingId = r.id, regionDownloadName = r.name, regionFileStep = fileStep, regionFilePct = 0, updateStage = 0) }
                                    try {
                                        val ok = store.download(p, active = { !regionCancel.get() }) { pct -> _state.update { it.copy(regionFilePct = pct) } }
                                        if (ok && fileStep == 2) {
                                            app.vela.offline.GlyphPackStore.ensureInstalled(appContext, http)
                                            ensureWorldBasemap()
                                        }
                                        note("${p.id}: missing archive ${if (ok) "fetched" else "FAILED"}")
                                        ok
                                    } finally {
                                        _state.update { it.copy(regionUpdatingId = null, regionDownloadName = null, regionFileStep = null, updateStage = 0) }
                                    }
                                },
                            )
                        }
                    }
                }
                out
            }
            // Grid cells with a newer bake come whole again (a cell is a few MB), under the same setting.
            val cells = withContext(Dispatchers.IO) { runCatching { newerCells() }.getOrDefault(emptyMap()).values.flatten() }
            if (!read) { note("manifests unreachable, will retry"); return@launch }
            val waiting = items.count { it.patch == null && it.whole == app.vela.ui.AutoUpdate.Step.WAIT_FOR_WIFI }
            var owedNow = waiting > 0
            if (missed) note("a manifest was unreachable, will check again")
            settingsPrefs.edit().apply { if (!missed) putLong(KEY_AUTO_PATCH_AT, now) }.putBoolean(KEY_AUTO_WHOLE_OWED, owedNow).apply()
            if (waiting > 0) note("$waiting file(s) with no patch wait for Wi-Fi")
            items.filter { it.patch == null && it.whole == app.vela.ui.AutoUpdate.Step.HELD }
                .forEach { note("${it.key}: whole download failed lately, tried again later") }
            if (items.none { it.patch != null || it.whole == app.vela.ui.AutoUpdate.Step.WHOLE } && cells.isEmpty()) {
                if (items.isEmpty()) note("nothing to update")
                return@launch
            }
            downloadLaunch(appContext.getString(R.string.settings_region_updates)) {
                regionCancel.set(false)
                fun stop() = _state.value.navigating || regionCancel.get()
                try {
                    // Patches first: they are small, and land before a long download can be cut short.
                    val left = ArrayList<AutoItem>()
                    for (item in items) {
                        if (stop()) break
                        if (item.patch?.invoke() != true) left += item
                    }
                    for (item in left) {
                        if (stop() || regionWorkBusy()) break
                        when (item.whole) {
                            app.vela.ui.AutoUpdate.Step.WAIT_FOR_WIFI -> owedNow = true
                            app.vela.ui.AutoUpdate.Step.WHOLE -> {
                                // The phone may have left Wi-Fi while the patches ran.
                                if (!updates.allowedNow(appContext).whole) { owedNow = true; continue }
                                val free = app.vela.offline.StorageLocation.root(appContext).usableSpace
                                if (!auto.hasRoom(free, item.needMb)) {
                                    note("${item.key}: not enough free space for ${"%.0f".format(item.needMb)} MB")
                                    continue
                                }
                                val ok = item.download()
                                updates.recordWhole(appContext, item.key, item.rev, ok, System.currentTimeMillis())
                                note("${item.key}: whole file ${if (ok) "done" else "FAILED"}")
                            }
                            else -> Unit
                        }
                    }
                } finally {
                    settingsPrefs.edit().putBoolean(KEY_AUTO_WHOLE_OWED, owedNow).apply()
                    refreshPlacesOverlays()
                    refreshBasemapArchive()
                    if (_state.value.routingRegions.isNotEmpty()) refreshRegionUpdates()
                }
                if (cells.isNotEmpty() && !stop()) {
                    note("${cells.size} cell(s) have a newer bake")
                    downloadCells(cells)
                }
            }
        }
    }

    /** Reflect the persisted route-bar flag into UI state (pref `route_bar`, default off - it is
     *  extra chrome on the nav screen, so it should be asked for, not imposed). */
    fun refreshRouteBar() =
        _state.update {
            it.copy(
                routeBarEnabled = app.vela.ui.RouteBarPref.on.value,
                routeBarHideEmpty = app.vela.ui.RouteBarPref.hideEmpty.value,
            )
        }

    fun refreshTripRecording() =
        _state.update {
            it.copy(
                tripRecordingEnabled = settingsPrefs.getBoolean("trip_recording_on", false),
                tripAutoClear = settingsPrefs.getBoolean(TRIP_AUTO_CLEAR, false),
                nameTripsOnSave = settingsPrefs.getBoolean("trip_name_on_save", false),
            )
        }

    /** Opt in/out of recording nav trips (GPS traces) for replay — strictly local,
     *  more invasive than diagnostics, so it's its own toggle. */
    /** Diagnostics > "Record a location test": every location fix as it came (GPS, Wi-Fi and cell),
     *  each step, and where the dot was put, for [minutes], into a trip of its own, so a walk or a
     *  room where the dot misbehaves can be replayed (TripLog `N` kinds `w` and `o`, `W`). Every test
     *  is a new trip, left out of the list until it stops. Not during a drive, and a drive that
     *  starts ends it first ([NavController.Host.endLocationTest]): the two never share a trip. */
    fun startLocationTest(minutes: Int) {
        if (_state.value.locationTestOn || _state.value.navigating || navSession.state.value.navigating) return
        val now = System.currentTimeMillis()
        locationTestTrip = tripStore.startTrip(appContext.getString(R.string.diag_location_test_name), null, now) ?: return
        tripStore.note("K", "location test: " + (if (app.vela.core.location.GuidanceFix.rawWhen()) "FreeFused off" else "FreeFused on") +
            ", $minutes min, build ${app.vela.BuildConfig.VERSION_CODE}")
        val ends = now + minutes * 60_000L
        _state.update { it.copy(locationTestOn = true, locationTestEndsAt = ends) }
        // The wall clock, checked every second: a delay counts uptime, which stops while the phone sleeps.
        locationTestJob?.cancel()
        locationTestJob = viewModelScope.launch {
            while (System.currentTimeMillis() < ends) delay(1_000)
            stopLocationTest()
        }
    }

    fun stopLocationTest() = endLocationTest(forDrive = false)

    /** Stop the location test and close its own trip, never a drive's. [forDrive]: a drive is
     *  starting, which the trip's notes say. */
    private fun endLocationTest(forDrive: Boolean) {
        locationTestJob?.cancel()
        locationTestJob = null
        if (!_state.value.locationTestOn) return
        _state.update { it.copy(locationTestOn = false, locationTestEndsAt = 0L) }
        val id = locationTestTrip
        locationTestTrip = null
        if (id != null && tripStore.activeId == id) {
            if (forDrive) tripStore.note("K", "location test: stopped, a drive started")
            tripStore.finishTrip(minFixes = 0)
        }
    }

    private var locationTestJob: kotlinx.coroutines.Job? = null
    /** The running location test's trip id ([startLocationTest]). */
    private var locationTestTrip: String? = null

    fun setTripRecording(on: Boolean) {
        settingsPrefs.edit().putBoolean("trip_recording_on", on).apply()
        _state.update { it.copy(tripRecordingEnabled = on) }
    }

    /** "Delete drives after 30 days" (the first-run card, Settings > Diagnostics). Turning it on
     *  clears the old drives at once; after that at every launch and every drive's start. */
    fun setTripAutoClear(on: Boolean) {
        settingsPrefs.edit().putBoolean(TRIP_AUTO_CLEAR, on).apply()
        _state.update { it.copy(tripAutoClear = on) }
        if (on) pruneOldTrips()
    }

    /** Drops the saved drives past their days when the setting is on (off the main thread). Called
     *  from the constructor too, before [settingsPrefs] is assigned, so it opens the file itself. */
    fun pruneOldTrips() {
        val prefs = appContext.getSharedPreferences("vela_settings", android.content.Context.MODE_PRIVATE)
        if (!prefs.getBoolean(TRIP_AUTO_CLEAR, false)) return
        viewModelScope.launch(Dispatchers.IO) {
            val n = tripStore.pruneExpired()
            if (n > 0) android.util.Log.i("VelaTrips", "deleted $n drive(s) past ${app.vela.core.replay.TripRetention.KEEP_DAYS} days")
        }
    }

    /** The saved trips, less a location test still recording. */
    fun recordedTrips(): List<app.vela.replay.TripMeta> {
        val testing = if (_state.value.locationTestOn) tripStore.activeId else null
        return tripStore.list().filter { it.id != testing }
    }
    fun deleteTrip(id: String) = tripStore.delete(id)

    /** Rename a saved trip. Returns false when the file could not be rewritten, so the caller
     *  can say so rather than silently showing the old name again. */
    fun renameTrip(id: String, label: String): Boolean = tripStore.rename(id, label)

    /** Whether to ask for a name each time a recorded drive is saved (pref `trip_name_on_save`).
     *  Off by default: a prompt after every drive is the wrong default for someone recording
     *  continuously, and the trips list can rename after the fact either way. */
    fun nameTripsOnSave(): Boolean = settingsPrefs.getBoolean("trip_name_on_save", false)

    fun setNameTripsOnSave(on: Boolean) {
        settingsPrefs.edit().putBoolean("trip_name_on_save", on).apply()
        _state.update { it.copy(nameTripsOnSave = on) }
    }

    /** Dismiss the name-this-trip prompt, keeping whatever the trip was auto-named. */
    fun dismissTripNaming() = _state.update { it.copy(tripToName = null) }

    /** Apply the name from the prompt, then dismiss it. */
    fun nameRecordedTrip(id: String, label: String) {
        tripStore.rename(id, label)
        dismissTripNaming()
    }

    /** Replay a recorded trip's GPS trace through the live pipeline (camera + dot +
     *  nav loop), at 3× so it's quick. Auto-routes to the trip's destination and starts
     *  turn-by-turn so the drive replays exactly as it did (best-effort; the trace still
     *  plays if routing fails), tearing that nav back down when the replay ends. */
    fun replayTrip(meta: app.vela.replay.TripMeta) = nav.replayTrip(meta)
    fun stopReplay() = nav.stopReplay()
    fun setReplaySpeed(x: Float) = _state.update { it.copy(replaySpeed = x, replayPaused = false) }
    fun setReplayPaused(p: Boolean) = _state.update { it.copy(replayPaused = p) }
    fun seekReplay(fraction: Float) = nav.seekReplay(fraction)

    /** A share intent for the recorded debug session, or null if nothing's logged
     *  yet (Settings then shows a "nothing recorded" hint). */
    fun diagShareIntent(): android.content.Intent? = diagExporter.buildShareIntent()

    /** A share/save intent for the saved-places list as a portable JSON file (via the
     *  same FileProvider as the diag export), or null when nothing is saved. */
    fun exportSavedIntent(): android.content.Intent? {
        val places = savedStore.saved()
        if (places.isEmpty()) return null
        return runCatching {
            val dir = java.io.File(appContext.cacheDir, "export").apply { mkdirs() }
            val file = java.io.File(dir, "vela-saved-places.json")
            file.writeText(savedStore.exportJson())
            val uri = androidx.core.content.FileProvider.getUriForFile(
                appContext, "${appContext.packageName}.fileprovider", file,
            )
            val send = android.content.Intent(android.content.Intent.ACTION_SEND).apply {
                type = "application/json"
                putExtra(android.content.Intent.EXTRA_STREAM, uri)
                putExtra(android.content.Intent.EXTRA_SUBJECT, appContext.getString(R.string.mapvm_export_saved_subject, places.size))
                addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            android.content.Intent.createChooser(send, appContext.getString(R.string.mapvm_export_saved_chooser))
                .apply { addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK) }
        }.getOrNull()
    }

    /** A share/save intent for ALL user lists as a portable JSON file, or null when there
     *  are none. Same FileProvider path as the saved-places export. */
    fun exportListsIntent(): android.content.Intent? {
        val lists = listStore.lists()
        if (lists.isEmpty()) return null
        return runCatching {
            val dir = java.io.File(appContext.cacheDir, "export").apply { mkdirs() }
            val file = java.io.File(dir, "vela-lists.json")
            file.writeText(listStore.exportJson())
            val uri = androidx.core.content.FileProvider.getUriForFile(
                appContext, "${appContext.packageName}.fileprovider", file,
            )
            val send = android.content.Intent(android.content.Intent.ACTION_SEND).apply {
                type = "application/json"
                putExtra(android.content.Intent.EXTRA_STREAM, uri)
                putExtra(android.content.Intent.EXTRA_SUBJECT, appContext.getString(R.string.mapvm_export_lists_subject, lists.size))
                addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            android.content.Intent.createChooser(send, appContext.getString(R.string.mapvm_export_lists_chooser))
                .apply { addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK) }
        }.getOrNull()
    }

    /** A share/save intent for ONE list, as the same JSON file the export of every list writes,
     *  so it imports back as that list; null when there is no such list. */
    fun exportListIntent(id: String): android.content.Intent? {
        val list = listStore.lists().firstOrNull { it.id == id } ?: return null
        val body = listStore.exportJson(id) ?: return null
        return runCatching {
            val dir = java.io.File(appContext.cacheDir, "export").apply { mkdirs() }
            val safe = list.name.replace(Regex("[^A-Za-z0-9 _-]"), "").trim().replace(' ', '-').take(40).ifEmpty { "list" }
            val file = java.io.File(dir, "vela-list-$safe.json")
            file.writeText(body)
            val uri = androidx.core.content.FileProvider.getUriForFile(
                appContext, "${appContext.packageName}.fileprovider", file,
            )
            val send = android.content.Intent(android.content.Intent.ACTION_SEND).apply {
                type = "application/json"
                putExtra(android.content.Intent.EXTRA_STREAM, uri)
                putExtra(android.content.Intent.EXTRA_SUBJECT, appContext.getString(R.string.mapvm_export_list_subject, list.name))
                addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            android.content.Intent.createChooser(send, appContext.getString(R.string.mapvm_export_list_chooser))
                .apply { addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK) }
        }.getOrNull()
    }

    /** Import lists from a picked file [uri]; returns how many lists were newly added. */
    suspend fun importListsFromUri(uri: android.net.Uri): app.vela.core.data.ImportResult {
        val json = runCatching {
            appContext.contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }
        }.getOrNull() ?: return app.vela.core.data.ImportResult.Unreadable
        if (app.vela.core.data.TakeoutCsv.isTakeoutCsv(json)) return importTakeoutCsv(json, listNameFor(uri))
        val res = listStore.importMerge(json)
        if (res is app.vela.core.data.ImportResult.Added) _state.update { it.copy(lists = listStore.lists()) }
        return res
    }

    /** Import saved places from a picked file [uri]. Reports WHICH outcome happened so the UI can
     *  tell "that is another app's file" from "you already have all of these" (issue #287). */
    suspend fun importSavedFromUri(uri: android.net.Uri): app.vela.core.data.ImportResult {
        val json = runCatching {
            appContext.contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }
        }.getOrNull() ?: return app.vela.core.data.ImportResult.Unreadable
        // A Takeout list CSV picked here goes where it belongs, a list (issue #761).
        if (app.vela.core.data.TakeoutCsv.isTakeoutCsv(json)) return importTakeoutCsv(json, listNameFor(uri))
        val res = savedStore.importMerge(json)
        if (res is app.vela.core.data.ImportResult.Added) _state.update { it.copy(saved = savedStore.saved()) }
        return res
    }

    /** The picked file's name without its extension: Takeout names each CSV after its list. */
    private fun listNameFor(uri: android.net.Uri): String {
        val display = runCatching {
            appContext.contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { c -> if (c.moveToFirst()) c.getString(0) else null }
        }.getOrNull() ?: uri.lastPathSegment
        return display?.substringBeforeLast('.')?.trim()?.takeIf { it.isNotBlank() } ?: appContext.getString(R.string.settings_takeout_list_default)
    }

    /** The Takeout import in flight. It runs in the download scope under the download service, so
     *  leaving Settings, or the app, does not lose it. */
    private var takeoutImport: kotlinx.coroutines.Deferred<app.vela.core.data.ImportResult.ListAdded>? = null
    private val takeoutLock = Any()
    private val takeoutCancel = java.util.concurrent.atomic.AtomicBoolean(false)

    /** Stops the Takeout import after the row in hand; what it found so far is kept. */
    fun cancelTakeoutImport() = takeoutCancel.set(true)

    /**
     * One of Google Takeout's per-list CSVs (issue #761) as a list named [name]. A row with a pin
     * link is kept as it is. A listing row carries only a feature id, so its title is searched
     * and the hit whose feature id matches is taken; with no feature id to match, a hit named
     * like the title. Rows that find nothing are counted, never guessed at. The list is made or
     * refreshed the way a shared list's save is (`importTarget`), so importing the same file
     * again replaces its places and keeps its name, icon and color.
     *
     * The lookups take minutes on a long list (a quarter hour for 2,000 rows), so they run one
     * import at a time in the download scope under the download service's foreground notice: a
     * caller that leaves the screen, or the app, neither loses nor stops them, and the outcome goes
     * to the status card as well as to the caller. Saved places settings shows the progress with
     * a Cancel ([cancelTakeoutImport]), which stops after the row in hand and keeps what was found. Listing rows are looked up [TakeoutDials.gapMs]
     * apart (default [TAKEOUT_LOOKUP_GAP_MS]), so a long list does not read as a bot; a pin row
     * waits for nothing.
     */
    private suspend fun importTakeoutCsv(text: String, name: String): app.vela.core.data.ImportResult {
        val rows = app.vela.core.data.TakeoutCsv.parse(text)
        // A Takeout list with no rows is one, and it makes no list.
        if (rows.isEmpty()) return app.vela.core.data.ImportResult.ListAdded(name, 0, 0, 0)
        val job = synchronized(takeoutLock) {
            takeoutImport?.takeIf { it.isActive }?.let { return app.vela.core.data.ImportResult.Busy }
            takeoutCancel.set(false)
            val label = appContext.getString(R.string.settings_takeout_notice, name)
            app.vela.download.DownloadWork.scope.async(Dispatchers.IO) {
                app.vela.download.DownloadService.begin(appContext, label)
                try {
                    importTakeoutRows(rows, name)
                } finally {
                    _state.update { it.copy(takeoutProgress = null) }
                    app.vela.download.DownloadService.end(appContext, label)
                }
            }.also { takeoutImport = it }
        }
        return job.await()
    }

    private suspend fun importTakeoutRows(rows: List<app.vela.core.data.TakeoutCsv.Row>, name: String): app.vela.core.data.ImportResult.ListAdded {
        val googleOff = app.vela.ui.GoogleFree.on.value
        // Biased where the user is, as a typed search is; a specific name is found anywhere, and
        // the feature id decides.
        val near = _state.value.myLocation ?: _state.value.center
        val places = ArrayList<app.vela.core.model.ListPlace>()
        var missed = 0
        var needGoogle = 0
        var lookups = 0
        // Saved as it goes, so an import Android stops part way keeps what it found, and the
        // same file imported again skips the rows it already matched (issue #761).
        val (existing, listId) = app.vela.core.data.importTarget(listStore.lists(), name, "takeout:$name")
        val previous = existing?.places.orEmpty()
        val known = app.vela.core.data.TakeoutCsv.keyed(previous)
        // Read again at every save, so a rename or a new icon made while it runs is kept.
        fun save(all: List<app.vela.core.model.ListPlace>) {
            val current = listStore.lists().firstOrNull { it.id == listId }
            val list = current?.copy(places = all) ?: app.vela.core.model.PlaceList(id = listId, name = name, icon = "bookmark", places = all)
            val lists = if (current != null) listStore.update(list) else listStore.create(list)
            _state.update { it.copy(lists = lists) }
        }
        var nextSave = TAKEOUT_SAVE_EVERY
        var stopped = false
        for ((i, row) in rows.withIndex()) {
            if (takeoutCancel.get()) { stopped = true; break }
            _state.update { it.copy(takeoutProgress = i to rows.size) }
            if (i % 5 == 0) withContext(Dispatchers.Main) { flashStatus(appContext.getString(R.string.settings_takeout_progress, i + 1, rows.size), 60_000L) }
            val link = app.vela.core.data.TakeoutCsv.readLink(row.url)
            val title = row.title.ifBlank { link?.name ?: "" }
            val note = listOfNotNull(row.note, row.comment).joinToString("\n").ifBlank { null }
            val la = link?.lat
            val ln = link?.lng
            val reuse = link?.featureKey?.let { known[it] }
            when {
                link != null && la != null && ln != null -> places += app.vela.core.model.ListPlace(
                    id = "imp:%.5f,%.5f".format(java.util.Locale.US, la, ln),
                    name = title.ifBlank { "%.4f, %.4f".format(java.util.Locale.US, la, ln) }.take(120),
                    lat = la, lng = ln, note = note, featureId = link.featureId,
                )
                reuse != null -> places += reuse.copy(note = note)
                title.isBlank() -> missed++
                googleOff -> needGoogle++
                else -> {
                    val key = link?.featureKey
                    if (lookups++ > 0) delay(TakeoutDials.gapMs())
                    // A feature id's first half is an S2 cell, so a listing row says roughly
                    // where its place is: the search is biased there, which is what finds one
                    // branch of a chain in a list made on a trip.
                    val hits = runCatching { dataSource.search(title, near = link?.cellCenter() ?: near) }.getOrNull()?.places.orEmpty()
                    // A list made on a trip is far from here: a keyed row the biased search missed
                    // gets one unbiased search, matched on the key alone.
                    val wide = if (key != null && app.vela.core.data.TakeoutCsv.byKey(hits, key) == null) {
                        lookups++
                        delay(TakeoutDials.gapMs())
                        runCatching { dataSource.search(title, near = null) }.getOrNull()?.places.orEmpty()
                    } else emptyList()
                    val hit = app.vela.core.data.TakeoutCsv.pick(hits, wide, key, title)
                    if (hit != null) places += app.vela.core.model.ListPlace.of(hit).copy(note = note) else missed++
                }
            }
            if (lookups >= nextSave && places.isNotEmpty()) {
                save(app.vela.core.data.TakeoutCsv.partial(places, previous))
                nextSave = lookups + TAKEOUT_SAVE_EVERY
            }
        }
        // Stopped part way, the places it did not reach are kept from the list as it was.
        if (places.isNotEmpty()) save(if (stopped) app.vela.core.data.TakeoutCsv.partial(places, previous) else places)
        val result = app.vela.core.data.ImportResult.ListAdded(name, places.size, missed, needGoogle, stopped)
        withContext(Dispatchers.Main) { flashStatus(takeoutOutcome(result), 6_000L) }
        return result
    }

    /** What a finished Takeout import says, on the status card and in the toast. */
    fun takeoutOutcome(r: app.vela.core.data.ImportResult.ListAdded): String {
        val res = appContext.resources
        if (r.stopped) return res.getQuantityString(R.plurals.settings_takeout_stopped, r.added, r.added, r.name)
        if (r.added == 0 && r.missed == 0 && r.needGoogle > 0) {
            return res.getQuantityString(R.plurals.settings_takeout_need_google_none, r.needGoogle, r.needGoogle, r.name)
        }
        val made = when {
            r.added == 0 -> appContext.getString(R.string.settings_takeout_imported_none, r.name)
            r.missed == 0 -> res.getQuantityString(R.plurals.settings_takeout_imported, r.added, r.added, r.name)
            else -> res.getQuantityString(R.plurals.settings_takeout_imported_missed, r.added, r.added, r.name, r.missed)
        }
        return if (r.needGoogle > 0) made + " " + res.getQuantityString(R.plurals.settings_takeout_need_google, r.needGoogle, r.needGoogle) else made
    }

    /**
     * Trim every trip in a multi-select share at ONE radius, in the order given. A null entry is
     * a trip that could not be read or trimmed to nothing; it is left out of the share, never
     * sent raw. Reads and rewrites whole files, so call it off the main thread.
     */
    fun scrubTripsForSharing(
        metas: List<app.vela.replay.TripMeta>,
        radiusM: Double,
    ): List<app.vela.core.replay.TripScrub.Report?> = metas.map { scrubTripForSharing(it, radiusM) }

    /** Whether Settings > Diagnostics > "Redact places in exports" is on. Trip shares then start on
     *  the widest trim ([app.vela.core.replay.TripScrub.defaultRadius]). */
    fun redactExports(): Boolean = settingsPrefs.getBoolean(app.vela.diag.DiagExporter.REDACT_PREF, false)

    /**
     * Share SEVERAL trips at once as ONE zip file.
     *
     * [reports] are the already-trimmed trips from [scrubTripsForSharing], index-aligned with
     * [metas]; nulls are skipped. One file instead of ACTION_SEND_MULTIPLE because several
     * attachments did not arrive in every messenger (Signal, user report). The zip is named by the
     * export's local date and time, each entry by its drive's, never by a label or destination.
     * Returns null when nothing is left to send. Writes a file, so call it off the main thread.
     */
    fun shareTripsZipIntent(
        metas: List<app.vela.replay.TripMeta>,
        reports: List<app.vela.core.replay.TripScrub.Report?>,
    ): android.content.Intent? {
        val kept = metas.zip(reports).mapNotNull { (m, r) -> r?.let { m to it } }
        if (kept.isEmpty()) return null
        return runCatching {
            val names = app.vela.core.replay.TripShareBatch.entryNames(kept.map { tripStamp(it.first.startedAt) })
            val dir = java.io.File(appContext.cacheDir, "export").apply { mkdirs() }
            val file = java.io.File(dir, "vela-trips-${tripStamp(System.currentTimeMillis())}.zip")
            // Each trip's nav trace goes beside it, trimmed to the frames of the kept fixes.
            val entries = names.zip(kept).flatMap { (name, k) ->
                val trace = app.vela.diag.NavTrace.tripTrace(appContext, k.first.id)?.let {
                    app.vela.core.replay.TripNavTrace.trim(it, k.first.startedAt, k.second.keptFixTimes)
                }
                listOfNotNull(name to k.second.csv, trace?.let { app.vela.core.replay.TripShareBatch.traceName(name) to it })
            }
            app.vela.core.replay.TripShareBatch.writeZip(entries, file.outputStream())
            val uri = androidx.core.content.FileProvider.getUriForFile(
                appContext, "${appContext.packageName}.fileprovider", file,
            )
            val send = android.content.Intent(android.content.Intent.ACTION_SEND).apply {
                type = app.vela.core.replay.TripShareBatch.MIME
                putExtra(android.content.Intent.EXTRA_STREAM, uri)
                putExtra(
                    android.content.Intent.EXTRA_SUBJECT,
                    appContext.getString(R.string.mapvm_export_trips_subject, kept.size, kept.sumOf { it.second.fixesAfter }),
                )
                addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            android.content.Intent.createChooser(send, appContext.getString(R.string.mapvm_share_trip_chooser))
                .apply { addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK) }
        }.getOrNull()
    }

    /** The picked trips' full traces, untrimmed, as one zip: each entry named as [tripFullFileName]
     *  names a single one, with the trip's nav trace beside it when it has one. Reads files, so call
     *  it off the main thread. Null when none can be read; else the entries, trips and fixes. */
    private fun fullTripsZip(metas: List<app.vela.replay.TripMeta>): Triple<List<Pair<String, String>>, Int, Int>? {
        val kept = metas.mapNotNull { m -> tripStore.rawCsv(m.id)?.let { m to it } }
        if (kept.isEmpty()) return null
        val names = app.vela.core.replay.TripShareBatch.entryNames(kept.map { tripStamp(it.first.startedAt) })
            .map { it.removeSuffix(".csv") + "-full.csv" }
        val entries = names.zip(kept).flatMap { (name, k) ->
            val trace = app.vela.diag.NavTrace.tripTrace(appContext, k.first.id)
            listOfNotNull(name to k.second, trace?.let { app.vela.core.replay.TripShareBatch.traceName(name) to it })
        }
        return Triple(entries, kept.size, kept.sumOf { it.first.fixCount })
    }

    /** Share the picked trips' full traces as one zip ([fullTripsZip]). */
    fun shareFullTripsZipIntent(metas: List<app.vela.replay.TripMeta>): android.content.Intent? {
        val (entries, trips, fixes) = fullTripsZip(metas) ?: return null
        return runCatching {
            val dir = java.io.File(appContext.cacheDir, "export").apply { mkdirs() }
            val file = java.io.File(dir, "vela-trips-${tripStamp(System.currentTimeMillis())}-full.zip")
            app.vela.core.replay.TripShareBatch.writeZip(entries, file.outputStream())
            val uri = androidx.core.content.FileProvider.getUriForFile(
                appContext, "${appContext.packageName}.fileprovider", file,
            )
            val send = android.content.Intent(android.content.Intent.ACTION_SEND).apply {
                type = app.vela.core.replay.TripShareBatch.MIME
                putExtra(android.content.Intent.EXTRA_STREAM, uri)
                putExtra(android.content.Intent.EXTRA_SUBJECT, appContext.getString(R.string.mapvm_export_trips_subject, trips, fixes))
                addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            android.content.Intent.createChooser(send, appContext.getString(R.string.mapvm_share_trip_chooser))
                .apply { addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK) }
        }.getOrNull()
    }

    /** Write the picked trips' full traces as one zip into [uri], a file the user picked with the
     *  system's save dialog. Nothing is sent anywhere. Call off the main thread. */
    fun saveTripsTo(metas: List<app.vela.replay.TripMeta>, uri: android.net.Uri): Boolean {
        val (entries, _, _) = fullTripsZip(metas) ?: return false
        return runCatching {
            appContext.contentResolver.openOutputStream(uri, "wt")?.use { app.vela.core.replay.TripShareBatch.writeZip(entries, it); true } ?: false
        }.getOrDefault(false)
    }

    /** The file name the picked trips' full traces are saved under. */
    fun tripsFullFileName(): String = "vela-trips-${tripStamp(System.currentTimeMillis())}-full.zip"

    /** The file name a trip's full trace is shared and saved under. */
    fun tripFullFileName(meta: app.vela.replay.TripMeta): String = "vela-trip-${tripStamp(meta.startedAt)}-full.csv"

    /** Write a trip's full trace into [uri], a file the user picked with the system's save
     *  dialog (Downloads, say): the phone keeps it, nothing is sent anywhere. False when the
     *  trip cannot be read or the file cannot be written. Call off the main thread. */
    fun saveTripTo(meta: app.vela.replay.TripMeta, uri: android.net.Uri): Boolean {
        val csv = tripStore.rawCsv(meta.id) ?: return false
        return runCatching {
            appContext.contentResolver.openOutputStream(uri, "wt")?.use { it.write(csv.toByteArray()) } != null
        }.getOrDefault(false)
    }

    fun exportTripIntent(meta: app.vela.replay.TripMeta): android.content.Intent? {
        val csv = tripStore.rawCsv(meta.id) ?: return null
        return runCatching {
            val dir = java.io.File(appContext.cacheDir, "export").apply { mkdirs() }
            val file = java.io.File(dir, tripFullFileName(meta))
            file.writeText(csv)
            val uri = androidx.core.content.FileProvider.getUriForFile(
                appContext, "${appContext.packageName}.fileprovider", file,
            )
            val send = android.content.Intent(android.content.Intent.ACTION_SEND).apply {
                type = "text/csv"
                putExtra(android.content.Intent.EXTRA_STREAM, uri)
                putExtra(android.content.Intent.EXTRA_SUBJECT, appContext.getString(R.string.mapvm_export_trip_subject, meta.label, meta.fixCount))
                addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            android.content.Intent.createChooser(send, appContext.getString(R.string.mapvm_share_trip_chooser))
                .apply { addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK) }
        }.getOrNull()
    }

    /**
     * Scrub a recorded trip for publication — trim the private ends off, see [TripScrub]. Returns
     * what the scrub did (including the CSV) so the UI can show it BEFORE anything leaves the
     * device, or null when the trip can't be read or is shorter than one trim zone.
     *
     * Home and Work are added as trim zones automatically when they're set: a drive that merely
     * PASSES one of them leaks it just as thoroughly as one that starts there, and they're the two
     * places most worth protecting.
     */
    /** "2026-09-13-1432": the local date and time a drive started, for export file names. */
    fun tripStamp(startedAt: Long): String =
        java.text.SimpleDateFormat("yyyy-MM-dd-HHmm", java.util.Locale.US).format(java.util.Date(startedAt))

    fun scrubTripForSharing(
        meta: app.vela.replay.TripMeta,
        radiusM: Double = app.vela.core.replay.TripScrub.DEFAULT_RADIUS_M,
    ): app.vela.core.replay.TripScrub.Report? {
        val csv = tripStore.rawCsv(meta.id) ?: return null
        val zones = listOfNotNull(
            shortcutStore.get(ShortcutKind.HOME)?.location,
            shortcutStore.get(ShortcutKind.WORK)?.location,
        )
        return runCatching {
            app.vela.core.replay.TripScrub.scrub(csv, radiusM = radiusM, extraZones = zones)
        }.getOrNull()
    }

    /**
     * A share intent for an already-scrubbed trip. Deliberately separate from [exportTripIntent]:
     * the filename and the subject line of that one both carry the trip's LABEL and id, and the
     * label is the destination's own name (trips are named after where they went) while the id is
     * its start timestamp. Sharing a scrubbed body under a filename that names the address would
     * defeat the whole thing.
     */
    fun shareScrubbedTripIntent(report: app.vela.core.replay.TripScrub.Report, startedAt: Long? = null): android.content.Intent? =
        runCatching {
            val dir = java.io.File(appContext.cacheDir, "export").apply { mkdirs() }
            // Named by the drive's date and time (user 2026-09-13: "vela-trip-shared.csv" says
            // nothing), never by its label or destination, which the scrub removed from the body.
            val file = java.io.File(dir, "vela-trip-${startedAt?.let { tripStamp(it) } ?: "shared"}.csv")
            file.writeText(report.csv)
            val uri = androidx.core.content.FileProvider.getUriForFile(
                appContext, "${appContext.packageName}.fileprovider", file,
            )
            val send = android.content.Intent(android.content.Intent.ACTION_SEND).apply {
                type = "text/csv"
                putExtra(android.content.Intent.EXTRA_STREAM, uri)
                putExtra(
                    android.content.Intent.EXTRA_SUBJECT,
                    appContext.getString(R.string.mapvm_export_trip_scrubbed_subject, report.fixesAfter),
                )
                addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            android.content.Intent.createChooser(send, appContext.getString(R.string.mapvm_share_trip_chooser))
                .apply { addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK) }
        }.getOrNull()

    /** Dismiss the arrival summary and return to a clean map (drops the finished
     *  route + selection). */
    fun finishNav() = nav.finishNav()
    /** Show or hide the route bar (pref `route_bar`). */
    fun setRouteBar(on: Boolean) = nav.setRouteBar(on)
    fun setRouteBarHideEmpty(on: Boolean) = nav.setRouteBarHideEmpty(on)
    fun resumeNav() = nav.resumeNav()
    fun dismissResume() = nav.dismissResume()
    /** [byTimer]: the card's countdown answered, not a tap (the trip file says which). */
    fun acceptFasterRoute(byTimer: Boolean = false) = nav.acceptFasterRoute(byTimer)
    fun dismissFasterRoute(byTimer: Boolean = false) = nav.dismissFasterRoute(byTimer)

    fun setStyle(style: MapStyle) =
        _state.update { it.copy(styleUri = style.uri, styleName = style.label) }

    fun voiceEngines(): List<VoiceEngine> = voice.availableEngines()

    /** The in-process synth backing a Vela neural engine id (else null for a system TTS engine). */
    private fun neuralSynthFor(engineId: String?): PiperSynth? =
        if (engineId == VelaPiper.ENGINE_ID) piperSynth else null
    private fun velaLabel(engineId: String): String? =
        if (engineId == VelaPiper.ENGINE_ID) VelaPiper.LABEL else null

    fun setVoiceEngine(e: VoiceEngine) {
        neuralSynthFor(e.packageName)?.let { voice.neural = it; it.warmUp() } // point VoiceGuide at the right synth
        voice.init(e.packageName) // re-init now so the pick applies + a test plays through it
        settingsPrefs.edit().putString("voice_engine", e.packageName).apply() // survive restart
        _state.update { it.copy(selectedEngine = e) }
    }

    fun testVoice() = voice.test()

    /** Whether a Vela neural voice model is downloaded + usable. */
    fun neuralVoiceInstalled(): Boolean = VelaPiper.isReady(appContext)
    fun piperInstalled(): Boolean = VelaPiper.isReady(appContext)

    /** Voice playground: speak arbitrary text through the currently-selected voice. Bypasses the
     *  spoken-directions mute - tapping Speak IS the request for sound. */
    fun speakText(text: String) {
        val t = text.trim()
        if (t.isNotEmpty()) voice.speak(t, interrupt = true, ignoreMute = true)
    }

    /** Speakers in the SELECTED Vela voice (from the catalog, so it's correct synchronously the instant
     *  you switch — the live-loaded [PiperSynth.numSpeakers] lags a background reload). 1 for single-
     *  speaker voices; the variant picker only shows when this is > 1. */
    fun voiceSpeakerCount(): Int =
        _state.value.selectedVoiceId?.let { PiperCatalog.byId(it)?.numSpeakers }
            ?: piperSynth.numSpeakers

    /** The saved (or seeded) speaker index for [id]'s per-voice key — matches [PiperSynth.speakerId].
     *  Reads prefs straight from [appContext] (not the `settingsPrefs` property) so it's safe to call
     *  from `init`, before that property's initializer has run. */
    private fun savedSpeakerFor(id: String?): Int {
        if (id == null) return 0
        val prefs = appContext.getSharedPreferences("vela_settings", Context.MODE_PRIVATE)
        val seed = if (id == VelaPiper.LEGACY_ID) calibration.current().defaultVoiceSpeaker else 0
        val max = PiperCatalog.byId(id)?.numSpeakers ?: 0
        val n = prefs.getInt(VelaPiper.speakerKey(id), seed)
        return if (max > 0) n.coerceIn(0, max - 1) else n.coerceAtLeast(0)
    }

    /** Step the multi-speaker Vela voice by [delta], persist it, and speak a sample so it's heard. */
    fun stepSpeaker(delta: Int) = setSpeaker(_state.value.voiceSpeaker + delta)

    /** Jump the multi-speaker Vela voice straight to speaker [n] (clamped to the model's range),
     *  persist it PER VOICE, and speak a sample. Lets the user type a variant number instead of stepping. */
    fun setSpeaker(n: Int) {
        val id = _state.value.selectedVoiceId ?: return // no voice installed → nothing to set
        val max = voiceSpeakerCount()
        val clamped = if (max > 0) n.coerceIn(0, max - 1) else n.coerceAtLeast(0)
        settingsPrefs.edit().putInt(VelaPiper.speakerKey(id), clamped).apply()
        _state.update { it.copy(voiceSpeaker = clamped) }
        voice.speak(appContext.getString(R.string.mapvm_voice_sample), interrupt = true)
    }

    /** Adjust the spoken-directions speed by [delta] (clamped 0.5–2.0×), persist, apply, and preview. */
    /** Guidance volume tier (issue #245): persisted multiplier the neural voice applies to its
     *  own PCM (boost possible) and the system TTS takes capped at 1.0 (Android can only
     *  attenuate). Auditions the nav sample so the change is heard immediately. The drive's
     *  options pass [interrupt] false, so the sample waits behind a direction being spoken. */
    fun setVoiceVolume(v: Float, interrupt: Boolean = true) {
        val vol = v.coerceIn(0.2f, 3.0f)
        settingsPrefs.edit().putFloat("voice_volume", vol).apply()
        voice.setVolume(vol)
        voice.speak(appContext.getString(R.string.mapvm_voice_sample), interrupt = interrupt)
    }

    fun setVoiceSpeed(delta: Float) {
        var s = (_state.value.voiceSpeed + delta).coerceIn(0.5f, 2.0f)
        s = Math.round(s * 20f) / 20f // snap to 0.05 so it can't drift off exactly 1.00
        settingsPrefs.edit().putFloat("voice_speed", s).apply()
        voice.setRate(s) // AOSP engine; the neural voice reads the voice_speed pref per utterance
        _state.update { it.copy(voiceSpeed = s) }
        voice.speak(appContext.getString(R.string.mapvm_voice_sample), interrupt = true)
    }

    // ---- Voice library (the in-app Piper voice browser) --------------------------------------------

    /** The browsable catalog of downloadable Piper voices. */
    fun voiceCatalog(): List<PiperVoice> = PiperCatalog.ALL

    /** Re-derive installed voices + the active selection + its speaker from disk (after any change). */
    private fun refreshInstalledVoices() {
        val active = VelaPiper.effectiveVoiceId(appContext)
        _state.update {
            it.copy(
                installedVoiceIds = VelaPiper.installedVoiceIds(appContext).toSet(),
                selectedVoiceId = active,
                voiceSpeaker = savedSpeakerFor(active),
            )
        }
    }

    /** Download one catalog voice into its own subdir. One-at-a-time (the installer uses fixed temp
     *  paths). Auto-activates the neural engine + selects the voice ONLY when it's the first voice ever
     *  installed (so a user auditioning extra voices, or deliberately on a system TTS engine, isn't
     *  hijacked off their current voice). */
    fun downloadVoice(id: String) {
        if (_state.value.voiceDownloadingId != null) return // serialize
        val v = PiperCatalog.byId(id) ?: return
        // Cheap disk pre-flight (models are 67–131 MB) — fail early with a clear message, not late.
        if (appContext.filesDir.usableSpace < v.sizeBytes * 13 / 10) {
            showStatus(appContext.getString(R.string.mapvm_not_enough_space, v.displayName, v.sizeMb))
            return
        }
        val firstEver = VelaPiper.installedVoiceIds(appContext).isEmpty()
        voiceCancel.set(false)
        _state.update { it.copy(voiceDownloadingId = id, voiceDownloadPct = 0f, voiceInstalling = false) }
        downloadLaunch(v.displayName) {
            val ok = kokoroInstaller.download(
                PiperCatalog.downloadUrl(id), VelaPiper.modelDirFor(appContext, id), v.sizeBytes,
                onExtracting = { _state.update { if (it.voiceDownloadingId == id) it.copy(voiceInstalling = true) else it } },
                active = { !voiceCancel.get() },
            ) { p -> _state.update { if (it.voiceDownloadingId == id) it.copy(voiceDownloadPct = p) else it } }
            // Clear the downloading state + refresh the installed set in ONE update (no "Download"
            // flicker between finishing and appearing installed).
            _state.update {
                it.copy(
                    voiceDownloadingId = null, voiceDownloadPct = null, voiceInstalling = false,
                    installedVoiceIds = VelaPiper.installedVoiceIds(appContext).toSet(),
                    selectedVoiceId = VelaPiper.effectiveVoiceId(appContext),
                )
            }
            if (ok && VelaPiper.isVoiceReady(appContext, id)) {
                if (firstEver) selectVoice(id, audition = false) else flashStatus(appContext.getString(R.string.mapvm_voice_downloaded, v.displayName))
            } else if (!voiceCancel.get()) { // a user cancel is not a failure - stay quiet
                showStatus(appContext.getString(R.string.mapvm_voice_download_failed, v.displayName))
            }
        }
    }

    // ---- On-device voice search (tier-1 ASR: Whisper / SenseVoice / Moonshine) ----

    /** Reflect which engines are on disk + which is active (Settings picker shows Download/Remove/Use). */
    fun refreshAsr() {
        _state.update {
            it.copy(
                asrInstalledIds = app.vela.voice.AsrEngine.installed(appContext).map { e -> e.id }.toSet(),
                asrActiveId = app.vela.voice.AsrEngine.active(appContext).id,
            )
        }
        // "Load voice search at startup" (Settings > Performance): the earlier behavior, kept as a
        // choice and on by default only on roomy phones.
        if (app.vela.ui.SpeechPreload.on.value) warmAsrForSearch()
    }

    /** Pre-build the recognizer when the user REACHES for search (the search box gains focus), not
     *  at launch (2026-09-22): the model is ~290 MB of native memory for two minutes on the chance
     *  of a mic tap, and at launch it stacked with the web view warm-up into a full swap on the 4a.
     *  Focus comes a second or two before a spoken query, which is most of the load; a mic tapped
     *  straight from the bare map shows the "Getting ready" beat instead. */
    fun warmAsrForSearch() {
        if (app.vela.ui.VoiceSearch.enabled.value &&
            app.vela.ui.VoiceSearch.engine.value != app.vela.ui.VoiceSearch.Engine.SYSTEM
        ) {
            asrRecognizer.warmUp()
        }
    }

    /** Download the DEFAULT (Whisper) engine - the one-tap "install voice search" offer on the map. */
    fun downloadAsrModel() = downloadAsrEngine(app.vela.voice.AsrEngine.DEFAULT)

    /** Download a specific voice-search engine, reusing the neural-voice installer + its no-call-timeout
     *  client (the shared 12 s cap would abort a download this size). The FIRST engine installed becomes
     *  active automatically; later ones are downloaded but not auto-selected (the user picks in Settings). */
    fun downloadAsrEngine(engine: app.vela.voice.AsrEngine) {
        if (_state.value.asrDownloadPct != null) return // serialize: one engine at a time
        val bytes = engine.sizeMb.toLong() * 1024 * 1024
        if (appContext.filesDir.usableSpace < bytes * 13 / 10) {
            showStatus(appContext.getString(R.string.mapvm_not_enough_space, appContext.getString(R.string.settings_voice_search_model), engine.sizeMb))
            return
        }
        val hadNone = app.vela.voice.AsrEngine.installed(appContext).isEmpty()
        asrRecognizer.clearQuarantine(engine) // a fresh download replaces whatever was quarantined
        asrCancel.set(false)
        _state.update { it.copy(asrDownloadPct = 0f, asrInstalling = false, asrDownloadingId = engine.id) }
        downloadLaunch(engine.displayName) {
            val ok = kokoroInstaller.download(
                engine.url, engine.dir(appContext), bytes,
                onExtracting = { _state.update { it.copy(asrInstalling = true) } },
                active = { !asrCancel.get() },
            ) { p -> _state.update { it.copy(asrDownloadPct = p) } }
            // A fresh install with nothing selected yet becomes the active engine, so voice search
            // works right after the very first download with no extra "pick one" step.
            if (ok && engine.isInstalled(appContext) && hadNone) {
                app.vela.voice.AsrEngine.setActive(appContext, engine)
            }
            _state.update { it.copy(asrDownloadPct = null, asrInstalling = false, asrDownloadingId = null) }
            refreshAsr()
            if (ok && engine.isInstalled(appContext)) {
                asrRecognizer.warmUp() // a fresh install should listen immediately on first tap
                flashStatus(appContext.getString(R.string.mapvm_asr_ready))
            } else {
                showStatus(appContext.getString(R.string.mapvm_asr_download_failed))
            }
        }
    }

    /** Make an already-installed engine the active one and warm it, so the next mic tap uses it. */
    fun selectAsrEngine(engine: app.vela.voice.AsrEngine) {
        if (!engine.isInstalled(appContext)) return
        app.vela.voice.AsrEngine.setActive(appContext, engine)
        refreshAsr()
        asrRecognizer.warmUp()
    }

    /** Remove a downloaded engine's files. If it was active, [AsrEngine.active] falls back to another
     *  installed engine (or the default), so the mic keeps working when possible. */
    fun deleteAsrEngine(engine: app.vela.voice.AsrEngine) {
        // Free the loaded model BEFORE removing its files. Deleting the directory alone left the
        // native recognizer resident for the rest of the process (~267 MB measured on the fork),
        // so Remove reclaimed disk but no memory at all (ported from vela-dpad, 2026-07-23).
        asrRecognizer.release()
        engine.dir(appContext).deleteRecursively()
        refreshAsr()
        if (app.vela.voice.AsrEngine.anyInstalled(appContext)) asrRecognizer.warmUp()
    }

    fun voiceMicGranted(): Boolean = asrRecognizer.hasMicPermission()

    /** Record + transcribe on-device (tier-1); returns the heard text or null. Driven by the capture
     *  dialog, which supplies the loudness sink, a start callback and an early-stop check. */
    suspend fun voiceListen(
        onLevel: (Float) -> Unit,
        onListening: () -> Unit,
        canceled: () -> Boolean,
    ): app.vela.voice.VoiceResult {
        // adb only (`setprop debug.vela.tune.voiceText "<words>"`): the words come back as heard,
        // so a phone test of the voice search needs no speaking.
        val center = plausibleBias(mapCenter) ?: plausibleBias(_state.value.myLocation)
        if (center != null) viewModelScope.launch { VoiceStreetRetry.warm(center, app.vela.ui.AppLocale.effective().language) }
        app.vela.ui.AppTune.text("voiceText")?.let { return app.vela.voice.VoiceResult.Text(it) }
        return asrRecognizer.listen(onLevel, onListening, canceled)
    }

    /** Apply a transcript from the on-device recognizer as the query and run the search. When the
     *  whole transcript, house number aside, sounds like a street near the search center, that
     *  street's own name is searched instead (SPEC 9.3). */
    fun applyVoiceQuery(text: String) {
        onQueryChange(text)
        voiceRetryJob?.cancel()
        val center = plausibleBias(mapCenter) ?: plausibleBias(_state.value.myLocation)
        if (center == null) { search(); return }
        voiceRetryJob = viewModelScope.launch {
            val lang = app.vela.ui.AppLocale.effective().language
            val street = VoiceStreetRetry.rewrite(text, lang, center, addressStore, whole = true)
            if (_state.value.query != text) return@launch // the user typed or searched meanwhile
            if (street != null) {
                android.util.Log.i("VelaSearch", "voice: the words sound like a street nearby, searching its name")
                fillQuery(street)
                search()
                return@launch
            }
            val before = searchJob
            search() // intents first ("take me home"), else the plain search
            retryVoiceSearch(text, searchJob?.takeIf { it !== before }, center)
        }
    }

    private var voiceRetryJob: Job? = null

    /**
     * When the search [job] that [heard] started ends with no results, swap the heard words for the
     * nearest-sounding street near the search center and search once more, with the rewrite in the
     * search field (SPEC 9.3). Once only: the second search goes through [search], not here. Null
     * [job] means the transcript was an intent or a link and no search ran. Runs inside
     * [applyVoiceQuery]'s job, so a new voice search cancels it.
     */
    private suspend fun retryVoiceSearch(heard: String, job: Job?, center: LatLng) {
        if (job == null) return
        job.join()
        if (job.isCancelled || _state.value.results.isNotEmpty()) return
        val shown = _state.value.query
        val lang = app.vela.ui.AppLocale.effective().language
        val rewritten = VoiceStreetRetry.rewrite(heard, lang, center, addressStore) ?: return
        // The user typed, searched again or left while the names were read.
        if (searchJob !== job || _state.value.query != shown || _state.value.results.isNotEmpty()) return
        android.util.Log.i("VelaSearch", "voice retry: searching the nearest-sounding street")
        fillQuery(rewritten)
        search()
    }

    /** Make an already-downloaded voice active: persist the pick, reload the synth (the single switch
     *  trigger), point the engine at the neural synth. [audition] speaks a nav sample - true only for
     *  an explicit pick in the voice library (hearing the voice you chose is the point there); the
     *  install-completion and delete-fallback paths pass false, because a phone that starts talking
     *  on its own right after a download reads as a bug (user 2026-07-10). The Test button remains
     *  the on-demand way to hear the active voice. */
    fun selectVoice(id: String, audition: Boolean = true) {
        if (!VelaPiper.isVoiceReady(appContext, id)) return
        VelaPiper.setSelectedVoiceId(appContext, id)
        piperSynth.reloadVoice() // THE build of the new voice (race-free; runs first on the worker)
        setVoiceEngine(VoiceEngine(VelaPiper.ENGINE_ID, VelaPiper.LABEL)) // route VoiceGuide→neural + persist engine
        refreshInstalledVoices() // selectedVoiceId + per-voice speaker for the variant UI
        if (audition) voice.speak(appContext.getString(R.string.mapvm_voice_sample), interrupt = true)
    }

    /** Delete a downloaded voice, reclaiming its disk. Deleting the ACTIVE voice falls to another
     *  installed voice, else to a system TTS engine. Safe mid-nav: the synth is switched off the files
     *  (or released) before the dir is unlinked on the synth's worker thread. */
    fun deleteVoice(id: String) {
        val wasActive = VelaPiper.effectiveVoiceId(appContext) == id
        val dir = VelaPiper.modelDirFor(appContext, id)
        settingsPrefs.edit().remove(VelaPiper.speakerKey(id)).apply()
        // Drop it from the UI IMMEDIATELY (optimiztic): the actual unlink is async (worker/IO), and
        // re-reading the registry before it finishes would leave the deleted voice looking installed —
        // that was the "still had the trash icon" bug when deleting the active voice.
        fun hide() = _state.update { it.copy(installedVoiceIds = it.installedVoiceIds - id) }
        hide()
        if (wasActive) {
            val next = VelaPiper.installedVoiceIds(appContext).firstOrNull { it != id }
            if (next != null) {
                selectVoice(next, audition = false) // reloads the synth onto `next` (off `id`'s files); refreshes state, then:
                piperSynth.deleteModelDir(dir) // unlink `id` on the worker, after the reload
                hide() // selectVoice's refresh re-read the (still-present) dir → hide `id` again
            } else {
                VelaPiper.clearSelectedVoice(appContext)
                piperSynth.release() // no neural voice left → drop the engine
                piperSynth.deleteModelDir(dir)
                // Fall back to a system TTS engine if one is installed, else leave nav silent.
                voiceEngines().firstOrNull { it.packageName != VelaPiper.ENGINE_ID }?.let { setVoiceEngine(it) }
                _state.update { it.copy(installedVoiceIds = it.installedVoiceIds - id, selectedVoiceId = null) }
                flashStatus(appContext.getString(R.string.mapvm_vela_voice_removed))
            }
        } else {
            viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
                dir.deleteRecursively()
                withContext(kotlinx.coroutines.Dispatchers.Main) { refreshInstalledVoices() }
            }
        }
    }

    /** Onboarding's one-tap install — grabs a voice that MATCHES the app language (so a French phone
     *  gets a French voice + French nav text out of the box), falling back to the remote-settable fleet
     *  default (HFC) for English. As the first voice, it's activated. */
    fun downloadPiper() {
        downloadVoice(defaultVoiceId())
    }

    /** The Vela voice a fresh install downloads — the fleet default (calibration) for English,
     *  else the directions language's recommended voice. Public: the voice browser brands this id
     *  "Vela voice" and offers a one-tap reinstall when it's missing (user 2026-07-18, after a
     *  crash mid-install left them hunting the list for which voice was the right one). */
    fun defaultVoiceId(): String {
        val lang = app.vela.ui.AppLocale.directionsEffective().language
        return if (lang == "en") calibration.current().defaultVoiceId else PiperCatalog.defaultFor(lang).id
    }

    /** Download size (MB) of the voice [downloadPiper] would fetch — so the onboarding prompt shows
     *  the REAL size (it used to hardcode the long-gone 126 MB Kokoro model). */
    fun defaultVoiceSizeMb(): Int = PiperCatalog.byId(defaultVoiceId())?.sizeMb ?: 67

    /** null = still initializing, true = a voice is ready, false = no usable voice. */
    fun voiceWorking(): Boolean? = voice.working

    /** Open-source engines a phone with none can install in one tap (off F-Droid). */
    fun installableEngines(): List<VoiceInstaller.Engine> =
        voiceInstaller.engines.filterNot { voiceInstaller.isInstalled(it.pkg) }

    fun installVoiceEngine(engine: VoiceInstaller.Engine) {
        if (_state.value.installingEngine != null) return // one at a time
        _state.update { it.copy(installingEngine = engine.pkg) }
        viewModelScope.launch {
            val result = voiceInstaller.installFromFDroid(engine.pkg)
            _state.update { it.copy(installingEngine = null) }
            // result == null → the system installer launched; else a status/error line.
            flashStatus(result ?: appContext.getString(R.string.mapvm_opening_installer, engine.label))
        }
    }

    private var statusJob: Job? = null

    /** A status banner that **auto-clears** after a few seconds (unlike [showStatus],
     *  which stays until dismissed) — for transient feedback like a finished download. */
    fun flashStatus(msg: String, millis: Long = 4500L, voiceAction: Boolean = false, ttsSettings: Boolean = false, voiceDownloadId: String? = null) {
        statusJob?.cancel()
        _state.update {
            it.copy(status = msg, statusVoiceAction = voiceAction, statusOpensTtsSettings = ttsSettings, statusVoiceDownloadId = voiceDownloadId, statusAutoMs = millis)
        }
        statusJob = viewModelScope.launch {
            delay(millis)
            // A key user on the card holds it (StatusHold). Once focus leaves, the card runs out
            // the rest of its own clock and clears the status; this clears it only if the card
            // is no longer drawn.
            if (StatusHold.held.value) {
                androidx.compose.runtime.snapshotFlow { StatusHold.held.value }.first { !it }
                delay(millis)
            }
            _state.update {
                if (it.status == msg) it.copy(status = null, statusVoiceAction = false, statusOpensTtsSettings = false, statusVoiceDownloadId = null, statusAutoMs = null) else it
            }
        }
    }

    fun dismissPsdsTip() = _state.update { it.copy(showPsdsTip = false) }

    fun recenter() = _state.update { it.copy(center = it.myLocation, recenterTick = it.recenterTick + 1, startHold = false) }

    /** Driving mode from the map's layers menu (issue #727): the mode on, the map following the
     *  fix again, as a locate tap leaves it. The free-drive follow turns heading-up once you move. */
    fun enterDrivingMode() {
        if (_state.value.selected != null) clearSelection() // a minimized sheet would hide the mode's chrome
        app.vela.ui.DrivingMode.on.value = true
        app.vela.ui.FollowMe.on.value = true
        if (_state.value.myLocation != null) recenter()
    }

    /** The mode's X: back to the plain map. The next drive or mode starts with a fresh speeding hold. */
    fun leaveDrivingMode() {
        app.vela.ui.DrivingMode.on.value = false
        app.vela.ui.DriveAlerts.drivingModeLeft()
    }

    /** Demo-drive simulates the route with no GPS, so the precise-location nav gate skips it. */
    fun demoDriveOn(): Boolean =
        appContext.getSharedPreferences("vela_settings", android.content.Context.MODE_PRIVATE).getBoolean("demo_drive", false)

    /** Screenshot/demo tool (Settings → "Simulate my location"): pretend to be at the current map
     *  center. While on, the live GPS collector is suspended and every "your location" (the dot,
     *  the search-distance bias, the directions origin, recenter) reads this point, so the app can
     *  be shown from anywhere without leaking where you actually are. Sibling of demo-drive. */
    fun simulateLocationHere() {
        simulateLocationAt(mapCenter ?: _state.value.myLocation ?: return)
    }

    /** [simulateLocationHere] at [here], with the map moved to it (the adb `sim` command). */
    fun simulateLocationAt(here: LatLng) {
        app.vela.ui.SimLocation.set(appContext, here)
        locationJob?.cancel(); locationJob = null // sim owns the puck — no live fixes
        // The timer armed by the collector's LAST fix keeps ticking after the cancel and would
        // gray the pinned dot ~30 s in (same hole as the startLocation() sim branch).
        staleTimerJob?.cancel(); staleTimerJob = null
        _state.update {
            it.copy(myLocation = here, center = here, recenterTick = it.recenterTick + 1, myLocationStale = false, startHold = false)
        }
    }

    /** Turn the simulated location off and resume real GPS. */
    fun stopSimulateLocation() {
        app.vela.ui.SimLocation.set(appContext, null)
        startLocation() // resume the live collector (no-ops if already running)
    }

    fun clearStatus() = _state.update {
        it.copy(status = null, statusVoiceAction = false, statusOpensTtsSettings = false, statusVoiceDownloadId = null, statusAutoMs = null)
    }

    /** A heads-up card that DISMISSES ITSELF after [STATUS_AUTO_MS], its X the clock (user
     *  2026-09-28: the "downloaded" cards stayed up until tapped); a card with a fix to tap
     *  ([voiceAction]) stays. */
    fun showStatus(msg: String, voiceAction: Boolean = false) = _state.update {
        it.copy(
            status = msg, statusVoiceAction = voiceAction, statusOpensTtsSettings = false, statusVoiceDownloadId = null,
            statusAutoMs = if (voiceAction) null else STATUS_AUTO_MS,
        )
    }

    // --- offline download (triggered from Settings, not a map FAB) -------------

    // [south, west, north, east, zoom] of the last settled map view; the offline
    // download uses this so the control can live in Settings, off the map.
    @Volatile
    private var viewport: DoubleArray? = null

    fun onViewport(south: Double, west: Double, north: Double, east: Double, zoom: Double) {
        viewport = doubleArrayOf(south, west, north, east, zoom)
        if (_state.value.startZoom != null) _state.update { it.copy(startZoom = null) } // the map is on its start view
        refreshAreaPick()
        val center = LatLng((south + north) / 2, (west + east) / 2)
        // onViewport fires on EVERY camera idle (unlike onCameraIdle, which is gesture-gated and can
        // miss a pan due to a camera-reason race). Keep the "Search this area" center = the live
        // viewport center here so the search can never bias to a stale, pre-pan location.
        mapCenter = center
        // COLD-LOAD STAGGER (user 2026-07-17, 4a): the house-shape footprints + house-number labels
        // are the heaviest render layers, and on a fresh launch they came online at the same instant
        // as the ambient POI symbol-collision - three heavy things at once on a weak GPU. When ambient
        // hasn't painted yet (cold), hold these two a beat so the POIs place first; warm pans refresh
        // immediately. Gated on the viewport still being live so a fast pan during the wait doesn't
        // stream a stale region.
        if (_state.value.ambientPois.isEmpty()) {
            val vp = viewport
            viewModelScope.launch {
                kotlinx.coroutines.delay(600)
                if (viewport === vp) { refreshBuildingOverlays(center); refreshAddressOverlays(center) }
            }
        } else {
            refreshBuildingOverlays(center) // stream the building overlay for whatever region is now in view
            refreshAddressOverlays(center) // + house-number labels for that region
        }
        refreshMaxspeedOverlay(center) // + the posted-speed-limit overlay (read under the puck for the sign)
        refreshPlacesOverlays(center)
        refreshTrafficControls(south, west, north, east, zoom) // + traffic lights / stop signs at high zoom
        lastFlockViewport = doubleArrayOf(south, west, north, east, zoom)
        refreshFlock(south, west, north, east, zoom) // + ALPR/Flock cameras when the layer is on
        refreshSpeedCams(south, west, north, east, zoom) // + fixed radar cameras when that layer is on
        refreshWazePolice(south, west, north, east, zoom) // + Waze police reports when that layer is on
        refreshTransitStops(south, west, north, east, zoom) // + canonical GTFS stop icons at street zoom
        refreshTransitLines(south, west, north, east, zoom) // + rail lines in their own colors, when that layer is on
        bikeShare.onViewport(south, west, north, east, zoom) // + bike-share stations, when that layer is on
        refreshImageryYear(south, west, north, east) // + the capture year for the satellite attribution
        refreshSatDeep(south, west, north, east, zoom) // + deep-zoom imagery availability (issue #244)
        // Half-diagonal of the visible box — used to hand the map only the POIs near the view (the
        // rest can't render anyway), so an old budget phone isn't dragging 800 symbols through the
        // collider every frame.
        val viewRadius = center.distanceTo(LatLng(north, east))
        maybeLoadAmbientPois(center, zoom, viewRadius)
    }

    private var ambientJob: Job? = null
    /** Holds the fan-out while nothing of the map can be seen (MapHidden, SPEC 5.4). */
    private val ambientHold = AmbientHold()
    private var lastAmbientCenter: LatLng? = null
    private var lastAmbientSpan = 9000.0 // span of the last completed ambient fetch (m)
    private var lastAmbientZoom = 0.0
    // LRU (most-recent last, cap 16) of recent ambient fetches — revisiting ANY of the last ~16 areas
    // repaints POIs INSTANTLY (the ~2 s Google floor only hits genuinely-new areas), with no empty-map
    // gap or OSM-POI "small then pop bigger" flash. Entries expire after 30 min so a closed shop doesn't
    // linger all session. Entries carry the fetch SPAN so the hit test knows how far the data reaches.
    private data class AmbientEntry(
        val center: LatLng,
        val spanM: Double,
        val places: List<app.vela.core.model.Place>,
        val atMs: Long,
        /** Loaded from the disk store: repaints at once, never counts as fresh. */
        val fromDisk: Boolean = false,
    )
    private val ambientCache = ArrayDeque<AmbientEntry>()

    // How long a completed fetch is served AS-IS for views it covers (no refetch):
    // `AmbientDials.freshMs`, 3 min by default. Short on purpose: it only needs to absorb the
    // tap-a-POI-and-close camera shift, not stand in for the moved-gate's refresh loop.

    private fun cacheAmbient(center: LatLng, spanM: Double, places: List<app.vela.core.model.Place>) {
        ambientCache.removeAll { it.center.distanceTo(center) < 400.0 } // replace a near-duplicate area
        ambientCache.addLast(AmbientEntry(center, spanM, places, android.os.SystemClock.elapsedRealtime()))
        while (ambientCache.size > 32) ambientCache.removeFirst()
        persistAmbientCache()
    }

    // ---- Ambient cache on DISK: browsed areas paint instantly for WEEKS, online or not. ----
    // Slim rows via :core's AmbientDiskCache codec (the app stays out of kotlinx.serialization),
    // newest 32 areas x 200 places (~1 MB), debounced writes; entries older than 14 days drop at
    // load. WRITE-THROUGH: caching never skips a fetch the moved-gate would make - the store is
    // populated as a side effect of normal browsing and every live result overwrites its area, so
    // being online keeps it current for free. It only DECIDES anything when the network can't
    // answer (cold launch, offline): then the dots come from here, and the live layer (the place
    // sheet's details fetch) remains the truth for hours / closed status when tapped.
    private fun ambientDiskFile() = java.io.File(appContext.filesDir, "ambient_cache.json")
    private var ambientPersistJob: Job? = null

    private fun persistAmbientCache() {
        ambientPersistJob?.cancel()
        // Snapshot on the caller (main) thread: the deque is main-only, and reading it from
        // the IO worker raced cacheAmbient's mutations (a prefetch landing while a persist
        // read = ConcurrentModificationException; review 2026-07-11).
        val snapshot = ambientCache.toList()
        ambientPersistJob = viewModelScope.launch(Dispatchers.IO) {
            delay(2000) // debounce a pan session into one write
            val nowElapsed = android.os.SystemClock.elapsedRealtime()
            val nowWall = System.currentTimeMillis()
            val entries = snapshot.takeLast(32).map { e ->
                app.vela.core.data.AmbientCachedArea(
                    e.center.lat, e.center.lng, nowWall - (nowElapsed - e.atMs),
                    e.places.take(200).map { app.vela.core.data.AmbientCachedPlace.of(it) },
                    spanM = e.spanM,
                )
            }
            runCatching {
                val tmp = java.io.File(appContext.filesDir, "ambient_cache.json.tmp")
                tmp.writeText(app.vela.core.data.AmbientDiskCache.encode(entries))
                tmp.renameTo(ambientDiskFile())
            }.onSuccess {
                android.util.Log.d("VelaAmbient", "persisted ${entries.size} areas, ${entries.sumOf { it.places.size }} places")
            }.onFailure { android.util.Log.d("VelaAmbient", "persist FAILED: $it") }
        }
    }

    private fun loadAmbientCacheFromDisk() {
        viewModelScope.launch(Dispatchers.IO) {
            val entries = runCatching { ambientDiskFile().readText() }.getOrNull()
                ?.let { app.vela.core.data.AmbientDiskCache.decode(it) } ?: run {
                android.util.Log.d("VelaAmbient", "disk load: no file / decode failed")
                return@launch
            }
            val nowWall = System.currentTimeMillis()
            val nowElapsed = android.os.SystemClock.elapsedRealtime()
            // places.isNotEmpty(): drop areas an offline empty-success poisoned before the
            // empty-pool guard existed - a blank area can only ever paint a blank map.
            val fresh = entries.filter { it.places.isNotEmpty() && nowWall - it.atWallMs < 14 * 24 * 3600_000L }
            android.util.Log.d("VelaAmbient", "disk load: ${entries.size} areas, ${fresh.size} fresh")
            if (fresh.isEmpty()) return@launch
            val loaded = fresh.map { e ->
                // Marked and backdated: disk entries repaint instantly but MUST NOT satisfy the
                // fresh-and-covering no-refetch path, whatever the freshness dial says - they are
                // paint-then-refine (a day-old pool trusted for even 3 minutes would hide the
                // slim-flavor heal and any overnight closures on the first view).
                AmbientEntry(LatLng(e.lat, e.lng), e.spanM, e.places.map { it.toPlace() }, nowElapsed - AmbientDials.FRESH_MS, fromDisk = true)
            }
            // Main-thread hop: the cache deque is only ever touched from the main dispatcher.
            withContext(kotlinx.coroutines.Dispatchers.Main) {
                if (ambientCache.isEmpty()) loaded.forEach { ambientCache.addLast(it) }
            }
        }
    }
    /** Freshest non-stale cached fetch whose center is within ~900 m of [center], re-centered so its
     *  distances are correct for the new view. Null if nothing recent+near is cached. */
    private fun cachedAmbientNear(center: LatLng): AmbientEntry? {
        val now = android.os.SystemClock.elapsedRealtime()
        // SPAN-AWARE hit: a fetch covers spanM around its center (3.5-9 km), so any view whose
        // center sits well inside that area can repaint from it. The old fixed 900 m radius
        // missed most legitimate revisits (zoom-out-and-back, pan-away-and-return) and forced
        // a full ~2-4 s Google refetch - the P9 "POIs don't stick around" report (2026-07-11).
        return ambientCache
            .filter { it.places.isNotEmpty() && now - it.atMs < 30 * 60_000L && it.center.distanceTo(center) < it.spanM * 0.45 }
            .minByOrNull { it.center.distanceTo(center) }
    }

    /** Warm the ambient LRU for the four neighboring view-sized areas (N/S/E/W at ~0.9 of the
     *  span) so a pan in any direction repaints instantly from cache. Gated HARD: bare map only,
     *  UNMETERED network only (this is real extra traffic: 4 more fan-outs), skips areas already
     *  cached, sequential (never bursts 52 parallel requests at Google), one round per fetch. */
    private var prefetchJob: Job? = null
    private fun prefetchAmbientNeighbors(center: LatLng, span: Double, zoom: Double) {
        if (!AmbientDials.prefetch()) return // dial `ambientPrefetch`
        if (zoom < 14.5) return // wide views cover the neighbors already
        // Google-only mode only (2026-09-23): four neighbors x the category fan-out is ~60 requests
        // to Google per settle for areas nobody has panned to yet. With Vela's own places layer
        // drawing (Vela data, Both) the neighbors already paint instantly from the archive.
        if (app.vela.ui.MapPoiPrefs.openPlaces) return
        val cm = appContext.getSystemService(android.content.Context.CONNECTIVITY_SERVICE) as? android.net.ConnectivityManager ?: return
        val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return
        if (!caps.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_NOT_METERED)) return
        prefetchJob?.cancel()
        prefetchJob = viewModelScope.launch {
            val dLat = span * 0.9 / 111_320.0
            val dLng = dLat / kotlin.math.cos(Math.toRadians(center.lat)).coerceAtLeast(0.2)
            val neighbors = listOf(
                LatLng(center.lat + dLat, center.lng), LatLng(center.lat - dLat, center.lng),
                LatLng(center.lat, center.lng + dLng), LatLng(center.lat, center.lng - dLng),
            )
            for (n in neighbors) {
                delay(app.vela.core.util.Jitter.around(700)) // spread the extra load; a real pan cancels via ambientJob's own churn
                val cur = _state.value
                if (cur.navigating || cur.replaying || cur.results.isNotEmpty() || cur.selected != null || ambientHeld()) return@launch
                if (cachedAmbientNear(n) != null) continue
                val res = runCatching { dataSource.nearbyPlaces(n, span) }.getOrNull() ?: continue
                if (res.isNotEmpty()) cacheAmbient(n, span, res)
            }
        }
    }

    /** Nothing of the map can be seen and the hold is on ([AmbientHold]): no ambient paint lands.
     *  Reads snapshot state, from any thread. */
    private fun ambientHeld(): Boolean = MapHidden.now && AmbientDials.holdHidden()

    // A page over the whole map (MapHidden): the fan-out under way and the neighbor warm-up stop,
    // and when the map shows again the view is asked for once more through the usual gates.
    // Dispatched, not immediate, so it never runs before the properties below exist.
    init {
        viewModelScope.launch(Dispatchers.Main) {
            androidx.compose.runtime.snapshotFlow { MapHidden.now }.collect { hidden ->
                if (hidden) {
                    val running = ambientJob?.isActive == true
                    if (ambientHold.hidden(running)) {
                        ambientJob?.cancel()
                        prefetchJob?.cancel()
                        if (running) android.util.Log.d("VelaAmbient", "map hidden: fan-out stopped until the map shows")
                    }
                } else if (ambientHold.shown()) {
                    android.util.Log.d("VelaAmbient", "map shown: asking for the view again")
                    refreshAmbientForCurrentView()
                }
            }
        }
    }

    /**
     * Ambient Google POIs: on a bare, zoomed-in browse map, fetch the prominent Google places for
     * the visible area and show them as category dots — so Google-only spots (not in the OSM
     * basemap) appear without searching. The query viewport TRACKS the map zoom (zoom in → tighter
     * box → denser, more local results, like Google), and the dots are CLEARED when you zoom out
     * past neighborhood level (they'd be sparse + cluttered over a huge area). Tightly gated:
     * bare map only (no results / open place / nav / replay), debounced, re-queried on a real pan
     * OR zoom change.
     */
    private fun maybeLoadAmbientPois(center: LatLng, zoom: Double, viewRadiusMeters: Double = 0.0, settled: Boolean = false) {
        // Nothing of the map can be seen (the search page, Settings): no fan-out starts and nothing
        // paints under the page. The view is asked for once the map shows (AmbientHold).
        val owedBefore = ambientHold.owed
        if (!ambientHold.mayRun(MapHidden.now)) {
            ambientJob?.cancel()
            prefetchJob?.cancel()
            if (!owedBefore) android.util.Log.d("VelaAmbient", "map hidden: fan-out held until the map shows")
            return
        }
        val s = _state.value
        // "Both" places setting with the open layer covering the view: Google is a top-up, not the
        // paint, so nothing (not even the cache) goes on the map until the view has properly
        // settled. One fetch at the end of a pan across town instead of one per flick, and by
        // then the open tiles are loaded, which the map needs to drop the overlap.
        if (!settled && app.vela.ui.MapPoiPrefs.openPlaces && s.placesOverlays.isNotEmpty() && app.vela.ui.MapPoiPrefs.showPois.value && !app.vela.ui.GoogleFree.on.value) {
            ambientJob?.cancel()
            ambientJob = viewModelScope.launch {
                delay(AmbientDials.bothSettleMs())
                maybeLoadAmbientPois(center, zoom, viewRadiusMeters, settled = true)
            }
            return
        }
        // "Show places on the map" master switch (user 2026-07-15): off = clean basemap, only
        // searched results draw. Clear whatever is up so flipping the toggle acts immediately.
        // The open places layer owns the dots where it covers the view (2026-09-14): no Google
        // fan-out at all, the map draws the baked tiles, Google is asked only when a place is tapped.
        // In the "both" setting the layer still draws the map, and the fan-out below runs once the
        // view has properly settled to fill in what the open data lacks (the map drops the overlap).
        // Without Google no Google dot draws, not even from the cache: Vela's data where an archive
        // covers the view, the basemap's own icons elsewhere (issue #1108).
        if (!app.vela.ui.MapPoiPrefs.showPois.value || app.vela.ui.GoogleFree.on.value ||
            (app.vela.ui.MapPoiPrefs.openPlacesOnly && s.placesOverlays.isNotEmpty())
        ) {
            ambientJob?.cancel()
            lastAmbientCenter = null
            app.vela.ui.map.AmbientStability.reset()
            if (s.ambientPois.isNotEmpty() || s.ambientCoversView) {
                _state.update { it.copy(ambientPois = emptyList(), ambientCoversView = false) }
            }
            return
        }
        // Street View counts as "not a bare map" too (user 2026-07-17): panning the mini-map while
        // the sphere is up was still firing the full ambient fan-out - scrape + parse + repaint
        // churning behind a viewer the user is actually looking at, for dots they can barely see.
        if (s.navigating || s.replaying || s.results.isNotEmpty() || s.selected != null ||
            s.streetView != null || s.streetViewLoading
        ) return
        // Zoomed out past neighborhood level → drop the dots (and let the OSM POIs come back).
        // `ambientMinZoom` (dial, default 14).
        if (zoom < AmbientDials.minZoom()) {
            ambientJob?.cancel()
            lastAmbientCenter = null
            app.vela.ui.map.AmbientStability.reset()
            if (s.ambientPois.isNotEmpty() || s.ambientCoversView) {
                _state.update { it.copy(ambientPois = emptyList(), ambientCoversView = false) }
            }
            return
        }
        // Coverage check EVERY settle (cheap): the OSM basemap POIs hide only while the view is
        // truly inside the fetched ambient area — outside it they stay, so the map is never
        // iconless past the fetch's ~3.5-9 km span. Fresh fetches below re-tighten this.
        run {
            val covers = s.ambientPois.isNotEmpty() &&
                (lastAmbientCenter?.let { it.distanceTo(center) < lastAmbientSpan * 0.35 } == true) &&
                viewRadiusMeters <= lastAmbientSpan * 0.55
            if (covers != s.ambientCoversView) _state.update { it.copy(ambientCoversView = covers) }
        }
        // Re-query only on a real pan or a real zoom change (not every settle). Dials
        // `ambientMoveM` (180 m) and `ambientZoomDelta` (0.8).
        val moved = lastAmbientCenter?.let { it.distanceTo(center) >= AmbientDials.moveM() } ?: true
        val zoomed = abs(zoom - lastAmbientZoom) >= AmbientDials.zoomDelta()
        if (!moved && !zoomed && s.ambientPois.isNotEmpty()) return
        // A real pan or zoom: the view the painted ranking was frozen for is gone, so rank the new
        // one from scratch (AmbientStability).
        app.vela.ui.map.AmbientStability.reset()
        ambientJob?.cancel()
        prefetchJob?.cancel() // the old neighborhood's warm-up is moot once the view moved
        // Span ≈ viewport height: ~9 km at z14 down to ~3.5 km zoomed in (kept ≥3.5 km — tighter
        // than that returns FEWER local hits, per the live calibration).
        val span = (9000.0 / 2.0.pow(zoom - 14.0)).coerceIn(3500.0, 9000.0)
        // Any recent nearby fetch cached (e.g. an area you already visited this session)? Repaint it
        // INSTANTLY so there's no empty→OSM-POI flash→ambient "small then pop bigger" while the network
        // fetch below runs; the fetch then refines it. UNCONDITIONAL on purpose (2026-07-11): the old
        // empty-only gate meant panning BACK to a cached area kept the PREVIOUS area's dots (non-empty,
        // but filtered to nothing in this view) and never consulted the cache - a bare map for the whole
        // refetch, the P9 "tap a POI / pan back and everything is gone" report. The hit is by definition
        // the best-known data for THIS center; the fetch below still refines it.
        cachedAmbientNear(center)?.let { entry ->
            val cached = entry.places.map { it.copy(distanceMeters = center.distanceTo(it.location)) }
            _state.update { it.copy(ambientPois = withRecentlyViewed(civicFiltered(keepAmbientForView(cached, viewRadiusMeters, zoom))), ambientClosed = cached.filter { p -> p.permanentlyClosed }) }
            // A FRESH fetch that still COVERS this view is served as-is, no network refetch
            // (user 2026-07-15): tapping a POI shifts the camera enough to trip the moved-gate,
            // so closing the sheet re-fetched the SAME area seconds later - and Google's ranking
            // jitters between identical requests, so the replace randomly swapped/dropped a few
            // icons ("the ones around it disappear then reload"). Same-area data seconds apart
            // is not fresher, just different. Coverage = the ambientCoversView predicate; the
            // window is short so lingering somewhere still refreshes on the next real pan.
            val fresh = !entry.fromDisk && android.os.SystemClock.elapsedRealtime() - entry.atMs < AmbientDials.freshMs()
            val covers = entry.center.distanceTo(center) < entry.spanM * 0.35 &&
                viewRadiusMeters <= entry.spanM * 0.55
            if (fresh && covers) {
                lastAmbientCenter = entry.center
                lastAmbientZoom = zoom
                lastAmbientSpan = entry.spanM
                if (!_state.value.ambientCoversView) _state.update { it.copy(ambientCoversView = true) }
                return
            }
        }
        // OFFLINE the fan-out is thirteen requests that cannot succeed. The cache repaint above
        // still runs, so an area visited earlier keeps its dots; only the network is skipped.
        // Cleanly offline these fail fast and cost little, but the case that actually burns the
        // radio is a FLAKY link, where every one of them hangs to the call timeout.
        if (googleOff()) return
        ambientJob = viewModelScope.launch {
            delay(AmbientDials.settleMs()) // brief settle so a flick doesn't scrape, but snappy (dial `ambientSettleMs`)
            // PROGRESSIVE paint: the fan-out streams its accumulated pool as category terms
            // land, so first dots show ~1 s in instead of waiting for the slowest request
            // (the tail was most of the perceived wait; user 2026-07-11). Each partial passes
            // the same bare-map gates as the final.
            fun bareMap(): Boolean {
                val cur = _state.value
                return !(
                    cur.navigating || cur.replaying || cur.results.isNotEmpty() || cur.selected != null ||
                        cur.streetView != null || cur.streetViewLoading || ambientHeld()
                    )
            }
            // A canceled fetch's SLOW straggler must not paint: the fan-out children have no
            // suspension point between the blocking HTTP call and the merge, so they outlive
            // cancel() long enough to fire onPartial for the OLD center - and the moved-gate
            // would then hold the wrong dots on screen (review 2026-07-11). Gate every paint
            // on this launch still being the live one.
            val self = kotlin.coroutines.coroutineContext[Job]
            fun live() = self?.isActive == true
            val res = runCatching {
                dataSource.nearbyPlaces(center, span) { partial ->
                    if (live() && bareMap()) {
                        _state.update { cur ->
                            // A partial never SHRINKS what's painted: after a cache repaint the
                            // early pool is leaner than the rich cached set, and letting it
                            // replace blinked most dots off then back (2026-07-11). The final
                            // ranked pool below always replaces outright.
                            val kept = keepAmbientForView(partial, viewRadiusMeters, zoom)
                            if (kept.size >= cur.ambientPois.size) cur.copy(ambientPois = withRecentlyViewed(civicFiltered(kept))) else cur
                        }
                    }
                }
            }.getOrNull()
            // Landed as a page hid the map, before the hold stopped it: nothing paints, and the view
            // is asked for again when the map shows, from the cache when this answer is kept.
            if (live() && ambientHeld()) {
                if (!res.isNullOrEmpty()) cacheAmbient(center, span, res)
                ambientHold.mayRun(hidden = true)
                return@launch
            }
            // STALE-IF-ERROR: a thrown fetch is null, but OFFLINE usually is not - each fan-out
            // term swallows its network error into an empty list, so no-network comes back as an
            // EMPTY SUCCESS. Both mean the same thing here: Google did not answer. Treat them
            // identically, because caching/painting the empty "result" poisoned the durable store
            // with a blank area and wiped the painted dots (device-caught 2026-07-17: the store
            // dropped 1800 -> 1600 places after one airplane-mode pan). Serve the freshest
            // covering store entry regardless of age if nothing is painted - week-old dots beat a
            // bare map, and the sheet's live details fetch stays the truth for anything actually
            // opened. lastAmbientCenter stays unset so the next settle retries the network.
            if (res.isNullOrEmpty()) {
                if (live() && bareMap() && _state.value.ambientPois.isEmpty()) {
                    val hit = ambientCache
                        .filter { it.places.isNotEmpty() && it.center.distanceTo(center) < it.spanM * 0.45 }
                        .maxByOrNull { it.atMs }
                    android.util.Log.d("VelaAmbient", "no answer (null/empty); stale-if-error hit=${hit != null} cacheSize=${ambientCache.size}")
                    hit?.let { e ->
                        val rec = e.places.map { p -> p.copy(distanceMeters = center.distanceTo(p.location)) }
                        _state.update { it.copy(ambientPois = withRecentlyViewed(civicFiltered(keepAmbientForView(rec, viewRadiusMeters, zoom)))) }
                    }
                }
                return@launch
            }
            if (!live()) return@launch
            lastAmbientCenter = center
            lastAmbientZoom = zoom
            lastAmbientSpan = span
            cacheAmbient(center, span, res)
            // Re-check we're still on the bare map — the user may have searched/opened a place while we fetched.
            if (!bareMap()) return@launch
            // A completed live fan-out is definitive proof of connectivity - heal a stale offline
            // flag here too (same rule the search path applies).
            _state.update { it.copy(ambientPois = withRecentlyViewed(civicFiltered(keepAmbientForView(res, viewRadiusMeters, zoom))), ambientClosed = res.filter { p -> p.permanentlyClosed }, ambientCoversView = true, offline = false) }
            // Idle now: quietly warm the four NEIGHBOR areas into the LRU so panning one screen
            // over paints instantly (unmetered connections only - it's ~4 extra fan-outs).
            prefetchAmbientNeighbors(center, span, zoom)
        }
    }

    /** The place the user just had OPEN (sheet since dismissed), pinned into ambient paints for a couple of minutes so
     *  the tapped icon can't vanish on back-out. The zoom-tiered cap made this visible: the
     *  close-triggered repaint re-cuts to top-N by prominence and Google's ranking jitters between
     *  identical requests, so a mid-tier place near the cap boundary randomly lost its slot. */
    private var recentlyViewed: app.vela.core.model.Place? = null
    private var recentlyViewedAtMs = 0L

    /** A live details fetch confirmed [p] permanently closed: flip the flag on every cached copy
     *  (same name+150m identity the selected-copy drop uses) and prune it from the painted set,
     *  then persist - so the dead dot stays gone across repaints AND restarts, not just until the
     *  next cache paint resurrects it. */
    private fun markClosedInAmbient(p: app.vela.core.model.Place) {
        fun matches(o: app.vela.core.model.Place) =
            o.name.equals(p.name, ignoreCase = true) && o.location.distanceTo(p.location) < 150.0
        var changed = false
        for (i in ambientCache.indices) {
            val e = ambientCache[i]
            if (e.places.none { matches(it) && !it.permanentlyClosed }) continue
            ambientCache[i] = e.copy(places = e.places.map { if (matches(it)) it.copy(permanentlyClosed = true) else it })
            changed = true
        }
        if (changed) persistAmbientCache()
        if (_state.value.ambientPois.any { matches(it) }) {
            _state.update { st -> st.copy(ambientPois = st.ambientPois.filterNot { matches(it) }) }
        }
    }

    private fun withRecentlyViewed(kept: List<app.vela.core.model.Place>): List<app.vela.core.model.Place> {
        val p = recentlyViewed ?: return kept
        if (android.os.SystemClock.elapsedRealtime() - recentlyViewedAtMs > 120_000L) {
            recentlyViewed = null
            return kept
        }
        // Same identity match the selected-copy drop uses (name + ~150 m) - if a copy survived the
        // cut there's nothing to add. One extra symbol past the cap is nothing to the layer.
        if (kept.any { it.name.equals(p.name, ignoreCase = true) && it.location.distanceTo(p.location) < 150.0 }) return kept
        return kept + p
    }

    /** The on-screen ambient set the map layer renders: POIs NEAR the view (a prominence-weighted
     *  keep-radius - anchors survive farther off-center, like Google) capped at [AMBIENT_ONSCREEN_CAP]
     *  so a budget GPU isn't colliding the whole ~3.5 km pool each drag frame. Off-screen POIs can't
     *  paint anyway. Preserves `res`'s prominence order (the ambient layer's collision key = index),
     *  so the anchor store still beats its in-store tenant. */
    private fun keepAmbientForView(res: List<app.vela.core.model.Place>, viewRadiusMeters: Double, zoom: Double): List<app.vela.core.model.Place> =
        res.asSequence()
            .filterNot { p -> p.permanentlyClosed }
            .filter { p ->
                if (viewRadiusMeters <= 0.0) return@filter true
                val reach = viewRadiusMeters * (1.25 + 0.35 * (app.vela.ui.map.AmbientStability.prominenceOf(p) / 8.0).coerceIn(0.0, 1.0))
                (p.distanceMeters ?: 0.0) <= reach
            }
            // Re-rank with the prominence each place was PAINTED with (AmbientStability): the pool
            // arrives ranked on whatever review counts this request carried, and a settled view is
            // painted several times, so the cap and the collision order used to shuffle under a
            // user who had not moved. New places still sort into place on their own value.
            .sortedWith(
                compareByDescending<app.vela.core.model.Place> { app.vela.ui.map.AmbientStability.prominenceOf(it) }
                    .thenBy { it.distanceMeters ?: Double.MAX_VALUE },
            )
            .take(ambientCap(zoom))
            .toList()
            .also { app.vela.ui.map.AmbientStability.remember(it) }

    fun hasViewport(): Boolean = viewport != null

    /** On-disk sizes for the Offline maps storage breakdown (issue #214: 8 GB arrived unannounced). */
    data class OfflineStorage(val mapsMb: Int, val routingMb: Int, val placesMb: Int, val voicesMb: Int)

    suspend fun offlineStorageBreakdown(): OfflineStorage = kotlinx.coroutines.withContext(Dispatchers.IO) {
        fun mbOf(f: java.io.File): Int = when {
            !f.exists() -> 0
            f.isFile -> (f.length() / (1024 * 1024)).toInt()
            else -> (f.walkBottomUp().filter { it.isFile }.sumOf { it.length() } / (1024 * 1024)).toInt()
        }
        val files = appContext.filesDir
        val data = app.vela.offline.StorageLocation.root(appContext)
        OfflineStorage(
            // MapLibre keeps saved areas AND the browsing cache in one database (.mapbox);
            // the downloaded building/address overlays are map data too, and so are the label
            // glyph pack the offline basemap needs (~200 MB), the baked road features and the
            // station tables.
            mapsMb = mbOf(java.io.File(files, ".mapbox")) + mbOf(java.io.File(files, "mbgl-offline.db")) +
                mbOf(java.io.File(data, "overlays")) + mbOf(java.io.File(data, "basemap")) +
                mbOf(java.io.File(data, "glyphs")) + mbOf(java.io.File(files, "roadfeatures")) +
                mbOf(java.io.File(data, "stations")),
            routingMb = mbOf(java.io.File(data, "obf")),
            // The packs AND the places archives a region download pulls: both are the place data
            // behind the map's businesses, and leaving the archives out of the only storage screen
            // made a few hundred MB invisible.
            placesMb = mbOf(java.io.File(data, "poipacks")) + mbOf(java.io.File(data, "places")),
            voicesMb = mbOf(java.io.File(files, "piper")) + mbOf(java.io.File(files, "asr")),
        )
    }

    /** Everything downloaded for offline use, gone (issue #601): every saved area, every region's
     *  routing, place pack, places and basemap archives, the building and address overlays (which
     *  ride along with an area save and had NO delete path of their own), the road features and
     *  station tables, any legacy graph tree, the basemap's label glyph pack, and the browsing cache; then MapLibre's database is PACKED so the file
     *  actually shrinks. Files a per-region delete could not reach (an archive whose id left the
     *  catalog when a country was re-split) go too: after the stores have deleted what they know,
     *  every remaining file under their folders is swept, keeping only the index files. Voices and
     *  speech models are not offline map data and are left alone. */
    /** Move downloaded regions to [target] (StorageLocation.INTERNAL / SD, issue #613). Every open
     *  file is let go first (routing readers, place packs, the map's archive sources); nothing is
     *  deleted until every file has copied, and MapLibre moves its saved-area database itself. */
    fun moveOfflineStorage(target: String) {
        val loc = app.vela.offline.StorageLocation
        val s = _state.value
        if (s.storageMovePct != null) return
        if (s.routingDownloadingId != null || s.poiPackDownloadingId != null || s.regionUpdatingId != null || s.navigating) {
            flashStatus(appContext.getString(R.string.settings_storage_busy)); return
        }
        val from = loc.root(appContext)
        val to = loc.rootFor(appContext, target) ?: run { flashStatus(appContext.getString(R.string.settings_storage_no_card)); return }
        if (from.absolutePath == to.absolutePath) { loc.set(appContext, target); return }
        regionCancel.set(false)
        _state.update { it.copy(storageMovePct = 0) }
        downloadLaunch(appContext.getString(R.string.settings_storage)) {
            var ok = false
            try {
                val need = kotlinx.coroutines.withContext(Dispatchers.IO) { loc.sizeOf(from) }
                if (to.usableSpace < need + 64L * 1024 * 1024) {
                    flashStatus(appContext.getString(R.string.settings_storage_no_space, (need / (1024 * 1024)).toInt()))
                    return@downloadLaunch
                }
                (routeEngine as? app.vela.core.data.ObfRouteEngine)?.shutdown()
                app.vela.core.data.OfflinePacks.reload(emptyList())
                _state.update { it.copy(placesOverlays = emptyList(), basemapArchive = null, buildingOverlays = emptyList(), addressOverlays = emptyList()) }
                delay(600) // let the map drop its archive sources
                ok = kotlinx.coroutines.withContext(Dispatchers.IO) {
                    loc.move(from, to, active = { !regionCancel.get() }) { pct ->
                        _state.update { st -> if (st.storageMovePct == pct) st else st.copy(storageMovePct = pct) }
                    }
                }
                if (ok) {
                    loc.set(appContext, target)
                    // MapLibre's path change opens a new database and carries nothing over, so its
                    // saved areas move in two steps: park it in a temp folder (which closes the old
                    // file), copy the file, then open it at the destination.
                    suspend fun setPath(path: String) = kotlinx.coroutines.withTimeoutOrNull(60_000) {
                        kotlinx.coroutines.suspendCancellableCoroutine<Unit> { cont ->
                            val done = { if (cont.isActive) cont.resumeWith(Result.success(Unit)) }
                            org.maplibre.android.storage.FileSource.setResourcesCachePath(appContext, path,
                                object : org.maplibre.android.storage.FileSource.ResourcesCachePathChangeCallback {
                                    override fun onSuccess(path: String) = done()
                                    override fun onError(message: String) { android.util.Log.w("VelaStorage", "map database: $message"); done() }
                                })
                        }
                    }
                    val oldDb = java.io.File(org.maplibre.android.storage.FileSource.getResourcesCachePath(appContext), "mbgl-offline.db")
                    val park = java.io.File(appContext.cacheDir, "mbgl-park").apply { mkdirs() }
                    setPath(park.absolutePath)
                    kotlinx.coroutines.withContext(Dispatchers.IO) {
                        runCatching {
                            if (oldDb.isFile && oldDb.parentFile?.absolutePath != to.absolutePath) {
                                val newDb = java.io.File(to, "mbgl-offline.db")
                                oldDb.copyTo(newDb, overwrite = true)
                                if (newDb.length() == oldDb.length()) oldDb.delete()
                            }
                        }
                    }
                    setPath(to.absolutePath)
                    kotlinx.coroutines.withContext(Dispatchers.IO) { park.deleteRecursively() }
                }
                flashStatus(appContext.getString(if (ok) R.string.settings_storage_moved else R.string.settings_storage_failed))
            } finally {
                _state.update { it.copy(storageMovePct = null) }
                poiPackStore.registerPacks()
                (routeEngine as? app.vela.core.data.ObfRouteEngine)?.shutdown()
                _state.update { it.copy(routingInstalledIds = obfStore.installedIds(), poiPackInstalledIds = poiPackStore.installedIds()) }
                refreshPlacesOverlays()
                refreshBasemapArchive()
                android.util.Log.d("VelaStorage", "move to $target ${if (ok) "done" else "not done"}")
            }
        }
    }

    fun cancelStorageMove() = regionCancel.set(true)

    fun deleteAllOfflineData() {
        viewModelScope.launch {
            kotlinx.coroutines.withContext(Dispatchers.IO) {
                runCatching { app.vela.core.data.PlaceCache.clear(placeCacheDir()) }
                runCatching { app.vela.core.data.StreetViewCache.clear(svCacheDir()) }
                runCatching { obfStore.installedIds().forEach { obfStore.delete(it) } }
                runCatching { poiPackStore.installedIds().forEach { poiPackStore.delete(it) } }
                runCatching { placesStore.installedIds().forEach { placesStore.delete(it) } }
                runCatching { basemapStore.installedIds().forEach { basemapStore.delete(it) } }
                runCatching { overlayStore.installedIds().forEach { overlayStore.delete(it) } }
                val keep = setOf("index.json", "revs.json", "dead.json")
                runCatching { cellStore.clearIndex() }
                for (folder in listOf("obf", "poipacks", "places", "basemap", "overlays", "roadfeatures", "graphs", "cells", "fuelgb", "stations")) {
                    val base = if (folder in app.vela.offline.StorageLocation.FOLDERS) app.vela.offline.StorageLocation.root(appContext) else appContext.filesDir
                    java.io.File(base, folder).listFiles()?.forEach { f ->
                        if (f.name !in keep) runCatching { if (f.isDirectory) f.deleteRecursively() else f.delete() }
                    }
                }
                // The label glyph pack only serves the offline basemap, which is gone now; it comes
                // back with the next basemap download (and heals itself if one is ever installed
                // without it).
                runCatching { app.vela.offline.GlyphPackStore.delete(appContext) }
                runCatching { app.vela.data.OsmStationFiles.forgetAll() }
            }
            (routeEngine as? app.vela.core.data.ObfRouteEngine)?.shutdown()
            kotlinx.coroutines.suspendCancellableCoroutine<Unit> { cont ->
                app.vela.offline.OfflineMaps.deleteAll(appContext) { if (cont.isActive) cont.resumeWith(Result.success(Unit)) }
            }
            clearMapCache(flash = false)
            kotlinx.coroutines.suspendCancellableCoroutine<Unit> { cont ->
                app.vela.offline.OfflineMaps.packDatabase(appContext) { if (cont.isActive) cont.resumeWith(Result.success(Unit)) }
            }
            _state.update {
                it.copy(
                    routingInstalledIds = obfStore.installedIds(), poiPackInstalledIds = poiPackStore.installedIds(), cellsInstalled = emptyList(),
                    placesOverlays = emptyList(), basemapArchive = null, buildingOverlays = emptyList(), addressOverlays = emptyList(),
                )
            }
            refreshPlacesOverlays()
            flashStatus(appContext.getString(R.string.mapvm_offline_all_deleted))
        }
    }

    /** Clear MapLibre's ambient (browsing) tile cache. Saved offline areas are untouched -
     *  clearAmbientCache only drops the cache the map filled while browsing. Packs the database
     *  after, so the cleared bytes leave the file (issue #601). The kept pin addresses go too. */
    suspend fun clearMapCache(flash: Boolean = true): Unit = kotlinx.coroutines.withContext(Dispatchers.Main) {
        kotlinx.coroutines.withContext(Dispatchers.IO) {
            clearPinAddresses()
            runCatching { webPopularTimes.clearCache() }
        }
        kotlinx.coroutines.suspendCancellableCoroutine { cont ->
            runCatching {
                org.maplibre.android.offline.OfflineManager.getInstance(appContext).clearAmbientCache(
                    object : org.maplibre.android.offline.OfflineManager.FileSourceCallback {
                        override fun onSuccess() { if (cont.isActive) cont.resumeWith(Result.success(Unit)) }
                        override fun onError(message: String) { if (cont.isActive) cont.resumeWith(Result.success(Unit)) }
                    },
                )
            }.onFailure { if (cont.isActive) cont.resumeWith(Result.success(Unit)) }
        }
        kotlinx.coroutines.suspendCancellableCoroutine { cont ->
            app.vela.offline.OfflineMaps.packDatabase(appContext) { if (cont.isActive) cont.resumeWith(Result.success(Unit)) }
        }
        if (flash) flashStatus(appContext.getString(R.string.settings_map_cache_cleared))
    }

    /**
     * The area picker (issue #609, reworked 2026-09-25 to Google's shape): Settings > Offline maps >
     * "Download an area" drops the user on the map with a frame over it ([MapUiState.areaPicking]);
     * panning and pinching choose what the frame covers, and the card under it shows [AreaPlan], the
     * live estimate. The frame's inset fractions are [AREA_FRAME_L]..[AREA_FRAME_B], shared with the
     * overlay MapScreen draws, so the bounds saved are exactly what the frame shows.
     *
     * Two very different parts: the map of the framed area, saved at FULL street detail whatever the
     * framing zoom (from two levels above it down to the vector tiles' last zoom, 14; a zoomed-out
     * frame used to save only a few coarse levels), and the region around it (routing, place pack,
     * places file, the region's map, building outlines), which only comes whole and is a checkbox.
     * The map part is an estimate: tiles counted per zoom, priced at the region's own density where
     * Vela has its map archive (its size over its box's tiles, rural tiles being far smaller than
     * city ones), else [AREA_TILE_KB]. More than [AREA_MAX_TILES] tiles is too large to save as one
     * area.
     */
    data class AreaPlan(
        val viewMb: Int,
        val region: app.vela.offline.RoutingRegion?,
        // The whole region at the size the routing offer and Offline maps give it
        // ([regionInstalledMb][app.vela.ui.settings.sections.regionInstalledMb]), and apart from it
        // the building outlines the card's whole-region choice also pulls, when not on the phone.
        val regionMb: Int,
        val regionInstalled: Boolean,
        val tiles: Int = 0,
        val tooLarge: Boolean = false,
        // The region's grid cells the frame touches and not yet on the phone (SPEC 7.6): directions
        // and places for the framed area alone, offered beside the whole region. Empty where the
        // region has no cells baked or the whole region is installed.
        val cells: List<app.vela.offline.CellStore.Cell> = emptyList(),
        val cellsMb: Int = 0,
        val bounds: DoubleArray = DoubleArray(4), // s, w, n, e
        val minZ: Double = 0.0,
        val regionOutlinesMb: Int = 0,
    ) {
        /** This plan with [region] to offer whole: [regionMb] counts what every other offer of the
         *  region counts (routing, place pack, places and map), and the building outlines stay
         *  apart in [regionOutlinesMb], so the card does not show a size no other screen gives it. */
        fun withRegion(region: app.vela.offline.RoutingRegion, pack: app.vela.offline.RoutingRegion?, extrasMb: Int, outlinesMb: Int) =
            copy(region = region, regionMb = app.vela.ui.settings.sections.regionInstalledMb(region, pack, extrasMb), regionOutlinesMb = outlinesMb)
    }

    private var areaPickJob: Job? = null
    private val tileKbByRegion = HashMap<String, Double>()

    fun startAreaPick() {
        _state.update { it.copy(areaPicking = true, areaPick = null) }
        refreshAreaPick()
    }

    fun cancelAreaPick() {
        areaPickJob?.cancel()
        _state.update { it.copy(areaPicking = false, areaPick = null) }
    }

    /** Re-estimate for the frame over the current view (called on every camera idle while picking). */
    private fun refreshAreaPick() {
        if (!_state.value.areaPicking) return
        areaPickJob?.cancel()
        areaPickJob = viewModelScope.launch { areaDownloadPlan()?.let { p -> _state.update { if (it.areaPicking) it.copy(areaPick = p) else it } } }
    }

    /** The frame's bounds inside the visible map ([viewport]): longitude is linear across the
     *  screen, latitude linear in Mercator y. */
    private fun framedBounds(v: DoubleArray): DoubleArray {
        val (s, w, n, e) = listOf(v[0], v[1], v[2], v[3])
        fun my(lat: Double) = Math.log(Math.tan(Math.PI / 4 + Math.toRadians(lat.coerceIn(-85.0511, 85.0511)) / 2))
        fun lat(y: Double) = Math.toDegrees(2 * Math.atan(Math.exp(y)) - Math.PI / 2)
        val ys = my(s); val yn = my(n)
        return doubleArrayOf(
            lat(ys + (yn - ys) * AREA_FRAME_B), w + (e - w) * AREA_FRAME_L,
            lat(yn - (yn - ys) * AREA_FRAME_T), e - (e - w) * AREA_FRAME_R,
        )
    }

    suspend fun areaDownloadPlan(): AreaPlan? {
        val v = viewport ?: return null
        val b = framedBounds(v)
        val (s, w, n, e) = listOf(b[0], b[1], b[2], b[3])
        val minZ = (Math.floor(v[4]) - 2).coerceIn(0.0, 14.0)
        // Street detail at any frame size: every zoom down to the vector tiles' last (14); closer
        // zooms draw from those, so nothing past 14 is fetched.
        val tiles = (minZ.toInt()..14).sumOf { z -> tileCount(s, w, n, e, z) }
        val lat = (s + n) / 2; val lng = (w + e) / 2
        val kb = areaTileKb(lat, lng)
        val viewMb = maxOf(1, Math.round(tiles * kb / 1024.0).toInt())
        val base = AreaPlan(viewMb, null, 0, false, tiles, tiles > AREA_MAX_TILES, bounds = b, minZ = minZ)
        val regions = _state.value.routingRegions.ifEmpty {
            runCatching { regionCatalog.manifest(app.vela.core.config.VelaLinks.obfManifest()) }.getOrDefault(emptyList())
                .also { rs -> if (rs.isNotEmpty()) _state.update { it.copy(routingRegions = rs) } }
        }
        // The specific region, or a bigger one already on the phone (a whole state beside its parts).
        val pick = app.vela.offline.RegionPick.routing(regions, lat, lng, obfStore.installedIds()) ?: return base
        val region = pick.region
        if (pick.installed) return base.copy(region = region, regionInstalled = true)
        if (_state.value.poiPackRegions.isEmpty()) {
            val packs = runCatching { poiPackStore.manifest(app.vela.core.config.VelaLinks.poiPackManifest()) }.getOrDefault(emptyList())
            _state.update { it.copy(poiPackRegions = packs) }
        }
        val pack = _state.value.poiPackRegions.firstOrNull { it.id == region.id }
        val extras = regionExtrasMb(listOf(region))[region.id] ?: 0
        val overlayMb = runCatching {
            overlayStore.manifest(app.vela.core.config.VelaLinks.overlayManifest())
                .filter { it.covers(lat, lng) }.minByOrNull { it.boxArea() }
                ?.takeIf { it.id !in overlayStore.installedIds() }?.sizeMb ?: 0
        }.getOrDefault(0)
        val installedCells = cellStore.installedIds()
        val cells = runCatching { cellStore.manifest(app.vela.core.config.VelaLinks.cellsManifest()) }.getOrDefault(emptyList())
            .filter { it.regionId == region.id && it.id !in installedCells }
            .let { cellStore.cellsFor(it, s, w, n, e) }
        return base.withRegion(region, pack, extras, overlayMb).copy(
            cells = cells, cellsMb = Math.round(cells.sumOf { it.installedMb }).toInt(),
        )
    }

    /** KB per saved tile around ([lat],[lng]): the covering map archive's size over the tiles in its
     *  box (z0-14), within 10-170 KB; [AREA_TILE_KB] where Vela has no archive for the place. */
    private suspend fun areaTileKb(lat: Double, lng: Double): Double {
        val archive = runCatching { basemapStore.manifest(app.vela.core.config.VelaLinks.basemapManifest()) }.getOrDefault(emptyList())
            .filter { it.covers(lat, lng) }.minByOrNull { it.area() } ?: return AREA_TILE_KB
        return tileKbByRegion.getOrPut(archive.id) {
            val t = (0..14).sumOf { z -> tileCount(archive.s, archive.w, archive.n, archive.e, z).toLong() }
            if (t <= 0) AREA_TILE_KB else (archive.sizeMb * 1024.0 / t).coerceIn(10.0, 170.0)
        }
    }

    /** Web-mercator tiles covering the box at zoom [z]. */
    private fun tileCount(s: Double, w: Double, n: Double, e: Double, z: Int): Int {
        val scale = 1 shl z
        fun x(lng: Double) = ((lng + 180.0) / 360.0 * scale).toInt().coerceIn(0, scale - 1)
        fun y(lat: Double): Int {
            val r = Math.toRadians(lat.coerceIn(-85.0511, 85.0511))
            return ((1 - Math.log(Math.tan(r) + 1 / Math.cos(r)) / Math.PI) / 2 * scale).toInt().coerceIn(0, scale - 1)
        }
        return (x(e) - x(w) + 1) * (y(s) - y(n) + 1)
    }

    /** Save the framed area ([MapUiState.areaPick]), plus the region around it when [withRegion],
     *  or only the region's grid cells the frame touches when [withCells] (SPEC 7.6). */
    fun downloadPickedArea(withRegion: Boolean, withCells: Boolean = false) {
        val plan = _state.value.areaPick ?: return
        if (plan.tooLarge || _state.value.areaDownloadPct != null) return // one area at a time
        cancelAreaPick()
        val (s, w, n, e) = listOf(plan.bounds[0], plan.bounds[1], plan.bounds[2], plan.bounds[3])
        val bounds = org.maplibre.android.geometry.LatLngBounds.from(n, e, s, w)
        // The coordinate name is STORED metadata (it is what tells two saved areas apart in the
        // Settings list) - it is deliberately NOT shown in any banner (user 2026-07-23: the raw
        // coords flashing over the progress card read as a second, junk banner).
        val name = "Area near %.2f, %.2f".format((s + n) / 2, (w + e) / 2)
        val label = appContext.getString(R.string.download_label_map_data)
        _state.update { it.copy(areaDownloadPct = 0) }
        // Tile downloads are MapLibre's own machinery (not downloadLaunch), so they hold the
        // background-download keeper directly for their duration (issue #212).
        app.vela.download.DownloadService.begin(appContext, label)
        app.vela.offline.OfflineMaps.download(
            appContext, _state.value.styleUri, bounds, plan.minZ, 16.0, name,
            onCreated = { areaRegion = it },
            onProgress = { pct -> _state.update { st -> st.copy(areaDownloadPct = pct) } },
        ) { reason ->
            areaRegion = null
            app.vela.download.DownloadService.end(appContext, label)
            _state.update { it.copy(areaDownloadPct = null) }
            showStatus(
                appContext.getString(
                    when (reason) {
                        app.vela.offline.OfflineMaps.DoneReason.SAVED -> R.string.offline_area_saved
                        app.vela.offline.OfflineMaps.DoneReason.FAILED -> R.string.offline_area_failed
                        app.vela.offline.OfflineMaps.DoneReason.TOO_LARGE -> R.string.offline_area_too_large
                    },
                ),
            )
        }
        // The region part: routing, places, the region's map and building outlines only come
        // whole, so it is the user's choice on the picker's card, not a silent extra.
        if (withRegion) {
            downloadOfflinePois(s, w, n, e)
            downloadRoutingForArea((s + n) / 2, (w + e) / 2)
        } else if (withCells && plan.cells.isNotEmpty()) {
            downloadCells(plan.cells)
        }
    }

    /**
     * Pull [cells] one after another under the region download card (SPEC 7.6): each zip installs
     * its obf, place pack and places slice into the same stores a region download fills, so
     * routing, offline search and the places layer pick them up with no further step. The map of
     * the framed area is the picker's own tile save; the cells add directions and places for it.
     * Cancel is the card's; a canceled or failed cell leaves the ones before it installed.
     */
    private fun downloadCells(cells: List<app.vela.offline.CellStore.Cell>) {
        if (_state.value.routingDownloadingId != null) return
        val name = cells.first().regionName
        regionCancel.set(false)
        _state.update { it.copy(routingDownloadingId = CELLS_DOWNLOAD_ID, routingDownloadPct = 0, regionDownloadName = name) }
        downloadLaunch(name) {
            var got = 0
            try {
                for ((i, cell) in cells.withIndex()) {
                    if (regionCancel.get()) break
                    _state.update {
                        it.copy(routingDownloadPct = 0, regionDownloadName = appContext.getString(R.string.mapvm_cells_progress, name, i + 1, cells.size))
                    }
                    val ok = cellStore.download(cell, active = { !regionCancel.get() }) { pct -> _state.update { it.copy(routingDownloadPct = pct) } }
                    if (ok) got++ else if (!regionCancel.get()) break
                }
            } finally {
                poiPackStore.registerPacks()
                (routeEngine as? app.vela.core.data.ObfRouteEngine)?.shutdown() // re-read the region index with the new cells
                _state.update {
                    it.copy(
                        routingDownloadingId = null, regionDownloadName = null,
                        routingInstalledIds = obfStore.installedIds(), poiPackInstalledIds = poiPackStore.installedIds(),
                        cellsInstalled = cellStore.installed(),
                        cellUpdates = it.cellUpdates.mapValues { (_, cs) -> cs.filter { c -> cells.none { d -> d.id == c.id } } }.filterValues { cs -> cs.isNotEmpty() },
                    )
                }
                refreshPlacesOverlays()
                android.util.Log.i("VelaRegion", "cells $name: $got of ${cells.size} canceled=${regionCancel.get()}")
                if (!regionCancel.get()) {
                    showStatus(appContext.getString(if (got == cells.size) R.string.mapvm_cells_ready else R.string.mapvm_cells_incomplete, name))
                }
            }
        }
    }

    /** Remove every grid cell of [regionId] (Offline maps > Downloaded). */
    fun deleteCellRegion(regionId: String) {
        viewModelScope.launch {
            kotlinx.coroutines.withContext(Dispatchers.IO) { cellStore.deleteRegion(regionId) }
            (routeEngine as? app.vela.core.data.ObfRouteEngine)?.shutdown()
            _state.update {
                it.copy(routingInstalledIds = obfStore.installedIds(), poiPackInstalledIds = poiPackStore.installedIds(), cellsInstalled = cellStore.installed())
            }
            refreshPlacesOverlays()
            showStatus(appContext.getString(R.string.mapvm_offline_routing_removed))
        }
    }

    /** Saving an area offline also pulls the routing graph for the region that CONTAINS it (if one is
     *  catalogd + not already installed) — so "offline for this area" means map AND navigation, one tap. */
    private fun downloadRoutingForArea(lat: Double, lng: Double) {
        downloadLaunch(appContext.getString(R.string.download_label_map_data)) {
            val regions = _state.value.routingRegions.ifEmpty {
                regionCatalog.manifest(app.vela.core.config.VelaLinks.obfManifest())
                    .also { rs -> _state.update { it.copy(routingRegions = rs) } }
            }
            // smallest covering box = the specific region for this area (boxes overlap at borders; a big
            // neighbor like British Columbia shouldn't be grabbed for a the metro download), unless a
            // bigger covering region is already installed
            val pick = app.vela.offline.RegionPick.routing(regions, lat, lng, obfStore.installedIds()) ?: return@downloadLaunch
            if (pick.installed || _state.value.routingDownloadingId != null) return@downloadLaunch
            downloadRoutingGraph(pick.region) // shows its own progress + status
        }
        downloadOverlayForArea(lat, lng) // also grab the open building-footprint overlay for this area
        if (app.vela.ui.MapPoiPrefs.placesWithDownloads.value) downloadPlacesForArea(lat, lng) // and the places archive, so the map's businesses show offline
        downloadBasemapForArea(lat, lng) // and the region's basemap, so the map draws past the saved viewport
    }

    /** Download the open building-footprint overlay (Microsoft, ODbL) covering ([lat],[lng]) alongside the
     *  offline map + routing for this area — fills the map's building gaps where OSM is thin. Best-effort +
     *  silent (a background enhancement, not the reason the user tapped download). Smallest covering box wins,
     *  same rule as routing. */
    private fun downloadOverlayForArea(lat: Double, lng: Double) {
        downloadLaunch(appContext.getString(R.string.download_label_map_data)) {
            val regions = overlayStore.manifest(app.vela.core.config.VelaLinks.overlayManifest())
            val region = regions.filter { it.covers(lat, lng) }
                .minByOrNull { (it.n - it.s) * (it.e - it.w) } ?: return@downloadLaunch
            if (region.id in overlayStore.installedIds()) return@downloadLaunch
            overlayStore.download(region) { }
            refreshBuildingOverlays()
        }
    }

    /** Every places archive that belongs to [region]: the ones whose box center falls inside it. The
     *  places catalog is cut finer than the older routing catalog (German states, French regions,
     *  Brazil's five regions), so a whole-country download on that catalog pulls all its pieces, and
     *  a state or province download on the finer catalog pulls just its own. Best-effort and silent. */
    /** The places or basemap archives a region download pulls: the archive with the region's own id,
     *  else every piece whose center lies inside [region] (a country baked in pieces); a region with
     *  no piece of its own inside (a small country inside a bigger box)
     *  still gets the smallest archive covering its center. */
    private fun archivesFor(region: app.vela.offline.RoutingRegion, regions: List<app.vela.offline.PmtilesRegionStore.Region>): List<app.vela.offline.PmtilesRegionStore.Region> {
        // The bakes share region ids, so the matching archive is the answer. The center rule alone
        // also pulled every archive whose center fell in the region's buffered box: a Northern
        // California download took the whole-state places file, a city test bake and Nevada's
        // places and map (1.5 GB for an 800 MB region, 2026-09-17).
        regions.firstOrNull { it.id == region.id }?.let { return listOf(it) }
        val inside = regions.filter { p -> region.covers((p.s + p.n) / 2, (p.w + p.e) / 2) }
        return inside.ifEmpty {
            listOfNotNull(regions.filter { it.covers((region.s + region.n) / 2, (region.w + region.e) / 2) }.minByOrNull { it.area() })
        }
    }

    /** What a region download adds on top of the routing file and place pack: the places archive
     *  (when that setting is on), the offline map and the station table, in MB, per routing region
     *  id. The Offline page and the routing offer add it to their size, which used to show routing and search only
     *  (a Northern California download read 126 MB and installed about 800). */
    private suspend fun regionExtrasMb(routing: List<app.vela.offline.RoutingRegion>): Map<String, Int> {
        // Read past a recent miss, or the sizes leave out the map and places.
        val places = if (app.vela.ui.MapPoiPrefs.placesWithDownloads.value) {
            runCatching { placesStore.manifestOrNull(app.vela.core.config.VelaLinks.placesManifest()) }.getOrNull().orEmpty()
        } else emptyList()
        val maps = runCatching { basemapStore.manifestOrNull(app.vela.core.config.VelaLinks.basemapManifest()) }.getOrNull().orEmpty()
        val stationsKb = runCatching { app.vela.data.OsmStationFiles.sizesKb(appContext) }.getOrDefault(emptyMap())
        return routing.associate { r ->
            r.id to ((archivesFor(r, places) + archivesFor(r, maps)).sumOf { it.sizeMb } + (stationsKb[r.id] ?: 0) / 1024.0).toInt()
        }
    }

    /** The whole planet at low zoom, fetched once alongside the first offline download (about
     *  11 MB). It is the floor under the basemap pick: away from a saved region, losing the
     *  network draws a coarse world instead of an empty screen. Best effort and silent - it is an
     *  improvement on nothing, so failing to get it changes nothing. */
    private suspend fun ensureWorldBasemap() {
        runCatching { basemapStore.ensureWorld(app.vela.core.config.VelaLinks.worldBasemap()) }
    }

    /** The smallest basemap archive covering ([lat],[lng]), pulled with a viewport download. */
    private fun downloadBasemapForArea(lat: Double, lng: Double) {
        downloadLaunch(appContext.getString(R.string.download_label_map_data)) {
            val pick = app.vela.offline.RegionPick.archive(
                basemapStore.manifest(app.vela.core.config.VelaLinks.basemapManifest()), lat, lng,
                basemapStore.installedIds(), skip = setOf(app.vela.offline.BasemapTileStore.WORLD_ID),
            ) ?: return@downloadLaunch
            if (pick.installed) return@downloadLaunch
            val region = pick.region
            if (basemapStore.download(region) { }) {
                app.vela.offline.GlyphPackStore.ensureInstalled(appContext, http)
                ensureWorldBasemap()
                refreshBasemapArchive()
            }
        }
    }

    /** The open places archive covering ([lat],[lng]), pulled with a viewport download so the map's
     *  businesses draw offline. Best-effort and silent, like the building overlay. */
    private fun downloadPlacesForArea(lat: Double, lng: Double) {
        downloadLaunch(appContext.getString(R.string.download_label_map_data)) {
            val regions = placesStore.manifest(app.vela.core.config.VelaLinks.placesManifest())
            val pick = app.vela.offline.RegionPick.archive(regions, lat, lng, placesStore.installedIds()) ?: return@downloadLaunch
            if (pick.installed) return@downloadLaunch
            placesStore.download(pick.region) { }
            refreshPlacesOverlays()
        }
    }

    @Volatile
    private var overlayManifestCache: List<app.vela.offline.RoutingRegion>? = null

    /**
     * Compute the building-footprint overlay sources for the map to render BENEATH OSM, as full `pmtiles://`
     * URIs. Downloaded regions render from their local file (offline-safe); the region covering the CURRENT
     * VIEW that isn't downloaded is STREAMED straight from its hosted `.pmtiles` over HTTP — PMTiles range
     * requests fetch only the visible tiles (a few KB), so footprints appear as you pan with **no download**
     * (the manual download is now only for going fully offline). Called on every camera-idle ([center] = the
     * view center) so the streamed region follows the map; a failed fetch when offline is harmless (MapLibre
     * just shows no tiles, and any downloaded local overlay still renders). De-duped so panning within one
     * region doesn't churn the map sources.
     */
    private fun refreshBuildingOverlays(center: LatLng? = mapCenter ?: _state.value.myLocation) {
        // Hard off switch (Settings → Advanced → Fill missing buildings). When off, clear any layers
        // already streamed and skip the whole thing - OSM buildings are untouched.
        if (!app.vela.ui.BuildingOverlay.on.value) {
            if (_state.value.buildingOverlays.isNotEmpty()) _state.update { it.copy(buildingOverlays = emptyList()) }
            return
        }
        viewModelScope.launch {
            val installed = overlayStore.installed() // id -> local .pmtiles File
            val uris = installed.values.map { "pmtiles://file://${it.absolutePath}" }.toMutableList()
            center?.let { c ->
                runCatching {
                    val man = overlayManifestCache
                        ?: overlayStore.manifest(app.vela.core.config.VelaLinks.overlayManifest()).also { overlayManifestCache = it }
                    // Stream the UNION of covering regions (smallest-first, capped), not just the single
                    // smallest: a neighbor's rectangular bbox can spill across an irregular border AND be
                    // smaller — Kansas's box crosses the Missouri River, covers all of NW Missouri (St Joseph)
                    // and beats Missouri's box, but kansas.pmtiles is EMPTY east of the river → no footprints
                    // (probed: the doll-museum tile has 413 features in missouri.pmtiles, 36 river-bank scraps
                    // in kansas's). With both streamed, whichever archive has the data paints; the empty one's
                    // range requests cost ~nothing. Cap 3 bounds pathological corner overlaps.
                    // With a DOWNLOADED overlay among them, the others are not streamed: a country's
                    // box reaches far over its neighbor's border, and its archive, empty there, was
                    // still asked for every tile (thousands of requests a minute while panning a
                    // downloaded state, Pixel 9 log 2026-10-05). The spill case above then needs the
                    // right region downloaded, which is what the download offers.
                    val covering = man.filter { it.covers(c.lat, c.lng) }.sortedBy { it.boxArea() }.take(3)
                    if (covering.none { it.id in installed.keys }) {
                        covering.forEach { uris.add("pmtiles://${it.url}") } // stream over HTTP range requests
                    }
                }
            }
            val distinct = uris.distinct()
            if (distinct != _state.value.buildingOverlays) _state.update { it.copy(buildingOverlays = distinct) }
        }
    }

    /** Stream the posted-speed-limit overlay covering [center] so the map can read a limit under the puck
     *  ("Speed B"). Streaming-only (no download): MapLibre range-fetches the visible tiles. De-duped so
     *  panning within one region doesn't churn the source. */
    /** The open-data places layer for [center] (beta setting): installed archives plus streamed
     *  manifest regions. Empty when the setting is off, which also hands the dots back to Google. */
    /** The installed basemap archive for [center], if any. Cheap (a folder listing), runs with the
     *  places refresh on camera idle and after every download or delete. */
    private fun refreshBasemapArchive(center: LatLng? = mapCenter ?: _state.value.myLocation) {
        // Off the main thread: picking the archive now reads a directory page and one tile out of
        // each candidate file to see whether it actually draws the map there (issue #552). The
        // answers are memoized, so this is a handful of small reads on the first look at an area.
        basemapArchiveJob?.cancel()
        basemapArchiveJob = viewModelScope.launch(Dispatchers.IO) { pickBasemapArchive(center) }
    }

    private var basemapArchiveJob: Job? = null
    /** The region picked first while several are joined (#902): kept as the mounted one. */
    @Volatile private var joinedFirst: java.io.File? = null

    override fun onCleared() {
        app.vela.offline.EngineOnline.hold("phone", false)
        super.onCleared()
    }
    private var lastBasemapSwapMs = 0L
    private var glyphRefreshTried = false // one stale-glyph-pack refresh attempt per run

    private suspend fun pickBasemapArchive(center: LatLng?) {
        // Keep the online tile hook's list of downloaded files current (cheap, and this runs after
        // every download, delete and camera settle).
        app.vela.offline.LocalBasemapTiles.refresh(
            basemapStore.installed(), app.vela.offline.BasemapTileStore.WORLD_ID, app.vela.offline.BasemapTileStore.FULL_MAP_ZOOM,
        )
        val mountedNow = if (app.vela.offline.BasemapPick.joinedParts(_state.value.basemapArchive) != null) joinedFirst
            else _state.value.basemapArchive?.takeIf { app.vela.offline.BasemapPick.mounts(it) }
                ?.removePrefix("pmtiles://file://")?.let { java.io.File(it) }
        val corners = viewport?.let { v -> listOf(LatLng(v[0], v[1]), LatLng(v[0], v[3]), LatLng(v[2], v[1]), LatLng(v[2], v[3])) }.orEmpty()
        // Offline the archive in use is kept while any of the view is still inside it: there is
        // nothing to stream in its place (issue #552, fourth round). "Offline" here also means a
        // network that never reached the internet (not VALIDATED): a car head unit joined to a car
        // Wi-Fi or a phone hotspot with no data reports INTERNET capability, Vela called that
        // online, dropped the downloaded map for streamed tiles that could not load, and drew gray
        // with the places on top (user's stereo, 2026-09-26: roads for a moment at start, then
        // gray, the whole state downloaded).
        val validated = isValidated()
        val cantStream = _state.value.offline || !validated
        // ONLINE THE MAP STREAMS (user 2026-10-02): mounting a downloaded archive online swapped the
        // whole style in and out at every edge of the downloaded data, a full reload and a visible
        // flicker each time (zooming far out from inside a region did it twice). A downloaded map
        // is for when streaming cannot work.
        val file = if (!cantStream) null else basemapStore.installedFor(center, mountedNow, corners, keepMounted = true)
        // A SHALLOW archive (baked a zoom level short because the full bake would pass GitHub's
        // 2 GiB asset limit) draws as a blurred version of the same map once you are past its
        // depth, so a download made the map worse than streaming (issue #552). Online, the streamed
        // tiles win; offline it is still far better than an empty screen.
        val shallow = file != null &&
            (basemapStore.maxZoomOf(file) ?: app.vela.offline.BasemapTileStore.FULL_MAP_ZOOM) < app.vela.offline.BasemapTileStore.FULL_MAP_ZOOM
        // On a drive, the map saved along the route (OfflineMaps.saveRouteStrip) has the streets a
        // shallow archive lacks, so offline the streamed map stays while the view is on it.
        val onStrip = _state.value.navigating && center != null && app.vela.offline.OfflineMaps.stripCovers(center)
        // Away from every downloaded region the pick is the world file, which has no roads. Past
        // its depth the streamed map stays instead, so MapLibre's tile cache draws the streets seen
        // online. That style keeps the streamed source and needs the fonts and sprite on disk and
        // the look's streamed style on disk: the bundled Liberty pins an older tile snapshot than
        // the one the cache holds (SPEC 7.2, Basemap, offline).
        val world = file != null && app.vela.offline.PmtilesRegionStore.idOf(file) == app.vela.offline.BasemapTileStore.WORLD_ID
        val zoom = viewport?.getOrNull(4) ?: _state.value.startZoom ?: app.vela.ui.StartView.HOME_ZOOM
        val cachedOn = app.vela.ui.AppTune.on("offlineCachedStreets", true)
        val worldBelow = app.vela.ui.AppTune.value("offlineCachedStreetsZoom", OFFLINE_WORLD_BELOW_ZOOM).coerceIn(0.0, 22.0)
        val filesReady = app.vela.offline.GlyphPackStore.installed(appContext) &&
            MapFonts.effective(app.vela.ui.MapLook.style.value.uri).startsWith("file://")
        val use = app.vela.offline.BasemapPick.use(
            cantStream = cantStream,
            file = when { file == null -> app.vela.offline.BasemapPick.FileKind.NONE; world -> app.vela.offline.BasemapPick.FileKind.WORLD; else -> app.vela.offline.BasemapPick.FileKind.REGION },
            shallow = shallow, onStrip = onStrip, zoom = zoom,
            cachedOn = cachedOn, worldBelowZoom = worldBelow, filesReady = filesReady,
        )
        if (shallow && !world) android.util.Log.i("VelaBasemap", "installed basemap is shallow (max zoom < ${app.vela.offline.BasemapTileStore.FULL_MAP_ZOOM}); using it only offline")
        // Another downloaded region on screen beside the one picked (#902): the map draws from all
        // of them through the file-tile hook, which joins the tiles across the border, instead of
        // leaving the neighbor blank.
        val others = if (use == app.vela.offline.BasemapPick.Use.MOUNT && file != null && !world && !shallow &&
            app.vela.ui.AppTune.on("offlineJoinRegions", true)
        ) runCatching { basemapStore.othersInView(file, center, corners) }.getOrDefault(emptyList()) else emptyList()
        val uri = when (use) {
            app.vela.offline.BasemapPick.Use.MOUNT -> file?.let { f ->
                if (others.isEmpty()) "pmtiles://file://${f.absolutePath}"
                else {
                    val id = app.vela.offline.PmtilesRegionStore.idOf(f)
                    val depth = (listOf(f) + others).mapNotNull { basemapStore.maxZoomOf(it) }.minOrNull()
                        ?: app.vela.offline.BasemapTileStore.FULL_MAP_ZOOM
                    app.vela.offline.BasemapPick.joined(app.vela.offline.LocalBasemapTiles.fileTiles(id), depth)
                }
            }
            app.vela.offline.BasemapPick.Use.CACHED -> app.vela.offline.BasemapPick.CACHED
            app.vela.offline.BasemapPick.Use.STREAM -> null
        }
        joinedFirst = if (others.isNotEmpty()) file else null
        if (uri != _state.value.basemapArchive) {
            // Swapping the source re-points every basemap layer, which re-tiles and re-lays out the
            // whole map: a visible freeze. At the edge of a downloaded region the honest answer
            // genuinely changes as the view crosses the data, so without a floor on how often that
            // can happen, panning along the border stutters on every camera idle (issue #552,
            // HirschBerge). A newer camera idle cancels this job outright, so waiting here can only
            // ever delay a swap the view still wants.
            val since = android.os.SystemClock.elapsedRealtime() - lastBasemapSwapMs
            if (since < BASEMAP_SWAP_COOLDOWN_MS) kotlinx.coroutines.delay(BASEMAP_SWAP_COOLDOWN_MS - since)
            lastBasemapSwapMs = android.os.SystemClock.elapsedRealtime()
            val fonts = app.vela.offline.GlyphPackStore.installed(appContext)
            val shown = when {
                use == app.vela.offline.BasemapPick.Use.CACHED -> "streamed, from the map cache"
                others.isNotEmpty() -> "${others.size + 1} downloaded regions joined"
                else -> uri?.substringAfterLast('/') ?: "none"
            }
            val why = "offline basemap for the view: $shown " +
                "(offline=${_state.value.offline} validated=$validated shallow=$shallow glyphs=$fonts " +
                "cachedStreets=$cachedOn filesReady=$filesReady zoom=${kotlin.math.round(zoom * 10) / 10} worldBelow=$worldBelow)"
            android.util.Log.i("VelaBasemap", why)
            diag.record("basemap", why) // so a Diagnostics export says why a map went gray
            _state.update { it.copy(basemapArchive = uri) }
            // The joined source's tiles are HTTP requests a hook answers, which MapLibre holds while
            // it thinks there is no network.
            app.vela.offline.EngineOnline.hold("phone", app.vela.offline.BasemapPick.joinedParts(uri) != null)
            // An archive without the glyph pack (an interrupted first download) heals itself the
            // next time there is a connection: labels need the pack, and without it the tiles
            // with labels never complete offline.
            if (uri != null && !fonts) {
                viewModelScope.launch(Dispatchers.IO) { app.vela.offline.GlyphPackStore.ensureInstalled(appContext, http) }
            }
            // An older glyph set on disk is replaced once per run, on an unmetered validated link
            // (the pack is about 65 MB): the offline map's labels then match the online ones.
            if (fonts && validated && !glyphRefreshTried && app.vela.offline.GlyphPackStore.stale(appContext)) {
                val cm = appContext.getSystemService(android.content.Context.CONNECTIVITY_SERVICE) as? android.net.ConnectivityManager
                if (cm != null && !cm.isActiveNetworkMetered) {
                    glyphRefreshTried = true
                    viewModelScope.launch(Dispatchers.IO) { app.vela.offline.GlyphPackStore.ensureInstalled(appContext, http, refresh = true) }
                }
            }
        }
    }

    private var placesLookedUp = false

    private fun refreshPlacesOverlays(center: LatLng? = mapCenter ?: _state.value.myLocation) {
        refreshBasemapArchive(center)
        // "Show places on the map" is the MASTER switch and the open layer has to obey it too
        // (issue #597). It predates this layer, so it only ever cleared the ambient dots and hid
        // the OSM business icons; once the open source became the fleet default, turning the
        // switch off left the very places it is meant to hide still drawn.
        if (!app.vela.ui.MapPoiPrefs.openPlaces || !app.vela.ui.MapPoiPrefs.showPois.value) {
            // placesOneSet goes too: it hides the basemap's parks and temples, and with the open layer
            // off nothing else draws them (a switch to Google places mid-session left them hidden).
            if (_state.value.placesOverlays.isNotEmpty() || _state.value.placesPending || _state.value.placesOneSet) {
                _state.update { it.copy(placesOverlays = emptyList(), placesPending = false, placesOneSet = false) }
            }
            return
        }
        // Only the very first lookup is "pending": the manifest is memoized after it, so later
        // lookups answer at once and a pan never flips the OSM business icons back and forth.
        if (!placesLookedUp) _state.update { it.copy(placesPending = true) }
        viewModelScope.launch {
            val view = viewport?.let { doubleArrayOf(it[0], it[1], it[2], it[3]) }
            val pick = runCatching { placesStore.sourcesFor(center, app.vela.core.config.VelaLinks.placesManifest(), view) }
                .getOrDefault(app.vela.offline.PmtilesRegionStore.Pick(emptyList(), 0))
            val uris = pick.uris
            placesLookedUp = true
            // ONE SET OF MAP POINTS (2026-09-22): an archive baked on or after `placesOneSetRev`
            // carries OSM's landmarks, so the basemap's copy of them hides. A calibration dial, off
            // until the world rebake has run (an older archive has no landmarks, and hiding the
            // basemap points over it would lose every park and temple).
            // Compiled default = the world rebake's rev (2026-09-24): the calibration that carries it
            // only reaches phones from main, so a build ahead of main kept the basemap's dense OSM
            // points under Manhattan and crawled below 200 ft. Older archives are still protected.
            val oneSetRev = app.vela.ui.AppTune.value("placesOneSetRev", 20_260_923.0).toInt()
            val oneSet = uris.isNotEmpty() && pick.rev >= oneSetRev
            if (uris != _state.value.placesOverlays || _state.value.placesPending || oneSet != _state.value.placesOneSet) {
                _state.update { it.copy(placesOverlays = uris, placesPending = false, placesOneSet = oneSet) }
            }
        }
    }

    /** Whether a downloaded region really holds the roads at [p] ([app.vela.data.RoadLimit.holdsRoads],
     *  the rule the car's sign uses too). */
    private fun limitsOnPhone(p: LatLng): Boolean {
        val st = _state.value
        return app.vela.data.RoadLimit.holdsRoads(p, st.cellsInstalled, st.routingRegions, st.routingInstalledIds) {
            runCatching { routeEngine.covers(p, p, TravelMode.DRIVE) }.getOrDefault(false)
        }
    }

    /** A blocking posted-limit lookup for points on the route ahead (the speed limit drop warning),
     *  with the badge's choice of source at each point: the downloaded region where it holds the
     *  roads, else the streamed archives covering [near]. Call the result off the main thread. */
    private suspend fun roadLimitLookup(near: LatLng): (LatLng) -> Double? {
        val uris = runCatching { maxspeedStore.sourcesFor(near, app.vela.core.config.VelaLinks.maxspeedManifest()) }.getOrDefault(emptyList())
        return { p ->
            if (limitsOnPhone(p)) runCatching { routeEngine.currentRoadLimit(p.lat, p.lng) }.getOrNull()
            else if (uris.isEmpty()) null
            else runCatching { app.vela.data.StreamedSpeedLimit.limitAt(uris, p.lat, p.lng) }.getOrNull()
        }
    }

    private fun refreshMaxspeedOverlay(center: LatLng? = mapCenter ?: _state.value.myLocation) {
        if (_state.value.replaying && !_state.value.demoDriving) {
            if (_state.value.maxspeedOverlays.isNotEmpty() || _state.value.speedLimitOverlayKmh != null) {
                lastOverlayLimitHitLoc = null
                _state.update { it.copy(maxspeedOverlays = emptyList(), speedLimitOverlayKmh = null) }
            }
            return
        }
        val c = center ?: return
        viewModelScope.launch {
            // A downloaded region answers the limit from the phone (the badge reads it first), so
            // the streamed copy is not mounted over it: a drive across a downloaded state made
            // thousands of range requests a minute for limits it already had, most of them while
            // the map was being dragged (Pixel 9 log, 2026-10-05).
            val onDevice = limitsOnPhone(c)
            val uris = if (onDevice) emptyList() else runCatching { maxspeedStore.sourcesFor(c, app.vela.core.config.VelaLinks.maxspeedManifest()) }.getOrDefault(emptyList())
            if (_state.value.replaying && !_state.value.demoDriving) return@launch
            if (uris != _state.value.maxspeedOverlays || (uris.isEmpty() && _state.value.speedLimitOverlayKmh != null)) {
                if (uris.isEmpty()) lastOverlayLimitHitLoc = null
                _state.update {
                    if (it.replaying && !it.demoDriving) return@update it
                    it.copy(
                        maxspeedOverlays = uris,
                        speedLimitOverlayKmh = if (uris.isEmpty()) null else it.speedLimitOverlayKmh,
                    )
                }
            }
        }
    }

    /** The map reports the posted limit (km/h, or null) it read from the streaming overlay layer at
     *  [sampledAt]. Only the online source; the offline graph fills [speedLimitKmh] directly. */
    fun onOverlayRoadLimit(kmh: Double?, sampledAt: LatLng? = null) {
        val before = _state.value
        if (before.replaying && !before.demoDriving) return
        val here = before.myLocation
        val resolved = if (before.maxspeedOverlays.isEmpty()) {
            app.vela.offline.MaxspeedOverlayStore.ResolvedLimit(null, null)
        } else {
            val keepAllowed = before.navigating || app.vela.ui.DrivingMode.on.value || (before.mySpeed ?: 0f) >= 1.5f
            app.vela.offline.MaxspeedOverlayStore.resolveLimitSample(
                sampledKmh = kmh,
                sampledAt = sampledAt,
                latestHere = here,
                prevKmh = before.speedLimitOverlayKmh,
                prevHitAt = lastOverlayLimitHitLoc,
                keepForGapAllowed = keepAllowed,
                forgetM = app.vela.data.RoadLimit.STREAMED_FORGET_M,
            )
        }
        lastOverlayLimitHitLoc = resolved.hitLoc
        val effectiveKmh = resolved.kmh
        if (effectiveKmh != before.speedLimitOverlayKmh) {
            android.util.Log.i("VelaSpeedB", "overlay maxspeed=$effectiveKmh km/h (offline=${before.speedLimitKmh})")
            _state.update { it.copy(speedLimitOverlayKmh = effectiveKmh) }
        }
    }

    fun refreshUpcomingSpeedLimit() {
        nav.refreshRouteLimits()
    }

    @Volatile
    private var addressManifestCache: List<app.vela.offline.RoutingRegion>? = null

    /**
     * House-number (address-point) overlay, streamed for the region in view — footprints get their numbers
     * where OSM has no `addr:housenumber` (OpenAddresses data as a PMTiles of points; rendered as a
     * SymbolLayer of numbers at high zoom). Streaming-only for now (a few KB of tiles per view, no download);
     * reuses `overlayStore.manifest` (manifest-URL-agnostic) against `ADDRESS_MANIFEST_URL`. De-duped.
     */
    private fun refreshAddressOverlays(center: LatLng? = mapCenter ?: _state.value.myLocation) {
        val c = center ?: return
        // House-number labels are browse furniture for a CAR: during drive-nav the layers are
        // hidden anyway (the declutter effect), so skip the per-viewport manifest/source churn too
        // (battery). Walking/biking keeps them - you navigate TO house numbers on foot.
        if (_state.value.navigating && _state.value.travelMode == TravelMode.DRIVE) return
        viewModelScope.launch {
            runCatching {
                val man = addressManifestCache
                    ?: overlayStore.manifest(app.vela.core.config.VelaLinks.addressManifest()).also { addressManifestCache = it }
                // UNION of covering regions, same rule (and reason) as refreshBuildingOverlays: a spilled
                // rectangular bbox from a neighbor state (Kansas over NW Missouri) can be the smallest cover
                // while its archive is empty there — stream up to the 3 smallest covers so the one with data wins.
                val list = man.filter { it.covers(c.lat, c.lng) }
                    .sortedBy { it.boxArea() }
                    .take(3)
                    .map { "pmtiles://${it.url}" }
                if (list != _state.value.addressOverlays) _state.update { it.copy(addressOverlays = list) }
            }
        }
    }

    private var controlsJob: Job? = null
    // The in-drive stop card's detour check. Cancelled by a newer tap, the confirm and the dismiss.
    private var navTapDetourJob: Job? = null
    private var controlsBox: DoubleArray? = null // [s,w,n,e] of the last fetched (padded) box
    private var flockBox: DoubleArray? = null
    private var flockRoutesKey = 0 // which routes the camera layer was last filtered to (0 = none)
    private var flockOnRoute: List<app.vela.core.data.AlprCamera>? = null // the cameras on those routes, once worked out
    private var flockOnRouteJobKey = 0 // the route set that work was started for
    private var transitStopsBox: DoubleArray? = null
    private val transitStopsFetch = ViewFetch(viewModelScope)
    private val transitStopCache by lazy { app.vela.data.TransitStopCache(appContext) }
    private val transitBoardCache by lazy { app.vela.data.TransitBoardCache(appContext) }
    private var lastFlockViewport: DoubleArray? = null
    private var flockJob: Job? = null

    /**
     * Traffic lights + stop signs drawn on the map (OSM `highway=traffic_signals`/`stop` via Overpass),
     * gated to close zoom (z >= [CONTROLS_MIN_ZOOM]) so they don't clutter the browse map. The controls are
     * STATIC, so we fetch a box padded 50% beyond the viewport and REUSE it while the center stays inside its
     * inner half — panning/driving through the box triggers no refetch (spares the fair-use Overpass server);
     * only nearing the box edge refetches. Single-flight + a short settle so a flick doesn't scrape.
     */
    private fun refreshTrafficControls(south: Double, west: Double, north: Double, east: Double, zoom: Double) {
        // During NAV the layer is served by the per-route corridor set (issue #248): the moving camera
        // crossed the cached box edge constantly, and the refetch churn against sometimes-dead mirrors
        // blinked the icons in and out. While a corridor set is loaded (key set), viewport refreshes
        // must neither refetch NOR clear it (the nav zoom floor 15.5 sits under CONTROLS_MIN_ZOOM, so
        // the clear branch below would blank the corridor set at highway speed). A FAILED corridor
        // fetch leaves the key unset and this path keeps running as the fallback.
        if (_state.value.navigating && nav.corridorControlsActive) return
        if (zoom < CONTROLS_MIN_ZOOM) {
            controlsBox = null
            controlsJob?.cancel()
            if (_state.value.trafficControls.isNotEmpty()) _state.update { it.copy(trafficControls = emptyList()) }
            return
        }
        val cLat = (south + north) / 2; val cLng = (west + east) / 2
        controlsBox?.let { b ->
            val insLat = (b[2] - b[0]) * 0.25; val insLng = (b[3] - b[1]) * 0.25
            // Still comfortably inside the cached box → the drawn set already covers the view, do nothing.
            if (cLat in (b[0] + insLat)..(b[2] - insLat) && cLng in (b[1] + insLng)..(b[3] - insLng)) return
        }
        controlsJob?.cancel()
        controlsJob = viewModelScope.launch {
            delay(350)
            // Re-check ownership AFTER the settle, not just when the job was scheduled (user
            // 2026-09-18: "stoplights and stop signs rendered that probably shouldn't be", off to
            // the side of the route). A viewport settle fires as the camera swings into the drive,
            // its 350 ms settle outlives the flip into navigation, and the write then landed on
            // top of the route-corridor set: 28 controls along the route replaced by 99 across the
            // whole padded box, most of them on streets the driver never touches.
            if (_state.value.navigating && nav.corridorControlsActive) return@launch
            val padLat = (north - south) * 0.5; val padLng = (east - west) * 0.5
            val s = south - padLat; val n = north + padLat; val w = west - padLng; val e = east + padLng
            // null = FETCH FAILED (fetchControlsInBox returns null on network/non-2xx, empty list only on a
            // real empty area) or the job was canceled — either way DON'T cache the box, so the next viewport
            // retries instead of stamping a padded "no controls here" that blanks the layer until the box edge.
            // BAKED FIRST (issue #304): the region's road-features file, downloaded once and read from
            // memory. Overpass only where the manifest has no region for this spot.
            val res = when (roadFeaturesCover(s, w, n, e)) {
                RoadCover.LOADED -> app.vela.data.RoadFeatures.controlsInBox(s, w, n, e).also { android.util.Log.i("VelaControls", "baked box controls=${it.size}") }
                RoadCover.FAILED -> { android.util.Log.i("VelaControls", "road-features download FAILED"); return@launch }
                RoadCover.NONE -> runCatching {
                    withContext(Dispatchers.IO) {
                        app.vela.core.data.OverpassTrafficSignals.fetchControlsInBox(http, s, w, n, e)
                    }
                }.getOrNull() ?: run {
                    android.util.Log.i("VelaControls", "fetch FAILED (all endpoints) z=${"%.1f".format(zoom)}")
                    return@launch
                }
            }
            controlsBox = doubleArrayOf(s, w, n, e)
            // Cap what's HANDED to the map (nearest to the box center wins): a dense metro's padded box can
            // carry 1000+ signals/stop signs, and MapLibre re-collides every handed symbol per drag frame —
            // the same budget-GPU lesson as the ambient-POI cap (don't hand it the whole pool). 400 covers
            // the padded box everywhere reasonable; beyond that the excess would collide off anyway.
            // ONE glyph per intersection, like Google: OSM maps a control node per APPROACH, so a
            // four-way stop arrived as four stop signs. Cluster per type at the same 30 m the
            // spoken "pass the light" counting already uses (adjacent intersections on a dense
            // grid stay separate), each cluster drawn at its centroid. Fewer allowOverlap symbols
            // is also a straight render win.
            // During a drive this path only runs when the route's own set has not loaded (its file
            // failed, or is still coming). It must still draw the route's furniture and nothing
            // else: unfiltered, every sign and light in view drew, blocks from the line, and the
            // set was re-uploaded on every pan (user drive, Pixel 9, 2026-10-05).
            val navRoute = _state.value.takeIf { it.navigating }?.activeRoute
            val merged = withContext(Dispatchers.Default) {
                (if (navRoute != null) controlsOnRoute(navRoute, res) else res).groupBy { it.kind }.flatMap { (kind, group) ->
                    app.vela.core.data.MapDeclutter.cluster(group, CONTROLS_CLUSTER_M) { it.loc }
                        .map { c -> app.vela.core.data.TrafficControl(c.centroid, kind) }
                }
            }
            val cLat0 = (s + n) / 2; val cLng0 = (w + e) / 2
            val lngScale = kotlin.math.cos(Math.toRadians(cLat0))
            val kept = if (merged.size <= CONTROLS_ONSCREEN_CAP) merged else merged.sortedBy {
                val dLat = it.loc.lat - cLat0; val dLng = (it.loc.lng - cLng0) * lngScale
                dLat * dLat + dLng * dLng
            }.take(CONTROLS_ONSCREEN_CAP)
            // Fetch/merge visibility: like flock's diag line, "controls don't show" reports are
            // only diagnosable when the pipeline says what it actually produced.
            android.util.Log.i("VelaControls", "fetched=${res.size} merged=${merged.size} kept=${kept.size}")
            if (navRoute != null) app.vela.diag.TripNote.add("signs: view fallback, ${kept.size} on the route of ${res.size} in view")
            _state.update { it.copy(trafficControls = kept) }
        }
    }

    /** Whether the baked road-features data covers a spot (issue #304): LOADED = read memory;
     *  NONE = the manifest has no region there, the live Overpass path may answer; FAILED = a
     *  region exists but its file could not be fetched right now (show nothing, retry later). */
    internal enum class RoadCover { LOADED, NONE, FAILED }
    private suspend fun roadFeaturesCover(s: Double, w: Double, n: Double, e: Double): RoadCover =
        roadCoverOf(app.vela.data.RoadFeatures.ensureBox(appContext, app.vela.core.config.VelaLinks.roadFeaturesManifest(), s, w, n, e), (s + n) / 2, (w + e) / 2)
    private suspend fun roadFeaturesCoverRoute(poly: List<LatLng>): RoadCover =
        roadCoverOf(app.vela.data.RoadFeatures.ensureAlong(appContext, app.vela.core.config.VelaLinks.roadFeaturesManifest(), poly), poly.first().lat, poly.first().lng)
    private suspend fun roadCoverOf(ok: Boolean, lat: Double, lng: Double): RoadCover =
        if (ok) RoadCover.LOADED
        else if (app.vela.data.RoadFeatures.hasRegion(appContext, app.vela.core.config.VelaLinks.roadFeaturesManifest(), lat, lng)) RoadCover.FAILED
        else RoadCover.NONE

    /** Re-fetch (or clear) the Flock layer for the current viewport - called when the toggle flips,
     *  so turning it on shows cameras without needing a pan first. */
    fun refreshFlockNow() {
        lastFlockViewport?.let { refreshFlock(it[0], it[1], it[2], it[3], it[4]) }
    }

    private var speedCamBox: DoubleArray? = null
    private var speedCamJob: Job? = null

    /** Re-fetch (or clear) the speed-camera layer when its toggle flips - Flock's twin. */
    fun refreshSpeedCamsNow() {
        lastFlockViewport?.let { refreshSpeedCams(it[0], it[1], it[2], it[3], it[4]) }
    }

    /** Fixed radar/speed cameras for the viewport (issue #229). Mirrors [refreshFlock]'s contract
     *  minus the bundled dataset: opt-in, sparse-landmark zoom floor, padded area cache, 350 ms
     *  settle, failure never cached so the next viewport retries. */
    private fun refreshSpeedCams(south: Double, west: Double, north: Double, east: Double, zoom: Double) {
        if (!app.vela.ui.SpeedCams.on.value || zoom < SPEEDCAM_MIN_ZOOM) {
            speedCamBox = null
            speedCamJob?.cancel()
            if (_state.value.speedCameras.isNotEmpty()) _state.update { it.copy(speedCameras = emptyList()) }
            return
        }
        val cLat = (south + north) / 2; val cLng = (west + east) / 2
        speedCamBox?.let { b ->
            val insLat = (b[2] - b[0]) * 0.25; val insLng = (b[3] - b[1]) * 0.25
            if (cLat in (b[0] + insLat)..(b[2] - insLat) && cLng in (b[1] + insLng)..(b[3] - insLng)) return
        }
        speedCamJob?.cancel()
        speedCamJob = viewModelScope.launch {
            delay(350)
            val padLat = (north - south) * 0.5; val padLng = (east - west) * 0.5
            val s = south - padLat; val n = north + padLat; val w = west - padLng; val e = east + padLng
            val cover = roadFeaturesCover(s, w, n, e)
            val res = when (cover) {
                RoadCover.LOADED -> app.vela.data.RoadFeatures.camerasInBox(s, w, n, e)
                RoadCover.FAILED -> null
                RoadCover.NONE -> withContext(Dispatchers.IO) {
                    runCatching { app.vela.core.data.OverpassSpeedCameras.fetchInBox(http, s, w, n, e) }.getOrNull()
                }
            }
            if (res == null) {
                diag.record("speedcam", "camera fetch failed at z${"%.1f".format(zoom)}", "box [$s,$w,$n,$e] source=${cover.name.lowercase()}")
                return@launch
            }
            speedCamBox = doubleArrayOf(s, w, n, e)
            diag.record("speedcam", "showing ${res.size} camera(s) at z${"%.1f".format(zoom)}", if (cover == RoadCover.LOADED) "baked" else "overpass")
            _state.update { it.copy(speedCameras = res.take(600)) }
        }
    }

    private var wazePoliceBox: DoubleArray? = null
    private var wazePoliceFetchRealtime: Long = 0L
    private var wazePoliceJob: Job? = null

    /** Re-fetch (or clear) the Waze police/alerts layer when its toggle or account changes. */
    fun refreshWazePoliceNow() {
        wazePoliceBox = null
        wazePoliceFetchRealtime = 0L
        app.vela.core.data.WazeInsightsClient.invalidateCache()
        lastFlockViewport?.let { refreshWazePolice(it[0], it[1], it[2], it[3], it[4], force = true) }
        if (_state.value.routes.isNotEmpty()) {
            policeEvadeDoneEpoch = -1
            refreshPoliceOnRoute(_state.value.routes, allowEvade = true)
        }
    }

    suspend fun requestWazeEmailCode(email: String): app.vela.core.data.WazeInsightsClient.EmailCodeChallenge =
        withContext(Dispatchers.IO) {
            app.vela.core.data.WazeInsightsClient.requestEmailCode(http, email).also {
                android.util.Log.d(
                    "VelaWazeAuth",
                    "requestEmailCode ok=${it.ok} digits=${it.pinDigits} tokLen=${it.verificationToken.length} err=${it.error}",
                )
            }
        }

    suspend fun completeWazeEmailSignIn(
        verificationToken: String,
        pinCode: String,
    ): app.vela.core.data.WazeInsightsClient.AuthResult =
        withContext(Dispatchers.IO) {
            val res = app.vela.core.data.WazeInsightsClient.completeEmailSignIn(http, verificationToken, pinCode)
            android.util.Log.d(
                "VelaWazeAuth",
                "completeEmailSignIn ok=${res.ok} userLen=${app.vela.core.data.WazeInsightsClient.username.length} err=${res.error}",
            )
            withContext(Dispatchers.Main) {
                app.vela.ui.WazeAlertsPrefs.syncStatusFromClient()
                if (res.ok) refreshWazePoliceNow()
            }
            res
        }

    fun signOutWaze() {
        app.vela.ui.WazeAlertsPrefs.clearAccount(appContext)
        _state.update { it.copy(wazePolice = emptyList()) }
        refreshWazePoliceNow()
    }

    private suspend fun fetchWazeAlertsFiltered(
        s: Double,
        w: Double,
        n: Double,
        e: Double,
        allowed: Set<app.vela.core.data.WazeAlertCategory>,
    ): List<app.vela.core.data.WazePoliceAlert>? = withContext(Dispatchers.IO) {
        val alerts = runCatching {
            app.vela.core.data.WazePoliceAlerts.fetchInBox(http, s, w, n, e)?.filter { it.category() in allowed }
        }.getOrNull()
        withContext(Dispatchers.Main) { app.vela.ui.WazeAlertsPrefs.syncStatusFromClient() }
        alerts
    }

    private fun mergeWazeAlerts(
        existing: List<app.vela.core.data.WazePoliceAlert>,
        incoming: List<app.vela.core.data.WazePoliceAlert>,
        s: Double,
        w: Double,
        n: Double,
        e: Double,
        allowed: Set<app.vela.core.data.WazeAlertCategory>,
        nowMs: Long,
    ): List<app.vela.core.data.WazePoliceAlert> {
        val outside = existing.filter {
            (it.loc.lat < s || it.loc.lat > n || it.loc.lng < w || it.loc.lng > e) &&
                !it.isExpired(nowMs) && it.category() in allowed
        }
        return (incoming + outside)
            .distinctBy { it.id }
            .filter { !it.isExpired(nowMs) && it.category() in allowed }
            .take(600)
    }

    /** Live crowdsourced alerts from Waze Insights gRPC API. Opt-in layer,
     *  gated to z >= 7.0, padded area-cached,
     *  300 ms debounce, failure never cached so next viewport retries. */
    private fun refreshWazePolice(
        south: Double,
        west: Double,
        north: Double,
        east: Double,
        zoom: Double,
        force: Boolean = false,
    ) {
        val allowed = app.vela.ui.WazeAlertsPrefs.enabledCategories()
        if (app.vela.ui.GoogleFree.on.value || allowed.isEmpty() || zoom < app.vela.core.data.WazePoliceAlerts.MIN_ZOOM) {
            wazePoliceBox = null
            wazePoliceFetchRealtime = 0L
            wazePoliceJob?.cancel()
            if (_state.value.wazePolice.isNotEmpty()) _state.update { it.copy(wazePolice = emptyList()) }
            return
        }
        val nowRealtime = android.os.SystemClock.elapsedRealtime()
        val cLat = (south + north) / 2; val cLng = (west + east) / 2
        if (!force) {
            wazePoliceBox?.let { b ->
                val insLat = (b[2] - b[0]) * 0.25; val insLng = (b[3] - b[1]) * 0.25
                if (nowRealtime - wazePoliceFetchRealtime < 60_000L &&
                    (b[2] - b[0]) <= (north - south) * 2.2 &&
                    cLat in (b[0] + insLat)..(b[2] - insLat) && cLng in (b[1] + insLng)..(b[3] - insLng)) return
            }
        }
        wazePoliceJob?.cancel()
        wazePoliceJob = viewModelScope.launch {
            if (!force) delay(300)
            val padLat = (north - south) * 0.15; val padLng = (east - west) * 0.15
            val s = south - padLat; val n = north + padLat; val w = west - padLng; val e = east + padLng
            val res = fetchWazeAlertsFiltered(s, w, n, e, allowed)
            if (res == null) {
                diag.record("wazepolice", "alerts fetch failed at z${"%.1f".format(zoom)}", "fetch failed")
                return@launch
            }
            wazePoliceFetchRealtime = android.os.SystemClock.elapsedRealtime()
            wazePoliceBox = doubleArrayOf(s, w, n, e)
            diag.record("wazepolice", "showing ${res.size} waze alert(s) at z${"%.1f".format(zoom)}", "waze insights")
            val nowMs = System.currentTimeMillis()
            _state.update { st ->
                st.copy(wazePolice = mergeWazeAlerts(st.wazePolice, res, s, w, n, e, allowed, nowMs))
            }
            if (_state.value.routes.isNotEmpty()) {
                refreshPoliceOnRoute(_state.value.routes)
            }
        }
    }

    /** A tapped crowdsourced alert from Waze: opens a compact sheet showing
     *  subtype, how long ago it was reported, user confirmation count, and location. */
    fun onWazeAlertTap(alert: app.vela.core.data.WazePoliceAlert) {
        val nowMs = System.currentTimeMillis()
        val ageMin = if (alert.pubMillis > 0L) ((nowMs - alert.pubMillis).coerceAtLeast(0L) / 60_000L).toInt() else 0
        val ageStr = when {
            alert.pubMillis <= 0L -> appContext.getString(R.string.police_just_now)
            ageMin < 1 -> appContext.getString(R.string.police_just_now)
            ageMin < 60 -> appContext.getString(R.string.police_min_ago, ageMin)
            else -> appContext.getString(R.string.police_hours_ago, ageMin / 60)
        }
        val count = alert.nThumbsUp
        val reportsStr = when {
            count <= 0 -> appContext.getString(R.string.police_users_reported_one)
            else -> appContext.getString(R.string.police_users_reported_many, count + 1)
        }
        val cat = alert.category()
        val sub = alert.subtype?.uppercase(java.util.Locale.US) ?: ""
        val title = when (cat) {
            app.vela.core.data.WazeAlertCategory.POLICE -> when {
                "HIDING" in sub || "HIDDEN" in sub -> appContext.getString(R.string.police_title_hidden)
                "CAMERA" in sub || "SPEED" in sub || "CAMERA" in alert.type.uppercase(java.util.Locale.US) -> appContext.getString(R.string.police_title_camera)
                "OTHER_SIDE" in sub -> appContext.getString(R.string.police_title_other_side)
                else -> appContext.getString(R.string.police_title)
            }
            app.vela.core.data.WazeAlertCategory.ACCIDENT -> when {
                "MAJOR" in sub -> appContext.getString(R.string.accident_title_major)
                "MINOR" in sub -> appContext.getString(R.string.accident_title_minor)
                else -> appContext.getString(R.string.accident_title)
            }
            app.vela.core.data.WazeAlertCategory.HAZARD -> when {
                alert.isPothole() || "POTHOLE" in sub -> appContext.getString(R.string.hazard_title_pothole)
                "OBJECT" in sub -> appContext.getString(R.string.hazard_title_object)
                "SHOULDER" in sub -> appContext.getString(R.string.hazard_title_shoulder)
                "WEATHER" in sub || "FOG" in sub || "ICE" in sub || "RAIN" in sub || "FLOOD" in sub || "SNOW" in sub ->
                    appContext.getString(R.string.hazard_title_weather)
                "CONSTRUCTION" in sub || "WORKS" in sub -> appContext.getString(R.string.hazard_title_construction)
                else -> appContext.getString(R.string.hazard_title)
            }
            app.vela.core.data.WazeAlertCategory.ROAD_CLOSED -> appContext.getString(R.string.closure_title)
            app.vela.core.data.WazeAlertCategory.JAM -> appContext.getString(R.string.jam_title)
            else -> appContext.getString(R.string.hazard_title)
        }
        val categoryStr = when (cat) {
            app.vela.core.data.WazeAlertCategory.POLICE -> appContext.getString(R.string.police_category)
            app.vela.core.data.WazeAlertCategory.ACCIDENT -> appContext.getString(R.string.accident_category)
            app.vela.core.data.WazeAlertCategory.HAZARD -> appContext.getString(R.string.hazard_category)
            app.vela.core.data.WazeAlertCategory.ROAD_CLOSED -> appContext.getString(R.string.closure_category)
            app.vela.core.data.WazeAlertCategory.JAM -> appContext.getString(R.string.jam_category)
            else -> appContext.getString(R.string.hazard_category)
        }

        if (_state.value.navigating) {
            val summary = "$title · $ageStr · $reportsStr"
            android.widget.Toast.makeText(appContext, summary, android.widget.Toast.LENGTH_SHORT).show()
            return
        }

        reviewsJob?.cancel()
        routeJob?.cancel()
        val locStr = listOfNotNull(alert.street?.takeIf { it.isNotBlank() }, alert.city?.takeIf { it.isNotBlank() })
            .joinToString(", ").ifBlank { null }
        val note = if (count > 0) {
            appContext.getString(R.string.police_note_confirmed, ageStr, count)
        } else {
            appContext.getString(R.string.police_note_unconfirmed, ageStr)
        }

        val place = Place(
            id = "waze:${cat.name.lowercase(java.util.Locale.US)}:${alert.id}",
            name = title,
            location = alert.loc,
            category = categoryStr,
            address = locStr,
            statusText = "$ageStr · $reportsStr",
            savedNote = note,
        )

        _state.update {
            it.copy(
                selected = place,
                placesHere = emptyList(),
                reviews = emptyList(),
                reviewsLoading = false,
                reviewsFound = 0,
                photosLoading = false,
                loadingDetails = false,
                stopDepartures = null,
                stopDeparturesLoading = false,
                stopDeparturesFor = null,
                center = alert.loc,
            )
        }
    }

    private data class PoliceRouteCtx(
        val epoch: Int,
        val origin: LatLng,
        val dest: LatLng,
        val mode: TravelMode,
        val stops: List<LatLng>,
        val avoidTolls: Boolean,
        val avoidHighways: Boolean,
        val avoidFerries: Boolean,
    )

    private var policeRouteCtx: PoliceRouteCtx? = null
    private var policeEvadeDoneEpoch = -1
    private var policeRouteJob: Job? = null

    /**
     * Count alerts along each candidate route for display in the route chooser and, when
     * Evade police is enabled on a driving trip, re-rank or detour around reported police.
     */
    fun refreshPoliceOnRoute(routes: List<Route>, allowEvade: Boolean = false) {
        policeRouteJob?.cancel()
        val allowed = app.vela.ui.WazeAlertsPrefs.enabledCategories()
        if (app.vela.ui.GoogleFree.on.value || allowed.isEmpty() || routes.isEmpty()) {
            if (_state.value.wazeOnRoute.isNotEmpty()) _state.update { it.copy(wazeOnRoute = emptyList()) }
            return
        }
        policeRouteJob = viewModelScope.launch {
            val polylines = routes.map { it.polyline }.filter { it.size >= 2 }
            if (polylines.isEmpty()) return@launch

            // Fetch along route bounding box if needed
            val degPad = 0.02
            val allLats = polylines.flatten().map { it.lat }
            val allLngs = polylines.flatten().map { it.lng }
            val s = allLats.minOrNull()!! - degPad
            val n = allLats.maxOrNull()!! + degPad
            val w = allLngs.minOrNull()!! - degPad
            val e = allLngs.maxOrNull()!! + degPad

            val res = fetchWazeAlertsFiltered(s, w, n, e, allowed)
            if (!res.isNullOrEmpty()) {
                val nowMs = System.currentTimeMillis()
                _state.update { st ->
                    st.copy(wazePolice = mergeWazeAlerts(st.wazePolice, res, s, w, n, e, allowed, nowMs))
                }
            }

            val nowMs = System.currentTimeMillis()
            val cur = _state.value.routes
            if (cur.isEmpty()) return@launch
            val currentAlerts = _state.value.wazePolice.filter { !it.isExpired(nowMs) && it.category() in allowed }
            val counts = withContext(Dispatchers.Default) {
                cur.map { r ->
                    app.vela.core.data.WazePoliceAlerts.summarizeAlongRoute(currentAlerts, r.polyline, 60.0)
                }
            }
            if (_state.value.routes !== cur) return@launch
            _state.update { it.copy(wazeOnRoute = counts) }

            val ctx = policeRouteCtx
            if (!allowEvade || ctx == null || ctx.mode != TravelMode.DRIVE ||
                !app.vela.ui.WazeAlertsPrefs.evadePoliceEffective() ||
                !app.vela.ui.AppTune.on("wazeEvadePolice", true) ||
                policeEvadeDoneEpoch == ctx.epoch ||
                !cameraRoutePlan.isCurrent(ctx.epoch, ctx.mode, _state.value)
            ) return@launch
            policeEvadeDoneEpoch = ctx.epoch
            cameraRoutePlan.bindAsk(ctx.dest)

            val eta = { r: Route -> r.durationInTrafficSeconds ?: r.durationSeconds }
            val eta0 = shownDuration(cur) ?: return@launch
            if (!eta0.isFinite() || eta0 < 0 || cur.size != counts.size) return@launch
            val share = app.vela.ui.AppTune.value("wazeEvadeShare", 0.25).coerceIn(0.0, 1.0)
            val maxS = app.vela.ui.AppTune.value("wazeEvadeMaxS", 600.0).coerceIn(0.0, 3600.0)
            val cap = minOf(eta0 * share, maxS)
            val keepSaved = cameraRoutePlan.keepsSavedLead(cur, ctx.dest)

            if (counts.any { it.police > 0 } && !keepSaved && cur.firstOrNull()?.detourPlan?.isEmpty() != false) {
                val best = app.vela.core.nav.CameraDetour.choose(
                    cur.indices.map { app.vela.core.nav.CameraDetour.Option(counts[it].police, eta(cur[it])) },
                    eta0,
                    cap,
                )
                if (best != null) {
                    val order = listOf(best) + counts.indices.filter { it != best }
                    _state.update { st ->
                        st.copy(
                            routes = order.map { i -> cur[i] },
                            wazeOnRoute = order.map { i -> counts[i] },
                            flockOnRoute = if (st.flockOnRoute.size == cur.size) order.map { i -> st.flockOnRoute[i] } else st.flockOnRoute,
                        )
                    }
                    selectRoute(0)
                }
            }

            val routesNow = _state.value.routes
            val countsNow = _state.value.wazeOnRoute
            if (routesNow.size == countsNow.size && countsNow.any { it.police > 0 }) {
                val evadeCounts = withContext(Dispatchers.Default) {
                    routesNow.map { r -> app.vela.core.data.WazePoliceAlerts.policeAlongMeters(currentAlerts, r.polyline, 45.0, 200.0).size }
                }
                if (evadeCounts.none { it > 0 }) return@launch
                val tried = ArrayList<LatLng>()
                val results = ArrayList<Pair<Route, Int>>()
                val validNow = {
                    cameraRoutePlan.isCurrent(ctx.epoch, ctx.mode, _state.value) &&
                        app.vela.ui.WazeAlertsPrefs.evadePoliceEffective() &&
                        app.vela.ui.AppTune.on("wazeEvadePolice", true)
                }
                for (i in routesNow.indices) {
                    if (cameraRoutePlan.detourRequestsLeft == 0) break
                    if (evadeCounts[i] <= 0 || routesNow[i].detourPlan.isNotEmpty() || (keepSaved && routesNow[i].savedName != null)) continue
                    val r = tryClusterDetour(
                        logTag = "VelaWazePolice",
                        route = routesNow[i], routeCount = evadeCounts[i], eta0 = eta0, cap = cap,
                        origin = ctx.origin, dest = ctx.dest, mode = ctx.mode, stops = ctx.stops,
                        avoidTolls = ctx.avoidTolls, avoidHighways = ctx.avoidHighways, avoidFerries = ctx.avoidFerries,
                        tried = tried,
                        stillValid = validNow,
                        alongMeters = { poly -> app.vela.core.data.WazePoliceAlerts.policeAlongMeters(currentAlerts, poly, 45.0, 200.0) },
                        countOn = { poly -> app.vela.core.data.WazePoliceAlerts.policeAlongMeters(currentAlerts, poly, 45.0, 200.0).size },
                        tryWiderUpstream = true,
                    )
                    if (!validNow()) return@launch
                    if (r != null) results += r
                }
                if (results.isNotEmpty()) {
                    val options = listOf(app.vela.core.nav.CameraDetour.Option(evadeCounts[0], eta(routesNow[0]))) +
                        results.map { (r, n) -> app.vela.core.nav.CameraDetour.Option(n, eta(r)) }
                    val pick = app.vela.core.nav.CameraDetour.choose(options, eta0, cap)
                    android.util.Log.i("VelaWazePolice", "detour pick: ${results.size} result(s), police ${results.map { it.second }}, leader ${evadeCounts[0]} -> ${pick?.let { options[it].cameras } ?: evadeCounts[0]}")
                    if (pick != null && validNow()) {
                        val (kept, _) = results[pick - 1]
                        val keptCounts = withContext(Dispatchers.Default) {
                            app.vela.core.data.WazePoliceAlerts.summarizeAlongRoute(currentAlerts, kept.polyline, 60.0)
                        }
                        val keptFlock = if (_state.value.flockOnRoute.size == routesNow.size && app.vela.data.FlockCameras.isLoaded) {
                            withContext(Dispatchers.Default) { app.vela.data.FlockCameras.along(kept.polyline).size }
                        } else null
                        val at = if (keepSaved) 1 else 0
                        _state.update { st ->
                            st.copy(
                                routes = st.routes.toMutableList().apply { add(minOf(at, size), kept) },
                                wazeOnRoute = st.wazeOnRoute.toMutableList().apply { add(minOf(at, size), keptCounts) },
                                flockOnRoute = if (keptFlock != null && st.flockOnRoute.size == routesNow.size) {
                                    st.flockOnRoute.toMutableList().apply { add(minOf(at, size), keptFlock) }
                                } else st.flockOnRoute,
                            )
                        }
                        if (!keepSaved) selectRoute(0)
                    }
                }
            }
        }
    }

    /** Canonical GTFS transit stops for the viewport (Transitous `map/stops`), the same area-cached,
     *  350 ms-debounced contract as the traffic-controls layer. Every ONLINE fetch also refreshes the
     *  DISK cache ([TransitStopCache]) - the offline floor: with no network, a previously visited
     *  area's stops still draw (the OSM basemap icons cover never-visited areas). Stops replace the
     *  OSM bus icons wherever this layer has coverage (VelaMapView hides poi_transit's bus class then). */
    /** The satellite attribution's capture year: while imagery is on, one small keyless Esri
     *  identify at the viewport center tells when this area was photographed (the metadata rides
     *  the same World_Imagery service the tiles come from). Area-cached like the other viewport
     *  fetches; best-effort, the attribution just shows no year until it lands. */
    /** Kick the year fetch the moment satellite flips on (the layers panel calls this) - the
     *  normal path only runs on camera idle, so the year otherwise waited for the first pan. */
    fun onSatelliteToggled() {
        imageryYearBox = null
        satDeepBox = null
        viewport?.let {
            refreshImageryYear(it[0], it[1], it[2], it[3])
            refreshSatDeep(it[0], it[1], it[2], it[3], it[4])
        }
    }

    private var satDeepBox: DoubleArray? = null
    private var satDeepBand = 0
    private var satDeepJob: kotlinx.coroutines.Job? = null

    /** Deep-zoom satellite availability for the viewport (issues #244 and #1018). The base imagery
     *  source is capped at z19 (Esri's safe global max), so past that the renderer just stretched
     *  the z19 tile (the "blurry and unusable" report). Esri serves native z20+ in many areas and
     *  publishes per-tile availability on the same service (`tilemap`); outside towns its imagery
     *  often stops at 17 or 18, and the depth changes across seams. So this asks at the center and
     *  the corners of a box twice the view and keeps the shallowest level ([SatDeep.shallowest]);
     *  where that is 19 or lower the map falls back to Google's imagery from there (Google
     *  upsamples rather than 404s outside cities, so the fallback never paints holes). The answer
     *  holds while the view stays in the box and the zoom in its whole level ([SatDeep.serves]); a
     *  fetch failure caches nothing so the next idle retries. */
    private fun refreshSatDeep(south: Double, west: Double, north: Double, east: Double, zoom: Double) {
        if (!app.vela.ui.SatelliteLayer.on.value) {
            satDeepBox = null
            satDeepJob?.cancel()
            if (_state.value.satDeep != 0) _state.update { it.copy(satDeep = 0) }
            return
        }
        // Only probe when close enough that deep tiles are about to matter; keep whatever the
        // last probe found while zoomed out (the deep layers gate themselves by minZoom anyway).
        if (zoom < SAT_DEEP_PROBE_ZOOM) return
        satDeepBox?.let { b -> if (SatDeep.serves(b, satDeepBand, south, west, north, east, zoom)) return }
        satDeepJob?.cancel()
        satDeepJob = viewModelScope.launch {
            kotlinx.coroutines.delay(350)
            val box = SatDeep.probeBox(south, west, north, east)
            val level = withContext(Dispatchers.IO) {
                runCatching { SatDeep.of(SatDeep.shallowest(SatDeep.samples(box)) { l, x, y -> esriTileExists(l, x, y) }) }.getOrNull()
            } ?: return@launch // network failure: don't cache the box, retry on the next idle
            satDeepBox = box
            satDeepBand = SatDeep.band(zoom)
            if (_state.value.satDeep != level) _state.update { it.copy(satDeep = level) }
        }
    }

    /** Esri tiles already asked about this session, by level, x and y: the probes of a box and of
     *  the smaller views inside it share tiles. */
    private val esriTiles = object : java.util.LinkedHashMap<Long, Boolean>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Long, Boolean>?) = size > 512
    }

    /** One cell of Esri's World_Imagery `tilemap` availability index: 1 = a native tile exists at
     *  this level here. Throws on network/non-2xx so the caller can tell "no tile" from "no answer". */
    private fun esriTileExists(level: Int, x: Int, y: Int): Boolean {
        val key = (level.toLong() shl 56) or (x.toLong() shl 28) or y.toLong()
        synchronized(esriTiles) { esriTiles[key] }?.let { return it }
        val url = "https://services.arcgisonline.com/ArcGIS/rest/services/World_Imagery/MapServer/tilemap/$level/$y/$x/1/1?f=json"
        val body = http.newCall(okhttp3.Request.Builder().url(url).build()).execute()
            .use { resp -> if (resp.isSuccessful) resp.body?.string() else throw java.io.IOException("tilemap ${resp.code}") }
            ?: throw java.io.IOException("tilemap empty body")
        val has = org.json.JSONObject(body).optJSONArray("data")?.optInt(0, 0) == 1
        synchronized(esriTiles) { esriTiles[key] = has }
        return has
    }

    private var imageryYearBox: DoubleArray? = null
    private var imageryYearJob: kotlinx.coroutines.Job? = null
    private fun refreshImageryYear(south: Double, west: Double, north: Double, east: Double) {
        if (!app.vela.ui.SatelliteLayer.on.value) {
            imageryYearBox = null
            if (_state.value.imageryYear != null) _state.update { it.copy(imageryYear = null) }
            return
        }
        val cLat = (south + north) / 2; val cLng = (west + east) / 2
        imageryYearBox?.let { b -> if (cLat in b[0]..b[2] && cLng in b[1]..b[3]) return }
        imageryYearJob?.cancel()
        imageryYearJob = viewModelScope.launch {
            val year = withContext(Dispatchers.IO) {
                runCatching {
                    val url = "https://services.arcgisonline.com/ArcGIS/rest/services/World_Imagery/MapServer/identify" +
                        "?geometry=$cLng,$cLat&geometryType=esriGeometryPoint&sr=4326&layers=top&tolerance=1" +
                        "&mapExtent=$west,$south,$east,$north&imageDisplay=400,400,96&returnGeometry=false&f=json"
                    val body = http.newCall(okhttp3.Request.Builder().url(url).build()).execute()
                        .use { if (it.isSuccessful) it.body?.string() else null } ?: return@runCatching null
                    val results = org.json.JSONObject(body).optJSONArray("results") ?: return@runCatching null
                    (0 until results.length()).firstNotNullOfOrNull { i ->
                        results.getJSONObject(i).optJSONObject("attributes")
                            ?.optString("DATE (YYYYMMDD)")?.takeIf { d -> d.length >= 4 }?.take(4)
                    }
                }.getOrNull()
            }
            // Cache the area only on SUCCESS - caching a failed/empty identify latched "no
            // year" for the whole box and nothing ever retried (year vanished after one blip,
            // user 2026-07-14). On failure the box stays null, so the next camera idle retries.
            if (year != null) imageryYearBox = doubleArrayOf(south, west, north, east)
            _state.update { it.copy(imageryYear = year) }
        }
    }

    // Transit lines come in GRID CELLS (discussion #648): one request for the whole padded view
    // was megabytes over a city at subway level, a zoom-out's bigger box timed out, and the failure
    // kept the old box's lines, which read as lines only inside a square. A cell is fetched once
    // per service zoom and kept (LRU); a view shows the union of its cells, so a zoom-out fetches
    // only the cells it adds. Every fetched cell is also kept on the phone (TransitLineCache): a
    // cell seen before is drawn from there before any request, and is fetched again only once it
    // is a week old or was parsed under other piece rules.
    private val transitLineCells = object : LinkedHashMap<String, app.vela.core.data.transit.TransitLineCache.Cell>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, app.vela.core.data.transit.TransitLineCache.Cell>?) = size > TRANSIT_LINE_CELLS_KEPT
    }
    private val transitLineCache by lazy { app.vela.core.data.transit.TransitLineCache({ java.io.File(appContext.filesDir, "transit_lines") }) }
    private var transitLinesKey: String? = null
    private var transitLinesJob: Job? = null

    private fun refreshTransitLines(south: Double, west: Double, north: Double, east: Double, zoom: Double) {
        val off = !app.vela.ui.TransitLayer.on.value || zoom < TRANSIT_LINES_MIN_ZOOM ||
            (_state.value.navigating && _state.value.travelMode == TravelMode.DRIVE)
        if (off) {
            transitLinesKey = null
            transitLinesJob?.cancel()
            if (_state.value.transitLines.isNotEmpty()) _state.update { it.copy(transitLines = emptyList()) }
            return
        }
        val apiZoom = if (zoom >= TRANSIT_LINES_METRO_ZOOM) 12 else 8
        val cell = if (apiZoom == 12) TRANSIT_LINE_CELL_METRO_DEG else TRANSIT_LINE_CELL_RAIL_DEG
        val padLat = (north - south) * 0.25; val padLng = (east - west) * 0.25
        val i0 = kotlin.math.floor((south - padLat) / cell).toInt(); val i1 = kotlin.math.floor((north + padLat) / cell).toInt()
        val j0 = kotlin.math.floor((west - padLng) / cell).toInt(); val j1 = kotlin.math.floor((east + padLng) / cell).toInt()
        val ci = (i0 + i1) / 2.0; val cj = (j0 + j1) / 2.0
        // Nearest cells first, and no more than a view's worth: a zoomed-out view over a whole
        // region would otherwise ask for hundreds.
        val cells = (i0..i1).flatMap { i -> (j0..j1).map { j -> i to j } }
            .sortedBy { (i, j) -> (i - ci) * (i - ci) + (j - cj) * (j - cj) }
            .take(app.vela.core.data.OpenServiceDials.transitLineCells())
        val key = "$apiZoom:" + cells.joinToString(",") { "${it.first}/${it.second}" }
        if (key == transitLinesKey) return
        transitLinesKey = key
        transitLinesJob?.cancel()
        transitLinesJob = viewModelScope.launch {
            delay(500)
            fun cellKey(c: Pair<Int, Int>) = "$apiZoom:${c.first}:${c.second}"
            fun publish() {
                // One piece per line and stop pair across the cells: a cell can hold only a pair's
                // broken piece while the next holds a good one (SPEC 8, Lines on the map). Then a
                // line crossing a cell edge comes back from both cells, whole: drop the copies.
                val all = cells.flatMap { transitLineCells[cellKey(it)]?.lines.orEmpty() }
                val picked = if (app.vela.core.data.OpenServiceDials.transitLinePieces()) app.vela.core.data.transit.Transitous.pickPieces(all) else all
                val seen = HashSet<String>()
                val lines = picked.filter { l ->
                    seen.add("${l.points.first()}|${l.points.last()}|${l.points.size}|${l.colors}")
                }
                _state.update { it.copy(transitLines = lines) }
            }
            publish()
            val t0 = System.currentTimeMillis()
            // Cells kept on the phone from an earlier look: on the map before any request.
            val unread = cells.filter { transitLineCells[cellKey(it)] == null }
            val kept = if (unread.isEmpty()) emptyList() else withContext(Dispatchers.IO) {
                unread.mapNotNull { c -> transitLineCache.read(cellKey(c))?.let { cellKey(c) to it } }
            }
            if (kept.isNotEmpty()) {
                kept.forEach { (k, v) -> transitLineCells[k] = v }
                publish()
            }
            // "Use less data" shows what is kept and asks for nothing.
            if (app.vela.core.data.LowDataMode.enabled) return@launch
            var fetched = 0; var failed = 0
            // Three at a time (dial transitLineConcurrency), nearest first; each lands on the map as
            // it arrives. A cell with nothing kept, and a kept one past a week old, which stays on
            // the map meanwhile.
            val gate = kotlinx.coroutines.sync.Semaphore(app.vela.core.data.OpenServiceDials.transitLineConcurrency())
            cells.filter { c -> transitLineCells[cellKey(c)].let { it == null || !transitLineCache.isFresh(it) } }.map { c ->
                launch {
                    val lines = gate.withPermit {
                        val s0 = c.first * cell; val w0 = c.second * cell
                        withContext(Dispatchers.IO) {
                            runCatching { app.vela.core.data.transit.Transitous.linesInBox(transitLinesHttp, s0, w0, s0 + cell, w0 + cell, apiZoom) }.getOrNull()
                                ?.let { transitLineCache.write(cellKey(c), it) }
                        }
                    }
                    if (lines == null) {
                        // Nothing to show for it: the next settle asks again. An old kept cell
                        // stays as it is and is tried again when the view next changes.
                        if (transitLineCells[cellKey(c)] == null) failed++
                        return@launch
                    }
                    transitLineCells[cellKey(c)] = lines
                    fetched++
                    publish()
                }
            }.joinAll()
            if (failed > 0) transitLinesKey = null
            android.util.Log.i("VelaTransit", "lines: ${cells.size} cells (kept ${kept.size}, fetched $fetched, failed $failed, service zoom $apiZoom) in ${System.currentTimeMillis() - t0} ms")
        }
    }

    /** A city's routes answer is megabytes: the shared client's 12 s call cap would cut it off. */
    private val transitLinesHttp by lazy { http.newBuilder().callTimeout(40, java.util.concurrent.TimeUnit.SECONDS).build() }

    private fun refreshTransitStops(south: Double, west: Double, north: Double, east: Double, zoom: Double) {
        // No stop icons during turn-by-turn (user drive 2026-07-14) - the layer hides in the nav
        // declutter effect, and skipping the fetch here saves the per-viewport Transitous calls a
        // whole drive would otherwise fire at nav zoom.
        if (_state.value.navigating) return
        // Transit-stop toggle (user 2026-07-15): treat "off" like zoomed-out - clear + skip.
        if (!app.vela.ui.MapPoiPrefs.showTransit.value || zoom < app.vela.core.data.OpenServiceDials.transitStopsMinZoom()) {
            transitStopsBox = null
            transitStopsFetch.cancel()
            if (_state.value.transitStops.isNotEmpty()) _state.update { it.copy(transitStops = emptyList()) }
            return
        }
        val cLat = (south + north) / 2; val cLng = (west + east) / 2
        transitStopsBox?.let { b ->
            val insLat = (b[2] - b[0]) * 0.25; val insLng = (b[3] - b[1]) * 0.25
            if (cLat in (b[0] + insLat)..(b[2] - insLat) && cLng in (b[1] + insLng)..(b[3] - insLng)) return
        }
        // A request that is out lands before the next view is asked (ViewFetch): while the map
        // follows a moving fix the view comes once a second, sooner than a slow link answers.
        transitStopsFetch.ask(350, send = send@{
            val padLat = (north - south) * 0.5; val padLng = (east - west) * 0.5
            val s0 = south - padLat; val n0 = north + padLat; val w0 = west - padLng; val e0 = east + padLng
            val t0 = android.os.SystemClock.elapsedRealtime()
            val live = withContext(Dispatchers.IO) {
                runCatching { app.vela.core.data.transit.Transitous.stopsInBox(http, s0, w0, n0, e0) }.getOrNull()
            }
            val stops = if (live != null) {
                withContext(Dispatchers.IO) { runCatching { transitStopCache.store(s0, w0, n0, e0, live) } }
                live
            } else {
                // Offline / fetch failed: the disk cache is the floor. Null there too -> keep whatever
                // is drawn (don't blank the layer on a blip) and leave the box unset so we retry.
                withContext(Dispatchers.IO) { runCatching { transitStopCache.lookup(s0, w0, n0, e0) }.getOrNull() } ?: return@send false
            }
            transitStopsBox = doubleArrayOf(s0, w0, n0, e0)
            // The station table for the view's region, when dial osmStations is on (SPEC 8,
            // Stations from OSM); without one the feed rules group alone.
            withContext(Dispatchers.IO) { runCatching { app.vela.data.OsmStationFiles.ensure(appContext, (south + north) / 2, (west + east) / 2) } }
            // One icon per stop or station, by the one grouping rule every board path also uses
            // (Transitous.stopIcons): bays onto their parent, a directional pair onto its midpoint,
            // one station's several feeds onto one badge. The icon carries every mode of its
            // stops: the stop filter in Settings asks "does anything of this kind stop here".
            val icons = withContext(Dispatchers.Default) { app.vela.core.data.transit.Transitous.stopIcons(stops) }
            android.util.Log.i("VelaTransit", "transit stops: ${stops.size} (${if (live != null) "live" else "cached"}), ${icons.size} icons, ${icons.count { app.vela.core.data.transit.Transitous.isStation(it) }} stations in ${android.os.SystemClock.elapsedRealtime() - t0} ms")
            _state.update { it.copy(transitStops = icons) }
            true
        }, landed = {
            // The map moved on while the request was out: ask for where it is now.
            viewport?.let { v -> refreshTransitStops(v[0], v[1], v[2], v[3], v[4]) }
        })
    }

    /** A tapped Transitous stop icon: open a lightweight place at the stop and fetch its board
     *  DIRECTLY by stop id - no Google resolution, no name correlation. */
    fun onTransitStopTap(stop: app.vela.core.data.transit.Transitous.MapStop) {
        if (_state.value.navigating) return // dead during a live drive, like onPoiTap
        val placeholder = Place(
            id = "gtfs:${stop.stopId}",
            name = stop.name,
            location = app.vela.core.model.LatLng(stop.lat, stop.lon),
            category = "Bus stop",
        )
        reviewsJob?.cancel()
        _state.update {
            it.copy(
                selected = placeholder,
                results = emptyList(),
                center = placeholder.location,
                placesHere = emptyList(),
                reviews = emptyList(),
                stopDepartures = null,
                stopDeparturesLoading = true,
                stopDeparturesFor = placeholder.id,
                reviewsLoading = false,
                reviewsFound = 0,
                loadingDetails = false,
                photosLoading = false,
                pickingOrigin = false, pickingDest = false,
                pickingStop = false,
                directionsOpen = false,
            )
        }
        if (offlineNow()) { showCachedBoard(placeholder); return }
        viewModelScope.launch {
            val board = withContext(Dispatchers.IO) {
                runCatching { app.vela.core.data.transit.Transitous.boardFor(http, stop, app.vela.ui.DemoClock.epochSec()) }.getOrNull()
                    ?.also { if (it.lines.isNotEmpty()) transitBoardCache.put(stop.lat, stop.lon, it) }
            }
            _state.update { st ->
                if (st.selected?.id != placeholder.id) st
                else st.copy(stopDepartures = board?.takeIf { it.lines.isNotEmpty() }, stopDeparturesLoading = false, stopDeparturesFor = placeholder.id, stopDeparturesCachedAt = null)
            }
            android.util.Log.i("VelaDepartures", "stop icon lines=${board?.lines?.size ?: -1} ids=${app.vela.core.data.transit.Transitous.boardIds(stop).size}")
            if (board != null && board.lines.isNotEmpty()) startBoardRefresh(placeholder.id, stop)
        }
    }

    /** A tapped bike-share station: a light place with the station's counts, which the minute
     *  refresh keeps current (SPEC 8, Bike-share stations). No Google lookup. */
    fun onBikeStationTap(station: app.vela.core.data.transit.Transitous.BikeStation) {
        if (_state.value.navigating) return // dead during a live drive, like onTransitStopTap
        val place = bikeShare.placeOf(station)
        reviewsJob?.cancel()
        _state.update {
            it.copy(
                selected = place,
                results = emptyList(),
                center = place.location,
                placesHere = emptyList(),
                reviews = emptyList(),
                stopDepartures = null,
                stopDeparturesLoading = false,
                stopDeparturesFor = null,
                stopDeparturesCachedAt = null,
                reviewsLoading = false,
                reviewsFound = 0,
                loadingDetails = false,
                photosLoading = false,
                pickingOrigin = false, pickingDest = false,
                pickingStop = false,
                directionsOpen = false,
            )
        }
    }

    /** ALPR/Flock cameras for the viewport, when the layer is on. Mirrors [refreshTrafficControls]:
     *  high-zoom only, area-cached (cameras are static), 350 ms debounced, failure not cached. */
    private fun refreshFlock(south: Double, west: Double, north: Double, east: Double, zoom: Double) {
        // ALPR cameras are SPARSE landmarks people want from a neighborhood view (the way
        // maps.deflock.org shows them), not dense street furniture like stop signs - fetch from a wider
        // zoom than the traffic controls. The tag is rare, so the wider Overpass box stays light.
        if (!app.vela.ui.Flock.on.value || zoom < FLOCK_MIN_ZOOM) {
            flockBox = null
            flockJob?.cancel()
            if (flockOnRoute == null) flockOnRouteJobKey = 0 // a cancelled route pass has to be asked for again
            if (_state.value.flockCameras.isNotEmpty()) _state.update { it.copy(flockCameras = emptyList()) }
            return
        }
        val cLat = (south + north) / 2; val cLng = (west + east) / 2
        // WITH A ROUTE UP (the chooser or a drive) only the cameras ON a shown route draw: a long
        // route's overview is a low zoom over a whole metro, and every camera in it was a badge
        // and a cone to place on each pan (user 2026-10-02). Same test as the route counts
        // (within 45 m and facing the road).
        val st = _state.value
        val shown = if (st.navigating) listOfNotNull(st.activeRoute) else st.routes
        val routesKey = if (shown.isEmpty()) 0 else shown.fold(17) { h, r -> 31 * h + System.identityHashCode(r) }
        if (routesKey != flockRoutesKey) { flockRoutesKey = routesKey; flockBox = null; flockOnRoute = null; flockOnRouteJobKey = 0 }
        if (shown.isNotEmpty() && app.vela.data.FlockCameras.isLoaded) {
            // The on-route set is worked out ONCE per set of routes. It used to be recomputed over
            // the whole route every time the view left the cached box, which a camera following a
            // car does every few hundred meters: a compute thread busy for the whole drive, a new
            // list each time, and the camera source uploaded again for nothing.
            val all = flockOnRoute
            if (all == null) {
                if (flockOnRouteJobKey == routesKey) return // already being worked out
                flockOnRouteJobKey = routesKey
                flockJob?.cancel()
                flockJob = viewModelScope.launch {
                    val res = withContext(Dispatchers.Default) { shown.flatMap { app.vela.data.FlockCameras.along(it.polyline) }.distinct() }
                    if (flockRoutesKey != routesKey) return@launch // the routes changed meanwhile
                    flockOnRoute = res
                    diag.record("flock", "route set: ${res.size} camera(s) on ${shown.size} route(s)", "bundled dataset")
                    lastFlockViewport?.let { refreshFlock(it[0], it[1], it[2], it[3], it[4]) }
                }
                return
            }
            // Few enough to draw them all: set once, nothing to do as the view moves.
            if (all.size <= CONTROLS_ONSCREEN_CAP) {
                if (_state.value.flockCameras !== all) _state.update { it.copy(flockCameras = all) }
                return
            }
            // A very long route with more cameras than the cap: the nearest to the view, from the
            // list already in hand.
            flockBox?.let { b ->
                val insLat = (b[2] - b[0]) * 0.25; val insLng = (b[3] - b[1]) * 0.25
                if (cLat in (b[0] + insLat)..(b[2] - insLat) && cLng in (b[1] + insLng)..(b[3] - insLng)) return
            }
            val padLat = (north - south) * 0.5; val padLng = (east - west) * 0.5
            val s = south - padLat; val n = north + padLat; val w = west - padLng; val e = east + padLng
            flockBox = doubleArrayOf(s, w, n, e)
            val kept = capFlock(all.filter { it.loc.lat in s..n && it.loc.lng in w..e }, s, n, w, e)
            _state.update { it.copy(flockCameras = kept) }
            return
        }
        flockBox?.let { b ->
            val insLat = (b[2] - b[0]) * 0.25; val insLng = (b[3] - b[1]) * 0.25
            if (cLat in (b[0] + insLat)..(b[2] - insLat) && cLng in (b[1] + insLng)..(b[3] - insLng)) return
        }
        val padLat = (north - south) * 0.5; val padLng = (east - west) * 0.5
        val s = south - padLat; val n = north + padLat; val w = west - padLng; val e = east + padLng
        // FAST PATH: the bundled on-device dataset - instant, no Overpass round-trip. This is what makes
        // the layer draw like a tile instead of waiting on a network fetch per viewport (user 2026-07-13).
        if (app.vela.data.FlockCameras.isLoaded) {
            flockJob?.cancel()
            flockJob = viewModelScope.launch {
                val res = withContext(Dispatchers.Default) { app.vela.data.FlockCameras.inBox(s, w, n, e) }
                flockBox = doubleArrayOf(s, w, n, e)
                val kept = capFlock(res, s, n, w, e)
                diag.record("flock", "showing ${kept.size} camera(s) at z${"%.1f".format(zoom)}", "bundled dataset")
                _state.update { it.copy(flockCameras = kept) }
            }
            return
        }
        flockJob?.cancel()
        flockJob = viewModelScope.launch {
            delay(350)
            // fetchInBox returns NULL on failure (network/timeout/non-2xx), an empty list on a clean
            // "no cameras here". Record both to the shareable diagnostic (Settings -> Diagnostics): on
            // GrapheneOS adb logcat can't see app logs, so this is how a "cameras don't show" report is
            // actually diagnosable - the user shares diagnostics and the fetch outcome is right there.
            val res = withContext(Dispatchers.IO) {
                runCatching { app.vela.core.data.OverpassAlprCameras.fetchInBox(http, s, w, n, e) }.getOrNull()
            }
            if (res == null) {
                diag.record("flock", "camera fetch failed at z${"%.1f".format(zoom)}", "Overpass box [$s,$w,$n,$e]")
                android.util.Log.i("VelaFlock", "fetch FAILED zoom=$zoom")
                return@launch
            }
            flockBox = doubleArrayOf(s, w, n, e)
            val kept = capFlock(res, s, n, w, e)
            diag.record("flock", "showing ${kept.size} camera(s) at z${"%.1f".format(zoom)}", if (res.size != kept.size) "fetched ${res.size}, capped" else null)
            android.util.Log.i("VelaFlock", "fetched=${res.size} kept=${kept.size} zoom=$zoom")
            _state.update { it.copy(flockCameras = kept) }
        }
    }

    /** Cap the drawn cameras to the [CONTROLS_ONSCREEN_CAP] NEAREST the box center (a dense metro cell can
     *  hold hundreds; drawing them all clutters the map and costs tessellation). Shared by both the bundled
     *  and the Overpass paths. */
    private fun capFlock(res: List<app.vela.core.data.AlprCamera>, s: Double, n: Double, w: Double, e: Double): List<app.vela.core.data.AlprCamera> {
        if (res.size <= CONTROLS_ONSCREEN_CAP) return res
        val cLat0 = (s + n) / 2; val cLng0 = (w + e) / 2
        val lngScale = kotlin.math.cos(Math.toRadians(cLat0))
        return res.sortedBy {
            val dLat = it.loc.lat - cLat0; val dLng = (it.loc.lng - cLng0) * lngScale
            dLat * dLat + dLng * dLng
        }.take(CONTROLS_ONSCREEN_CAP)
    }

    // --- Offline ROUTING graphs (Settings → Offline routing) ---------------------------------

    private var routingOfferChecked = false

    /** Offer, once ever, the routing download for the region around Home (or around you when no
     *  Home is saved): with it installed, a mid-drive reroute can race the on-device engine
     *  against the network instead of waiting on it, and directions work with no signal. Asked
     *  after setup, on the bare map, online, and never again once answered or already installed. */
    private fun maybeOfferRouting() {
        if (routingOfferChecked) return
        val prefs = appContext.getSharedPreferences("vela_settings", android.content.Context.MODE_PRIVATE)
        if (prefs.getBoolean(ROUTING_OFFER_DONE, false)) { routingOfferChecked = true; return }
        val ob = app.vela.ui.Onboarding
        if (!ob.welcomeDone.value || ob.showLocationPrompt.value || ob.showNotifPrompt.value || ob.showVoicePrompt.value || ob.showDonatePrompt.value) return
        if (ob.carPromptArmed || ob.keepUpdatingArmed) return // another one-time prompt had this launch
        val s = _state.value
        if (s.navigating || s.directionsOpen || s.selected != null || s.results.isNotEmpty() || s.offline) return
        if (s.routingDownloadingId != null) return
        val anchor = s.home?.let { LatLng(it.lat, it.lng) } ?: s.myLocation ?: return
        routingOfferChecked = true
        viewModelScope.launch {
            val regions = runCatching { regionCatalog.manifest(app.vela.core.config.VelaLinks.obfManifest()) }.getOrDefault(emptyList())
            if (regions.isEmpty()) { routingOfferChecked = false; return@launch } // try again on a later idle
            val pick = app.vela.offline.RegionPick.routing(regions, anchor.lat, anchor.lng, obfStore.installedIds())
                ?: run { markRoutingOfferDone(); return@launch }
            if (pick.installed) { markRoutingOfferDone(); return@launch }
            val region = pick.region
            if (_state.value.poiPackRegions.isEmpty()) {
                val packs = runCatching { poiPackStore.manifest(app.vela.core.config.VelaLinks.poiPackManifest()) }.getOrDefault(emptyList())
                _state.update { it.copy(poiPackRegions = packs) }
            }
            val extras = regionExtrasMb(listOf(region))
            if (ob.carPromptArmed || ob.keepUpdatingArmed) { routingOfferChecked = false; return@launch } // armed while this was out
            ob.promptThisLaunch = true
            _state.update { it.copy(regionExtrasMb = it.regionExtrasMb + extras, routingOffer = region) }
        }
    }

    private fun markRoutingOfferDone() {
        appContext.getSharedPreferences("vela_settings", android.content.Context.MODE_PRIVATE)
            .edit().putBoolean(ROUTING_OFFER_DONE, true).apply()
    }

    fun answerRoutingOffer(download: Boolean) {
        val region = _state.value.routingOffer ?: return
        markRoutingOfferDone()
        _state.update { it.copy(routingOffer = null) }
        if (download) downloadRoutingGraph(region)
    }

    /** Reflect what's installed + fetch the obf region catalog. */
    fun refreshRoutingRegions() {
        _state.update { it.copy(routingInstalledIds = obfStore.installedIds()) }
        viewModelScope.launch {
            val regions = regionCatalog.manifest(app.vela.core.config.VelaLinks.obfManifest())
            _state.update { it.copy(routingRegions = regions) }
            val extras = regionExtrasMb(regions)
            _state.update { it.copy(regionExtrasMb = extras) }
            // The pack catalog too (revs + deltas) — Settings compares it against the installed pack
            // revisions to offer "Update places" on stale regions.
            refreshRegionUpdates()
            val packs = poiPackStore.manifest(app.vela.core.config.VelaLinks.poiPackManifest())
            withContext(Dispatchers.IO) { runCatching { poiPackStore.backfillDates(packs) } }
            _state.update {
                it.copy(
                    poiPackRegions = packs,
                    poiPackInstalledRevs = poiPackStore.installedIds().associateWith { id -> poiPackStore.installedRev(id) },
                )
            }
            // Again now that the pack catalog names a split region's shared pack.
            refreshRegionDates()
        }
    }

    /** Download + install [region]'s obf for fully-offline routing in that area, then the
     *  region's PLACE pack (whole-region POIs + addresses) so search/geocoding covers it offline too. */
    fun downloadRoutingGraph(region: app.vela.offline.RoutingRegion) {
        if (_state.value.routingDownloadingId != null) return
        regionCancel.set(false)
        _state.update { it.copy(routingDownloadingId = region.id, routingDownloadPct = 0, regionDownloadName = region.name) }
        downloadLaunch(region.name) {
            val ok = obfStore.download(region, active = { !regionCancel.get() }) { pct ->
                _state.update { it.copy(routingDownloadPct = pct) }
            }
            if (ok) obfStore.writeRev(region.id, region.rev)
            _state.update {
                it.copy(routingDownloadingId = null, routingInstalledIds = obfStore.installedIds())
            }
            // Success is announced once the WHOLE region is in (below); canceled stays quiet.
            if (!ok && !regionCancel.get()) showStatus(appContext.getString(R.string.mapvm_offline_routing_failed))
            // The rest of the region, in ONE flow under one card (2026-09-23): the place pack, the
            // Vela places file (Settings > Offline maps toggle, on by default) and the map itself.
            // They used to run as separate silent jobs after the pack's "ready" line, so the card
            // went away while the map, the biggest piece, was still downloading: a user turned
            // Wi-Fi off at "places ready" and got a gray map. "Ready" is said once, at the end.
            if (ok) {
                val packOk = !regionCancel.get() && downloadPoiPack(region, chained = true)
                val placesOk = !app.vela.ui.MapPoiPrefs.placesWithDownloads.value ||
                    (!regionCancel.get() && fetchRegionArchives(region, placesStore, app.vela.core.config.VelaLinks.placesManifest(), 1).also { if (it) refreshPlacesOverlays() })
                val mapOk = !regionCancel.get() && fetchRegionArchives(region, basemapStore, app.vela.core.config.VelaLinks.basemapManifest(), 2)
                // The region's station table (SPEC 8, Stations from OSM), a few KB, comes along
                // whatever dial osmStations says. It does not decide "ready".
                if (!regionCancel.get()) runCatching { app.vela.data.OsmStationFiles.download(appContext, region.id) }
                android.util.Log.i("VelaRegion", "${region.id}: pack=$packOk places=$placesOk map=$mapOk canceled=${regionCancel.get()}")
                // The whole region now holds everything its grid cells did (SPEC 7.6.5): drop them,
                // or offline search answers from both packs and lists every place twice.
                // Only once the region's own files are really on the phone: both steps above also
                // answer "complete" when nothing is published for the region and when its pack is a
                // big shared one that does not ride along.
                if (packOk && placesOk && cellStore.installed().any { it.regionId == region.id } && regionPlacesInstalled(region)) {
                    kotlinx.coroutines.withContext(Dispatchers.IO) { runCatching { cellStore.deleteRegion(region.id) } }
                    _state.update { it.copy(cellsInstalled = cellStore.installed()) }
                }
                if (mapOk) {
                    app.vela.offline.GlyphPackStore.ensureInstalled(appContext, http)
                    ensureWorldBasemap()
                    refreshBasemapArchive()
                }
                _state.update { it.copy(regionDownloadName = null, regionFileStep = null) }
                if (!regionCancel.get()) {
                    showStatus(
                        if (packOk && placesOk && mapOk) appContext.getString(R.string.mapvm_region_ready, region.name)
                        else appContext.getString(R.string.mapvm_region_incomplete, region.name),
                    )
                }
                refreshRegionUpdates()
            } else _state.update { it.copy(regionDownloadName = null) }
            // A "download all" batch continues with the next piece (the queue is empty otherwise).
            startNextQueuedRegion()
        }
    }

    /** Pull [region]'s offline place pack (best-effort — regions without a pack just skip). The pack
     *  catalog shares the routing catalog's region ids, so the graph's region row looks itself up.
     *  With [update] set, an installed pack is refreshed: by row-level DELTA when the manifest offers
     *  one matching the installed revision (a few MB), else by full re-download. */
    /** [geocoded] then [places], with the rows that are the typed address (per [carries]) pulled to
     *  the front and ordered by distance from [near]; everything else keeps Google's order. */
    private fun addressFirst(geocoded: List<Place>, places: List<Place>, near: LatLng?, carries: (Place) -> Boolean): List<Place> {
        val all = geocoded + places.filterNot { p -> geocoded.any { g -> g.name == p.name && g.location.distanceTo(p.location) < 60.0 } }
        val (hits, rest) = all.partition(carries)
        if (hits.size < 2) return hits + rest
        // The rows that agree with the WHOLE typed street (direction, street type) lead, nearest
        // first among equals: by distance alone "1451 Covell Place" came before "1451 W Covell Blvd".
        val q = lastAddressQuery
        return hits.sortedWith(
            compareByDescending<Place> { app.vela.core.util.AddressQuery.score(q, it.name, it.address) }
                .thenBy { if (near == null) 0.0 else it.location.distanceTo(near) },
        ) + rest
    }
    private var lastAddressQuery = "" // set by runSearch before addressFirst orders an address query

    // [tryDelta] false skips the delta, [tryWhole] false never falls back to the whole pack: the
    // automatic pass applies the delta and downloads the whole pack as separate steps.
    private suspend fun downloadPoiPack(
        region: app.vela.offline.RoutingRegion,
        update: Boolean = false,
        chained: Boolean = false,
        tryDelta: Boolean = true,
        tryWhole: Boolean = true,
    ): Boolean {
        // The region's own pack, or its parent's for a split country or state (RegionPacks). A big
        // shared parent does not ride along with a region download; "Get places" asks for it.
        // A catalog that could not be read is a failure, never "no pack published here".
        val packs = poiPackStore.manifestOrNull(app.vela.core.config.VelaLinks.poiPackManifest()) ?: run {
            android.util.Log.w("VelaRegion", "${region.id}: pack manifest unreadable")
            if (!chained) _state.update { it.copy(regionDownloadName = null) }
            return false
        }
        val pack = app.vela.offline.RegionPacks.packFor(region, packs, poiPackStore.installedIds())
        val installed = pack != null && pack.id in poiPackStore.installedIds()
        if (pack == null || (installed && !update) || (chained && !app.vela.offline.RegionPacks.autoWith(region, pack))) {
            if (!chained) _state.update { it.copy(regionDownloadName = null) }
            return true // nothing published for this region, or already here: nothing missing
        }
        _state.update { it.copy(poiPackDownloadingId = pack.id, poiPackDownloadPct = 0, updateStage = 0, regionDownloadName = region.name) }
        val canDelta = tryDelta && installed && pack.deltaUrl != null && poiPackStore.installedRev(pack.id) == pack.deltaFromRev
        var ok = false
        if (canDelta) {
            val t0 = android.os.SystemClock.elapsedRealtime()
            ok = poiPackStore.applyDelta(
                pack,
                onApply = { _state.update { it.copy(updateStage = 1) } },
                onFail = { why -> diag.record("delta", "place pack ${pack.id}: update not applied ($why)" + if (tryWhole) ", downloading the whole pack" else "") },
            ) { pct -> _state.update { it.copy(poiPackDownloadPct = pct) } }
            if (ok) diag.record("delta", "place pack ${pack.id}: update applied in ${android.os.SystemClock.elapsedRealtime() - t0} ms")
        }
        if (!ok && tryWhole && !regionCancel.get()) { // no delta path (or it failed) → full download replaces the pack
            _state.update { it.copy(updateStage = if (canDelta) 2 else 0, poiPackDownloadPct = 0) }
            ok = poiPackStore.download(pack, active = { !regionCancel.get() }) { pct -> _state.update { it.copy(poiPackDownloadPct = pct) } }
        }
        _state.update {
            it.copy(
                poiPackDownloadingId = null, updateStage = 0, regionDownloadName = if (chained) it.regionDownloadName else null,
                poiPackInstalledIds = poiPackStore.installedIds(),
                poiPackInstalledRevs = poiPackStore.installedIds().associateWith { id -> poiPackStore.installedRev(id) },
            )
        }
        if (ok) refreshRegionDates()
        // In a region download the one "ready" line comes at the very end (downloadRoutingGraph).
        if (ok && !chained) showStatus(appContext.getString(R.string.mapvm_poipack_ready, region.name))
        return ok
    }

    /** The region's places or map archives that are not installed yet, downloaded one by one with
     *  the region card showing [step] (1 places file, 2 map) and the percent; stops on cancel.
     *  True when everything the region needs from [store] is installed afterwards. */
    /** The region's place pack is installed, and its places archives too when those ride along. */
    private suspend fun regionPlacesInstalled(region: app.vela.offline.RoutingRegion): Boolean {
        val pack = runCatching {
            app.vela.offline.RegionPacks.packFor(region, poiPackStore.manifest(app.vela.core.config.VelaLinks.poiPackManifest()), poiPackStore.installedIds())
        }.getOrNull()
        if (pack == null || pack.id !in poiPackStore.installedIds()) return false
        if (!app.vela.ui.MapPoiPrefs.placesWithDownloads.value) return true
        val picks = archivesFor(region, runCatching { placesStore.manifest(app.vela.core.config.VelaLinks.placesManifest()) }.getOrDefault(emptyList()))
        return picks.isNotEmpty() && picks.all { it.id in placesStore.installedIds() }
    }

    private suspend fun fetchRegionArchives(
        region: app.vela.offline.RoutingRegion,
        store: app.vela.offline.PmtilesRegionStore,
        manifestUrl: String,
        step: Int,
    ): Boolean {
        // A manifest that could not be read is a failed step: taken as "nothing published", it
        // announced the region ready with no map and no places.
        val all = store.manifestOrNull(manifestUrl) ?: run {
            android.util.Log.w("VelaRegion", "${region.id}: ${if (step == 1) "places" else "map"} manifest unreadable")
            return false
        }
        val picks = archivesFor(region, all)
        var ok = true
        for (p in picks) {
            if (regionCancel.get()) return false
            if (p.id in store.installedIds()) continue
            _state.update { it.copy(regionFileStep = step, regionFilePct = 0, regionDownloadName = it.regionDownloadName ?: region.name) }
            val got = store.download(p, active = { !regionCancel.get() }) { pct -> _state.update { it.copy(regionFilePct = pct) } }
            if (!got) ok = false
        }
        _state.update { it.copy(regionFileStep = null) }
        return ok // no archive published for the region counts as complete: there is nothing to finish
    }

    /** Settings "Get places" / "Update places" on an installed routing region — pulls or refreshes just
     *  the place pack. Says so when the region has no pack published yet (the catalog builds out region
     *  by region), instead of silently doing nothing. */
    /** Which installed pieces of each region have a newer bake in their manifests: the routing obf
     *  (rev on the catalog row), the places archives and the basemap archives whose box centers sit
     *  inside the region. Runs with the catalog refresh (Offline maps open) and after an update. */
    private suspend fun refreshRegionUpdates() {
        // The rows' dates first: they read only the disk, and every update ends here.
        refreshRegionDates()
        val regions = _state.value.routingRegions
        // Read past a recent miss: the "partly downloaded" line sends people to this row's Update.
        val placesAll = runCatching { placesStore.manifestOrNull(app.vela.core.config.VelaLinks.placesManifest()) }.getOrNull().orEmpty()
        val mapsAll = runCatching { basemapStore.manifestOrNull(app.vela.core.config.VelaLinks.basemapManifest()) }.getOrNull().orEmpty()
        val places = placesStore.updatable(placesAll)
        val maps = basemapStore.updatable(mapsAll)
        val out = HashMap<String, MutableList<String>>()
        val mb = HashMap<String, Double>()
        // What a newer archive costs: its patch when the patch starts from the installed rev.
        fun cost(store: app.vela.offline.PmtilesRegionStore, a: app.vela.offline.PmtilesRegionStore.Region) =
            a.delta?.takeIf { it.fromRev == store.installedRev(a.id) && it.sizeMb > 0 }?.sizeMb ?: a.sizeMb
        for (r in regions) {
            if (r.id !in _state.value.routingInstalledIds) continue
            val kinds = ArrayList<String>()
            var size = 0.0
            // No recorded rev: installed before revs existed, older than any bake.
            if (r.rev > obfStore.installedRev(r.id)) { kinds += "routing"; size += r.sizeMb }
            fun inside(s: Double, w: Double, n: Double, e: Double) = r.covers((s + n) / 2, (w + e) / 2)
            // A piece that never arrived counts as an update too (2026-09-23): a region download cut
            // short before its map (Wi-Fi off, the app killed) left a gray map with no way to fetch it.
            val placesLacking = if (app.vela.ui.MapPoiPrefs.placesWithDownloads.value)
                archivesFor(r, placesAll).filter { it.id !in placesStore.installedIds() } else emptyList()
            val mapLacking = archivesFor(r, mapsAll).filter { it.id !in basemapStore.installedIds() }
            val placesNewer = places.filter { inside(it.s, it.w, it.n, it.e) }
            val mapNewer = maps.filter { inside(it.s, it.w, it.n, it.e) }
            if (placesLacking.isNotEmpty() || placesNewer.isNotEmpty()) kinds += "places"
            if (mapLacking.isNotEmpty() || mapNewer.isNotEmpty()) kinds += "map"
            size += placesLacking.sumOf { it.sizeMb } + mapLacking.sumOf { it.sizeMb } +
                placesNewer.sumOf { cost(placesStore, it) } + mapNewer.sumOf { cost(basemapStore, it) }
            if (kinds.isNotEmpty()) { out[r.id] = kinds; mb[r.id] = size }
        }
        val cellUpdates = runCatching { newerCells() }.getOrDefault(emptyMap())
        _state.update { it.copy(regionUpdates = out, regionUpdateMb = mb, cellUpdates = cellUpdates) }
    }

    /** Installed grid cells whose manifest rev is newer than the installed one, by region
     *  (SPEC 7.6.5). A cell is small, so its update is the whole zip again. */
    private suspend fun newerCells(): Map<String, List<app.vela.offline.CellStore.Cell>> {
        val installed = cellStore.installed()
        if (installed.isEmpty()) return emptyMap()
        val byId = cellStore.manifest(app.vela.core.config.VelaLinks.cellsManifest()).associateBy { it.id }
        return installed.mapNotNull { c -> byId[c.id]?.takeIf { it.rev > c.rev } }.groupBy { it.regionId }
    }

    /** Re-pull the newer cells of [regionId] (Offline maps > Downloaded, the row's Update). */
    fun updateCells(regionId: String) {
        val cells = _state.value.cellUpdates[regionId].orEmpty()
        if (cells.isNotEmpty()) downloadCells(cells)
    }

    /** Refresh everything installed for [region] that has a newer bake: the place pack (delta when
     *  offered), then every places and basemap archive inside the region, then the routing obf. One
     *  tap on the row's Update button; the progress card shows the region's name throughout. */
    /**
     * Bring one archive up to the manifest's revision: the published delta when there is one that
     * fits what is installed, the whole file otherwise.
     *
     * Every attempt is recorded (diagnostics ring, kind "delta", plus logcat VelaDelta) with what
     * it cost and why it fell back, because the failure worth seeing is not a crash: it is a region
     * that silently downloads itself whole every week while a patch sits published beside it.
     */
    private suspend fun refreshArchive(
        store: app.vela.offline.PmtilesRegionStore,
        region: app.vela.offline.PmtilesRegionStore.Region,
        step: Int? = null, // 1 = places, 2 = map: shown on the map card and the region's row
    ) {
        val progress: (Int) -> Unit = { pct -> _state.update { it.copy(regionFileStep = step ?: it.regionFileStep, regionFilePct = pct) } }
        val note: (String) -> Unit = { line ->
            app.vela.ui.RegionUpdates.lastResult.value = line
            diag.record("delta", line)
            android.util.Log.d("VelaDelta", line)
        }
        // A tapped Update always tries the patch first; the update setting only governs automatic ones.
        _state.update { it.copy(updateStage = 0, regionFileStep = step ?: it.regionFileStep, regionFilePct = 0) }
        if (region.delta != null) {
            val done = store.updateWithDelta(region, onProgress = progress, log = note, onApply = { _state.update { it.copy(updateStage = 1) } })
            if (done) { _state.update { it.copy(updateStage = 0) }; forgetOpenPlaceLinks("${region.id} updated"); return }
            // The patch did not apply (the note above says why): the whole file, and the card says so.
            _state.update { it.copy(updateStage = 2, regionFilePct = 0) }
        }
        wholeArchive(store, region, step, note)
    }

    /** [region]'s archive downloaded whole over the installed copy, never after deleting it: a
     *  failed or canceled download keeps the region. The Update button's and the automatic pass's
     *  one path. */
    private suspend fun wholeArchive(
        store: app.vela.offline.PmtilesRegionStore,
        region: app.vela.offline.PmtilesRegionStore.Region,
        step: Int?,
        note: (String) -> Unit,
    ): Boolean {
        val progress: (Int) -> Unit = { pct -> _state.update { it.copy(regionFileStep = step ?: it.regionFileStep, regionFilePct = pct) } }
        val ok = store.download(region, replace = true, active = { !regionCancel.get() }, onProgress = progress)
        if (ok) forgetOpenPlaceLinks("${region.id} redownloaded")
        _state.update { it.copy(updateStage = 0) }
        note("${region.id}: full download of ${"%.0f".format(region.sizeMb)} MB ${if (ok) "done" else "FAILED"}")
        return ok
    }

    fun updateRegion(region: app.vela.offline.RoutingRegion) {
        if (_state.value.poiPackDownloadingId != null || _state.value.routingDownloadingId != null || _state.value.regionUpdatingId != null) return
        regionCancel.set(false)
        _state.update { it.copy(regionUpdatingId = region.id, regionDownloadName = region.name, regionFilePct = 0) }
        downloadLaunch(region.name) { updateRegionNow(region) }
    }

    /** Every installed region with a newer bake of its pack, places, map or routing file: the
     *  rows' own Update test, for [updateAllRegions] (issue #801). */
    fun regionsWithUpdates(s: MapUiState = _state.value): List<app.vela.offline.RoutingRegion> =
        s.routingRegions.filter { r ->
            r.id in s.routingInstalledIds && (s.regionUpdates.containsKey(r.id) ||
                packFor(r)?.let { p -> p.id in s.poiPackInstalledIds && p.rev > (s.poiPackInstalledRevs[p.id] ?: 0) } == true)
        }

    /** MB [region]'s Update downloads: [MapUiState.regionUpdateMb] plus the place pack when its rev
     *  is newer, as its delta when the delta starts from the installed rev, else whole. A patch that
     *  does not apply falls back to the whole file, so this is what the update costs when it fits. */
    fun regionUpdateMb(region: app.vela.offline.RoutingRegion, s: MapUiState = _state.value): Double {
        var mb = s.regionUpdateMb[region.id] ?: 0.0
        val p = packFor(region)
        if (p != null && p.id in s.poiPackInstalledIds) {
            val have = s.poiPackInstalledRevs[p.id] ?: 0
            if (p.rev > have) mb += if (p.deltaUrl != null && p.deltaFromRev == have && p.deltaSizeMb > 0) p.deltaSizeMb.toDouble() else p.sizeMb.toDouble()
        }
        return mb
    }

    @Volatile private var updatingAll = false

    /** The rows' Update for every region that has one, in turn under one download card (issue
     *  #801). Cancel stops after the region in hand. */
    fun updateAllRegions() {
        if (_state.value.poiPackDownloadingId != null || _state.value.routingDownloadingId != null || _state.value.regionUpdatingId != null) return
        val regions = regionsWithUpdates()
        if (regions.isEmpty()) return
        regionCancel.set(false)
        updatingAll = true
        _state.update { it.copy(regionUpdatingId = regions.first().id, regionDownloadName = regions.first().name, regionFilePct = 0) }
        downloadLaunch(appContext.getString(R.string.settings_region_updates)) {
            try {
                for (region in regions) {
                    if (regionCancel.get()) break
                    _state.update { it.copy(regionUpdatingId = region.id, regionDownloadName = region.name, regionFilePct = 0) }
                    updateRegionNow(region)
                }
            } finally {
                updatingAll = false
                _state.update { it.copy(regionDownloadName = null, regionFileStep = null, regionUpdatingId = null, updateStage = 0) }
                refreshRegionUpdates()
            }
        }
    }

    /** One region's update, the body of [updateRegion]: the pack, then the places, the map and
     *  the routing file, each only when newer, with the row's state along the way. */
    private suspend fun updateRegionNow(region: app.vela.offline.RoutingRegion) {
          try {
            val kinds = _state.value.regionUpdates[region.id].orEmpty()
            val packRegion = packFor(region) // its own pack or its parent's
            if (packRegion != null && packRegion.id in poiPackStore.installedIds() && packRegion.rev > poiPackStore.installedRev(packRegion.id)) {
                downloadPoiPack(region, update = true)
            }
            fun inside(s: Double, w: Double, n: Double, e: Double) = region.covers((s + n) / 2, (w + e) / 2)
            if ("places" in kinds) {
                placesStore.updatable(placesStore.manifest(app.vela.core.config.VelaLinks.placesManifest()))
                    .filter { inside(it.s, it.w, it.n, it.e) }
                    .forEach { if (!regionCancel.get()) refreshArchive(placesStore, it, step = 1) }
                if (app.vela.ui.MapPoiPrefs.placesWithDownloads.value && !regionCancel.get()) {
                    fetchRegionArchives(region, placesStore, app.vela.core.config.VelaLinks.placesManifest(), 1)
                }
                refreshPlacesOverlays()
            }
            if ("map" in kinds) {
                basemapStore.updatable(basemapStore.manifest(app.vela.core.config.VelaLinks.basemapManifest()))
                    .filter { inside(it.s, it.w, it.n, it.e) }
                    .forEach { if (!regionCancel.get()) refreshArchive(basemapStore, it, step = 2) }
                if (!regionCancel.get() && fetchRegionArchives(region, basemapStore, app.vela.core.config.VelaLinks.basemapManifest(), 2)) {
                    app.vela.offline.GlyphPackStore.ensureInstalled(appContext, http)
                    ensureWorldBasemap()
                }
                refreshBasemapArchive()
            }
            // The station table when it is missing or rebaked. It is no reason to offer an update.
            if (!regionCancel.get()) runCatching { app.vela.data.OsmStationFiles.download(appContext, region.id) }
            if ("routing" in kinds && !regionCancel.get()) replaceRoutingFile(region)
          } finally {
            // In an Update all the next region's id follows at once; the run's own end clears it.
            _state.update { it.copy(regionDownloadName = null, regionFileStep = null, regionUpdatingId = if (updatingAll) it.regionUpdatingId else null, updateStage = 0) }
            refreshRegionUpdates()
          }
    }

    /** [region]'s routing file downloaded whole over the installed one, which stays until the new
     *  file is complete, with the row's progress. Routing files have no patches. */
    private suspend fun replaceRoutingFile(region: app.vela.offline.RoutingRegion): Boolean {
        _state.update { it.copy(routingDownloadingId = region.id, routingDownloadPct = 0, regionDownloadName = region.name) }
        val ok = obfStore.download(region, active = { !regionCancel.get() }) { pct -> _state.update { it.copy(routingDownloadPct = pct) } }
        if (ok) obfStore.writeRev(region.id, region.rev)
        _state.update { it.copy(routingDownloadingId = null, routingInstalledIds = obfStore.installedIds()) }
        return ok
    }

    /** Read every installed region's date again ([regionDates]): after anything that installs or
     *  updates a part. */
    private suspend fun refreshRegionDates() {
        val s = _state.value
        val dates = withContext(Dispatchers.IO) {
            runCatching {
                val obfIds = obfStore.installedIds()
                val cells = cellStore.installed().mapTo(HashSet()) { it.id }
                val packIds = poiPackStore.installedIds()
                s.routingRegions.filter { it.id in obfIds }.associate { r ->
                    val packId = packFor(r)?.id ?: r.id.takeIf { it in packIds }
                    r.id to app.vela.offline.RegionBakeDate.of(r, obfStore, poiPackStore, packId, listOf(placesStore, basemapStore), cells)
                }
            }.getOrNull()
        } ?: return
        _regionDates.value = dates
    }

    /** [region]'s place pack from the cached catalog: its own, or its parent's (RegionPacks). */
    fun packFor(region: app.vela.offline.RoutingRegion): app.vela.offline.RoutingRegion? =
        app.vela.offline.RegionPacks.packFor(region, _state.value.poiPackRegions, _state.value.poiPackInstalledIds)

    /** The pack a download of [region] brings along by itself, for its size estimate. */
    fun autoPackFor(region: app.vela.offline.RoutingRegion): app.vela.offline.RoutingRegion? =
        packFor(region)?.takeIf { app.vela.offline.RegionPacks.autoWith(region, it) && it.id !in _state.value.poiPackInstalledIds }

    fun downloadPoiPackFor(region: app.vela.offline.RoutingRegion, update: Boolean = false) {
        if (_state.value.poiPackDownloadingId != null || _state.value.routingDownloadingId != null) return
        regionCancel.set(false)
        downloadLaunch(region.name) {
            val available = app.vela.offline.RegionPacks.packFor(region, poiPackStore.manifest(app.vela.core.config.VelaLinks.poiPackManifest())) != null
            if (!available) {
                showStatus(appContext.getString(R.string.mapvm_poipack_unavailable, region.name))
                return@downloadLaunch
            }
            downloadPoiPack(region, update = update)
        }
    }

    /** The routing manifest's bbox `[S,W,N,E]` for region [id], from the cached manifest, or null. */
    private fun routingRegionBox(id: String): DoubleArray? =
        overlayManifestCache?.firstOrNull { it.id == id }?.let { doubleArrayOf(it.s, it.w, it.n, it.e) }

    fun deleteRoutingGraph(id: String) {
        obfStore.delete(id)
        // The place pack rides with the region: remove them together. A shared parent pack stays
        // while another installed piece of the same country or state still uses it.
        val region = _state.value.routingRegions.firstOrNull { it.id == id }
        val pack = region?.let { packFor(it) }
        val packId = pack?.id ?: id
        val stillUsed = pack != null && _state.value.routingRegions.any { r ->
            r.id != id && r.id in obfStore.installedIds() && packFor(r)?.id == packId
        }
        if (!stillUsed) poiPackStore.delete(packId)
        runCatching { cellStore.deleteRegion(id) } // and any grid cells of it (their places slices sit inside its box anyway)
        runCatching { app.vela.data.OsmStationFiles.delete(appContext, id) } // and its station table
        // The open places archives that came with this region go too: any whose bbox center sits
        // inside the region's box, plus a same-id archive.
        runCatching {
            val box = routingRegionBox(id)
            (listOf(id) + (box?.let { placesStore.idsInside(it[0], it[1], it[2], it[3]) } ?: emptyList()))
                .distinct().forEach { placesStore.delete(it) }
            (listOf(id) + (box?.let { basemapStore.idsInside(it[0], it[1], it[2], it[3]) } ?: emptyList()))
                .distinct().forEach { basemapStore.delete(it) }
        }
        refreshPlacesOverlays()
        (routeEngine as? app.vela.core.data.ObfRouteEngine)?.shutdown() // drop cached readers for the removed region
        _state.update {
            it.copy(routingInstalledIds = obfStore.installedIds(), poiPackInstalledIds = poiPackStore.installedIds(), cellsInstalled = cellStore.installed())
        }
        showStatus(appContext.getString(R.string.mapvm_offline_routing_removed))
    }

    /** When a map region is downloaded for offline use, also pull its POIs from
     *  OSM/Overpass into the on-device index so search works there with no signal. */
    fun downloadOfflinePois(south: Double, west: Double, north: Double, east: Double) {
        downloadLaunch(appContext.getString(R.string.download_label_offline_places)) {
            // PACK FIRST (issue #304, 2026-09-13). The place pack for the region that contains this
            // area is built on CI from a Geofabrik extract and already holds every POI, address and
            // street the Overpass queries below used to fetch live, for the whole region rather
            // than a 15 km box. Saving an area also pulls the region's graph, and the graph's
            // completion pulls its pack, so where a pack exists in the catalog the public Overpass
            // servers are not asked at all. The live path survives only for an area no pack
            // covers, which after the world catalog is nowhere Geofabrik publishes.
            val cLat0 = (south + north) / 2.0
            val cLng0 = (west + east) / 2.0
            // The ROUTING region holding the area, then its pack through RegionPacks (its own or its
            // parent's). A box test on the pack catalog alone named packs that do not hold the
            // area: Andorra's center sits in Spain's box, and Spain's pack has no Andorra in it.
            val region = runCatching { regionCatalog.manifest(app.vela.core.config.VelaLinks.obfManifest()) }.getOrDefault(emptyList())
                .filter { it.covers(cLat0, cLng0) }
                .minByOrNull { it.boxArea() }
            val packs = runCatching { poiPackStore.manifest(app.vela.core.config.VelaLinks.poiPackManifest()) }.getOrDefault(emptyList())
            val pack = region?.let { app.vela.offline.RegionPacks.packFor(it, packs, poiPackStore.installedIds()) }
            if (region != null && pack != null) {
                when {
                    pack.id in poiPackStore.installedIds() -> Unit // already searchable offline
                    // A big shared parent pack is never pulled without asking: say where to get it.
                    !app.vela.offline.RegionPacks.autoWith(region, pack) ->
                        showStatus(appContext.getString(R.string.mapvm_area_pack_big, pack.name.substringBefore(" (").trim()))
                    // Region installed before packs existed (or the pack download failed): fetch it now.
                    region.id in obfStore.installedIds() -> downloadPoiPackFor(region)
                    // Otherwise the region download this save triggered brings the pack with it.
                    else -> showStatus(appContext.getString(R.string.mapvm_area_uses_pack, pack.name))
                }
                return@downloadLaunch
            }
            val pois = withContext(Dispatchers.IO) { OverpassPois.fetch(http, south, west, north, east) }
            if (pois.isNotEmpty()) {
                withContext(Dispatchers.IO) { offlinePoiStore.add(pois) }
                showStatus(appContext.getString(R.string.mapvm_saved_places_offline, pois.size))
            }
            // Also pull the address data so offline search can GEOCODE an arbitrary typed address and route
            // to it. Geocoding wants coverage well beyond the few blocks of tiles on screen, so this fetch
            // is PADDED to a ~15 km minimum span around the viewport center — a downloaded area then routes
            // to an address across the whole metro, not just what was visible. Two OSM sources:
            //   • addr:housenumber points → house-precise where mapped,
            //   • named road centerlines → street-level fallback where OSM has the road but no house numbers
            //     (the reality in new US suburbs — houses are thin, streets are complete).
            // Big bodies, so the no-call-timeout client (the shared 12 s scrape cap would abort mid-read).
            val cLat = (south + north) / 2.0
            val cLng = (west + east) / 2.0
            val aS = minOf(south, cLat - GEOCODE_PAD_DEG)
            val aN = maxOf(north, cLat + GEOCODE_PAD_DEG)
            val aW = minOf(west, cLng - GEOCODE_PAD_DEG)
            val aE = maxOf(east, cLng + GEOCODE_PAD_DEG)
            val addrs = withContext(Dispatchers.IO) {
                runCatching { OverpassPois.fetchAddresses(offlineDownloadHttp, aS, aW, aN, aE) }.getOrDefault(emptyList())
            }
            if (addrs.isNotEmpty()) withContext(Dispatchers.IO) { addressStore.add(addrs) }
            val streets = withContext(Dispatchers.IO) {
                runCatching { OverpassPois.fetchStreets(offlineDownloadHttp, aS, aW, aN, aE) }.getOrDefault(emptyList())
            }
            if (streets.isNotEmpty()) withContext(Dispatchers.IO) { addressStore.addStreets(streets) }
            // One combined notice: N addresses over M streets are now routable offline.
            val streetNames = streets.map { it.street }.distinct().size
            if (addrs.isNotEmpty() || streets.isNotEmpty()) {
                showStatus(appContext.getString(R.string.mapvm_saved_addresses_offline, addrs.size, streetNames))
            }
        }
    }

    /** How many offline address+street rows are indexed. Settings uses this to decide whether to nudge a
     *  user whose SAVED areas predate the geocoder (they have tiles/POIs but no address data). */
    fun offlineAddressCount(cb: (Int) -> Unit) {
        viewModelScope.launch {
            val n = withContext(Dispatchers.IO) {
                runCatching { addressStore.count() + addressStore.streetCount() }.getOrDefault(0)
            }
            cb(n)
        }
    }

    /** Re-fetch offline POIs + the address/street index for every already-saved map area, so areas
     *  downloaded before the geocoder existed become address-searchable without the user hunting each one
     *  down. Each area runs the same padded fetch as a fresh download. */
    fun refreshOfflineDataForSavedAreas() {
        app.vela.offline.OfflineMaps.list(appContext) { regions ->
            regions.forEach { r ->
                app.vela.offline.OfflineMaps.boundsOf(r)?.let { b ->
                    downloadOfflinePois(b.latitudeSouth, b.longitudeWest, b.latitudeNorth, b.longitudeEast)
                }
            }
        }
    }

    /** OkHttp with the scrape-bounding call-timeout removed (see the offline-download rule) — for the
     *  large Overpass address body only; the shared [http] stays for the small POI fetch. */
    private val offlineDownloadHttp by lazy {
        http.newBuilder()
            .callTimeout(java.time.Duration.ZERO)
            .readTimeout(java.time.Duration.ofSeconds(120))
            .build()
    }

    companion object {
        private val LEADING_DIGITS = Regex("""^\s*(\d+)""")
        /** Offline this long during a drive and the arrival time goes white (MapUiState.trafficStale). */
        const val TRAFFIC_STALE_MS = 120_000L
        /** After a lost network, the offline check runs again this much later. */
        const val LOST_RECHECK_MS = 2_000L
        const val DRAWINGS_LIST_ID = "list:drawings"
        /** Vela leaving the screen this near a drive's destination saves the parking spot (AutoParking). */
        private const val PARK_NEAR_DEST_M = 400.0
        /** How long an along-route search waits for the open router to price its places. */
        private const val DETOUR_WAIT_MS = 3_000L
        /** A name match "near you" that replaces a far view's results is within this of you. */
        private const val HOME_NAME_MAX_M = 40_000.0
        /** A GPX file larger than this is not read (openGpxFile). */
        private const val GPX_MAX_BYTES = 20_000_000
        /** Id prefix of a results row that stands for a custom map's planned route. */
        const val ROUTE_ROW_ID = "shape-route:"
        /** Closer than this to a planned route's first stop, the trip starts from where you are. */
        private const val TRIP_AT_START_M = 150.0
        /** Within this of the first stop, the trip runs from you to it and on; farther, it is shown as planned. */
        private const val TRIP_NEAR_M = 50_000.0
        /** Id of a round trip's end: where you were when it was planned ([MapViewModel.applyTrip]). */
        private const val ROUND_TRIP_END_ID = "round-trip-end"
        /** [MapUiState.routingDownloadingId] while grid cells download (no catalog row carries it). */
        const val CELLS_DOWNLOAD_ID = "cells"
        /** How long an informational heads-up card stays before dismissing itself. */
        const val CLOSED_OPEN_PLACES_CAP = 2000
        const val STATUS_AUTO_MS = 10_000L
        /** Gap between two Google lookups of a Takeout import: a list of hundreds searched back to
         *  back reads as a bot. The default of `TakeoutDials.gapMs`. */
        const val TAKEOUT_LOOKUP_GAP_MS = 400L
        /** A running Takeout import saves its list after this many lookups (issue #761). */
        const val TAKEOUT_SAVE_EVERY = 25
        /** A tapped offline globe probes Vela's own config host (no Google contact). */
        // The connectivity probe heads the signed settings file (VelaLinks.calibration()).

        /** Average size of one saved map tile, for the area-download estimate ([areaDownloadPlan]):
         *  OpenFreeMap tiles sampled at 26 to 170 KB, plus the terrain layer that rides along. */
        const val AREA_TILE_KB = 110.0
        /** The area picker frame's insets, as fractions of the map (shared with MapScreen's overlay). */
        const val AREA_FRAME_L = 0.07
        const val AREA_FRAME_R = 0.07
        const val AREA_FRAME_T = 0.18
        const val AREA_FRAME_B = 0.34
        /** More tiles than this is too large to save as one area: about half of a large US state at
         *  full detail (~41k tiles), a few hundred MB outside cities (Woodland to Dixon, 509 tiles,
         *  measured at 5.9 MB against the estimate's 5). */
        const val AREA_MAX_TILES = 60_000
        /** What a place tap loads before "More photos" / All reviews (2026-09-23, FullPlaceLoad off). */
        const val FIRST_PHOTOS = 6
        const val FIRST_REVIEWS = 10
        /** How long after a place tap [logPlaceLoadTally] reads the Google request delta. */
        private const val PLACE_LOAD_TALLY_MS = 12_000L
        /** Per-place cache ages, the defaults of [PlaceCacheDials]. */
        const val PHOTOS_CACHE_MS = 6 * 3_600_000L
        const val REVIEWS_CACHE_MS = 6 * 3_600_000L
        const val DETAILS_CACHE_MS = 15 * 60_000L
        /** How long the in-drive stop card waits for its detour figure. The card is already on
         *  screen; past this the offer simply carries no minutes rather than holding a stale
         *  spinner over a drive. */
        private const val NAV_DETOUR_TIMEOUT_MS = 8_000L

        /** Past this from the trip's chosen start, Start re-plans from where you are (issue #463). */
        private const val AUTO_START_TTL_MS = 45_000L
        private const val START_FROM_ME_M = 150.0
        /** The least window a typed street address is searched over, and how near a result has to
         *  be to count as "the address around here": about a metro area. */
        private const val ADDRESS_SEARCH_SPAN_M = 40_000.0
        /** Without Google and with `openNameLead` off, a name Vela's own data finds within this of the view's center (or inside the view) is answered without the open geocoder. */
        const val GOOGLE_FREE_NEAR_M = 3_000.0
        /** The most "near" can mean, however wide the view (issue #652). */
        const val GOOGLE_FREE_NEAR_CAP_M = 25_000.0
        /** A view wider than this is a search for a place's fame, not its distance. */
        const val GOOGLE_FREE_WIDE_M = 50_000.0
        /** Vela's own places a search without Google keeps: `OfflinePoiStore.search`'s own limit. */
        private const val OWN_SEARCH_LIMIT = 30
        /** A directions link's start this close to the fix is "from here" (Telegram sends the fix). */
        private const val LINK_ORIGIN_HERE_M = 150.0
        /** A link's named point: a search hit farther than this from the point is not it. */
        private const val LINK_ANCHOR_MAX_M = 50_000.0
        /** A hit of exactly a link's name this close to its point is the place it names. */
        private const val LINK_NAMED_HIT_M = 100.0
        /** The most points dragged onto a link's route that are kept. */
        private const val LINK_VIAS_MAX = 12
        /** How long one place of a link's trip may take to look up before it counts as not found. */
        private const val LINK_PLACE_TIMEOUT_MS = 8_000L
        /** A bare point's name in a link, under [LINK_PLACE_TIMEOUT_MS] so the point is kept. */
        private const val LINK_PIN_NAME_MS = 6_000L
        private const val ROUTING_OFFER_DONE = "routing_offer_done"
        const val TRIP_AUTO_CLEAR = "trip_auto_clear"
        const val KEY_DISMISSED = "dismissed"
        /** Minutes between two looks at the settings file for notices while Vela is on screen. */
        const val NOTICE_CHECK_MIN = 15.0
        const val KEY_SAVED_PIN_TIP = "saved_pin_tip_done"
        const val CONTROLS_MIN_ZOOM = 16.0 // draw traffic lights/stop signs only when zoomed in this close
        /** The least time between two offline-basemap source swaps. A swap re-points every basemap
         *  layer and re-lays out the map, so at a downloaded region's edge this is what keeps a pan
         *  along the border from stuttering on every camera idle (issue #552). */
        const val BASEMAP_SWAP_COOLDOWN_MS = 2_000L
        /** Offline away from every downloaded region, the camera zoom under which the world file
         *  still mounts (dial `offlineCachedStreetsZoom`). Under 8 MapLibre draws the file's own z7
         *  tiles, its deepest; a street-zoom session leaves few tiles that far out in the cache. */
        const val OFFLINE_WORLD_BELOW_ZOOM = 8.0
        const val SAT_DEEP_PROBE_ZOOM = 15.0 // probe deep-imagery availability once this close (a cover from 15.6 where Esri ends at 17, issue #1018)
        // One glyph per intersection: per-approach OSM nodes within this radius merge before draw.
        // 30 m was the spoken pass-the-light radius and it is too tight for a real four-way, where
        // the stop line on each approach sits well back from the middle: a wide junction drew two
        // lights where one in the center says the same thing (user 2026-09-18, from a drive). 45 m
        // still keeps the next junction down a dense grid block separate.
        const val CONTROLS_CLUSTER_M = 45.0
        const val CONTROLS_ROUTE_CAP = 800 // max controls from a route-corridor fetch (nearest-to-start wins) —
        // the corridor is thin so a whole drive stays modest; this is a dense-metro backstop, and the layer's
        // symbols are allowOverlap (no per-frame collision), so the cap can sit above the viewport one.
        // Show ALPR cameras from ROUTE-OVERVIEW zoom (~z11-12), the "I know this route has cameras but
        // don't see any" view. z11 was tried 2026-07-13 and reverted the same day because the padded
        // Overpass box (~16x bigger) with a full-body read + full-DOM parse per pan OOM'd the heap; the
        // follow-up note said route-overview visibility needed a path without the giant box. That path
        // exists now: the BUNDLED on-device dataset answers fetchInBox with no network and the Overpass
        // fallback stream-parses, so z11 is back (alltechdev re-proved it in the vela-dpad fork, #131).
        const val FLOCK_MIN_ZOOM = 11.0
        const val SPEEDCAM_MIN_ZOOM = 8.0
        val CIVIC_GROUPS = setOf("park", "edu", "civic") // the "not really a business" ambient tier
        const val SUGGEST_NEAR_M = 80_000.0 // ~a metro radius: suggestions inside it rank first
        /** The automatic region update pass: a minute after start, at most once in 20 hours. */
        const val AUTO_PATCH_DELAY_MS = 60_000L
        const val AUTO_PATCH_EVERY_MS = 20 * 60 * 60 * 1000L
        const val AUTO_PATCH_POLL_MS = 3 * 60 * 60 * 1000L
        const val AUTO_PATCH_NET_DELAY_MS = 15_000L
        /** After a drive ends, before the pass it allows. */
        const val AUTO_PATCH_DRIVE_END_DELAY_MS = 30_000L
        const val KEY_AUTO_PATCH_AT = "region_autopatch_at"
        /** Set when a pass left a whole file for Wi-Fi: the next pass on Wi-Fi skips the 20 h gate. */
        const val KEY_AUTO_WHOLE_OWED = "region_autowhole_owed"
        /** From a change to Update downloaded regions to the pass it starts. */
        const val AUTO_PATCH_SETTING_DELAY_MS = 3_000L
        const val TRANSIT_LINES_MIN_ZOOM = 8.0   // colored rail lines: trains from here
        const val TRANSIT_LINES_METRO_ZOOM = 10.5 // and subway, tram and light rail from here
        /** Transit line grid cells, degrees: ~5 km at subway level, ~50 km for rail only. */
        const val TRANSIT_LINE_CELL_METRO_DEG = 0.05
        const val TRANSIT_LINE_CELL_RAIL_DEG = 0.5
        /** Compiled; the dial `transitLineCells` sets it (`OpenServiceDials`). */
        const val TRANSIT_LINE_CELLS_PER_VIEW = app.vela.core.data.OpenServiceDials.TRANSIT_LINE_CELLS
        const val TRANSIT_LINE_CELLS_KEPT = 96
        /** GTFS stop icons from street-ish zoom (denser than cameras). Compiled; the dial
         *  `transitStopsMinZoom` raises it (`OpenServiceDials`). */
        const val TRANSIT_STOPS_MIN_ZOOM = app.vela.core.data.OpenServiceDials.TRANSIT_STOPS_MIN_ZOOM
        /** A saved or recent place takes a listing's details only from one this close to it. */
        const val SAVED_ENRICH_MAX_M = 250.0
        const val SAVED_ENRICH_SAME_SPOT_M = 30.0
        const val CONTROLS_ONSCREEN_CAP = 400 // max controls handed to the map (nearest-to-center wins) — a
                                              // dense metro's padded box can carry 1000+, and every handed
                                              // symbol is re-collided per drag frame (budget-GPU jank)
        const val STALE_LOCATION_MS = 12_000L // gray the dot after this long with no fix
        const val SPEED_HOLD_MS = 3_000L // hold a speedless-fix speed at most this long, then show 0
        const val SPEED_ZERO_MS = 6_000L // no fixes AT ALL for this long → zero the mph. Two full cycles
                                         // of the worst normal chipset cadence (~3 s under canopy) — at
                                         // 3 s the zeroer fired BETWEEN ordinary fixes (56→0→56 flicker)
        const val NETWORK_FIX_QUIET_MS = 12_000L // use a NETWORK fix (dot only) when GPS has been quiet
                                                 // this long (OsmAnd's NOT_SWITCH_TO_NETWORK window)
        const val NAV_STARVED_MS = 10_000L // navigating without a guidance-quality fix this long → chip
        // Tunnel dead reckoning (route-constrained): when the GPS feed stops mid-drive while
        // solidly on-route, keep advancing along the route at the last speed (decaying) so the
        // puck, banner, ETA and voice keep working through the outage - Google's behavior.
        const val DR_START_MS = 3_500L    // feed gap before synthesis starts (the view's own 3 s blind reckon covers less)
        const val DR_DECAY_S = 60.0       // the assumed speed decays with this tau (no evidence we're still moving)
        const val DR_MIN_SPEED = 1.5      // stop synthesizing below this (and never start from a standstill)
        const val DR_MAX_M = 3_000.0      // hard cap on blind travel - longer than any common tunnel, short enough to bound a wrong guess
        const val DR_TURN_HOLD_M = 15.0   // blind travel holds this short of the next turn: it never takes a turn the driver may not (issue #745)

        /** Meters along the route where blind travel at [speedMps] stops: [DR_TURN_HOLD_M] short of
         *  the next turn, and with [scaled] also short of the distance at which the engine takes a
         *  point as at the turn (`NavEngine.atTurnM`), where it says the turn and moves the step. */
        fun drCapM(traveledM: Double, toTurnM: Double, speedMps: Double, scaled: Boolean): Double =
            traveledM + toTurnM - DR_TURN_HOLD_M - (if (scaled) app.vela.core.nav.NavEngine.atTurnM(speedMps) else 0.0)
        const val SPEED_LIMIT_FORGET_M = 300.0 // drive this far past the last KNOWN limit with only
                                               // untagged snaps → clear the badge (don't show a stale limit)
        const val NAV_STOP_MATCH_M = 60.0   // a tapped place this close to a stop IS that stop (issue #604)
        /** A search's wait for Google while Vela's requests are failing (`unlessLinkDown`). */
        const val DEAD_LINK_SEARCH_MS = 2_500L
        /** How often that wait looks at the link. */
        const val LINK_POLL_MS = 250L
        const val OFFLINE_ADDR_FILL = 20      // offline search rows whose blank address is filled from the index
        const val OFFLINE_AT_ADDR_M = 40.0    // a POI this close to a typed address is "at" it
        const val RESUME_MAX_AGE_MS = 60 * 60 * 1000L // a persisted nav older than this = that drive is long
                                                      // over; don't offer to resume it on the next launch
        const val NAV_HEARTBEAT_MS = 5 * 60 * 1000L   // refresh the resume timestamp this often WHILE driving,
                                                      // so RESUME_MAX_AGE_MS measures time since the interruption
                                                      // (not since nav START) — else a >60 min drive can never resume
        const val REPLAY_SPEEDUP = 3f // trip replays play this many × real time — the map view scales
                                      // the puck's dead-reckoning/easing clocks by it so replays glide
                                      // like live drives instead of surging per fix
        // Max ambient POIs handed to the map layer. Bounds symbol-collision cost per frame so old
        // phones (Pixel 5a) stay smooth while dragging; the collider only paints ~a few dozen anyway.
        // Ambient on-screen cap is ZOOM-TIERED, Google-style (2026-07-17): Google shows a handful of
        // POIs at a wide browse zoom and reveals more as you zoom in. We used a flat 140, so a dense
        // downtown re-ran symbol-collision placement over ~140 icons+labels EVERY drag frame on the
        // main thread = the "so many dots, laggy" report. The cap now ramps 45 (wide, ambient fetch
        // floor z14) -> 140 (z17.5+), cutting the per-frame collision ~3x exactly where it hurts
        // (zoomed-out) while keeping full detail zoomed in. NB Vela's MapLibre zoom reads ~1 below
        // Google's for the same extent (512px tiles), so z14 here ~ Google z15.
        const val AMBIENT_ONSCREEN_CAP = 140
        const val AMBIENT_ONSCREEN_CAP_MIN = 45
        fun ambientCap(zoom: Double): Int {
            // Both ends of the zoom-tiered cap are fleet-tunable through calibration.json
            // ("ambientCapMin" / "ambientCapMax") - the direct dial if a device class ever
            // needs fewer symbols without an app release. Held to 10-200 and 20-300, the top
            // never under the bottom.
            val lo = app.vela.ui.AppTune.value("ambientCapMin", AMBIENT_ONSCREEN_CAP_MIN.toDouble()).coerceIn(10.0, 200.0)
            val hi = app.vela.ui.AppTune.value("ambientCapMax", AMBIENT_ONSCREEN_CAP.toDouble()).coerceIn(20.0, 300.0).coerceAtLeast(lo)
            return (lo + ((zoom - 14.0).coerceIn(0.0, 3.5) / 3.5) * (hi - lo)).toInt()
        }
        // Half-span (degrees) the offline geocoder's address/street fetch is padded to around the viewport
        // center — ~10 km lat each way (a bit less in lng at mid-latitudes), so a downloaded area can route
        // to an arbitrary address across the surrounding metro, not just the blocks that were on screen.
        const val GEOCODE_PAD_DEG = 0.09
    }
}

/** Smallest absolute angle between two compass bearings, in degrees (0..180). */
private fun angleDiff(a: Double, b: Double): Double =
    kotlin.math.abs(((a - b + 540.0) % 360.0) - 180.0)
