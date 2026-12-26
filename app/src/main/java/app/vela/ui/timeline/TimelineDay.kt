package app.vela.ui.timeline

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.border
import androidx.compose.material3.Button
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerState
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SelectableDates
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
import androidx.compose.animation.Crossfade
import androidx.compose.animation.animateContentSize
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.vela.R
import app.vela.ui.AppLocale
import app.vela.ui.SheetPalette
import app.vela.ui.VelaDialog
import app.vela.ui.VelaMenu
import app.vela.ui.VelaMenuScope
import app.vela.ui.dpadHighlight
import app.vela.ui.icons.Sym
import app.vela.ui.item
import app.vela.ui.rememberDpadAutoFocus
import app.vela.ui.theme.isAppInDarkTheme
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset

/**
 * The Timeline screen chrome laid out like Google's: header with the backup cloud,
 * overflow and X circles, the five-tab strip with the selected tab's icon, the map chip, the
 * "< Today v" date row, expandable visit rows and the pencil button. The page in [TimelinePage]
 * owns the state; everything here is presentation.
 */

/** Material's cloud_upload (24 dp viewport); Vela's symbol set has the download cloud only. */
internal val CloudUploadIcon: ImageVector by lazy {
    ImageVector.Builder(
        name = "Timeline.CloudUpload", defaultWidth = 24.dp, defaultHeight = 24.dp,
        viewportWidth = 24f, viewportHeight = 24f,
    ).addPath(
        pathData = addPathNodes(
            "M19.35,10.04C18.67,6.59 15.64,4 12,4 9.11,4 6.6,5.64 5.35,8.04 2.34,8.36 0,10.91 0,14c0,3.31 2.69,6 6,6h13c2.76,0 5,-2.24 5,-5 0,-2.64 -2.05,-4.78 -4.65,-4.96zM14,13v4h-4v-4H7l5,-5 5,5h-3z",
        ),
        fill = SolidColor(Color.Black),
    ).build()
}

/** What the overflow menu can do; a null action hides its item. */
internal class TimelineMenuActions(
    val onAbout: () -> Unit,
    val onSettings: (() -> Unit)?,
    val onRefresh: () -> Unit,
    val onExport: (() -> Unit)?,
    val onDeleteDay: (() -> Unit)?,
    val onAutoDelete: () -> Unit,
    val onDeleteRange: (() -> Unit)?,
    val onDeleteAll: (() -> Unit)?,
)

@Composable
internal fun TimelineHeader(
    onBackup: () -> Unit,
    onClose: () -> Unit,
    actions: TimelineMenuActions,
    closeFocus: FocusRequester,
) {
    var open by remember { mutableStateOf(false) }
    val ink = timelineInk()
    Row(
        Modifier.fillMaxWidth().statusBarsPadding().padding(start = 16.dp, end = 12.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            stringResource(R.string.timeline_title), style = MaterialTheme.typography.headlineSmall,
            color = ink, maxLines = 1, modifier = Modifier.weight(1f),
        )
        HeaderCircle(CloudUploadIcon, stringResource(R.string.timeline_backup), ink, onBackup)
        Spacer(Modifier.width(8.dp))
        Box {
            HeaderCircle(Sym.MoreVert, stringResource(R.string.timeline_more), ink, onClick = { open = true })
            VelaMenu(expanded = open, onDismissRequest = { open = false }) {
                item(stringResource(R.string.timeline_about), Sym.Timeline) { open = false; actions.onAbout() }
                actions.onSettings?.let { f -> item(stringResource(R.string.timeline_location_privacy), Sym.Settings) { open = false; f() } }
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant, modifier = Modifier.padding(vertical = 4.dp))
                item(stringResource(R.string.timeline_refresh)) { open = false; actions.onRefresh() }
                actions.onDeleteDay?.let { f -> item(stringResource(R.string.timeline_delete_day)) { open = false; f() } }
                actions.onExport?.let { f -> item(stringResource(R.string.timeline_export_title)) { open = false; f() } }
                item(stringResource(R.string.timeline_auto_delete)) { open = false; actions.onAutoDelete() }
                actions.onDeleteRange?.let { f -> item(stringResource(R.string.timeline_delete_range)) { open = false; f() } }
                actions.onDeleteAll?.let { f -> item(stringResource(R.string.timeline_delete_all)) { open = false; f() } }
            }
        }
        Spacer(Modifier.width(8.dp))
        HeaderCircle(Sym.Close, stringResource(R.string.list_cancel), ink, onClose, Modifier.focusRequester(closeFocus))
    }
}

