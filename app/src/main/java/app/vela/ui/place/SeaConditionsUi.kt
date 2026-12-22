package app.vela.ui.place

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.tween
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import app.vela.R
import app.vela.core.model.Place
import app.vela.core.weather.ConditionLevels
import app.vela.core.weather.LakeChain
import app.vela.core.weather.SeaConditions
import app.vela.core.weather.SeaPolicy
import app.vela.core.weather.SeaRowText
import app.vela.core.weather.SeaWind
import app.vela.ui.Units
import app.vela.ui.dpadHighlight
import app.vela.core.data.LowDataMode
import app.vela.core.weather.ShoreCheck
import app.vela.data.SeaLoader
import app.vela.ui.SeaPref
import app.vela.ui.map.ShoreProbe
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt
import kotlin.math.sin

/** Ids of beaches known by name only that the map's water confirmed within 250 m of a shore. */
object SeaHolder {
    val byName: MutableSet<String> = java.util.Collections.synchronizedSet(HashSet())
}

/** The row's (water, wave-height) labels, or null when there is no reading. Pure, unit-tested. */
internal data class SeaRowArgs(val water: String, val wave: String?, val date: String? = null)

internal fun seaRowArgs(
    sea: SeaConditions,
    useF: Boolean,
    imperial: Boolean,
    nowMs: Long = System.currentTimeMillis(),
): SeaRowArgs? {
    val waterC = sea.waterC ?: return null
    return SeaRowArgs(
        water = SeaPolicy.waterLabel(waterC, useF),
        wave = sea.waveM?.let { SeaPolicy.waveLabel(it, imperial) },
        // A lake value older than a day carries its date instead of reading as "now".
        date = sea.observedAtMs?.takeIf { LakeChain.isDated(it, nowMs) }
            ?.let { LakeChain.dateLabel(it, java.time.ZoneId.systemDefault()) },
    )
}

/** Today's (min, max) water labels, or null when the model gave no daily pair. Pure, unit-tested. */
internal fun seaTodayArgs(sea: SeaConditions, useF: Boolean): Pair<String, String>? {
    val lo = sea.waterMinC ?: return null
    val hi = sea.waterMaxC ?: return null
    return SeaPolicy.waterLabel(lo, useF) to SeaPolicy.waterLabel(hi, useF)
}

/** The swell line's (height, period) labels, or null with no swell reading. Pure, unit-tested. */
internal fun seaSwellArgs(sea: SeaConditions, imperial: Boolean): Pair<String, String?>? {
    val swellM = sea.swellM ?: return null
    val periodS = sea.swellPeriodS ?: sea.wavePeriodS
    return SeaPolicy.waveLabel(swellM, imperial) to periodS?.roundToInt()?.let { "$it s" }
}

/**
 * Which reading the sheet shows for [place], or null for no row: the holder
 * must carry this place's id, the water must have read, and the category must
 * still name a swim/surf spot. Pure, unit-tested.
 */
internal fun seaForSheet(holder: Pair<String, SeaConditions>?, place: Place): SeaConditions? {
    val (id, sea) = holder ?: return null
    if (id != place.id || !sea.hasAny) return null
    if (SeaPolicy.kind(place) == SeaPolicy.Kind.NONE && place.id !in SeaHolder.byName) return null
    return sea
}

/**
 * The water, the wind and the UV index at a beach, a lake or a marina (SPEC 5.11): one row, and on a tap today's range, the swell and the
 * source. Loaded when the page opens and gone with it. Nothing shows while it loads or where nothing answers.
 */
@Composable
internal fun SeaRow(place: Place, dark: Boolean, ink: Color, dim: Color) {
    if (!SeaPref.on.value || LowDataMode.enabled) return
    var sea by remember(place.id) { mutableStateOf<SeaConditions?>(null) }
    LaunchedEffect(place.id, place.category) {
        var kind = SeaPolicy.kind(place)
        if (kind == SeaPolicy.Kind.NONE) {
            if (!SeaPolicy.nameCandidate(place)) return@LaunchedEffect
            // A beach by its name only counts when the map draws water within 250 m of it.
            val at = place.location
            val near = ShoreCheck.resolve(place.id, probe = { ShoreProbe.nearWater(at.lat, at.lng, SeaPolicy.NAME_SHORE_M) }, coast = { false }, wait = { delay(it) })
            if (!near) return@LaunchedEffect
            SeaHolder.byName.add(place.id)
            kind = SeaPolicy.Kind.WATER
        }
        sea = withContext(Dispatchers.IO) { SeaLoader.load(place.location.lat, place.location.lng, kind) }
    }
    seaForSheet(sea?.let { place.id to it }, place)?.let { SeaConditionsBody(place, it, dark, ink, dim) }
}

private val INFO_TEXT @Composable get() = MaterialTheme.typography.bodyLarge
private fun infoInk(ink: Color, dark: Boolean): Color = if (dark) ink else Color(0xFF3C4043)
private fun infoDim(dim: Color, dark: Boolean): Color = if (dark) dim else Color(0xFF70757A)

