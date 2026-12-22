package app.vela.ui.map

import android.content.Intent
import android.content.res.Configuration
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.foundation.layout.offset
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import kotlin.math.roundToInt
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import app.vela.R
import app.vela.core.hazard.Hazard
import app.vela.core.hazard.HazardKind
import app.vela.core.hazard.HazardPolicy
import app.vela.core.hazard.HazardSeverity
import app.vela.core.hazard.HazardSource
import app.vela.core.hazard.HazardText
import app.vela.data.HazardFeed
import app.vela.ui.HideExternalLinks
import app.vela.ui.PipMode
import app.vela.ui.SheetPalette
import app.vela.ui.WeatherHazards
import app.vela.ui.dpadHighlight
import app.vela.ui.icons.Sym
import app.vela.ui.rememberDpadAutoFocus
import app.vela.ui.theme.isAppInDarkTheme

/** How much of the window the page covers in portrait. The camera fit
 *  for a selected alert leaves exactly this much clear at the bottom. */
internal const val HAZARD_SHEET_FRAC = 0.52f

/** The sheet's width in landscape, where it is a left panel; the camera fit clears the same strip. */
internal val HAZARD_SHEET_LANDSCAPE_WIDTH = 400.dp

/** True while an alert sheet is on screen; the same states [WeatherHazardHost] is allowed to draw in. MapScreen
 *  hides the search bar, the chips and the map buttons for it. */
internal fun hazardSheetOpen(state: MapUiState): Boolean =
    WeatherHazards.on.value && HazardFeed.selected.value != null && hazardHostAllowed(state) && !PipMode.active.value

/** Where the alert sheet may stand: the bare map, or over the route preview for the alert opened from its card. */
internal fun hazardHostAllowed(state: MapUiState): Boolean = !state.navigating &&
    if (HazardFeed.selected.value?.fromRoute == true) state.directionsOpen
    else !state.directionsOpen && state.selected == null && state.results.isEmpty() && state.routes.isEmpty()

/** The peek card's bottom margin above the system bar, and the gap the credit keeps above its top edge. */
internal const val PEEK_CARD_BOTTOM_DP = 16f
internal const val PEEK_CARD_GAP_DP = 4f

/** How far the map credit, the scale bar and the satellite credit must rise to clear a peek card [cardHeightDp] tall (0 = no card). */
internal fun peekCardLiftDp(cardHeightDp: Float): Float =
    if (cardHeightDp > 0f) cardHeightDp + PEEK_CARD_BOTTOM_DP + PEEK_CARD_GAP_DP else 0f

/** The peek card reports its height here; the credit reads it in the layout phase. */
internal object HazardPeekInset {
    private val heightDp = androidx.compose.runtime.mutableFloatStateOf(0f)
    fun liftDp(): Float = peekCardLiftDp(heightDp.floatValue)
    fun report(h: Float) { if (h == 0f || Math.abs(heightDp.floatValue - h) >= 0.5f) heightDp.floatValue = h }
}

/** Moves a bottom-corner credit up by the peek card's lift (a layout-phase read: no recomposition when the card comes and goes). */
internal fun Modifier.liftAbovePeekCard(): Modifier =
    this.offset { androidx.compose.ui.unit.IntOffset(0, -(HazardPeekInset.liftDp() * density).roundToInt()) }

/**
 * The warning's page, its card over the browse map and the notice at the start of a drive (SPEC 4.9b). The page: the marker with the
 * warning's name, the area, "Posted N minutes ago", then "Recommended actions" and "Info & updates" in full, each with its
 * source, the safety tips, "Show original" for a translated one and the other warnings over the spot. A part with nothing in it is
 * left out. The search bar, the chips and the map buttons step aside while it is open.
 */
