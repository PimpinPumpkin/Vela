package app.vela.ui.map

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.vela.R
import app.vela.core.model.Place
import app.vela.ui.SheetPalette
import app.vela.ui.VelaMenu
import app.vela.ui.dpadHighlight
import app.vela.ui.icons.Sym
import app.vela.ui.item
import app.vela.ui.place.PlaceLook
import app.vela.ui.place.PlaceType
import app.vela.ui.search.FilterPanel
import app.vela.ui.theme.isAppInDarkTheme
import java.util.Locale

/** One set of filter picks. The sheet edits a copy and hands it over on Apply; the defaults are "nothing filtered". */
internal data class FilterChoice(
    // 0 = relevance (the reply's order), 1 = rating, 2 = distance.
    val sort: Int = 0,
    // 0 = off, else 3.5 / 4.0 / 4.5.
    val minRating: Double = 0.0,
    // 0 = off, else the least review count to show (100 / 200 / 500).
    val minReviews: Int = 0,
    val openOnly: Boolean = false,
    // Price per person, in the search's own unit ([PriceFilter.unit]); [PriceFilter.TOP] = no upper end.
    val priceLo: Int = 1,
    val priceHi: Int = PriceFilter.TOP,
    val cuisine: String? = null,
    // The one attribute the keyless search reply carries per result (Place.wheelchairAccessible).
    val accessibleOnly: Boolean = false,
) {
    val pricedOnly: Boolean get() = priceLo > 1 || priceHi < PriceFilter.TOP
}

/** The "Price per person" slider: 1 to 100+ of the result's own currency, read off the row's price text ("$10-20"), else its $ level. */
internal object PriceFilter {
    const val TOP = 100
    private val NUMBER = Regex("""\d{1,3}(?:[,.\s]\d{3})+|\d+""")

    fun range(text: String?, level: Int?): IntRange? {
        val n = text?.let { t -> NUMBER.findAll(t).mapNotNull { m -> m.value.filter(Char::isDigit).toIntOrNull() }.toList() }.orEmpty()
        return when {
            n.size >= 2 -> minOf(n[0], n[1])..maxOf(n[0], n[1])
            n.size == 1 -> n[0]..(if (text.orEmpty().contains('+')) Int.MAX_VALUE else n[0])
            // A row with $ signs only: rough amounts.
            level == 1 -> 1..10
            level == 2 -> 10..25
            level == 3 -> 25..50
            level != null && level >= 4 -> 50..Int.MAX_VALUE
            else -> null
        }
    }

    /** 1, or the power of ten that brings the middle price of [results] under [TOP] (yen, pesos). */
    fun unit(results: List<Place>): Int {
        val mid = results.mapNotNull { range(it.priceText, null)?.first }.sorted().let { it.getOrNull(it.size / 2) } ?: return 1
        var u = 1
        while (mid / u > TOP) u *= 10
        return u
    }

    /** The currency sign the results carry in front of their amounts. */
    fun sign(results: List<Place>): String =
        results.firstNotNullOfOrNull { p -> p.priceText?.takeIf { t -> t.any(Char::isDigit) }?.takeWhile { !it.isDigit() }?.trim()?.takeIf { it.isNotEmpty() } } ?: "$"

    fun label(c: FilterChoice, sign: String, unit: Int): String = "$sign${c.priceLo * unit}\u2013$sign${c.priceHi * unit}" + if (c.priceHi >= TOP) "+" else ""

    fun passes(p: Place, c: FilterChoice, unit: Int): Boolean {
        val r = range(p.priceText, p.priceLevel) ?: return false
        return r.last >= c.priceLo.toLong() * unit && (c.priceHi >= TOP || r.first <= c.priceHi.toLong() * unit)
    }
}

private val FOOD_SEARCH = Regex("\\b(restaurants?|food|eat|dinner|lunch|takeout|delivery)\\b", RegexOption.IGNORE_CASE)

/** A row's cuisine ("Hamburger", from "Hamburger restaurant"); null for a plain "Restaurant". */
internal fun cuisineOf(p: Place): String? =
    p.category?.trim()?.replace(Regex("\\s+restaurant$", RegexOption.IGNORE_CASE), "")?.takeIf { it.isNotEmpty() && !it.equals("restaurant", ignoreCase = true) }

