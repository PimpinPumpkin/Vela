package app.vela.ui.place

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import app.vela.R
import app.vela.core.model.Place
import app.vela.core.model.Review
import app.vela.core.model.VisitAnswer
import app.vela.ui.PageTransitions
import app.vela.ui.SheetPalette
import app.vela.ui.dpadHighlight
import app.vela.ui.icons.Sym
import app.vela.ui.rememberDpadAutoFocus
import app.vela.ui.theme.isAppInDarkTheme

/** The one review open as a page of its own. Drawn by [PlaceOverlays], over the map and the sheet. */
object ReviewPageOverlay {
    data class Req(val review: Review, val place: Place, val query: String, val original: Boolean)

    var req by mutableStateOf<Req?>(null)
        private set

    fun show(review: Review, place: Place, query: String, original: Boolean) { req = Req(review, place, query, original) }
    fun clear() { req = null }
}

/** The page's way in and out. The last review stays drawn until it has left. */
@Composable
internal fun ReviewPageHost() {
    val open = ReviewPageOverlay.req
    val last = remember { arrayOfNulls<ReviewPageOverlay.Req>(1) }
    if (open != null) last[0] = open
    val shown = remember { MutableTransitionState(false) }
    shown.targetState = open != null
    val ms = if (PageTransitions.enabled.value) 200 else 0
    AnimatedVisibility(
        shown, enter = fadeIn(tween(ms)) + slideInVertically(tween(ms)) { it / 12 }, exit = fadeOut(tween(ms)) + slideOutVertically(tween(ms)) { it / 12 },
    ) { last[0]?.let { ReviewPage(it) { ReviewPageOverlay.clear() } } }
}

/** One review whole: its author, stars and visit, the text (large when it is short), the box of scores and answers, the
 *  pictures one under another and the owner's reply. The bar is part of it and scrolls away. */
@Composable
private fun ReviewPage(req: ReviewPageOverlay.Req, onClose: () -> Unit) {
    app.vela.ui.map.CoversWholeMap() // the map draws nothing under it
    val dark = isAppInDarkTheme()
    val ink = SheetPalette.ink(dark)
    val dim = SheetPalette.dim(dark)
    val focus = rememberDpadAutoFocus()
    var menu by remember { mutableStateOf(false) }
    BackHandler(onBack = onClose)
    DisposableEffect(Unit) { onDispose { GalleryOverlay.clear() } } // a picture opened from here goes with the page
    Surface(Modifier.fillMaxSize(), color = SheetPalette.bg(dark), contentColor = ink) {
        Column(Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState()).padding(horizontal = ReviewLook.EDGE)) {
            Row(Modifier.fillMaxWidth().height(60.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.place_review_page_title), style = MaterialTheme.typography.titleLarge, color = ink, maxLines = 1, modifier = Modifier.weight(1f))
                Box {
                    IconButton(onClick = { menu = true }, modifier = Modifier.dpadHighlight(CircleShape)) {
                        Icon(Sym.MoreVert, stringResource(R.string.place_review_options), tint = ink)
                    }
                    ReviewMenu(menu, req.review, req.place) { menu = false }
                }
                IconButton(onClick = onClose, modifier = Modifier.focusRequester(focus).dpadHighlight(CircleShape)) {
                    Icon(Sym.Close, stringResource(R.string.place_close), tint = ink)
                }
            }
            ReviewCard(
                req.review, req.place, ink, dim, dark, onPhotoTap = { urls, start, caption -> GalleryOverlay.show(urls, urls.map { caption }, start) {} },
                query = req.query, page = true, startOriginal = req.original,
            )
        }
    }
}

/** What the reviewer answered: the scores in one line, then a line for each other answer. As wide as its longest line. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun AnswersBox(answers: List<VisitAnswer>, ink: Color, fine: Color, dark: Boolean, modifier: Modifier = Modifier) {
    val list = remember { android.icu.text.ListFormatter.getInstance() }
    fun line(name: String, value: String) = buildAnnotatedString {
        withStyle(SpanStyle(fontWeight = FontWeight.Medium)) { append("$name: ") }
        append(value)
    }
    val (scores, others) = answers.partition { it.score != null }
    Column(modifier.clip(RoundedCornerShape(9.dp)).background(if (dark) Color(0xFF1F2022) else Color(0xFFF5F6F7)).padding(18.dp)) {
        if (scores.isNotEmpty()) FlowRow {
            scores.forEachIndexed { i, a ->
                if (i > 0) Box(Modifier.align(Alignment.CenterVertically).padding(horizontal = 9.dp).size(1.dp, 16.dp).background(fine))
                Text(line(a.name, a.score.toString()), style = ReviewLook.body, color = ink)
            }
        }
        others.forEachIndexed { i, a ->
            if (i > 0 || scores.isNotEmpty()) Spacer(Modifier.height(18.dp))
            Text(line(a.name, list.format(a.values)), style = ReviewLook.body, color = ink)
        }
    }
}

/** The pictures one under another at the full width, each with its number. Their room is held before they arrive. */
@Composable
internal fun PagePhotos(photos: List<String>, dim: Color, fine: Color, onTap: (Int) -> Unit) {
    Column(Modifier.fillMaxWidth().padding(top = 16.dp)) {
        photos.forEachIndexed { i, url ->
            val count = stringResource(R.string.place_review_photo_of, i + 1, photos.size)
            OnScreenAsyncImage(
                model = url, contentDescription = count, contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxWidth().aspectRatio(4f / 3f).clip(RoundedCornerShape(8.dp)).background(dim.copy(alpha = 0.12f))
                    .dpadHighlight(RoundedCornerShape(8.dp)).clickable { onTap(i) },
            )
            Text(count, style = ReviewLook.small, color = fine, modifier = Modifier.padding(top = 10.dp, bottom = 24.dp))
        }
    }
}
