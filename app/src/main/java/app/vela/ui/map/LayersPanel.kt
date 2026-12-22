package app.vela.ui.map

import androidx.activity.compose.BackHandler
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AssistChipDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import app.vela.R
import app.vela.core.data.tiles.MapStyle
import app.vela.ui.BikeRoutes
import app.vela.ui.BikeShareLayer
import app.vela.ui.Buildings3d
import app.vela.ui.Flock
import app.vela.ui.GoogleFree
import app.vela.ui.MapLook
import app.vela.ui.MapPoiPrefs
import app.vela.ui.SatelliteLayer
import app.vela.ui.SpeedCams
import app.vela.ui.Topography
import app.vela.ui.Traffic
import app.vela.ui.TransitLayer
import app.vela.ui.dpadClickable
import app.vela.ui.dpadHighlight
import app.vela.ui.icons.Sym
import app.vela.ui.icons.SymOutlined
import app.vela.ui.rememberDpadFirstDevice
import app.vela.ui.search.SEARCH_BAR_HEIGHT
import app.vela.ui.theme.isMapAmoled
import app.vela.ui.theme.isMapDark
import kotlin.math.roundToInt
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine

/**
 * The browse map's top-right layers button and the panel it opens (issue #782, [LayersSheet]). The tiles flip the
 * same holders Settings does, so the two stay in sync. One call from MapScreen, which has no room for more (see the
 * size notes there) and keeps only the gate that decides when the button shows.
 */
@Composable
internal fun BoxScope.LayersCorner(vm: MapViewModel, darkTheme: Boolean) {
    var open by remember { mutableStateOf(false) }
    // The button takes the accent while something beyond the default map is on. 3D buildings are
    // on by default, so they do not count.
    val anyLayerOn = SatelliteLayer.on.value || Traffic.on.value || TransitLayer.on.value || BikeShareLayer.on.value || Topography.on.value
    val statusBars = WindowInsets.statusBars
    Box(
        modifier = Modifier
            .align(Alignment.TopEnd)
            // Beside a navigation bar on the side (landscape on Android 8 head units and older
            // phones), the button sat half under it; the other map buttons already keep clear.
            .navigationBarsPadding()
            // 23 dp from the end puts this 42 dp button's center on the line the other map
            // buttons share (#778).
            .padding(end = 23.dp)
            // Under the chips, or under the bar while they are hidden (TopButtons). Read in
            // layout, so the move costs no recomposition.
            .offset { IntOffset(0, TopButtons.topPx(this, statusBars.getTop(this))) },
    ) {
        Surface(
            color = mapButtonColor(darkTheme),
            shape = CircleShape,
            border = mapButtonRing(darkTheme),
            shadowElevation = 3.dp,
            modifier = Modifier.size(LAYERS_BUTTON_SIZE).dpadHighlight(CircleShape),
        ) {
            IconButton(onClick = { open = true }) {
                Icon(
                    SymOutlined.Layers,
                    contentDescription = stringResource(R.string.map_layers),
                    tint = if (anyLayerOn) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(2.dp),
                )
            }
        }
    }
    LayersSheet(open, vm, onDismiss = { open = false })
}

private val LAYERS_BUTTON_SIZE = 42.dp

/**
 * Where the browse map's right-hand buttons start: the layers button, and the compass under it
 * (VelaMapView). They hang [GAP] under the lowest thing at the top: the category chips while they
 * show, the directions endpoints card while it is up, else the search bar (issue #1141). The
 * bar's slot counts while the bar itself is hidden (a landscape place panel, an expanded sheet),
 * so the buttons stay put rather than jump to the top edge. The move is not animated: nothing
 * else in the corner is.
 *
 * The edges are measured from the top of the chrome column's content, which sits [CHROME_PAD]
 * under the status bar (MapScreen's top column). The column slides in when a drive ends; a
 * measure against the column, not the screen, does not move with it.
 */
internal object TopButtons {
    /** The chips' visible bottom below the column's top, px; 0 while no chip shows. */
    val chipsBottom = mutableIntStateOf(0)
    /** The endpoints card's bottom below the column's top, px; 0 while it is not up, and in
     *  landscape, where it sits in the left column clear of the buttons. */
    val cardBottom = mutableIntStateOf(0)

    /** MapScreen's top column pads its content by this much. */
    private val CHROME_PAD = 12.dp
    private val GAP = 12.dp

    /** The buttons' top edge in window px, the status bar's height being [statusTopPx]. */
    fun topPx(density: Density, statusTopPx: Int): Int = with(density) {
        statusTopPx + (CHROME_PAD + GAP).roundToPx() +
            maxOf(SEARCH_BAR_HEIGHT.roundToPx(), chipsBottom.intValue, cardBottom.intValue)
    }

