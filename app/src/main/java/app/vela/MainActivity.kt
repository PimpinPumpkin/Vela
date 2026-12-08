package app.vela

import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import app.vela.core.data.MapLinkParser
import app.vela.ui.AppLocale
import app.vela.ui.VelaRoot
import app.vela.ui.map.MapViewModel
import app.vela.ui.theme.VelaTheme
import app.vela.ui.theme.isAppInDarkTheme
import dagger.hilt.android.AndroidEntryPoint
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

@AndroidEntryPoint
class MainActivity : ComponentActivity() {
    // Same instance the Compose tree gets (both resolve to this activity's store),
    // so a deep link handled here shows up in the UI.
    private val vm: MapViewModel by viewModels()

    /** Apply the in-app language override to this Activity's resources (no-op when following the
     *  system locale) so `stringResource` resolves in the chosen language. */
    override fun attachBaseContext(newBase: Context) {
        // Adaptive small-screen density (none on normal screens) and the language, as one override.
        super.attachBaseContext(AppLocale.wrap(newBase, app.vela.ui.AdaptiveDensity.override(newBase)))
    }

    /** The LIVE configuration, kept for the Compose tree. The manifest declares `configChanges`
     *  for orientation/screenSize, so Android hands the change to this Activity and never notifies
     *  the application-level callbacks Compose's own `LocalConfiguration` listens to - so rotating
     *  the phone left every `LocalConfiguration.current` read stuck on the PREVIOUS orientation
     *  (the landscape side panels stayed portrait-shaped until the app was restarted, user
     *  2026-09-17). Providing this state below keeps every screen-size read honest. */
    private val liveConfig = androidx.compose.runtime.mutableStateOf<android.content.res.Configuration?>(null)

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        liveConfig.value = android.content.res.Configuration(newConfig)
        // A fold/unfold or a move to another display changes the panel without a pause: the pinned mode id belongs to the old one.
        applyRefreshRate(wantHighRefresh)
    }

    /** Last requested state, so a display change (fold/unfold, external screen) re-picks the mode. */
    private var wantHighRefresh = true

    /** Votes for the current display's highest refresh rate at the current physical resolution
     *  (switching resolution would trigger a mode-set flash), or clears the vote so the system decides. */
    private fun applyRefreshRate(high: Boolean) {
        wantHighRefresh = high
        runCatching {
            @Suppress("DEPRECATION")
            val display = (if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R) this.display
                else windowManager.defaultDisplay) ?: return
            val cur = display.mode.let {
                app.vela.ui.DisplayRefresh.Mode(it.modeId, it.physicalWidth, it.physicalHeight, it.refreshRate)
            }
            val modes = display.supportedModes.map {
                app.vela.ui.DisplayRefresh.Mode(it.modeId, it.physicalWidth, it.physicalHeight, it.refreshRate)
            }
            val vote = app.vela.ui.DisplayRefresh.voteFor(high, cur, modes)
            val lp = window.attributes
            if (lp.preferredDisplayModeId != vote.modeId || lp.preferredRefreshRate != vote.refreshRate) {
                lp.preferredDisplayModeId = vote.modeId
                lp.preferredRefreshRate = vote.refreshRate
                window.attributes = lp
            }
            android.util.Log.i(
                "VelaHz",
                "refresh vote: ${if (high) "${vote.refreshRate} Hz (mode ${vote.modeId})" else "system default"}; " +
                    "panel modes=${modes.joinToString { "%.0f".format(it.refreshRate) }}",
            )
        }.onFailure { android.util.Log.w("VelaHz", "refresh vote failed", it) }
    }

    override fun onResume() {
        super.onResume()
        applyRefreshRate(
            app.vela.ui.DisplayRefresh.wantHigh(
                enabled = app.vela.ui.AppTune.on("highRefreshRate", true),
                driving = vm.state.value.navigating,
                hot = app.vela.ui.map.HeatCap.hot.value,
            ),
        )
        // The 12/24-hour clock setting can change while Vela sits in the background (issue #357).
        app.vela.ui.Clock24.refresh(this)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        installSplashScreen()
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null && handOffToOwnTask()) return
        enableEdgeToEdge()
        // A language change re-creates this Activity so the whole UI re-reads localized resources.
        AppLocale.onLocaleChanged = { recreate() }
        AppLocale.shown.value = resources.configuration.locales.get(0)
        // Picture-in-picture mini map while navigating (user 2026-07-24, the Google Maps
        // behavior): on Android 12+ the system auto-enters PiP on Home/gesture-up whenever the
        // params say so, so keep autoEnter in lockstep with the nav state; pre-12 the
        // onUserLeaveHint below calls enterPictureInPictureMode by hand. Everything is
        // best-effort (runCatching): a launcher or ROM that forbids PiP just falls back to the
        // notification-only background nav that already works.
        // No mini map while a car session is up: the car screen already shows the drive, and the
        // phone's map would render beside the car's.
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S) {
            lifecycleScope.launch {
                kotlinx.coroutines.flow.combine(
                    vm.state.map { it.navigating }.distinctUntilChanged(),
                    app.vela.car.CarBridge.liveState,
                ) { navigating, car -> navigating && !car }.distinctUntilChanged().collect { pip ->
                    runCatching { setPictureInPictureParams(pipParams(pip)) }
                        .onFailure { android.util.Log.w("VelaPip", "setPictureInPictureParams failed", it) }
                }
            }
        }
        // High refresh rate (120 Hz etc). Without a window vote, SurfaceFlinger's heuristics often
        // keep a SurfaceView map at 60 Hz because the 60 Hz vsync it hands the map proves 60 is
        // enough. MapLibre is already uncapped (HeatCap.UNCAPPED); voting for the panel's fastest
        // same-resolution mode unlocks native refresh rates and releases the vote while HeatCap
        // caps a hot drive to 30 fps.
        lifecycleScope.launch {
            kotlinx.coroutines.flow.combine(
                vm.state.map { it.navigating }.distinctUntilChanged(),
                androidx.compose.runtime.snapshotFlow { app.vela.ui.map.HeatCap.hot.value },
            ) { driving, hot ->
                app.vela.ui.DisplayRefresh.wantHigh(
                    enabled = app.vela.ui.AppTune.on("highRefreshRate", true),
                    driving = driving,
                    hot = hot,
                )
            }
                .distinctUntilChanged()
                .collect { high -> applyRefreshRate(high) }
        }
        // Over the lock screen while a drive runs and is not paused (Settings > Navigation, on by
        // default): the power button wakes the phone to the route, not the PIN prompt.
        lifecycleScope.launch {
            kotlinx.coroutines.flow.combine(
                vm.state.map { it.navigating && !it.navPaused }.distinctUntilChanged(),
                androidx.compose.runtime.snapshotFlow { app.vela.ui.LockScreenNav.on.value },
            ) { driving, on -> driving && on }.distinctUntilChanged().collect { show ->
                runCatching { app.vela.ui.LockScreenNav.show(this@MainActivity, show) }
                    .onFailure { android.util.Log.w("VelaLock", "show when locked failed", it) }
                if (!show) app.vela.ui.LockScreenNav.driveStopped()
            }
        }
        // Wake the screen before each turn (Settings > Navigation, on by default): the drive's
        // step whose turn is near, or -1.
        lifecycleScope.launch {
            vm.state.map { s ->
                if (s.navigating && !s.navPaused && s.travelMode == app.vela.core.model.TravelMode.DRIVE &&
                    app.vela.ui.LockScreenNav.turnNear(s.nav.distanceToNextManeuver, s.nav.remainingDistance, s.nav.remainingDuration)
                ) s.nav.stepIndex else -1
            }.distinctUntilChanged().collect { step ->
                runCatching { app.vela.ui.LockScreenNav.turnStep(this@MainActivity, step) }
                    .onFailure { android.util.Log.w("VelaLock", "turn wake failed", it) }
            }
        }
        app.vela.ui.AppVisibility.screenOn.value = getSystemService(android.os.PowerManager::class.java)?.isInteractive != false
        androidx.core.content.ContextCompat.registerReceiver(
            this, screenOn, android.content.IntentFilter(Intent.ACTION_SCREEN_ON).apply { addAction(Intent.ACTION_SCREEN_OFF) },
            androidx.core.content.ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        handleIntent(intent)
        app.vela.diag.DevCommands.attach(this, vm) // the adb developer commands act on this map
        // After the intent, before the map exists: a link keeps the camera, anything else opens
        // on the view chosen in Settings > Map.
        vm.openStartView()
        setContent {
            // Read the theme at the call site (a recomposing scope) and pass it in
            // — reading it inside VelaTheme's default arg didn't reliably invalidate
            // VelaTheme, so MaterialTheme never flipped when the user changed it.
            val dark = isAppInDarkTheme()
            // Keep Compose's layout direction explicit as well as the wrapped Android
            // Configuration. This prevents a pre-existing LTR CompositionLocal from masking
            // an RTL app locale (notably Persian and Hebrew).
            val layoutDirection =
                if (android.text.TextUtils.getLayoutDirectionFromLocale(AppLocale.effective()) ==
                    android.view.View.LAYOUT_DIRECTION_RTL
                ) androidx.compose.ui.unit.LayoutDirection.Rtl
                else androidx.compose.ui.unit.LayoutDirection.Ltr
            // The system status/nav bar ICONS (clock, wifi, battery) must contrast with the
            // MAP under them, which follows Vela's own theme — not the system's. In light mode
            // the map is white, so the icons must go DARK; edge-to-edge alone left them light
            // (white-on-white, unreadable). Flip the appearance whenever the app theme changes.
            androidx.compose.runtime.LaunchedEffect(dark) {
                val controller = androidx.core.view.WindowCompat.getInsetsController(window, window.decorView)
                controller.isAppearanceLightStatusBars = !dark
                controller.isAppearanceLightNavigationBars = !dark
            }
            androidx.compose.runtime.CompositionLocalProvider(
                androidx.compose.ui.platform.LocalConfiguration provides
                    (liveConfig.value ?: androidx.compose.ui.platform.LocalConfiguration.current),
                androidx.compose.ui.platform.LocalLayoutDirection provides layoutDirection,
            ) {
                VelaTheme(darkTheme = dark) {
                    VelaRoot(vm = vm)
                }
            }
        }
    }

    /** A portrait-ish mini map, Google's PiP proportions. */
    private fun pipParams(autoEnter: Boolean): android.app.PictureInPictureParams {
        val b = android.app.PictureInPictureParams.Builder()
            .setAspectRatio(android.util.Rational(3, 4))
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S) {
            b.setAutoEnterEnabled(autoEnter)
            b.setSeamlessResizeEnabled(false) // map surfaces cross-fade better than they stretch
        }
        // Android 13+: the PiP menu's expand toggle (and a double-tap on some launchers) grows
        // the window to a taller shape, which for a map means more road ahead; without it the
        // window has one size and the only other option is the full app (user 2026-09-13).
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU) {
            b.setExpandedAspectRatio(android.util.Rational(9, 16))
        }
        return b.build()
    }

    @Deprecated("Deprecated in Java")
    /** The map keys (Settings > Navigation, issue #694). A key that types is offered only after
     *  nothing else took it, so a digit still types in a text field. */
    override fun dispatchKeyEvent(event: android.view.KeyEvent): Boolean {
        // Any key but volume ends a turn wake's glance screen, as a touch does.
        if (event.action == android.view.KeyEvent.ACTION_DOWN && !event.isVolumeKey()) {
            val s = vm.state.value
            app.vela.ui.LockScreenNav.userActive(this, s.navigating && !s.navPaused)
        }
        val typing = event.isPrintingKey
        if (!typing && app.vela.ui.MapKeys.handle(event)) return true
        if (super.dispatchKeyEvent(event)) return true
        return typing && app.vela.ui.MapKeys.handle(event)
    }

    override fun onUserLeaveHint() {
        @Suppress("DEPRECATION")
        super.onUserLeaveHint()
        // Pre-Android-12 manual PiP entry (12+ auto-enters via the params above).
        if (android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.S &&
            vm.state.value.navigating && !app.vela.car.CarBridge.live
        ) {
            runCatching { enterPictureInPictureMode(pipParams(true)) }
                .onFailure { android.util.Log.w("VelaPip", "enterPictureInPictureMode failed", it) }
        }
    }

    override fun onPictureInPictureModeChanged(
        isInPictureInPictureMode: Boolean,
        newConfig: android.content.res.Configuration,
    ) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        app.vela.ui.PipMode.active.value = isInPictureInPictureMode
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIntent(intent)
    }

    /** The screen came on: the power button gives a drive its keep-awake back after a turn wake.
     *  On and off both go to [app.vela.ui.AppVisibility.screenOn], for a recorded drive's notes. */
    private val screenOn = object : android.content.BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val on = intent.action != Intent.ACTION_SCREEN_OFF
            app.vela.ui.AppVisibility.screenOn.value = on
            if (!on) return
            val s = vm.state.value
            app.vela.ui.LockScreenNav.userActive(this@MainActivity, s.navigating && !s.navPaused, screenOn = true)
        }
    }

    override fun dispatchTouchEvent(ev: android.view.MotionEvent): Boolean {
        if (ev.actionMasked == android.view.MotionEvent.ACTION_DOWN) {
            val s = vm.state.value
            app.vela.ui.LockScreenNav.userActive(this, s.navigating && !s.navPaused)
        }
        return super.dispatchTouchEvent(ev)
    }

    private fun android.view.KeyEvent.isVolumeKey() = keyCode == android.view.KeyEvent.KEYCODE_VOLUME_UP ||
        keyCode == android.view.KeyEvent.KEYCODE_VOLUME_DOWN || keyCode == android.view.KeyEvent.KEYCODE_VOLUME_MUTE

    override fun onDestroy() {
        runCatching { unregisterReceiver(screenOn) }
        if (isFinishing) app.vela.diag.DevCommands.detach(this)
        super.onDestroy()
    }

    override fun onStart() {
        super.onStart()
        app.vela.ui.AppVisibility.foreground.value = true
        // A car connected with the phone locked can leave the car's location service refused or
        // without location; started again from the foreground it gets it, and keeps it once the
        // phone locks again (issue #1099).
        app.vela.service.NavigationService.holdForCar(this)
    }

    override fun onStop() {
        super.onStop()
        app.vela.ui.AppVisibility.foreground.value = false
        app.vela.ui.StartView.saveLast(this) // the view the map was left on, for the next launch
    }

    /** The file of a GPX open or share: a content or file URI typed as GPX or binary (geo: and web
     *  links, and shared text, go on to the link parser). */
    private fun gpxUri(intent: Intent?): android.net.Uri? {
        if (intent == null || intent.resolveType(contentResolver) !in GPX_TYPES) return null
        val u = when (intent.action) {
            Intent.ACTION_VIEW -> intent.data
            Intent.ACTION_SEND -> if (android.os.Build.VERSION.SDK_INT >= 33) intent.getParcelableExtra(Intent.EXTRA_STREAM, android.net.Uri::class.java)
                else @Suppress("DEPRECATION") intent.getParcelableExtra(Intent.EXTRA_STREAM)
            else -> null
        } ?: return null
        return u.takeIf { it.scheme == "content" || it.scheme == "file" }
    }

    private val GPX_TYPES = setOf("application/gpx+xml", "application/gpx", "application/octet-stream")

    /** Vela registers for `geo:` URIs and Google-Maps web links so it can be the
     *  system maps handler; turn whichever we got into a search or a dropped pin. */
    /**
     * A link or share from an app that starts Vela for a result lands in that app's task: Android
     * sets singleTask aside then, and a second map ran inside the other app, behind its own Back
     * stack (issue #1020). It goes to Vela's own task instead, and this copy steps out. A file
     * (a GPX track) stays: its read grant belongs to the activity that was handed it.
     */
    private fun handOffToOwnTask(): Boolean {
        val i = intent ?: return false
        if (isTaskRoot) return false
        val linkOrShare = (i.action == Intent.ACTION_VIEW && i.data?.scheme?.lowercase() in HANDOFF_SCHEMES) ||
            (i.action == Intent.ACTION_SEND && i.type == "text/plain")
        if (!linkOrShare) return false
        return runCatching {
            startActivity(
                Intent(i).setClass(this, MainActivity::class.java)
                    .setFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
            finish()
            true
        }.getOrDefault(false)
    }

    private companion object {
        val HANDOFF_SCHEMES = setOf("http", "https", "geo", "google.navigation")
    }

    private fun handleIntent(intent: Intent?) {
        // A GPX file opened or shared with Vela: ride its track (TrackRide).
        gpxUri(intent)?.let { vm.openGpxFile(it); return }
        when (intent?.action) {
            // The car notification's ask for location all the time.
            app.vela.ui.CarAllTime.ACTION -> app.vela.ui.CarAllTime.asked.value = true
            // A trip pinned to the home screen from the route picker (issue #675).
            app.vela.ui.TripShortcut.ACTION -> app.vela.ui.TripShortcut.read(intent)?.let { (points, mode) -> vm.openTripShortcut(points, mode) }
            Intent.ACTION_VIEW -> {
                val data = intent.data?.toString() ?: return
                // A My Maps custom map link imports like a shared list (issue #669), and a short
                // share link is resolved first (issue #796): parsed as it is, a shortener's URL
                // names nothing.
                if (MapLinkParser.myMapId(data) != null || app.vela.core.data.ShortLinks.isShortener(data)) vm.openSharedText(data)
                else MapLinkParser.parse(data)?.let { vm.openDeepLink(it) }
            }
            // Share TO Vela: a Google Maps share link imports without the copy-paste dance, a
            // geo:/maps URL opens like a deep link, plain text (an address someone texted you)
            // just searches.
            Intent.ACTION_SEND -> {
                val text = intent.getStringExtra(Intent.EXTRA_TEXT) ?: return
                vm.openSharedText(text)
            }
        }
    }
}
