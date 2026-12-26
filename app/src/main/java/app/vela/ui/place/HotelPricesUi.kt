package app.vela.ui.place

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.vela.R
import app.vela.core.data.MapDataSource
import app.vela.core.hotel.HotelRate
import app.vela.core.hotel.HotelRates
import app.vela.ui.VelaMenu
import app.vela.ui.dpadHighlight
import app.vela.ui.item
import app.vela.ui.icons.Sym
import coil.compose.AsyncImage
import java.time.LocalDate
import java.time.format.DateTimeFormatter

/**
 * A hotel's prices by booking site: the Prices tab, the block on Overview, the line on the second photo and the bar at the
 * bottom. The first stay comes with the place's details ([app.vela.core.model.Place.hotelRates]); other dates or guests are
 * one request ([MapDataSource.hotelRates]) through [source], which the view model sets.
 */
internal object HotelRatesHolder {
    @Volatile var source: MapDataSource? = null
}

/** The stay picked on the Prices tab per place id, so the Overview block, the tab, the photo badge and the bottom bar agree. */
internal object HotelPicks {
    private val picks = mutableStateMapOf<String, HotelRates>()
    fun now(placeId: String, initial: HotelRates?): HotelRates? = picks[placeId] ?: initial
    fun put(placeId: String, rates: HotelRates) {
        if (picks.size > 24) picks.clear()
        picks[placeId] = rates
    }
}

private fun format(pattern: String, day: LocalDate) = DateTimeFormatter.ofPattern(pattern, app.vela.ui.AppLocale.effective()).format(day)
private fun parseIso(s: String): LocalDate? = runCatching { LocalDate.parse(s) }.getOrNull()

/** "Tue, Mar 9" for the picker boxes. */
internal fun hotelDayLabel(iso: String): String = parseIso(iso)?.let { format("EEE, MMM d", it) } ?: iso

/** "Mar 9 - 10" (same month) or "Mar 30 - Apr 2", the stay line under a price. */
internal fun hotelStayLabel(checkIn: String, checkOut: String): String {
    val a = parseIso(checkIn) ?: return checkIn
    val b = parseIso(checkOut) ?: return "${hotelDayLabel(checkIn)} - ${hotelDayLabel(checkOut)}"
    val second = if (a.month == b.month && a.year == b.year) b.dayOfMonth.toString() else format("MMM d", b)
    return "${format("MMM d", a)} – $second"
}

