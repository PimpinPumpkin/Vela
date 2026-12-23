package app.vela.ui.place

import android.content.Context
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.graphics.vector.group
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.vela.R
import app.vela.core.data.TripBundles
import app.vela.core.model.LatLng
import app.vela.core.model.Route
import app.vela.core.model.TravelMode
import app.vela.core.model.TripPieceKind
import app.vela.core.model.TripPieceStatus
import app.vela.ui.SheetPalette
import app.vela.ui.VelaProgressBar
import app.vela.ui.dpadHighlight
import app.vela.ui.map.TripSaveUi
import app.vela.ui.map.TripSaver
import app.vela.ui.map.tripPieceLabel
import app.vela.ui.map.tripPieceStatusText
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/*
 * "Download offline maps" in the directions of a long drive. Its Download is Vela's own "Save trip" (SPEC 5.14): the ways there and
 * back, the place and the map along the road, so the drive works where there is no signal.
 */

/** The trip the open directions are for, and a trip save that runs or ended. Kept by `SavedTripsControl`. */
internal data class TripOffer(
    val destName: String, val dest: LatLng?, val tripSaved: Boolean, val offline: Boolean, val save: TripSaveUi?,
    val onDownload: () -> Unit, val onCancel: () -> Unit, val onSeen: () -> Unit,
)

internal enum class LongDrivePhase { OFFER, SAVING, SAVED, SAVED_PARTLY }

/** When the card is shown, and which destinations it is not shown for again. */
internal object LongDriveOffer {
    /** The length decides, not the time: an hour and a half through a city needs no offline map, an hour across open country may. */
    const val MIN_DRIVE_M = 100_000.0
    private const val MAX_KEPT = 200
    private const val KEY = "long_drive_offer_dismissed"

    /** What the open directions offer; null with none open. */
    val offer = mutableStateOf<TripOffer?>(null)
    /** The destination whose card is on screen: that card shows the save, so the map's own save card stays away. */
    val cardFor = mutableStateOf<String?>(null)
    private var kept: List<String>? = null
    private val changes = mutableIntStateOf(0)

    /** About 100 m: the same destination found by another search is still the same. */
    fun keyOf(dest: LatLng?): String? = dest?.let { String.format(java.util.Locale.US, "%.3f,%.3f", it.lat, it.lng) }

    fun phase(mode: TravelMode, driveMeters: Double, offline: Boolean, hidden: Boolean, tripSaved: Boolean, save: TripSaveUi?, destName: String?): LongDrivePhase? {
        if (mode != TravelMode.DRIVE || driveMeters < MIN_DRIVE_M || hidden) return null
        if (save != null && save.name == destName) {
            fun has(k: TripPieceKind) = save.pieces.any { it.kind == k && it.status == TripPieceStatus.SAVED }
            return when {
                !save.done -> LongDrivePhase.SAVING
                has(TripPieceKind.DRIVE) && has(TripPieceKind.MAP) -> LongDrivePhase.SAVED
                else -> LongDrivePhase.SAVED_PARTLY
            }
        }
        return if (offline || tripSaved) null else LongDrivePhase.OFFER
    }

    /** The kept list after [key] was dismissed: newest last, the oldest dropped past the cap. */
    fun after(kept: List<String>, key: String): List<String> = (kept - key + key).takeLast(MAX_KEPT)

    fun isHidden(c: Context, key: String?): Boolean {
        changes.intValue // read, so a dismissal redraws the card
        return key != null && key in load(c)
    }

    private fun load(c: Context): List<String> = kept ?: prefs(c).getString(KEY, "").orEmpty().split('|').filter { it.isNotBlank() }.also { kept = it }

    fun dismiss(c: Context, key: String?) {
        if (key != null) keep(c, after(load(c), key))
    }

    /** "Delete all offline data" forgets the dismissed places too. */
    fun forget(c: Context) = keep(c, emptyList())

    private fun keep(c: Context, next: List<String>) {
        kept = next
        changes.intValue++
        prefs(c).edit().putString(KEY, next.joinToString("|")).apply()
    }

    private fun prefs(c: Context) = c.getSharedPreferences("vela_settings", Context.MODE_PRIVATE)
}

/** The map's own save card is drawn only while no directions card shows the same save. */
internal fun tripCardOnMap(save: TripSaveUi?): Boolean = save != null && save.name != LongDriveOffer.cardFor.value

