package app.vela.ui.place

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.vela.R
import app.vela.core.model.PlaceList
import app.vela.ui.SheetPalette
import app.vela.ui.dpadFieldEscape
import app.vela.ui.dpadHighlight
import app.vela.ui.icons.Sym
import app.vela.ui.icons.SymOutlined
import app.vela.ui.rememberDpadAutoFocus
import app.vela.ui.theme.isAppInDarkTheme

/** The gap between the status bar and the sheet's top. */
private const val PLACE_SHEET_FULL_GAP_DP = 8f

private fun saveTitle(dark: Boolean) = if (dark) Color.White else Color(0xFF202124)
private fun saveFine(dark: Boolean) = if (dark) Color(0xFF9AA0A6) else Color(0xFF70757A)
private fun saveChip(dark: Boolean) = if (dark) Color(0xFF303030) else Color(0xFFF2F2F2)

/** The sheet consumes a press on itself, so the window behind does not take it as a tap outside. */
private fun Modifier.absorbTouches(): Modifier = pointerInput(Unit) {
    awaitPointerEventScope {
        while (true) awaitPointerEvent().changes.forEach { if (it.pressed && !it.previousPressed) it.consume() }
    }
}

@Composable
private fun SaveHeaderCircle(icon: ImageVector, description: String, tint: Color, dark: Boolean, onClick: () -> Unit) {
    Box(Modifier.size(32.dp).clip(CircleShape).background(saveChip(dark)).dpadHighlight(CircleShape).clickable(onClick = onClick), contentAlignment = Alignment.Center) {
        Icon(icon, contentDescription = description, tint = tint, modifier = Modifier.size(20.dp))
    }
}

/** Ticks a list. A star that only stands in for the Save tap that opened the sheet then goes, its [icon] moved to the
 *  new entry first (the entry takes the place's name, which a quick-save shares). Returns whether a stand-in is left. */
internal fun tickList(standIn: Boolean, starred: Boolean, icon: String?, add: () -> Unit, setIcon: ((String?) -> Unit)?, unstar: () -> Unit): Boolean {
    add()
    if (!standIn || !starred || (icon != null && setIcon == null)) return standIn
    if (icon != null) setIcon?.invoke(icon)
    unstar()
    return false
}

/** What the owner made that Unsave would delete: [lists] ticked boxes (Starred places is one), a note, a name, an icon. */
internal data class UnsaveLoss(val lists: Int, val note: Boolean, val name: Boolean, val icon: Boolean) {
    val asks: Boolean get() = lists >= 2 || note || name || icon
}

internal fun unsaveLoss(
    quickSave: app.vela.core.model.SavedPlace?,
    starred: Boolean,
    inLists: Int,
    entries: List<app.vela.core.model.ListPlace>,
    typedNote: String,
    droppedPin: String,
) = UnsaveLoss(
    lists = inLists + if (starred) 1 else 0,
    note = typedNote.isNotBlank() || entries.any { !it.note.isNullOrBlank() },
    name = entries.any { ownName(it.id, it.name, droppedPin) } || (quickSave != null && ownName(quickSave.id, quickSave.name, droppedPin)),
    icon = quickSave?.icon != null || entries.any { it.icon != null },
)

/** Nothing stored marks a rename, so it is read from the id: a name the id was not made from. Imported pins carry the
 *  owner's names; ids of other sources do not say, and count as not renamed. */
internal fun ownName(id: String, name: String, droppedPin: String): Boolean = when {
    id.startsWith("g:") -> id.split(':').getOrNull(1) != name.hashCode().toString()
    id.startsWith("poi:") -> id.removePrefix("poi:") != name.hashCode().toString()
    id.startsWith("pin:") -> name != droppedPin && !(name.trim().firstOrNull()?.isDigit() == true) // an address reads as its house number first
    else -> id.startsWith("imp:")
}

/** Unsave goes at once, unless it would delete something: then the question to show is returned
 *  and nothing has changed, so dismissing it changes nothing. */
internal fun askOrUnsave(loss: UnsaveLoss, unsave: () -> Unit): UnsaveLoss? {
    if (loss.asks) return loss
    unsave()
    return null
}

/** The built-in lists first (Favorites, Travel plans, Want to go), then the owner's own in their order. */
internal fun chooserOrder(lists: List<PlaceList>): List<PlaceList> {
    val builtIn = listOf(
        PlaceList.FAVORITES,
        PlaceList.TRAVEL_PLANS,
        PlaceList.WANT_TO_GO,
    )
    return lists.filter { it.id in builtIn }.sortedBy { builtIn.indexOf(it.id) } + lists.filter { it.id !in builtIn }
}

