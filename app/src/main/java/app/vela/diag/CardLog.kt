package app.vela.diag

import app.vela.core.model.Lane
import app.vela.core.model.Maneuver
import app.vela.core.model.ManeuverType
import app.vela.core.nav.TurnCard
import app.vela.core.replay.TripLog

/**
 * What the turn cards showed, for the recorded drive (TripLog `C` lines): the phone's card and, with
 * a car session up, the car's. Each screen's line is written when what it shows changes, never per
 * frame: a gate of numbers, flags and references is compared first, and only a change builds the
 * line ([TurnCard.phoneFace], [TurnCard.carFace]). The line goes through [app.vela.core.diag.TripLines],
 * whose sink writes it only while a real drive records. Called on the main thread.
 */
object CardLog {

    private class Gate {
        var route: Any? = null
        var step = Int.MIN_VALUE
        var band = -1
        var bits = -1
        var text: String? = null
        var cur: String? = null
        var payload: String? = null

        /** True when anything the card shows may have changed; remembers the new state. */
        fun moved(route: Any?, step: Int, band: Int, bits: Int, text: String?, cur: String?): Boolean {
            if (route === this.route && step == this.step && band == this.band && bits == this.bits && text == this.text && cur == this.cur) return false
            if (route !== this.route) payload = null
            this.route = route; this.step = step; this.band = band; this.bits = bits; this.text = text; this.cur = cur
            return true
        }

        /** True when [p] differs from the line written last for this route. */
        fun fresh(p: String): Boolean {
            if (p == payload) return false
            payload = p
            return true
        }
    }

    private val phoneGate = Gate()
    private val carGate = Gate()

    private fun bit(on: Boolean, at: Int) = if (on) 1 shl at else 0

    /** The phone's card, from the values `MapScreen`'s turn card is handed. [route] is the route
     *  being driven, [step] the shown step's index in it. */
    fun phone(
        route: Any?, step: Int, type: ManeuverType, text: String, road: String?, ref: String?, lanes: List<Lane>, laneHint: String?,
        nextText: String?, nextType: ManeuverType?, nextDistanceM: Double?, currentRef: String?,
        distanceM: Double, laneShow: Double, previewing: Boolean, offRoute: Boolean, noSignal: Boolean, track: Boolean, banned: Boolean,
    ) {
        val off = TurnCard.offLine(offRoute, noSignal, previewing)
        val lanesOn = TurnCard.lanesShown(distanceM, laneShow, previewing, off, lanes, laneHint)
        val thenOn = TurnCard.thenShown(type, nextText, nextType, nextDistanceM, distanceM, laneShow, lanesOn, previewing, off)
        val band = TripLog.bandIndex(distanceM)
        val bits = bit(previewing, 0) or bit(offRoute, 1) or bit(noSignal, 2) or bit(track, 3) or bit(banned, 4) or
            bit(lanesOn, 5) or bit(thenOn, 6) or (type.ordinal shl 8)
        if (!phoneGate.moved(route, step, band, bits, text, currentRef)) return
        val face = runCatching {
            TurnCard.phoneFace(
                step, type, text, road, ref, lanes, laneHint, nextText, nextType, nextDistanceM, currentRef,
                distanceM, laneShow, previewing, offRoute, noSignal, track, banned, TripLog.BANDS[band],
            )
        }.getOrNull() ?: return
        val p = TripLog.cardPayload(face)
        if (phoneGate.fresh(p)) app.vela.core.diag.TripLines.add("C", p)
    }

    /** The car's card: the step [m] at [step] of [route] with [then] after it, as
     *  `car/screen/ActiveNavCarScreen` hands it to the host, its lanes and "then" within [laneShow]. */
    fun car(route: Any?, step: Int, m: Maneuver, then: Maneuver?, distanceM: Double, narrow: Boolean, lanesOn: Boolean, paused: Boolean, thenGapM: Double = m.distanceMeters, laneShow: Double = TurnCard.LANE_SHOW_M) {
        val band = TripLog.bandIndex(distanceM)
        val thenOn = then != null && TurnCard.carThenShown(thenGapM, distanceM, laneShow)
        val lanes = lanesOn && distanceM <= laneShow
        val bits = bit(narrow, 0) or bit(lanesOn, 1) or bit(paused, 2) or bit(thenOn, 3) or bit(lanes, 4)
        if (!carGate.moved(route, step, band, bits, null, null)) return
        val face = runCatching { TurnCard.carFace(step, m, then, distanceM, narrow, lanesOn, paused, TripLog.BANDS[band], thenGapM = thenGapM, laneShow = laneShow) }.getOrNull() ?: return
        val p = TripLog.cardPayload(face)
        if (carGate.fresh(p)) app.vela.core.diag.TripLines.add("C", p)
    }
}
