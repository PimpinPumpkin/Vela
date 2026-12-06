package app.vela.core.data.google

import app.vela.core.model.LatLng
import java.math.BigDecimal

/**
 * The pb of Google's point lookup (`revealPb`, SPEC 3.1): a map view [SPAN_M] tall centered on
 * the point, in this install's window ([BrowserViewport]), then the point itself. The span goes
 * through [RequestShape.span], so no two requests carry the same one.
 */
object RevealPb {
    /** The view's span, the one Google's own dropped-pin request sent at street zoom. */
    const val SPAN_M = 1560.0

    fun build(template: String, at: LatLng): String {
        val lat = plain(at.lat)
        val lng = plain(at.lng)
        return template.replace("{SPAN}", RequestShape.span(SPAN_M))
            .replace("{VLNG}", lng).replace("{VLAT}", lat)
            .replace("{W}", BrowserViewport.width.toString()).replace("{H}", BrowserViewport.height.toString())
            .replace("{LNG}", lng).replace("{LAT}", lat)
    }

    /** A coordinate without an exponent: `Double.toString` writes 0.0009 as "9.0E-4". */
    private fun plain(v: Double): String = BigDecimal.valueOf(v).stripTrailingZeros().toPlainString()
}
