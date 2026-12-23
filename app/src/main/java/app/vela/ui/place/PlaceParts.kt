package app.vela.ui.place

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.appendInlineContent
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.filled.BookmarkBorder
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.vela.R
import app.vela.core.model.Department
import app.vela.core.model.Place
import app.vela.ui.dpadHighlight
import app.vela.ui.icons.Sym
import app.vela.ui.map.TealButtons
import app.vela.ui.theme.isAppInDarkTheme

/*
 * The parts the place page is built of: the header, the action pills, the cards of its information, the hours and the tab row.
 * Their colors, type and measures are in PlaceStyle.kt.
 */

/** Lets a child run [h] past both sides of its parent's horizontal padding. */
internal fun Modifier.bleed(h: Dp): Modifier = layout { m, c ->
    val px = h.roundToPx()
    val p = m.measure(c.copy(minWidth = c.minWidth + 2 * px, maxWidth = c.maxWidth + 2 * px))
    layout(p.width - 2 * px, p.height) { p.place(-px, 0) }
}

/**
 * The name with Save, Share and Close as circles beside its first line. A tap on the name shows all of it, a long press copies
 * it (issue #169); on a D-pad it is a focus stop whose OK shows it, and copying is in the Share menu (docs/dpad.md). [oneLine]
 * once the page has scrolled to its tabs. [onSave] is null for a place that cannot be saved. The speaker comes with the [full] sheet.
 */
@Composable
internal fun PlaceHeader(
    title: String, place: Place, sheetKey: Any?, parked: Boolean, ink: Color, dark: Boolean, oneLine: Boolean, marked: Boolean,
    onSave: (() -> Unit)?, saveMenu: @Composable () -> Unit, share: @Composable () -> Unit, onClose: () -> Unit, modifier: Modifier, full: Boolean = true,
) {
    val context = LocalContext.current
    var open by remember(sheetKey) { mutableStateOf(false) }
    Row(
        Modifier.fillMaxWidth().then(modifier).padding(start = 20.dp, end = 20.dp, top = 3.dp, bottom = 2.dp),
        verticalAlignment = Alignment.Top, horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        if (parked) Icon(Sym.DirectionsCar, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(26.dp))
        val speech = rememberTitleSpeech(place).takeIf { full }
        Text(
            buildAnnotatedString { append(title); if (speech != null) { append("\u2060"); appendInlineContent("speak", " ") } },
            inlineContent = if (speech == null) emptyMap() else mapOf("speak" to titleSpeaker(title, speech)),
            style = MaterialTheme.typography.titleLarge.copy(fontSize = 22.sp, lineHeight = 30.2.sp),
            fontWeight = FontWeight.Medium,
            color = ink,
            maxLines = if (oneLine) 1 else if (open) Int.MAX_VALUE else 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f).heightIn(min = 32.dp).wrapContentHeight(Alignment.CenterVertically)
                .dpadHighlight(RoundedCornerShape(8.dp)).focusable()
                .onKeyEvent { ev ->
                    if (ev.type == KeyEventType.KeyDown && (ev.key == Key.DirectionCenter || ev.key == Key.Enter || ev.key == Key.NumPadEnter)) { open = !open; true } else false
                }
                .pointerInput(place.id) {
                    detectTapGestures(onTap = { open = !open }, onLongPress = { copyText(context, place.name, R.string.place_name_copied) })
                },
        )
        if (onSave != null) Box {
            PlaceHeaderCircle(
                if (marked) Icons.Default.Bookmark else Icons.Default.BookmarkBorder,
                stringResource(if (marked) R.string.place_saved else R.string.place_save), dark, on = marked, onClick = onSave,
            )
            saveMenu()
        }
        if (!parked) share()
        PlaceHeaderCircle(Sym.Close, stringResource(R.string.place_close), dark, iconSize = 21.7.dp, onClick = onClose)
    }
}

/** A 32 dp circle in the header; [on] is a saved place's. */
@Composable
internal fun PlaceHeaderCircle(icon: ImageVector, label: String, dark: Boolean, iconSize: Dp = PlaceLook.PILL_ICON, on: Boolean = false, onClick: () -> Unit) {
    Box(
        Modifier.size(32.dp).clip(CircleShape).background(if (on) TealButtons.tonal(dark) else PlaceLook.chip(dark)).dpadHighlight(CircleShape).clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) { Icon(icon, contentDescription = label, tint = if (on) TealButtons.onTonal(dark) else PlaceLook.rowInk(dark), modifier = Modifier.size(iconSize)) }
}

