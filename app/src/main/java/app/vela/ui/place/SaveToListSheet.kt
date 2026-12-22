package app.vela.ui.place

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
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
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.vela.R
import app.vela.core.model.PlaceList
import app.vela.ui.dpadFieldEscape
import app.vela.ui.dpadHighlight
import app.vela.ui.icons.Sym
import app.vela.ui.map.listIcon
import app.vela.ui.rememberDpadAutoFocus

/** The lists in the save sheet's order: the default ones, then the user's own. */
internal fun saveSheetOrder(lists: List<PlaceList>): List<PlaceList> =
    lists.filter { it.id in PlaceList.DEFAULT_IDS }.sortedBy { PlaceList.DEFAULT_IDS.indexOf(it.id) } + lists.filter { it.id !in PlaceList.DEFAULT_IDS }

/**
 * "Save to list": the default lists (Favorites, Want to go, Travel plans), Starred places (the star, when
 * [starred] is given), then the user's own, each with its icon, how many places it has and a checkbox; a new
 * list; and one note for the place, kept in every list it is in. The search page's menu uses it too, without the
 * star and the note.
 */
@Composable
internal fun SaveToListSheet(
    lists: List<PlaceList>,
    containingIds: Set<String>,
    onToggle: (listId: String, add: Boolean) -> Unit,
    onCreateWith: (name: String) -> Unit,
    onDismiss: () -> Unit,
    starred: Boolean? = null,
    starredCount: Int = 0,
    onToggleStarred: () -> Unit = {},
    note: String? = null,
    onNote: ((String?) -> Unit)? = null,
) {
    var creating by remember { mutableStateOf(false) }
    var newName by remember { mutableStateOf("") }
    var noteText by remember { mutableStateOf(note.orEmpty()) }
    val ordered = saveSheetOrder(lists)
    val focus = rememberDpadAutoFocus()
    // Every way out keeps the note: Done, a tap outside and Back.
    val done = {
        if (onNote != null && containingIds.isNotEmpty() && noteText.trim() != note.orEmpty().trim()) onNote(noteText.trim().ifBlank { null })
        onDismiss()
    }
    androidx.compose.ui.window.Dialog(onDismissRequest = done) {
        Surface(shape = RoundedCornerShape(20.dp), color = MaterialTheme.colorScheme.surface) {
            Column(Modifier.padding(vertical = 12.dp).widthIn(max = 420.dp)) {
                Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(R.string.place_save_to_list), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                    TextButton(onClick = done, modifier = Modifier.dpadHighlight(CircleShape).focusRequester(focus)) {
                        Text(stringResource(R.string.place_save_done), fontWeight = FontWeight.SemiBold)
                    }
                }
                LazyColumn(Modifier.weight(1f, fill = false).heightIn(max = 420.dp)) {
                    item(key = "new") {
                        if (creating) {
                            Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                                OutlinedTextField(
                                    value = newName, onValueChange = { newName = it },
                                    label = { Text(stringResource(R.string.list_name_label)) }, singleLine = true,
                                    modifier = Modifier.weight(1f).dpadFieldEscape(),
                                )
                                Spacer(Modifier.width(8.dp))
                                Button(onClick = { onCreateWith(newName.trim()); newName = ""; creating = false }, enabled = newName.isNotBlank()) {
                                    Text(stringResource(R.string.list_save))
                                }
                            }
                        } else {
                            SaveListRow(
                                icon = {
                                    Box(Modifier.size(40.dp).border(1.dp, MaterialTheme.colorScheme.outline, CircleShape), contentAlignment = Alignment.Center) {
                                        Icon(Sym.Add, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(22.dp))
                                    }
                                },
                                title = stringResource(R.string.list_new), subtitle = null, checked = null,
                            ) { creating = true }
                        }
                    }
                    val defaults = ordered.takeWhile { it.id in PlaceList.DEFAULT_IDS }
                    items(defaults, key = { it.id }) { ListRow(it, it.id in containingIds, onToggle) }
                    if (starred != null) item(key = "starred") {
                        SaveListRow(
                            icon = { ListBadge("star", 0xFFF9AB00) }, title = stringResource(R.string.list_starred),
                            subtitle = pluralStringResource(R.plurals.list_place_count, starredCount, starredCount), checked = starred,
                        ) { onToggleStarred() }
                    }
                    items(ordered.drop(defaults.size), key = { it.id }) { ListRow(it, it.id in containingIds, onToggle) }
                }
                if (onNote != null) {
                    OutlinedTextField(
                        value = noteText, onValueChange = { noteText = it }, enabled = containingIds.isNotEmpty(),
                        placeholder = { Text(stringResource(R.string.place_save_note)) },
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp).dpadFieldEscape(),
                    )
                }
            }
        }
    }
}

@Composable
private fun ListRow(list: PlaceList, checked: Boolean, onToggle: (String, Boolean) -> Unit) {
    SaveListRow(
        icon = { ListBadge(list.icon, list.color) }, title = list.name,
        subtitle = pluralStringResource(R.plurals.list_place_count, list.places.size, list.places.size), checked = checked,
    ) { onToggle(list.id, !checked) }
}

/** A list's icon (or emoji) on a disc of its color. */
@Composable
private fun ListBadge(icon: String, color: Long) {
    if (icon.startsWith("emoji:")) {
        Box(Modifier.size(40.dp).background(Color.White, CircleShape), contentAlignment = Alignment.Center) {
            Text(icon.removePrefix("emoji:"), fontSize = 20.sp)
        }
    } else {
        Box(Modifier.size(40.dp).background(Color(color), CircleShape), contentAlignment = Alignment.Center) {
            Icon(listIcon(icon), null, tint = Color.White, modifier = Modifier.size(22.dp))
        }
    }
}

@Composable
private fun SaveListRow(icon: @Composable () -> Unit, title: String, subtitle: String?, checked: Boolean?, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().dpadHighlight(RoundedCornerShape(8.dp)).clickable(onClick = onClick).padding(horizontal = 20.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        icon()
        Spacer(Modifier.width(16.dp))
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (subtitle != null) Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (checked != null) Checkbox(checked = checked, onCheckedChange = { onClick() })
    }
}
