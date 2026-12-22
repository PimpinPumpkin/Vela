package app.vela.ui.map

import app.vela.core.model.Place
import app.vela.core.model.SavedPlace
import app.vela.core.util.PlaceNames
import app.vela.core.model.distanceTo

/** Which search result is the address the user picked as Home or Work. */
internal object ShortcutPoint {
    private const val SAME_POINT_M = 3.0
    private const val FAR_M = 1_000.0

    /** The nearest of [hits] with the name of [sp], or null when it is where the shortcut already is, or too far to be it. */
    fun exact(hits: List<Place>, sp: SavedPlace): Place? =
        hits.filter { PlaceNames.agree(it.name, sp.name) }.minByOrNull { it.location.distanceTo(sp.location) }
            ?.takeIf { it.location.distanceTo(sp.location) in SAME_POINT_M..FAR_M }
}
