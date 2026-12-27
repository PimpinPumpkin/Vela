package app.vela.ui.map

import app.vela.core.model.LatLng
import app.vela.core.model.distanceTo

/**
 * Where the suggestions look for places while the user types (SPEC 5.6, Suggestions and addresses).
 *
 * The map keeps the view of the last place opened or searched for, and the autocomplete lists a
 * chain's branches around the point it is given: from Davis with the map left over Sacramento,
 * "starbucks" listed four branches 22 to 26 km away and not the one at 0.9 km. So the point is the
 * user when they are within [FAR_M] of the view, the distance inside which a submitted search ranks
 * from them too. A view the user dragged to by hand, with themselves off it, is one they are
 * looking at, and keeps the point.
 */
internal object SuggestFrom {
    /** Farther than this from the view, the user is looking at another area. */
    const val FAR_M = 50_000.0

    /** The window's height around the user, or the view's when that is less and they are in it. In a
     *  taller one Google lists a chain's better known branches over the nearer ones: "bank of america"
     *  from midtown Sacramento gave the nearest at 1.1 km over 6 km and at 4.6 km over 20 km. A
     *  landmark or a city answers the same over 3 km and 100 km. Dial `suggestAroundKm`. */
    const val AROUND_YOU_M = 6_000.0

    data class Window(val at: LatLng?, val spanM: Double?)

    /** The point and window height to ask with. [youInView]: the user is on screen. [byHand]: the
     *  view is one the user dragged to ([byHand]). */
    fun window(view: LatLng?, spanM: Double?, you: LatLng?, youInView: Boolean, byHand: Boolean, on: Boolean = true, aroundM: Double = AROUND_YOU_M): Window = when {
        view == null -> Window(you, spanM ?: aroundM)
        !on || you == null || you.distanceTo(view) >= FAR_M -> Window(view, spanM)
        youInView -> Window(you, minOf(spanM ?: aroundM, aroundM))
        byHand -> Window(view, spanM)
        else -> Window(you, aroundM)
    }

    /** The view is still the one a drag of the bare map ended at, [agoMs] ago: no farther from
     *  there than half its own height, and no longer ago than [limitMs]. */
    fun byHand(view: LatLng?, spanM: Double?, draggedTo: LatLng?, agoMs: Long, limitMs: Long): Boolean =
        view != null && draggedTo != null && agoMs in 0..limitMs && view.distanceTo(draggedTo) <= (spanM ?: 0.0) / 2
}
