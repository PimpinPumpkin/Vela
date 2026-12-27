package app.vela.ui.nav

import app.vela.core.model.LatLng
import java.util.Locale

/** [at] in degrees, minutes and seconds, as the arrival card prints the spot: 38°33'10.8"N 121°44'24.0"W. */
internal fun formatSpot(at: LatLng): String {
    fun one(value: Double, positive: String, negative: String): String {
        // Whole tenths of a second, so a rounded 60.0 carries into the minute and the degree.
        val tenths = Math.round(kotlin.math.abs(value) * 36_000.0)
        val seconds = (tenths % 600) / 10.0
        return String.format(Locale.US, "%d°%02d'%04.1f\"%s", tenths / 36_000, (tenths / 600) % 60, seconds, if (value >= 0) positive else negative)
    }
    return one(at.lat, "N", "S") + " " + one(at.lng, "E", "W")
}
