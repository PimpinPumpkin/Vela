package app.vela.ui.place

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.icu.text.RelativeDateTimeFormatter
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.compose.animation.Crossfade
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.vela.R
import app.vela.core.data.ReviewOrder
import app.vela.core.model.Place
import app.vela.core.model.Review
import app.vela.core.model.ReviewTopic
import app.vela.core.model.VisitAnswer
import app.vela.ui.GoogleFree
import app.vela.ui.HideExternalLinks
import app.vela.ui.PageTransitions
import app.vela.ui.RatingStars
import app.vela.ui.ReviewActions
import app.vela.ui.SheetPalette
import app.vela.ui.VelaMenu
import app.vela.ui.dpadFieldEscape
import app.vela.ui.dpadHighlight
import app.vela.ui.icons.Sym
import app.vela.ui.icons.SymOutlined
import app.vela.ui.item
import app.vela.ui.theme.isAppInDarkTheme
import java.util.Locale

/*
 * The Reviews tab: the rating with its star counts, "Rate and review", one bar with search, the star filter and the
 * topics, the sort row under it, then every review in one list, Google's and other sites'. The bar has a copy pinned
 * under the sheet's tabs once it scrolls away ([ReviewBarPin]). What goes where is `ReviewOrder`'s.
 */

/** What the bar filters by, held by the sheet so the bar in the list and its pinned copy share it. */
internal class ReviewFilter {
    var sort by mutableStateOf(ReviewOrder.Sort.RELEVANT)
    /** 0 is every rating. */
    var stars by mutableIntStateOf(0)
    var topic by mutableStateOf<String?>(null)
    /** What was paid and eaten: the picks, and what the loaded reviews offer. */
    var price by mutableStateOf<String?>(null)
    var meal by mutableStateOf<String?>(null)
    var prices by mutableStateOf<List<String>>(emptyList())
    var meals by mutableStateOf<List<String>>(emptyList())
    var searchOpen by mutableStateOf(false)
    var query by mutableStateOf("")
    var topics by mutableStateOf<List<ReviewTopic>>(emptyList())

    /** A search field that closes takes its text along: what is not seen must not filter. */
    fun closeSearch() { searchOpen = false; query = "" }

    fun matches(r: Review) = ReviewOrder.matches(r, query.trim(), stars, topic, price, meal)
}

/** Where the list's own bar is on the screen, and whether there is one. */
internal class ReviewBarPin {
    var y by mutableFloatStateOf(Float.MAX_VALUE)
}

internal object ReviewLook {
    fun fine(dark: Boolean) = SheetPalette.dim(dark)
    fun chip(dark: Boolean, on: Boolean) = when {
        dark -> if (on) Color(0xFF424849) else Color(0xFF303030)
        else -> if (on) Color(0xFFDEE3E4) else Color(0xFFF2F2F2)
    }
    fun line(dark: Boolean) = if (dark) Color(0xFF3C4043) else Color(0xFFDADCE0)
    val body: TextStyle @Composable get() = MaterialTheme.typography.bodyMedium.copy(lineHeight = 22.sp)
    val small: TextStyle @Composable get() = MaterialTheme.typography.bodySmall
    val large: TextStyle @Composable get() = MaterialTheme.typography.titleLarge.copy(fontSize = 23.sp, lineHeight = 33.sp, fontWeight = FontWeight.Normal)

    /** The colors a person without a picture gets, by name. */
    private val AVATARS = listOf(0xFF12B5CB, 0xFF9334E6, 0xFFE8710A, 0xFF1E8E3E, 0xFFD93025, 0xFF1A73E8).map { Color(it) }
    fun avatar(name: String): Color = AVATARS[(name.hashCode() and 0x7fffffff) % AVATARS.size]
    fun initial(name: String): String = name.trim().let { if (it.isEmpty()) "?" else it.substring(0, it.offsetByCodePoints(0, 1)).uppercase() }

    /** The sheet body's own side margin, which the bar and the hairlines run past. */
    val EDGE = 20.dp
}

/** Runs [by] past both sides of the parent's horizontal padding. */
internal fun Modifier.reviewBleed(by: Dp): Modifier = layout { m, c ->
    val px = by.roundToPx()
    val p = m.measure(c.copy(minWidth = c.minWidth + 2 * px, maxWidth = c.maxWidth + 2 * px))
    layout(p.width - 2 * px, p.height) { p.place(-px, 0) }
}

@Composable
private fun Hairline(dark: Boolean) =
    HorizontalDivider(Modifier.reviewBleed(ReviewLook.EDGE), thickness = 1.dp, color = ReviewLook.line(dark))

