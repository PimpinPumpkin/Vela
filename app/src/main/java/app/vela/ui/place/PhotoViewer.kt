package app.vela.ui.place

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.isSpecified
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.vela.R
import app.vela.ui.dpadHighlight
import app.vela.ui.icons.SymOutlined
import coil.compose.AsyncImage
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/** Zoom released below [PHOTO_ZOOM_SNAP] and a tap on a zoomed photo settle with this spring. */
internal val PHOTO_ZOOM_SPRING = spring<Float>(stiffness = Spring.StiffnessMediumLow)

/** The D-pad / spoken page turn keeps a short slide; a tap changes the photo at once. */
internal val PHOTO_PAGE_SPRING = spring<Float>(stiffness = Spring.StiffnessMediumLow)

/** The share of the screen width, from the left edge, where a tap goes back to the previous photo. Zero:
 *  a tap anywhere goes to the next one. */
internal const val PHOTO_BACK_ZONE = 0f

/** Whether a tap at [x] of a screen [width] px wide goes back. */
internal fun photoTapGoesBack(x: Float, width: Float, zone: Float = PHOTO_BACK_ZONE): Boolean =
    zone > 0f && width > 0f && x < width * zone

/** The page a tap turns to: one step back or forward from [base], held inside the gallery. */
internal fun galleryTapTarget(base: Int, back: Boolean, size: Int): Int =
    (base + if (back) -1 else 1).coerceIn(0, (size - 1).coerceAtLeast(0))

/** The backdrop: the middle of the photo, far larger than itself, very soft and at 60 percent brightness, with its colors as they are. */
private val BACKDROP_FILTER: ColorFilter = ColorFilter.colorMatrix(ColorMatrix().apply { setToScale(0.6f, 0.6f, 0.6f, 1f) })
private val BACKDROP_BLUR = 168.dp
private val BACKDROP_CROP = object : ContentScale {
    override fun computeScaleFactor(srcSize: Size, dstSize: Size) = backdropScale(srcSize, dstSize).let { androidx.compose.ui.layout.ScaleFactor(it, it) }
}

/** How much larger than itself the backdrop draws a photo of [src] behind a page of [dst]: always past the page's edges. */
internal fun backdropScale(src: Size, dst: Size): Float {
    if (src.width <= 0f || src.height <= 0f) return 1f
    val x = dst.width / src.width
    val y = dst.height / src.height
    return maxOf(8.3f * minOf(x, y), 1.3f * maxOf(x, y))
}

/** A page's place while the viewer turns, in page widths from the middle of the screen: 0 = in front, 1 = one page to the right. */
internal fun pageShift(page: Int, current: Int, offset: Float): Float = page - current - offset

/** A page is as bright as the share of it on screen. */
internal fun pageAlpha(shift: Float): Float = (1f - kotlin.math.abs(shift)).coerceIn(0f, 1f)

/**
 * The full-screen photo viewer. A tap changes to the next photo in one frame, a swipe follows the finger,
 * a pinch zooms about the fingers and the pan stays inside the photo, a pull down closes it. The backdrop
 * is the current photo, blurred. The buttons and the credit are in PhotoViewerChrome.kt.
 */