    /** For the compass: how far below [topPx] it sits. Under the layers button, or in its place
     *  with the button switched off. Landscape is a row shorter, so the step is too. */
    fun compassStepPx(density: Density, landscape: Boolean): Int = with(density) {
        if (!app.vela.ui.LayersButton.on.value) 0 else (if (landscape) 66.dp else 72.dp).roundToPx()
    }
}

/** Reports a bottom edge to [TopButtons] while it is on screen: the category chip row's
 *  ([chips]) or the directions endpoints card's. A chip row is as tall as a chip's 48 dp touch
 *  target, the chip itself [AssistChipDefaults.Height] centered in it, and the gap counts from
 *  the chip. */
@Composable
internal fun rememberTopEdge(chips: Boolean): Modifier {
    val edge = if (chips) TopButtons.chipsBottom else TopButtons.cardBottom
    DisposableEffect(edge) { onDispose { edge.intValue = 0 } }
    val chip = with(LocalDensity.current) { AssistChipDefaults.Height.roundToPx() }
    val counts = chips || LocalConfiguration.current.let { it.screenWidthDp <= it.screenHeightDp }
    return remember(edge, chip, counts) {
        Modifier.onGloballyPositioned { c ->
            val h = c.size.height
            val inset = if (chips) ((h - chip) / 2).coerceAtLeast(0) else 0
            val bottom = if (counts) c.positionInParent().y.roundToInt() + h - inset else 0
            if (edge.intValue != bottom) edge.intValue = bottom
        }
    }
}

/** The layers button's bottom edge plus 8 dp, window px: a place sheet whose top edge is below it
 *  leaves the button standing (`SheetEdge.clearLayers`). The chips are read without observing them:
 *  they never share the screen with a place sheet, and their coming and going must not recompose
 *  MapScreen. */
@Composable
internal fun layersButtonClearPx(): Float {
    val density = LocalDensity.current
    val status = WindowInsets.statusBars.getTop(density)
    val top = Snapshot.withoutReadObservation { TopButtons.topPx(density, status) }
    return top + with(density) { (LAYERS_BUTTON_SIZE + 8.dp).toPx() }
}

/** Tiles per row in the drive's list of steps. */
private const val DRIVE_COLUMNS = 4
/** A grayed tile's opacity, Material's disabled content alpha. */
private const val DISABLED_ALPHA = 0.38f

/** One tile: its label, whether it is the chosen or on one, what a press does, and its picture. */
private class Tile(
    val label: String,
    val on: Boolean,
    val onClick: () -> Unit,
    /** A glyph on a disc in the middle of the picture. */
    val badge: ImageVector? = null,
    val badgeColor: Color = Color.Unspecified,
    /** False: grayed, not a focus stop, and a tap does nothing. */
    val enabled: Boolean = true,
    /** The [LayerState] layer it turns on: a ring turns in its corner while that is being fetched. */
    val layer: String? = null,
    val picture: @Composable () -> Unit = { Drawn { plainMap() } },
)

/** The map type tiles: the five looks and satellite, one chosen. Picking a look while satellite is
 *  on turns satellite off, which is what choosing a map type means; the satellite tile itself
 *  toggles, so a second press returns to the look. [onSatellite] is the view model's
 *  `onSatelliteToggled`. */
@Composable
private fun mapTypeTiles(onSatellite: () -> Unit): List<Tile> {
    val ctx = LocalContext.current
    val satellite = SatelliteLayer.on.value
    val look = MapLook.style.value
    return MapStyle.entries.map { s ->
        Tile(
            label = stringResource(lookLabel(s)),
            on = !satellite && look == s,
            onClick = {
                if (look != s) MapLook.set(ctx, s)
                if (satellite) {
                    SatelliteLayer.set(ctx, false)
                    onSatellite()
                }
            },
        ) { LookSwatch(s) }
    } + Tile(
        label = stringResource(R.string.map_layers_satellite),
        on = satellite,
        onClick = {
            SatelliteLayer.set(ctx, !satellite)
            onSatellite()
        },
    ) { SatelliteSwatch() }
}

@Composable
private fun trafficTile(): Tile {
    val ctx = LocalContext.current
    return Tile(stringResource(R.string.map_layers_traffic), Traffic.on.value, { Traffic.set(ctx, !Traffic.on.value) }) {
        Drawn { plainMap(); trafficLines() }
    }
}

/** The step list's Drive options (issue #1121, `ui/nav/DriveOptions.kt`): the panel's map type and
 *  traffic tiles. Transit, bike share, terrain, 3D buildings, place icons, Driving mode and Measure
 *  mean nothing in a drive and are left out. */
@Composable
internal fun DriveLayerTiles(onSatellite: () -> Unit) {
    TileRows(mapTypeTiles(onSatellite) + trafficTile(), DRIVE_COLUMNS)
}

