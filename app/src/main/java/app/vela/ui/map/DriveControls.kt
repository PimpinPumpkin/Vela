package app.vela.ui.map

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import app.vela.core.data.TrafficControl
import app.vela.core.model.TravelMode
import app.vela.core.nav.DriveLights
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** What the map draws of the traffic controls: in a running drive only the next three lights ([DriveLights]), else all of them. */
@Composable
internal fun driveControls(state: MapUiState): List<TrafficControl> {
    val all = state.trafficControls
    val line = state.activeRoute?.polyline?.takeIf { state.navigating && state.travelMode == TravelMode.DRIVE }
    // Laid along the route off the main thread: a long route has many points.
    val lights by produceState(emptyList<DriveLights.Light>(), line, all) {
        value = line?.let { withContext(Dispatchers.Default) { DriveLights.onRoute(it, all) } }.orEmpty()
    }
    if (line == null) return all
    val behind = DriveLights.behind(lights, state.nav.traveledM)
    // One list until a light is passed: the map uploads its controls again only when the list changes.
    return remember(all, lights, behind) { DriveLights.drawn(all, lights, behind) }
}