@Composable
private fun PartnerRow(rate: HotelRate, ink: Color, dim: Color, link: Color, showLogo: Boolean, first: Boolean) {
    val ctx = LocalContext.current
    val name = hotelText(14f, 22.2f).copy(fontWeight = FontWeight.Medium)
    val line = hotelText(12f, 18.8f)
    Row(
        Modifier
            .fillMaxWidth()
            .dpadHighlight(RoundedCornerShape(8.dp))
            .clickable(enabled = rate.url != null) {
                rate.url?.let { u -> runCatching { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(u)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } }
            }
            .padding(start = 16.dp, end = 16.dp, top = if (first) 0.dp else 16.dp, bottom = 16.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Box(Modifier.padding(top = 1.7.dp).size(18.dp).clip(RoundedCornerShape(3.dp)).background(dim.copy(alpha = 0.18f)), contentAlignment = Alignment.Center) {
            if (showLogo && rate.logoUrl != null) AsyncImage(model = rate.logoUrl, contentDescription = null, modifier = Modifier.size(18.dp))
            else Text(rate.partner.take(1).uppercase(), color = ink, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(rate.partner, style = name, color = link, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (rate.freeCancellation) Text(stringResource(R.string.hotel_free_cancellation), style = line, color = dim)
            rate.withTaxes?.let { Text(stringResource(R.string.hotel_with_taxes, it), style = line, color = dim) }
        }
        Spacer(Modifier.width(8.dp))
        Text(rate.perNight, style = name, color = ink)
        Icon(Sym.ChevronRight, contentDescription = null, tint = dim, modifier = Modifier.offset(x = 5.7.dp, y = (-2).dp).size(24.dp))
    }
}

/** The type of the prices block: [sp] letters in lines of [line]. */
@Composable
private fun hotelText(sp: Float, line: Float) = MaterialTheme.typography.bodyMedium.copy(fontSize = sp.sp, lineHeight = line.sp, letterSpacing = 0.sp)

/** One of the three boxes over the prices: 48 dp high, 8 dp corners, a 1 dp line. */
@Composable
private fun Modifier.pickerBox(dim: Color, onClick: () -> Unit): Modifier {
    val shape = RoundedCornerShape(8.dp)
    return height(48.dp).clip(shape).border(1.dp, dim.copy(alpha = 0.5f), shape).dpadHighlight(shape).clickable(onClick = onClick)
}

/** A date box: its label stands in a gap of the upper line. */
@Composable
private fun DateBox(label: String, value: String, ink: Color, dim: Color, modifier: Modifier, onClick: () -> Unit) {
    Box(modifier) {
        Box(Modifier.fillMaxWidth().pickerBox(dim, onClick).padding(start = 16.dp, end = 4.dp), contentAlignment = Alignment.CenterStart) {
            Text(value, style = hotelText(14f, 20f), color = ink, maxLines = 1)
        }
        Text(
            label, style = hotelText(12f, 14.8f), color = dim, maxLines = 1,
            modifier = Modifier.padding(start = 12.dp).offset(y = (-7).dp).background(app.vela.ui.SheetPalette.bg(app.vela.ui.theme.isAppInDarkTheme(), app.vela.ui.theme.isAppInAmoled())).padding(horizontal = 4.dp),
        )
    }
}

/** The guests box: a person glyph, the count and a drop-down caret; the menu lists 1 to 8. */
@Composable
private fun GuestsBox(guests: Int, ink: Color, dim: Color, onPick: (Int) -> Unit) {
    var open by remember { mutableStateOf(false) }
    val label = stringResource(R.string.hotel_guests)
    Box {
        Row(
            Modifier.widthIn(min = 69.dp).semantics { contentDescription = label }.pickerBox(dim) { open = true }.padding(end = 4.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.End,
        ) {
            Icon(Sym.Person, contentDescription = null, tint = dim, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(5.dp))
            Text(guests.toString(), style = hotelText(14f, 20f), color = ink)
            Icon(Sym.ArrowDropDown, contentDescription = null, tint = dim, modifier = Modifier.size(24.dp))
        }
        VelaMenu(expanded = open, onDismissRequest = { open = false }) {
            (1..8).forEach { n -> item(n.toString()) { open = false; if (n != guests) onPick(n) } }
        }
    }
}

/** The hairline between partner rows and groups: 1 dp, inset to the rows' 16 dp text edge. */
@Composable
private fun RowDivider(dim: Color) {
    Spacer(Modifier.fillMaxWidth().padding(horizontal = 16.dp).height(1.dp).background(dim.copy(alpha = 0.22f)))
}

@Composable
private fun GroupTitle(text: String, ink: Color) {
    Box(Modifier.height(48.dp).padding(horizontal = 16.dp), contentAlignment = Alignment.CenterStart) { Text(text, style = hotelText(14f, 20f).copy(fontWeight = FontWeight.Medium), color = ink) }
}

/**
 * The prices block: Check in, Check out and a guests drop-down, then the "Featured options" group,
 * then "All options". The Overview shows the featured group and the two cheapest others with a "More prices from"
 * link to the tab ([overview] true); the Prices tab lists every partner. A date or guest pick is one request, and the answer is kept per place ([HotelPicks]).
 */
@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
internal fun HotelPricesSection(
    placeId: String, featureId: String?, initial: HotelRates, ink: Color, dim: Color, showLogos: Boolean,
    overview: Boolean = false, onOpenTab: (() -> Unit)? = null,
) {
    val current = HotelPicks.now(placeId, initial) ?: initial
    val link = MaterialTheme.colorScheme.primary
    var picking by remember { mutableStateOf<Int?>(null) } // 0 = check in, 1 = check out
    var want by remember { mutableStateOf<Triple<LocalDate, LocalDate, Int>?>(null) }
    var loading by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    LaunchedEffect(want) {
        val (a, b, g) = want ?: return@LaunchedEffect
        val fid = featureId ?: return@LaunchedEffect
        loading = true
        failed = false
        val got = HotelRatesHolder.source?.hotelRates(fid, a, b, g)
        loading = false
        // The reply's own guest field stays 2 whatever was asked, so the pick is written over it.
        if (got != null) HotelPicks.put(placeId, got.copy(guests = g)) else failed = true
    }
    val checkIn = parseIso(current.checkIn) ?: return
    val checkOut = parseIso(current.checkOut) ?: return
    Column(Modifier.fillMaxWidth().padding(top = 16.dp, bottom = 4.dp)) {
        Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 8.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            DateBox(stringResource(R.string.hotel_check_in), hotelDayLabel(current.checkIn), ink, dim, Modifier.weight(1f)) { picking = 0 }
            DateBox(stringResource(R.string.hotel_check_out), hotelDayLabel(current.checkOut), ink, dim, Modifier.weight(1f)) { picking = 1 }
            GuestsBox(current.guests, ink, dim) { n -> want = Triple(checkIn, checkOut, n) }
        }
        when {
            loading -> Text(stringResource(R.string.hotel_loading), color = dim, modifier = Modifier.padding(16.dp))
            failed -> Text(stringResource(R.string.hotel_failed), color = dim, modifier = Modifier.padding(16.dp))
            current.rates.isEmpty() -> Text(stringResource(R.string.hotel_no_rates), color = dim, modifier = Modifier.padding(16.dp))
            else -> {
                val featured = current.rates.filter { it.featured }
                val others = current.rates.filter { !it.featured }
                if (featured.isNotEmpty()) {
                    GroupTitle(stringResource(R.string.hotel_featured_options), ink)
                    featured.forEachIndexed { i, r -> if (i > 0) RowDivider(dim); PartnerRow(r, ink, dim, link, showLogos, first = i == 0) }
                }
                val shown = if (overview) others.take(2) else others
                if (shown.isNotEmpty()) {
                    if (featured.isNotEmpty()) RowDivider(dim)
                    GroupTitle(stringResource(R.string.hotel_all_options), ink)
                    shown.forEachIndexed { i, r -> if (i > 0) RowDivider(dim); PartnerRow(r, ink, dim, link, showLogos, first = i == 0) }
                }
                if (overview && onOpenTab != null) {
                    current.from?.let { from ->
                        RowDivider(dim)
                        Text(
                            stringResource(R.string.hotel_more_prices, from), color = link, style = hotelText(14f, 22f), fontWeight = FontWeight.Medium, textAlign = TextAlign.Center,
                            modifier = Modifier.fillMaxWidth().dpadHighlight(RoundedCornerShape(8.dp)).clickable(onClick = onOpenTab).padding(vertical = 16.dp),
                        )
                    }
                }
            }
        }
    }
    picking?.let { which ->
        val today = remember { LocalDate.now() }
        val start = if (which == 0) checkIn else checkOut
        val dp = remember(which) {
            androidx.compose.material3.DatePickerState(
                locale = app.vela.ui.AppLocale.calendarLocale(),
                initialSelectedDateMillis = start.atStartOfDay(java.time.ZoneOffset.UTC).toInstant().toEpochMilli(),
                selectableDates = object : androidx.compose.material3.SelectableDates {
                    override fun isSelectableDate(utcTimeMillis: Long) = utcTimeMillis >= today.atStartOfDay(java.time.ZoneOffset.UTC).toInstant().toEpochMilli()
                    override fun isSelectableYear(year: Int) = year >= today.year
                },
            )
        }
        PickerDialog(
            onConfirm = {
                // selectedDateMillis is UTC midnight of the picked day: decode with UTC or western zones land a day early.
                dp.selectedDateMillis?.let { ms ->
                    val d = java.time.Instant.ofEpochMilli(ms).atZone(java.time.ZoneOffset.UTC).toLocalDate()
                    val a = if (which == 0) d else if (checkIn.isBefore(d)) checkIn else d.minusDays(1)
                    val b = if (which == 1) d else if (checkOut.isAfter(d)) checkOut else d.plusDays(1)
                    if (a != checkIn || b != checkOut) want = Triple(a, b, current.guests)
                }
                picking = null
            },
            onDismiss = { picking = null },
        ) { androidx.compose.material3.DatePicker(state = dp, showModeToggle = false) }
    }
}

/** The bar at the bottom of a hotel's page once its buttons have scrolled away: the lowest price over the stay and the "View prices" pill, half the width each. */
@Composable
internal fun HotelStickyBar(hotel: HotelRates, ink: Color, dim: Color, onViewPrices: () -> Unit) {
    val pill = MaterialTheme.colorScheme.primary
    val onPill = MaterialTheme.colorScheme.onPrimary
    Row(Modifier.fillMaxWidth().height(68.dp).padding(horizontal = 20.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            hotel.from?.let { Text(it, style = hotelText(16f, 25f).copy(fontWeight = FontWeight.Medium), color = ink, maxLines = 1) }
            Text(hotelStayLabel(hotel.checkIn, hotel.checkOut), style = hotelText(12f, 18.8f), color = dim, maxLines = 1)
        }
        Box(
            Modifier.weight(1f).height(40.dp).clip(CircleShape).background(pill).dpadHighlight(CircleShape).clickable(onClick = onViewPrices),
            contentAlignment = Alignment.Center,
        ) { Text(stringResource(R.string.hotel_view_prices), style = hotelText(14f, 20f), color = onPill, fontWeight = FontWeight.Medium, maxLines = 1) }
    }
}

/** The lowest price and the stay on the second photo tile. */
@Composable
internal fun HotelPhotoBadge(hotel: HotelRates, modifier: Modifier = Modifier) {
    val from = hotel.from ?: return
    Column(
        modifier.clip(RoundedCornerShape(6.dp)).background(Color.White.copy(alpha = 0.95f)).padding(horizontal = 8.dp, vertical = 3.dp),
        horizontalAlignment = Alignment.End,
    ) {
        Text(from, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = Color(0xFF202124))
        Text(hotelStayLabel(hotel.checkIn, hotel.checkOut), fontSize = 11.sp, color = Color(0xFF5F6368))
    }
}