private const val LAYERS_ENTER_MS = 270
private const val LAYERS_EXIT_MS = 110
private const val LAYERS_SCRIM_MS = 200
internal const val LAYERS_SCRIM_ALPHA = 0.6f
private val LAYERS_ENTER_EASING = CubicBezierEasing(0.05f, 0.7f, 0.1f, 1f)
private val LAYERS_EXIT_EASING = CubicBezierEasing(0.3f, 0f, 0.8f, 0.15f)

/** The panel is built this long after the button appears, once the main thread is idle, so the first press opens it at once. */
private const val LAYERS_WARM_DELAY_MS = 5_000L

/** How much of the screen the panel may take: a tall portrait screen keeps the map in view above it, and one with
 *  less room than two rows of tiles gives it more. The tiles scroll inside. */
internal fun layersSheetMaxFraction(screenHeightDp: Int, landscape: Boolean): Float =
    if (landscape || screenHeightDp < 700) 0.85f else 0.60f

/** The map's dimming at slide-in progress [progress]. */
internal fun layersScrimAlpha(progress: Float): Float = progress.coerceIn(0f, 1f) * LAYERS_SCRIM_ALPHA

/** Whether the panel is drawn and takes touch and focus: open, on its way out, or for the frames that build it ahead of time. */
internal fun layersSheetPlaced(open: Boolean, warm: Boolean, slide: Float, scrim: Float): Boolean = open || warm || slide > 0f || scrim > 0f

private suspend fun awaitMainIdle() = suspendCancellableCoroutine<Unit> { cont ->
    val queue = android.os.Looper.getMainLooper().queue
    val handler = android.os.MessageQueue.IdleHandler {
        if (cont.isActive) cont.resumeWith(Result.success(Unit))
        false
    }
    queue.addIdleHandler(handler)
    cont.invokeOnCancellation { queue.removeIdleHandler(handler) }
}

/**
 * The layers panel: it slides up from the bottom edge over a dimmed map. Map type has the five looks and satellite, one
 * chosen; Map details is on or off for each; Place icons says where the map's places come from; then the Google-free
 * switch, Driving mode and Measure. It lives in the map's own composition, not in a dialog window, and stays composed
 * while closed (measured, not placed), so it opens without building anything. Back, the X and a tap on the map close it.
 */
@OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
@Composable
private fun LayersSheet(open: Boolean, vm: MapViewModel, onDismiss: () -> Unit) {
    val density = LocalDensity.current
    val navBottom = with(density) { WindowInsets.navigationBars.getBottom(density).toDp() }
    val cfg = LocalConfiguration.current
    val maxH = (cfg.screenHeightDp * layersSheetMaxFraction(cfg.screenHeightDp, cfg.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE)).dp
    val slide = remember { Animatable(0f) } // 0 = below the bottom edge, 1 = in place
    val scrim = remember { Animatable(0f) }
    val closing = remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val dismiss by rememberUpdatedState(onDismiss)
    val openNow = rememberUpdatedState(open)
    var warmed by remember { mutableStateOf(false) }
    var warm by remember { mutableStateOf(false) }
    val scroll = rememberScrollState()
    val placed by remember { derivedStateOf { layersSheetPlaced(openNow.value, warm, slide.value, scrim.value) } }
    LaunchedEffect(Unit) {
        delay(LAYERS_WARM_DELAY_MS)
        awaitMainIdle()
        warmed = true
        repeat(3) { withFrameNanos { } }
        warm = true
        repeat(2) { withFrameNanos { } }
        warm = false
    }
    LaunchedEffect(open) {
        if (open) {
            closing.value = false
            launch { scrim.animateTo(1f, tween(LAYERS_SCRIM_MS, easing = FastOutSlowInEasing)) }
            slide.animateTo(1f, tween(LAYERS_ENTER_MS, easing = LAYERS_ENTER_EASING))
        } else {
            scrim.snapTo(0f)
            slide.snapTo(0f)
            closing.value = false
            scroll.scrollTo(0)
        }
    }
    // On a phone driven by keys the X takes the focus, asked for again until it lands: the panel is placed only on the frame it opens.
    val focus = remember { FocusRequester() }
    var focused by remember { mutableStateOf(false) }
    val dpadFirst = rememberDpadFirstDevice()
    LaunchedEffect(open, dpadFirst) {
        if (open && dpadFirst) {
            withFrameNanos { }
            repeat(20) {
                if (focused) return@LaunchedEffect
                runCatching { focus.requestFocus() }
                delay(50)
            }
        }
    }
    if (!open && !warmed) return
    fun close() {
        if (closing.value || !openNow.value) return
        closing.value = true
        scope.launch {
            launch { scrim.animateTo(0f, tween(LAYERS_EXIT_MS, easing = LAYERS_EXIT_EASING)) }
            slide.animateTo(0f, tween(LAYERS_EXIT_MS, easing = LAYERS_EXIT_EASING))
            dismiss()
        }
    }
    if (open) BackHandler { close() }
    val scheme = MaterialTheme.colorScheme
    Layout(
        modifier = Modifier.zIndex(5f),
        content = {
            if (open) {
                Box(
                    Modifier.fillMaxSize()
                        .drawBehind { drawRect(Color.Black, alpha = layersScrimAlpha(scrim.value)) }
                        .pointerInput(Unit) { detectTapGestures(onTap = { close() }) },
                )
            }
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.BottomCenter) {
                Surface(
                    color = scheme.surface,
                    contentColor = scheme.onSurface,
                    modifier = Modifier.graphicsLayer { translationY = (1f - slide.value) * size.height }
                        .fillMaxWidth().widthIn(max = 600.dp).heightIn(max = maxH)
                        // No arrow key leaves the open panel.
                        .focusProperties { exit = { FocusRequester.Cancel } }
                        .focusGroup(),
                ) {
                    Column {
                        // Above the scrolling tiles, so the X never covers one.
                        Row(Modifier.fillMaxWidth().padding(start = 24.dp, end = 4.dp, top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text(stringResource(R.string.map_layers_type), style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                            IconButton(
                                onClick = { close() },
                                modifier = Modifier.focusRequester(focus).onFocusChanged { focused = it.isFocused }.dpadHighlight(CircleShape),
                            ) { Icon(Sym.Close, contentDescription = stringResource(R.string.place_close)) }
                        }
                        Column(Modifier.weight(1f, fill = false).verticalScroll(scroll).padding(bottom = navBottom + 16.dp)) {
                            LayersPanel(vm, onClose = { close() })
                        }
                    }
                }
            }
        },
    ) { measurables, c ->
        val ps = measurables.map { it.measure(c) }
        if (!placed) layout(0, 0) { } else layout(c.maxWidth, c.maxHeight) { ps.forEach { it.place(0, 0) } }
    }
}

@Composable
private fun LayersPanel(vm: MapViewModel, onClose: () -> Unit) {
    val ctx = LocalContext.current
    val googleFree = GoogleFree.on.value
    val placesSource = MapPoiPrefs.effectiveSource
    Spacer(Modifier.height(8.dp))
    TileRows(mapTypeTiles(vm::onSatelliteToggled), 3)
    PanelRule()
    GroupTitle(stringResource(R.string.map_layers_details))
    TileRows(
        listOf(
            Tile(
                stringResource(R.string.map_layers_transit), TransitLayer.on.value, { TransitLayer.set(ctx, !TransitLayer.on.value) },
                badge = Sym.Train, badgeColor = Color(0xFF1A73E8),
            ) { Drawn { plainMap(); transitLines() } },
            trafficTile(),
            Tile(
                stringResource(R.string.map_layers_bicycling), BikeRoutes.on.value, { BikeRoutes.set(ctx, !BikeRoutes.on.value) },
                badge = Sym.DirectionsBike, badgeColor = Color(0xFF0F9D58),
            ) { Drawn { plainMap(); bikePath() } },
            Tile(stringResource(R.string.settings_buildings_3d), Buildings3d.on.value, { Buildings3d.set(ctx, !Buildings3d.on.value) }) {
                Drawn { plainMap(); blocks() }
            },
            Tile(
                stringResource(R.string.map_layers_bike_share), BikeShareLayer.on.value, { BikeShareLayer.set(ctx, !BikeShareLayer.on.value) },
                badge = Sym.DirectionsBike, badgeColor = Color(0xFF007B8B),
            ),
            Tile(stringResource(R.string.map_layers_terrain), Topography.on.value, { Topography.set(ctx, !Topography.on.value) }) {
                Drawn { terrain() }
            },
            Tile(
                stringResource(R.string.settings_flock), Flock.on.value,
                { LayerState.tap(LayerState.PLATE_CAMERAS, Flock.on.value) { Flock.set(ctx, it) } },
                badge = Sym.Videocam, badgeColor = Color(0xFF7B3FB5), layer = LayerState.PLATE_CAMERAS,
            ),
            Tile(
                stringResource(R.string.settings_speed_cams), SpeedCams.on.value,
                { LayerState.tap(LayerState.SPEED_CAMERAS, SpeedCams.on.value) { SpeedCams.set(ctx, it) } },
                badge = Sym.Speed, badgeColor = Color(0xFF3C4043), layer = LayerState.SPEED_CAMERAS,
            ),
        ),
        4,
    )
    // Where the map's places come from, and the Google-free switch, one tap from the map (issue #626): the same
    // holders Settings > Places and Privacy flip. The places choice only changes the map's pins; search still asks
    // Google unless Google-free is on, which is why that switch sits here too. Google-free shows Vela data chosen and
    // grays the other two, and the stored pick stays for when Google is back (issue #1108).
    PanelRule()
    GroupTitle(stringResource(R.string.map_layers_places_title))
    TileRows(
        listOf(
            Triple(MapPoiPrefs.SOURCE_OPEN, R.string.settings_places_source_open, Sym.Storefront to Color(0xFF149387)),
            Triple(MapPoiPrefs.SOURCE_GOOGLE, R.string.settings_places_source_google, Sym.Language to Color(0xFFD93025)),
            Triple(MapPoiPrefs.SOURCE_BOTH, R.string.settings_places_source_both, Sym.Merge to Color(0xFF5F6368)),
        ).map { (id, label, badge) ->
            Tile(
                stringResource(label),
                placesSource == id,
                { if (!googleFree) MapPoiPrefs.setPlacesSource(ctx, id) },
                badge = badge.first, badgeColor = badge.second,
                enabled = !googleFree || id == MapPoiPrefs.SOURCE_OPEN,
            )
        },
        3,
    )
    if (googleFree) {
        Text(
            stringResource(R.string.settings_places_source_no_google),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(start = 24.dp, end = 24.dp, top = 8.dp),
        )
    }
    Column(Modifier.padding(start = 20.dp, end = 20.dp, top = 12.dp)) {
        SwitchRow(stringResource(R.string.settings_google_free), GoogleFree.on.value) { GoogleFree.set(ctx, it) }
        // Driving mode (issue #727): the map alone in the drive's layout, from the map's own
        // panel. Its bar's X comes back to this button.
        ActionRow(stringResource(R.string.driving_mode), Sym.DirectionsCar) { onClose(); vm.enterDrivingMode() }
        // The ruler (issue #910): tap points, read the distance, nothing kept.
        ActionRow(stringResource(R.string.measure_distance), Sym.Straighten) { onClose(); vm.startMeasure() }
    }
}

/** A row that does one thing and closes the panel: the glyph, the label, nothing else. */
@Composable
private fun ActionRow(text: String, icon: ImageVector, onClick: () -> Unit) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .dpadHighlight(RoundedCornerShape(8.dp))
            .clip(RoundedCornerShape(8.dp))
            .dpadClickable(onClick = onClick)
            .padding(horizontal = 4.dp, vertical = 8.dp),
    ) {
        Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(22.dp))
        Spacer(Modifier.width(12.dp))
        Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurface)
    }
}