/** The rating, stars and count, with the five bars beside them once the counts are known. */
@Composable
internal fun RatingFigures(place: Place, ink: Color, dim: Color, holdBars: Boolean, modifier: Modifier = Modifier) {
    val rating = place.rating ?: return
    Row(modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(String.format(Locale.US, "%.1f", rating), style = MaterialTheme.typography.displaySmall, color = ink, maxLines = 1)
            RatingStars(rating, starSize = 13.dp)
            place.reviewCount?.let {
                Text(
                    pluralStringResource(R.plurals.place_review_count, it, it), style = ReviewLook.small, color = dim,
                    maxLines = 1, modifier = Modifier.padding(top = 2.dp),
                )
            }
        }
        val counts = place.ratingHistogram?.takeIf { it.isNotEmpty() }
        if (counts != null) {
            val max = counts.max().coerceAtLeast(1)
            Column(Modifier.padding(start = 28.dp).weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                counts.forEach { n ->
                    Box(Modifier.fillMaxWidth().height(4.dp).clip(CircleShape).background(dim.copy(alpha = 0.18f))) {
                        Box(Modifier.fillMaxWidth(n / max.toFloat()).height(4.dp).clip(CircleShape).background(Color(0xFFF9AB00)))
                    }
                }
            }
        } else if (holdBars) Box(Modifier.weight(1f).height(92.dp)) // the page may still send them
    }
}

/** "Rate and review" with five stars to pick. Vela has no account to post with, so a star opens the place on Google
 *  in the browser. Gone with "Hide website & external links". */
@Composable
internal fun RateAndReview(place: Place, ink: Color, dim: Color, modifier: Modifier = Modifier) {
    if (HideExternalLinks.on.value || GoogleFree.on.value || !place.isListing() || place.permanentlyClosed) return
    val context = LocalContext.current
    Column(modifier.fillMaxWidth()) {
        Text(stringResource(R.string.place_rate_and_review), style = MaterialTheme.typography.titleSmall, color = ink)
        Row(Modifier.offset(x = (-7).dp)) {
            for (n in 1..5) IconButton(
                onClick = { runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(sharePlaceUrl(place)))) } },
                modifier = Modifier.dpadHighlight(CircleShape),
            ) {
                Icon(SymOutlined.StarBorder, pluralStringResource(R.plurals.place_rate_stars, n, n), tint = dim, modifier = Modifier.size(34.dp))
            }
        }
    }
}