@Composable
private fun HeaderCircle(icon: ImageVector, description: String, ink: Color, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val dark = isAppInDarkTheme()
    Box(
        modifier.size(40.dp).clip(CircleShape).background(if (dark) SheetPalette.RowDark else SheetPalette.RowLight)
            .dpadHighlight(CircleShape).clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) { Icon(icon, contentDescription = description, tint = ink, modifier = Modifier.size(24.dp)) }
}

@Composable
internal fun timelineInk(): Color = if (isAppInDarkTheme()) SheetPalette.InkDark else SheetPalette.InkLight

@Composable
internal fun timelineDim(): Color = if (isAppInDarkTheme()) SheetPalette.DimDark else SheetPalette.DimLight

@Composable
internal fun timelineTeal(): Color = MaterialTheme.colorScheme.primary

/** The tab strip: Day, Trips, Insights, Places, Cities; the selected tab carries its icon and a teal underline. */
@Composable
internal fun TimelineTabRow(selected: Int, onSelect: (Int) -> Unit) {
    val teal = timelineTeal()
    val dim = timelineDim()
    val tabs = listOf(
        R.string.timeline_day to Sym.Event,
        R.string.timeline_trips to Sym.Luggage,
        R.string.timeline_insights to Sym.Timeline,
        R.string.timeline_places to Sym.Place,
        R.string.timeline_cities to Sym.Storefront,
    )
    Column(Modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 8.dp)) {
            tabs.forEachIndexed { i, (label, icon) ->
                val on = i == selected
                // IntrinsicSize.Max: the strip scrolls sideways, so the underline needs the tab's own width.
                Column(
                    Modifier.width(IntrinsicSize.Max).dpadHighlight(RoundedCornerShape(8.dp)).clickable { onSelect(i) },
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Row(Modifier.padding(horizontal = 14.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                        if (on) {
                            Icon(icon, null, tint = teal, modifier = Modifier.size(20.dp))
                            Spacer(Modifier.width(6.dp))
                        }
                        Text(
                            stringResource(label), style = MaterialTheme.typography.titleMedium, maxLines = 1,
                            fontWeight = if (on) FontWeight.SemiBold else FontWeight.Normal, color = if (on) teal else dim,
                        )
                    }
                    Box(Modifier.height(3.dp).fillMaxWidth().padding(horizontal = 6.dp).background(if (on) teal else Color.Transparent, RoundedCornerShape(topStart = 3.dp, topEnd = 3.dp)))
                }
            }
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
    }
}

/** The map's "Timeline is on" chip: a dark pill with the pin and the teal words. */
@Composable
internal fun TimelineMapChip(on: Boolean, onClick: (() -> Unit)?, modifier: Modifier = Modifier) {
    val dark = isAppInDarkTheme()
    Surface(
        shape = CircleShape, color = if (dark) Color(0xCC131314) else Color(0xE6FFFFFF), shadowElevation = 2.dp,
        modifier = modifier.dpadHighlight(CircleShape).let { if (onClick != null) it.clickable(onClick = onClick) else it },
    ) {
        Row(Modifier.padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Sym.Place, null, tint = timelineInk(), modifier = Modifier.size(22.dp))
            Spacer(Modifier.width(10.dp))
            Text(
                stringResource(if (on) R.string.place_visits_timeline_on else R.string.place_visits_timeline_off),
                style = MaterialTheme.typography.titleMedium, color = timelineTeal(), maxLines = 1,
            )
        }
    }
}

/** The pull handle at the top of the day panel. */
@Composable
internal fun PanelHandle() {
    Box(Modifier.fillMaxWidth().padding(top = 10.dp, bottom = 6.dp), contentAlignment = Alignment.Center) {
        Box(Modifier.width(36.dp).height(4.dp).background(timelineDim().copy(alpha = 0.5f), CircleShape))
    }
}

