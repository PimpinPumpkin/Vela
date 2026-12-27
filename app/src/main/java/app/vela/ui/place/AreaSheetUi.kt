package app.vela.ui.place

import android.content.Intent
import android.net.Uri
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.appendInlineContent
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AcUnit
import androidx.compose.material.icons.filled.Cloud
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.Umbrella
import androidx.compose.material.icons.filled.WbCloudy
import androidx.compose.material.icons.filled.WbSunny
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.vela.R
import app.vela.core.area.AreaSheetData
import app.vela.core.area.AreaSheetPolicy
import app.vela.core.area.ClimateSource
import app.vela.core.area.HotelOffer
import app.vela.core.area.WeatherIconKind
import app.vela.core.model.Place
import app.vela.ui.SheetPalette
import app.vela.ui.Units
import app.vela.ui.dpadHighlight
import app.vela.ui.icons.Sym
import coil.compose.AsyncImage
import java.util.Locale

/** What the open city, region or country page shows, by the place's id. Set by [app.vela.ui.map.AreaSheetControl]. */
object AreaSheetHolder {
    val current = mutableStateOf<Pair<String, AreaSheetData>?>(null)
    var onSeeAllHotels: (() -> Unit)? = null
    var onSeeAllAttractions: (() -> Unit)? = null
}

/** The fill of the page's cards and pills. */
internal fun areaCardFill(dark: Boolean): Color = SheetPalette.row(dark)

private fun groupedCount(n: Int): String = java.text.NumberFormat.getIntegerInstance().format(n)

/** Display temperature in the app's unit setting. */
internal fun areaTemp(celsius: Double): Int =
    if (Units.imperial.value) (celsius * 9.0 / 5.0 + 32.0).let { kotlin.math.round(it).toInt() }
    else kotlin.math.round(celsius).toInt()

internal fun areaTempUnit(): String = if (Units.imperial.value) "F" else "C"

/** Only http/https source links are ever opened: "httpfoo://evil" or "http:evil" are not links. */
internal fun areaLinkUrl(raw: String?): String? {
    val t = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    return if (t.startsWith("http://", ignoreCase = true) || t.startsWith("https://", ignoreCase = true)) t else null
}

/** Category suffix for an attraction card: no stray " · " when there is no rating. Null when blank. */
internal fun attractionCategoryText(rating: Double?, category: String?): String? {
    val c = category?.takeIf { it.isNotBlank() } ?: return null
    return if (rating != null) " · $c" else c
}

/** True when the About section has anything to show (a region line or loaded map weather). */
internal fun areaAboutVisible(place: Place, data: AreaSheetData, hasFacts: Boolean = false): Boolean {
    if (data.kind == app.vela.core.area.AreaKind.NEIGHBORHOOD) return false // Google's neighborhood sheet has no About block
    if (data.kind == app.vela.core.area.AreaKind.CONTINENT) return false // a continent has no region line and no single weather
    val region = data.regionLine ?: place.address
    return !region.isNullOrBlank() || data.now != null || hasFacts
}

/** Monthly-climate icon kind from a live weather code; mirrors core ClimateIcons.fromWeatherCode. */
internal fun areaWeatherKind(code: Int, cloudCover: Int?): WeatherIconKind =
    when (app.vela.core.weather.SkyPolicy.skyFor(code, cloudCover)) {
        app.vela.core.weather.Sky.CLEAR -> WeatherIconKind.SUNNY
        app.vela.core.weather.Sky.PARTLY -> WeatherIconKind.PARTLY_CLOUDY
        app.vela.core.weather.Sky.SNOW -> WeatherIconKind.SNOW
        app.vela.core.weather.Sky.RAIN, app.vela.core.weather.Sky.DRIZZLE, app.vela.core.weather.Sky.THUNDER ->
            WeatherIconKind.RAIN
        else -> WeatherIconKind.CLOUDY
    }