internal fun lookLabel(look: MapStyle): Int = when (look) {
    MapStyle.LIBERTY -> R.string.settings_map_look_liberty
    MapStyle.BRIGHT -> R.string.settings_map_look_bright
    MapStyle.POSITRON -> R.string.settings_map_look_positron
    MapStyle.FIORD -> R.string.settings_map_look_fiord
    MapStyle.DARK -> R.string.settings_map_look_dark
}

@Composable
private fun GroupTitle(text: String) {
    Text(text, style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(start = 24.dp, end = 24.dp, top = 16.dp, bottom = 12.dp))
}

@Composable
private fun PanelRule() {
    HorizontalDivider(Modifier.padding(start = 4.dp, end = 4.dp, top = 16.dp), color = MaterialTheme.colorScheme.outlineVariant)
}

/** The tiles in rows of [columns] as wide as the panel, left to right then down, which is also the arrow-key order. */
@Composable
private fun TileRows(tiles: List<Tile>, columns: Int) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 4.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        tiles.chunked(columns).forEach { row ->
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top) {
                row.forEach { LayerTile(it, Modifier.weight(1f)) }
                if (row.size < columns) Spacer(Modifier.weight((columns - row.size).toFloat()))
            }
        }
    }
}

/** A picture with its label under it. The chosen or on tile has a primary-color ring around the picture and a primary
 *  label; the focus ring (orange, `dpadHighlight`) goes around the whole tile, so the two never read as one. OK on a
 *  focused tile is the tap. There is no press ripple: the ring is the answer to the tap. */
