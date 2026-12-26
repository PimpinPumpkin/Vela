package app.vela.ui.map

import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.scale
import androidx.activity.compose.BackHandler
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.LinearEasing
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
    val picture: @Composable () -> Unit = { Drawn { drawPlainMap() } },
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
    ) { Drawn { drawSatellite() } }
}

@Composable
private fun trafficTile(): Tile {
    val ctx = LocalContext.current
    return Tile(stringResource(R.string.map_layers_traffic), Traffic.on.value, { Traffic.set(ctx, !Traffic.on.value) }) {
        Drawn { drawTraffic() }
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
/** The map dims first; the panel starts a little later. */
private const val LAYERS_ENTER_DELAY_MS = 50
private const val LAYERS_EXIT_MS = 110
private const val LAYERS_SCRIM_MS = 100
/** The panel's own height; it scrolls below it. */
private val LAYERS_SHEET_MAX = 494.dp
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
    val maxH = minOf((cfg.screenHeightDp * layersSheetMaxFraction(cfg.screenHeightDp, cfg.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE)).dp, LAYERS_SHEET_MAX)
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
            launch { scrim.animateTo(1f, tween(LAYERS_SCRIM_MS, easing = LinearEasing)) }
            slide.animateTo(1f, tween(LAYERS_ENTER_MS, LAYERS_ENTER_DELAY_MS, LAYERS_ENTER_EASING))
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
            launch { scrim.animateTo(0f, tween(LAYERS_EXIT_MS, easing = LinearEasing)) }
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
            // The panel ends above the navigation bar, with the dimmed map behind the bar.
            Box(Modifier.fillMaxSize().padding(bottom = navBottom), contentAlignment = Alignment.BottomCenter) {
                Surface(
                    color = scheme.surface,
                    contentColor = scheme.onSurface,
                    modifier = Modifier.graphicsLayer { translationY = (1f - slide.value) * (size.height + navBottom.toPx()) }
                        .fillMaxWidth().widthIn(max = 600.dp).heightIn(max = maxH)
                        // No arrow key leaves the open panel.
                        .focusProperties { exit = { FocusRequester.Cancel } }
                        .focusGroup(),
                ) {
                    Column {
                        // Above the scrolling tiles, so the X never covers one.
                        Row(Modifier.fillMaxWidth().padding(start = 24.dp, end = 4.dp, top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text(stringResource(R.string.map_layers_type), style = MaterialTheme.typography.titleMedium.copy(fontSize = 16.sp), modifier = Modifier.weight(1f))
                            IconButton(
                                onClick = { close() },
                                modifier = Modifier.focusRequester(focus).onFocusChanged { focused = it.isFocused }.dpadHighlight(CircleShape),
                            ) { Icon(Sym.Close, contentDescription = stringResource(R.string.place_close), modifier = Modifier.size(26.2.dp)) }
                        }
                        Column(Modifier.weight(1f, fill = false).verticalScroll(scroll).padding(bottom = 8.dp)) {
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
            ) { Drawn { drawTransit() } },
            trafficTile(),
            Tile(
                stringResource(R.string.map_layers_bicycling), BikeRoutes.on.value, { BikeRoutes.set(ctx, !BikeRoutes.on.value) },
            ) { Drawn { drawBicycle() } },
            Tile(stringResource(R.string.settings_buildings_3d), Buildings3d.on.value, { Buildings3d.set(ctx, !Buildings3d.on.value) }) {
                Drawn { drawBlocks() }
            },
            Tile(
                stringResource(R.string.map_layers_bike_share), BikeShareLayer.on.value, { BikeShareLayer.set(ctx, !BikeShareLayer.on.value) },
                badge = Sym.DirectionsBike, badgeColor = Color(0xFF007B8B),
            ),
            Tile(stringResource(R.string.map_layers_terrain), Topography.on.value, { Topography.set(ctx, !Topography.on.value) }) {
                Drawn { drawTerrain() }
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
    Text(text, style = MaterialTheme.typography.titleMedium.copy(fontSize = 16.sp), modifier = Modifier.padding(start = 24.dp, end = 24.dp, top = 17.dp, bottom = 24.dp))
}

@Composable
private fun PanelRule() {
    HorizontalDivider(Modifier.padding(start = 4.dp, end = 4.dp, top = 21.7.dp), color = MaterialTheme.colorScheme.outlineVariant)
}

/** The tiles in rows of [columns] as wide as the panel, left to right then down, which is also the arrow-key order. */
@Composable
private fun TileRows(tiles: List<Tile>, columns: Int) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 4.dp), verticalArrangement = Arrangement.spacedBy(29.4.dp)) {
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
        Box(Modifier.size(65.dp).border(2.8.dp, border, RoundedCornerShape(13.dp)), contentAlignment = Alignment.Center) {
            // A tile with no picture of its own is a badge on the plain map color.
            Box(Modifier.size(56.dp).clip(RoundedCornerShape(8.dp)).background(TILE_LAND), contentAlignment = Alignment.Center) {
                tile.picture()
                if (tile.badge != null) {
                    Box(Modifier.size(36.dp).background(tile.badgeColor, CircleShape), contentAlignment = Alignment.Center) {
                        Icon(tile.badge, contentDescription = null, tint = Color.White, modifier = Modifier.size(22.dp))
                    }
                }
            }
            if (ring) {
                CircularProgressIndicator(Modifier.align(Alignment.TopEnd).padding(2.dp).size(18.dp), color = scheme.primary, strokeWidth = 2.dp)
            }
        }
        Spacer(Modifier.height(5.5.dp))
        // A label wraps between words; where one word is wider than the tile, the text shrinks a step at a time instead of splitting it.
        var labelSp by remember(tile.label) { mutableFloatStateOf(12f) }
        Text(
            tile.label,
            fontSize = labelSp.sp,
            lineHeight = 15.sp,
            letterSpacing = 0.12.sp,
            fontWeight = if (tile.on) FontWeight.Medium else FontWeight.Normal,
            color = ink,
            textAlign = TextAlign.Center,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            onTextLayout = { if (labelSp > 9f && splitsWord(it, tile.label)) labelSp -= 0.5f },
            modifier = Modifier.widthIn(max = 84.dp), // "Raised buildings" takes two lines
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

// The pictures of the detail tiles and of satellite.

@Composable
private fun Drawn(draw: DrawScope.() -> Unit) = Canvas(Modifier.fillMaxSize()) { draw() }

// ---- the tile pictures, drawn here on a 98 unit grid ----

private val TILE_LAND = Color(0xFFF3F0F0)
private val TILE_WATER = Color(0xFF99E2F9)
private val TILE_PARK = Color(0xFF84D8BD)
private val TILE_PARK_PALE = Color(0xFFC5EEE0)
private val TILE_ROAD = Color(0xFFC8D4DF)

/** [v] units of the 98 unit tile, in this canvas. */
private fun DrawScope.u(v: Float): Float = size.width * v / 98f

/** A polyline (or, filled, a polygon) through x,y pairs given in tile units. */
private fun DrawScope.shape(color: Color, vararg xy: Float, width: Float = 0f) {
    val p = Path()
    p.moveTo(u(xy[0]), u(xy[1]))
    for (i in 2 until xy.size step 2) p.lineTo(u(xy[i]), u(xy[i + 1]))
    if (width == 0f) { p.close(); drawPath(p, color) }
    else drawPath(p, color, style = Stroke(u(width), join = StrokeJoin.Round))
}

/** A filled and a stroked SVG path in tile units. */
private fun DrawScope.fill(d: String, color: Color) {
    val p = androidx.compose.ui.graphics.vector.PathParser().parsePathString(d).toPath()
    val s = size.width / 98f
    scale(s, s, Offset.Zero) { drawPath(p, color) }
}
private fun DrawScope.stroke(d: String, color: Color, width: Float, cap: StrokeCap = StrokeCap.Butt) {
    val p = androidx.compose.ui.graphics.vector.PathParser().parsePathString(d).toPath()
    val s = size.width / 98f
    scale(s, s, Offset.Zero) { drawPath(p, color, style = Stroke(width, cap = cap, join = StrokeJoin.Round)) }
}

private fun DrawScope.drawSatellite() {
    drawRect(Color(0xFF7A7A7A))
    fill("M64,0H98V22z", Color(0xFF8A8481))
    stroke("M58,-3L100,28", Color(0xFF635D63), 4.5f)
    fill("M0,0H26L52,24L79,56L0,8z", Color(0xFF546359))
    fill("M0,65C16,68 32,78 48,98H0z", Color(0xFF546359))
    stroke("M6,4h2M12,3h3M18,7h1.5M14,10h2.5M22,5h2M8,8h3M20,12h2M27,9h2.5M24,16h2M30,13h3M32,20h2M28,19h1.5M37,17h2.5M36,23h2M42,21h2M41,26h2.5M46,25h1.5M45,31h2.5M50,29h2M56,35h3M55,38h3.5M51,36h1.5M62,41h2.5M66,45h2M71,49h2M2,70h2.5M5,74h3M10,72h2M3,78h2M8,79h3M15,76h2.5M13,82h3M20,80h2M6,85h2M17,87h3M24,84h2.5M11,91h2.5M22,91h3M29,88h2M16,95h3M30,94h2.5M36,92h2M37,96h3", Color(0xFF3F4B42), 1.7f)
    stroke("M-2,65C16,67 34,78 48,100", Color(0xFFA79F9E), 2.4f)
    stroke("M-3,11.5L88,64", Color(0xFF756E74), 12f)
    stroke("M-6,29.5L102,87", Color(0xFF8A8481), 24.5f)
    stroke("M-2,43.5L94,97", Color(0xFF635D63), 2f)
    stroke("M2,7L79,54.5M-2,17.5L88,68.5M-2,40.8L95,94.5", Color(0xFFA79F9E), 2f)
    stroke("M8,34.5L12,36.5M17.5,40L21.5,42.5M27,45.5L31,48M36.5,51L40.5,53.5M46,56.5L50,59M56,62L60,64.5M65,68L69,70.5M75,74L79,76.5M84.5,79.5L88.5,82", Color(0xFFB9B4B2), 1.3f)
    stroke("M36,-4C66,18 88,46 101,78", Color(0xFF6D6A73), 11.5f)
    stroke("M25,-3C58,22 84,52 97,88", Color(0xFFADA49B), 3.6f)
    stroke("M51,-3C70,14 86,32 101,54", Color(0xFFADA49B), 4f)
}

private fun DrawScope.drawTerrain() {
    drawRect(Color(0xFF71756C))
    fill("M0,30L6,18L10,9L8,0H26L22,12L22,20L17,27V33L10,37V44L1,48V60L0,60z", Color(0xFFA2A79B))
    fill("M60,0H46L41,10L42,16L58,8z", Color(0xFFA2A79B))
    fill("M8,0H13L10,6z", Color(0xFFC1C9B9))
    fill("M80,34L98,38V54L80,54zM71,82H98V98H77L75,90z", Color(0xFF80837C))
    fill("M0,63C22,60 28,30 42,23L66,14L68,20L64,30L66,33L60,42L61,46L58,55L59,57L40,58L25,64L0,69z", Color(0xFFC1C9B9))
    fill("M0,69L25,64L40,58L59,57L56,72L50,80L40,88L37,98H0z", Color(0xFFA2A79B))
    fill("M10,78L20,71H25L30,68L40,67L56,71L54,75L42,71L37,72L30,79L20,81z", Color(0xFFC1C9B9))
    fill("M4,92L11,89V83L18,84L20,88L41,87L37,98H10z", Color(0xFFC1C9B9))
    stroke("M0,69L25,64L40,58L59,56.5M10,78L20,71H25L30,68L40,67L56,71M54,75L42,71L37,72L30,79L20,81L10,78M4,92L11,89V83L18,84L20,88L41,86.5M1,49H10", Color(0xFF8B9085), 0.9f)
    stroke("M80,12L92,8M80,12.5H96M81,33L98,38.5M80,49L98,44M81,52H94M82,54.5H98M68.5,61V72H76M71,82.5H88M71,83L77,92L78,98M84,98V92H90M97,29L94,34", Color(0xFF5C6059), 0.8f)
    stroke("M-2,60C16,60 22,46 26,36C30,24 32,22 44,21C54,21 54,10 66,10C79,11 77,26 76,42C75,58 80,66 88,74C94,80 97,86 91,97", Color(0xFFC9CBC8), 9.6f)
    stroke("M-2,60C16,60 22,46 26,36C30,24 32,22 44,21C54,21 54,10 66,10C79,11 77,26 76,42C75,58 80,66 88,74C94,80 97,86 91,97", Color(0xFFFFFFFF), 6.6f)
}

private fun DrawScope.drawPlainMap() {
    drawRect(TILE_LAND)
    shape(TILE_PARK_PALE, 98f, 14f, 76f, 24f, 64f, 40f, 66f, 66f, 98f, 98f)
    drawPath(Path().apply {
        moveTo(0f, 0f); lineTo(u(68f), 0f)
        cubicTo(u(42f), u(18f), u(32f), u(56f), 0f, u(70f)); close()
    }, TILE_WATER)
    stroke("M-2,90 C38,82 40,16 100,9", TILE_ROAD, 4f)
    stroke("M62,66 L96,100", TILE_ROAD, 4f)
}

private fun DrawScope.drawTransit() {
    drawRect(TILE_LAND)
    fill("M0,30L10,25L62,26L76,35L82,41.5L98,42V77L0,73.5z", Color(0xFFD0D9E2))
    stroke("M12,38.3L62,40.3", Color(0xFFF0EFED), 0.9f)
    stroke("M28,31.5H37", Color(0xFF7B8AA8), 2.4f)
    fill("M35.5,27L43.5,31.5L35.5,36z", Color(0xFF7B8AA8))
    stroke("M0,51L6,51.2M9,51.3L34,52.6M38,52.8L62,54.3M66,54.5L91,55.6M94,55.8L98,56", Color(0xFF7B8AA8), 0.9f)
    stroke("M-2,43L100,49", Color(0xFF2E2EFF), 4f)
    stroke("M-2,57.3L100,63.4", Color(0xFFAB30B5), 4f)
    fill("M58,9H75A4,4 0 0,1 79,13V30A4,4 0 0,1 75,34.5H58A4,4 0 0,1 54,30V13A4,4 0 0,1 58,9zM29,66H46A4,4 0 0,1 50,70V87A4,4 0 0,1 46,91H29A4,4 0 0,1 25,87V70A4,4 0 0,1 29,66z", Color(0xFF9AA7BC))
    fill("M57.5,8H75.5A3.5,3.5 0 0,1 79,11.5V29.5A3.5,3.5 0 0,1 75.5,33H57.5A3.5,3.5 0 0,1 54,29.5V11.5A3.5,3.5 0 0,1 57.5,8zM28.5,65H46.5A3.5,3.5 0 0,1 50,68.5V86.5A3.5,3.5 0 0,1 46.5,90H28.5A3.5,3.5 0 0,1 25,86.5V68.5A3.5,3.5 0 0,1 28.5,65z", Color(0xFF00B0FF))
    fill("M57,29V13H61.5L66.5,24.5L71,13H75V29H71V20L67.5,29H65L61,20V29z", Color(0xFFFFFFFF))
    fill("M30,85V71C30,68.5 34,67.5 37.5,67.5C41.5,67.5 45.5,68.5 45.5,71V85H43V87H40.8V85H34.5V87H32V85z", Color(0xFFFFFFFF))
    fill("M31.8,71.5H43.2V78H31.8zM32,80.5H34.5V83H32zM40.8,80.5H43.2V83H40.8z", Color(0xFF00B0FF))
}

private fun DrawScope.drawTraffic() {
    drawRect(Color(0xFFA1B1C3))
    fill("M0,0H28V14.5A14,14 0 0,1 14,28.5H0zM56.5,0H98V28.5H70.5A14,14 0 0,1 56.5,14.5z", TILE_PARK_PALE)
    fill("M0,57.5H14A14,14 0 0,1 28,71.5V98H0zM56.5,98V71.5A14,14 0 0,1 70.5,57.5H98V98z", TILE_LAND)
    stroke("M42.8,-2V18C42.8,31 34,42.5 20,42.5H-2M41.7,100V70C41.7,54 54,42.6 70,42.6H100", Color(0xFFFFFFFF), 10f)
    stroke("M42.8,-2V18C42.8,31 34,42.5 20,42.5H-2", Color(0xFF1BED98), 7f)
    stroke("M61,43.8C64,43 67,42.6 70,42.6H100", Color(0xFFFFC535), 7f)
    stroke("M41.7,80V70C41.7,57 50,46.5 61.5,43.7", Color(0xFFFF2E2E), 7f)
    stroke("M41.7,100V79", Color(0xFF9E1313), 7f)
}

private fun DrawScope.drawBicycle() {
    drawRect(TILE_PARK)
    fill("M0,48H20V80L12,98H0zM48,98V80L98,76V98z", TILE_PARK_PALE)
    fill("M0,14L21,22C35,6 58,8 70,17L98,7V32L89,38L90,48L98,51V84L80,78C70,88 62,90 50,91L48,98H14L21,79C12,70 9,60 9,50L0,47z", Color(0xFFF8F6F6))
    fill("M0,20L22,28C34,13 57,13 69,22L98,11V35L83,39L85,53L98,57V79L79,71C70,81 62,86 45,86L41,98H20L27,77C17,68 14,56 14,45L0,40z", TILE_ROAD)
    fill("M48.5,51m-17.5,0a17.5,17.5 0 1,0 35,0a17.5,17.5 0 1,0 -35,0z", Color(0xFFF8F6F6))
    fill("M48.5,51m-15.6,0a15.6,15.6 0 1,0 31.2,0a15.6,15.6 0 1,0 -31.2,0z", TILE_PARK)
    stroke("M-2,28.5L25,38.7C29,30 38,24 49,24C64,24 74,36 74.3,50V58.5L100,67.5M72,63C67,72 59,77 49,76.5C45,76.5 42,76 38.5,75L29,101", Color(0xFFFFFFFF), 8.6f)
    stroke("M72,62.5C67,72 59,77 49,76.5C45,76.5 42,76 38.5,75L29,101", Color(0xFF1B8F1D), 6f)
    stroke("M-2,28.5L25,38.7C29,30 38,24 49,24C64,24 74,36 74.3,50V58.5L100,67.5", Color(0xFF207036), 6f)
}

private fun DrawScope.drawBlocks() {
    drawRect(TILE_LAND)
    fill("M0,69L50,89C60,93 68,93 76,90L98,83V98H0z", TILE_PARK)
    stroke("M-3,60.5L50,82C60,86 68,86 77,82.5L101,75", Color(0xFFA3B4C5), 14f)
    stroke("M-3,52L50,74C60,79 68,79 77,75.5L101,68", Color(0xFFFFFFFF), 5f)
    fill("M15,21.5L41,12.5L62,21L36.5,30z", Color(0xFFE8E9EE))
    fill("M15,21.5L36.5,30V60.5L15,52z", Color(0xFFCCCDD9))
    fill("M36.5,30L62,21V52L36.5,60.5z", Color(0xFF9EA0AD))
    fill("M41,40L59.5,34L83.5,42.5L64,49z", Color(0xFFE8E9EE))
    fill("M41,40L64,49V71.5L41,63z", Color(0xFFCCCDD9))
    fill("M64,49L83,42.5V65L64,71.5z", Color(0xFF9EA0AD))
}
