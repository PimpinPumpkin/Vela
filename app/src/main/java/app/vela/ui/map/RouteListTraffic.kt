package app.vela.ui.map

import app.vela.core.config.CalibrationStore
import app.vela.core.data.EtaSource
import app.vela.core.data.RouteTraffic
import app.vela.core.data.RouteTrafficSource
import app.vela.core.data.TrafficTrip
import app.vela.core.data.TripFetch
import app.vela.core.model.LatLng
import app.vela.core.model.Route
import app.vela.core.model.TravelMode

/**
 * Live traffic for the drive route list under "Use Vela without Google": one trip time per list
 * open, from Apple Maps, or from Bing when Apple gives none, kept five minutes per 200 m origin and
 * destination cell, laid over every alternative as a ratio against our own free-flow time
 * ([RouteTraffic]). The rows then read like Google mode's (`trafficRatio` drives the color and the word).
 */
object RouteListTraffic {
    private val source by lazy {
        RouteTrafficSource(
            apple = TripFetch { o, d ->
                if (!appleOn()) null
                else app.vela.core.placedata.AppleSuggest.shared.drive(o, d)?.let { TrafficTrip(it.seconds, it.meters, EtaSource.APPLE) }
            },
            bing = TripFetch { o, d ->
                if (!bingOn()) null
                else app.vela.data.BingEtaFetch.trip(o, d)?.let { (t, meters) -> TrafficTrip(t.live, meters, EtaSource.BING) }
            },
        )
    }

    private fun appleOn(): Boolean = app.vela.core.placedata.PlaceSources.on(app.vela.core.placedata.PlaceDataSource.APPLE) &&
        CalibrationStore.latest.tune("appleEta", 1.0) > 0.0

    private fun bingOn(): Boolean = app.vela.ui.BingDrivingTimes.on.value && CalibrationStore.latest.tune("bingEtaOff", 0.0) < 0.5

    /** The list waits this long for the answer once the router has finished; later than that it shows the plain times. */
    const val WAIT_MS = 2_500L

    /** Only a plain drive without Google: no stops (the source's time is for the direct trip), online, not under Low data, and a source's switch on. */
    fun wanted(mode: TravelMode, googleFree: Boolean, hasStops: Boolean, offline: Boolean): Boolean =
        mode == TravelMode.DRIVE && googleFree && !hasStops && !offline &&
            !app.vela.core.data.LowDataMode.enabled &&
            (appleOn() || bingOn())

    suspend fun ask(origin: LatLng, dest: LatLng): TrafficTrip? =
        source.trip(origin, dest) { runCatching { android.util.Log.i("VelaRouteTraffic", it) } }

    fun apply(routes: List<Route>, trip: TrafficTrip?): List<Route> = if (trip == null) routes else RouteTraffic.apply(routes, trip)
}