@Composable
internal fun PhotoGalleryContent(urls: List<String>, dates: List<String?>, start: Int, onDismiss: () -> Unit) {
    if (urls.isEmpty()) return
    app.vela.ui.map.CoversWholeMap() // the map draws nothing under the viewer
    BackHandler(onBack = onDismiss)
    // The viewer is always dark, so force LIGHT status/nav icons while it's up (the map theme
    // may have set them dark); MainActivity's theme effect restores them when this leaves.
    val galleryView = LocalView.current
    DisposableEffect(Unit) {
        val ctx = galleryView.context
        val win = (ctx as? android.app.Activity)?.window
        val prevLight = win?.let { androidx.core.view.WindowCompat.getInsetsController(it, galleryView).isAppearanceLightStatusBars }
        val prevLightNav = win?.let { androidx.core.view.WindowCompat.getInsetsController(it, galleryView).isAppearanceLightNavigationBars }
        win?.let {
            val c = androidx.core.view.WindowCompat.getInsetsController(it, galleryView)
            c.isAppearanceLightStatusBars = false
            c.isAppearanceLightNavigationBars = false
        }
        onDispose {
            if (win != null && prevLight != null) {
                androidx.core.view.WindowCompat.getInsetsController(win, galleryView).isAppearanceLightStatusBars = prevLight
            }
            if (win != null && prevLightNav != null) {
                androidx.core.view.WindowCompat.getInsetsController(win, galleryView).isAppearanceLightNavigationBars = prevLightNav
            }
        }
    }
    val pager = rememberPagerState(initialPage = start.coerceIn(0, urls.lastIndex)) { urls.size }
    // D-pad (docs/dpad.md): the viewer grabs focus so LEFT/RIGHT page through the photos with no touch.
    val galleryFocus = remember { FocusRequester() }
    val keyScope = rememberCoroutineScope()
    val context = LocalContext.current
    val translate = rememberPhotoTranslate(pager.currentPage, pager.isScrollInProgress)
    LaunchedEffect(Unit) { runCatching { galleryFocus.requestFocus() } }
    Box(
        Modifier
            .fillMaxSize()
            .background(Color.Black)
            .focusRequester(galleryFocus)
            .onKeyEvent { ev ->
                val pageKey = ev.key == Key.DirectionLeft || ev.key == Key.DirectionRight
                when {
                    !pageKey -> false
                    ev.type != KeyEventType.KeyUp -> true
                    ev.key == Key.DirectionRight -> {
                        keyScope.launch { pager.animateScrollToPage(pager.currentPage + 1) }; true
                    }
                    else -> {
                        keyScope.launch { pager.animateScrollToPage(pager.currentPage - 1) }; true
                    }
                }
            }
            .focusable(),
    ) {
        // The photo blurred behind itself, filling the bars above and below. The
        // photos next to the current one are composed too (invisible), so a tap's hard cut changes the backdrop in the
        // same frame instead of waiting for a load. Android 12+ only: Modifier.blur no-ops below, where a sharp copy
        // would read as a glitch, so older devices keep plain black.
        if (android.os.Build.VERSION.SDK_INT >= 31) {
            for (p in (pager.currentPage - 1)..(pager.currentPage + 1)) {
                val u = urls.getOrNull(p) ?: continue
                key(p) {
                    Box(
                        Modifier.fillMaxSize().graphicsLayer {
                            val shift = pageShift(p, pager.currentPage, pager.currentPageOffsetFraction)
                            translationX = shift * size.width; alpha = pageAlpha(shift)
                        }.blur(BACKDROP_BLUR),
                    ) {
                        AsyncImage(
                            model = u.atWidth(1280),
                            contentDescription = null,
                            contentScale = BACKDROP_CROP,
                            colorFilter = BACKDROP_FILTER,
                            modifier = Modifier.fillMaxSize(),
                        )
                    }
                }
            }
        }
        // Photos around the current one are warmed in the image cache (two ahead, one behind), so a run of taps never
        // waits on a download; beyondViewportPageCount keeps their decoded pages composed.
        LaunchedEffect(pager.currentPage, urls) {
            for (n in (pager.currentPage - 1)..(pager.currentPage + 3)) {
                val u = urls.getOrNull(n)?.atWidth(1280) ?: continue
                coil.Coil.imageLoader(context).enqueue(coil.request.ImageRequest.Builder(context).data(u).build())
            }
        }
        val tapJob = remember { arrayOfNulls<Job>(1) }
        val tapPending = remember { intArrayOf(0) } // the page a tap still waiting on a settle will cut to
        val liveUrls by androidx.compose.runtime.rememberUpdatedState(urls)
        val zoomed = remember { BooleanArray(1) } // the current page is pinched in
        val zoomReset = remember { mutableIntStateOf(0) }
        val textTap = remember { PhotoTextTap() } // a tap on a translated text opens its card instead of turning the page
        // The list view of a translated photo: opened by its button alone; a tap on a row marks its place in the photo, the next tap comes back.
        val listRows = remember { androidx.compose.runtime.mutableStateMapOf<Int, List<MenuRow>>() }
        val listHint = remember { androidx.compose.runtime.mutableStateMapOf<Int, Boolean>() } // much of this photo is too small to print over
        var listOn by remember { mutableStateOf(false) }
        var listMark by remember { mutableStateOf<MenuRow?>(null) }
        val listState = key(pager.currentPage) { androidx.compose.foundation.lazy.rememberLazyListState() }
        LaunchedEffect(pager.currentPage, translate.on) { listOn = false; listMark = null }
        HorizontalPager(
            state = pager,
            // A tap changes the photo in one frame, no slide, to the next one
            // (or back inside PHOTO_BACK_ZONE). Every tap counts, rapid taps keep paging, no double-tap zoom. A tap on a
            // zoomed photo zooms back out. Read on the pager itself in the INITIAL pass and never consumed: a swipe or
            // pinch makes it a no-tap, and a touch on a settling swipe waits for the settle, then turns.
            modifier = Modifier.fillMaxSize().pointerInput(Unit) {
                val slop = viewConfiguration.touchSlop
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                    val moving = pager.isScrollInProgress || pager.currentPageOffsetFraction != 0f
                    var still = true
                    while (true) {
                        val ev = awaitPointerEvent(PointerEventPass.Initial)
                        if (ev.changes.count { it.pressed } > 1) still = false
                        val ch = ev.changes.firstOrNull { it.id == down.id } ?: break
                        if ((ch.position - down.position).getDistance() > slop) still = false
                        if (!still) { tapJob[0]?.cancel(); break } // a swipe/pinch/long-press owns the gesture
                        if (!ch.pressed) {
                            if (ch.uptimeMillis - down.uptimeMillis < 400) {
                                if (listMark != null) {
                                    listMark = null; listOn = true
                                } else if (textTap.handler?.invoke(down.position) == true) {
                                    // the translated text under the finger took it
                                } else if (zoomed[0]) {
                                    zoomReset.intValue++
                                } else {
                                    val back = photoTapGoesBack(down.position.x, size.width.toFloat())
                                    // Taps counted while an earlier one still waits on a settle build on its target, none is lost.
                                    val base = if (tapJob[0]?.isActive == true) tapPending[0] else pager.currentPage
                                    val to = galleryTapTarget(base, back, liveUrls.size)
                                    tapPending[0] = to
                                    tapJob[0]?.cancel()
                                    tapJob[0] = keyScope.launch {
                                        // A touch stops a swipe's settle and the pager then settles to the nearest page: let that
                                        // finish, then cut from the settled page. A still pager cuts at once.
                                        if (moving) {
                                            kotlinx.coroutines.delay(60)
                                            snapshotFlow { pager.isScrollInProgress }.first { !it }
                                        }
                                        pager.scrollToPage(to)
                                    }
                                }
                            }
                            break
                        }
                    }
                }
            },
            beyondViewportPageCount = 2,
        ) { page ->
            // One gesture loop so pinch-zoom, pan-when-zoomed, swipe-down-to-dismiss AND the pager's horizontal swipe all
            // work together: a pinch or a pan-while-zoomed consumes the pointers (the pager stays put), a clearly-downward
            // drag at 1x drives the dismiss, and a flat horizontal drag is left UNCONSUMED so the pager pages.
            var scale by remember { mutableStateOf(1f) }
            var offset by remember { mutableStateOf(Offset.Zero) }
            var boxSize by remember { mutableStateOf(Size.Zero) }
            var imageSize by remember { mutableStateOf(Size.Zero) }
            val dismiss = remember { Animatable(0f) }
            // Keyed on currentPage so a pre-composed page that becomes current publishes its own zoom.
            LaunchedEffect(pager.currentPage, scale) { if (pager.currentPage == page) zoomed[0] = scale > 1f }
            val gestureScope = rememberCoroutineScope()
            // Settles an unzoomed or nearly unzoomed photo back to centered at 1x, so a release never leaves it shifted.
            val settleJob = remember { arrayOfNulls<Job>(1) }
            val settleBack: () -> Unit = {
                val s0 = scale
                val o0 = offset
                settleJob[0]?.cancel()
                settleJob[0] = gestureScope.launch {
                    androidx.compose.animation.core.animate(0f, 1f, animationSpec = PHOTO_ZOOM_SPRING) { t, _ ->
                        scale = s0 + (1f - s0) * t
                        offset = o0 * (1f - t)
                    }
                    scale = 1f
                    offset = Offset.Zero
                }
            }
            // A page that is no longer the current one (D-pad or tap away) comes back centered at 1x.
            LaunchedEffect(pager.currentPage) { if (pager.currentPage != page && scale != 1f) { settleJob[0]?.cancel(); scale = 1f; offset = Offset.Zero } }
            LaunchedEffect(zoomReset.intValue) { if (zoomReset.intValue > 0 && scale != 1f) settleBack() }
            Box(
                Modifier
                    .fillMaxSize()
                    .graphicsLayer { alpha = pageAlpha(pageShift(page, pager.currentPage, pager.currentPageOffsetFraction)) }
                    .onSizeChanged { boxSize = Size(it.width.toFloat(), it.height.toFloat()) }
                    .pointerInput(Unit) {
                        // Decide what the gesture IS only after it has moved past touch slop: two fingers (or a zoomed
                        // photo) = zoom/pan, a clearly downward drag = dismiss, anything else = the pager's swipe, left
                        // alone. The pan is clamped to the zoomed photo's own edges, and a release at (or pinched down to)
                        // about 1x springs back to centered.
                        val slop = viewConfiguration.touchSlop
                        awaitEachGesture {
                            awaitFirstDown(requireUnconsumed = false)
                            settleJob[0]?.cancel() // a new touch takes over from a running settle
                            var mode = 0 // 0 undecided, 1 pager, 2 dismiss, 3 zoom
                            var dx = 0f
                            var dy = 0f
                            do {
                                val event = awaitPointerEvent()
                                val zoom = event.calculateZoom()
                                val pan = event.calculatePan()
                                val undecided = mode == 0
                                if (mode == 0) {
                                    dx += pan.x; dy += pan.y
                                    mode = when {
                                        event.changes.count { it.pressed } > 1 || scale > 1f -> 3
                                        kotlin.math.abs(dx) > slop || kotlin.math.abs(dy) > slop ->
                                            if (dy > 0f && dy > kotlin.math.abs(dx) * 1.2f) 2 else 1
                                        else -> 0
                                    }
                                    if (mode == 2) gestureScope.launch { dismiss.snapTo(dy.coerceAtLeast(0f)) }
                                }
                                // The move that DECIDES a zoom gesture is applied too (and consumed), so a one-finger pan on a
                                // zoomed photo never lets the pager take its first pixels.
                                if (undecided && mode == 3 || !undecided) when (mode) {
                                    3 -> {
                                        val fitted = fittedPhotoSize(imageSize, boxSize)
                                        val newScale = (scale * zoom).coerceIn(0.8f, PHOTO_ZOOM_MAX)
                                        val centroid = event.calculateCentroid(useCurrent = false)
                                        val c = if (centroid.isSpecified) centroid - Offset(boxSize.width / 2f, boxSize.height / 2f) else Offset.Zero
                                        offset = clampPhotoOffset(zoomAbout(offset, c, newScale / scale, pan), newScale, fitted, boxSize)
                                        scale = newScale
                                        event.changes.forEach { if (it.positionChanged()) it.consume() }
                                    }
                                    2 -> {
                                        val y = (dismiss.value + pan.y).coerceAtLeast(0f)
                                        gestureScope.launch { dismiss.snapTo(y) }
                                        event.changes.forEach { if (it.positionChanged()) it.consume() }
                                    }
                                }
                            } while (event.changes.any { it.pressed })
                            if (mode == 2) {
                                if (dismiss.value > 240f) onDismiss()
                                else gestureScope.launch { dismiss.animateTo(0f, spring(stiffness = 500f)) }
                            }
                            if (mode == 3 && scale < PHOTO_ZOOM_SNAP) settleBack()
                        }
                    },
                contentAlignment = Alignment.Center,
            ) {
                AsyncImage(
                    model = urls[page].atWidth(1280),
                    contentDescription = null,
                    contentScale = ContentScale.Fit,
                    onSuccess = { st -> st.painter.intrinsicSize.let { z -> if (z.isSpecified && z.width > 0f && z.height > 0f) imageSize = z } },
                    modifier = Modifier
                        .fillMaxSize()
                        .graphicsLayer {
                            scaleX = scale; scaleY = scale
                            translationX = offset.x; translationY = offset.y + dismiss.value
                            alpha = (1f - dismiss.value / 1000f).coerceIn(0.4f, 1f)
                        },
                )
                PhotoTranslateOverlay(
                    urls[page], active = translate.wants(page), isCurrent = page == pager.currentPage && !translate.answered(page),
                    scale = { scale }, offset = { offset }, dismissY = { dismiss.value }, imageSize = imageSize,
                    onResult = { translate.result(page, it) },
                    onNoText = { translate.answer(context, page, pager.currentPage, R.string.place_photo_no_text) },
                    onFailure = { translate.answer(context, page, pager.currentPage, R.string.place_photo_translate_failed) },
                    onNeedsDownload = { translate.answer(context, page, pager.currentPage, null) }, // the message is OfflineAddonPrompt's
                    onSameLanguage = { translate.answer(context, page, pager.currentPage, R.string.place_photo_already_yours) },
                    explicitLang = translate.pickedLanguage, country = translate.country,
                    taps = textTap.takeIf { page == pager.currentPage },
                    onRows = { rows, small -> listRows[page] = rows; listHint[page] = small },
                    mark = listMark.takeIf { page == pager.currentPage },
                )
            }
        }
        ViewerChromeLayer(
            urls, dates, pager.currentPage, onDismiss, translate, { translate.toggle(pager.currentPage, pager.isScrollInProgress) },
            showList = translate.shown(pager.currentPage) != null && !listRows[pager.currentPage].isNullOrEmpty(),
            onList = { listMark = null; listOn = true }, listHint = listHint[pager.currentPage] == true && !textTap.cardOpen,
        ) { pager.currentPageOffsetFraction }
        if (listOn && translate.on) PhotoMenuListView(listRows[pager.currentPage].orEmpty(), listState, { listOn = false }) { listMark = it; listOn = false }
        BackHandler(enabled = listMark != null) { listMark = null; listOn = true }
    }
}

