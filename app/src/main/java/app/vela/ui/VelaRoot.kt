package app.vela.ui

import kotlinx.coroutines.flow.first
import android.Manifest
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import app.vela.R
import app.vela.ui.place.PlaceOverlays
import androidx.hilt.navigation.compose.hiltViewModel
import app.vela.ui.map.MapScreen
import app.vela.ui.map.MapViewModel
import app.vela.ui.settings.SettingsScreen
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.lifecycle.compose.collectAsStateWithLifecycle

/**
 * Root composable. One [MapViewModel] instance is shared between the map and
 * settings (settings tweaks the same map/voice state), with a single
 * navigation host above the persistent map, passing the shared VM to every page. The first-run
 * [WelcomeScreen] gates everything else; the one-time [DonatePrompt] overlays the
 * map once the app has earned it (see [Onboarding]).
 */
@Composable
fun VelaRoot(vm: MapViewModel = hiltViewModel()) {
    val context = LocalContext.current

    // ボイボナビ opening screen: every cold start, in front of the welcome gate.
    // rememberSaveable so a rotation mid-OP does not replay it; a fresh process
    // (new task) shows it again. Tap skips, otherwise it fades out by itself.
    var openingDone by rememberSaveable { mutableStateOf(false) }
    if (!openingDone) {
        app.vela.ui.boibo.BoiboOpening(onDone = { openingDone = true })
        return
    }

    if (!Onboarding.welcomeDone.value) {
        WelcomeScreen(vm, onGetStarted = { Onboarding.completeWelcome(context) })
        return
    }

    // Day/night theme clock (issue #262). ONE ticker for the whole app: the sun answer lives in
    // AppTheme.night, so every composable that asks "am I dark" reads a plain state instead of
    // running the sun math itself. A minute is far finer than the thing being detected (sunset
    // moves the boundary once a day) and costs a closed-form calculation per tick.
    androidx.compose.runtime.LaunchedEffect(Unit) {
        while (true) {
            // Waits while the app is in the background: the effect outlives onStop, and nothing
            // drawn needs the answer until the app is back.
            app.vela.ui.AppVisibility.foreground.first { it }
            app.vela.ui.theme.AppTheme.refreshNight()
            kotlinx.coroutines.delay(60_000L)
        }
    }

    val navController = androidx.navigation.compose.rememberNavController()
    val page by navController.currentBackStackEntryAsState()
    val showSettings = page?.destination?.route?.let { it != app.vela.ui.settings.MAP_ROUTE } == true
    // While a car screen is up the map leaves composition, so the phone's MapView and its frame
    // loops stop and the car's map has the GPU (CarPhoneMap); a card stands in. The map keys go
    // with it, or a key meant for the card's button would reach a map that is gone.
    val carLive by app.vela.car.CarBridge.liveState.collectAsStateWithLifecycle()
    val mapHeld = CarPhoneMap.held(carLive)
    MapKeys.mapShowing = !showSettings && !mapHeld
    // For a recorded drive's `view:` note (MapViewModel).
    androidx.compose.runtime.SideEffect { app.vela.ui.AppVisibility.settingsOver.value = showSettings }
    // The map stops drawing under Settings (MapHidden) once no page on screen is the map's. While a
    // page slides in or out, or a back gesture shows what is behind it, the map's page is on screen
    // too, so the map moves under the slide.
    LaunchedEffect(navController) {
        navController.visibleEntries.collect { v ->
            app.vela.ui.map.MapHidden.page.value =
                v.isNotEmpty() && v.none { it.destination.route == app.vela.ui.settings.MAP_ROUTE }
        }
    }
    val rootContext = androidx.compose.ui.platform.LocalContext.current
    // Over a locked phone (a drive on the lock screen), Settings waits for the unlock.
    val openSettings: () -> Unit = {
        app.vela.ui.LockScreenNav.unlockThen(rootContext) {
            navController.navigate(app.vela.ui.settings.SettingsSection.HUB.route) { launchSingleTop = true }
        }
    }
    // The drive's step list opens Settings > Navigation with the hub one Back away (issue #1121).
    androidx.compose.runtime.DisposableEffect(navController) {
        app.vela.ui.nav.DriveActions.openNavigationSettings = {
            app.vela.ui.LockScreenNav.unlockThen(rootContext) {
                navController.navigate(app.vela.ui.settings.SettingsSection.HUB.route) { launchSingleTop = true }
                navController.navigate(app.vela.ui.settings.SettingsSection.NAVIGATION.route)
            }
        }
        onDispose { app.vela.ui.nav.DriveActions.openNavigationSettings = null }
    }
    // Location permission launcher for onboarding. The map no longer fires the raw system dialog on
    // its own (see MapScreen); this owns the first ask. A grant starts location immediately (coarse-
    // only works too, via the NETWORK provider); a denial just moves on and leaves search/browse
    // working, with the locate FAB re-asking later.
    // A coarse-only grant is easy to pick without meaning to, and it looks broken later (a wide
    // circle for a dot, navigation that can't start). Say what it means ONCE, right when it happens;
    // "Allow precise" re-runs the request, which Android shows as its approximate-to-precise choice.
    var approxPrompt by rememberSaveable { mutableStateOf(false) }
    var approxAsked by rememberSaveable { mutableStateOf(false) }
    val locationLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) { result ->
        val fine = result[Manifest.permission.ACCESS_FINE_LOCATION] == true
        val coarse = result[Manifest.permission.ACCESS_COARSE_LOCATION] == true
        if (fine || coarse) vm.startLocation()
        if (!fine && coarse && !approxAsked) {
            approxAsked = true
            approxPrompt = true
        } else {
            Onboarding.dismissLocationPrompt(context)
        }
    }
    // Ask for location the moment onboarding reaches this step - no separate rationale screen, since
    // the welcome screen is context enough for a maps app (one less thing to tap through). Fires once
    // as the block enters composition; the result arms the notification step next.
    if (Onboarding.showLocationPrompt.value) {
        LaunchedEffect(Unit) {
            locationLauncher.launch(
                arrayOf(
                    Manifest.permission.ACCESS_FINE_LOCATION,
                    Manifest.permission.ACCESS_COARSE_LOCATION,
                ),
            )
        }
    }
    // Notifications come right after location: turn-by-turn keeps your next move in a notification,
    // so asking during setup means the first navigation just works. Graceful on a no - a denial gets
    // one plain-words are-you-sure, and skipping never blocks anything (the nav start re-asks).
    var notifReasked by rememberSaveable { mutableStateOf(false) }
    var notifSure by rememberSaveable { mutableStateOf(false) }
    val notifLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        if (granted || notifReasked) Onboarding.dismissNotifPrompt(context) else notifSure = true
    }
    var notifRequested by rememberSaveable { mutableStateOf(false) }
    if (Onboarding.showNotifPrompt.value && !notifRequested) {
        LaunchedEffect(Unit) {
            notifRequested = true
            notifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }
    if (approxPrompt) {
        VelaDialog(
            onDismissRequest = { approxPrompt = false; Onboarding.dismissLocationPrompt(context) },
            title = stringResource(R.string.loc_approx_title),
            confirmText = stringResource(R.string.loc_approx_allow),
            onConfirm = {
                approxPrompt = false
                locationLauncher.launch(
                    arrayOf(
                        Manifest.permission.ACCESS_FINE_LOCATION,
                        Manifest.permission.ACCESS_COARSE_LOCATION,
                    ),
                )
            },
            dismissText = stringResource(R.string.loc_approx_keep),
            onDismiss = { approxPrompt = false; Onboarding.dismissLocationPrompt(context) },
            dismissLowEmphasis = true,
            text = { Text(stringResource(R.string.loc_approx_body)) },
        )
    }
    if (notifSure) {
        VelaDialog(
            onDismissRequest = { notifSure = false; Onboarding.dismissNotifPrompt(context) },
            title = stringResource(R.string.notif_ask_title),
            confirmText = stringResource(R.string.notif_ask_allow),
            onConfirm = {
                notifSure = false
                notifReasked = true
                notifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            },
            dismissText = stringResource(R.string.notif_ask_skip),
            onDismiss = { notifSure = false; Onboarding.dismissNotifPrompt(context) },
            dismissLowEmphasis = true,
            text = { Text(stringResource(R.string.notif_ask_body)) },
        )
    }
    // Interface-size override (Settings -> Appearance): scale all Compose UI while the map
    // AndroidView keeps rendering at native size. Density scales dp AND sp together.
    val baseDensity = androidx.compose.ui.platform.LocalDensity.current
    val uiScale = app.vela.ui.UiScale.factor.value
    androidx.compose.runtime.CompositionLocalProvider(
        androidx.compose.ui.platform.LocalDensity provides androidx.compose.ui.unit.Density(
            baseDensity.density * uiScale,
            baseDensity.fontScale,
        ),
    ) {
    Box {
        // MapScreen stays composed even while Settings is open, and Settings draws OVER it as an
        // opaque overlay. Swapping the two out instead disposed the remembered MapLibre MapView, so
        // returning from Settings rebuilt the map from scratch and it snapped back to the stale
        // center at the default zoom, losing the user's pan/zoom (a reported bug).
        // The card while a car screen is up (mapHeld, above); the map's saveable state is kept for
        // its return.
        val mapState = androidx.compose.runtime.saveable.rememberSaveableStateHolder()
        if (mapHeld) CarPhoneCard(vm, backActive = !showSettings) else mapState.SaveableStateProvider("map") {
        MapScreen(
            vm = vm,
            onOpenSettings = openSettings,
            // The no-voice heads-up's pill: straight into the voice library.
            onOpenVoiceSettings = {
                app.vela.ui.LockScreenNav.unlockThen(rootContext) {
                    navController.navigate(app.vela.ui.settings.SettingsSection.HUB.route) { launchSingleTop = true }
                    navController.navigate(app.vela.ui.settings.SettingsSection.VOICE.route)
                    navController.currentBackStackEntry?.savedStateHandle?.set("openLibrary", true)
                }
            },
            // The navigator badge goes straight to the VOICEVOX page.
            onOpenVoicevoxSettings = {
                app.vela.ui.LockScreenNav.unlockThen(rootContext) {
                    navController.navigate(app.vela.ui.settings.SettingsSection.HUB.route) { launchSingleTop = true }
                    navController.navigate(app.vela.ui.settings.SettingsSection.VOICEVOX.route)
                }
            },
        )
        }
        SettingsScreen(vm = vm, navController = navController)
        CarPromptCheck(vm)
        CarAllTimePrompt()
        KeepUpdatingCheck(vm)
        if (!showSettings) {
            // Location is asked via the system dialog fired above (no rationale screen). The voice
            // offer is the next step once that's answered.
            if (Onboarding.showVoicePrompt.value) {
                VoicePrompt(
                    // The Vela voice is recommended for EVERYONE, but the choice is honest: the
                    // prominent button downloads it, the quiet one keeps whatever voice the phone
                    // already has. Same prompt regardless of what's installed.
                    sizeMb = vm.defaultVoiceSizeMb(),
                    onDownload = {
                        vm.downloadPiper()
                        Onboarding.dismissVoicePrompt(context)
                    },
                    onUseExisting = { Onboarding.dismissVoicePrompt(context) },
                )
            } else if (Onboarding.showDonatePrompt.value) {
                DonatePrompt(
                    onDonate = {
                        Onboarding.openDonate(context)
                        Onboarding.dismissDonatePrompt(context)
                    },
                    onDismiss = { Onboarding.dismissDonatePrompt(context) },
                )
            } else if (app.vela.ui.WhatsNew.notes.value != null) {
                // After an update: this build's release notes, once. Last in the chain so it
                // never stacks on a setup prompt.
                WhatsNewPrompt(
                    version = app.vela.ui.WhatsNew.version.value,
                    notes = app.vela.ui.WhatsNew.notes.value.orEmpty(),
                    onOpenRelease = {
                        app.vela.ui.WhatsNew.openRelease(context)
                        app.vela.ui.WhatsNew.dismiss(context)
                    },
                    onDismiss = { app.vela.ui.WhatsNew.dismiss(context) },
                )
            } else if (Onboarding.keepUpdatingPrompt.value != null && !app.vela.ui.theme.AppTheme.navigating.value && !DrivingMode.on.value) {
                // Google's developer verification (SPEC 15, Keep Vela updating): once on a phone
                // with Google's verifier, and after an update that did not install.
                KeepUpdatingPrompt(Onboarding.keepUpdatingPrompt.value ?: app.vela.update.KeepUpdating.Prompt.NOTICE)
            } else if (Onboarding.carPrompt.value != null && !app.vela.ui.theme.AppTheme.navigating.value && !DrivingMode.on.value) {
                // Once, on a launch with no other prompt, never in a drive (CarPromptCheck).
                CarPrompt(
                    kind = Onboarding.carPrompt.value ?: app.vela.car.CarState.NOT_RECORDED,
                    onOpen = {
                        Onboarding.dismissCarPrompt(context)
                        app.vela.ui.LockScreenNav.unlockThen(rootContext) {
                            navController.navigate(app.vela.ui.settings.SettingsSection.HUB.route) { launchSingleTop = true }
                            navController.navigate(app.vela.ui.settings.SettingsSection.ANDROID_AUTO.route)
                        }
                    },
                    onDismiss = { Onboarding.dismissCarPrompt(context) },
                )
            }
        }
        // Full-screen photo viewer + reviews page render HERE, in the activity's own edge-to-edge
        // window (not a child Dialog) — genuinely full-screen and rotation-safe. Last child = top
        // z-order, above the map + sheet + settings.
        PlaceOverlays()
        // The glance screen of a turn wake (Settings > Navigation), over everything.
        app.vela.ui.nav.TurnGlance(vm)
    }
    }
}