/** Condition word for a live weather code (same strings as the weather sheet). */
internal fun areaConditionRes(code: Int, cloudCover: Int?, isDay: Boolean): Int =
    when (app.vela.core.weather.SkyPolicy.skyFor(code, cloudCover)) {
        app.vela.core.weather.Sky.CLEAR -> if (isDay) R.string.weather_sky_clear else R.string.weather_sky_clear_night
        app.vela.core.weather.Sky.PARTLY -> if (isDay) R.string.weather_sky_partly else R.string.weather_sky_partly_night
        app.vela.core.weather.Sky.CLOUDY -> R.string.weather_sky_cloudy
        app.vela.core.weather.Sky.FOG -> R.string.weather_sky_fog
        app.vela.core.weather.Sky.DRIZZLE -> R.string.weather_sky_drizzle
        app.vela.core.weather.Sky.RAIN -> R.string.weather_sky_rain
        app.vela.core.weather.Sky.SNOW -> R.string.weather_sky_snow
        app.vela.core.weather.Sky.THUNDER -> R.string.weather_sky_thunder
    }

@Composable
fun AreaSheetBody(
    place: Place,
    data: AreaSheetData?,
    ink: Color,
    dim: Color,
    dark: Boolean,
    onOpenPlace: (Place) -> Unit,
    onPhotoTap: (Int) -> Unit,
) {
    // Without Google the sheet's own sections (photos, overview, month table, facts) come from open sources and fill in as each one answers.
    val kind = app.vela.core.area.AreaClassifier.classify(place)
    val vela = rememberVelaArea(place, kind)
    val velaPhotos = vela?.content?.photos.orEmpty()
    val photos = velaPhotos.ifEmpty { place.photoUrls }
    if (velaPhotos.isNotEmpty()) VelaAreaMosaic(velaPhotos, dim, onPhotoTap)
    else if (photos.isNotEmpty()) AreaPhotoMosaic(photos, dim, onPhotoTap)
    else if (vela != null && !vela.content.done && kind != app.vela.core.area.AreaKind.CONTINENT) VelaAreaPhotoPlaceholder(dim)
    val month = java.util.Calendar.getInstance().get(java.util.Calendar.MONTH) + 1
    val shown = if (vela != null) vela.content.mergeInto(data ?: app.vela.core.area.AreaSheetBuilder.build(place, currentMonth = month), month) else data
    AnimatedVisibility(visible = shown != null, enter = fadeIn(), exit = fadeOut()) {
        val d = shown ?: return@AnimatedVisibility
        Column(Modifier.animateContentSize()) {
            if (AreaSheetPolicy.hasSection(d, app.vela.core.area.AreaSection.DESCRIPTION)) {
                Spacer(Modifier.height(if (vela != null) 24.dp else 16.dp)); AreaDescriptionCard(d, ink, dim, dark, velaLook = vela != null)
            }
            if (AreaSheetPolicy.hasSection(d, app.vela.core.area.AreaSection.CLIMATE)) {
                Spacer(Modifier.height(16.dp)); AreaClimateCard(d, ink, dim, dark)
            }
            if (AreaSheetPolicy.hasSection(d, app.vela.core.area.AreaSection.HOTELS)) {
                Spacer(Modifier.height(16.dp)); AreaHotels(d, ink, dim, dark, onOpenPlace)
            }
            if (AreaSheetPolicy.hasSection(d, app.vela.core.area.AreaSection.ATTRACTIONS)) {
                Spacer(Modifier.height(16.dp)); AreaAttractions(d, ink, dim, dark, onOpenPlace)
            }
            val facts = vela?.content?.facts().orEmpty()
            if (areaAboutVisible(place, d, facts.isNotEmpty() || vela != null)) {
                Spacer(Modifier.height(if (vela != null) 24.dp else 16.dp)); AreaAbout(place, d, ink, dim, dark, facts, withButtons = vela != null)
            }
        }
    }
}

/** An area's photos: tiles of one height in a scrolling row, each about 78% of the sheet's width and a little taller than
 *  wide, so the next one shows at the right edge. */
internal fun areaPhotoTileDp(contentWidthDp: Float): Pair<Float, Float> = (contentWidthDp * 0.78f).let { it to it / 0.81f }

