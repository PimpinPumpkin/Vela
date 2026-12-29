package app.vela.ui.map

import android.util.LruCache
import app.vela.core.data.TrafficControl
import app.vela.core.gtiles.GLights
import app.vela.core.gtiles.GTileDecoder
import app.vela.core.gtiles.GTileKey
import app.vela.core.model.LatLng
import app.vela.ui.GoogleMapDetail

/** The browse map's traffic lights stand where Google's do, wherever the phone holds its close tiles ([GLights]). No request of its own. A drive keeps its own set. */
internal object GoogleLights {
    const val SETTLE_MS = 500L
    private const val MOST_TILES = 300
    private val read = LruCache<GTileKey, List<LatLng>>(400)

    /** [controls] of the box (south, west, north, east) with Google's lights in place of Vela's. Reads files: worker. */
    fun settle(controls: List<TrafficControl>, south: Double, west: Double, north: Double, east: Double): List<TrafficControl> {
        if (!GoogleMapDetail.active) return controls
        val box = GoogleAreasPlan.Box(GoogleAreasPlan.worldX(west), GoogleAreasPlan.worldY(north), GoogleAreasPlan.worldX(east), GoogleAreasPlan.worldY(south))
        val lang = GoogleAreas.tileLang()
        val tiles = HashMap<GTileKey, List<LatLng>>()
        for (z in ZOOMS) {
            val keys = GoogleAreasPlan.cover(box, z)
            if (keys.size > MOST_TILES) break // too far out for any light
            for (k in keys) {
                if (z > ZOOMS.first && GTileKey(z - 1, k.x shr 1, k.y shr 1) in tiles) continue // the wider tile has them all
                tiles[k] = read.get(k) ?: GoogleMapDetail.source.tile(lang, k)?.let(GTileDecoder::decode)?.let(GLights::of)?.also { read.put(k, it) } ?: continue
            }
        }
        if (tiles.isEmpty()) return controls
        fun known(p: LatLng) = ZOOMS.any { z -> val n = 1 shl z
            GTileKey(z, (GoogleAreasPlan.worldX(p.lng) * n).toInt(), (GoogleAreasPlan.worldY(p.lat) * n).toInt()) in tiles }
        val (lights, rest) = controls.partition { it.kind == TrafficControl.Kind.SIGNAL }
        return rest + GLights.settle(lights.map { it.loc }, tiles.values.flatten(), ::known).map { TrafficControl(it, TrafficControl.Kind.SIGNAL) }
    }
    private val ZOOMS = GLights.TILES..GLights.TILES + 1
}
