package app.vela.core.nav

import app.vela.core.model.LatLng

/**
 * Which side of the road traffic keeps to at a place. The open router's own field for it reads
 * "right" in every country, so the app answers from its country borders (`RegionPolys.drivesLeft`).
 */
object DrivingSide {
    /** True where traffic keeps left, false where it keeps right, null where the country is not known. */
    @Volatile var leftAt: ((LatLng) -> Boolean?)? = null
}