@Composable
private fun LayerTile(tile: Tile, modifier: Modifier) {
    val scheme = MaterialTheme.colorScheme
    // Read through derivedStateOf: the panel stays composed while closed, and another layer's change must not redraw this tile.
    val statuses = LayerState.holder.statuses.collectAsState()
    val loading by remember(tile.layer) { derivedStateOf { tile.layer != null && statuses.value[tile.layer] == LayerStatus.Loading } }
    var ring by remember { mutableStateOf(false) }
    LaunchedEffect(loading && tile.on) {
        ring = false
        if (loading && tile.on) { delay(600); ring = true }
    }
    val border by animateColorAsState(if (tile.on) scheme.primary else Color.Transparent, label = "layerTileRing")
    val ink by animateColorAsState(if (tile.on) scheme.primary else scheme.onSurface, label = "layerTileLabel")
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = modifier
            .dpadHighlight(RoundedCornerShape(12.dp))
            .semantics { selected = tile.on }
            .clickable(
                interactionSource = remember { MutableInteractionSource() }, indication = null,
                enabled = tile.enabled, onClick = tile.onClick,
            )
            .graphicsLayer { alpha = if (tile.enabled) 1f else DISABLED_ALPHA; compositingStrategy = CompositingStrategy.ModulateAlpha },
    ) {
        Box(Modifier.size(66.dp).border(2.5.dp, border, RoundedCornerShape(13.dp)), contentAlignment = Alignment.Center) {
            Box(Modifier.size(56.dp).clip(RoundedCornerShape(8.dp)), contentAlignment = Alignment.Center) {
                tile.picture()
                if (tile.badge != null) {
                    Box(Modifier.size(28.dp).background(tile.badgeColor, CircleShape), contentAlignment = Alignment.Center) {
                        Icon(tile.badge, contentDescription = null, tint = Color.White, modifier = Modifier.size(18.dp))
                    }
                }
            }
            if (ring) {
                CircularProgressIndicator(Modifier.align(Alignment.TopEnd).padding(2.dp).size(18.dp), color = scheme.primary, strokeWidth = 2.dp)
            }
        }
        Spacer(Modifier.height(3.dp))
        // A label wraps between words; where one word is wider than the tile, the text shrinks a step at a time instead of splitting it.
        var labelSp by remember(tile.label) { mutableFloatStateOf(14f) }
        Text(
            tile.label,
            fontSize = labelSp.sp,
            lineHeight = 20.sp,
            fontWeight = if (tile.on) FontWeight.Medium else FontWeight.Normal,
            color = ink,
            textAlign = TextAlign.Center,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            onTextLayout = { if (labelSp > 9f && splitsWord(it, tile.label)) labelSp -= 0.5f },
            modifier = Modifier.padding(horizontal = 2.dp),
        )
    }
}

/** True when a line of [r] ends inside a word of [label] (a break with no space on either side). */
private fun splitsWord(r: TextLayoutResult, label: String): Boolean {
    for (i in 0 until r.lineCount - 1) {
        val e = r.getLineEnd(i)
        if (e in 1 until label.length && !label[e - 1].isWhitespace() && !label[e].isWhitespace()) return true
    }
    return false
}

/** The one row that stays a switch: a privacy mode, not a thing drawn on the map. The row is the
 *  single focus stop and tap target; the switch only shows the state. The step list's Drive
 *  options use it for "Remember for next time". */
@Composable
internal fun SwitchRow(text: String, checked: Boolean, onToggle: (Boolean) -> Unit) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .dpadHighlight(RoundedCornerShape(8.dp))
            .clip(RoundedCornerShape(8.dp))
            .dpadClickable { onToggle(!checked) }
            .padding(horizontal = 4.dp, vertical = 4.dp),
    ) {
        Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurface, modifier = Modifier.weight(1f))
        Spacer(Modifier.width(12.dp))
        Switch(checked = checked, onCheckedChange = null)
    }
}

/** The colors a look's swatch is drawn from: its land, water, park, buildings, and a minor and a
 *  major road, each with the casing the look draws under it (none where the look has none). */
private class LookPalette(
    val land: Color,
    val water: Color,
    val park: Color,
    val building: Color,
    val minor: Color,
    val minorCasing: Color? = null,
    val major: Color,
    val majorCasing: Color? = null,
)

// The Vela look is the palette `applyLight`, `applyDark` and `applyAmoled` paint over Liberty
// (VelaMapView); the other four are the colors in OpenFreeMap's style files as served.
private val VELA_LIGHT = LookPalette(
    land = Color(0xFFF8F7F7), water = Color(0xFF90DAEE), park = Color(0xFFD3F8E1), building = Color(0xFFE8E9ED),
    minor = Color(0xFFAAB9C9), major = Color(0xFF8AA4C0),
)
private val VELA_DARK = LookPalette(
    land = Color(0xFF162640), water = Color(0xFF000D2A), park = Color(0xFF0D3847), building = Color(0xFF1C3B69),
    minor = Color(0xFF3D5A77), major = Color(0xFF476789),
)
private val VELA_AMOLED = LookPalette(
    land = Color(0xFF000000), water = Color(0xFF04080C), park = Color(0xFF050E0A), building = Color(0xFF111418),
    minor = Color(0xFF1A1D22), major = Color(0xFF22262C),
)
private val BRIGHT = LookPalette(
    land = Color(0xFFF8F4F0), water = Color(0xFFAECFE2), park = Color(0xFFD8E8C8), building = Color(0xFFF2EAE2),
    minor = Color(0xFFFFFFFF), minorCasing = Color(0xFFCFCDCA), major = Color(0xFFFFEEAA), majorCasing = Color(0xFFE9AC77),
)
private val POSITRON = LookPalette(
    land = Color(0xFFF2F3F0), water = Color(0xFFC2C8CA), park = Color(0xFFE6E9E5), building = Color(0xFFEAEAE5),
    minor = Color(0xFFE0E0E0), major = Color(0xFFFFFFFF), majorCasing = Color(0xFFD5D5D5),
)
private val FIORD = LookPalette(
    land = Color(0xFF45516E), water = Color(0xFF38435C), park = Color(0xFF4A5C68), building = Color(0xFF2A3450),
    minor = Color(0xFF5A678C), major = Color(0xFF3C4357), majorCasing = Color(0xFF5A678C),
)
private val DARK = LookPalette(
    land = Color(0xFF0C0C0C), water = Color(0xFF1B1B1D), park = Color(0xFF202020), building = Color(0xFF0A0A0A),
    minor = Color(0xFF2A2A2A), major = Color(0xFF121212), majorCasing = Color(0xFF3C3C3C),
)