/** The color of a level's word: a pastel on the dark sheet, a deep shade on the light one. */
private fun levelColor(tone: ConditionLevels.Tone, dark: Boolean): Color {
    val (onDark, onLight) = when (tone) {
        ConditionLevels.Tone.TEAL -> 0xFF6CB3BB to 0xFF1C767C
        ConditionLevels.Tone.GREEN -> 0xFF6DD58C to 0xFF2B7F3F
        ConditionLevels.Tone.AMBER -> 0xFFFFBB29 to 0xFF9F6108
        ConditionLevels.Tone.ORANGE -> 0xFFFCAD70 to 0xFFB3510B
        ConditionLevels.Tone.RED -> 0xFFF2B8B5 to 0xFFB3261E
    }
    return Color(if (dark) onDark else onLight)
}

/** Whether the phone's region reads temperatures in Fahrenheit. */
private fun weatherUsesF(): Boolean = android.content.res.Resources.getSystem().configuration.locales.get(0)?.country in setOf("US", "BS", "BZ", "KY", "PW", "LR", "FM", "MH")

/** Water with waves, or with wind and UV as three compact items that never wrap: parts drop to fit ([SeaWind]). A tap opens the rest in place. */
@Composable
private fun SeaConditionsBody(place: Place, sea: SeaConditions, dark: Boolean, ink: Color, dim: Color) {
    var expanded by remember(place.id) { mutableStateOf(false) }
    var shown by remember(place.id) { mutableStateOf(false) }
    LaunchedEffect(place.id) { shown = true }
    val useF = weatherUsesF()
    val imperial = Units.imperial.value
    val args = remember(sea, useF, imperial) { seaRowArgs(sea, useF, imperial) }
    val windUv = sea.windKmh != null || sea.uv != null
    if (args == null && !windUv) return
    // Water with its unit letter ("27°C"); the older seaRowArgs label stays unit-less for its own tests.
    val waterText = sea.waterC?.let { SeaRowText.temp(it, useF) }
    val waterLevel = sea.waterC?.let { ConditionLevels.water(it) }
    AnimatedVisibility(visible = shown, enter = fadeIn(tween(200))) {
        Column(Modifier.animateContentSize(animationSpec = tween(200))) {
            Row(
                Modifier.fillMaxWidth().heightIn(min = 53.dp)
                    .dpadHighlight(RoundedCornerShape(8.dp))
                    .clickable(onClickLabel = stringResource(R.string.sea_expand)) { expanded = !expanded },
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (windUv) SeaItemsRow(sea, waterText, imperial, useF, dark, infoInk(ink, dark))
                else if (args != null) {
                    // No waves glyph exists in SymOutlined: three hand-drawn swells in the info-row ink.
                    SeaWavesGlyph(Modifier.size(24.dp), if (dark) Color(0xFFE3E3E3) else Color(0xFF333434))
                    Spacer(Modifier.width(10.dp))
                    val shownWater = waterText ?: args.water
                    Box(
                        Modifier.weight(1f).padding(vertical = 8.dp)
                            .semantics(mergeDescendants = true) { waterLevel?.let { contentDescription = "Water ${SeaRowText.degrees(sea.waterC ?: 0.0, useF)} degrees, ${it.word}" } },
                    ) {
                        Text(
                            text = if (args.date != null) stringResource(R.string.lake_row_water_dated, shownWater, args.date)
                            else if (args.wave == null) stringResource(R.string.sea_row_water, shownWater)
                            else stringResource(R.string.sea_row, shownWater, args.wave),
                            style = INFO_TEXT,
                            color = infoInk(ink, dark),
                        )
                    }
                }
            }
            if (expanded) {
                val secondary = MaterialTheme.typography.bodyMedium
                val secondaryInk = infoDim(dim, dark)
                Column(Modifier.fillMaxWidth().padding(start = 34.dp).padding(bottom = 8.dp)) {
                    if (sea.waterMinC != null && sea.waterMaxC != null) {
                        val (lo, hi) = SeaRowText.todayRange(sea.waterMinC!!, sea.waterMaxC!!, useF)
                        Text(
                            if (hi == null) stringResource(R.string.sea_today_one, lo) else stringResource(R.string.sea_today, lo, hi),
                            style = secondary, color = secondaryInk,
                        )
                    }
                    seaSwellArgs(sea, imperial)?.let { (height, period) ->
                        Text(
                            if (period == null) stringResource(R.string.sea_swell_height, height)
                            else stringResource(R.string.sea_swell, height, period),
                            style = secondary,
                            color = secondaryInk,
                        )
                    }
                    val offshore = SeaRowText.offshore(place.location.lat, place.location.lng, sea.cellLat, sea.cellLng, imperial)
                    Text(
                        sea.sourceLine ?: if (offshore == null) stringResource(R.string.sea_source_near)
                        else stringResource(R.string.sea_source, offshore),
                        style = secondary,
                        color = secondaryInk,
                    )
                }
            }
        }
    }
}

