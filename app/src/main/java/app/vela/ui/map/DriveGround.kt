package app.vela.ui.map

import app.vela.ui.AppTune
import org.maplibre.android.maps.Style
import java.util.WeakHashMap

// Skip land-use fills during a drive. Change zoom ranges before visibility changes trigger
// tile layout, so newly loaded tiles omit these shapes. Preserve the style's visibility flags.
internal object DriveGround {
    val LAYERS = listOf(
        "vela-commercial", "vela-plaza", "vela-pitch", "vela-wetland", "landuse_pitch", "landuse_track",
        "landuse_cemetery", "landuse_hospital", "landuse_school",
    )

    /** The maximum zooms to put back, per loaded style. */
    private val parked = WeakHashMap<Style, List<Pair<String, Float>>>()

    /** Main thread. */
    fun apply(style: Style, driving: Boolean) {
        val away = driving && AppTune.on("driveGround", true)
        if (away == (style in parked)) return
        if (away) parked[style] = style.parkLayers(LAYERS)
        else parked.remove(style)?.let(style::restoreLayers)
    }
}