/** The names the built-in lists are made with where the app has no translation. */
private val SEEDED_NAMES = mapOf(PlaceList.FAVORITES to "Favorites", PlaceList.WANT_TO_GO to "Want to go", PlaceList.TRAVEL_PLANS to "Travel plans")

/** A built-in list still under its first name reads as [translated]; a name the owner gave shows as typed. */
internal fun chooserName(id: String, name: String, translated: String?): String =
    if (translated != null && name == SEEDED_NAMES[id]) translated else name

/** A built-in list still wearing its seeded icon and color takes a lighter tint in dark; a color the owner chose stays.
 *  [listId] is null for Starred places. Nothing stored changes. */
internal fun chooserListColor(listId: String?, icon: String, color: Long, dark: Boolean): Long {
    if (!dark || (listId != null && listId !in PlaceList.DEFAULT_IDS)) return color
    return when (icon to color) {
        "favorite" to 0xFFD93025 -> 0xFFFF8BCB
        "luggage" to 0xFF1A73E8 -> 0xFF58B9CA
        "flag" to 0xFF1E8E3E -> 0xFF81C995
        "star" to 0xFFF9AB00 -> 0xFFFDD663
        else -> color
    }
}

/** The rows wear outline glyphs; the icon stays the list's own. */
private fun chooserGlyph(key: String): ImageVector = when (key) {
    "bookmark" -> Sym.BookmarkBorder
    "favorite" -> SymOutlined.Favorite
    "flag" -> Sym.Flag
    "luggage" -> Sym.Luggage
    "star" -> Sym.StarBorder
    else -> app.vela.ui.map.listIcon(key)
}

/** The pin styles offered beside the emoji picker. */
private val SAVE_PIN_EMOJI = listOf("☕️", "🛍️", "🍽️", "🍔", "🥰")

/** How much the map darkens behind the sheet. */
private const val SAVE_SHEET_DIM = 0.13f

@Composable
private fun saveType(size: androidx.compose.ui.unit.TextUnit, line: androidx.compose.ui.unit.TextUnit, weight: FontWeight = FontWeight.Normal) =
    MaterialTheme.typography.bodyLarge.copy(fontSize = size, lineHeight = line, fontWeight = weight, letterSpacing = 0.sp)

/** The "Place saved" sheet: the place's pin style, its note, every list with a checkbox
 *  (the built-in ones, Starred places = the quick-saves when [starred] is given, then the owner's own), Unsave and Done.
 *  Full height in its own window.
 *  internal so the search-suggestion overflow menu (MapScreen, issue #180) reuses it (no Starred row, note or Unsave). */
