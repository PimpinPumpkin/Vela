package app.vela.ui.map

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.Dp
import app.vela.core.model.Place
import app.vela.ui.PageTransitions

/** How much the map beside the landscape panel is darkened, and the length of that fade. */
private const val PANEL_DIM = 0.55f
private const val PANEL_DIM_MS = 150

/**
 * The search page as MapScreen draws it: full screen in portrait, fading over the map ([SearchPageFade]), and in
 * landscape a panel at the start as wide as the place panel, with the map beside it dimmed.
 */
@Stable
internal class SearchPage(val fade: SearchPageFade) {
    var open by mutableStateOf(false)
    /** The open page is the landscape panel. */
    var panel by mutableStateOf(false)
    var panelWidth by mutableStateOf(Dp.Unspecified)
    var background by mutableStateOf(Color.Unspecified)

    /** The list is still fading out after the page closed. */
    val listUp: Boolean get() = !panel && fade.leaving.value

    /** The rows run from edge to edge and the bar holds its own margin. */
    val edgeToEdge: Boolean get() = open || listUp
}

@Composable
internal fun rememberSearchPage(open: Boolean, landscape: Boolean, panelWidth: Dp, background: Color): SearchPage {
    val panel = open && landscape
    val fade = rememberSearchPageFade(open && !panel)
    val page = remember { SearchPage(fade) }
    page.open = open
    page.panel = panel
    page.panelWidth = panelWidth
    page.background = background
    return page
}

/** What the page draws under itself: its color while it fades away, or the dim beside the landscape panel, where a
 *  tap leaves the search as Back does. */
@Composable
internal fun SearchPageBehind(page: SearchPage, onLeave: () -> Unit) {
    if (!page.open) {
        Box(Modifier.fillMaxSize().drawBehind { val a = page.fade.bg.value; if (a > 0f) drawRect(page.background, alpha = a) })
    }
    val leave by rememberUpdatedState(onLeave)
    val ms = if (PageTransitions.enabled.value) PANEL_DIM_MS else 0
    AnimatedVisibility(page.panel, enter = fadeIn(tween(ms)), exit = fadeOut(tween(ms))) {
        Box(
            // dpad-ok: Back closes the search the same way, in MapScreen's BackHandler.
            Modifier.fillMaxSize().background(Color.Black.copy(alpha = PANEL_DIM))
                .pointerInput(Unit) { detectTapGestures { leave() } },
        )
    }
}

/** The open page's size and color. The panel ends above the keyboard, so its rows stay in view while typing. */
internal fun Modifier.searchPage(page: SearchPage): Modifier =
    if (page.panel) coversMap().width(page.panelWidth).fillMaxHeight().background(page.background).imePadding()
    else fillMaxSize().drawBehind { val a = page.fade.bg.value; if (a > 0f) drawRect(page.background, alpha = a) }

/** The list fades with the page, in the draw phase. */
internal fun Modifier.searchList(page: SearchPage): Modifier =
    if (page.panel) this else graphicsLayer { alpha = page.fade.content.value }

/** The rows for the typed text as the page shows them. */
internal class TypedRows(
    val query: String,
    val shown: Boolean,
    val suggestions: List<Place>,
    val localSuggestions: List<LocalSuggestion>,
    val querySuggestions: List<String>,
)

/** True once a place was opened or a search submitted since the page opened over [openedOn], so the page is on its
 *  way out. */
internal fun searchPicked(s: MapUiState, openedOn: String?): Boolean =
    s.searching || s.results.isNotEmpty() || (s.selected != null && s.selected.id != openedOn)

/** The rows a page on its way out shows: the ones [picked] from, else the [last] live ones while the text is still the
 *  one they were taken for, else the [live] ones. */
internal fun leavingRows(picked: TypedRows?, last: TypedRows?, live: TypedRows): TypedRows =
    picked ?: last?.takeIf { it.shown && it.query == live.query } ?: live

/** Holds the typed rows while the page fades out: a pick empties the lists at once, and the page would flash its
 *  Recent list on the way. [pick] is called with each pick. */
internal class TypedRowsHold {
    private var picked: TypedRows? = null
    private var last: TypedRows? = null
    private var live: TypedRows? = null

    fun pick() { picked = live }

    fun rows(state: MapUiState, leaving: Boolean): TypedRows {
        val now = TypedRows(state.query, SearchGates.typedRows(state), state.suggestions, state.localSuggestions, state.querySuggestions)
        if (leaving) return leavingRows(picked, last, now)
        picked = null
        live = now
        last = now
        return now
    }
}