/** One-time, first-run offer of Vela's on-device neural voice. RECOMMENDED for everyone, but an
 *  honest two-way choice: the prominent "Download Vela voice" vs a quiet, low-emphasis "Use existing
 *  voice" that keeps whatever TTS the phone already has (nav still works through it). Not a fake or
 *  disabled option, just visibly de-emphasized so the recommendation is clear. Either choice is
 *  one-time; the voice is changeable any time in Settings → Voice. [sizeMb] is the real download
 *  size, so the number never goes stale. */
@Composable
private fun VoicePrompt(sizeMb: Int, onDownload: () -> Unit, onUseExisting: () -> Unit) {
    VelaDialog(
        onDismissRequest = onUseExisting,
        title = stringResource(R.string.root_voice_title),
        confirmText = stringResource(R.string.root_voice_download),
        onConfirm = onDownload,
        dismissText = stringResource(R.string.root_voice_use_system),
        onDismiss = onUseExisting,
        dismissLowEmphasis = true,
        text = {
            // Two short paragraphs: the pitch, then the alternative + where to change it. The blank
            // line keeps the block from reading as one dense wall on a small screen.
            Text(
                stringResource(R.string.root_voice_body_intro, sizeMb) + "\n\n" +
                    stringResource(R.string.root_voice_body_system) + " " +
                    stringResource(R.string.root_voice_body_outro),
            )
        },
    )
}
