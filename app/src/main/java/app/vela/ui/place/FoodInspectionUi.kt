package app.vela.ui.place

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.vela.R
import app.vela.core.data.LowDataMode
import app.vela.core.inspect.FoodInspections
import app.vela.core.inspect.InspectionCache
import app.vela.core.inspect.InspectionRecord
import app.vela.core.inspect.InspectionStatus
import app.vela.core.inspect.OkInspectionHttp
import app.vela.core.model.Place
import app.vela.core.translate.EnglishText
import app.vela.core.safety.OkHttpSafetyHttp
import app.vela.core.safety.SafetyFetcher
import app.vela.ui.HideExternalLinks
import app.vela.ui.SheetPalette
import app.vela.ui.dpadHighlight
import app.vela.ui.icons.Sym
import app.vela.ui.map.PoiIcons
import app.vela.ui.theme.isAppInDarkTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * Food inspection results on a restaurant's place sheet (the data layer is core/inspect): the process-wide switch
 * (Settings > Places, pref `food_inspections`, ON by default), the one [FoodInspections] catalog with its 7 day disk
 * cache, and the gate every surface asks. Nothing is requested for a place that is not a food premises, with the switch
 * off, offline or in low data mode.
 */
object FoodInspectionNotes {
    val on = mutableStateOf(true)
    val offline = mutableStateOf(false)
    private var cacheDir: File? = null
    private var installedAt = 0L

    private val repository: FoodInspections by lazy {
        FoodInspections(
            FoodInspections.catalog(SafetyFetcher(OkHttpSafetyHttp(maxBytes = 2L * 1024 * 1024)), OkInspectionHttp(), cacheDir),
            InspectionCache(cacheDir),
            // the version of a test copy never changes: a miss of the copy before it would hide what the new one finds for a day
            "${app.vela.BuildConfig.VERSION_NAME}/${app.vela.BuildConfig.VERSION_CODE}/$installedAt",
        )
    }

    fun init(context: Context) {
        on.value = prefs(context).getBoolean(KEY, true)
        cacheDir = File(context.cacheDir, "inspections")
        installedAt = runCatching { context.packageManager.getPackageInfo(context.packageName, 0).lastUpdateTime }.getOrDefault(0L)
    }

    fun set(context: Context, value: Boolean) {
        on.value = value
        prefs(context).edit().putBoolean(KEY, value).apply()
    }

    private fun prefs(c: Context) = c.getSharedPreferences("vela_settings", Context.MODE_PRIVATE)
    private const val KEY = "food_inspections"

    fun allowed(): Boolean = allowed(on.value, offline.value, LowDataMode.enabled)
    internal fun allowed(on: Boolean, offline: Boolean, lowData: Boolean): Boolean = on && !offline && !lowData

    /** Only restaurants, cafes, bars and other food places (the map's own food group); parked-car and pin places never. */
    fun isFood(place: Place): Boolean = !place.id.startsWith("pin:") && app.vela.core.inspect.InspectionFoodPlace.isFoodPlace(listOf(place.category), place.placeType)

    /** Why [place] gets no inspection lookup, or null: the same reasons the log line names. */
    fun skipReason(place: Place): String? = app.vela.core.inspect.InspectionFoodPlace.skipReason(
        on.value, offline.value, LowDataMode.enabled, place.id.startsWith("pin:"),
        app.vela.core.inspect.InspectionFoodPlace.isFoodPlace(listOf(place.category), place.placeType),
    )

    /** A hotel or guest house that is no food place: only the lists inside the app are read for it, so no source on the network hears of it. */
    fun lodging(place: Place): Boolean = allowed() && !place.id.startsWith("pin:") && !isFood(place) &&
        app.vela.core.inspect.InspectionFoodPlace.isLodging(place.category, place.placeType)

    suspend fun listed(place: Place): InspectionRecord? = withContext(Dispatchers.IO) {
        repository.listed(place.name, place.address, place.location.lat, place.location.lng, place.nativeName)
    }

    /** One VelaInspect line for a lookup that never ran: the reason only, never a name or a position. */
    fun logSkip(reason: String) { android.util.Log.i("VelaInspect", "skip reason=$reason") }

    suspend fun lookup(place: Place, early: ((InspectionRecord) -> Unit)? = null): InspectionRecord? {
        skipReason(place)?.let { logSkip(it); return null }
        val at = place.location
        return withContext(Dispatchers.IO) { repository.lookup(place.name, place.address, at.lat, at.lng, place.nativeName, early) }
    }
}

