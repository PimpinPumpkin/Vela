package app.vela.ui.map

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.vela.data.MapWeather
import app.vela.ui.WeatherHazards
import app.vela.ui.dpadHighlight
import app.vela.core.weather.Sky
import app.vela.core.weather.SkyPolicy
import app.vela.core.weather.WeatherPolicy
import app.vela.ui.theme.isAppInDarkTheme
import kotlin.math.cos
import kotlin.math.sin

/** The weather card under the category chips of the browse map, in portrait. */
@Composable
internal fun BareMapWeather(state: MapUiState, clear: Boolean) {
    if (clear && state.selected == null && state.results.isEmpty() && !state.directionsOpen && !app.vela.ui.DrivingMode.on.value) WeatherChip(Modifier.padding(top = 22.dp))
}

/** The condition's icon and the temperature, the air quality under it, and with weather warnings on the rain or snow. Nothing until
 *  [MapWeather] has a reading. */
@Composable
internal fun WeatherChip(modifier: Modifier = Modifier, onClick: () -> Unit = { MapWeather.sheetOpen.value = true }) {
    val reading = MapWeather.now.value?.takeIf { MapWeather.on.value }
    // The last reading stays drawn while the card fades out: it never pops in or out.
    val kept = remember { arrayOfNulls<MapWeather.Now>(1) }
    if (reading != null) kept[0] = reading
    AnimatedVisibility(visible = reading != null, enter = fadeIn(tween(250)), exit = fadeOut(tween(100))) {
        kept[0]?.let { WeatherCard(it, modifier, onClick) }
    }
}

@Composable
private fun WeatherCard(now: MapWeather.Now, modifier: Modifier, onClick: () -> Unit) {
    val dark = isAppInDarkTheme()
    val ink = if (dark) Color(0xFFE8EAED) else Color(0xFF1F1F1F)
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(12.dp),
        color = if (dark) Color(0xFF2A2B2E) else Color.White,
        contentColor = ink,
        shadowElevation = if (dark) 0.dp else 2.dp,
        modifier = modifier.dpadHighlight(RoundedCornerShape(12.dp)),
    ) {
        Column(Modifier.padding(start = 6.dp, end = 7.dp, top = 5.dp, bottom = 6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                WeatherGlyph(now.code, now.cloudCover, now.isDay, Modifier.size(18.dp))
                Spacer(Modifier.width(4.dp))
                Text(
                    temperatureLabel(now.tempC),
                    style = MaterialTheme.typography.titleSmall.copy(fontSize = 14.sp, lineHeight = 18.sp, fontWeight = FontWeight.Medium),
                )
            }
            now.aq?.let { aq ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.padding(start = 2.dp, end = 4.dp).size(6.dp).background(Color(aq.color), CircleShape))
                    Text(
                        if (aq.value != null) aq.value.toString() + " " + aq.label else aq.label + " " + aq.category,
                        style = MaterialTheme.typography.labelSmall.copy(fontSize = 11.sp, lineHeight = 14.sp, fontWeight = FontWeight.Normal),
                    )
                }
            }
            if (WeatherHazards.on.value) {
                val precip = WeatherPolicy.precipLabel(now.precipMm, now.snowCm, app.vela.ui.Units.imperial.value)
                if (precip != null) {
                    // Snow's white dot would vanish on the light card, so it is a pale gray there.
                    val snowDot = if (dark) Color.White else Color(0xFFBDC1C6)
                    val dotColor = if (precip.kind == WeatherPolicy.PrecipKind.SNOW) snowDot else Color(0xFF8AB4F8)
                    val labelText = when (precip.kind) {
                        WeatherPolicy.PrecipKind.RAIN -> androidx.compose.ui.res.stringResource(app.vela.R.string.weather_precip_rain, precip.amountText)
                        WeatherPolicy.PrecipKind.SNOW -> androidx.compose.ui.res.stringResource(app.vela.R.string.weather_precip_snow, precip.amountText)
                        WeatherPolicy.PrecipKind.DRY -> androidx.compose.ui.res.stringResource(app.vela.R.string.weather_precip_dry)
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.padding(start = 2.dp, end = 4.dp).size(6.dp).background(dotColor, CircleShape))
                        Text(
                            labelText,
                            style = MaterialTheme.typography.labelSmall.copy(fontSize = 11.sp, lineHeight = 14.sp, fontWeight = FontWeight.Normal),
                        )
                    }
                }
            }
        }
    }
}

/** Whole degrees, in the scale the reader's country uses. */
internal fun temperatureLabel(c: Double): String = "${WeatherPolicy.displayTemp(c, weatherUsesF())}°"

/** Fahrenheit where the weather is reported in it (the phone region), else Celsius. */
internal fun weatherUsesF(): Boolean {
    val country = android.content.res.Resources.getSystem().configuration.locales.get(0)?.country
    return country in setOf("US", "BS", "BZ", "KY", "PW", "LR", "FM", "MH")
}

internal fun skyOf(code: Int, cloudCover: Int?): Sky = SkyPolicy.skyFor(code, cloudCover)