@Composable
private fun Chip(label: String, on: Boolean, dark: Boolean, ink: Color, count: Int? = null, check: Boolean = false, menu: Boolean = false, onClick: () -> Unit) {
    Row(
        Modifier.height(32.dp).clip(CircleShape).background(ReviewLook.chip(dark, on)).dpadHighlight(CircleShape).clickable(onClick = onClick)
            .padding(start = if (check && on) 8.dp else 12.dp, end = if (menu) 4.dp else 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (check && on) { Icon(Sym.Check, null, tint = ink, modifier = Modifier.size(18.dp)); Spacer(Modifier.width(4.dp)) }
        Text(label, style = MaterialTheme.typography.labelLarge, color = ink, maxLines = 1)
        if (count != null) Text(" " + String.format(Locale.getDefault(), "%,d", count), style = MaterialTheme.typography.labelLarge, color = SheetPalette.dim(dark), maxLines = 1)
        if (menu) Icon(Sym.ExpandMore, null, tint = ink, modifier = Modifier.padding(start = 2.dp).size(18.dp))
    }
}

private val SORTS = listOf(
    ReviewOrder.Sort.RELEVANT to R.string.place_sort_relevant,
    ReviewOrder.Sort.NEWEST to R.string.place_sort_newest,
    ReviewOrder.Sort.HIGHEST to R.string.place_sort_highest,
    ReviewOrder.Sort.LOWEST to R.string.place_sort_lowest,
)

/** Search, stars and topics in one row. The [pinned] copy also holds the sort, whose own row has scrolled away. */
@Composable
internal fun ReviewFilterBar(filter: ReviewFilter, pinned: Boolean, modifier: Modifier = Modifier) {
    val dark = isAppInDarkTheme()
    val ink = SheetPalette.ink(dark)
    var starsOpen by remember { mutableStateOf(false) }
    var sortOpen by remember { mutableStateOf(false) }
    Row(modifier.fillMaxWidth().height(56.dp).padding(start = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        IconButton(
            onClick = { if (filter.searchOpen) filter.closeSearch() else filter.searchOpen = true },
            modifier = Modifier.dpadHighlight(CircleShape),
        ) { Icon(Sym.Search, stringResource(R.string.place_search_reviews), tint = ink) }
        Row(
            Modifier.weight(1f).horizontalScroll(rememberScrollState()).padding(horizontal = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically,
        ) {
            Box {
                Chip(
                    if (filter.stars == 0) stringResource(R.string.place_reviews_all_ratings) else pluralStringResource(R.plurals.place_reviews_stars, filter.stars, filter.stars),
                    filter.stars > 0, dark, ink, menu = true,
                ) { starsOpen = true }
                VelaMenu(expanded = starsOpen, onDismissRequest = { starsOpen = false }) {
                    item(stringResource(R.string.place_reviews_all_ratings)) { filter.stars = 0; starsOpen = false }
                    for (n in 5 downTo 1) item(pluralStringResource(R.plurals.place_reviews_stars, n, n)) { filter.stars = n; starsOpen = false }
                }
            }
            if (pinned) Box {
                Chip(stringResource(SORTS.first { it.first == filter.sort }.second), true, dark, ink, check = true, menu = true) { sortOpen = true }
                VelaMenu(expanded = sortOpen, onDismissRequest = { sortOpen = false }) {
                    SORTS.forEach { (s, l) -> item(stringResource(l)) { filter.sort = s; sortOpen = false } }
                }
            }
            PickChip(stringResource(R.string.place_reviews_price), stringResource(R.string.place_reviews_any_price), filter.price, filter.prices, dark, ink) { filter.price = it }
            PickChip(stringResource(R.string.place_reviews_meal), stringResource(R.string.place_reviews_any_meal), filter.meal, filter.meals, dark, ink) { filter.meal = it }
            filter.topics.forEach { t ->
                val on = filter.topic == t.label
                Chip(t.label, on, dark, ink, count = t.count) { filter.topic = if (on) null else t.label }
            }
        }
    }
}

/** A chip that opens its choices, there only when a loaded review offers one. */
@Composable
private fun PickChip(label: String, any: String, picked: String?, choices: List<String>, dark: Boolean, ink: Color, onPick: (String?) -> Unit) {
    if (choices.isEmpty()) return
    var open by remember { mutableStateOf(false) }
    Box {
        Chip(picked ?: label, picked != null, dark, ink, menu = true) { open = true }
        VelaMenu(expanded = open, onDismissRequest = { open = false }) {
            item(any) { onPick(null); open = false }
            choices.forEach { c -> item(c) { onPick(c); open = false } }
        }
    }
}

@Composable
private fun SortRow(filter: ReviewFilter, dark: Boolean, ink: Color) {
    Row(
        Modifier.fillMaxWidth().reviewBleed(ReviewLook.EDGE).horizontalScroll(rememberScrollState()).padding(horizontal = 20.dp).padding(top = 4.dp, bottom = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) { SORTS.forEach { (s, l) -> Chip(stringResource(l), filter.sort == s, dark, ink, check = true) { filter.sort = s } } }
}

@Composable
private fun SearchField(filter: ReviewFilter, dim: Color) {
    val focus = LocalFocusManager.current
    BackHandler { focus.clearFocus(); filter.closeSearch() }
    OutlinedTextField(
        value = filter.query, onValueChange = { filter.query = it }, singleLine = true,
        placeholder = { Text(stringResource(R.string.place_search_reviews), color = dim) },
        leadingIcon = { Icon(Sym.Search, null, tint = dim, modifier = Modifier.size(18.dp)) },
        trailingIcon = if (filter.query.isEmpty()) null else ({
            Icon(
                Sym.Close, stringResource(R.string.place_clear_review_search), tint = dim,
                modifier = Modifier.size(18.dp).clip(CircleShape).dpadHighlight(CircleShape).clickable { filter.query = "" },
            )
        }),
        textStyle = MaterialTheme.typography.bodyMedium, shape = RoundedCornerShape(12.dp),
        modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp).dpadFieldEscape(),
    )
}

/** Cards composed with the tab's first frame, and how many each later frame adds: a long list in one frame holds the tab back. */
private const val FIRST_CARDS = 5
private const val CARDS_STEP = 3

@Composable
internal fun ReviewsTab(
    place: Place,
    reviews: List<Review>,
    loading: Boolean,
    found: Int,
    onRetry: () -> Unit,
    ink: Color,
    dim: Color,
    filter: ReviewFilter,
    pin: ReviewBarPin,
    onPhotoTap: (List<String>, Int, String?) -> Unit,
    onReadAll: (() -> Unit)?,
    limited: Boolean,
    onMoreReviews: (() -> Unit)?,
    moreLoading: Boolean,
) {
    val dark = isAppInDarkTheme()
    val topics = place.reviewTopics.ifEmpty { ReviewTopicsSink.scraped[place.featureId]?.let(ReviewTopic::ofChips).orEmpty() }
    val prices = remember(reviews) { ReviewOrder.prices(reviews) }
    val meals = remember(reviews) { ReviewOrder.meals(reviews) }
    SideEffect { filter.topics = topics; filter.prices = prices; filter.meals = meals }

    // Other sites' reviews wait for Google's first ones, and stay below what is already on screen.
    var waited by remember(place.id) { mutableStateOf(false) }
    LaunchedEffect(place.id) { kotlinx.coroutines.delay(ReviewOrder.HOLD_OTHERS_MS); waited = true }
    val others = remember(place.siteReviews) { place.siteReviews.map { it.toReview() } }
    val shownOthers = if (loading && reviews.isEmpty() && !waited) emptyList() else others
    var latched by remember(place.id) { mutableIntStateOf(-1) }
    val all = remember(reviews, shownOthers, latched) { ReviewOrder.merged(reviews, ReviewOrder.firstCount(latched, reviews.size), shownOthers) }
    val list = remember(all, filter.query, filter.stars, filter.topic, filter.price, filter.meal, filter.sort) {
        ReviewOrder.sorted(all.filter(filter::matches), filter.sort, System.currentTimeMillis())
    }
    val sortable = (place.reviewCount ?: 0) > 1 || all.size >= 3
    DisposableEffect(pin) { onDispose { pin.y = Float.MAX_VALUE } }

    Column {
        RatingFigures(place, ink, dim, holdBars = loading && (place.reviewCount ?: 0) > 0, modifier = Modifier.padding(top = 2.dp, bottom = 14.dp))
        if (limited && !loading) Text(stringResource(R.string.place_reviews_limited), style = ReviewLook.small, color = dim, modifier = Modifier.padding(bottom = 8.dp))
        if (place.rating != null) RateAndReview(place, ink, dim, Modifier.padding(bottom = 6.dp))
        if (sortable) {
            Hairline(dark)
            ReviewFilterBar(filter, pinned = false, modifier = Modifier.reviewBleed(ReviewLook.EDGE).onGloballyPositioned { pin.y = it.positionInWindow().y })
            SortRow(filter, dark, ink)
            if (filter.searchOpen) SearchField(filter, dim)
        }
        Hairline(dark)
        // Only a teaser while nothing else is there: the list below says it better.
        if (all.isEmpty()) place.featuredReview?.let {
            Row(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
                Icon(Sym.FormatQuote, null, tint = dim, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text(it, style = MaterialTheme.typography.bodyMedium, fontStyle = FontStyle.Italic, color = ink, modifier = Modifier.weight(1f))
            }
        }
        if (loading) Progress(place, found, dim)
        val googleFailed = !loading && reviews.isEmpty() && (place.reviewCount ?: 0) > 0 && !GoogleFree.on.value
        if (googleFailed) RetryRow(dim, onRetry)
        when {
            all.isEmpty() -> if (!loading && !googleFailed) Text(stringResource(R.string.place_no_reviews), style = MaterialTheme.typography.bodyMedium, color = dim, modifier = Modifier.padding(vertical = 8.dp))
            list.isEmpty() -> Text(
                stringResource(
                    R.string.place_no_reviews_mention,
                    filter.query.trim().ifEmpty { filter.topic ?: filter.price ?: filter.meal ?: pluralStringResource(R.plurals.place_reviews_stars, filter.stars, filter.stars) }, all.size,
                ),
                style = MaterialTheme.typography.bodyMedium, color = dim, modifier = Modifier.padding(vertical = 8.dp),
            )
            else -> {
                var composed by remember(place.id) { mutableIntStateOf(FIRST_CARDS) }
                LaunchedEffect(composed, list.size) { if (composed < list.size) { withFrameNanos { }; composed += CARDS_STEP } }
                list.take(composed).forEach { r -> key(r.id ?: (r.site.orEmpty() + r.author + r.text.orEmpty().take(40))) { ReviewCard(r, place, ink, dim, dark, onPhotoTap, filter.query.trim()) } }
            }
        }
        // What the end of the list asks for once it is on the screen: Google's next page, then the other sites'.
        val google = onMoreReviews?.let { more -> { if (latched < 0) latched = reviews.size; more() } }
        val sites = ReviewActions.moreSiteReviews.takeIf { ReviewActions.siteReviewsMore.value == place.id }
        ListEnd(
            asks = reviews.size + others.size, busy = moreLoading || ReviewActions.siteReviewsLoading.value,
            button = google != null, onAsk = google ?: sites, auto = filter.query.isBlank() && !loading,
        )
        onReadAll?.let { open ->
            TextButton(onClick = open, modifier = Modifier.fillMaxWidth().dpadHighlight(RoundedCornerShape(8.dp))) {
                Text(place.reviewCount?.let { stringResource(R.string.place_all_n_reviews_open, it) } ?: stringResource(R.string.place_all_reviews_short))
                Spacer(Modifier.width(8.dp))
                Icon(Sym.OpenInNew, null, modifier = Modifier.size(18.dp))
            }
        }
    }
}

/** The hidden page takes 10 to 40 s on a busy place: how far it is, while its reviews fill the list below. */
@Composable
private fun Progress(place: Place, found: Int, dim: Color) {
    val target = (place.reviewCount ?: 0).coerceAtMost(50)
    Column(Modifier.padding(vertical = 6.dp)) {
        if (found > 0 && target > 0) LinearProgressIndicator(progress = { found.toFloat() / maxOf(target, found) }, modifier = Modifier.fillMaxWidth())
        else LinearProgressIndicator(Modifier.fillMaxWidth())
        Text(
            if (found > 0) stringResource(R.string.place_reviews_so_far, found) else stringResource(R.string.place_gathering_reviews),
            style = ReviewLook.small, color = dim, modifier = Modifier.padding(top = 4.dp),
        )
    }
}

/** The count says there are reviews and none came: a failed load, not a place without reviews. */
@Composable
private fun RetryRow(dim: Color, onRetry: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).dpadHighlight(RoundedCornerShape(8.dp)).clickable { onRetry() }.padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Sym.Refresh, null, tint = dim, modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(10.dp))
        Text(stringResource(R.string.place_reviews_load_failed), style = MaterialTheme.typography.bodyMedium, color = dim)
    }
}

/** The list's end: [onAsk] runs once per list length ([asks]) while it is on the screen, and by hand on [button]. */
@Composable
private fun ListEnd(asks: Int, busy: Boolean, button: Boolean, onAsk: (() -> Unit)?, auto: Boolean) {
    if (onAsk == null && !busy) return
    var seen by remember { mutableStateOf(false) }
    var askedAt by remember { mutableIntStateOf(-1) }
    LaunchedEffect(seen, busy, asks, auto, button) { if (seen && auto && !busy && askedAt != asks) { askedAt = asks; onAsk?.invoke() } }
    Box(Modifier.fillMaxWidth().onGloballyPositioned { c -> seen = c.isAttached && c.boundsInWindow().height > 0f }) {
        when {
            busy -> LinearProgressIndicator(Modifier.fillMaxWidth().padding(vertical = 12.dp))
            button -> TextButton(onClick = { onAsk?.invoke() }, modifier = Modifier.fillMaxWidth().dpadHighlight(RoundedCornerShape(8.dp))) {
                Text(stringResource(R.string.place_more_reviews))
            }
            else -> Spacer(Modifier.height(1.dp))
        }
    }
}

/** One review of any site: who, when, what was said, the pictures and the owner's reply. The Overview's two cards are the
 *  same, and so is the body of a review's own [page] ([ReviewPage]), which shows everything whole. */
@Composable
internal fun ReviewCard(
    review: Review, place: Place, ink: Color, dim: Color, dark: Boolean, onPhotoTap: (List<String>, Int, String?) -> Unit, query: String,
    page: Boolean = false, startOriginal: Boolean = false,
) {
    val fine = ReviewLook.fine(dark)
    val age = reviewAge(review)
    Column(Modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth().padding(top = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Avatar(review, 32.dp)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(emphasize(review.author, query), style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium, color = ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
                val line = review.site?.let { stringResource(R.string.place_review_on_site, it) } ?: reviewerLine(review)
                if (line != null) Text(line, style = ReviewLook.small, color = fine, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            if (!page) CardMenu(review, place, ink)
        }
        Row(Modifier.padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            if (review.rating > 0) RatingStars(review.rating.toDouble(), starSize = 13.dp)
            if (age != null) {
                Spacer(Modifier.width(6.dp))
                Text(
                    age, style = ReviewLook.small, color = if (review.recent) ink else fine,
                    modifier = if (review.recent) Modifier.clip(RoundedCornerShape(6.dp)).background(if (dark) Color(0xFF1F3F28) else Color(0xFFC4EED0)).padding(horizontal = 5.dp) else Modifier,
                )
            }
        }
        if (review.visitDetails.isNotEmpty()) Text(
            review.visitDetails.joinToString("  |  "), style = ReviewLook.small, color = fine, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 5.dp),
        )
        if (review.text != null || review.visitAnswers.isNotEmpty()) Words(
            review.text, review.originalText, review.originalLanguage, query, ink, fine, Modifier.padding(top = 6.dp),
            answers = if (page) emptyList() else review.visitAnswers, page = page, startOriginal = startOriginal,
            onMore = { ReviewPageOverlay.show(review, place, query, it) },
        )
        if (page && review.visitAnswers.isNotEmpty()) AnswersBox(review.visitAnswers, ink, fine, dark, Modifier.padding(top = 12.dp))
        if (!page) review.visitedText?.let { Text(it, style = ReviewLook.small, color = fine, modifier = Modifier.padding(top = 4.dp)) }
        if (review.url != null && !HideExternalLinks.on.value) SiteLink(review, fine)
        if (review.photos.isNotEmpty()) {
            val caption = listOfNotNull(review.author.ifBlank { null }, age).joinToString(" · ").ifBlank { null }
            if (page) PagePhotos(review.photos, dim, fine) { onPhotoTap(review.photos, it, caption) }
            else Photos(review.photos, dim, Modifier.padding(top = 10.dp)) { onPhotoTap(review.photos, it, caption) }
        }
        review.ownerResponse?.let { OwnerReply(it, review, place, query, ink, fine, dark, page) }
        Spacer(Modifier.height(14.dp))
        if (!page) Hairline(dark)
    }
}

@Composable
internal fun Avatar(review: Review, size: Dp) {
    if (review.authorPhoto != null) OnScreenAsyncImage(
        model = review.authorPhoto, contentDescription = null, contentScale = ContentScale.Crop,
        modifier = Modifier.size(size).clip(CircleShape).background(Color(0x33808080)),
    )
    else Box(Modifier.size(size).clip(CircleShape).background(ReviewLook.avatar(review.author)), contentAlignment = Alignment.Center) {
        Text(ReviewLook.initial(review.author), style = MaterialTheme.typography.bodyMedium, color = Color.White)
    }
}

@Composable
private fun reviewerLine(r: Review): String? = r.reviewerLine ?: listOfNotNull(
    if (r.localGuide) stringResource(R.string.place_review_local_guide) else null,
    r.authorReviews?.let { pluralStringResource(R.plurals.place_review_count, it, it) },
).joinToString(" · ").ifEmpty { null }

/** Google's own words for the age; another site's date in the same form, in the phone's words. */
@Composable
private fun reviewAge(r: Review): String? {
    val day = remember(r.site, r.relativeTime) { if (r.site != null) ReviewOrder.dateOf(r.relativeTime) else null } ?: return r.relativeTime
    return remember(day) { reviewAgeParts(ReviewOrder.daysSince(day, System.currentTimeMillis())).let { (n, u) -> relativeAge(n, u) } }
}

/** [days] as one number and unit, as Google counts them: days, weeks to a month, months to a year. */
internal fun reviewAgeParts(days: Long): Pair<Int, String> = when {
    days < 7 -> days.toInt() to "day"
    days < 30 -> (days / 7).toInt() to "week"
    days < 365 -> (days / 30).toInt().coerceIn(1, 11) to "month"
    else -> (days / 365).toInt() to "year"
}

private fun relativeAge(n: Int, unit: String): String {
    val f = RelativeDateTimeFormatter.getInstance(Locale.getDefault())
    if (unit == "day" && n < 2) return f.format(
        if (n == 0) RelativeDateTimeFormatter.Direction.THIS else RelativeDateTimeFormatter.Direction.LAST, RelativeDateTimeFormatter.AbsoluteUnit.DAY,
    )
    val u = when (unit) {
        "day" -> RelativeDateTimeFormatter.RelativeUnit.DAYS
        "week" -> RelativeDateTimeFormatter.RelativeUnit.WEEKS
        "month" -> RelativeDateTimeFormatter.RelativeUnit.MONTHS
        else -> RelativeDateTimeFormatter.RelativeUnit.YEARS
    }
    return f.format(n.toDouble(), RelativeDateTimeFormatter.Direction.LAST, u)
}

@Composable
private fun CardMenu(review: Review, place: Place, ink: Color) {
    var open by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { open = true }, modifier = Modifier.dpadHighlight(CircleShape)) {
            Icon(Sym.MoreVert, stringResource(R.string.place_review_options), tint = ink, modifier = Modifier.size(20.dp))
        }
        ReviewMenu(open, review, place) { open = false }
    }
}

