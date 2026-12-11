package app.vela.ui.map

import app.vela.core.location.RoadSnap
import app.vela.ui.AppTune

/**
 * The road heading's dials (SPEC 11.5, issue #1131): with no route, the direction of the road the
 * fix is snapped onto ([RoadSnap.roadDeg]) turns the view instead of the GPS course, on the phone's
 * free-drive follow and the car screen. Off unless `roadHeading` is set. Read once a fix.
 */
internal object RoadHeadingDials {
    fun on(): Boolean = AppTune.on("roadHeading", false)

    /** The snap call's shape of [RoadSnap.roadDeg]: the stretch it is fitted over and the corner
     *  that ends it. */
    fun spanM(): Double = AppTune.value("roadHeadingSpanM", RoadSnap.HEADING_SPAN_M).coerceIn(0.0, 200.0)
    fun bendDeg(): Double = AppTune.value("roadHeadingBendDeg", RoadSnap.HEADING_BEND_DEG).coerceIn(5.0, 90.0)

    /** [RoadSnap.heading] with the hold and leave angles from the dials. */
    fun steer(snap: RoadSnap, courseDeg: Double): Double {
        val hold = AppTune.value("roadHeadingHoldDeg", RoadSnap.HEADING_HOLD_DEG).coerceIn(0.0, RoadSnap.MAX_ANGLE_DEG)
        val leave = AppTune.value("roadHeadingLeaveDeg", RoadSnap.HEADING_LEAVE_DEG).coerceIn(hold, RoadSnap.MAX_ANGLE_DEG)
        return snap.heading(courseDeg, hold, leave)
    }
}
