package app.vela.ui.search

import app.vela.ui.icons.Sym
import app.vela.ui.icons.SymOutlined

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
// D-pad-only operation (docs/dpad.md) — one import block so upstream merges stay clean.
import androidx.compose.foundation.clickable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.shape.RoundedCornerShape as DpadRoundedCornerShape
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import app.vela.ui.dpadHighlight
import app.vela.ui.map.coversMap
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.res.stringResource
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import app.vela.R

/** The bar's height. The layers button and the compass hang under it when the chips are gone
 *  (`TopButtons`). */
internal val SEARCH_BAR_HEIGHT = 52.dp

/** The bar's fill on the search page. */
private val SEARCH_PAGE_PILL_LIGHT = androidx.compose.ui.graphics.Color(0xFFF2F2F2)
private val SEARCH_PAGE_PILL_DARK = androidx.compose.ui.graphics.Color(0xFF303030)

/** How far the bar moves toward its ink color while it is pressed. */
private const val PRESSED_TINT = 0.16f

/** How long a tap's keyboard waits after the field takes focus: the search page's own fade. */
private const val SEARCH_KEYBOARD_DELAY_MS = 330L

@Composable
fun SearchBar(
    query: String,
    searching: Boolean,
    onQueryChange: (String) -> Unit,
    /** Bumped whenever [query] was set from outside the keyboard (fill-in arrow, voice): the cursor moves to the end. */
    fillTick: Int = 0,
    /** A new value puts the cursor in the field: a search found nothing and its text wants changing. */
    focusAsk: String? = null,
    onSearch: () -> Unit,
    onOpenSettings: () -> Unit,
    onClear: () -> Unit = {},
    onFocusChange: (Boolean) -> Unit = {},
    onBack: (() -> Unit)? = null,
    offline: Boolean = false,
    /** Tapping the offline marker re-checks the connection (user 2026-10-03). */
    onOfflineTap: (() -> Unit)? = null,
    dpadMode: Boolean = false,
    // Voice search: shown only when there's a way to service it (a voice-input app, and later an
    // on-device model). Null = no mic. Sits at the right when the field is empty, Google-style.
    onMic: (() -> Unit)? = null,
    /** Opens Your lists. Null hides the button (issue #290 moved it here from the chip row). */
    onOpenLists: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    // D-pad (docs/dpad.md): mere focus traversal must NOT fall into the text field (its
    // focus opens the full-screen search overlay — a trap when you're just walking the
    // chrome). In dpadMode the whole bar is ONE focus stop; pressing OK "arms" the field
    // and focuses it. We deliberately do NOT raise the soft IME: on a keypad device the
    // user types on hardware keys (which reach the focused field directly), and a shown
    // soft IME holds an active InputConnection that SWALLOWS the BACK key — reproduced
    // on-device as the "can't get out of search" trap. Hiding it lets BACK reach the app
    // and close the overlay in one press.
    var fieldArmed by remember { mutableStateOf(false) }
    // Android 8.x (API 26 and 27) hands focus to the first focusable view when the window opens and
    // whenever focus is cleared, in touch mode too, and on the map this field is the only one: every
    // way out of search refocused it, so search could not be closed (#744, #956). There a tap arms
    // the field first, as a D-pad OK does, and it cannot take focus until then.
    val armFirst = dpadMode || android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.P
    val fieldFocus = remember { FocusRequester() }
    // A new ask while the bar is up; one that was there as it came up was answered before.
    val asked = remember { arrayOf(focusAsk) }
    LaunchedEffect(focusAsk) {
        if (focusAsk != null && focusAsk != asked[0]) runCatching { fieldFocus.requestFocus() }
        asked[0] = focusAsk
    }
    val keyboard = LocalSoftwareKeyboardController.current
    val focusManager = LocalFocusManager.current
    val inputMode = LocalInputModeManager.current
    // The search page is open: the bar is a flat pill on it, and the clear button and the mic are its only buttons
    // besides Your lists. Settings is one step back, on the map's bar.
    val onPage = onBack != null
    LaunchedEffect(fieldArmed) {
        if (fieldArmed) {
            runCatching { fieldFocus.requestFocus() }
            // Show/hide the soft keyboard by HOW the field was armed, not the static device type.
            // On a hybrid touch+keypad phone (e.g. Qin F21) dpadMode is always true, so keying off
            // it hid the keyboard even when the user TAPPED the bar — they couldn't type by touch
            // (alltechdev tester report 2026-07-08). Keying off the live input mode shows the
            // keyboard for a touch tap and hides it for a D-pad OK, which is what each wants.
            // The touch keyboard waits for the page's fade ([SEARCH_KEYBOARD_DELAY_MS]): the platform raises it in the
            // middle of the fade, which drops frames there.
            if (inputMode.inputMode == InputMode.Keyboard) keyboard?.hide()
            else {
                if (app.vela.ui.PageTransitions.enabled.value) { keyboard?.hide(); delay(SEARCH_KEYBOARD_DELAY_MS) }
                keyboard?.show()
            }
        }
    }
    // Match the darker tone of the category chips (elevated chips sit on
    // surfaceContainerLow; the default Card uses the lightest surface) so the
    // search box and the chips read as one set.
    // D-pad: the "arm the field" clickable goes on the TEXT REGION only (below), NOT the
    // whole Card — a card-level clickable made the entire bar ONE focus stop and swallowed
    // the Settings gear inside it (the gear became unreachable by D-pad; measured on-device).
    // Light theme: a WHITE bar with a real shadow and a hairline border, the way Google's sits
    // on its near-white map. surfaceContainerLow on the light land color was almost the same
    // tone as the map, so the bar dissolved into it (issue #351). Dark keeps the flat tone: a
    // shadow reads as a smear on a dark map.
    val dark = app.vela.ui.theme.isAppInDarkTheme()
    // The field opens the page when the finger lifts. The bar answers when it lands, with a tint.
    val fieldPress = remember { MutableInteractionSource() }
    val pressed by fieldPress.collectIsPressedAsState()
    // One size with the page open and closed, so the text does not jump. The offline marker needs the room.
    val barText = MaterialTheme.typography.bodyLarge.let {
        if (offline && query.isEmpty() && !onPage) it else it.copy(fontSize = 20.sp, lineHeight = 24.sp)
    }
    Card(
        modifier.coversMap(withOthersOnly = true).fillMaxWidth(),
        shape = RoundedCornerShape(28.dp),
        colors = CardDefaults.cardColors(
            containerColor = when {
                onPage -> if (dark) SEARCH_PAGE_PILL_DARK else SEARCH_PAGE_PILL_LIGHT
                dark -> MaterialTheme.colorScheme.surfaceContainerLow
                else -> MaterialTheme.colorScheme.surfaceContainerLowest
            }.let { if (pressed && !onPage) lerp(it, MaterialTheme.colorScheme.onSurface, PRESSED_TINT) else it },
        ),
        elevation = CardDefaults.cardElevation(defaultElevation = if (dark || onPage) 0.dp else 6.dp),
        border = if (dark || onPage) null else androidx.compose.foundation.BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f)),
    ) {
        Row(
            Modifier.fillMaxWidth().height(SEARCH_BAR_HEIGHT).padding(horizontal = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // A back arrow while the full-screen search page is open, else the
            // search glyph.
            if (onBack != null) {
                IconButton(onClick = onBack, modifier = Modifier.size(40.dp)) {
                    Icon(
                        Sym.ArrowBack,
                        contentDescription = stringResource(R.string.search_close_cd),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            } else {
                Icon(
                    Sym.Search,
                    contentDescription = null,
                    modifier = Modifier.padding(start = 6.dp, end = 4.dp),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            // Placeholder and input share one centered Box so they line up exactly.
            // In dpadMode this text region is the "arm the field" focus stop (OK arms +
            // focuses the field); the gear / clear / back stay independently focusable.
            Box(
                Modifier
                    .weight(1f)
                    .padding(horizontal = 4.dp)
                    .then(
                        if (dpadMode) {
                            Modifier
                                .dpadHighlight(DpadRoundedCornerShape(20.dp))
                                .clickable { fieldArmed = true }
                                // Inset the text INSIDE the focus ring - with none, the first
                                // letter started at the Box edge and the 2dp ring stroke drew
                                // straight through it (keypad phones see this on every search).
                                .padding(horizontal = 10.dp)
                        } else if (armFirst) {
                            // Touch on Android 8.x: the tap arms the field (see [armFirst]). No
                            // inset, so the bar looks as it does everywhere else; the ring shows
                            // only if keys are used later.
                            Modifier.dpadHighlight(DpadRoundedCornerShape(20.dp)).clickable(
                                interactionSource = remember { androidx.compose.foundation.interaction.MutableInteractionSource() },
                                indication = null,
                            ) { fieldArmed = true }
                        } else {
                            Modifier
                        },
                    ),
                contentAlignment = Alignment.CenterStart,
            ) {
                if (query.isEmpty()) {
                    Text(
                        stringResource(R.string.search_placeholder),
                        style = barText,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                // The TEXT stays controlled by [query] (the shown value is always the caller's;
                // the field keeps only the selection), so a frame where the view model's echo has
                // not landed yet cannot wipe what was just typed. The cursor jumps to the END only
                // on [fillTick]: a suggestion's fill-in arrow or voice input set the text from
                // outside, and typing continues after it rather than in the middle (2026-09-22).
                var field by remember { mutableStateOf(TextFieldValue(query, TextRange(query.length))) }
                LaunchedEffect(fillTick) {
                    if (fillTick > 0) field = TextFieldValue(query, TextRange(query.length))
                }
                BasicTextField(
                    value = field.copy(text = query, selection = field.selection.let {
                        // A shorter outside text (the X clearing it) must not leave the cursor past the end.
                        TextRange(it.start.coerceIn(0, query.length), it.end.coerceIn(0, query.length))
                    }),
                    onValueChange = { v ->
                        field = v
                        if (v.text != query) onQueryChange(v.text)
                    },
                    // Until armed in dpadMode the field is DISABLED, so it doesn't swallow a TOUCH tap
                    // (a live but unfocusable field ate the tap and did nothing — the "can't tap the
                    // search bar" bug on hybrid touch+keypad phones, Qin F21). Disabled lets the tap
                    // reach the Box's arm-clickable, which arms it; the field stays MOUNTED (only the
                    // enabled flag flips), so arming focuses it cleanly with no remount race.
                    enabled = !armFirst || fieldArmed,
                    singleLine = true,
                    textStyle = barText.copy(color = MaterialTheme.colorScheme.onSurface),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = { onSearch() }),
                    interactionSource = fieldPress,
                    cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                    modifier = Modifier
                        .fillMaxWidth()
                        .focusRequester(fieldFocus)
                        // Unfocusable until armed in dpadMode and on Android 8.x; untouched otherwise.
                        .focusProperties { canFocus = !armFirst || fieldArmed }
                        // Deterministic escape (docs/dpad.md): catch BACK on the focused
                        // field via onPreviewKeyEvent (root→leaf) + KeyDown, so it fires
                        // BEFORE BasicTextField's built-in "BACK clears focus" — which
                        // otherwise blurred the field on the down event and left the KeyUp
                        // with nothing focused, taking a 3rd press to escape (measured).
                        // With the IME up, its window still eats the first BACK to hide
                        // itself; the next BACK reaches here and closes — platform-standard
                        // two-press behavior, now deterministic.
                        .onPreviewKeyEvent { ev ->
                            when {
                                // BACK/ESC closes the overlay (see comment above).
                                dpadMode && onBack != null &&
                                    (ev.key == Key.Back || ev.key == Key.Escape) -> {
                                    if (ev.type == KeyEventType.KeyDown) onBack()
                                    true
                                }
                                // DOWN moves focus OUT of the field into the entry rows /
                                // suggestions below. A single-line BasicTextField otherwise
                                // swallows DOWN (cursor move), trapping focus on the field so
                                // the Home/Work/recent/suggestion rows were unreachable by
                                // D-pad (measured). Explicitly hand focus downward instead.
                                dpadMode && ev.key == Key.DirectionDown -> {
                                    if (ev.type == KeyEventType.KeyDown) {
                                        focusManager.moveFocus(FocusDirection.Down)
                                    }
                                    true
                                }
                                else -> false
                            }
                        }
                        .onFocusChanged {
                            // A focused field is an armed one, however it got its focus. A tap
                            // focuses it with no arming, and the first key typed on a physical
                            // keyboard then turns dpadMode on: unarmed, the field was disabled
                            // under the cursor, focus fell to the back arrow and the rest of
                            // the word was lost.
                            fieldArmed = it.isFocused
                            onFocusChange(it.isFocused)
                        },
                )
            }
            if (query.isNotEmpty()) {
                IconButton(onClick = onClear, modifier = Modifier.size(40.dp)) {
                    Icon(
                        if (onPage) SymOutlined.Cancel else Sym.Close,
                        contentDescription = stringResource(R.string.search_clear_cd),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            // Quiet offline indicator: a grayed globe-with-a-slash + "Offline", shown when there's no
            // connection (replaces the old banner). Hidden while typing so it doesn't crowd the clear "X";
            // with text left in the bar, MapScreen's OfflineQueryChip stands in under the chips.
            if (offline && query.isEmpty() && onBack == null) {
                val recheckLabel = stringResource(R.string.search_offline_recheck)
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .then(if (onOfflineTap != null) Modifier.dpadHighlight(CircleShape).clip(CircleShape)
                            .clickable(onClickLabel = recheckLabel) { onOfflineTap() } else Modifier)
                        .padding(horizontal = 4.dp, vertical = 6.dp),
                ) {
                    Icon(
                        Sym.PublicOff,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f),
                    )
                    Spacer(Modifier.width(4.dp))
                    Text(
                        stringResource(R.string.search_offline),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f),
                        modifier = Modifier.padding(end = 4.dp),
                    )
                }
            }
            // Your lists, moved here from the head of the category-chip row (issue #290): there it
            // sat on the far left competing with the quick-category chips, which is a different
            // kind of thing. Only on the bare map (onOpenLists != null) and only with the field
            // empty, so it never crowds the clear button while typing.
            if (onOpenLists != null && query.isEmpty()) {
                IconButton(onClick = onOpenLists, modifier = Modifier.size(40.dp)) {
                    Icon(
                        SymOutlined.Bookmarks,
                        contentDescription = stringResource(R.string.mapscreen_section_lists),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            // Voice search mic: only with the field empty (the clear "X" owns the typing state,
            // Google-style) and only when something can service it (onMic != null). Sits just
            // before the settings gear.
            if (onMic != null && query.isEmpty()) {
                IconButton(onClick = onMic, modifier = Modifier.size(40.dp)) {
                    Icon(
                        if (onPage) Sym.Mic else SymOutlined.Mic,
                        contentDescription = stringResource(R.string.search_voice_cd),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            // The spinner sits beside the gear, never in its place: a search that cannot finish
            // (no connection, a blocked host) left no way into Settings (issue #1153).
            if (searching) {
                // padding BEFORE size: sizing the indicator itself keeps it a true circle. The old
                // `.size(22.dp).padding(end=10.dp)` squeezed the arc into a 12x22 box, so it drew
                // as an ellipse and looked like it was spinning off-axis (user report).
                CircularProgressIndicator(Modifier.padding(horizontal = 6.dp).size(20.dp), strokeWidth = 2.dp)
            }
            if (!onPage || searching) IconButton(onClick = onOpenSettings) {
                // Explicit soft ink: this row is not a Surface, so an untinted Icon fell
                // back to LocalContentColor's BLACK and the gear read darker than the mic
                // beside it (user 2026-07-11). Glyphs wear onSurfaceVariant, text keeps ink.
                Icon(
                    SymOutlined.Settings,
                    contentDescription = stringResource(R.string.search_settings_cd),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}
