package app.vela.ui.map

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.foundation.layout.RowScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import app.vela.R
import app.vela.core.model.ShortcutKind
import app.vela.core.model.TrafficGrade
import app.vela.core.model.TravelMode
import app.vela.ui.AppVisibility
import app.vela.ui.SheetPalette
import app.vela.ui.formatDuration
import app.vela.ui.icons.Sym
import app.vela.ui.theme.isAppInDarkTheme
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/** The color of a Home or Work time by its traffic, as in the route list; null when it is not known. */
internal fun homeEtaColor(grade: TrafficGrade?, dark: Boolean): Color? = when (grade) {
    TrafficGrade.HEAVY -> SheetPalette.TrafficRed
    TrafficGrade.MODERATE -> SheetPalette.TrafficAmber
    TrafficGrade.LIGHT -> if (dark) Color(0xFF81C995) else SheetPalette.TrafficGreen
    null -> null
}

private fun now() = android.os.SystemClock.elapsedRealtime()

/**
 * Asks for Home's time while the map's home screen is showing ([visible]: the category row is up, nothing covers it, no drive).
 * The first ask comes 2 s after the row appears with a fix, then [homeEtaChipShouldAsk] decides at each 30 s look. It parks
 * while the app is in the background and a new foreground session asks again. Composes nothing.
 */
@Composable
internal fun HomeEtaChipDriver(visible: Boolean) {
    LaunchedEffect(visible) {
        if (!visible) return@LaunchedEffect
        HomeEtaHub.rowShownMs = now()
        // A return to the foreground starts a new session: the first ask goes again (the 5 minute gap still holds).
        launch {
            var prev = true
            AppVisibility.foreground.collect { now -> if (now && !prev) HomeEtaHub.sessionAsked = false; prev = now }
        }
        delay(HomeEtaRules.CHIP_IDLE_MS)
        while (true) {
            AppVisibility.foreground.first { it }
            val home = HomeEtaHub.homeNow?.invoke()
            val here = HomeEtaHub.here()
            val last = HomeEtaHub.results.value[ShortcutKind.HOME]
            if (home != null && homeEtaChipShouldAsk(true, true, here, home, last, HomeEtaHub.sessionAsked, HomeEtaHub.lastAskMs, now())) {
                HomeEtaHub.refreshChip(home) { now() }
            }
            delay(homeEtaChipLookDelayMs(HomeEtaHub.sessionAsked, here))
        }
    }
}

/** The "Home · 39 min" chip at the start of the category row; hidden (no placeholder) unless [homeEtaChipShown]. */
@Composable
internal fun RowScope.HomeEtaChipSlot(chip: @Composable (icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, time: String, timeColor: Color?, onClick: () -> Unit) -> Unit) {
    val results by HomeEtaHub.results.collectAsState()
    var clock by remember { mutableLongStateOf(now()) }
    LaunchedEffect(Unit) {
        while (true) {
            AppVisibility.foreground.first { it }
            delay(30_000)
            clock = now()
        }
    }
    val home = HomeEtaHub.homeNow?.invoke()
    val here = HomeEtaHub.here()
    val shown = if (HomeTimes.on.value && homeEtaChipShown(results[ShortcutKind.HOME], home, here, homeEtaChipClock(clock, results[ShortcutKind.HOME]))) results[ShortcutKind.HOME] else null
    // Keep the last result while the chip glides out, so the text does not blank mid-exit.
    var held by remember { androidx.compose.runtime.mutableStateOf<HomeEtaResult?>(null) }
    if (shown != null) held = shown
    val r = held
    val dark = isAppInDarkTheme()
    AnimatedVisibility(visible = shown != null, enter = expandHorizontally() + fadeIn(), exit = shrinkHorizontally() + fadeOut()) {
        if (r != null) {
            val icon = when (r.mode) {
                TravelMode.WALK -> Sym.DirectionsWalk
                TravelMode.BICYCLE -> Sym.DirectionsBike
                else -> Sym.DirectionsCar
            }
            chip(icon, stringResource(R.string.shortcut_home), formatDuration(r.seconds), homeEtaColor(r.grade, dark)) {
                HomeEtaHub.onHome?.invoke()
            }
        }
    }
}