/** The card's place above the drive's time: nothing at all, or the card in its phase. It comes with the route and leaves by folding up. */
@Composable
internal fun LongDriveSlot(mode: TravelMode, routes: List<Route>, route: Route?, dark: Boolean) {
    val offer = LongDriveOffer.offer.value ?: return
    if (route == null) return
    val context = LocalContext.current
    val key = LongDriveOffer.keyOf(offer.dest)
    val phase = LongDriveOffer.phase(mode, route.distanceMeters, offer.offline, LongDriveOffer.isHidden(context, key), offer.tripSaved, offer.save, offer.destName)
    DisposableEffect(phase != null, offer.destName) {
        LongDriveOffer.cardFor.value = offer.destName.takeIf { phase != null }
        onDispose { LongDriveOffer.cardFor.value = null }
    }
    // A finished save was seen here: the map must not tell it a second time once the sheet closes.
    val latest = rememberUpdatedState(offer to phase)
    DisposableEffect(Unit) { onDispose { latest.value.let { (o, p) -> if (p == LongDrivePhase.SAVED || p == LongDrivePhase.SAVED_PARTLY) o.onSeen() } } }
    // The size of the map along the shown routes, counted as the saver counts it. Its place in the card is empty until it is known.
    val offered = phase == LongDrivePhase.OFFER
    val mapMb by produceState<Double?>(null, route.polyline, routes.size, offered) {
        if (offered) value = withContext(Dispatchers.Default) {
            runCatching { TripSaver.mapPlan(routes.map { it.polyline }.ifEmpty { listOf(route.polyline) }, offer.dest ?: route.polyline.last(), null).estMb }.getOrNull()
        }
    }
    val metered = remember(phase) {
        runCatching { (context.getSystemService(Context.CONNECTIVITY_SERVICE) as android.net.ConnectivityManager).isActiveNetworkMetered }.getOrDefault(false)
    }
    val drawn = remember { arrayOf(phase) }
    if (phase != null) drawn[0] = phase
    AnimatedVisibility(visible = phase != null, enter = EnterTransition.None, exit = shrinkVertically() + fadeOut()) {
        drawn[0]?.let { p ->
            LongDriveCard(
                p, offer.save, mapMb, metered, dark,
                onMain = { when (p) { LongDrivePhase.OFFER -> offer.onDownload(); LongDrivePhase.SAVING -> offer.onCancel(); else -> offer.onSeen() } },
                onDismiss = { LongDriveOffer.dismiss(context, key) },
            )
        }
    }
}

@Composable
private fun LongDriveCard(phase: LongDrivePhase, save: TripSaveUi?, mapMb: Double?, metered: Boolean, dark: Boolean, onMain: () -> Unit, onDismiss: () -> Unit) {
    val ink = SheetPalette.ink(dark)
    val dim = SheetPalette.dim(dark)
    Column(
        Modifier.padding(start = 20.dp, end = 20.dp, top = 8.dp).fillMaxWidth()
            .clip(RoundedCornerShape(20.dp)).background(SheetPalette.row(dark)).padding(top = 16.dp),
    ) {
        Row(Modifier.padding(horizontal = 16.dp).heightIn(min = 66.dp)) {
            Column(Modifier.weight(1f)) {
                Text(
                    stringResource(
                        when (phase) {
                            LongDrivePhase.OFFER -> R.string.long_drive_title
                            LongDrivePhase.SAVING -> R.string.long_drive_saving
                            LongDrivePhase.SAVED -> R.string.long_drive_saved
                            LongDrivePhase.SAVED_PARTLY -> R.string.long_drive_saved_partly
                        },
                    ),
                    style = MaterialTheme.typography.titleMedium, color = ink, maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(4.dp))
                if (phase == LongDrivePhase.SAVING && save != null) {
                    // One line and the bar in the two lines' room: the card keeps its height.
                    val running = save.pieces.filter { it.status == TripPieceStatus.RUNNING }
                    val piece = running.firstOrNull { it.kind == TripPieceKind.MAP } ?: running.firstOrNull()
                    Text(
                        listOfNotNull("${save.pct}%", piece?.let { tripPieceLabel(it.kind) }).joinToString(" \u00B7 "),
                        style = MaterialTheme.typography.bodyMedium, color = dim, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                    Spacer(Modifier.height(8.dp))
                    VelaProgressBar(save.pct / 100f)
                } else Text(
                    when (phase) {
                        LongDrivePhase.SAVED -> stringResource(R.string.long_drive_saved_body)
                        // What is missing, in the save's own words ("Offline map: Skipped: connect to Wi-Fi").
                        LongDrivePhase.SAVED_PARTLY -> save?.pieces?.firstOrNull { (it.kind == TripPieceKind.MAP || it.kind == TripPieceKind.DRIVE) && it.status != TripPieceStatus.SAVED }
                            ?.let { stringResource(R.string.long_drive_missing, tripPieceLabel(it.kind), tripPieceStatusText(it)) }.orEmpty()
                        else -> stringResource(R.string.long_drive_body)
                    },
                    style = MaterialTheme.typography.bodyMedium, color = ink, minLines = 2,
                )
            }
            Spacer(Modifier.width(12.dp))
            Image(if (dark) LongDriveArt.dark else LongDriveArt.light, contentDescription = null)
        }
        Row(Modifier.fillMaxWidth().padding(start = 4.dp, end = 16.dp), verticalAlignment = Alignment.CenterVertically) {
            CardButton(stringResource(when (phase) { LongDrivePhase.OFFER -> R.string.settings_download; LongDrivePhase.SAVING -> R.string.mapscreen_cancel; else -> R.string.trip_save_done }), onMain)
            if (phase == LongDrivePhase.OFFER) {
                CardButton(stringResource(R.string.long_drive_dismiss), onDismiss)
                // What comes and how heavy, or that the map waits for Wi-Fi ("Save trip" leaves a large one out on mobile data).
                Text(
                    when {
                        mapMb == null -> ""
                        metered && mapMb > TripBundles.METERED_MAX_MB -> stringResource(R.string.long_drive_wifi)
                        else -> stringResource(R.string.long_drive_size, roundedMb(mapMb))
                    },
                    style = MaterialTheme.typography.bodySmall, color = dim, textAlign = TextAlign.End, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f).padding(start = 4.dp),
                )
            }
        }
    }
}

