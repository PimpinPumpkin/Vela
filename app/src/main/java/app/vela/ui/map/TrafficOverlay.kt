package app.vela.ui.map

/**
 * Styling and tile-URL parameters for Google's live traffic raster overlay (`vela-traffic`).
 *
 * Google's `/maps/vt/pb=` traffic tiles were authored for 256 CSS px web tiles:
 * - At 1x (`!5m1!1e0`), a 256x256 PNG stretched onto a 2.6x-3.0x phone display smears into a
 *   blurry band; requesting native 2x (`!5m2!1e0!5f2`, 512x512 px) keeps dual carriageways and
 *   incident icons razor sharp.
 * - With MapLibre's `tileSize = 256`, zoomed-out tiles (`z8-z10`, where Google draws motorways
 *   at ~4% of the tile width) scale up to 180-360 dp per tile, producing 8-14 dp traffic bands
 *   over 1.5-3 dp basemap roads. Setting [TILE_SIZE_DP] to 160 keeps displayed tiles in the
 *   113-226 dp range (matching Google Maps' 3.5-6 dp traffic widths across every zoom) while
 *   delivering ~1:1 native pixel sharpness on 3x screens from 512x512 tiles.
 * - Dark themes swap `!2sRoadmap` for `!2sRoadmapDark` so Google serves its native dark-mode
 *   traffic palette instead of bright light-mode colors.
 */
internal object TrafficOverlay {
    /** MapLibre raster tile size in dp. Keeps traffic stroke widths aligned with Google Maps and
     *  the basemap roads across zoom levels while pairing 512x512 2x tiles at ~3.2 px/dp. */
    const val TILE_SIZE_DP = 160

    /** Google serves empty transparent tiles below z5. */
    const val MIN_ZOOM = 5f

    /** High enough that street-level zoom (`z15-z17`) keeps slim lane lines instead of stretching
     *  z16 tiles into blurry bands, while still capping deep close-ups where real-world streets
     *  scale 2x per zoom. */
    const val MAX_ZOOM = 18f

    /** Vibrant, crisp Google Maps opacity once lines are sharp and scaled to the roads. */
    const val OPACITY = 0.90f

    private val SCALE_1X_SUFFIX = Regex("""!5m1!1e0(?=$|[!?&])""")
    private val ROADMAP_SET = Regex("""!2sRoadmap(?=$|[!?&])""")

    /** Adapts a calibration `trafficTileUrl` template for HiDPI (`2x`) rendering and the active
     *  light/dark theme without disturbing non-Google or custom templates. */
    fun tileUrl(template: String, dark: Boolean): String {
        var out = template
        if (SCALE_1X_SUFFIX.containsMatchIn(out)) {
            out = SCALE_1X_SUFFIX.replace(out, "!5m2!1e0!5f2")
        }
        if (dark && ROADMAP_SET.containsMatchIn(out)) {
            out = ROADMAP_SET.replace(out, "!2sRoadmapDark")
        }
        return out
    }
}