@Composable
private fun AreaPhotoMosaic(urls: List<String>, dim: Color, onPhotoTap: (Int) -> Unit) {
    val (tileW, tileH) = areaPhotoTileDp((LocalConfiguration.current.screenWidthDp - 32).toFloat())
    LazyRow(Modifier.fillMaxWidth().padding(top = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        items(urls.size, key = { "p$it" }) { i ->
            Box(Modifier.animateItem().size(width = tileW.dp, height = tileH.dp).clip(RoundedCornerShape(12.dp))
                .background(dim.copy(alpha = 0.2f)).dpadHighlight(RoundedCornerShape(12.dp))
                .clickable { onPhotoTap(i) }) {
                // Photos off means no remote photo loads, like the suppressed place photo strip.
                if (app.vela.ui.LoadPhotos.on.value) AsyncImage(model = areaImageModel(LocalContext.current, urls[i]), contentDescription = stringResource(R.string.place_photo_number, i + 1),
                    contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
            }
        }
    }
}

@Composable
private fun AreaDescriptionCard(data: AreaSheetData, ink: Color, dim: Color, dark: Boolean, velaLook: Boolean = false) {
    val desc = data.description ?: return
    val context = LocalContext.current
    var expanded by remember(data.place.id) { mutableStateOf(false) }
    val label = desc.sourceLabel?.takeIf { it.isNotBlank() }
    val url = areaLinkUrl(desc.sourceUrl)
    // The third line is cut at a word, with "…" right after it.
    var cut by remember(desc.text) { mutableStateOf<String?>(null) }
    Column(
        Modifier.fillMaxWidth().then(if (velaLook) Modifier.padding(horizontal = 4.dp) else Modifier).clip(RoundedCornerShape(16.dp)).background(areaCardFill(dark))
            .dpadHighlight(RoundedCornerShape(16.dp))
            .animateContentSize()
            .padding(horizontal = 16.dp, vertical = 14.dp),
    ) {
        Text(if (expanded) desc.text else cut ?: desc.text,
            style = if (velaLook) MaterialTheme.typography.bodyLarge.copy(fontSize = 16.sp, lineHeight = 24.sp) else MaterialTheme.typography.bodyMedium.copy(lineHeight = 20.sp), color = ink,
            maxLines = if (expanded) Int.MAX_VALUE else 3, overflow = TextOverflow.Ellipsis,
            onTextLayout = { r ->
                if (velaLook && !expanded && cut == null && r.hasVisualOverflow) {
                    val head = desc.text.substring(0, r.getLineEnd(2, visibleEnd = true)).trimEnd()
                    cut = head.substringBeforeLast(' ', head).trimEnd(',', ';', ':', '.', ' ', '-') + "…"
                }
            },
            modifier = Modifier.dpadHighlight(RoundedCornerShape(8.dp)).clickable { expanded = !expanded })
        if (label != null) {
            // The source label shows exactly once, below the text: a link only when the url is one.
            if (url != null) {
                Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.padding(top = 4.dp).dpadHighlight(RoundedCornerShape(4.dp))
                        .clickable { openSourceUrl(context, url) })
            } else {
                Text(label, style = MaterialTheme.typography.labelMedium, color = dim, modifier = Modifier.padding(top = 4.dp))
            }
        }
    }
}

/** Open a source link (already checked by [areaLinkUrl]); failures stay on the sheet. */
private fun openSourceUrl(context: android.content.Context, url: String) {
    runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
}

@Composable
private fun AreaClimateCard(data: AreaSheetData, ink: Color, dim: Color, dark: Boolean) {
    val table = data.climate ?: return
    var expanded by remember(data.place.id) { mutableStateOf(false) }
    val hasWater = table.waterCaption != null && table.rows.any { it.waterC != null }
    val hasPop = table.rows.any { it.popularity != null }
    val peak = app.vela.core.area.AreaSeasons.range(table.peakMonths)
    val off = app.vela.core.area.AreaSeasons.range(table.offMonths)
    // Seasons Vela works out from the table itself (no Google visit data) say what they are.
    val own = table.source != ClimateSource.SEARCH && !hasPop
    Column(
        Modifier.fillMaxWidth().padding(horizontal = 4.dp).clip(RoundedCornerShape(16.dp)).background(areaCardFill(dark))
            .animateContentSize()
            .padding(start = 12.dp, end = 12.dp, top = 8.dp, bottom = 12.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(Sym.Schedule, contentDescription = null, tint = ink, modifier = Modifier.size(20.dp))
            Spacer(Modifier.width(6.dp))
            Text(stringResource(R.string.area_when_to_visit), style = MaterialTheme.typography.titleMedium, color = ink, modifier = Modifier.weight(1f))
            Box(Modifier.size(32.dp).clip(CircleShape).background(dim.copy(alpha = 0.15f))
                .dpadHighlight(CircleShape).clickable { expanded = !expanded }, contentAlignment = Alignment.Center) {
                Icon(if (expanded) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore,
                    contentDescription = stringResource(if (expanded) R.string.area_collapse else R.string.area_expand), tint = ink, modifier = Modifier.size(20.dp))
            }
        }
        if (expanded) {
            val season = MaterialTheme.typography.bodyMedium.copy(fontSize = 15.sp, lineHeight = 22.sp)
            if (peak != null || off != null) Column(Modifier.padding(start = 26.dp, top = 4.dp)) {
                if (peak != null) AreaSeasonLine(if (own) R.string.vela_area_best_months else R.string.area_peak_season, peak, if (own) R.string.vela_area_best_desc else R.string.area_peak_desc, if (dark) Color(0xFF6DD58C) else Color(0xFF1E8E3E), ink, season)
                if (peak != null && off != null) Spacer(Modifier.height(11.dp))
                if (off != null) AreaSeasonLine(if (own) R.string.vela_area_hard_months else R.string.area_off_season, off, if (own) R.string.vela_area_hard_desc else R.string.area_off_desc, if (dark) Color(0xFFF2B8B5) else Color(0xFFB3261E), ink, season)
            }
            Row(Modifier.padding(top = if (peak != null || off != null) 18.dp else 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Filled.WbSunny, contentDescription = null, tint = ink, modifier = Modifier.size(20.dp))
                Spacer(Modifier.width(6.dp))
                Text(stringResource(if (hasPop) R.string.area_weather_popularity else R.string.area_weather), style = MaterialTheme.typography.titleMedium, color = ink)
            }
            Row(Modifier.fillMaxWidth().padding(top = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                Spacer(Modifier.weight(MONTH_W))
                Text(stringResource(R.string.area_avg_temp, areaTempUnit()), style = MaterialTheme.typography.labelMedium, color = dim, maxLines = 1, softWrap = false, modifier = Modifier.weight(TEMP_W))
                if (hasPop) Box(Modifier.weight(POP_W), contentAlignment = Alignment.Center) {
                    Text(stringResource(R.string.area_popularity), style = MaterialTheme.typography.labelMedium, color = dim, maxLines = 1, softWrap = false,
                        modifier = Modifier.wrapContentWidth(Alignment.CenterHorizontally, unbounded = true))
                }
            }
            table.rows.forEach { row ->
                Row(Modifier.fillMaxWidth().height(47.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(app.vela.core.area.ClimateOrder.monthFull.getOrNull(row.month - 1) ?: row.monthLabel,
                        style = MaterialTheme.typography.bodyMedium, color = ink, maxLines = 1, softWrap = false, modifier = Modifier.weight(MONTH_W))
                    Row(Modifier.weight(TEMP_W), verticalAlignment = Alignment.CenterVertically) {
                        AreaMonthIcon(app.vela.core.area.MonthIcons.spec(row), dark, 20.dp)
                        Spacer(Modifier.width(8.dp))
                        Text(areaTempPair(row.highC, row.lowC), style = MaterialTheme.typography.bodyMedium, color = ink, maxLines = 1, softWrap = false)
                    }
                    if (hasPop) Box(Modifier.weight(POP_W), contentAlignment = Alignment.Center) {
                        row.popularity?.coerceIn(1, 3)?.let { AreaPopularityDots(it, dark) }
                    }
                }
            }
            Text(
                if (table.note != null) stringResource(R.string.vela_area_source_note, table.note!!) + " · " + stringResource(if (table.source == ClimateSource.NASA_POWER) R.string.vela_area_source_nasa else R.string.area_source_open_meteo)
                else stringResource(when (table.source) { ClimateSource.SEARCH -> R.string.area_source_google_weather; ClimateSource.NASA_POWER -> R.string.vela_area_source_nasa; else -> R.string.area_source_open_meteo }),
                style = MaterialTheme.typography.labelSmall, color = dim,
                modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
                textAlign = androidx.compose.ui.text.style.TextAlign.Center,
            )
            if (hasPop) Text(
                stringResource(R.string.area_source_travel),
                style = MaterialTheme.typography.labelSmall, color = dim,
                modifier = Modifier.fillMaxWidth().padding(top = 2.dp),
                textAlign = androidx.compose.ui.text.style.TextAlign.Center,
            )
        }
    }
    // The water temperatures are a card of their own under the table, since a third column does not fit a narrow phone. They fold away with it.
    if (expanded && hasWater) { Spacer(Modifier.height(8.dp)); AreaWaterCard(table, ink, dim, dark) }
}

/** "4° / -0°": a low that rounds to zero from below keeps Google's minus sign (Reykjavik November 4° / -0°). */
internal fun areaTempPair(highC: Double, lowC: Double): String {
    fun one(c: Double): String {
        val n = areaTemp(c)
        // "-0" only when the SHOWN value is just below zero: in Fahrenheit a Celsius below zero is not.
        val shown = if (Units.imperial.value) c * 9.0 / 5.0 + 32.0 else c
        return if (n == 0 && shown < 0.0) "-0°" else "$n°"
    }
    return "${one(highC)} / ${one(lowC)}"
}

@Composable
private fun AreaSeasonLine(label: Int, range: String, desc: Int, tint: Color, ink: Color, style: androidx.compose.ui.text.TextStyle) {
    Text(buildAnnotatedString {
        pushStyle(androidx.compose.ui.text.SpanStyle(color = tint)); append(stringResource(label)); pop()
        pushStyle(androidx.compose.ui.text.SpanStyle(color = ink)); append(" · "); pop()
        pushStyle(androidx.compose.ui.text.SpanStyle(color = ink, fontWeight = androidx.compose.ui.text.font.FontWeight.Bold)); append(range); pop()
    }, style = style)
    Text(stringResource(desc), style = style, color = ink)
}

/** How crowded a month is, one to three dots. */
@Composable
private fun AreaPopularityDots(filled: Int, dark: Boolean) {
    val on = if (dark) Color(0xFF58B9C9) else Color(0xFF1A8CA0)
    val off = if (dark) Color(0xFF303030) else Color(0xFFDADCE0)
    Row(horizontalArrangement = Arrangement.spacedBy(2.5.dp)) {
        repeat(3) { i -> Box(Modifier.size(10.dp).clip(CircleShape).background(if (i < filled) on else off)) }
    }
}

/** The water temperature of each month, in two columns. */
@Composable
private fun AreaWaterCard(table: app.vela.core.area.ClimateTable, ink: Color, dim: Color, dark: Boolean) {
    val rows = table.rows.filter { it.waterC != null }
    Column(
        Modifier.fillMaxWidth().padding(horizontal = 4.dp).clip(RoundedCornerShape(16.dp)).background(areaCardFill(dark))
            .padding(horizontal = 12.dp, vertical = 10.dp),
    ) {
        Text(stringResource(R.string.area_water_title, areaTempUnit()), style = MaterialTheme.typography.titleSmall, color = ink)
        Row(Modifier.fillMaxWidth().padding(top = 6.dp)) {
            rows.chunked((rows.size + 1) / 2).forEachIndexed { c, part ->
                Column(Modifier.weight(1f).padding(start = if (c == 0) 0.dp else 16.dp)) {
                    part.forEach { r ->
                        Row(Modifier.fillMaxWidth().padding(vertical = 2.dp)) {
                            Text(r.monthLabel, style = MaterialTheme.typography.bodyMedium, color = dim, modifier = Modifier.weight(1f))
                            Text("${areaTemp(r.waterC ?: 0.0)}°", style = MaterialTheme.typography.bodyMedium, color = ink)
                        }
                    }
                }
            }
        }
        Text(stringResource(R.string.area_water_caption, table.waterCaption.orEmpty()), style = MaterialTheme.typography.labelSmall, color = dim,
            modifier = Modifier.fillMaxWidth().padding(top = 6.dp), textAlign = androidx.compose.ui.text.style.TextAlign.Center)
    }
}

// Column shares of the table's inner width, (month, icon and temperatures, popularity).
private const val MONTH_W = 0.335f
private const val TEMP_W = 0.46f
private const val POP_W = 0.205f

/** The WMO code whose glyph stands for a month's [kind] (SkyPolicy.skyFor maps it back). */
internal fun areaGlyphCode(kind: WeatherIconKind): Int = when (kind) {
    WeatherIconKind.SUNNY -> 0
    WeatherIconKind.PARTLY_CLOUDY -> 2
    WeatherIconKind.CLOUDY -> 3
    WeatherIconKind.RAIN -> 63
    WeatherIconKind.SNOW -> 73
}

internal fun weatherIcon(kind: WeatherIconKind) = when (kind) {
    WeatherIconKind.SUNNY -> Icons.Filled.WbSunny
    WeatherIconKind.PARTLY_CLOUDY -> Icons.Filled.WbCloudy
    WeatherIconKind.CLOUDY -> Icons.Filled.Cloud
    WeatherIconKind.RAIN -> Icons.Filled.Umbrella
    WeatherIconKind.SNOW -> Icons.Filled.AcUnit
}

@Composable
private fun AreaHotels(data: AreaSheetData, ink: Color, dim: Color, dark: Boolean, onOpenPlace: (Place) -> Unit) {
    Text(stringResource(R.string.area_where_to_stay), style = MaterialTheme.typography.titleLarge, color = ink)
    val ci = data.hotels.firstNotNullOfOrNull { it.checkIn }
    val co = data.hotels.firstNotNullOfOrNull { it.checkOut }
    if (ci != null && co != null) {
        // "Prices for Dec 6 to 7" (same month) or "Dec 30 to Jan 2".
        val words = app.vela.core.area.AreaText.priceRangeWords(ci, co)
        Text(
            stringResource(R.string.area_prices_for, words?.first ?: ci, words?.second ?: co),
            style = MaterialTheme.typography.bodyMedium, color = dim, modifier = Modifier.padding(top = 4.dp),
        )
    }
    LazyRow(Modifier.fillMaxWidth().padding(top = 12.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        items(data.hotels, key = { it.place.id }) { offer -> Box(Modifier.animateItem()) { AreaHotelCard(offer, ink, dim, onOpenPlace) } }
    }
    AreaSeeAllPill(stringResource(R.string.area_see_all_hotels), dark) { AreaSheetHolder.onSeeAllHotels?.invoke() }
}

@Composable
private fun AreaHotelCard(offer: HotelOffer, ink: Color, dim: Color, onOpenPlace: (Place) -> Unit) {
    Column(Modifier.width(176.dp).dpadHighlight(RoundedCornerShape(16.dp)).clickable { onOpenPlace(offer.place) }) {
        Box(Modifier.size(176.dp).clip(RoundedCornerShape(16.dp)).background(dim.copy(alpha = 0.2f))) {
            if (app.vela.ui.LoadPhotos.on.value) offer.photoUrl?.let { AsyncImage(model = it, contentDescription = offer.name, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize()) }
            offer.priceText?.takeIf { it.isNotBlank() }?.let { price ->
                Text(price, style = MaterialTheme.typography.labelLarge, color = Color.White,
                    modifier = Modifier.padding(8.dp).clip(RoundedCornerShape(6.dp)).background(Color.Black.copy(alpha = 0.7f)).padding(horizontal = 8.dp, vertical = 3.dp))
            }
        }
        Text(offer.name, style = MaterialTheme.typography.bodyMedium, color = ink, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 8.dp))
        AreaRatingLine(offer.rating, offer.reviewCount, dim)
        // The normalized class first ("2-star hotel"): the raw label
        // ("3 stars") only when no count parsed.
        (offer.starCount?.let { stringResource(R.string.area_hotel_stars, it) } ?: offer.starClass)?.let {
            Text(it, style = MaterialTheme.typography.bodySmall, color = dim)
        }
    }
}

@Composable
internal fun AreaAttractionLine(rating: Double?, count: Int?, category: String?, dim: Color) {
    // One line: "3.9 star-glyph (3.2K) · Farm", ellipsized.
    if (rating == null) {
        attractionCategoryText(null, category)?.let {
            Text(it, style = MaterialTheme.typography.bodySmall, color = dim,
                maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 2.dp))
        }
        return
    }
    val line = buildAnnotatedString {
        append(String.format(Locale.US, "%.1f", rating))
        append(" ")
        appendInlineContent("star", "[star]")
        if (count != null) append(" (${app.vela.core.area.AreaText.countShort(count)})")
        attractionCategoryText(rating, category)?.let { append(it) }
    }
    Text(
        line,
        style = MaterialTheme.typography.bodySmall,
        color = dim,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        inlineContent = mapOf(
            "star" to androidx.compose.foundation.text.InlineTextContent(
                androidx.compose.ui.text.Placeholder(14.sp, 14.sp, androidx.compose.ui.text.PlaceholderVerticalAlign.TextCenter),
            ) { Icon(Icons.Filled.Star, contentDescription = null, tint = dim, modifier = Modifier.fillMaxSize()) },
        ),
        modifier = Modifier.padding(top = 2.dp),
    )
}

@Composable
internal fun AreaRatingLine(rating: Double?, count: Int?, dim: Color) {
    if (rating == null) return
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 2.dp)) {
        Text(String.format(Locale.US, "%.1f", rating), style = MaterialTheme.typography.bodySmall, color = dim)
        Icon(Icons.Filled.Star, contentDescription = null, tint = dim, modifier = Modifier.size(14.dp).padding(start = 2.dp))
        if (count != null) Text(" (${groupedCount(count)})", style = MaterialTheme.typography.bodySmall, color = dim)
    }
}