/** An estimate is told in tens. */
internal fun roundedMb(mb: Double): Int = (Math.round(mb / 10.0) * 10).toInt().coerceAtLeast(10)

@Composable
private fun CardButton(text: String, onClick: () -> Unit) {
    TextButton(onClick = onClick, modifier = Modifier.dpadHighlight(CircleShape)) { Text(text, fontWeight = FontWeight.Medium, maxLines = 1) }
}

/** The card's picture, drawn for it: a map sheet with a road across it, a pin at its end and an arrow down onto the phone. 72 by 60 units. */
private object LongDriveArt {
    private const val SHEET = "M12 14H52Q58 14 58 20V50Q58 56 52 56H12Q6 56 6 50V20Q6 14 12 14Z"
    private const val WATER = "M58 38V50Q58 56 52 56H34Q38 42 58 38Z"
    private const val ROAD = "M4 50C18 50 16 34 30 34S42 26 44 12"
    private const val SIDE_ROADS = "M22 12V34M30 34L46 58"
    private const val PIN = "M22 41C15 33 13.5 30.6 13.5 27A8.5 8.5 0 0 1 30.5 27C30.5 30.6 29 33 22 41Z"
    private const val PIN_HOLE = "M19 27A3 3 0 1 0 25 27A3 3 0 1 0 19 27Z"
    private const val DISC = "M39 17A15 15 0 1 0 69 17A15 15 0 1 0 39 17Z"
    private const val ARROW = "M54 9V20M49 15.5L54 20.5L59 15.5M47.5 25H60.5"

    private fun build(sheet: Long, water: Long, road: Long, disc: Long, mark: Long): ImageVector {
        fun c(v: Long) = SolidColor(Color(v))
        return ImageVector.Builder(defaultWidth = 79.dp, defaultHeight = 66.dp, viewportWidth = 72f, viewportHeight = 60f).apply {
            addPath(addPathNodes(SHEET), fill = c(sheet))
            group(clipPathData = addPathNodes(SHEET)) {
                addPath(addPathNodes(WATER), fill = c(water))
                addPath(addPathNodes(SIDE_ROADS), stroke = c(road), strokeLineWidth = 2.5f)
                addPath(addPathNodes(ROAD), stroke = c(road), strokeLineWidth = 5f)
            }
            addPath(addPathNodes(PIN), fill = c(0xFFEA4335))
            addPath(addPathNodes(PIN_HOLE), fill = c(0xFFFFFFFF))
            addPath(addPathNodes(DISC), fill = c(disc))
            addPath(addPathNodes(ARROW), stroke = c(mark), strokeLineWidth = 2.6f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round)
        }.build()
    }

    val dark by lazy { build(sheet = 0xFF2F4A3C, water = 0xFF1F3A55, road = 0xFF6F7F8F, disc = 0xFF8AB4F8, mark = 0xFF131314) }
    val light by lazy { build(sheet = 0xFFD3EBD9, water = 0xFFB3DDF0, road = 0xFFFFFFFF, disc = 0xFF1A73E8, mark = 0xFFFFFFFF) }
}