/** The weather icons, drawn: a scalloped yellow sun (a pale moon at night), a white
 *  cloud in front of it, and blue rain, white snow or a yellow bolt under the cloud. */
@Composable
internal fun WeatherGlyph(code: Int, cloudCover: Int?, isDay: Boolean, modifier: Modifier) {
    val sky = skyOf(code, cloudCover)
    Canvas(modifier) {
        val s = size.minDimension
        when (sky) {
            Sky.CLEAR -> if (isDay) sun(Offset(s * 0.5f, s * 0.5f), s * 0.42f) else moon(Offset(s * 0.5f, s * 0.5f), s * 0.38f)
            Sky.PARTLY -> {
                if (isDay) sun(Offset(s * 0.42f, s * 0.4f), s * 0.36f) else moon(Offset(s * 0.42f, s * 0.38f), s * 0.32f)
                cloud(Offset(s * 0.62f, s * 0.72f), s * 0.5f)
            }
            Sky.CLOUDY -> cloud(Offset(s * 0.5f, s * 0.58f), s * 0.9f)
            Sky.FOG -> {
                val gray = Color(0xFFBDC1C6)
                for (k in 0..2) {
                    val y = s * (0.3f + k * 0.2f)
                    drawLine(gray, Offset(s * 0.12f, y), Offset(s * 0.88f, y), strokeWidth = s * 0.1f, cap = StrokeCap.Round)
                }
            }
            Sky.DRIZZLE, Sky.RAIN -> {
                cloud(Offset(s * 0.5f, s * 0.42f), s * 0.86f)
                val blue = Color(0xFF8AB4F8)
                val drops = if (sky == Sky.RAIN) 3 else 2
                for (k in 0 until drops) {
                    val x = s * (0.3f + k * (0.4f / (drops - 1).coerceAtLeast(1)))
                    drawLine(blue, Offset(x, s * 0.72f), Offset(x - s * 0.06f, s * 0.92f), strokeWidth = s * 0.09f, cap = StrokeCap.Round)
                }
            }
            Sky.SNOW -> {
                cloud(Offset(s * 0.5f, s * 0.42f), s * 0.86f)
                for (k in 0..2) drawCircle(Color.White, s * 0.06f, Offset(s * (0.3f + k * 0.2f), s * (0.8f + (k % 2) * 0.1f)))
            }
            Sky.THUNDER -> {
                cloud(Offset(s * 0.5f, s * 0.4f), s * 0.86f)
                val bolt = Path().apply {
                    moveTo(s * 0.52f, s * 0.58f); lineTo(s * 0.38f, s * 0.8f); lineTo(s * 0.5f, s * 0.8f)
                    lineTo(s * 0.44f, s * 0.98f); lineTo(s * 0.64f, s * 0.72f); lineTo(s * 0.52f, s * 0.72f); close()
                }
                drawPath(bolt, Color(0xFFFCC934))
            }
        }
    }
}

private fun DrawScope.sun(c: Offset, r: Float) {
    // A cookie edge: ten shallow scallops.
    val path = Path()
    val n = 10
    for (k in 0..n * 6) {
        val a = (k / (n * 6f)) * 2 * Math.PI
        val rr = r * (0.9f + 0.1f * cos(a * n).toFloat())
        val p = Offset(c.x + rr * cos(a).toFloat(), c.y + rr * sin(a).toFloat())
        if (k == 0) path.moveTo(p.x, p.y) else path.lineTo(p.x, p.y)
    }
    path.close()
    drawPath(path, Color(0xFFFCC934))
    drawCircle(Color(0xFFFDD663), r * 0.55f, Offset(c.x - r * 0.15f, c.y - r * 0.15f))
}

private fun DrawScope.moon(c: Offset, r: Float) {
    val path = Path().apply {
        addOval(androidx.compose.ui.geometry.Rect(c, r))
        val cut = Path().apply { addOval(androidx.compose.ui.geometry.Rect(Offset(c.x + r * 0.55f, c.y - r * 0.45f), r * 0.85f)) }
        op(this, cut, androidx.compose.ui.graphics.PathOperation.Difference)
    }
    drawPath(path, Color(0xFFFDE293))
}

/** A cloud [w] wide, centered on [c]: three puffs on a flat rounded base, white with a gray rim. */
private fun DrawScope.cloud(c: Offset, w: Float) {
    val h = w * 0.55f
    val left = c.x - w / 2f
    val bottom = c.y + h / 2f
    val body = Path().apply {
        addRoundRect(androidx.compose.ui.geometry.RoundRect(left, bottom - h * 0.5f, left + w, bottom, h * 0.25f, h * 0.25f))
        addOval(androidx.compose.ui.geometry.Rect(Offset(left + w * 0.3f, bottom - h * 0.52f), h * 0.42f))
        addOval(androidx.compose.ui.geometry.Rect(Offset(left + w * 0.62f, bottom - h * 0.48f), h * 0.34f))
        addOval(androidx.compose.ui.geometry.Rect(Offset(left + w * 0.18f, bottom - h * 0.3f), h * 0.3f))
    }
    drawPath(body, Color(0xFF9AA0A6), style = Stroke(width = w * 0.06f))
    drawPath(body, Color(0xFFF1F3F4))
}