object FoodInspectionOverlay {
    class Req(val record: InspectionRecord, val placeName: String)
    var req by mutableStateOf<Req?>(null)
        private set
    fun show(r: InspectionRecord, placeName: String) { req = Req(r, placeName) }
    fun dismiss() { req = null }
}

/** Draws the inspection page above everything until dismissed. */
@Composable
fun FoodInspectionHost() {
    val r = FoodInspectionOverlay.req ?: return
    FoodInspectionPage(r) { FoodInspectionOverlay.dismiss() }
}

/** Google-tone colors: green, amber, red (dark / light); a null status (no result yet) is the gray secondary ink. */
internal fun inspectionArgb(status: InspectionStatus?, dark: Boolean): Int = when (status) {
    InspectionStatus.PASS -> if (dark) 0xFF81C995.toInt() else 0xFF188038.toInt()
    InspectionStatus.CONDITIONAL -> if (dark) 0xFFFDD663.toInt() else 0xFFE37400.toInt()
    InspectionStatus.FAIL, InspectionStatus.CLOSED -> if (dark) 0xFFF28B82.toInt() else 0xFFD93025.toInt()
    null -> if (dark) 0xFF9AA0A6.toInt() else 0xFF5F6368.toInt()
}

/** The shape carries the result as well as the color: upright pair, upright pair with a warning badge, crossed pair, crossed out by a ring, plain pair. */
internal enum class InspectionGlyph { PAIR, PAIR_WARN, CROSSED, CLOSED, PAIR_PLAIN, PAIR_CERT }

internal fun inspectionGlyph(status: InspectionStatus?): InspectionGlyph = when (status) {
    InspectionStatus.PASS -> InspectionGlyph.PAIR
    InspectionStatus.CONDITIONAL -> InspectionGlyph.PAIR_WARN
    InspectionStatus.FAIL -> InspectionGlyph.CROSSED
    InspectionStatus.CLOSED -> InspectionGlyph.CLOSED
    null -> InspectionGlyph.PAIR_PLAIN
}

/** The shape of a whole record: a closure list entry is the ring whatever its status, a certified premises the upright pair with a star badge. */
internal fun recordGlyph(r: InspectionRecord): InspectionGlyph = when (r.kind) {
    "CLOSED_BY_ORDER" -> InspectionGlyph.CLOSED
    "CERTIFIED" -> InspectionGlyph.PAIR_CERT
    else -> inspectionGlyph(r.status)
}

/** A fork with three tines, in a 24 unit box centered on ([cx], [cy]), turned [deg] degrees, scaled [sc], strokes times [w]. */
private fun DrawScope.fork(c: Color, cx: Float, cy: Float, deg: Float, sc: Float = 1f, w: Float = 1f) {
    withTransform({ translate(cx, cy); rotate(deg, Offset.Zero); scale(sc, sc, Offset.Zero) }) {
        for (x in floatArrayOf(-3.3f, 0f, 3.3f)) drawLine(c, Offset(x, -9.5f), Offset(x, -4.2f), strokeWidth = 2.0f * w, cap = StrokeCap.Round)
        val head = Path().apply { moveTo(-3.3f, -4.2f); quadraticTo(-3.3f, -0.6f, 0f, -0.6f); quadraticTo(3.3f, -0.6f, 3.3f, -4.2f) }
        drawPath(head, c, style = Stroke(2.0f * w, cap = StrokeCap.Round, join = StrokeJoin.Round))
        drawLine(c, Offset(0f, -0.6f), Offset(0f, 9.5f), strokeWidth = 3.0f * w, cap = StrokeCap.Round)
    }
}

/** A knife with a straight spine and a curved cutting edge, same box as [fork]. */
private fun DrawScope.knife(c: Color, cx: Float, cy: Float, deg: Float, sc: Float = 1f, w: Float = 1f) {
    withTransform({ translate(cx, cy); rotate(deg, Offset.Zero); scale(sc, sc, Offset.Zero) }) {
        val blade = Path().apply { moveTo(-1.5f, -9.8f); cubicTo(3.6f, -8.6f, 4.6f, -3.5f, 3.6f, 1.2f); lineTo(-1.5f, 1.2f); close() }
        drawPath(blade, c)
        drawLine(c, Offset(1.05f, 0.5f), Offset(1.05f, 9.5f), strokeWidth = 3.4f * w, cap = StrokeCap.Round)
    }
}

