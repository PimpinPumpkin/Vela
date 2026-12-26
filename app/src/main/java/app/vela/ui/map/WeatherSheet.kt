package app.vela.ui.map

import android.content.Intent
import android.content.res.Configuration
import android.net.Uri
import android.text.format.DateFormat
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import app.vela.R
import app.vela.core.weather.Sky
import app.vela.core.weather.WeatherPolicy
import app.vela.data.MapWeather
import app.vela.ui.HideExternalLinks
import app.vela.ui.SheetPalette
import app.vela.ui.dpadHighlight
import app.vela.ui.icons.Sym
import app.vela.ui.theme.isAppInDarkTheme
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/** The weather sheet covers a little less of the window than a warning's page. */
private const val WEATHER_SHEET_FRAC = 0.46f

private const val AQ_ABOUT_URL = "https://open-meteo.com/en/docs/air-quality-api"

/**
 * The weather's page, opened by a tap on the card: the town, the temperature beside its icon, the condition and what it feels like,
 * the day's high and low, the next hours, and the air quality. The numbers come with the card's own request.
 */
@Composable
internal fun BoxScope.WeatherSheetHost(allowed: Boolean, onRecenter: () -> Unit) {
    val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            MapWeather.onForeground()
            MapWeather.startPolling()
            try { kotlinx.coroutines.awaitCancellation() } finally { MapWeather.stopPolling() }
        }
    }
    val open = MapWeather.sheetOpen.value
    LaunchedEffect(allowed) { if (!allowed) MapWeather.sheetOpen.value = false }
    val now = MapWeather.now.value
    // The page follows the card: a new area loads that area's forecast.
    LaunchedEffect(open, now) { if (open && allowed) MapWeather.loadDetail() }
    var last by remember { mutableStateOf(now) } // what the page shows while it slides away
    if (now != null) last = now
    val landscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
    val shown = open && allowed && now != null
    if (shown) BackHandler { MapWeather.sheetOpen.value = false }
    AnimatedVisibility(
        shown, Modifier.align(if (landscape) Alignment.BottomStart else Alignment.BottomCenter),
        enter = slideInVertically { it }, exit = slideOutVertically { it },
    ) { last?.let { WeatherPage(it, onRecenter) { MapWeather.sheetOpen.value = false } } }
}