/** Share and Copy for one review. */
@Composable
internal fun ReviewMenu(open: Boolean, review: Review, place: Place, onDismiss: () -> Unit) {
    val context = LocalContext.current
    VelaMenu(expanded = open, onDismissRequest = onDismiss) {
        item(stringResource(R.string.place_share), SymOutlined.Share) {
            onDismiss()
            val head = listOfNotNull(review.author, "${review.rating}★".takeIf { review.rating > 0 }, place.name).joinToString(" · ")
            val link = (review.url ?: sharePlaceUrl(place)).takeIf { !HideExternalLinks.on.value }
            val send = Intent(Intent.ACTION_SEND).apply { type = "text/plain"; putExtra(Intent.EXTRA_TEXT, listOfNotNull(head, review.text, link).joinToString("\n\n")) }
            runCatching { context.startActivity(Intent.createChooser(send, null)) }
        }
        review.text?.let { body ->
            item(stringResource(R.string.place_review_copy), SymOutlined.ContentCopy) {
                onDismiss()
                runCatching { (context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText(review.author, body)) }
            }
        }
    }
}

/** Lines a text shows before "More". */
private const val SHORT_LINES = 3

/** A review's own page draws a text up to this long large. */
private const val PAGE_LARGE_MAX = 500

internal fun pageTextIsLarge(length: Int): Boolean = length <= PAGE_LARGE_MAX

