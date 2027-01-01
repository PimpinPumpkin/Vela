package app.vela.ui.map

import org.maplibre.android.style.layers.Layer
import org.maplibre.android.style.layers.LineLayer
import org.maplibre.android.style.layers.PaintPropertyValue

/**
 * Turns off the 300 ms ease MapLibre gives every paint property of this layer (SPEC 6.3, MapLibre
 * behavior). For a layer painted on the drive's steps: each paint starts a new ease of all the
 * layer's properties, changed or not, on top of the ones still running, and on a Pixel 8 Pro copying
 * those was 5.5 percent of the map's render thread in a pinch, for the arrow's layer alone. Set by
 * name, because the location indicator layer has no method for two of its own.
 */
internal fun Layer.paintAtOnce() {
    val names = if (this is LineLayer) LINE_PAINT else INDICATOR_PAINT
    val none = mapOf("duration" to 0, "delay" to 0)
    setProperties(*Array(names.size) { PaintPropertyValue<Any>(names[it] + "-transition", none) })
}

private val LINE_PAINT = arrayOf(
    "line-blur", "line-color", "line-dasharray", "line-gap-width", "line-offset", "line-opacity",
    "line-pattern", "line-translate", "line-width",
)

private val INDICATOR_PAINT = arrayOf(
    "accuracy-radius", "accuracy-radius-border-color", "accuracy-radius-color", "bearing",
    "bearing-image-size", "image-tilt-displacement", "location", "perspective-compensation",
    "shadow-image-size", "top-image-size",
)