@Composable
private fun WeatherPage(now: MapWeather.Now, onRecenter: () -> Unit, closeSheet: () -> Unit) {
    val cfg = LocalConfiguration.current
    val landscape = cfg.orientation == Configuration.ORIENTATION_LANDSCAPE
    val dark = isAppInDarkTheme()
    val ink = SheetPalette.ink(dark)
    val dim = SheetPalette.dim(dark)
    val density = LocalDensity.current
    val windowH = with(density) { LocalView.current.height.toDp() }
    val sheetH: Dp = if (landscape) windowH * 0.92f else windowH * WEATHER_SHEET_FRAC
    val detail = MapWeather.detail.value
    val failed = MapWeather.detailFailed.value

    Column(horizontalAlignment = Alignment.End) {
    if (!landscape) FloatingActionButton(
        onClick = onRecenter,
        shape = mapButtonShape,
        containerColor = mapButtonColor(dark), contentColor = mapButtonInk(dark),
        modifier = Modifier.padding(end = 16.dp, bottom = 16.dp).dpadHighlight(mapButtonShape),
    ) { LocateGlyph(dark) }
    Surface(
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
        color = SheetPalette.bg(dark),
        contentColor = ink,
        shadowElevation = 8.dp,
        modifier = Modifier
            .align(Alignment.CenterHorizontally)
            .widthIn(max = if (landscape) HAZARD_SHEET_LANDSCAPE_WIDTH else 600.dp)
            .fillMaxWidth()
            .height(sheetH),
    ) {
        Column(Modifier.fillMaxWidth()) {
            Box(Modifier.fillMaxWidth().padding(top = 8.dp), contentAlignment = Alignment.Center) {
                Box(Modifier.size(width = 32.dp, height = 4.dp).clip(CircleShape).background(dim.copy(alpha = 0.5f)))
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth().padding(start = 20.dp, end = 12.dp, top = 4.dp),
            ) {
                Text(
                    detail?.title ?: stringResource(R.string.weather_sheet_title_fallback),
                    fontSize = 22.sp,
                    lineHeight = 28.sp,
                    color = ink,
                    maxLines = 1,
                    modifier = Modifier.weight(1f),
                )
                Box(
                    Modifier
                        .size(32.dp)
                        .clip(CircleShape)
                        .background(SheetPalette.row(dark))
                        .dpadHighlight(CircleShape)
                        .clickable { closeSheet() },
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(Sym.Close, contentDescription = stringResource(R.string.weather_sheet_close), tint = ink, modifier = Modifier.size(18.dp))
                }
            }
            Column(
                Modifier
                    .weight(1f)
                    .verticalScroll(rememberScrollState())
                    .navigationBarsPadding()
                    .padding(start = 16.dp, end = 16.dp, top = 2.dp, bottom = 8.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                // The hero shows the chip's own reading at once; the hours and the rest follow.
                val tempC = detail?.tempC ?: now.tempC
                val code = detail?.code ?: now.code
                val cover = detail?.cloudCover ?: now.cloudCover
                val isDay = detail?.isDay ?: now.isDay
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.Center) {
                    Text(temperatureLabel(tempC), fontSize = 48.sp, lineHeight = 50.sp, fontWeight = FontWeight.Light, color = ink)
                    Spacer(Modifier.width(10.dp))
                    WeatherGlyph(code, cover, isDay, Modifier.size(44.dp))
                }
                val sky = conditionText(skyOf(code, cover), isDay)
                val feels = detail?.feelsC?.let { WeatherPolicy.displayTemp(it, weatherUsesF()) }
                Text(
                    if (feels != null) stringResource(R.string.weather_sheet_condition_feels, sky, feels.toString()) else sky,
                    fontSize = 12.sp,
                    lineHeight = 16.sp,
                    color = dim,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.padding(top = 8.dp),
                )
                val hi = detail?.highC
                val lo = detail?.lowC
                if (hi != null && lo != null) {
                    val f = weatherUsesF()
                    Text(
                        stringResource(R.string.weather_sheet_high_low, WeatherPolicy.displayTemp(hi, f).toString(), WeatherPolicy.displayTemp(lo, f).toString()),
                        fontSize = 12.sp,
                        lineHeight = 16.sp,
                        color = dim,
                        modifier = Modifier.padding(top = 6.dp),
                    )
                }
                Spacer(Modifier.height(11.dp))
                val shownAq = detail?.aq ?: now.aq
                if (detail == null) {
                    Text(
                        stringResource(if (failed) R.string.weather_sheet_unavailable else R.string.weather_sheet_loading),
                        fontSize = 15.sp,
                        color = dim,
                        modifier = Modifier.padding(vertical = 18.dp),
                    )
                    shownAq?.let { aq ->
                        AirQualityCard(aq.color, if (aq.value != null) stringResource(R.string.weather_sheet_aq_line, aq.category, aq.value!!) else aq.category, dark, ink, dim)
                    }
                } else {
                    HourStrip(detail, dark, ink, dim)
                    shownAq?.let { aq ->
                        Spacer(Modifier.height(10.dp))
                        AirQualityCard(aq.color, if (aq.value != null) stringResource(R.string.weather_sheet_aq_line, aq.category, aq.value!!) else aq.category, dark, ink, dim)
                    }
                    AboutLink(dark)
                }
                Spacer(Modifier.height(16.dp))
            }
        }
    }
    }
}