/** The Cuisine filter's choices for a food search, most frequent first, from the results themselves. */
internal fun cuisineOptions(searchKey: String?, results: List<Place>): List<String> {
    if (searchKey == null || !FOOD_SEARCH.containsMatchIn(searchKey)) return emptyList()
    val n = results.mapNotNull(::cuisineOf).groupingBy { it }.eachCount()
    return if (n.size < 2) emptyList() else n.entries.sortedWith(compareBy({ -it.value }, { it.key })).take(11).map { it.key }
}

/**
 * The search results' filters, shared by the chip row of the results sheet, the filter sheet and the list. A file-level
 * holder because they render in different parts of the screen. They reset when the search changes ([keepFor]); returning
 * from a place opened out of the list keeps them.
 */
internal object ResultFilters {
    var choice by mutableStateOf(FilterChoice())
    /** The filter panel on screen, null = none. */
    var panel by mutableStateOf<FilterPanel?>(null)
    /** The list the panels are about. */
    var results by mutableStateOf<List<Place>>(emptyList())
    private var key: String? = null

    /** The search the filters were set for (the query, or the open list's name). */
    val searchKey: String? get() = key

    /** Clears the filters when [searchKey] (the query, or the open list) is not the one they were
     *  set for. */
    fun keepFor(searchKey: String, openNowStart: Boolean) {
        if (searchKey != key) {
            key = searchKey
            openMark = false
            choice = FilterChoice()
        }
        // The search itself was asked with Open now ("Open now on by default", #1027), or no longer is.
        if (openNowStart != openMark) {
            openMark = openNowStart
            choice = choice.copy(openOnly = openNowStart)
        }
    }

    private var openMark = false

    /** The person's own pick. Open now is told to the search too, which asks for open places. */
    fun pick(c: FilterChoice) {
        val open = c.openOnly != choice.openOnly
        choice = c
        if (open) app.vela.ui.SearchActions.openNow?.invoke(c.openOnly)
    }

    val filtering: Boolean get() = choice.let { it.openOnly || it.minRating > 0.0 || it.minReviews > 0 || it.pricedOnly || it.cuisine != null || it.accessibleOnly }

    /** The results that pass, in the chosen order. "Open now" falls back to the weekly hours when
     *  the reply has no live status; a place with neither drops, since it cannot be confirmed open.
     *  A place that opens within [soonMin] minutes passes too (`OpenSoon`, #1027). */
    fun apply(results: List<Place>, now: java.time.LocalDateTime, soonMin: Int = 0): List<Place> {
        val c = choice
        val unit = if (c.pricedOnly) PriceFilter.unit(results) else 1
        val kept = if (!filtering) results else results.filter { p ->
            (!c.openOnly || app.vela.core.search.OpenSoon.keeps(p, now, soonMin)) &&
                (p.rating ?: 0.0) >= c.minRating && (p.reviewCount ?: 0) >= c.minReviews &&
                (!c.pricedOnly || PriceFilter.passes(p, c, unit)) &&
                (c.cuisine == null || cuisineOf(p) == c.cuisine) && (!c.accessibleOnly || p.wheelchairAccessible)
        }
        return when (c.sort) {
            1 -> kept.sortedByDescending { it.rating ?: -1.0 }
            2 -> kept.sortedBy { it.distanceMeters ?: Double.MAX_VALUE }
            else -> kept
        }
    }
}

/**
 * The filter row, first in the list so it scrolls away with it: the tune icon opens every filter as a full sheet, then sort
 * (always filled), Open now, Cuisine, Price, Top rated and 200+ reviews. A chip with a triangle opens its own panel
 * ([app.vela.ui.search.ResultFilterHost]). [layers] are an open custom map's, to show and hide; its markers are no business
 * listings, so they get no other filter ([listings] false).
 */