@Composable
private fun AreaAttractions(data: AreaSheetData, ink: Color, dim: Color, dark: Boolean, onOpenPlace: (Place) -> Unit) {
    Text(stringResource(R.string.area_fan_favorites), style = MaterialTheme.typography.titleLarge, color = ink)
    Text(stringResource(R.string.area_attractions_subtitle), style = MaterialTheme.typography.bodyMedium, color = dim, modifier = Modifier.padding(top = 4.dp))
    LazyRow(Modifier.fillMaxWidth().padding(top = 12.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        items(data.attractions, key = { it.id }) { p -> Box(Modifier.animateItem()) { AreaAttractionCard(p, ink, dim, onOpenPlace) } }
    }
    AreaSeeAllPill(stringResource(R.string.area_see_all_attractions), dark) { AreaSheetHolder.onSeeAllAttractions?.invoke() }
}

@Composable
private fun AreaAttractionCard(p: Place, ink: Color, dim: Color, onOpenPlace: (Place) -> Unit) {
    Column(Modifier.width(176.dp).dpadHighlight(RoundedCornerShape(16.dp)).clickable { onOpenPlace(p) }) {
        Box(Modifier.size(176.dp).clip(RoundedCornerShape(16.dp)).background(dim.copy(alpha = 0.2f))) {
            if (app.vela.ui.LoadPhotos.on.value) p.photoUrls.firstOrNull()?.let { AsyncImage(model = it, contentDescription = p.name, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize()) }
        }
        Text(p.name, style = MaterialTheme.typography.bodyMedium, color = ink, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 8.dp))
        AreaAttractionLine(p.rating, p.reviewCount, p.category, dim)
    }
}

