package app.vela.ui.place

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import app.vela.R
import app.vela.core.model.Route

/** Live traffic over this share of the usual time is no longer "the usual traffic". */
private const val USUAL_TRAFFIC_MAX_RATIO = 1.15

/** What the fastest drive's line says about the traffic it was picked in. */
internal enum class DriveTraffic { UNKNOWN, USUAL, SLOW }

/** [live] is whether the route has a live time, [ratio] that time over the usual one. */
internal fun driveTraffic(live: Boolean, ratio: Double?): DriveTraffic = when {
    !live -> DriveTraffic.UNKNOWN
    (ratio ?: 1.0) > USUAL_TRAFFIC_MAX_RATIO -> DriveTraffic.SLOW
    else -> DriveTraffic.USUAL
}

/** The words under a drive's time for the fastest route: Google's own for this route when its reply
 *  had them, else by the traffic. */
@Composable
internal fun driveLeadText(route: Route): String = route.routeNote ?: stringResource(
    when (driveTraffic(route.hasLiveTraffic, route.trafficRatio)) {
        DriveTraffic.UNKNOWN -> R.string.route_note_fastest
        DriveTraffic.USUAL -> R.string.route_note_usual
        DriveTraffic.SLOW -> R.string.route_note_traffic
    },
)
