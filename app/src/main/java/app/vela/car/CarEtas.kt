package app.vela.car

import android.content.Context
import androidx.car.app.model.CarColor
import androidx.car.app.navigation.model.Destination
import androidx.car.app.navigation.model.TravelEstimate
import androidx.car.app.navigation.model.Trip
import app.vela.R
import app.vela.core.nav.NavSession

/** The first destination in the Trip is the estimate on the drive screen. Names belong to the
 * destinations: some hosts replace the native duration when the estimate supplies trip text. */
internal class CarEtas(state: NavSession.State, stale: Boolean, imperial: Boolean, nowMs: Long) {
    data class Key(val label: String, val halfMinutes: Long, val hundredsM: Int, val color: CarColor?)
    class Target(val estimate: TravelEstimate, val key: Key)

    private fun target(label: String, meters: Double, estimate: TravelEstimate) =
        Target(estimate, Key(label, estimate.remainingTimeSeconds / 30, (meters / 100).toInt(), estimate.remainingTimeColor))

    val end = target(state.destinationLabel, state.remainingDistance, ManeuverMapper.destinationEstimate(
        state.remainingDistance, state.remainingDuration, nowMs, imperial, if (stale) null else state.etaTraffic?.destinationRatio,
    ))
    val stop = state.nextStop?.let {
        target(it.label, it.distanceM, ManeuverMapper.destinationEstimate(
            it.distanceM, it.seconds, nowMs, imperial, if (stale) null else state.nextStopTrafficRatio(),
        ))
    }
    val shown get() = (stop ?: end).estimate

    fun addTo(trip: Trip.Builder, context: Context) {
        fun add(target: Target, fallback: Int) {
            val name = target.key.label.ifBlank { context.getString(fallback) }
            trip.addDestination(Destination.Builder().setName(name).build(), target.estimate)
        }
        stop?.let { add(it, R.string.nav_bar_your_stop) }
        add(end, R.string.mapscreen_destination)
    }
}