/** Three small swells, drawn: the row's waves glyph in the info-row ink. */
@Composable
private fun SeaWavesGlyph(modifier: Modifier, tint: Color) {
    Canvas(modifier) {
        val s = size.minDimension
        val style = Stroke(width = (s * 0.09f).coerceAtLeast(1.5f), cap = StrokeCap.Round)
        for (k in 0..2) {
            val cy = s * (0.28f + 0.22f * k)
            val amp = s * 0.055f
            val path = Path()
            val steps = 24
            for (i in 0..steps) {
                val x = s * 0.12f + (s * 0.76f) * i / steps
                val y = cy + amp * sin(2 * Math.PI * 2 * i / steps).toFloat()
                if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
            }
            drawPath(path, tint, style = style)
        }
    }
}

/**
 * Water, wind and UV on one line, two lines each: a plain glyph and the value, and under the value one
 * small level word ("Warm water") that alone takes the level's status color. The fullest wording that
 * fits the width wins.
 */
@Composable
private fun RowScope.SeaItemsRow(sea: SeaConditions, water: String?, imperial: Boolean, useF: Boolean, dark: Boolean, textInk: Color) {
    val tint = if (dark) Color(0xFFE3E3E3) else Color(0xFF333434)
    val measurer = rememberTextMeasurer()
    val wordStyle = MaterialTheme.typography.bodySmall
    BoxWithConstraints(Modifier.weight(1f).padding(vertical = 8.dp)) {
        val d = LocalDensity.current
        val avail = with(d) { maxWidth.toPx() }
        val perItem = with(d) { (20.dp + 4.dp).toPx() }
        val gap = with(d) { 12.dp.toPx() }
        val style = INFO_TEXT
        // The UV band is the small word now, so the value never carries it.
        fun itemsFor(v: SeaWind.Variant) = SeaWind.items(sea, water, imperial, v.copy(uvBand = false), useF)
        fun widthOf(v: SeaWind.Variant): Float {
            val items = itemsFor(v)
            return items.sumOf {
                val w = measurer.measure(it.text, style).size.width
                val lw = it.level?.let { lv -> measurer.measure(lv.label, wordStyle).size.width } ?: 0
                (perItem + maxOf(w, lw)).toDouble()
            }.toFloat() + gap * (items.size - 1).coerceAtLeast(0)
        }
        val items = itemsFor(SeaWind.pickFit { widthOf(it) <= avail })
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            for (it in items) {
                Column(Modifier.semantics(mergeDescendants = true) { it.desc?.let { d -> contentDescription = d } }) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        when (it.kind) {
                            SeaWind.Kind.WATER -> SeaWavesGlyph(Modifier.size(20.dp), tint)
                            SeaWind.Kind.WIND -> SeaWindGlyph(Modifier.size(20.dp), tint)
                            SeaWind.Kind.UV -> SeaSunGlyph(Modifier.size(20.dp), tint)
                        }
                        Spacer(Modifier.width(4.dp))
                        Text(it.text, style = style, color = textInk, maxLines = 1, softWrap = false)
                    }
                    it.level?.let { lv ->
                        Text(
                            lv.label,
                            style = wordStyle,
                            color = levelColor(lv.tone, dark),
                            maxLines = 1, softWrap = false,
                            modifier = Modifier.padding(start = 24.dp),
                        )
                    }
                }
            }
        }
    }
}

/** Three wind streaks with curled ends, in the info-row ink. */
@Composable
private fun SeaWindGlyph(modifier: Modifier, tint: Color) {
    Canvas(modifier) {
        val s = size.minDimension
        val st = Stroke(width = (s * 0.09f).coerceAtLeast(1.5f), cap = StrokeCap.Round)
        for ((k, len) in listOf(0.78f, 0.58f, 0.7f).withIndex()) {
            val y = s * (0.3f + 0.2f * k)
            val p = Path().apply {
                moveTo(s * 0.1f, y)
                lineTo(s * len, y)
                if (k != 1) {
                    val r = s * 0.09f
                    arcTo(androidx.compose.ui.geometry.Rect(s * len - r, y - 2 * r, s * len + r, y), 90f, -270f, false)
                }
            }
            drawPath(p, tint, style = st)
        }
    }
}

/** A sun: a ring with eight rays, in the info-row ink. */
@Composable
private fun SeaSunGlyph(modifier: Modifier, tint: Color) {
    Canvas(modifier) {
        val s = size.minDimension
        val st = Stroke(width = (s * 0.09f).coerceAtLeast(1.5f), cap = StrokeCap.Round)
        drawCircle(tint, radius = s * 0.17f, style = st)
        for (i in 0 until 8) {
            val a = Math.PI / 4 * i
            val c = s / 2
            drawLine(tint, androidx.compose.ui.geometry.Offset(c + (s * 0.29f * kotlin.math.cos(a)).toFloat(), c + (s * 0.29f * sin(a)).toFloat()),
                androidx.compose.ui.geometry.Offset(c + (s * 0.42f * kotlin.math.cos(a)).toFloat(), c + (s * 0.42f * sin(a)).toFloat()),
                strokeWidth = st.width, cap = StrokeCap.Round)
        }
    }
}
