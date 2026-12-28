package app.vela

import android.app.Application
import android.content.Context
import app.vela.core.diag.DiagLog
import app.vela.diag.CrashCatcher
import app.vela.ui.AppLocale
import app.vela.ui.Onboarding
import app.vela.ui.Traffic
import app.vela.ui.TransitLayer
import app.vela.ui.Units
import app.vela.ui.theme.AppTheme
import app.vela.ui.theme.DynamicColor
import dagger.hilt.android.HiltAndroidApp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltAndroidApp
class VelaApp : Application(), coil.ImageLoaderFactory {
    @Inject lateinit var diag: DiagLog
    @Inject lateinit var http: okhttp3.OkHttpClient
    @Inject lateinit var locationProvider: app.vela.core.location.LocationProvider
    // Built here, before anything below asks for a link: the store applies the cached bundle's
    // pushed links as it is made, and the fonts and camera fetches at start read them.
    @Inject lateinit var calibrationStore: app.vela.core.config.CalibrationStore

    /** Coil with a HARD memory-cache cap. The default budget is ~25% of the app's heap CLASS,
     *  and largeHeap makes that class huge - on a 512 MB large heap Coil happily retains up to
     *  ~128 MB of decoded gallery bitmaps by design, which is most of the "rapid place churn
     *  runs into the ceiling" OOM (issue #182; measured: 3 gallery-bearing places grew the live
     *  Dalvik heap 14 -> 94 MB). 48 MB still holds a couple of screens of thumbnails + a hero
     *  or two; everything else re-decodes from Coil's disk cache, which is untouched. */
    override fun newImageLoader(): coil.ImageLoader = coil.ImageLoader.Builder(this)
        // The shared client (Google hosts go over Cronet and are counted), with Chrome's image
        // headers put on Google image requests first; Coil's own client said "okhttp/4.12.0".
        // A photo is a download, not an API call: under the shared client's 12 s deadline a sheet's
        // photos loading together on a slow link all failed at once. Cronet waits as long as this.
        .okHttpClient {
            http.newBuilder()
                .callTimeout(IMAGE_CALL_TIMEOUT_S, java.util.concurrent.TimeUnit.SECONDS)
                .apply { interceptors().add(0, app.vela.core.net.GoogleTransport.imageHeaders) }
                .build()
        }
        // A picture on disk is served as it is: Google's photo URLs name one fixed image, and with
        // HTTP freshness rules every reopen and repeated tile went back to Google.
        .respectCacheHeaders(false)
        .memoryCache {
            coil.memory.MemoryCache.Builder(this)
                .maxSizeBytes(if (app.vela.ui.MemoryPressure.lowRam) 16 * 1024 * 1024 else 48 * 1024 * 1024)
                .build()
        }
        .build()

