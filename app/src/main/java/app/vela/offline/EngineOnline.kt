package app.vela.offline

import org.maplibre.android.MapLibre

/**
 * MapLibre holds every HTTP request, with no timeout, while its connectivity receiver says there is
 * no network, a request [LocalBasemapTiles] would answer from a file included. The car map and the
 * phone map both draw from file tiles offline, and the setting is one for the whole engine, so each
 * says whether it needs the engine told it is connected, and the engine is told so while either
 * does. With neither, the receiver decides again.
 */
object EngineOnline {
    private val holders = HashSet<String>()

    @Synchronized
    fun hold(owner: String, on: Boolean) {
        val before = holders.isNotEmpty()
        if (on) holders += owner else holders -= owner
        val after = holders.isNotEmpty()
        if (before != after) runCatching { MapLibre.setConnected(if (after) true else null) }
    }
}
