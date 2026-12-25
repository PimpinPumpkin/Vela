package app.vela.ui.place

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.vela.R
import app.vela.core.model.AboutItem
import app.vela.core.model.AboutSection
import app.vela.core.model.Place
import app.vela.core.model.SpecialHoursRow
import app.vela.core.placedata.PartnerKinds
import app.vela.ui.dpadHighlight
import app.vela.ui.icons.Sym

/** The red of the cross beside an emergency room's hours. */
private val EMERGENCY_RED = Color(0xFFD93838)

/** A holiday week belongs inside the opened hours; only a part with hours of its own gets a line in the header. */
private fun isHolidaySet(label: String): Boolean = label.trim().equals("Special hours", ignoreCase = true)

/** The labels are English, as the sources give them; the two Vela itself writes are translated. */
@Composable
private fun hoursLabel(label: String): String = when {
    isHolidaySet(label) -> stringResource(R.string.place_special_hours)
    label.equals("Emergency room", ignoreCase = true) -> stringResource(R.string.place_emergency_room)
    else -> label
}

/** The extra hours under the status line ("Emergency room: Open 24 hours"). [dayIndex] is today, Monday = 0. */
@Composable
internal fun SpecialHoursLines(rows: List<SpecialHoursRow>, dayIndex: Int, today: java.time.LocalDate, ink: Color, dim: Color) {
    PlaceDataRows.specialLines(rows.filterNot { isHolidaySet(it.label) }, dayIndex, today).forEach { (label, text) ->
        val emergency = label.contains("emergency", ignoreCase = true)
        Row(Modifier.fillMaxWidth().padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(if (emergency) Sym.LocalHospital else Sym.Schedule, contentDescription = null, tint = if (emergency) EMERGENCY_RED else dim, modifier = Modifier.size(16.dp))
            Spacer(Modifier.width(8.dp))
            Text(
                "${hoursLabel(label)}: $text",
                style = MaterialTheme.typography.bodyMedium,
                color = if (PlaceDataRows.readsOpen(text)) app.vela.ui.themedStatusColor(text, true) else ink,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/** The extra hours inside the opened hours card: each set's name over its days, one line when every day agrees. */
@Composable
internal fun SpecialHoursExpanded(rows: List<SpecialHoursRow>, ink: Color, dim: Color) {
    rows.filter { it.label.isNotBlank() && it.lines.isNotEmpty() }.forEach { r ->
        Column(Modifier.padding(start = 26.dp, top = 6.dp, bottom = 6.dp)) {
            val uniform = r.uniformText
            Row(Modifier.fillMaxWidth().padding(vertical = 3.dp)) {
                Text(hoursLabel(r.label), Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium, color = ink, fontWeight = FontWeight.Bold)
                if (uniform != null) Text(uniform, style = MaterialTheme.typography.bodyMedium, color = ink)
            }
            if (uniform == null) r.lines.forEach { line ->
                Row(Modifier.fillMaxWidth().padding(vertical = 3.dp)) {
                    Text(line.substringBefore(": ", ""), Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium, color = dim)
                    Text(line.substringAfter(": ", line), style = MaterialTheme.typography.bodyMedium, color = dim)
                }
            }
        }
    }
}

/** "From Apple Maps" under rows another source filled; nothing when every one of [keys] is Google's or the place's own. */
@Composable
internal fun SourceNote(place: Place, keys: List<String>, dim: Color, modifier: Modifier = Modifier) {
    val sources = PlaceDataRows.sourcesFor(place.fallbackSources, keys)
    if (sources.isEmpty()) return
    Text(
        stringResource(R.string.place_source_from, sources.joinToString(", ")),
        style = MaterialTheme.typography.labelSmall,
        color = dim.copy(alpha = 0.8f),
        modifier = modifier.padding(top = 2.dp, bottom = 4.dp),
    )
}

/** The menu page Apple Maps, Bing or DuckDuckGo links for the place, with whose it is. */
@Composable
internal fun MenuLinkRow(url: String, source: String?, dim: Color) {
    val context = LocalContext.current
    Column {
        Row(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).dpadHighlight(RoundedCornerShape(8.dp))
                .clickable { openWeb(context, url) }.padding(vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(Sym.Restaurant, contentDescription = null, tint = dim, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text(stringResource(R.string.place_view_menu), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary, modifier = Modifier.weight(1f))
            Text(
                runCatching { Uri.parse(url).host?.removePrefix("www.") }.getOrNull().orEmpty(),
                style = MaterialTheme.typography.bodySmall, color = dim, maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
        }
        source?.let { Text(stringResource(R.string.place_source_from, it), style = MaterialTheme.typography.labelSmall, color = dim.copy(alpha = 0.8f)) }
    }
}

internal fun openWeb(context: Context, url: String) {
    runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
}

/** The pill of one booking or ordering button: its icon and its word. */
@Composable
internal fun partnerPill(kind: Int, label: String): Pair<ImageVector, String> = when (kind) {
    PartnerKinds.RESERVE -> Sym.Restaurant to stringResource(R.string.place_action_reserve)
    PartnerKinds.ORDER -> Sym.Restaurant to stringResource(R.string.place_action_order)
    PartnerKinds.BOOK_ROOM -> Sym.Hotel to stringResource(R.string.place_action_book_room)
    PartnerKinds.TICKETS -> Sym.OpenInNew to stringResource(R.string.place_action_tickets)
    else -> Sym.OpenInNew to label
}

/** What a group shows: its entries when the source says yes and no, else its items, all offered. */
internal fun aboutItems(section: AboutSection): List<AboutItem> =
    section.entries.ifEmpty { section.items.map { AboutItem(it) } }

/** The words of the About groups built from other sources, which are Vela's own; Google's come in the app's language already. */
private val ABOUT_WORDS = mapOf(
    "Service options" to R.string.about_service_options, "Accessibility" to R.string.about_accessibility, "Offerings" to R.string.about_offerings,
    "Dining options" to R.string.about_dining_options, "Amenities" to R.string.about_amenities, "Planning" to R.string.about_planning, "Payments" to R.string.about_payments,
    "Dine-in" to R.string.about_dine_in, "Takeout" to R.string.about_takeout, "Delivery" to R.string.about_delivery, "Outdoor seating" to R.string.about_outdoor_seating,
    "Drive-through" to R.string.about_drive_through, "Wheelchair-accessible entrance" to R.string.about_wheelchair_entrance, "Alcohol" to R.string.about_alcohol,
    "Beer" to R.string.about_beer, "Wine" to R.string.about_wine, "Cocktails" to R.string.about_cocktails, "Coffee" to R.string.about_coffee,
    "Vegetarian options" to R.string.about_vegetarian, "Vegan options" to R.string.about_vegan, "Halal food" to R.string.about_halal, "Breakfast" to R.string.about_breakfast,
    "Lunch" to R.string.about_lunch, "Dinner" to R.string.about_dinner, "Dessert" to R.string.about_dessert, "Table service" to R.string.about_table_service,
    "Restroom" to R.string.about_restroom, "Wi-Fi" to R.string.about_wifi, "Accepts reservations" to R.string.about_accepts_reservations,
    "Reservations required" to R.string.about_reservations_required, "Credit cards" to R.string.about_credit_cards, "Debit cards" to R.string.about_debit_cards,
    "NFC mobile payments" to R.string.about_nfc, "Cash only" to R.string.about_cash_only,
)

@Composable
internal fun aboutWord(english: String, ours: Boolean): String = ABOUT_WORDS[english]?.takeIf { ours }?.let { stringResource(it) } ?: english