    /** Apply the persisted in-app language to the Application context too (no-op when following the
     *  system), so `getString` from the ViewModel/nav-notification also localizes — resolved at launch
     *  from the saved pref (an in-session change re-reads it on next launch). */
    /**
     * Hand OS memory pressure to every holder that owns a large or native allocation (ported from
     * vela-dpad, 2026-07-23). Before this existed nothing in the app implemented
     * ComponentCallbacks2, so a TRIM_MEMORY_COMPLETE released nothing at all and the OS had no
     * option but to kill us. Coil's own cache is trimmed here; everything else releases through
     * [app.vela.ui.MemoryPressure].
     */
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        app.vela.ui.MemoryPressure.dispatch(level)
        // In the background: write the Google session to disk now.
        if (level >= android.content.ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN) app.vela.web.SessionCookies.flushSoon()
        app.vela.diag.TripNote.add("memory: the system asked for memory back (level $level)")
        if (app.vela.ui.MemoryPressure.isSevere(level)) {
            runCatching { coil.Coil.imageLoader(this).memoryCache?.clear() }
        }
    }

    override fun attachBaseContext(base: Context) {
        super.attachBaseContext(AppLocale.attachApp(base))
    }

    /** In the app language as it is now, not as it was at launch: a language change replaces
     *  [AppLocale.appResources] (SPEC 9.4). */
    override fun getResources(): android.content.res.Resources = AppLocale.appResources ?: super.getResources()

    override fun onCreate() {
        // Before super.onCreate injects anything: a dial read while the graph is built (the
        // fan-out's ambientFanoutPermits) takes the adb override too.
        app.vela.ui.AppTune.install()
        super.onCreate()
        // A build's own data links (a local test server, -PobfManifestUrl= and the like), before
        // anything fetches. Blank means the compiled default in VelaLinks.
        app.vela.core.config.VelaLinks.compiled = mapOf(
            app.vela.core.config.VelaLinks.OBF_MANIFEST to BuildConfig.OBF_MANIFEST_URL,
            app.vela.core.config.VelaLinks.OVERLAY_MANIFEST to BuildConfig.OVERLAY_MANIFEST_URL,
            app.vela.core.config.VelaLinks.MAXSPEED_MANIFEST to BuildConfig.MAXSPEED_MANIFEST_URL,
            app.vela.core.config.VelaLinks.ADDRESS_MANIFEST to BuildConfig.ADDRESS_MANIFEST_URL,
            app.vela.core.config.VelaLinks.PLACES_MANIFEST to BuildConfig.PLACES_MANIFEST_URL,
            app.vela.core.config.VelaLinks.CELLS_MANIFEST to BuildConfig.CELLS_MANIFEST_URL,
            app.vela.core.config.VelaLinks.BASEMAP_MANIFEST to BuildConfig.BASEMAP_MANIFEST_URL,
            app.vela.core.config.VelaLinks.WORLD_BASEMAP to BuildConfig.WORLD_BASEMAP_URL,
            app.vela.core.config.VelaLinks.POI_PACK_MANIFEST to BuildConfig.POI_PACK_MANIFEST_URL,
            app.vela.core.config.VelaLinks.FLOCK_MANIFEST to BuildConfig.FLOCK_MANIFEST_URL,
            app.vela.core.config.VelaLinks.ROAD_FEATURES_MANIFEST to BuildConfig.ROAD_FEATURES_MANIFEST_URL,
            app.vela.core.config.VelaLinks.MAP_FONTS to BuildConfig.MAP_FONTS_URL,
        ).filterValues { it.isNotBlank() }
        // Device memory class first: the Coil cap and the eager-warm decisions read it.
        app.vela.ui.MemoryPressure.init(this)
        app.vela.ui.SpeechPreload.init(this) // after MemoryPressure: its default reads the RAM tier
        app.vela.ui.FullPlaceLoad.init(this)
        // Google-host requests over Chrome's network stack (Cronet), built lazily on the first one.
        // Calibration `useCronet` 0, or an engine that fails to build, leaves them on OkHttp.
        // Before Cronet opens its cache: a due rotation deletes it (Settings > Privacy).
        app.vela.web.SessionRotation.init(this)
        app.vela.web.GoogleStanding.init(this)
        app.vela.web.GoogleTelemetry.init(this)
        app.vela.diag.GoogleUsageStore.init(this) // Settings > Privacy > Requests to Google
        // adb-only: `setprop debug.vela.tune.googleReqLog 1` logs every counted Google request
        // (`VelaGoogleReq kind | host/path`) so a place open can be broken down request by request.
        // Never the query: it holds what was typed and the place's name.
        if (app.vela.ui.AppTune.localOn("googleReqLog")) app.vela.core.net.GoogleUsage.trace = { kind, url ->
            android.util.Log.i("VelaGoogleReq", "$kind | ${app.vela.core.net.GoogleUsage.bare(url).take(200)}")
        }
        // adb-only: `setprop debug.vela.tune.imageCacheClear 1` empties Coil's disk cache at launch,
        // so a before/after request count opens the same places cold.
        if (app.vela.ui.AppTune.localOn("imageCacheClear")) {
            Thread { runCatching { coil.Coil.imageLoader(this).diskCache?.clear() } }.start()
        }
        // adb-only: `setprop debug.vela.tune.feedDump 1` saves raw review-feed replies to
        // Android/data/app.vela/files/feeddump/ (ReviewFeedDebug). Never on otherwise.
        if (app.vela.ui.AppTune.localOn("feedDump")) {
            val dir = getExternalFilesDir("feeddump")
            app.vela.core.data.google.ReviewFeedDebug.sink = { raw ->
                dir?.let { java.io.File(it, "qv9Egd-${System.currentTimeMillis()}.txt").writeText(raw) }
            }
        }
        // adb-only: `setprop debug.vela.tune.netLog 1` also opens the WebViews to Chrome's remote
        // inspector (adb forward to webview_devtools_remote_<pid>), for reading their real headers.
        if (app.vela.ui.AppTune.localOn("netLog")) android.webkit.WebView.setWebContentsDebuggingEnabled(true)
        // A test switch for the routes' fallbacks (ValhallaRouter.matchOff). adb only.
        app.vela.core.data.ValhallaRouter.matchOff = app.vela.ui.AppTune.localOn("noMatch")
        // Google's turns kept even where both open routers find them banned (TurnBans). adb only.
        app.vela.core.data.naming.TurnBans.off = app.vela.ui.AppTune.localOn("turnBansOff")
        app.vela.ui.AppTune.local("turnBanSpliceMaxM")?.let { app.vela.core.data.naming.TurnBans.spliceMaxM = it }
        // One Google session: the shared jar keeps Google's cookies in the WebView's store on disk, so
        // plain requests, Cronet and the hidden pages use the same ones, across restarts.
        app.vela.web.SessionCookies.install()
        app.vela.web.SessionRotation.appJar = http.cookieJar as? app.vela.core.di.ResettableCookieJar
        // A Google session answered with HTTP 400 is replaced the way the Settings button does it.
        app.vela.core.data.google.SessionHeal.startNew = { app.vela.web.SessionRotation.startNewNow(this, byHand = false) }
        app.vela.net.CronetHolder.init(this)
        app.vela.core.net.GoogleTransport.interceptor = app.vela.net.Session400Sim(
            app.vela.net.SearchRefusalSim(app.vela.net.CronetTransport(http.cookieJar)),
        )
        // One browser: plain Google requests say they are Chrome for Android at this phone's WebView
        // version. Calibration `tuning.mobileIdentity` 0 goes back to the calibrated desktop one.
        if (app.vela.ui.AppTune.on("mobileIdentity", true)) {
            val major = app.vela.web.WebViewIdentity.webViewMajor()
                ?: app.vela.core.data.google.BrowserHeaders.chromeMajor(app.vela.core.config.CalibrationStore.latest.userAgent)?.toIntOrNull()
            major?.let { app.vela.core.data.google.BrowserHeaders.native = app.vela.core.data.google.BrowserHeaders.androidChrome(it) }
        }
        app.vela.core.data.google.GoogleSession.pageBootstrap = { app.vela.web.SessionBootstrap.maybeRun(this) }
        // Push the device class down to :core, which cannot read an :app holder (same seam as
        // CategoryFilter.enabled). Gates the ambient POI fan-out in GoogleMapsDataSource.
        app.vela.core.data.LowRamMode.enabled = app.vela.ui.MemoryPressure.lowRam
        app.vela.core.data.RouterTestHooks.openRouterDown = app.vela.ui.AppTune.localOn("openRouterDown")
        app.vela.offline.StorageLocation.init(this)
        app.vela.offline.RoadNameTileSource.install(this) // street names for LineNamer (issue #478)
        Units.init(this)
        // The desktop window size Google's requests describe: picked once per install, then kept
        // (a size that changed per launch would be its own oddity). See BrowserViewport.
        run {
            val p = getSharedPreferences("vela_settings", MODE_PRIVATE)
            val idx = p.getInt("browser_viewport", -1).takeIf { it >= 0 }
                ?: kotlin.random.Random.nextInt(app.vela.core.data.google.BrowserViewport.CHOICES.size).also { p.edit().putInt("browser_viewport", it).apply() }
            val (w, h) = app.vela.core.data.google.BrowserViewport.choice(idx)
            app.vela.core.data.google.BrowserViewport.set(w, h)
        }
        app.vela.ui.Clock24.refresh(this) // the 12/24-hour clock setting (issue #357); MainActivity refreshes it on resume
        app.vela.core.data.transit.Transitous.durationFormatter = { secs -> app.vela.ui.formatDuration(secs.toDouble()) }
        app.vela.core.i18n.DelayText.formatter = { min ->
            if (min > 0) getString(R.string.transit_min_late, min) else getString(R.string.transit_min_early, -min)
        }
        AppTheme.init(this)
        DynamicColor.init(this)
        AppLocale.init(this) // resolve the app language (system default) → drives the nav-text locale
        Traffic.init(this)
        TransitLayer.init(this)
        app.vela.ui.BikeShareLayer.init(this) // bike-share stations, off by default (SPEC 8)
        app.vela.ui.BikeShareTrips.init(this) // bike-share trips in transit directions, off by default (SPEC 8)
        app.vela.ui.SatelliteLayer.init(this) // persisted satellite-imagery toggle
        app.vela.ui.LayersButton.init(this) // persisted show/hide of the map layers button
        app.vela.ui.MapTilt.init(this) // two-finger tilt on/off (issue #627)
        app.vela.ui.SmoothZoom.init(this) // Settings > Map "Smooth zoom"
        app.vela.ui.NorthLock.init(this) // Settings > Map "Keep north up"
        app.vela.ui.PopularTimesHint.init(this) // the popular-times placeholder (issue #904)
        app.vela.ui.TurnWithTravel.init(this) // Settings > Map "Turn the map as you drive" (issue #905)
        app.vela.ui.ParkingButton.init(this) // parking button shown with no spot saved (issue #626)
        app.vela.ui.CarPhoneMap.init(this) // Settings > Android Auto "Show the map on the phone too"
        app.vela.ui.LinkAction.init(this) // what a location link from another app does (discussion #640)
        app.vela.ui.StartView.init(this) // where the map opens, and the view picked for it
        app.vela.ui.NavEndConfirm.init(this) // ask before ending a drive, off by default (issue #624)
        app.vela.ui.SpeedDisplay.init(this) // speed + limit badge on/off, phone and car (issue #625)
        app.vela.ui.Topography.init(this)
        app.vela.ui.Flock.init(this) // load the persisted surveillance-camera toggle (else it read false every launch)
        app.vela.ui.SpeedCams.init(this) // same init-or-it-reads-false trap as Flock
        app.vela.ui.SpeedCamWarn.init(this) // spoken camera warning (issue #229), off by default
        app.vela.ui.SpeedingAlert.init(this) // spoken over-the-limit alert (issue #404), off by default
        app.vela.ui.LimitDropAlert.init(this) // warning before the limit ahead drops (issue #857), off by default
        app.vela.ui.BridgeAlert.init(this) // bridge openings on the route in the Netherlands, on by default
        app.vela.ui.TollOption.init(this) // a no-toll route beside the others when the fastest may have tolls, on by default
        app.vela.ui.TollTransponder.init(this) // a toll shown on a route leaves out the no-transponder fee, off by default
        app.vela.ui.TollWarning.init(this) // Start asks before a drive with tolls (issue #909), off by default
        app.vela.ui.GooglePinLookup.init(this) // a dropped pin's address from Google, on by default
        app.vela.ui.BikeSafe.init(this) // bike routes prefer lanes and quiet streets (issue #401), on by default
        // The chooser's sticky avoid toggles, for the nav session's own fetches from the first
        // drive on (a resumed drive or an Android Auto start never opens the phone's chooser).
        getSharedPreferences("vela_settings", MODE_PRIVATE).let { p ->
            app.vela.core.data.RoutingPrefs.avoidTolls = p.getBoolean("avoid_tolls", false)
            app.vela.core.data.RoutingPrefs.avoidHighways = p.getBoolean("avoid_highways", false)
            app.vela.core.data.RoutingPrefs.avoidFerries = p.getBoolean("avoid_ferries", false)
        }
        app.vela.ui.nav.DriveRemember.init(this) // the drive options' "Remember for next time", off by default (issue #1121)
        app.vela.ui.FlockRouteAlert.init(this) // load the persisted "warn about cameras on route" toggle
        app.vela.ui.FlockDetour.init(this) // side-street detours around cameras (issue #600), nested under it
        app.vela.ui.FlockNavAlert.init(this) // plate-camera card + spoken alert while navigating, off by default
        // Parse the bundled on-device ALPR/Flock camera dataset off the main thread (map layer draws
        // instantly, route counts are reliable), then refresh from the hosted manifest so the data updates
        // without an app release (weekly CI cron re-hosts a newer version; a bump swaps it in on next launch).
        CoroutineScope(Dispatchers.IO).launch {
            // The "maps app" entry follows the launcher's name (one call, then a no-op).
            runCatching { app.vela.ui.AppNameAlias.syncPanel(this@VelaApp) }
            // The catalog regions' real boundaries (issue #599): until this lands, region picks
            // fall back to their boxes, which is what they always were.
            app.vela.offline.RegionPolys.ensureLoaded(this@VelaApp)
            app.vela.data.FlockCameras.ensureLoaded(this@VelaApp)
            app.vela.data.FlockCameras.refresh(this@VelaApp, app.vela.core.config.VelaLinks.flockManifest())
            // Toll prices (SPEC 7): the bundled file, then a newer one from the tolls release.
            app.vela.data.TollFile.ensureLoaded(this@VelaApp)
            app.vela.data.TollFile.refresh(this@VelaApp, app.vela.core.config.VelaLinks.tollsManifest())
        }
        app.vela.ui.SimLocation.onChange = {
            locationProvider.pinned = it
            android.util.Log.i("VelaSim", "simulated location " + if (it != null) "on" else "off")
        }
        app.vela.ui.SimLocation.init(this)
        app.vela.ui.UiScale.init(this)
        app.vela.ui.PageTransitions.init(this)
        app.vela.ui.AppFont.init(this) // user-supplied UI font (issue #252)
        app.vela.ui.MapColors.init(this)
        app.vela.ui.MapButtonShape.init(this) // round or square map buttons (issue #797)
        app.vela.ui.TurnArrows.init(this) // arrows on the route at the turns ahead (issue #804)
        app.vela.ui.RouteBarPref.init(this) // road-ahead bar on/off, phone and car each
        app.vela.ui.TurnInstructionText.init(this)
        app.vela.ui.CarSpeed.init(this) // the car's speed badge, off by default
        app.vela.ui.CarLanes.init(this) // lane guidance on the car's turn card, on by default (issue #866)
        app.vela.ui.LiveReviews.init(this)
        app.vela.ui.ShowReviews.init(this)
        app.vela.ui.LoadPhotos.init(this)
        app.vela.ui.OfflinePlaces.init(this)
        app.vela.ui.ReviewsOnTap.init(this)
        app.vela.ui.PhotosOnTap.init(this)
        app.vela.ui.DetailsRetry.init(this)
        app.vela.ui.OtherLocationsAuto.init(this)
        app.vela.ui.OpenNowDefault.init(this) // kinds of places start with Open now on, off by default (issue #1027)
        app.vela.ui.ResultTapZoom.init(this) // a tapped result pin zooms in, on by default (issue #1003)
        app.vela.ui.RouteTrafficOnTap.init(this)
        app.vela.core.data.RoutingPrefs.googleTraffic = !app.vela.ui.RouteTrafficOnTap.on.value
        app.vela.ui.HideAdult.init(this)
        app.vela.ui.HideExternalLinks.init(this)
        app.vela.ui.GoogleFree.init(this) // "Use Vela without Google": mirrors into the :core NoGoogle flag
        app.vela.ui.Buildings3d.init(this)
        app.vela.ui.RouteTrail.init(this)
        app.vela.ui.RouteLineWidth.init(this) // route line thickness, Normal by default (issue #1125)
        app.vela.ui.TurnDeclutterPref.init(this)
        app.vela.ui.CategoryChipsPref.init(this)
        app.vela.ui.QuickChipsPref.init(this) // which quick-category chips show, and their order (issue #779)
        app.vela.ui.RoadLabel.init(this)
        app.vela.ui.NavNorthUp.init(this)
        app.vela.ui.ZoomToTurn.init(this) // zoom out to the next turn while driving, off by default (issue #781)
        app.vela.ui.FreeFused.init(this) // guidance by FreeFused, the fused position, on by default
        app.vela.ui.LockScreenNav.init(this) // a drive shows over the lock screen, on by default
        app.vela.ui.PuckStyle.init(this)
        app.vela.ui.HouseNumbers.init(this) // house-number zoom gate (issue #329)
        app.vela.ui.MapNames.init(this) // which name a map label shows (issue #738)
        app.vela.ui.PreferButtons.init(this)
        app.vela.ui.MapKeys.init(this)
        app.vela.ui.PipTurnCard.init(this)
        app.vela.ui.PauseInBar.init(this)
        app.vela.ui.FasterRouteAuto.init(this)
        app.vela.ui.RegionUpdates.init(this)
        app.vela.ui.BuildingOverlay.init(this)
        app.vela.ui.BuildingDebug.init(this)
        app.vela.ui.MapPoiPrefs.init(this)
        app.vela.offline.OfflineMaps.init(this)
        // Mirrors into the :core flag NavEngine reads (issue #596).
        app.vela.ui.SpokenRoadNames.init(this)
        app.vela.ui.VoiceOverBluetooth.init(this) // mirrors into BluetoothVoice (issue #1220)
        app.vela.ui.RoadNumbers.init(this) // numbered roads go by their number (issue #836), off by default
        app.vela.ui.SpokenDetail.init(this)
        app.vela.ui.RoutePicker.init(this)
        app.vela.ui.VoiceSearch.init(this)
        app.vela.ui.ContactsSearch.init(this) // contacts-in-search toggle (issue #243)
        app.vela.diag.NavTrace.init(this) // opt-in nav smoothness trace (issue #251)
        app.vela.ui.GyroTurn.init(this) // the drive arrow turned by the gyroscope (Diagnostics)
        app.vela.ui.AutoParking.init(this) // "Save where I park" (Settings > Map)
        app.vela.ui.MapLook.init(this) // which OpenFreeMap look the basemap loads (issue #750); before MapFonts
        app.vela.ui.map.MapFonts.init(this) // Roboto basemap glyphs (cached patched style + async refresh)
        Onboarding.init(this)
        app.vela.ui.WhatsNew.init(this)
        // Persist any fatal crash (stack trace + breadcrumbs) so it survives the
        // restart and can be exported from Settings → Diagnostics next launch.
        CrashCatcher.install(this) { diag.snapshot() }
    }

    private companion object {
        /** The image loader's deadline for one image (SPEC 3.6). */
        const val IMAGE_CALL_TIMEOUT_S = 45L
    }
}
