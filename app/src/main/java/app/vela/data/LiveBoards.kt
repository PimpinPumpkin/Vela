package app.vela.data

import app.vela.core.data.LowDataMode
import app.vela.core.data.transit.StopBoardPolicy
import app.vela.core.data.transit.Transitous
import app.vela.core.model.LatLng
import app.vela.core.model.StopDepartures
import app.vela.core.source.hasBoard
import app.vela.core.source.liveBoard
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient

/** The operators' own live boards on a stop's page (SPEC 8.z), where the open feed has the timetable and few or no live times. */
object LiveBoards {
    /** The open feed's stop ids around the last stop asked about; the board is asked again every 30 s, they stay. */
    @Volatile private var stops: Pair<LatLng, List<String>>? = null

    fun covers(at: LatLng): Boolean = !LowDataMode.enabled && LiveSites.live?.hasBoard(at, OtherSiteSwitches::on) == true

    /** [open] with the operator's live times, or null when it has enough of its own or the operator adds nothing. The open board is on screen while this runs. */
    suspend fun onto(http: OkHttpClient, open: StopDepartures, at: LatLng, name: String?): StopDepartures? {
        val live = LiveSites.live?.takeIf { covers(at) && StopBoardPolicy.needsGoogle(open) } ?: return null
        val ids = stops?.takeIf { it.first == at }?.second
            ?: withContext(Dispatchers.IO) { Transitous.stopsNear(http, at.lat, at.lng).flatMap { listOf(it.stopId) + it.siblingIds }.distinct() }.also { if (it.isNotEmpty()) stops = at to it }
        return live.liveBoard(open, name, at, ids, OtherSiteSwitches::on)
    }
}