/** The words (the search in bold), then the scores on one line and each other answer on its own, their names marked. */
internal fun reviewWords(words: String?, query: String, answers: List<VisitAnswer>, join: (List<String>) -> String): AnnotatedString = buildAnnotatedString {
    if (words != null) append(emphasize(words, query))
    fun answer(name: String, value: String) {
        withStyle(SpanStyle(fontWeight = FontWeight.Medium)) { append(name) }
        append(": $value")
    }
    fun line() { if (length > 0) append("\n") }
    val (scores, others) = answers.partition { it.score != null }
    if (scores.isNotEmpty()) line()
    scores.forEachIndexed { i, a -> if (i > 0) append(" | "); answer(a.name, a.score.toString()) }
    others.forEach { line(); answer(it.name, join(it.values)) }
}

/** A text, or its translation with the way back to the original: [original] is null when nothing was translated. On a card
 *  the [answers] about the visit run on after the words and are cut with them. [onMore] opens the whole review, and is told
 *  whether the original was showing; without it "More" unfolds the text in place. */
@Composable
private fun Words(
    text: String?, original: String?, language: String?, query: String, ink: Color, fine: Color, modifier: Modifier = Modifier,
    answers: List<VisitAnswer> = emptyList(), page: Boolean = false, startOriginal: Boolean = false, startWhole: Boolean = false, onMore: ((Boolean) -> Unit)? = null,
) {
    var showOriginal by remember(text) { mutableStateOf(startOriginal) }
    val motion = PageTransitions.enabled.value
    val list = remember { android.icu.text.ListFormatter.getInstance() }
    @Composable
    fun Shown(so: Boolean) {
        val words = remember(text, original, so, query, answers) { reviewWords(if (so) original else text, query, answers) { list.format(it) } }
        if (page) Text(words, style = if (pageTextIsLarge(words.length)) ReviewLook.large else ReviewLook.body, color = ink)
        else Fold(words, ink, startWhole, onMore?.let { more -> { more(so) } })
    }
    Column(modifier) {
        if (original == null) Shown(false)
        else {
            Crossfade(showOriginal, animationSpec = tween(if (motion) 200 else 0), label = "reviewText") { Shown(it) }
            val action = when {
                showOriginal -> stringResource(R.string.place_review_see_translation)
                language != null -> stringResource(R.string.place_review_see_original_in, language)
                else -> stringResource(R.string.place_review_see_original)
            }
            Row(
                Modifier.height(40.dp).clip(RoundedCornerShape(4.dp)).dpadHighlight(RoundedCornerShape(4.dp)).clickable { showOriginal = !showOriginal },
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (!showOriginal) Text(stringResource(R.string.place_review_translated) + " · ", style = ReviewLook.small, color = fine)
                Text(action, style = ReviewLook.small, fontWeight = FontWeight.Medium, color = fine)
            }
        }
    }
}