/** A look's swatch: its land with a water patch, a park patch, two buildings and three roads in
 *  that look's own colors, drawn here rather than loaded. The Vela look follows the map's theme. */
@Composable
private fun LookSwatch(look: MapStyle) {
    val palette = when (look) {
        MapStyle.LIBERTY -> if (isMapAmoled()) VELA_AMOLED else if (isMapDark()) VELA_DARK else VELA_LIGHT
        MapStyle.BRIGHT -> BRIGHT
        MapStyle.POSITRON -> POSITRON
        MapStyle.FIORD -> FIORD
        MapStyle.DARK -> DARK
    }
    Canvas(Modifier.fillMaxSize()) {
        val w = size.width
        val h = size.height
        drawRect(palette.land)
        drawOval(palette.water, topLeft = Offset(0.62f * w, -0.38f * h), size = Size(0.7f * w, 0.84f * h))
        drawRoundRect(palette.park, topLeft = Offset(0.07f * w, 0.56f * h), size = Size(0.36f * w, 0.36f * h), cornerRadius = CornerRadius(3.dp.toPx()))
        drawRect(palette.building, topLeft = Offset(0.1f * w, 0.12f * h), size = Size(0.13f * w, 0.17f * h))
        drawRect(palette.building, topLeft = Offset(0.28f * w, 0.1f * h), size = Size(0.1f * w, 0.2f * h))
        road(Offset(0f, 0.44f * h), Offset(w, 0.44f * h), 3.dp.toPx(), palette.major, palette.majorCasing)
        road(Offset(0.52f * w, 0f), Offset(0.52f * w, h), 2.dp.toPx(), palette.minor, palette.minorCasing)
        road(Offset(0.52f * w, 0.78f * h), Offset(w, 0.78f * h), 2.dp.toPx(), palette.minor, palette.minorCasing)
    }
}

/** A road line as the looks draw one: its casing first, a little wider, then the fill. */
private fun DrawScope.road(from: Offset, to: Offset, width: Float, fill: Color, casing: Color?) {
    if (casing != null) drawLine(casing, from, to, strokeWidth = width + 2.dp.toPx(), cap = StrokeCap.Butt)
    drawLine(fill, from, to, strokeWidth = width, cap = StrokeCap.Butt)
}

/** Imagery from above: dark green ground, a darker wood, a gray built-up block and pale roads. */
@Composable
private fun SatelliteSwatch() {
    Canvas(Modifier.fillMaxSize()) {
        val w = size.width
        val h = size.height
        drawRect(Color(0xFF3B5230))
        drawOval(Color(0xFF2B3F23), topLeft = Offset(-0.2f * w, -0.3f * h), size = Size(0.75f * w, 0.8f * h))
        drawRoundRect(Color(0xFF7D8078), topLeft = Offset(0.5f * w, 0.5f * h), size = Size(0.6f * w, 0.6f * h), cornerRadius = CornerRadius(2.dp.toPx()))
        drawRect(Color(0xFF5E6159), topLeft = Offset(0.56f * w, 0.58f * h), size = Size(0.14f * w, 0.14f * h))
        drawRect(Color(0xFF5E6159), topLeft = Offset(0.76f * w, 0.6f * h), size = Size(0.16f * w, 0.12f * h))
        drawRect(Color(0xFF5E6159), topLeft = Offset(0.6f * w, 0.8f * h), size = Size(0.2f * w, 0.12f * h))
        drawLine(Color(0xFFB5B3A8), Offset(0f, 0.42f * h), Offset(w, 0.42f * h), strokeWidth = 2.dp.toPx())
        drawLine(Color(0xFFB5B3A8), Offset(0.45f * w, 0f), Offset(0.45f * w, h), strokeWidth = 1.5f.dp.toPx())
    }
}