/** "< Today v": earlier day, the day with a caret (opens the date picker), later day when there is one. */
@Composable
internal fun DateRow(
    label: String,
    canEarlier: Boolean,
    canLater: Boolean,
    onEarlier: () -> Unit,
    onLater: () -> Unit,
    onPick: () -> Unit,
) {
    val ink = timelineInk()
    Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = onEarlier, enabled = canEarlier, modifier = Modifier.dpadHighlight(CircleShape)) {
            Icon(Sym.ChevronLeft, contentDescription = stringResource(R.string.timeline_earlier), tint = if (canEarlier) ink else timelineDim().copy(alpha = 0.4f))
        }
        Row(
            Modifier.weight(1f).dpadHighlight(RoundedCornerShape(8.dp)).clickable(onClick = onPick).padding(vertical = 10.dp),
            horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically,
        ) {
            Crossfade(label, label = "dayLabel") { l ->
                Text(l, style = MaterialTheme.typography.titleLarge, color = ink, maxLines = 1)
            }
            Icon(Sym.ArrowDropDown, contentDescription = stringResource(R.string.timeline_choose_day), tint = ink, modifier = Modifier.size(28.dp))
        }
        // Keeps the day centered when the later arrow is absent (today).
        if (canLater) {
            IconButton(onClick = onLater, modifier = Modifier.dpadHighlight(CircleShape)) {
                Icon(Sym.ChevronRight, contentDescription = stringResource(R.string.timeline_later), tint = ink)
            }
        } else Spacer(Modifier.size(48.dp))
    }
}

/** One action under an expanded row, or in its overflow menu. */
internal class RowAction(val label: String, val icon: ImageVector, val onClick: () -> Unit)

/**
 * One visit or trip row the way Google lays it out: a 32 dp circle, name, address, "Left at ..."
 * (or "Arrived at ..." for the stay in progress) and an overflow; a tap expands Edit / Remove /
 * See place details under the text.
 */