/** The first lines of a text, and "More" when it is longer: it runs [onMore], or unfolds the text without one. */
@Composable
private fun Fold(text: AnnotatedString, ink: Color, whole: Boolean, onMore: (() -> Unit)?) {
    var open by remember(text) { mutableStateOf(whole) }
    var longer by remember(text) { mutableStateOf(false) }
    val more = rememberUpdatedState(onMore ?: { open = true })
    Column(if (PageTransitions.enabled.value) Modifier.animateContentSize() else Modifier) {
        Text(
            text, style = ReviewLook.body, color = ink,
            maxLines = if (open) Int.MAX_VALUE else SHORT_LINES, overflow = TextOverflow.Ellipsis,
            onTextLayout = { if (!open) longer = it.hasVisualOverflow },
            // A tap on the text is for touch only; "More" is where the keys go.
            modifier = if (longer && !open) Modifier.pointerInput(Unit) { detectTapGestures { more.value() } } else Modifier,
        )
        if (longer) Text(
            stringResource(if (open) R.string.place_review_less else R.string.place_review_more),
            style = ReviewLook.small, fontWeight = FontWeight.Medium, color = ink,
            modifier = Modifier.padding(top = 2.dp).clip(RoundedCornerShape(6.dp)).dpadHighlight(RoundedCornerShape(6.dp)).clickable { if (open) open = false else more.value() }.padding(2.dp),
        )
    }
}

