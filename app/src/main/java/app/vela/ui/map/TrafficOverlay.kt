package app.vela.ui.map

// Display a 512 px raster tile at 160 dp so its bands match the road widths on high-density screens.
internal object TrafficOverlay {
    const val TILE_SIZE_DP = 160
    const val MIN_ZOOM = 5f
    const val MAX_ZOOM = 18f
    const val OPACITY = 0.90f

    private val SCALE_1X_SUFFIX = Regex("""!5m1!1e0(?=$|[!?&])""")
    private val ROADMAP_SET = Regex("""!2sRoadmap(?=$|[!?&])""")

    fun tileUrl(template: String, dark: Boolean): String {
        val scaled = SCALE_1X_SUFFIX.replace(template, "!5m2!1e0!5f2")
        return if (dark) ROADMAP_SET.replace(scaled, "!2sRoadmapDark") else scaled
    }
}