/** An action: a glyph and its word, [emphasized] filled (Directions), or the glyph alone as a [circle]. */
@Composable
internal fun ActionPill(icon: ImageVector, label: String, emphasized: Boolean = false, circle: Boolean = false, onClick: () -> Unit) {
    val dark = isAppInDarkTheme()
    val fill = if (emphasized) TealButtons.primary(dark) else TealButtons.tonal(dark)
    val ink = if (emphasized) TealButtons.onPrimary(dark) else TealButtons.onTonal(dark)
    val shaped = Modifier.height(40.dp).clip(CircleShape).background(fill).dpadHighlight(CircleShape).clickable(onClick = onClick)
    if (circle) {
        Box(shaped.width(40.dp), contentAlignment = Alignment.Center) { Icon(icon, contentDescription = label, tint = ink, modifier = Modifier.size(22.dp)) }
        return
    }
    Row(shaped.padding(start = 12.dp, end = 16.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, contentDescription = null, tint = ink, modifier = Modifier.size(PlaceLook.PILL_ICON))
        Spacer(Modifier.width(8.dp))
        Text(label, style = PlaceType.button, color = ink, maxLines = 1)
    }
}

/** Where a card stands in its group: the first and the last have the large outer corners. */
internal class CardSlot(val first: Boolean, val last: Boolean)

/** The slots of the rows that are [present]; an absent row's is not used. */
internal fun infoCards(present: List<Boolean>): List<CardSlot> =
    present.indices.map { CardSlot(first = it == present.indexOf(true), last = it == present.lastIndexOf(true)) }

@Composable
internal fun InfoCard(slot: CardSlot, dark: Boolean, content: @Composable () -> Unit) {
    val top = if (slot.first) PlaceLook.CARD_CORNER else PlaceLook.ROW_CORNER
    val bottom = if (slot.last) PlaceLook.CARD_CORNER else PlaceLook.ROW_CORNER
    Column(
        Modifier.fillMaxWidth().padding(top = if (slot.first) PlaceLook.CARD_GAP else PlaceLook.ROW_GAP)
            .clip(RoundedCornerShape(topStart = top, topEnd = top, bottomStart = bottom, bottomEnd = bottom))
            .background(PlaceLook.card(dark)).padding(horizontal = 16.dp),
    ) { content() }
}

/** One row of a card: an 18 dp glyph and what it says. [action] brings its taps. */
@Composable
internal fun PlaceInfoRow(icon: ImageVector, dark: Boolean, action: Modifier = Modifier, end: @Composable RowScope.() -> Unit = {}, content: @Composable () -> Unit) {
    Row(Modifier.fillMaxWidth().then(action).heightIn(min = PlaceLook.ROW_MIN), verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, contentDescription = null, tint = if (dark) Color(0xFFE3E3E3) else Color(0xFF333434), modifier = Modifier.size(PlaceLook.ICON))
        Spacer(Modifier.width(PlaceLook.ICON_GAP))
        Box(Modifier.weight(1f).padding(vertical = PlaceLook.ROW_PAD)) { content() }
        end()
    }
}

/** The host of a website as its row shows it: no scheme, no "www.", no path. A value that is no address stands as it is. */
internal fun websiteLabel(site: String): String {
    val rest = site.trim().replace(Regex("^(?:[a-zA-Z][a-zA-Z0-9+.-]*:)?//"), "")
    var host = rest.substringBefore('/').substringBefore('?').substringBefore('#').substringAfterLast('@')
    host = if (host.startsWith("[")) host.substringBefore(']') + "]" else host.substringBefore(':') // without the port
    val bare = host.replace(Regex("^www\\.", RegexOption.IGNORE_CASE), "")
    return if (bare.isBlank() || bare.any { it.isWhitespace() }) site else bare
}

/** Today's word ("Open · Closes 9 PM", or today's hours when there is none) and the week behind it. A place with schedules of
 *  its departments says so with "See more hours". */
