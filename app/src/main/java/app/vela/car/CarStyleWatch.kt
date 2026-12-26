package app.vela.car

import app.vela.core.data.tiles.MapStyle

/**
 * Whether the car map's loaded style still fits what the phone wants (SPEC 10.6): the map look,
 * and whether that look's patched style (`MapFonts`) was on disk when the style was planned. Plain
 * Kotlin for the unit test; [CarMapRenderer] asks once per [CarMapRenderer.STYLE_CHECK_MS].
 */
internal object CarStyleWatch {
    enum class Stale {
        /** Settings > Appearance > Map look changed since the style was planned. */
        LOOK,
        /** The look's patched style appeared since the plain URL, or the bundled Liberty, stood in for it. */
        PATCHED,
        /** The look's patched style was dropped (`MapFonts` evicts it when the font host fails). */
        UNPATCHED,
    }

    /**
     * Why a style planned for [planned], with the look's patched file listed or not
     * ([plannedPatched]), no longer fits [look] with [patched] listed now; null when it fits or
     * nothing is loaded yet. The plan records the same test it was planned with, so a patched file
     * that is listed but cannot be read builds the style once, not once a second.
     */
    fun stale(planned: MapStyle?, plannedPatched: Boolean, look: MapStyle, patched: Boolean): Stale? = when {
        planned == null -> null
        planned != look -> Stale.LOOK
        plannedPatched == patched -> null
        patched -> Stale.PATCHED
        else -> Stale.UNPATCHED
    }

    /**
     * The phone's rule for a look Vela does not paint (`isMapDark`): it is as dark as it comes,
     * also while the bundled Liberty stands in for it offline. Null when the theme decides.
     */
    fun lookDark(look: MapStyle): Boolean? = if (look.painted) null else look.darkLook
}