@Composable
internal fun SaveToListSheet(
    lists: List<PlaceList>,
    containingIds: Set<String>,
    onToggle: (listId: String, add: Boolean) -> Unit,
    onCreateWith: (name: String) -> Unit,
    onDismiss: () -> Unit,
    starred: Boolean? = null,
    onToggleStarred: () -> Unit = {},
    starredCount: Int = 0,
    note: String? = null,
    onNote: ((String?) -> Unit)? = null,
    /** This place's entries in the ticked lists, and its quick-save: the notes, names and icons Unsave would delete. */
    entries: List<app.vela.core.model.ListPlace> = emptyList(),
    quickSave: app.vela.core.model.SavedPlace? = null,
    /** The star was put there by the Save tap that opened this sheet. */
    standInStar: Boolean = false,
    /** Sets the place's own map icon (issue #629); without it the pin style row is left out. */
    onSetIcon: ((String?) -> Unit)? = null,
    onChooseIcon: () -> Unit = {},
) {
    var creating by remember { mutableStateOf(false) }
    var newName by remember { mutableStateOf("") }
    var noteText by remember { mutableStateOf(note.orEmpty()) }
    var noteHint by remember { mutableStateOf(false) }
    var pin by remember { mutableStateOf(entries.firstNotNullOfOrNull { it.icon } ?: quickSave?.icon) }
    var standIn by remember { mutableStateOf(standInStar) }
    var question by remember { mutableStateOf<UnsaveLoss?>(null) }
    val droppedPin = stringResource(R.string.mapvm_dropped_pin)
    val dark = isAppInDarkTheme()
    val ink = SheetPalette.ink(dark)
    val ordered = chooserOrder(lists)
    val defaultCount = ordered.count { it.id in PlaceList.DEFAULT_IDS }
    val saved = containingIds.isNotEmpty() || starred == true
    val canUnsave = saved && starred != null
    // Done, Close, outside and Back keep the typed note.
    val finish: () -> Unit = {
        if (onNote != null && noteText.trim() != note.orEmpty().trim() && containingIds.isNotEmpty()) onNote(noteText.trim().ifBlank { null })
        onDismiss()
    }
    // Out of every list and the quick-saves; the lists themselves stay.
    val unsave: () -> Unit = {
        containingIds.toList().forEach { onToggle(it, false) }
        if (starred == true) onToggleStarred()
        onDismiss()
    }
    val askUnsave: () -> Unit = {
        val typed = if (containingIds.isEmpty()) "" else noteText
        question = askOrUnsave(unsaveLoss(quickSave, starred == true, containingIds.size, entries, typed, droppedPin), unsave)
    }
    // A tick, or a new list (which ticks it), turns a stand-in star into that entry. A star the owner taps is theirs.
    val tick: (() -> Unit) -> Unit = { add -> standIn = tickList(standIn, starred == true, quickSave?.icon, add, onSetIcon, onToggleStarred) }
    val tapStar: () -> Unit = {
        standIn = false
        onToggleStarred()
    }
    val focus = rememberDpadAutoFocus()
    // Measured OUTSIDE the dialog: inside its own window the bar insets read zero.
    val view = androidx.compose.ui.platform.LocalView.current
    val density = androidx.compose.ui.platform.LocalDensity.current
    val insets = androidx.core.view.ViewCompat.getRootWindowInsets(view)
    val navBottom = with(density) { (insets?.getInsets(androidx.core.view.WindowInsetsCompat.Type.navigationBars())?.bottom ?: 0).toDp() }
    // Whatever it holds, the sheet's top is where the full place sheet's is, 8 dp under the status bar.
    val statusTop = insets?.getInsets(androidx.core.view.WindowInsetsCompat.Type.statusBars())?.top ?: 0
    val sheetH = (with(density) { (view.rootView.height - statusTop).toDp() } - PLACE_SHEET_FULL_GAP_DP.dp).coerceAtLeast(240.dp)
    androidx.compose.ui.window.Dialog(
        onDismissRequest = finish,
        properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        // The window itself sits at the bottom of the screen, as wide as it and as tall as the sheet:
        // a full-screen dialog window with the sheet aligned to its bottom hung 32 dp off the screen
        // (the window is laid out below the status bar at full height), cutting the sheet's bottom off.
        val dialogWindow = (androidx.compose.ui.platform.LocalView.current.parent as? androidx.compose.ui.window.DialogWindowProvider)?.window
        androidx.compose.runtime.SideEffect {
            dialogWindow?.setGravity(android.view.Gravity.BOTTOM)
            dialogWindow?.setLayout(android.view.ViewGroup.LayoutParams.MATCH_PARENT, android.view.ViewGroup.LayoutParams.WRAP_CONTENT)
            dialogWindow?.setDimAmount(SAVE_SHEET_DIM)
        }
        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.BottomCenter) {
            Surface(
                shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
                color = SheetPalette.bg(dark),
                contentColor = ink,
                modifier = Modifier.fillMaxWidth().widthIn(max = 600.dp).height(sheetH).absorbTouches(),
            ) {
                Column(Modifier.imePadding().padding(bottom = navBottom + 4.dp)) {
                    Box(Modifier.fillMaxWidth().padding(top = 8.dp), contentAlignment = Alignment.Center) {
                        Box(Modifier.size(40.dp, 4.dp).clip(RoundedCornerShape(2.dp)).background(if (dark) Color(0xFF5E5E5E) else Color(0xFFC7C7C7)))
                    }
                    Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            stringResource(if (saved) R.string.place_saved_title else R.string.place_save_to_list),
                            style = saveType(22.sp, 28.sp, FontWeight.Medium), color = ink, maxLines = 1, overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        if (canUnsave) {
                            SaveHeaderCircle(Sym.Bookmark, stringResource(R.string.place_unsave_all_cd), MaterialTheme.colorScheme.primary, dark, askUnsave)
                            Spacer(Modifier.width(24.dp))
                        }
                        SaveHeaderCircle(Sym.Close, stringResource(R.string.place_close), ink, dark, finish)
                    }
                    LazyColumn(Modifier.weight(1f)) {
                        val pinRow = onSetIcon != null && saved
                        if (onSetIcon != null && saved) item(key = "pin") {
                            Column(Modifier.padding(top = 16.dp, bottom = 13.6.dp)) {
                                Text(stringResource(R.string.place_pin_style), style = saveType(16.sp, 24.sp, FontWeight.Medium), color = ink, modifier = Modifier.padding(start = 20.dp))
                                Row(Modifier.padding(top = 8.dp).horizontalScroll(rememberScrollState()).padding(start = 9.7.dp)) {
                                    SAVE_PIN_EMOJI.forEach { emoji ->
                                        val key = "emoji:$emoji"
                                        PinStyleCircle(dark, selected = pin == key, filled = false, onClick = { pin = if (pin == key) null else key; onSetIcon(pin) }) {
                                            Text(emoji, fontSize = 20.sp)
                                        }
                                    }
                                    PinStyleCircle(dark, selected = false, filled = true, onClick = onChooseIcon) {
                                        Icon(SymOutlined.AddReaction, stringResource(R.string.place_emoji_picker_cd), tint = SheetPalette.dim(dark), modifier = Modifier.size(20.dp))
                                    }
                                }
                            }
                        }
                        if (onNote != null) item(key = "note") {
                            // A note is stored with a list entry: until the place is in one, the field says so when tapped.
                            val canNote = containingIds.isNotEmpty()
                            androidx.compose.material3.OutlinedTextField(
                                value = noteText, onValueChange = { noteText = it },
                                readOnly = !canNote,
                                placeholder = { Text(stringResource(if (!canNote && noteHint) R.string.place_note_needs_list else R.string.place_add_note), style = saveType(14.sp, 24.sp)) },
                                textStyle = saveType(14.sp, 24.sp),
                                shape = RoundedCornerShape(8.dp),
                                colors = androidx.compose.material3.OutlinedTextFieldDefaults.colors(
                                    unfocusedBorderColor = if (dark) Color(0xFF5E5E5E) else Color(0xFFC7C7C7),
                                    unfocusedPlaceholderColor = saveFine(dark),
                                    focusedPlaceholderColor = saveFine(dark),
                                ),
                                modifier = Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, top = if (pinRow) 0.dp else 16.dp)
                                    .onFocusChanged { if (it.isFocused) noteHint = true }.dpadFieldEscape(),
                            )
                        }
                        item(key = "addto") {
                            Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp, top = 8.dp).height(48.dp), verticalAlignment = Alignment.CenterVertically) {
                                Text(stringResource(R.string.place_add_to_list), style = saveType(16.sp, 24.sp, FontWeight.Medium), color = ink, modifier = Modifier.weight(1f))
                                TextButton(
                                    onClick = { creating = true },
                                    colors = androidx.compose.material3.ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.primary),
                                    modifier = Modifier.dpadHighlight(CircleShape),
                                ) {
                                    Icon(Sym.Add, null, Modifier.size(18.dp))
                                    Spacer(Modifier.width(8.dp))
                                    Text(stringResource(R.string.list_new_list), style = saveType(14.sp, 20.sp, FontWeight.Medium))
                                }
                            }
                        }
                        if (creating) item(key = "new") {
                            Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                                androidx.compose.material3.OutlinedTextField(
                                    value = newName, onValueChange = { newName = it },
                                    label = { Text(stringResource(R.string.list_name_label)) }, singleLine = true,
                                    shape = RoundedCornerShape(8.dp),
                                    modifier = Modifier.weight(1f),
                                )
                                Spacer(Modifier.width(8.dp))
                                Button(
                                    onClick = { if (newName.isNotBlank()) { tick { onCreateWith(newName.trim()) }; newName = ""; creating = false } },
                                    enabled = newName.isNotBlank(),
                                    colors = androidx.compose.material3.ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.primary, contentColor = MaterialTheme.colorScheme.onPrimary),
                                ) { Text(stringResource(R.string.list_save)) }
                            }
                        }
                        itemsIndexed(ordered, key = { _, l -> l.id }) { index, list ->
                          Column {
                            val checked = list.id in containingIds
                            val translated = when (list.id) {
                                PlaceList.FAVORITES -> stringResource(R.string.list_favorites)
                                PlaceList.WANT_TO_GO -> stringResource(R.string.list_want_to_go)
                                PlaceList.TRAVEL_PLANS -> stringResource(R.string.list_travel_plans)
                                else -> null
                            }
                            val name = chooserName(list.id, list.name, translated)
                            SaveListRow(list.icon, chooserListColor(list.id, list.icon, list.color, dark), name, list.places.size, checked, dark) { if (checked) onToggle(list.id, false) else tick { onToggle(list.id, true) } }
                            // Starred places (the quick-saves) after the last built-in list.
                            if (starred != null && index == defaultCount - 1) StarredRow(starred, starredCount, dark, tapStar)
                          }
                        }
                        if (starred != null && defaultCount == 0) item(key = "starred") { Box { StarredRow(starred, starredCount, dark, tapStar) } }
                    }
                    Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (canUnsave) {
                            Button(
                                onClick = askUnsave,
                                colors = androidx.compose.material3.ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.secondaryContainer, contentColor = MaterialTheme.colorScheme.onSecondaryContainer),
                                modifier = Modifier.weight(1f).dpadHighlight(CircleShape),
                            ) { Text(stringResource(R.string.place_unsave)) }
                        }
                        Button(
                            onClick = finish,
                            colors = androidx.compose.material3.ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.primary, contentColor = MaterialTheme.colorScheme.onPrimary),
                            modifier = Modifier.weight(1f).dpadHighlight(CircleShape).focusRequester(focus),
                        ) { Text(stringResource(R.string.place_save_done)) }
                    }
                }
            }
        }
        question?.let { loss ->
            val lines = listOfNotNull(
                if (loss.lists >= 2) pluralStringResource(R.plurals.place_unsave_lists, loss.lists, loss.lists) else null,
                if (loss.note) stringResource(R.string.place_unsave_note) else null,
                if (loss.name) stringResource(R.string.place_unsave_name) else null,
                if (loss.icon) stringResource(R.string.place_unsave_icon) else null,
            )
            app.vela.ui.VelaDialog(
                onDismissRequest = { question = null },
                title = stringResource(R.string.place_unsave),
                confirmText = stringResource(R.string.place_unsave),
                onConfirm = { question = null; unsave() },
                dismissText = stringResource(R.string.list_cancel),
                onDismiss = { question = null },
            ) { Text(lines.joinToString(" ")) }
        }
    }
}

