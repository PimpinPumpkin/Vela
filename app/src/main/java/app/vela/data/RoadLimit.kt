package app.vela.data

import app.vela.core.model.LatLng
import app.vela.offline.CellStore
import app.vela.offline.RoutingRegion

/**
 * Where the posted speed limit at a point is read (SPEC 4.7, Work beside the map): the routing
 * file of a downloaded region when that region really holds the roads there, else the streamed
 * speed-limit archives ([StreamedSpeedLimit]). The phone's badge and the car's sign
 * ([app.vela.car.CarRoadLimit]) decide it here.
 */
object RoadLimit {
    /** An untagged stretch this long past the last streamed limit clears it, on the phone's badge
     *  and the car's sign. A downloaded region's limit is kept longer (`SPEED_LIMIT_FORGET_M`). */
    const val STREAMED_FORGET_M = 150.0

    /**
     * Whether a downloaded region holds the roads at [p]: a grid cell by its box, a region by its
     * own boundary, never its box. A box reaches over the neighbor (a city across the state line
     * sat inside the box of a downloaded region that has no roads there), and skipping the
     * streamed limits on the box alone left such places with no speed limit at all. With no
     * region catalog yet, the router's own coverage ([engineCovers]) decides.
     * Dial `debug.vela.tune.streamLimits 1` reads the streamed limits over a downloaded region too.
     */
    fun holdsRoads(
        p: LatLng,
        cells: List<CellStore.Installed>,
        regions: List<RoutingRegion>,
        installedIds: Set<String>,
        engineCovers: () -> Boolean,
    ): Boolean {
        if (app.vela.ui.AppTune.local("streamLimits") == 1.0) return false
        if (cells.any { p.lat in it.s..it.n && p.lng in it.w..it.e }) return true
        if (regions.isEmpty()) return engineCovers()
        return regions.any { it.id in installedIds && it.covers(p.lat, p.lng) }
    }
}
