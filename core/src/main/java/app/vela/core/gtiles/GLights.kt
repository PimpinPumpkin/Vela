package app.vela.core.gtiles

import app.vela.core.model.LatLng
import app.vela.core.model.distanceTo
import kotlin.math.PI
import kotlin.math.atan
import kotlin.math.sinh

/**
 * Google's traffic lights, from its close tiles (SPEC 6.5): a symbol without words and without a type, at one point, in letter style [INK] (it lay under 4 of the 5 lights
 * on Google's screens that were checked, Dec 25 2026, and no other wordless symbol lay near one).
 */
object GLights {
    /** The first tiles that carry them: Google shows lights from its zoom 18. */
    const val TILES = 18
    private const val INK = 17164

    fun of(t: GTile): List<LatLng> = t.names.mapNotNull { n ->
        val at = n.at ?: return@mapNotNull null
        if (n.type.isNotEmpty() || n.lines.isNotEmpty() || n.main.firstOrNull()?.style != INK) return@mapNotNull null
        if (at[0] !in 0 until t.extent || at[1] !in 0 until t.extent) return@mapNotNull null // the tile it stands in has it
        val n2 = (1L shl t.z).toDouble()
        LatLng(Math.toDegrees(atan(sinh(PI * (1 - 2 * (t.y + at[1] / t.extent.toDouble()) / n2)))), (t.x + at[0] / t.extent.toDouble()) / n2 * 360 - 180)
    }

    /**
     * The lights to show: Google's where its tiles are [known], Vela's own elsewhere. OpenStreetMap maps a light at each arm of a junction, and their middle is the
     * grass inside where three streets meet. A light of Vela's at the border of the known part gives way to Google's of the same junction.
     */
    fun settle(ours: List<LatLng>, google: List<LatLng>, known: (LatLng) -> Boolean): List<LatLng> {
        val theirs = ArrayList<LatLng>()
        for (g in google) if (theirs.none { it.distanceTo(g) < SAME_M }) theirs += g // two zooms hold the same one
        return theirs + ours.filter { o -> !known(o) && theirs.none { it.distanceTo(o) < JUNCTION_M } }
    }
    private const val SAME_M = 8.0
    private const val JUNCTION_M = 40.0
}
