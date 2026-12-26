package app.vela.car.screen

import androidx.car.app.CarContext
import app.vela.car.CarMapRenderer
import app.vela.car.CarRouteLine
import app.vela.core.data.MapDataSource
import app.vela.core.data.PlaceShortcutStore
import app.vela.core.data.RecentPlaceStore
import app.vela.core.data.SavedPlaceStore
import app.vela.core.location.LocationProvider
import app.vela.core.nav.NavSession
import app.vela.core.voice.VoiceGuide

/** The `:core` singletons the car screens share (all the same instances the phone app uses). */
data class CarDeps(
    val navSession: NavSession,
    val locationProvider: LocationProvider,
    val mapDataSource: MapDataSource,
    val recentPlaces: RecentPlaceStore,
    val savedPlaces: SavedPlaceStore,
    val shortcuts: PlaceShortcutStore,
    val voiceGuide: VoiceGuide,
    // Offline search on the car: the same on-phone place and address stores the phone's offline
    // search reads, so a car search with no signal still finds what the downloaded packs hold.
    val offlinePois: app.vela.core.data.OfflinePoiStore,
    val offlineAddresses: app.vela.core.data.OfflineAddressStore,
    // The shared client, for the UK fuel price file the result rows read (UkFuelPrices.fill).
    val http: okhttp3.OkHttpClient,
    // The downloaded basemaps, which the car map draws from with no internet.
    val basemapStore: app.vela.offline.BasemapTileStore,
    // The Vela voice, for a process the car started (GuidanceVoiceSetup).
    val piperSynth: app.vela.voice.PiperSynth,
    // The places archives (downloaded or streamed), which a search Google refused reads (CarOpenSearch).
    val placesStore: app.vela.offline.PlacesTileStore,
    // The drive's drawn line, shared with the cluster's map.
    val routeLine: CarRouteLine,
) {
    /** For a streamed places archive: bounded, as the phone's, so a stalled range never holds a
     *  search up for long. */
    val archiveHttp: okhttp3.OkHttpClient by lazy { http.newBuilder().callTimeout(8, java.util.concurrent.TimeUnit.SECONDS).build() }

    // ONE shared map renderer for the whole car session. Per-screen renderer instances DON'T work:
    // swapping the surface callback to a new instance doesn't re-deliver onSurfaceAvailable, so the
    // new renderer never gets the surface and the map freezes. All screens use this same instance
    // (set as the callback in each onStart) and just switch its mode (browse / preview / nav).
    private var sharedRenderer: CarMapRenderer? = null
    fun mapRenderer(ctx: CarContext): CarMapRenderer =
        sharedRenderer ?: CarMapRenderer(ctx, locationProvider, navSession, basemapStore, http, voiceGuide, routeLine = routeLine).also { sharedRenderer = it }
    fun stopMapRenderer() { sharedRenderer?.stop() }
}