/** One pin style disc: an emoji in a ringed disc, or the filled disc that opens the picker. */
@Composable
private fun PinStyleCircle(dark: Boolean, selected: Boolean, filled: Boolean, onClick: () -> Unit, content: @Composable () -> Unit) {
    val chip = saveChip(dark)
    Box(Modifier.size(63.4.dp), contentAlignment = Alignment.Center) {
        Box(
            Modifier.size(44.dp).clip(CircleShape)
                .then(if (filled) Modifier.background(chip) else Modifier.border(if (selected) 2.dp else 1.dp, if (selected) MaterialTheme.colorScheme.primary else chip, CircleShape))
                .dpadHighlight(CircleShape)
                .clickable(onClick = onClick),
            contentAlignment = Alignment.Center,
        ) {
            if (!filled) Box(Modifier.size(34.dp).background(chip, CircleShape))
            content()
        }
    }
}

@Composable
private fun StarredRow(starred: Boolean, count: Int, dark: Boolean, onToggle: () -> Unit) {
    SaveListRow("star", chooserListColor(null, "star", 0xFFF9AB00, dark), stringResource(R.string.list_starred), count, starred, dark, onToggle)
}

/** One list: its glyph (or emoji) in its color, name, count and checkbox, over a hairline. */
@Composable
private fun SaveListRow(icon: String, color: Long, title: String, count: Int, checked: Boolean, dark: Boolean, onClick: () -> Unit) {
    val fine = saveFine(dark)
    Column {
        Row(
            Modifier.fillMaxWidth().dpadHighlight(RoundedCornerShape(8.dp)).clickable(onClick = onClick).heightIn(min = 67.dp).padding(start = 20.dp, end = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(Modifier.size(24.dp), contentAlignment = Alignment.Center) {
                if (icon.startsWith("emoji:")) Text(icon.removePrefix("emoji:"), fontSize = 18.sp)
                else Icon(chooserGlyph(icon), null, tint = Color(color), modifier = Modifier.size(24.dp))
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(title, style = saveType(16.sp, 24.sp), color = saveTitle(dark), maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(stringResource(R.string.list_private_count, pluralStringResource(R.plurals.list_place_count, count, count)), style = saveType(12.sp, 19.sp), color = fine)
            }
            androidx.compose.material3.Checkbox(
                checked = checked, onCheckedChange = { onClick() }, modifier = Modifier.scale(0.9f),
                colors = androidx.compose.material3.CheckboxDefaults.colors(checkedColor = MaterialTheme.colorScheme.primary, checkmarkColor = MaterialTheme.colorScheme.onPrimary, uncheckedColor = fine),
            )
        }
        HorizontalDivider(thickness = 1.dp, color = if (dark) Color(0xFF5F6368) else Color(0xFFDADCE0))
    }
}