@Composable
internal fun BoxScope.WeatherHazardHost(state: MapUiState, searchOpen: Boolean, onRecenter: () -> Unit) {
    androidx.compose.runtime.LaunchedEffect(state.directionsOpen) { HazardFeed.planning.value = state.directionsOpen }
    NavWeatherNotice(if (state.navigating) state.activeRoute else null)
    val sel = if (WeatherHazards.on.value) HazardFeed.selected.value else null
    val up = !searchOpen && hazardHostAllowed(state) && !PipMode.active.value
    WeatherSheetHost(up && sel == null, onRecenter)
    if (up && sel == null && !app.vela.data.MapWeather.sheetOpen.value) HazardPeekCard()
    if (!up || sel == null) {
        // Its route picker is gone (closed, or the drive started): the page goes with it.
        if (sel?.fromRoute == true) androidx.compose.runtime.LaunchedEffect(Unit) { HazardFeed.dismiss() }
        return
    }
    val hazard = sel.current
    BackHandler(enabled = true) { HazardFeed.dismiss() }

    val cfg = LocalConfiguration.current
    val landscape = cfg.orientation == Configuration.ORIENTATION_LANDSCAPE
    val dark = isAppInDarkTheme()
    val ink = SheetPalette.ink(dark)
    val dim = SheetPalette.dim(dark)
    val closeFocus = rememberDpadAutoFocus(hazard.id)
    val density = LocalDensity.current
    // The scrolling content's bottom inset, read from the root window the way LayersSheet
    // does: navigationBarsPadding reads zero here, so the last lines sat under the system bar.
    val navBottom = with(density) {
        (androidx.core.view.ViewCompat.getRootWindowInsets(LocalView.current)
            ?.getInsets(androidx.core.view.WindowInsetsCompat.Type.navigationBars())?.bottom ?: 0).toDp()
    }
    val windowH = with(density) { LocalView.current.height.toDp() }
    val sheetH = if (landscape) windowH * 0.92f else windowH * HAZARD_SHEET_FRAC
    val nowMs = System.currentTimeMillis()
    // Only the issuer's sent time, and never one in the future (an onset time is not an update).
    val updatedMs = hazard.issuedMs?.takeIf { it <= nowMs }
    val title = HazardText.title(hazard)
    val instruction = HazardText.cleanInstruction(hazard.instruction, hazard.source)
    val product = HazardText.cleanProduct(hazard.description, hazard.source)

    // The locate button rides above the sheet; it never sits on it.
    if (!landscape && !sel.fromRoute) {
        androidx.compose.material3.FloatingActionButton(
            onClick = onRecenter,
            shape = mapButtonShape,
            containerColor = mapButtonColor(dark), contentColor = mapButtonInk(dark),
            modifier = Modifier.dpadHighlight(mapButtonShape).align(Alignment.BottomEnd).padding(end = 16.dp, bottom = sheetH + 16.dp),
        ) { LocateGlyph(dark) }
    }

    Surface(
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
        color = SheetPalette.bg(dark),
        contentColor = ink,
        shadowElevation = 8.dp,
        modifier = Modifier
            .align(if (landscape) Alignment.BottomStart else Alignment.BottomCenter)
            .zIndex(if (sel.fromRoute) 1f else 0f) // over the route preview, which is drawn after this host
            .widthIn(max = if (landscape) HAZARD_SHEET_LANDSCAPE_WIDTH else 600.dp)
            .fillMaxWidth()
            .height(sheetH),
    ) {
        Column(Modifier.fillMaxWidth()) {
            Box(Modifier.fillMaxWidth().padding(top = 8.dp), contentAlignment = Alignment.Center) {
                Box(Modifier.size(width = 32.dp, height = 4.dp).clip(CircleShape).background(dim.copy(alpha = 0.5f)))
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth().padding(start = 20.dp, end = 12.dp, top = 4.dp),
            ) {
                HazardIcon(hazard, 27.dp, dark)
                Spacer(Modifier.width(12.dp))
                Text(
                    title,
                    fontSize = 22.sp,
                    lineHeight = 28.sp,
                    color = ink,
                    modifier = Modifier.weight(1f),
                )
                Box(
                    Modifier
                        .size(32.dp)
                        .clip(CircleShape)
                        .background(SheetPalette.row(dark))
                        .focusRequester(closeFocus)
                        .dpadHighlight(CircleShape)
                        .clickable { HazardFeed.dismiss() },
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(Sym.Close, contentDescription = stringResource(R.string.hazard_close), tint = ink, modifier = Modifier.size(18.dp))
                }
            }
            Column(Modifier.padding(start = 20.dp, end = 20.dp, top = 6.dp, bottom = 16.dp)) {
                // The issuer's area text exactly as issued (trimmed only): a shortened name can
                // name a different place ("Sacramento" is a city, "Sacramento County" is not).
                // A long county list wraps to at most 3 lines.
                hazard.areaDesc?.trim()?.takeIf { it.isNotEmpty() }?.let {
                    Text(it, fontSize = 15.sp, lineHeight = 25.sp, color = ink, maxLines = 3, overflow = TextOverflow.Ellipsis)
                }
                updatedMs?.let { HazardPolicy.staleMinutes(it, nowMs) }?.let { min ->
                    val text = when {
                        min >= 48 * 60 -> pluralStringResource(R.plurals.hazard_posted_days, min / 1440, min / 1440)
                        min >= 60 -> pluralStringResource(R.plurals.hazard_posted_hours, min / 60, min / 60)
                        min >= 1 -> pluralStringResource(R.plurals.hazard_posted_minutes, min, min)
                        else -> stringResource(R.string.hazard_posted_now)
                    }
                    Text(text, fontSize = 15.sp, lineHeight = 25.sp, color = ink)
                }
            }
            HorizontalDivider(color = dim.copy(alpha = 0.28f))
            Column(
                Modifier
                    .weight(1f)
                    .verticalScroll(rememberScrollState())
                    .padding(start = 20.dp, end = 20.dp, top = 18.dp, bottom = 24.dp + navBottom),
            ) {
                if (instruction != null) {
                    Text(stringResource(R.string.hazard_recommended_actions), fontSize = 16.sp, lineHeight = 22.sp, fontWeight = FontWeight.Medium, color = ink)
                    Spacer(Modifier.height(14.dp))
                    Text(instruction, fontSize = 15.sp, lineHeight = 20.sp, color = ink)
                    Spacer(Modifier.height(18.dp))
                }
                if (product != null) {
                    if (instruction != null) {
                        HazardSourceLine(hazard, dark)
                        HorizontalDivider(Modifier.padding(vertical = 18.dp), color = dim.copy(alpha = 0.28f))
                    }
                    Text(stringResource(R.string.hazard_info_updates), fontSize = 16.sp, lineHeight = 22.sp, fontWeight = FontWeight.Medium, color = ink)
                    Spacer(Modifier.height(14.dp))
                    Text(product, fontSize = 15.sp, lineHeight = 20.sp, color = ink)
                    Spacer(Modifier.height(18.dp))
                }
                HazardSourceLine(hazard, dark)
                // A source text that is not English (the sheet itself always is): behind its own row, in the source's language.
                val original = hazard.originalText
                if (original != null) {
                    var originalOpen by remember(hazard.id) { mutableStateOf(false) }
                    val originalLang = hazard.originalLanguage ?: "original language"
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .dpadHighlight(RoundedCornerShape(8.dp))
                            .clickable { originalOpen = !originalOpen }
                            .padding(vertical = 12.dp),
                    ) {
                        Text(
                            stringResource(if (originalOpen) R.string.hazard_hide_original else R.string.hazard_show_original, originalLang),
                            fontSize = 15.sp,
                            lineHeight = 20.sp,
                            color = dim,
                            modifier = Modifier.weight(1f),
                        )
                        Icon(
                            if (originalOpen) Sym.ExpandLess else Sym.ExpandMore,
                            contentDescription = null,
                            tint = dim,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                    if (originalOpen) Text(original, fontSize = 14.sp, lineHeight = 20.sp, color = ink)
                }
                safetyTipsUrl(hazard)?.takeIf { !HideExternalLinks.on.value }?.let { url ->
                    HorizontalDivider(Modifier.padding(vertical = 18.dp), color = dim.copy(alpha = 0.28f))
                    HazardLink(stringResource(R.string.hazard_safety_tips), url, dark)
                }
                // Vela's own: the other alerts over the tapped spot, where the pager used to be.
                if (sel.items.size > 1) {
                    HorizontalDivider(Modifier.padding(vertical = 18.dp), color = dim.copy(alpha = 0.28f))
                    Text(stringResource(R.string.hazard_more_updates), fontSize = 16.sp, lineHeight = 22.sp, fontWeight = FontWeight.Medium, color = ink)
                    sel.items.forEachIndexed { i, other ->
                        if (i != sel.index) Text(
                            HazardText.title(other), fontSize = 15.sp, lineHeight = 20.sp, color = ink,
                            modifier = Modifier.fillMaxWidth().dpadHighlight(RoundedCornerShape(8.dp))
                                .clickable { HazardFeed.stepSelection(i - sel.index) }.padding(vertical = 12.dp),
                        )
                    }
                }
            }
        }
    }
}

/**
 * The browse map's card ("Flood Warning / <area>"). Shown only while an alert covers the place you are at
 * and the map shows its area (HazardFeed.peek), and nothing else is open; a tap selects
 * that alert, the same as tapping its marker. An alert elsewhere never pops up.
 * Bottom-center above the system bar with the locate-button column left clear, so it
 * never covers the locate buttons; the layers button sits top-right and the attribution
 * bottom-left, both clear of it.
 */
@Composable
private fun BoxScope.HazardPeekCard() {
    if (!WeatherHazards.on.value) return
    // The popup rule: only an alert over you, and only while the map shows it; panned away, it goes.
    val simPoint = app.vela.ui.SimLocation.point.value
    androidx.compose.runtime.LaunchedEffect(simPoint) {
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) { HazardFeed.refreshHere() }
    }
    val hazards = HazardFeed.peek.value
    val top = hazards.firstOrNull() ?: return
    // The issuer's area text exactly as issued (trimmed only), one line; see the sheet note.
    val area = top.areaDesc?.trim()?.takeIf { it.isNotEmpty() }
    val dark = isAppInDarkTheme()
    val ink = SheetPalette.ink(dark)
    val dim = SheetPalette.dim(dark)
    val titleColor = when (top.severity) {
        HazardSeverity.MODERATE -> if (dark) Color(0xFFFDD663) else Color(0xFFB06000)
        else -> if (dark) Color(0xFFF28B82) else Color(0xFFC5221F)
    }
    val density = LocalDensity.current.density
    androidx.compose.runtime.DisposableEffect(Unit) { onDispose { HazardPeekInset.report(0f) } }
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = SheetPalette.bg(dark),
        contentColor = ink,
        shadowElevation = 6.dp,
        modifier = Modifier
            .align(Alignment.BottomCenter)
            // Above the scale bar and the attribution (declared later in MapScreen, so they
            // would stack on top of its text).
            .zIndex(1f)
            .navigationBarsPadding()
            .padding(start = 16.dp, end = 88.dp, bottom = 16.dp)
            .dpadHighlight(RoundedCornerShape(16.dp))
            .clickable {
                val p = top.representativePoint() ?: return@clickable
                HazardFeed.select(top.id, p.lat, p.lng)
            }
            .onSizeChanged { HazardPeekInset.report(it.height / density) },
    ) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            HazardIcon(top, 24.dp, dark)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    HazardText.title(top),
                    fontSize = 16.sp,
                    lineHeight = 22.sp,
                    fontWeight = FontWeight.Medium,
                    color = titleColor,
                )
                if (area != null) {
                    Text(area, fontSize = 14.sp, lineHeight = 20.sp, color = dim, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            Icon(
                Sym.ChevronRight,
                contentDescription = stringResource(R.string.hazard_open_alert),
                tint = dim,
                modifier = Modifier.size(20.dp),
            )
        }
    }
}