@Composable
internal fun HoursSection(
    hours: List<String>, ink: Color, dim: Color, dark: Boolean, resetKey: Any?, status: String?, openNow: Boolean?, departments: List<Department>,
) {
    var expanded by remember(resetKey) { mutableStateOf(false) }
    val days = remember(hours) {
        hours.map {
            val i = it.indexOf(": ")
            if (i < 0) listOf(it, "") else listOf(it.substring(0, i), it.substring(i + 2))
        }
    }
    val rowInk = PlaceLook.rowInk(dark)
    PlaceInfoRow(
        Sym.Schedule, dark, Modifier.copyOnLongPress(hours.joinToString("\n"), R.string.place_hours_copied) { expanded = !expanded },
        end = {
            Icon(
                if (expanded) Sym.ExpandLess else Sym.ExpandMore,
                contentDescription = stringResource(if (expanded) R.string.place_collapse_hours else R.string.place_expand_hours), tint = rowInk, modifier = Modifier.padding(end = 4.dp),
            )
        },
    ) {
        Column {
            val parts = status?.split(Regex("\\s*[·⋅]\\s*"), limit = 2)
            Text(
                buildAnnotatedString {
                    if (parts != null) {
                        withStyle(SpanStyle(fontWeight = FontWeight.Medium, color = app.vela.ui.themedStatusColor(status, openNow))) { append(parts[0]) }
                        if (parts.size > 1) append(" · ${parts[1]}")
                        // Without the day's " · Holiday" suffix, which the line in the header has.
                    } else append(days.firstOrNull()?.get(1)?.substringBefore("·")?.trim()?.takeIf { it.isNotEmpty() } ?: stringResource(R.string.place_hours))
                },
                style = PlaceType.body, color = rowInk, maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
            if (departments.isNotEmpty()) Text(stringResource(R.string.place_see_more_hours), style = PlaceType.fine, color = dim, maxLines = 1)
        }
    }
    AnimatedVisibility(expanded) {
        Column {
            Column(Modifier.padding(start = 34.dp, end = 4.dp, top = 2.dp, bottom = 10.dp)) {
                val times = 132.dp * LocalDensity.current.fontScale.coerceIn(1f, 1.6f)
                days.forEachIndexed { i, d ->
                    val weight = if (i == 0) FontWeight.Bold else FontWeight.Normal
                    Row(Modifier.fillMaxWidth().padding(vertical = 5.4.dp)) {
                        Text(d[0], Modifier.weight(1f), style = PlaceType.body, color = rowInk, fontWeight = weight)
                        Text(d[1], Modifier.width(times), style = PlaceType.body, color = rowInk, fontWeight = weight)
                    }
                }
            }
            if (departments.isNotEmpty()) DepartmentsSection(departments, ink, dim)
        }
    }
}

/**
 * The tabs over a line to both edges, [PlaceLook.TAB_ROW] high: each as wide as its label (issue #692) and at least [PlaceLook.TAB_MIN], so a short word
 * stands in the middle of its tab. The one in use wears the accent over a 3 dp bar, 2 dp short of the word at both ends, which slides to the next.
 */
@Composable
internal fun PlaceTabRow(tabs: List<String>, selected: Int, menuTabName: String?, ink: Color, onSelect: (String) -> Unit, modifier: Modifier = Modifier) {
    val dark = isAppInDarkTheme()
    val accent = PlaceLook.accent(dark)
    val line = PlaceLook.line(dark)
    val words = remember(tabs) { mutableStateMapOf<Int, Pair<Float, Float>>() } // each word's left edge and width in the row, px
    val scroll = rememberScrollState()
    val at = words[selected]
    val stands = remember(tabs) { booleanArrayOf(false) } // the bar slides between tabs and does not slide in with the page
    val slide = if (stands[0]) tween<Float>(200) else snap<Float>()
    val left by animateFloatAsState(at?.first ?: 0f, slide, label = "tabBarLeft")
    val width by animateFloatAsState(at?.second ?: 0f, slide, label = "tabBarWidth")
    BoxWithConstraints(modifier.fillMaxWidth().drawBehind { drawRect(line, Offset(0f, size.height - 1.dp.toPx()), Size(size.width, 1.dp.toPx())) }) {
        val view = constraints.maxWidth
        LaunchedEffect(at, view) { at?.let { stands[0] = true; scroll.animateScrollTo((it.first + it.second / 2 - view / 2f).toInt().coerceAtLeast(0)) } }
        Row(
            Modifier.horizontalScroll(scroll).padding(horizontal = 4.dp).drawBehind {
                val bar = 3.dp.toPx()
                val short = 2.dp.toPx()
                if (width > 2 * short) clipRect { drawRoundRect(accent, Offset(left + short, size.height - bar), Size(width - 2 * short, 2 * bar), CornerRadius(bar, bar)) }
            }.selectableGroup(),
        ) {
            tabs.forEachIndexed { i, key ->
                val label = when (key) {
                    "Overview" -> stringResource(R.string.place_tab_overview)
                    "Reviews" -> stringResource(R.string.place_tab_reviews)
                    "Photos" -> stringResource(R.string.place_tab_photos)
                    "Updates" -> stringResource(R.string.place_updates)
                    "Menu" -> menuTabName ?: stringResource(R.string.place_tab_menu)
                    else -> key
                }
                var word by remember { mutableIntStateOf(0) }
                Box(
                    Modifier.height(PlaceLook.TAB_ROW).widthIn(min = PlaceLook.TAB_MIN).dpadHighlight(RoundedCornerShape(8.dp))
                        .selectable(selected = i == selected, role = Role.Tab) { onSelect(key) }
                        .onGloballyPositioned { c ->
                            val now = c.positionInParent().x + (c.size.width - word) / 2f to word.toFloat()
                            if (word > 0 && words[i] != now) words[i] = now
                        }
                        .padding(horizontal = 16.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        label, style = PlaceType.button, color = if (i == selected) accent else PlaceLook.fine(dark), maxLines = 1, softWrap = false,
                        modifier = Modifier.onSizeChanged { word = it.width },
                    )
                }
            }
        }
    }
}
