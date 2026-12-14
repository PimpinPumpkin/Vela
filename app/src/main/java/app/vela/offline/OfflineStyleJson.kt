package app.vela.offline

import org.json.JSONArray
import org.json.JSONObject

/**
 * The style rewrites that let a basemap draw with no signal (SPEC 7.5). The phone map mounts a
 * downloaded archive as a source of its own ([mount]), or keeps the streamed source for the tiles
 * MapLibre cached online ([filesFonts]). The car map's snapshotter cannot remove and re-add
 * layers, which the mounted source needs, so the car keeps `openmaptiles` and points its tiles at
 * [LocalBasemapTiles] ([fromFiles]), or keeps it streamed for the cache ([cachedStreets]). All of
 * them take the fonts and the sprite from disk.
 */
object OfflineStyleJson {
    /** The source id the phone map mounts a downloaded archive under. */
    const val LOCAL_SRC = "vela-basemap"
    private const val BASEMAP_SRC = "openmaptiles"

    /** [json] is the rewritten style; [layerIds] are the layers moved onto [LOCAL_SRC]. */
    class Mounted(val json: String, val layerIds: Set<String>)

    /**
     * The phone's rewrite: the `openmaptiles` source dropped and every layer that used it pointed
     * at [LOCAL_SRC], which the map adds once the style has loaded. [glyphs] and [sprite] are the
     * `file://` addresses from [GlyphPackStore], null when not on disk. Throws on a style that is
     * not JSON.
     */
    fun mount(json: String, glyphs: String?, sprite: String?): Mounted {
        val root = JSONObject(json)
        // The old id is referenced by the road-name dictionary and the hillshade guard, which
        // stay online-only; the archive under that id never loaded past the z0 tile.
        root.getJSONObject("sources").remove(BASEMAP_SRC)
        val layers = root.getJSONArray("layers")
        val moved = LinkedHashSet<String>()
        for (i in 0 until layers.length()) {
            val l = layers.getJSONObject(i)
            if (l.optString("source") == BASEMAP_SRC) { l.put("source", LOCAL_SRC); moved += l.getString("id") }
        }
        localResources(root, glyphs, sprite)
        return Mounted(root.toString(), moved)
    }

    /**
     * The phone's rewrite for the streamed map with no internet ([BasemapPick.CACHED]): the
     * sources stay as they are, so MapLibre's tile cache answers for `openmaptiles`, and the fonts
     * and sprite come from disk as in [mount]. Throws on a style that is not JSON.
     */
    fun filesFonts(json: String, glyphs: String?, sprite: String?): String {
        val root = JSONObject(json)
        localResources(root, glyphs, sprite)
        return root.toString()
    }

    /**
     * The car's rewrite: `openmaptiles` becomes a plain tile template, [tiles], that
     * [LocalBasemapTiles] answers from the downloaded files, zoomed to [maxZoom]. Every other
     * source is dropped with its layers (Natural Earth's shaded relief, Google's traffic raster):
     * they need the network, and a snapshot fails whole when one resource fails. Without the
     * glyph pack the labels go, since a remote glyph range cannot load either, and without the
     * sprite copy so does the sprite. Null when the style has no `openmaptiles` source or is not JSON.
     */
    fun fromFiles(json: String, tiles: String, maxZoom: Int, glyphs: String?, sprite: String?): String? = runCatching {
        val root = JSONObject(json)
        val sources = root.getJSONObject("sources")
        val old = sources.optJSONObject(BASEMAP_SRC) ?: return null
        val src = JSONObject()
            .put("type", "vector")
            .put("tiles", JSONArray(listOf(tiles)))
            .put("minzoom", 0)
            .put("maxzoom", maxZoom)
        old.optString("attribution").takeIf { it.isNotEmpty() }?.let { src.put("attribution", it) }
        basemapOnly(root, src)
        offlineResources(root, glyphs, sprite)
        root.toString()
    }.getOrNull()

    /**
     * The car's rewrite for the streamed map with no internet ([BasemapPick.CACHED], SPEC 7.5 rule
     * 5): `openmaptiles` stays as it is, so MapLibre's tile cache answers for it as on the phone,
     * and every other source is dropped with its layers, the fonts and sprite from disk, as in
     * [fromFiles]. Null when the style has no `openmaptiles` source or is not JSON.
     */
    fun cachedStreets(json: String, glyphs: String?, sprite: String?): String? = runCatching {
        val root = JSONObject(json)
        val src = root.getJSONObject("sources").optJSONObject(BASEMAP_SRC) ?: return null
        basemapOnly(root, src)
        offlineResources(root, glyphs, sprite)
        root.toString()
    }.getOrNull()

    /** [src] becomes the style's only source, under `openmaptiles`, and only the layers that read
     *  it, or no source at all, stay. */
    private fun basemapOnly(root: JSONObject, src: JSONObject) {
        val sources = root.getJSONObject("sources")
        for (id in sources.keys().asSequence().toList()) sources.remove(id)
        sources.put(BASEMAP_SRC, src)
        val layers = root.getJSONArray("layers")
        val kept = JSONArray()
        for (i in 0 until layers.length()) {
            val l = layers.getJSONObject(i)
            val s = l.optString("source")
            if (s.isEmpty() || s == BASEMAP_SRC) kept.put(l)
        }
        root.put("layers", kept)
    }

    /** The car's fonts and sprite from disk ([localResources]). Without the glyph pack the labels
     *  go, since a remote glyph range cannot load either, and without the sprite copy the sprite. */
    private fun offlineResources(root: JSONObject, glyphs: String?, sprite: String?) {
        localResources(root, glyphs, sprite)
        if (glyphs == null) {
            val layers = root.getJSONArray("layers")
            for (i in 0 until layers.length()) layers.getJSONObject(i).optJSONObject("layout")?.remove("text-field")
        }
        if (sprite == null) root.remove("sprite")
    }

    /**
     * The font stacks renamed to the pack's (the bundled Liberty asset asks for Roboto stacks, the
     * pack carries the composited set under the Noto names), and the glyphs and sprite pointed at
     * their `file://` copies when those exist. A labeled tile completes only once every glyph
     * range and the sprite resolve, and with no signal a remote host never answers.
     */
    private fun localResources(root: JSONObject, glyphs: String?, sprite: String?) {
        val layers = root.getJSONArray("layers")
        for (i in 0 until layers.length()) {
            val lay = layers.getJSONObject(i).optJSONObject("layout") ?: continue
            val tf = lay.optJSONArray("text-font") ?: continue
            val out = JSONArray()
            for (k in 0 until tf.length()) out.put(GlyphPackStore.stackName(tf.getString(k)))
            lay.put("text-font", out)
        }
        if (glyphs != null) root.put("glyphs", glyphs)
        if (sprite != null) root.put("sprite", sprite)
    }
}