/** The alert's icon on a sheet: on dark a pale pink disc with a dark glyph, on light the level's color with a white one. */
@Composable
private fun HazardIcon(h: Hazard, size: androidx.compose.ui.unit.Dp, dark: Boolean) =
    if (dark) HazardBadgeIcon(h, size, fill = Color(android.graphics.Color.parseColor(HAZARD_PINK)), ink = Color(0xFF202124)) else HazardBadgeIcon(h, size)

@Composable
private fun sourceLabel(source: HazardSource): String = when (source) {
    HazardSource.NWS -> stringResource(R.string.hazard_source_nws)
    HazardSource.ECCC -> stringResource(R.string.hazard_source_eccc)
    HazardSource.GDACS -> stringResource(R.string.hazard_source_gdacs)
    HazardSource.EONET -> stringResource(R.string.hazard_source_eonet)
    // A national feed always carries its issuer (the card reads it first); this is the unreachable fallback.
    HazardSource.CAP -> stringResource(R.string.hazard_source_cap)
}

/** "Source: National Weather Service": a link when the alert carries a web address and links are shown. */
@Composable
private fun HazardSourceLine(hazard: Hazard, dark: Boolean) {
    val label = hazard.issuer?.trim()?.takeIf { it.isNotEmpty() } ?: sourceLabel(hazard.source)
    HazardLink(stringResource(R.string.hazard_source_line, label), HazardPolicy.safeLinkUrl(hazard.url).takeIf { !HideExternalLinks.on.value }, dark)
}