/** The chrome over the pager: a top scrim, the menu and close (top right), share and save (right), the credit (bottom left). */
@Composable
private fun ViewerChromeLayer(
    urls: List<String>, dates: List<String?>, page: Int, onDismiss: () -> Unit, translate: PhotoTranslateState, onTranslate: () -> Unit,
    showList: Boolean, onList: () -> Unit, listHint: Boolean, turning: () -> Float,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var menuOpen by remember { mutableStateOf(false) }
    val url = urls.getOrNull(page) ?: return
    Box(Modifier.fillMaxSize()) {
        // Gradient under the status bar: white icons read on any photo.
        Box(
            // 60 percent black at the very top, none from 74 dp.
            Modifier.fillMaxWidth().height(74.dp).align(Alignment.TopCenter)
                .background(
                    androidx.compose.ui.graphics.Brush.verticalGradient(
                        0f to Color.Black.copy(alpha = 0.6f), 0.06f to Color.Black.copy(alpha = 0.6f), 0.42f to Color.Black.copy(alpha = 0.44f),
                        0.55f to Color.Black.copy(alpha = 0.3f), 0.63f to Color.Black.copy(alpha = 0.2f), 0.69f to Color.Black.copy(alpha = 0.12f),
                        0.77f to Color.Black.copy(alpha = 0.07f), 1f to Color.Transparent,
                    ),
                ),
        )
        Box(Modifier.align(Alignment.TopEnd).statusBarsPadding().padding(end = 12.dp)) {
            ViewerTopButtons(url, menuOpen, { menuOpen = it }, onDismiss, stringResource(R.string.place_close))
        }
        // The credit and the buttons ride with their page; the two buttons above stand still.
        Box(Modifier.fillMaxSize().graphicsLayer { translationX = -turning() * size.width; alpha = pageAlpha(turning()) }) {
        Column(Modifier.align(Alignment.BottomEnd).navigationBarsPadding().padding(end = 8.dp, bottom = 8.dp)) {
            if (showList) ViewerColumnButton(SymOutlined.FormatListBulleted, stringResource(R.string.place_photo_list), onClick = onList)
            TranslateToggleButton(translate.on, onTranslate)
            ViewerColumnButton(SymOutlined.Share, stringResource(R.string.place_share)) { sharePhotoUrl(context, url) }
            ViewerColumnButton(SymOutlined.Download, stringResource(R.string.place_save)) { scope.launch { savePhotoToPictures(context, url) } }
        }
        translate.shown(page)?.let { text ->
            androidx.compose.foundation.layout.Row(
                Modifier.align(Alignment.BottomCenter).padding(bottom = 64.dp, end = 56.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                ViewerCreditPill(stringResource(R.string.offline_photo_label))
                OfflineLanguageChip(
                    visible = text.sourceLanguage.isNotBlank(), langCode = text.sourceLanguage, script = translate.scriptOf(text),
                    onPick = translate::pickLanguage, onGetMore = { onDismiss(); openOfflinePhotoSettings(context, null) },
                    modifier = Modifier.padding(start = 8.dp),
                )
            }
        }
        if (showList && listHint) ViewerCreditPill(
            stringResource(R.string.place_photo_list_hint),
            // Under the top buttons: the bottom edge holds the translation's chips and whatever captions them.
            Modifier.align(Alignment.TopCenter).statusBarsPadding().padding(top = 60.dp, start = 24.dp, end = 24.dp)
                .dpadHighlight(androidx.compose.foundation.shape.CircleShape).clickable(onClick = onList),
        )
        OfflineAddonPrompt(onDismiss, Modifier.align(Alignment.BottomCenter).padding(bottom = 112.dp))
        // The credit: "Name · age" where a review has the photo, else its date, or the source of a photo not from Google.
        // A FIXED bottom clearance, because on Android 15/16 the bottom nav strip can be undrawable.
        val credit = if (app.vela.ui.map.photoCredit(url) == null) app.vela.ui.map.PhotoCredits.of(url) else null
        (app.vela.ui.map.photoCredit(url) ?: credit?.captionWith(dates.getOrNull(page)) ?: dates.getOrNull(page))?.let { caption ->
            ViewerCreditPill(caption, Modifier.align(Alignment.BottomStart).padding(start = 16.dp, bottom = 12.dp), avatarUrl = credit?.avatarUrl)
        }
        }
    }
}