@Composable
private fun HourStrip(detail: MapWeather.Detail, dark: Boolean, ink: Color, dim: Color) {
    val ctx = LocalContext.current
    val is24 = DateFormat.is24HourFormat(ctx)
    val pattern = DateFormat.getBestDateTimePattern(Locale.getDefault(), if (is24) "H" else "ha")
    val zone = TimeZone.getTimeZone("GMT").also { it.rawOffset = detail.utcOffsetS * 1000 }
    val fmt = java.text.SimpleDateFormat(pattern, Locale.getDefault()).also { it.timeZone = zone }
    val f = weatherUsesF()
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(SheetPalette.row(dark))
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = 2.dp, vertical = 10.dp),
    ) {
        HourColumn("${WeatherPolicy.displayTemp(detail.tempC, f)}°", detail.code, detail.cloudCover, detail.isDay, stringResource(R.string.weather_sheet_now), ink, ink)
        for (h in detail.hours) {
            HourColumn("${WeatherPolicy.displayTemp(h.tempC, f)}°", h.code, h.cloudCover, h.isDay, fmt.format(Date(h.timeMs)), dim, ink)
        }
    }
}

@Composable
private fun HourColumn(temp: String, code: Int, cover: Int?, isDay: Boolean, label: String, labelInk: Color, tempInk: Color) {
    Column(Modifier.width(42.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Text(temp, fontSize = 14.sp, lineHeight = 18.sp, color = tempInk, maxLines = 1)
        Spacer(Modifier.height(10.dp))
        WeatherGlyph(code, cover, isDay, Modifier.size(22.dp))
        Spacer(Modifier.height(8.dp))
        Text(label, fontSize = 12.sp, lineHeight = 16.sp, color = labelInk, maxLines = 1)
    }
}

@Composable
private fun AirQualityCard(dotColor: Long, line: String, dark: Boolean, ink: Color, dim: Color) {
    val ctx = LocalContext.current
    val linkOk = !HideExternalLinks.on.value
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(SheetPalette.row(dark))
            .then(if (linkOk) Modifier.dpadHighlight(RoundedCornerShape(16.dp)).clickable { openAbout(ctx) } else Modifier)
            .padding(start = 12.dp, end = 12.dp, top = 8.dp, bottom = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(stringResource(R.string.weather_sheet_air_quality), fontSize = 12.sp, lineHeight = 16.sp, color = dim)
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 2.dp)) {
                Box(Modifier.size(8.dp).background(Color(dotColor), CircleShape))
                Spacer(Modifier.width(6.dp))
                Text(line, fontSize = 16.sp, lineHeight = 20.sp, color = ink)
            }
        }
        if (linkOk) Icon(Sym.ChevronRight, contentDescription = null, tint = ink, modifier = Modifier.size(20.dp))
    }
}

@Composable
private fun AboutLink(dark: Boolean) {
    if (HideExternalLinks.on.value) return
    val ctx = LocalContext.current
    val teal = if (dark) Color(0xFF58B9CA) else Color(0xFF00796B)
    Text(
        stringResource(R.string.weather_sheet_aq_about),
        fontSize = 12.sp,
        lineHeight = 16.sp,
        color = teal,
        textDecoration = TextDecoration.Underline,
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 12.dp)
            .dpadHighlight(RoundedCornerShape(4.dp))
            .clickable { openAbout(ctx) },
    )
}

private fun openAbout(ctx: android.content.Context) {
    runCatching { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(AQ_ABOUT_URL)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
}

@Composable
private fun conditionText(sky: Sky, isDay: Boolean): String = stringResource(
    when (sky) {
        Sky.CLEAR -> if (isDay) R.string.weather_sky_clear else R.string.weather_sky_clear_night
        Sky.PARTLY -> if (isDay) R.string.weather_sky_partly else R.string.weather_sky_partly_night
        Sky.CLOUDY -> R.string.weather_sky_cloudy
        Sky.FOG -> R.string.weather_sky_fog
        Sky.DRIZZLE -> R.string.weather_sky_drizzle
        Sky.RAIN -> R.string.weather_sky_rain
        Sky.SNOW -> R.string.weather_sky_snow
        Sky.THUNDER -> R.string.weather_sky_thunder
    },
)
