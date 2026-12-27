package app.vela.web

/** Hidden Maps pages read the document and scripts. Scrolling lists and the menu also need CSS. */
internal object WebDirectionsResourceFilter {
    private val MEDIA = listOf(".woff", ".woff2", ".ttf", ".jpg", ".jpeg", ".png", ".webp", ".mp4", ".webm")
    private val MAP_ASSETS = listOf(".gif", ".svg", ".ico", ".otf", ".eot")
    private val MAP_HOSTS = listOf("fonts.googleapis.com", "fonts.gstatic.com", "ggpht.com", "streetviewpixels-pa.googleapis.com")
    private val TILE_HOSTS = listOf("khms", "geo0.", "geo1.", "geo2.", "geo3.", "cbks")

    private fun media(host: String, path: String): Boolean =
        host == "googleusercontent.com" || host.endsWith(".googleusercontent.com") ||
            path.startsWith("/maps/vt") || MEDIA.any { path.endsWith(it) }

    /** Search serves menu images from thumbnail hosts. Keep its icons and styles for interaction. */
    fun shouldBlockMenu(host: String?, path: String?): Boolean {
        val h = host.orEmpty().lowercase()
        return h.startsWith("encrypted-tbn") || media(h, path.orEmpty().lowercase())
    }

    fun shouldBlock(host: String?, path: String?, isMainFrame: Boolean, keepStyles: Boolean = false): Boolean {
        if (isMainFrame) return false
        val h = host.orEmpty().lowercase()
        val p = path.orEmpty().lowercase()
        return media(h, p) || (!keepStyles && p.endsWith(".css")) || p.startsWith("/vt/") ||
            MAP_HOSTS.any { h == it || h.endsWith(".$it") } || TILE_HOSTS.any { h.startsWith(it) } ||
            MAP_ASSETS.any { p.endsWith(it) }
    }
}