@Composable
private fun HazardLink(text: String, url: String?, dark: Boolean) {
    val ctx = LocalContext.current
    val shape = RoundedCornerShape(8.dp)
    Text(
        text,
        fontSize = 14.sp,
        lineHeight = 20.sp,
        color = if (url == null) SheetPalette.dim(dark) else if (dark) Color(0xFF58B9CA) else Color(0xFF00796B),
        textDecoration = if (url == null) null else TextDecoration.Underline,
        modifier = if (url == null) Modifier else Modifier.dpadHighlight(shape).clickable {
            runCatching { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
        },
    )
}

/** The weather service's own safety page for the hazard, US warnings only. */
internal fun safetyTipsUrl(h: Hazard): String? {
    if (h.source != HazardSource.NWS) return null
    val page = when (h.kind) {
        HazardKind.WINTER -> "winter"
        HazardKind.WIND -> "wind"
        HazardKind.FLOOD -> "flood"
        HazardKind.TORNADO -> "tornado"
        HazardKind.HEAT -> "heat"
        HazardKind.FIRE -> "wildfire"
        HazardKind.THUNDERSTORM -> "thunderstorm"
        HazardKind.CYCLONE -> "hurricane"
        HazardKind.TSUNAMI -> "tsunami"
        else -> return null
    }
    return "https://www.weather.gov/safety/$page"
}