@Composable
internal fun TimelineRow(
    icon: ImageVector,
    fill: Color,
    glyph: Color,
    ring: Color? = null,
    dot: Boolean = false,
    title: String,
    address: String?,
    line: String,
    line2: String? = null,
    expanded: Boolean,
    actions: List<RowAction>,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val ink = timelineInk()
    val dim = timelineDim()
    var menu by remember { mutableStateOf(false) }
    Column(modifier.fillMaxWidth().animateContentSize()) {
        Row(
            Modifier.fillMaxWidth().dpadHighlight(RoundedCornerShape(8.dp)).clickable(onClick = onClick)
                .padding(start = 16.dp, end = 4.dp, top = 12.dp, bottom = if (expanded) 4.dp else 12.dp),
            verticalAlignment = Alignment.Top,
        ) {
            if (dot) {
                Box(Modifier.size(32.dp), contentAlignment = Alignment.Center) { Box(Modifier.size(14.dp).background(GAP_DOT_COLOR, CircleShape)) }
            } else {
                Box(
                    Modifier.size(32.dp).background(fill, CircleShape).let { if (ring != null) it.border(1.5.dp, ring, CircleShape) else it },
                    contentAlignment = Alignment.Center,
                ) { Icon(icon, null, tint = glyph, modifier = Modifier.size(18.dp)) }
            }
            Spacer(Modifier.width(16.dp))
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleMedium, color = ink, maxLines = if (expanded) 3 else 1, overflow = TextOverflow.Ellipsis)
                if (!address.isNullOrBlank()) {
                    Text(address, style = MaterialTheme.typography.bodyLarge, color = dim, maxLines = if (expanded) 3 else 1, overflow = TextOverflow.Ellipsis)
                }
                Text(line, style = MaterialTheme.typography.bodyLarge, color = dim, maxLines = 1)
                if (line2 != null) Text(line2, style = MaterialTheme.typography.bodyMedium, color = dim, maxLines = 1)
            }
            if (actions.isNotEmpty()) {
                Box {
                    IconButton(onClick = { menu = true }, modifier = Modifier.dpadHighlight(CircleShape)) {
                        Icon(Sym.MoreVert, contentDescription = stringResource(R.string.timeline_more), tint = ink)
                    }
                    VelaMenu(expanded = menu, onDismissRequest = { menu = false }) {
                        actions.forEach { a -> item(a.label, a.icon) { menu = false; a.onClick() } }
                    }
                }
            }
        }
        if (expanded && actions.isNotEmpty()) {
            Row(
                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(start = 64.dp, end = 16.dp, bottom = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                val dark = isAppInDarkTheme()
                val teal = timelineTeal()
                actions.forEach { a ->
                    Row(
                        Modifier.clip(CircleShape).background(if (dark) SheetPalette.RowDark else SheetPalette.RowLight)
                            .dpadHighlight(CircleShape).clickable(onClick = a.onClick).padding(horizontal = 14.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(a.icon, null, tint = teal, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(a.label, style = MaterialTheme.typography.labelLarge, color = teal, maxLines = 1)
                    }
                }
            }
        }
    }
}

private val GAP_DOT_COLOR = Color(0xFF7D8C93)

/** The "N visits" strip: a line above and below, centered pin and count (driving total first when trips exist). */
@Composable
internal fun SummaryRow(visitsText: String, driveText: String?) {
    val dim = timelineDim()
    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
    Row(Modifier.fillMaxWidth().padding(vertical = 12.dp), horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
        if (driveText != null) {
            Icon(Sym.DirectionsCar, null, tint = timelineInk(), modifier = Modifier.size(22.dp))
            Spacer(Modifier.width(10.dp))
            Text(driveText, style = MaterialTheme.typography.bodyLarge, color = dim)
            Spacer(Modifier.width(32.dp))
        }
        Icon(Sym.Place, null, tint = timelineInk(), modifier = Modifier.size(22.dp))
        Spacer(Modifier.width(10.dp))
        Text(visitsText, style = MaterialTheme.typography.bodyLarge, color = dim)
    }
    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
}

/** Date picker for the day row: a raw Dialog (D-pad rule), future days grayed out. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun TimelineDatePicker(day: LocalDate, today: LocalDate, onPick: (LocalDate) -> Unit, onDismiss: () -> Unit) {
    val dark = isAppInDarkTheme()
    val state = remember {
        DatePickerState(
            locale = AppLocale.calendarLocale(),
            initialSelectedDateMillis = day.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli(),
            selectableDates = object : SelectableDates {
                override fun isSelectableDate(utcTimeMillis: Long) =
                    utcTimeMillis <= today.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
                override fun isSelectableYear(year: Int) = year <= today.year
            },
        )
    }
    androidx.compose.ui.window.Dialog(
        onDismissRequest = onDismiss,
        properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false),
    ) {
        androidx.compose.foundation.layout.BoxWithConstraints {
            val tight = maxWidth < 392.dp
            Surface(
                shape = RoundedCornerShape(28.dp),
                color = if (dark) SheetPalette.Dark else SheetPalette.Light,
                modifier = Modifier.widthIn(max = 400.dp).padding(horizontal = if (tight) 0.dp else 8.dp),
            ) {
                Column(Modifier.padding(vertical = 16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    DatePicker(state = state, showModeToggle = false)
                    Row(Modifier.fillMaxWidth().padding(top = 6.dp, end = 6.dp), horizontalArrangement = Arrangement.End, verticalAlignment = Alignment.CenterVertically) {
                        val confirmFocus = rememberDpadAutoFocus()
                        TextButton(onClick = onDismiss, modifier = Modifier.dpadHighlight(CircleShape)) { Text(stringResource(android.R.string.cancel)) }
                        Spacer(Modifier.width(6.dp))
                        Button(
                            onClick = {
                                // selectedDateMillis is UTC midnight of the picked day: decode with UTC.
                                state.selectedDateMillis?.let { onPick(Instant.ofEpochMilli(it).atZone(ZoneOffset.UTC).toLocalDate()) }
                                onDismiss()
                            },
                            shape = CircleShape,
                            modifier = Modifier.focusRequester(confirmFocus).dpadHighlight(CircleShape),
                        ) { Text(stringResource(android.R.string.ok)) }
                    }
                }
            }
        }
    }
}

@Composable
internal fun TimelineAboutDialog(onDismiss: () -> Unit) {
    VelaDialog(
        onDismissRequest = onDismiss,
        title = stringResource(R.string.timeline_about),
        confirmText = stringResource(R.string.timeline_done),
        onConfirm = onDismiss,
        dismissText = stringResource(R.string.list_cancel),
        onDismiss = onDismiss,
    ) { Text(stringResource(R.string.timeline_about_text)) }
}
