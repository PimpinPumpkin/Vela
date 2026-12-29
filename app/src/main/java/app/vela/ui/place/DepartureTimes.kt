package app.vela.ui.place

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import app.vela.R
import app.vela.core.model.LatLng
import app.vela.core.model.Route
import app.vela.core.model.distanceTo
import app.vela.ui.SheetPalette
import app.vela.ui.formatDuration
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneOffset

/**
 * How long a drive takes when it leaves at another time (SPEC 4.9b): six half hours, the one before
 * now, the one we are in and four after it. The one we are in is the route's own live time; each of
 * the others is one Google directions request that names the departure ([ask]). Asked when the
 * sheet is opened, kept for [KEEP_MS], and drawn only when all have answered.
 */
internal object DepartureTimes {
    const val SLOTS = 6
    const val NOW = 1
    private const val SLOT_MIN = 30
    private const val DAY_MIN = 24 * 60
    private const val KEEP_MS = 20 * 60_000L

    /** Hours are the phone's, so only a trip that starts near the phone has a chart. */
    const val START_NEAR_M = 100_000.0

    /** A trip of days has no half hours. */
    const val FAR_M = 500_000.0

    /** Origin, destination, local time as UTC seconds, length: the seconds, or null. Set by the view model. */
    @Volatile var ask: (suspend (LatLng, LatLng, Long, Double) -> Double?)? = null

    private class Kept(val atMs: Long, val seconds: Double)
    private val kept = java.util.concurrent.ConcurrentHashMap<String, Kept>()

    /** The minutes of the day at which the six half hours start. */
    fun starts(now: LocalDateTime): List<Int> {
        val first = (now.hour * 60 + now.minute) / SLOT_MIN * SLOT_MIN - SLOT_MIN
        return (0 until SLOTS).map { Math.floorMod(first + it * SLOT_MIN, DAY_MIN) }
    }

    /** When a slot starting at [minute] of the day comes next, as Google takes it: the wall clock
     *  read as UTC. One already past today is tomorrow's. */
    fun epochOf(now: LocalDateTime, minute: Int): Long {
        val past = minute < now.hour * 60 + now.minute - (SLOT_MIN - 1)
        return (if (past) now.toLocalDate().plusDays(1) else now.toLocalDate()).atStartOfDay().plusMinutes(minute.toLong()).toEpochSecond(ZoneOffset.UTC)
    }

    /** Seconds per slot, or null when one did not answer: a chart with an invented bar is worse than none. */
    suspend fun load(route: Route, now: LocalDateTime): List<Double>? {
        val get = ask ?: return null
        val from = route.polyline.firstOrNull() ?: return null
        val to = route.polyline.last()
        val live = (route.durationInTrafficSeconds ?: route.durationSeconds).takeIf { it > 0.0 } ?: return null
        val ms = System.currentTimeMillis()
        kept.entries.removeAll { ms - it.value.atMs > KEEP_MS }
        val slots = coroutineScope {
            starts(now).mapIndexed { i, minute ->
                async {
                    if (i == NOW) return@async live
                    val at = epochOf(now, minute)
                    val key = String.format(java.util.Locale.US, "%.3f,%.3f;%.3f,%.3f;%d;%d", from.lat, from.lng, to.lat, to.lng, (route.distanceMeters / 100).toInt(), at)
                    kept[key]?.seconds ?: get(from, to, at, route.distanceMeters)?.also { kept[key] = Kept(ms, it) }
                }
            }.awaitAll()
        }
        return slots.map { it ?: return null }
    }

    /** The top of the scale in minutes: the first of these a quarter above the tallest bar. */
    private val SCALE = listOf(5, 10, 15, 20, 30, 45, 60, 90, 120, 180, 240, 360, 480, 720, 1440)
    fun scaleMin(seconds: List<Double>): Int = (seconds.maxOrNull() ?: 0.0).let { max -> SCALE.firstOrNull { it * 60 >= max * 1.25 } ?: SCALE.last() }
}

/** The chart: a bar per half hour of departure, now in the color of the traffic, its scale and the
 *  hours under it. Nothing until every time is in. [me] is where the phone is. */
@Composable
internal fun DepartureChart(route: Route, me: LatLng?, dark: Boolean, ink: Color, dim: Color, modifier: Modifier = Modifier) {
    val from = route.polyline.firstOrNull() ?: return
    if (me == null || me.distanceTo(from) > DepartureTimes.START_NEAR_M || route.distanceMeters >= DepartureTimes.FAR_M) return
    val now = remember(route) { LocalDateTime.now() }
    val seconds = produceState<List<Double>?>(null, route) { value = DepartureTimes.load(route, now) }.value ?: return
    val starts = DepartureTimes.starts(now)
    val scale = DepartureTimes.scaleMin(seconds)
    val bar = if (dark) Color(0xFF3C4043) else Color(0xFFDADCE0)
    val live = trafficEtaColor(route) ?: MaterialTheme.colorScheme.primary
    val fmt = app.vela.ui.clockTimeFormatter(app.vela.ui.Clock24.on.value)
    fun clock(minute: Int) = LocalTime.of(minute / 60, minute % 60).format(fmt)
    // A screen reader hears the six times instead of the drawing.
    val said = stringResource(R.string.route_departures_title) + ". " + starts.indices.joinToString(", ") { clock(starts[it]) + " " + formatDuration(seconds[it]) }
    Column(modifier.fillMaxWidth().clearAndSetSemantics { contentDescription = said }) {
        Text(stringResource(R.string.route_departures_title), style = MaterialTheme.typography.titleSmall, color = ink)
        Row(Modifier.fillMaxWidth().padding(top = 8.dp)) {
            for (i in starts.indices) {
                Text(
                    formatDuration(seconds[i]),
                    style = MaterialTheme.typography.labelSmall, color = if (i == DepartureTimes.NOW) ink else dim,
                    textAlign = TextAlign.Center, maxLines = 1, softWrap = false, modifier = Modifier.weight(1f),
                )
            }
        }
        Canvas(Modifier.fillMaxWidth().height(60.dp).padding(top = 4.dp)) {
            val slot = size.width / starts.size
            val gap = 3.dp.toPx()
            seconds.forEachIndexed { i, s ->
                val h = (s / 60.0 / scale).toFloat().coerceIn(0.05f, 1f) * size.height
                drawRoundRect(
                    if (i == DepartureTimes.NOW) live else bar, Offset(i * slot + gap / 2, size.height - h), Size(slot - gap, h), CornerRadius(4.dp.toPx()),
                )
            }
            drawLine(dim.copy(alpha = 0.6f), Offset(0f, size.height), Offset(size.width, size.height), 1.dp.toPx())
        }
        Row(Modifier.fillMaxWidth().padding(top = 4.dp)) {
            for (i in starts.indices) {
                Text(
                    if (i == DepartureTimes.NOW) stringResource(R.string.route_departures_now) else if (starts[i] % 60 == 0) clock(starts[i]) else "",
                    style = MaterialTheme.typography.labelSmall, color = dim,
                    textAlign = TextAlign.Center, maxLines = 1, softWrap = false, modifier = Modifier.weight(1f),
                )
            }
        }
    }
}