/** The glyph in a 24 unit box: the badge is a filled circle in the status color with its mark knocked out in the sheet color [bg]. */
internal fun DrawScope.drawInspectionGlyph(glyph: InspectionGlyph, c: Color, bg: Color) {
    val k = size.minDimension / 24f
    withTransform({ scale(k, k, Offset.Zero) }) {
        when (glyph) {
            InspectionGlyph.PAIR, InspectionGlyph.PAIR_WARN, InspectionGlyph.PAIR_PLAIN, InspectionGlyph.PAIR_CERT -> {
                fork(c, 6.0f, 12f, 0f)
                knife(c, 16.4f, 12f, 0f)
                if (glyph == InspectionGlyph.PAIR_WARN) {
                    val at = Offset(17.9f, 17.9f)
                    drawCircle(bg, 6.1f, at)
                    drawCircle(c, 4.9f, at)
                    drawLine(bg, Offset(17.9f, 15.4f), Offset(17.9f, 18.2f), strokeWidth = 1.7f, cap = StrokeCap.Round)
                    drawCircle(bg, 0.95f, Offset(17.9f, 20.1f))
                }
                if (glyph == InspectionGlyph.PAIR_CERT) {
                    // a rosette badge in the warning badge's place: filled disc, sheet-colored ring, a five point star knocked out of it
                    val at = Offset(17.9f, 17.9f)
                    drawCircle(bg, 6.1f, at)
                    drawCircle(c, 4.9f, at)
                    val star = Path()
                    for (i in 0 until 10) {
                        val a = Math.toRadians((-90.0 + i * 36.0))
                        val r = if (i % 2 == 0) 3.2f else 1.35f
                        val x = at.x + (r * Math.cos(a)).toFloat()
                        val y = at.y + (r * Math.sin(a)).toFloat()
                        if (i == 0) star.moveTo(x, y) else star.lineTo(x, y)
                    }
                    star.close()
                    drawPath(star, bg)
                }
            }
            InspectionGlyph.CROSSED -> {
                fork(c, 12f, 12f, -40f)
                knife(c, 12f, 12f, 40f)
            }
            InspectionGlyph.CLOSED -> {
                drawCircle(c, 10.4f, Offset(12f, 12f), style = Stroke(1.8f))
                fork(c, 7.3f, 12.3f, 0f, 0.64f, 1.15f)
                knife(c, 16f, 12.3f, 0f, 0.64f, 1.15f)
                drawLine(c, Offset(5.4f, 18.6f), Offset(18.6f, 5.4f), strokeWidth = 1.9f, cap = StrokeCap.Round)
            }
        }
    }
}

/** The row and page icon: drawn as vector paths at the exact size. */
@Composable
internal fun InspectionIcon(
    status: InspectionStatus?,
    dark: Boolean,
    modifier: Modifier = Modifier.size(26.dp),
    glyph: InspectionGlyph = inspectionGlyph(status),
    badgeBg: Color? = null,
) {
    val color = Color(inspectionArgb(status, dark))
    val bg = badgeBg ?: if (dark) SheetPalette.Dark else SheetPalette.Light
    Canvas(modifier) { drawInspectionGlyph(glyph, color, bg) }
}

internal object FoodInspectionLogic {
    private val monthYear = DateTimeFormatter.ofPattern("MMM yyyy", Locale.US)
    private val fullDate = DateTimeFormatter.ofPattern("MMM d, yyyy", Locale.US)

    fun monthYear(iso: String): String = runCatching { LocalDate.parse(iso).format(monthYear) }.getOrDefault(iso)
    fun fullDate(iso: String): String = runCatching { LocalDate.parse(iso).format(fullDate) }.getOrDefault(iso)

    /** "Food Standards Agency, Westminster" is shown whole on the second line, but the link names the agency only. */
    fun shortAuthority(a: String): String = a.substringBefore(',').trim()

    fun secondLine(r: InspectionRecord): String =
        listOf(r.authority, if (r.lastDate.isBlank()) "" else monthYear(r.lastDate)).filter { it.isNotBlank() }.joinToString(" · ")

    /**
     * The title of the row and the page. A result shows the source's own headline; a closure list entry names the closure without its date
     * (the date is on the second line); a certified premises shows the grade in the source's scale, as "Hygiene grade: Excellent".
     */
    fun title(r: InspectionRecord): String = when (r.kind) {
        "CLOSED_BY_ORDER" -> {
            val base = r.headline.substringBefore(" on ").substringBefore(",").trim().ifEmpty { r.headline }
            when {
                r.status == InspectionStatus.CLOSED -> base
                r.headline.contains("reopened") -> "$base (reopened)"
                r.headline.contains("lifted") -> "$base (lifted)"
                else -> base // an order the list shows with no end date after the closure period: no claim about the premises now
            }
        }
        else -> r.headline
    }
}