// The pictures of the detail tiles: a few streets, and over them what the tile turns on.

@Composable
private fun Drawn(draw: DrawScope.() -> Unit) = Canvas(Modifier.fillMaxSize()) { draw() }

private fun DrawScope.street(a: Offset, b: Offset, w: Float, fill: Color = Color.White, edge: Color = Color(0xFFC5CED6)) {
    drawLine(edge, a, b, strokeWidth = w + size.width * 0.04f, cap = StrokeCap.Butt)
    drawLine(fill, a, b, strokeWidth = w, cap = StrokeCap.Butt)
}

private fun DrawScope.plainMap() {
    val w = size.width; val h = size.height
    drawRect(Color(0xFFEEF1F3))
    street(Offset(w * 0.25f, -2f), Offset(w * 0.25f, h + 2f), w * 0.07f)
    street(Offset(-2f, h * 0.72f), Offset(w + 2f, h * 0.72f), w * 0.07f)
    street(Offset(w * 0.7f, -2f), Offset(w * 0.82f, h + 2f), w * 0.05f)
}

private fun DrawScope.transitLines() {
    val w = size.width; val h = size.height
    drawLine(Color(0xFF7C4DFF), Offset(-2f, h * 0.2f), Offset(w + 2f, h * 0.35f), strokeWidth = w * 0.07f)
    drawLine(Color(0xFF0F9D58), Offset(-2f, h * 0.88f), Offset(w + 2f, h * 0.62f), strokeWidth = w * 0.07f)
}

private fun DrawScope.trafficLines() {
    val w = size.width; val h = size.height
    drawLine(Color(0xFF1E8E3E), Offset(w * 0.25f, -2f), Offset(w * 0.25f, h * 0.72f), strokeWidth = w * 0.08f)
    drawLine(Color(0xFFD93025), Offset(w * 0.25f, h * 0.72f), Offset(w + 2f, h * 0.72f), strokeWidth = w * 0.08f)
    drawLine(Color(0xFFF29900), Offset(-2f, h * 0.72f), Offset(w * 0.25f, h * 0.72f), strokeWidth = w * 0.08f)
    drawLine(Color(0xFF1E8E3E), Offset(w * 0.7f, -2f), Offset(w * 0.82f, h + 2f), strokeWidth = w * 0.06f)
}

private fun DrawScope.bikePath() {
    val w = size.width; val h = size.height
    drawLine(Color(0xFF0F9D58), Offset(w * 0.1f, h * 0.85f), Offset(w * 0.9f, h * 0.15f), strokeWidth = w * 0.09f)
    drawLine(Color.White, Offset(w * 0.1f, h * 0.85f), Offset(w * 0.9f, h * 0.15f), strokeWidth = w * 0.03f, cap = StrokeCap.Butt)
}

private fun DrawScope.blocks() {
    val w = size.width; val h = size.height
    fun block(x: Float, y: Float, bw: Float, bh: Float) {
        val d = bw * 0.35f
        drawPath(Path().apply { moveTo(x, y); lineTo(x + bw, y); lineTo(x + bw + d, y - d); lineTo(x + d, y - d); close() }, Color(0xFFE3E7EC))
        drawPath(Path().apply { moveTo(x + bw, y); lineTo(x + bw + d, y - d); lineTo(x + bw + d, y - d + bh); lineTo(x + bw, y + bh); close() }, Color(0xFFADB5C0))
        drawRect(Color(0xFFC9CFD7), Offset(x, y), Size(bw, bh))
    }
    block(w * 0.12f, h * 0.4f, w * 0.3f, h * 0.42f)
    block(w * 0.5f, h * 0.28f, w * 0.26f, h * 0.55f)
}

private fun DrawScope.terrain() {
    val w = size.width; val h = size.height
    drawRect(Color(0xFFE7EDDA))
    drawOval(Color(0xFFD5DFC3), Offset(w * 0.08f, h * 0.1f), Size(w * 0.84f, h * 0.7f))
    for (k in 0..2) {
        val i = k * 0.1f
        drawOval(Color(0xFFB7C59F), Offset(w * (0.12f + i), h * (0.15f + i)), Size(w * (0.76f - 2 * i), h * (0.6f - 2 * i)), style = Stroke(w * 0.025f))
    }
    val p = Path().apply { moveTo(w * 0.1f, h + 2f); cubicTo(w * 0.2f, h * 0.55f, w * 0.75f, h * 0.85f, w * 0.85f, -2f) }
    drawPath(p, Color(0xFFC5CED6), style = Stroke(w * 0.13f))
    drawPath(p, Color.White, style = Stroke(w * 0.09f))
}