/** Another site's text is a preview: the whole review is there. */
@Composable
private fun SiteLink(review: Review, fine: Color) {
    val context = LocalContext.current
    Row(
        Modifier.padding(top = 4.dp).clip(RoundedCornerShape(4.dp)).dpadHighlight(RoundedCornerShape(4.dp))
            .clickable { runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(review.url))) } }.padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(stringResource(R.string.place_site_review_open, review.site.orEmpty()), style = ReviewLook.small, fontWeight = FontWeight.Medium, color = fine)
        Spacer(Modifier.width(4.dp))
        Icon(Sym.OpenInNew, null, tint = fine, modifier = Modifier.size(13.dp))
    }
}

/** The business's reply, behind a bar. */
@Composable
private fun OwnerReply(reply: String, review: Review, place: Place, query: String, ink: Color, fine: Color, dark: Boolean, whole: Boolean = false) {
    Row(Modifier.fillMaxWidth().padding(top = 14.dp, start = 4.dp).height(IntrinsicSize.Min)) {
        Box(Modifier.width(2.dp).fillMaxHeight().background(ReviewLook.line(dark)))
        Column(Modifier.weight(1f).padding(start = 14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                OwnerAvatar(place.logoUrl, dark, app.vela.ui.SheetPalette.bg(dark))
                Column(Modifier.weight(1f).padding(start = 10.dp)) {
                    Text(
                        if (place.name.isBlank()) stringResource(R.string.place_review_owner_response) else stringResource(R.string.place_review_owner_name, place.name),
                        style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium, color = ink, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                    review.ownerResponseTime?.let { Text(it, style = ReviewLook.small, color = fine) }
                }
            }
            // On the review's own page the reply is whole too.
            Words(reply, review.ownerResponseOriginal, review.ownerResponseLanguage, query, ink, fine, Modifier.padding(top = 6.dp), startWhole = whole)
        }
    }
}

/** The "+N" over the fourth picture: how many are not seen whole, that one included. */
internal fun hiddenPhotos(count: Int): Int? = if (count > 4) count - 3 else null

/** One or two pictures side by side, from three on a square of four. */
@Composable
private fun Photos(photos: List<String>, dim: Color, modifier: Modifier, onTap: (Int) -> Unit) {
    val shown = minOf(photos.size, 4)
    val rows = if (shown <= 2) listOf(0 until shown) else listOf(0 until 2, 2 until shown)
    Column(modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)), verticalArrangement = Arrangement.spacedBy(3.dp)) {
        rows.forEach { range ->
            Row(horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                for (i in range) {
                    val cd = stringResource(R.string.place_photo_number, i + 1)
                    Box(
                        Modifier.weight(1f).height(if (shown <= 2) 190.dp else 115.dp).background(dim.copy(alpha = 0.12f)).dpadHighlight(RoundedCornerShape(4.dp))
                            .semantics { contentDescription = cd }.clickable { onTap(i) },
                    ) {
                        OnScreenAsyncImage(model = photos[i], contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.matchParentSize())
                        if (i == 3) hiddenPhotos(photos.size)?.let {
                            Box(Modifier.matchParentSize().background(Color.Black.copy(alpha = 0.45f)), contentAlignment = Alignment.Center) {
                                Text("+$it", style = MaterialTheme.typography.titleLarge, color = Color.White)
                            }
                        }
                    }
                }
            }
        }
    }
}

/** [text] with every [query] in it in bold. */
internal fun emphasize(text: String, query: String): AnnotatedString = buildAnnotatedString {
    var i = 0
    while (query.isNotBlank()) {
        val at = text.indexOf(query, i, ignoreCase = true)
        if (at < 0) break
        append(text.substring(i, at))
        withStyle(SpanStyle(fontWeight = FontWeight.Bold)) { append(text.substring(at, at + query.length)) }
        i = at + query.length
    }
    append(text.substring(i))
}