private fun inspectionCardFill(dark: Boolean) = if (dark) Color(0xFF1A2122) else Color(0xFFEFF5F6)

private val INSPECTION_INFO_TEXT: androidx.compose.ui.text.TextStyle
    @Composable get() = MaterialTheme.typography.bodyLarge.copy(fontSize = 15.sp, lineHeight = 22.sp)

/** The place sheet's inspection row, matching the info cards above it (16 dp rounded card, 24 dp icon, chevron). */
@Composable
internal fun FoodInspectionRow(place: Place, dark: Boolean, ink: Color, dim: Color) {
    val skip = FoodInspectionNotes.skipReason(place)
    LaunchedEffect(place.id, skip) { if (skip != null) FoodInspectionNotes.logSkip(skip) }
    if (skip != null && FoodInspectionNotes.lodging(place)) return ListedHotelRow(place, dark, ink, dim)
    if (skip != null) return
    val allowed = FoodInspectionNotes.allowed()
    var rec by remember(place.id, place.location.lat, place.location.lng, allowed) { mutableStateOf<InspectionRecord?>(null) }
    // The address and the own-script name can arrive after the first lookup, and some feeds match on them: a change asks again.
    LaunchedEffect(place.id, place.location.lat, place.location.lng, place.name, place.address, place.nativeName, allowed) {
        rec = FoodInspectionNotes.lookup(place) { rec = it }
    }
    FoodInspectionCard(rec ?: return, place, dark, ink, dim)
}

/** A hotel's row: drawn only when a list inside the app names the hotel. */
@Composable
private fun ListedHotelRow(place: Place, dark: Boolean, ink: Color, dim: Color) {
    var found by remember(place.id) { mutableStateOf<InspectionRecord?>(null) }
    LaunchedEffect(place.id, place.name, place.address, place.nativeName) { found = FoodInspectionNotes.listed(place) }
    FoodInspectionCard(found ?: return, place, dark, ink, dim)
}