@Composable
private fun AreaSeeAllPill(label: String, dark: Boolean, onClick: () -> Unit) {
    val fill = areaCardFill(dark)
    Row(Modifier.fillMaxWidth().padding(top = 16.dp).height(48.dp).clip(CircleShape).background(fill)
        .dpadHighlight(CircleShape).clickable(onClick = onClick), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center) {
        Text(label, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
        Icon(Sym.ChevronRight, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(18.dp))
    }
}

@Composable
private fun AreaAbout(place: Place, data: AreaSheetData, ink: Color, dim: Color, dark: Boolean, facts: List<app.vela.core.area.VelaAreaFact> = emptyList(), withButtons: Boolean = false) {
    val region = data.regionLine ?: place.address
    val now = data.now
    if (region.isNullOrBlank() && now == null && facts.isEmpty() && !withButtons) return
    Text(stringResource(R.string.area_about), style = MaterialTheme.typography.titleLarge, color = ink)
    if (!region.isNullOrBlank()) AreaAboutRow(Sym.Place, region, ink, dark, top = true)
    if (now != null) AreaAboutRow(weatherIcon(areaWeatherKind(now.code, now.cloudCover)),
        areaWeatherLine(
            // A country's weather is read at its capital, so the line says where; a city or region is the place itself.
            now.placeName,
            "${areaTemp(now.tempC)}°${areaTempUnit()}", stringResource(areaConditionRes(now.code, now.cloudCover, now.isDay))),
        ink, dark, top = region.isNullOrBlank())
    VelaAreaFactsCard(facts, ink, dim, dark, top = region.isNullOrBlank() && now == null)
    if (withButtons) {
        // Google's row of pills under About. Without Google "Add a missing place" opens an OpenStreetMap note at the area's point.
        val ctx = LocalContext.current
        androidx.compose.foundation.layout.Spacer(Modifier.height(12.dp))
        VelaAreaPill(AddPlacePin, stringResource(R.string.vela_area_add_place), ink, dark) {
            openSourceUrl(ctx, "https://www.openstreetmap.org/note/new#map=10/${place.location.lat}/${place.location.lng}")
        }
    }
}

/** "Add a missing place" as Google draws the idea, a solid pin with a plus at its foot: the pin is Material Icons
 *  "location_on" (Apache License 2.0), the plus two bars of the pin's weight. */
private val AddPlacePin: androidx.compose.ui.graphics.vector.ImageVector by lazy {
    androidx.compose.ui.graphics.vector.ImageVector.Builder("AddPlacePin", 24.dp, 24.dp, 24f, 24f)
        .addPath(
            androidx.compose.ui.graphics.vector.addPathNodes(
                "M12,2C8.13,2 5,5.13 5,9c0,5.25 7,13 7,13s7,-7.75 7,-13c0,-3.87 -3.13,-7 -7,-7z" +
                    "M12,11.5c-1.38,0 -2.5,-1.12 -2.5,-2.5s1.12,-2.5 2.5,-2.5 2.5,1.12 2.5,2.5 -1.12,2.5 -2.5,2.5z" +
                    "M18.5,15.5h2v3h3v2h-3v3h-2v-3h-3v-2h3z",
            ),
            fill = androidx.compose.ui.graphics.SolidColor(Color.Black),
        )
        .build()
}

/** The About card's weather text: "Lisbon · 59°F · Cloudy", without the place when there is none to name. */
internal fun areaWeatherLine(placeName: String?, temp: String, condition: String): String =
    listOfNotNull(placeName?.takeIf { it.isNotBlank() }, temp, condition).joinToString(" · ")

@Composable
private fun AreaAboutRow(icon: androidx.compose.ui.graphics.vector.ImageVector, text: String, ink: Color, dark: Boolean, top: Boolean) {
    Row(
        Modifier.fillMaxWidth().padding(top = if (top) 12.dp else 2.dp)
            .clip(RoundedCornerShape(16.dp)).background(areaCardFill(dark))
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, contentDescription = null, tint = ink, modifier = Modifier.size(24.dp))
        Spacer(Modifier.width(10.dp))
        Text(text, style = MaterialTheme.typography.bodyMedium, color = ink)
    }
}