@Composable
internal fun ResultFilterChips(results: List<Place>, listings: Boolean, layers: MapLayers?, modifier: Modifier = Modifier) {
    val dark = isAppInDarkTheme()
    val f = ResultFilters
    val c = f.choice
    Row(
        modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(start = 15.dp, end = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (listings) Box(
            Modifier.size(33.dp, 32.dp).dpadHighlight(CircleShape).clip(CircleShape).clickable { f.panel = FilterPanel.ALL },
            contentAlignment = Alignment.Center,
        ) {
            Icon(Sym.Tune, contentDescription = stringResource(R.string.mapscreen_filters_cd), tint = SheetPalette.ink(dark), modifier = Modifier.size(24.dp))
        }
        if (layers != null) Box {
            var open by remember { mutableStateOf(false) }
            ResultChip(stringResource(R.string.mapscreen_layers_chip), selected = layers.hidden.isNotEmpty(), dropdown = true, dark = dark, check = false) { open = true }
            VelaMenu(expanded = open, onDismissRequest = { open = false }) {
                layers.names.forEach { name -> item((if (name in layers.hidden) "\u2610  " else "\u2611  ") + name) { layers.onToggle(name); open = false } }
            }
        }
        if (!listings) return@Row
        ResultChip(stringResource(sortLabel(c.sort)), selected = true, dropdown = true, dark = dark, check = false) { f.panel = FilterPanel.SORT }
        ResultChip(stringResource(R.string.mapscreen_filter_open_now), selected = c.openOnly, dropdown = false, dark = dark) { f.pick(c.copy(openOnly = !c.openOnly)) }
        if (cuisineOptions(f.searchKey, results).isNotEmpty()) {
            ResultChip(c.cuisine ?: stringResource(R.string.filters_cuisine), selected = c.cuisine != null, dropdown = true, dark = dark) { f.panel = FilterPanel.CUISINE }
        }
        if (resultChipHasPrice(f.searchKey)) {
            ResultChip(
                if (!c.pricedOnly) stringResource(R.string.mapscreen_filter_price) else PriceFilter.label(c, PriceFilter.sign(results), PriceFilter.unit(results)),
                selected = c.pricedOnly, dropdown = true, dark = dark,
            ) { f.panel = FilterPanel.PRICE }
        }
        ResultChip(
            if (c.minRating == 0.0 || c.minRating == 4.0) stringResource(R.string.filters_top_rated) else String.format(Locale.US, "%.1f+ \u2605", c.minRating),
            selected = c.minRating > 0.0, dropdown = false, dark = dark,
        ) { f.pick(c.copy(minRating = if (c.minRating > 0.0) 0.0 else 4.0)) }
        ResultChip(
            stringResource(R.string.filters_reviews_at_least, if (c.minReviews > 0) c.minReviews else 200),
            selected = c.minReviews > 0, dropdown = false, dark = dark,
        ) { f.pick(c.copy(minReviews = if (c.minReviews > 0) 0 else 200)) }
        ResultChip(stringResource(R.string.mapscreen_filter_accessible), selected = c.accessibleOnly, dropdown = false, dark = dark) {
            f.pick(c.copy(accessibleOnly = !c.accessibleOnly))
        }
    }
}

internal fun sortLabel(sort: Int): Int = when (sort) {
    1 -> R.string.mapscreen_sort_rating_item
    2 -> R.string.mapscreen_sort_distance_item
    else -> R.string.mapscreen_sort_relevance
}

/** The fill of a picked chip or segment. */
internal fun filterPickedFill(dark: Boolean): Color = if (dark) Color(0xFF424849) else Color(0xFFDEE3E4)

/** One chip: 32 dp tall with 8 dp corners and no outline; one that opens a panel ends in a small triangle. */
@Composable
private fun ResultChip(label: String, selected: Boolean, dropdown: Boolean, dark: Boolean, check: Boolean = selected, onClick: () -> Unit) {
    val ink = SheetPalette.ink(dark)
    val shape = RoundedCornerShape(8.dp)
    Row(
        Modifier.height(32.dp).dpadHighlight(shape).clip(shape).background(if (selected) filterPickedFill(dark) else PlaceLook.chip(dark))
            .clickable(onClick = onClick).padding(start = 12.dp, end = if (dropdown) 4.dp else 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (check) Icon(Sym.Check, contentDescription = null, tint = ink, modifier = Modifier.padding(end = 6.dp).size(18.dp))
        Text(label, style = PlaceType.button, color = ink, maxLines = 1)
        if (dropdown) Icon(Sym.ArrowDropDown, contentDescription = null, tint = ink, modifier = Modifier.padding(start = 1.5.dp).size(24.dp))
    }
}