@Composable
private fun FoodInspectionCard(r: InspectionRecord, place: Place, dark: Boolean, ink: Color, dim: Color) {
    val cardShape = RoundedCornerShape(16.dp)
    val fill = inspectionCardFill(dark)
    val sub = FoodInspectionLogic.secondLine(r)
    val title = FoodInspectionLogic.title(r)
    val desc = stringResource(R.string.inspection_row_desc, title, sub)
    Row(
        Modifier
            .padding(horizontal = 4.dp)
            .padding(top = 12.dp)
            .fillMaxWidth()
            .clip(cardShape)
            .background(fill)
            .heightIn(min = 53.dp)
            .dpadHighlight(cardShape)
            .clickable { FoodInspectionOverlay.show(r, place.name) }
            .padding(horizontal = 16.dp)
            .semantics(mergeDescendants = true) { contentDescription = desc },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        InspectionIcon(r.status, dark, Modifier.size(24.dp), glyph = recordGlyph(r), badgeBg = fill)
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f).padding(vertical = 8.dp)) {
            Text(title, style = INSPECTION_INFO_TEXT, color = ink, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(sub, style = INSPECTION_INFO_TEXT.copy(fontSize = 13.sp, lineHeight = 18.sp), color = dim, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Icon(Sym.ChevronRight, contentDescription = null, tint = dim, modifier = Modifier.size(24.dp))
    }
}

@Composable
private fun FoodInspectionPage(req: FoodInspectionOverlay.Req, onClose: () -> Unit) {
    BackHandler(onBack = onClose)
    val dark = isAppInDarkTheme()
    val ink = if (dark) SheetPalette.InkDark else SheetPalette.InkLight
    val dim = if (dark) SheetPalette.DimDark else SheetPalette.DimLight
    val bg = if (dark) SheetPalette.Dark else SheetPalette.Light
    val sub = dim
    val r = req.record
    val context = LocalContext.current
    Surface(Modifier.fillMaxSize(), color = bg, contentColor = ink) {
        Column(Modifier.fillMaxSize()) {
            Row(
                Modifier.fillMaxWidth().statusBarsPadding().padding(start = 8.dp, end = 16.dp, top = 8.dp, bottom = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = onClose) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.inspection_back), tint = ink)
                }
                Text(
                    stringResource(R.string.inspection_title), style = MaterialTheme.typography.headlineSmall, color = ink,
                    maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f),
                )
            }
            Column(Modifier.fillMaxWidth().weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 20.dp).navigationBarsPadding()) {
                Text(req.placeName, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Medium, color = ink, modifier = Modifier.padding(start = 4.dp, top = 4.dp), maxLines = 2, overflow = TextOverflow.Ellipsis)
                Row(Modifier.padding(start = 4.dp, top = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    InspectionIcon(r.status, dark, Modifier.size(40.dp), recordGlyph(r))
                    Spacer(Modifier.width(14.dp))
                    Column(Modifier.weight(1f)) {
                        Text(FoodInspectionLogic.title(r), color = Color(inspectionArgb(r.status, dark)), fontSize = 22.sp, fontWeight = FontWeight.Medium)
                        Text(FoodInspectionLogic.secondLine(r), color = sub, fontSize = 13.sp, modifier = Modifier.padding(top = 2.dp))
                    }
                }

                // A result in another language gets its English here, asked only once the page is open.
                val english = remember(r) { androidx.compose.runtime.mutableStateMapOf<String, String>() }
                LaunchedEffect(r) {
                    for (t in (listOf(r.headline) + r.history.map { it.result }).distinct().take(8)) {
                        EnglishText.shared.of(t)?.let { english[t] = it }
                    }
                }
                if (english.isNotEmpty()) {
                    english[r.headline]?.let { Text(it, color = ink, fontSize = 15.sp, modifier = Modifier.padding(start = 4.dp, top = 12.dp)) }
                    Text(stringResource(R.string.inspection_translated), color = sub, fontSize = 12.sp, modifier = Modifier.padding(start = 4.dp, top = 2.dp))
                }

                val strip = r.history.take(12).reversed()
                if (strip.size > 1) {
                    Text(stringResource(R.string.inspection_track_record), color = ink, fontSize = 15.sp, fontWeight = FontWeight.Medium, modifier = Modifier.padding(start = 4.dp, top = 24.dp))
                    Row(Modifier.fillMaxWidth().padding(start = 4.dp, end = 4.dp, top = 10.dp)) {
                        strip.forEachIndexed { i, e ->
                            if (i > 0) Spacer(Modifier.width(3.dp))
                            Box(Modifier.weight(1f).height(8.dp).clip(RoundedCornerShape(4.dp)).background(Color(inspectionArgb(e.status, dark))))
                        }
                    }
                }

                Text(stringResource(R.string.inspection_history), color = ink, fontSize = 15.sp, fontWeight = FontWeight.Medium, modifier = Modifier.padding(start = 4.dp, top = 24.dp, bottom = 8.dp))
                Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(inspectionCardFill(dark))) {
                    r.history.forEachIndexed { i, e ->
                        if (i > 0) HorizontalDivider(Modifier.padding(horizontal = 16.dp), color = dim.copy(alpha = 0.2f))
                        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(FoodInspectionLogic.fullDate(e.date), style = INSPECTION_INFO_TEXT, color = ink)
                                e.violations?.let {
                                    Text(
                                        when (it) {
                                            0 -> stringResource(R.string.inspection_no_violations)
                                            1 -> stringResource(R.string.inspection_violation_one)
                                            else -> stringResource(R.string.inspection_violations, it)
                                        },
                                        color = sub, fontSize = 13.sp,
                                    )
                                }
                            }
                            Column(horizontalAlignment = Alignment.End, modifier = Modifier.weight(1.2f)) {
                                Text(e.result, color = Color(inspectionArgb(e.status, dark)), fontSize = 13.sp, fontWeight = FontWeight.Medium, maxLines = 2)
                                english[e.result]?.let { Text(it, color = sub, fontSize = 12.sp, maxLines = 2) }
                            }
                        }
                    }
                }

                val url = r.sourceUrl?.takeIf { !HideExternalLinks.on.value }
                if (url != null) {
                    Text(
                        stringResource(R.string.inspection_view_on),
                        color = MaterialTheme.colorScheme.primary, fontSize = 14.sp, fontWeight = FontWeight.Medium,
                        modifier = Modifier.padding(top = 20.dp, bottom = 24.dp).clip(RoundedCornerShape(8.dp)).dpadHighlight(RoundedCornerShape(8.dp))
                            .clickable { runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) } }.padding(horizontal = 4.dp, vertical = 8.dp),
                    )
                }
            }
        }
    }
}
