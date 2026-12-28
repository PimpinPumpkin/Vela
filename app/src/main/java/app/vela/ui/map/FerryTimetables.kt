package app.vela.ui.map

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.vela.R
import app.vela.core.data.transit.Transitous
import app.vela.core.model.LatLng
import app.vela.core.model.Place
import app.vela.core.model.StopDepartures
import app.vela.core.model.TransitMode
import app.vela.data.TransitBoardCache
import app.vela.ui.DemoClock
import app.vela.ui.dpadHighlight
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import java.io.File

/**
 * Ferry timetables kept for a trip with no signal (SPEC 8, Ferry timetables): a tap on a terminal's page saves
 * every sailing of the next [DAYS] days, and with no connection the page shows what is left of them. The view
 * model makes it and reads it offline ([upcoming]); the page's row ([FerryTimetableRow]) finds it in [instance].
 */
internal class FerryTimetables(dir: File, private val fetch: suspend (LatLng, Long, Long) -> StopDepartures?) {
    constructor(dir: File, http: OkHttpClient) : this(dir, { at, from, until ->
        withContext(Dispatchers.IO) {
            runCatching { Transitous.stopAt(http, at.lat, at.lng, station = false)?.let { Transitous.ferryTimetable(http, it, from, until) } }.getOrNull()
        }
    })

    private val kept = TransitBoardCache(File(dir, "ferry_timetables.json"), MAX_TERMINALS)

    init { instance = this }

    /** Fetches and keeps the terminal's timetable. False when nothing came back, or only a part that ends before the earlier copy does; that copy then stays. */
    suspend fun save(at: LatLng, nowSec: Long = DemoClock.nowSec()): Boolean {
        val board = fetch(at, nowSec, nowSec + DAYS * 86_400L) ?: return false
        val ends = lastOf(board) ?: return false
        return withContext(Dispatchers.IO) {
            val before = kept.get(at.lat, at.lng)?.board?.let(::lastOf)
            (before == null || before < nowSec || ends >= before).also { if (it) kept.put(at.lat, at.lng, board) }
        }
    }

    /** The saved sailings that have not left yet, with when they were saved; null when there are none. */
    suspend fun upcoming(at: LatLng, nowSec: Long = DemoClock.nowSec()): TransitBoardCache.Entry? = withContext(Dispatchers.IO) {
        val e = kept.get(at.lat, at.lng) ?: return@withContext null
        left(e.board, nowSec)?.let { TransitBoardCache.Entry(e.lat, e.lng, e.at, it) }
    }

    suspend fun remove(at: LatLng) = withContext(Dispatchers.IO) { kept.remove(at.lat, at.lng) }

    companion object {
        const val DAYS = 3
        const val MAX_TERMINALS = 24
        @Volatile var instance: FerryTimetables? = null
            private set

        /** [board] without the sailings that left more than a minute before [nowSec], the next one first; null when none is left. */
        internal fun left(board: StopDepartures, nowSec: Long): StopDepartures? {
            val lines = board.lines.map { l -> l.copy(upcoming = l.upcoming.filter { d -> d.epochSec?.let { it >= nowSec - 60 } == true }) }
                .filter { it.upcoming.isNotEmpty() }.sortedBy { it.upcoming.first().epochSec }
            return if (lines.isEmpty()) null else board.copy(lines = lines)
        }

        private fun lastOf(board: StopDepartures): Long? = board.lines.flatMap { it.upcoming }.mapNotNull { it.epochSec }.maxOrNull()

        internal fun hasFerry(board: StopDepartures?): Boolean = board?.lines?.any { it.mode == TransitMode.FERRY } == true
    }
}

/** Under a ferry terminal's departures: save its timetable, or say until when one is saved, with Update and Remove. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun FerryTimetableRow(place: Place, board: StopDepartures?, dim: Color) {
    val timetables = FerryTimetables.instance ?: return
    if (!FerryTimetables.hasFerry(board)) return
    val scope = rememberCoroutineScope()
    var until by remember(place.id) { mutableStateOf<Long?>(null) }
    var busy by remember(place.id) { mutableStateOf(false) }
    var failed by remember(place.id) { mutableStateOf(false) }
    suspend fun look() { until = timetables.upcoming(place.location)?.board?.lines?.flatMap { it.upcoming }?.maxOfOrNull { it.epochSec ?: 0L } }
    LaunchedEffect(place.id) { look() }
    fun save() {
        busy = true
        scope.launch {
            failed = !timetables.save(place.location)
            look()
            busy = false
        }
    }
    val saved = until
    val note = when {
        busy -> stringResource(R.string.ferry_timetable_saving)
        failed -> stringResource(R.string.ferry_timetable_failed)
        saved != null -> {
            val day = android.text.format.DateFormat.getBestDateTimePattern(app.vela.ui.AppLocale.effective(), "EEEMMMd")
            stringResource(R.string.ferry_timetable_until, java.text.SimpleDateFormat(day, app.vela.ui.AppLocale.effective()).format(java.util.Date(saved * 1000)))
        }
        else -> null
    }
    note?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = dim, modifier = Modifier.padding(top = 8.dp)) }
    if (busy) return
    FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        TextButton(onClick = ::save, modifier = Modifier.dpadHighlight()) {
            Text(stringResource(if (saved == null) R.string.ferry_timetable_save else R.string.ferry_timetable_update))
        }
        if (saved != null) {
            TextButton(onClick = { scope.launch { timetables.remove(place.location); look() } }, modifier = Modifier.dpadHighlight()) {
                Text(stringResource(R.string.ferry_timetable_remove))
            }
        }
    }
}
