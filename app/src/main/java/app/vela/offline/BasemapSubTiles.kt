package app.vela.offline

import app.vela.core.tiles.MvtCutter
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import java.io.File

/**
 * Basemap tiles finer than zoom 14 (SPEC 6.1). OpenFreeMap serves the OpenMapTiles schema to zoom 14, and above it MapLibre lays out
 * the WHOLE z14 tile again at every integer zoom and writes the letters of all its street names, 2.4 km of them, anew in every frame
 * of a move. So the online basemap source declares maxzoom [maxZoom] and the requests above z14 are answered here: the parent z14
 * tile (a downloaded region file when one covers it, else the phone's own copy, else the network) is read once and the asked child is
 * cut from it ([MvtCutter]) on the OkHttp thread that asked, behind what draws, never on the main or render thread. MapLibre stores
 * the answers in its own tile cache like any download, so a child is cut once per cache lifetime.
 *
 * Caches: z14 parents seen passing through, [PARENT_CAP] bytes in memory and [DISK_CAP] bytes on disk, so zooming in on a place seen
 * before needs no network; cut children, [CHILD_CAP] bytes; [PARSED_KEEP] parsed parents. Those in memory are dropped on a severe
 * memory trim, the files by "Clear map cache" and Android's Clear cache.
 *
 * Dials, read at style load: `debug.vela.tune.zfSubtiles` 1 on (default), 0 off; `debug.vela.tune.zfSubMax` 15..18.
 * Offline with a downloaded region the style mounts the archive itself and never asks for these tiles.
 */
object BasemapSubTiles {
    /** Default deepest sub-tile zoom; `debug.vela.tune.zfSubMax` (15..18) overrides it at style load. */
    const val MAX_ZOOM = 17
    @Volatile var maxZoom = MAX_ZOOM
        private set
    private const val PARENT_Z = 14
    private const val PARENT_CAP = 12L shl 20
    private const val CHILD_CAP = 24L shl 20
    private const val DISK_CAP = 64L shl 20
    /** A street name may stand across a tile's edge: it needs the road beyond, 80 dp of it at the tile's own zoom. */
    private val WIDE = mapOf("transportation_name" to 640)
    /** The address carries the date of the bake: what is under it never changes. */
    private const val LIFE = "public, max-age=315360000"

    @Volatile private var on = false

    private class Lru(private val cap: Long) {
        private var bytes = 0L
        private val map = LinkedHashMap<String, ByteArray>(256, 0.75f, true)
        @Synchronized fun get(k: String): ByteArray? = map[k]
        @Synchronized fun put(k: String, v: ByteArray) {
            map.put(k, v)?.let { bytes -= it.size }
            bytes += v.size
            val it = map.entries.iterator()
            while (bytes > cap && it.hasNext()) {
                val e = it.next()
                if (e.key == k) continue
                bytes -= e.value.size
                it.remove()
            }
        }
        @Synchronized fun clear() {
            map.clear()
            bytes = 0
        }
    }

    private val parents = Lru(PARENT_CAP)
    private val children = Lru(CHILD_CAP)
    private val locks = java.util.concurrent.ConcurrentHashMap<String, Any>()
    private const val PARSED_KEEP = 4
    private val parsedKeep = object : LinkedHashMap<String, MvtCutter.Parsed>(4, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, MvtCutter.Parsed>?) = size > PARSED_KEEP
    }
    private var releaser: AutoCloseable? = null

    /** A basemap tile on OpenFreeMap (the live style's `backup_planet` and the bundled style's `planet`). */
    val TILE = Regex("""^(https://tiles\.openfreemap\.org/(?:backup_)?planet/[^/]+)/(\d+)/(\d+)/(\d+)\.pbf""")
    private const val QUERY = "vela_sub"
    private val INDEX = Regex("""^https://tiles\.openfreemap\.org/(?:backup_)?planet$""")
    /** The TileJSON the live style names; the query marks the copy whose maxzoom is raised here. */
    internal val TILEJSON = Regex("""^https://tiles\.openfreemap\.org/(?:backup_)?planet\?$QUERY=(1[5-8])$""")

    private fun dropMemory() {
        parents.clear()
        children.clear()
        synchronized(parsedKeep) { parsedKeep.clear() }
    }

    /**
     * The style JSON with the online basemap's maxzoom raised. Reads the dials. The live style names a TileJSON (`url`), whose
     * own maxzoom MapLibre obeys, so that URL gets a marker query and [tileJson] raises the maxzoom in the reply; the other URL also
     * keeps the two arms of the dial in separate cache entries. An inline `tiles` source (the bundled style) gets the maxzoom
     * directly. A style whose basemap is something else (a downloaded archive) comes back as it went in.
     */
    fun withMaxZoom(json: String): String {
        val enabled = (app.vela.ui.AppTune.local("zfSubtiles") ?: 1.0) >= 0.5
        val deepest = (app.vela.ui.AppTune.local("zfSubMax") ?: MAX_ZOOM.toDouble()).toInt().coerceIn(PARENT_Z + 1, PARENT_Z + 4)
        on = enabled
        maxZoom = deepest
        if (!enabled) return json
        if (releaser == null) releaser = runCatching {
            app.vela.ui.MemoryPressure.register { level -> if (app.vela.ui.MemoryPressure.isSevere(level)) dropMemory() }
        }.getOrNull()
        return raised(json, deepest)
    }

    internal fun raised(json: String, deepest: Int): String = runCatching {
        val root = org.json.JSONObject(json)
        val omt = root.getJSONObject("sources").optJSONObject("openmaptiles") ?: return json
        val url = omt.optString("url")
        val tiles = omt.optJSONArray("tiles")
        when {
            INDEX.matches(url) -> omt.put("url", "$url?$QUERY=$deepest")
            tiles != null && tiles.length() > 0 && TILE.find(tiles.getString(0).replace("{z}/{x}/{y}", "0/0/0")) != null -> omt.put("maxzoom", deepest)
            else -> return json
        }
        root.toString()
    }.getOrDefault(json)

    /** The raised TileJSON: fetched from the plain URL, maxzoom set to the zoom the query names, headers kept. Null if [req] is not one. */
    fun tileJson(chain: Interceptor.Chain, req: Request): Response? {
        val u = req.url.toString()
        val zm = TILEJSON.matchEntire(u)?.groupValues?.get(1)?.toInt() ?: return null
        val resp = chain.proceed(req.newBuilder().url(u.substringBefore('?')).build())
        if (!resp.isSuccessful) return resp
        val type = resp.body?.contentType()
        val text = resp.body?.string() ?: return resp
        val out = runCatching { org.json.JSONObject(text).put("maxzoom", zm).toString() }.getOrDefault(text)
        return resp.newBuilder().body(out.toResponseBody(type)).build()
    }

    /** A z14 tile on its way to MapLibre: keep its bytes so the zoom-in that follows cuts without a second download. */
    fun keepParent(base: String, z: Int, x: Int, y: Int, resp: Response): Response {
        if (!on || z != PARENT_Z || !resp.isSuccessful) return resp
        val body = resp.body ?: return resp
        val type = body.contentType()
        val bytes = runCatching { body.byteStream().use { app.vela.core.net.BoundedRead.readAtMost(it, MvtCutter.MAX_TILE_BYTES) } }.getOrNull()
            ?: return resp.newBuilder().code(502).message("tile unreadable or over cap").body(ByteArray(0).toResponseBody(null)).build()
        parents.put("$base/$x/$y", bytes)
        disk.put("$base/$x/$y", bytes)
        return resp.newBuilder().body(bytes.toResponseBody(type)).build()
    }

    /** The z14 tiles on disk, one file each, the longest unused gone first. In the app's cache folder. */
    private val disk = object {
        val root by lazy { File(org.maplibre.android.MapLibre.getApplicationContext().cacheDir, "basemap-z14") }
        private var puts = 0
        private fun file(key: String) = File(root.apply { mkdirs() }, key.substringAfter("://").replace(Regex("[^A-Za-z0-9_.-]"), "_"))
        fun get(key: String): ByteArray? = runCatching {
            file(key).takeIf { it.isFile }?.let { f ->
                f.setLastModified(System.currentTimeMillis())
                f.readBytes()
            }
        }.getOrNull()
        fun put(key: String, b: ByteArray) {
            runCatching {
                val f = file(key)
                val part = File(root, "${f.name}.${android.os.Process.myTid()}")
                part.writeBytes(b)
                if (!part.renameTo(f)) part.delete()
                if (synchronized(this) { puts++ % 32 } == 0) trim()
            }
        }
        private fun trim() {
            val all = root.listFiles()?.map { Triple(it, it.lastModified(), it.length()) }?.sortedBy { it.second } ?: return
            var size = all.sumOf { it.third }
            for ((f, _, n) in all) {
                if (size <= DISK_CAP) break
                if (f.delete()) size -= n
            }
        }
    }

    /** "Clear map cache": the kept parents go too. */
    fun clear() {
        dropMemory()
        runCatching { disk.root.listFiles()?.forEach { it.delete() } }
    }

    /** Behind what draws the map, yet on the fast cores: the background group has only the slow ones, where one tile took 0.6 s. */
    private inline fun <T> behind(work: () -> T): T {
        val tid = android.os.Process.myTid()
        val prio = runCatching { android.os.Process.getThreadPriority(tid) }.getOrDefault(0)
        runCatching { android.os.Process.setThreadPriority(5) }
        try {
            return work()
        } finally {
            runCatching { android.os.Process.setThreadPriority(prio) }
        }
    }

    /**
     * The answer for a basemap request above z14, or null to leave it alone. [archive] gives a downloaded region's z14 tile;
     * otherwise the phone's own copy, or the parent is fetched through [chain] (a failed parent fetch is handed back as the child's
     * answer, so MapLibre falls back to the z14 tile it holds, as it does for any error). The parent is read once for all its
     * children; each child is cut when it is asked for, several at a time. With [network] false (the map held offline) a parent
     * the phone does not have gives null.
     */
    fun answer(
        chain: Interceptor.Chain, req: Request, base: String, z: Int, x: Int, y: Int, network: Boolean,
        archive: (Int, Int, Int) -> ByteArray?,
    ): Response? {
        // Not gated on the dial: a request above z14 exists only because a raised source asked for it.
        if (z <= PARENT_Z || z > PARENT_Z + 4) return null
        val key = "$base/$z/$x/$y"
        children.get(key)?.let { return ok(req, it) }
        val d = z - PARENT_Z
        val px = x shr d
        val py = y shr d
        val pkey = "$base/$px/$py"
        val lock = locks.computeIfAbsent(pkey) { Any() }
        val parsed = try {
            synchronized(lock) {
                synchronized(parsedKeep) { parsedKeep[pkey] } ?: run {
                    val parent = parents.get(pkey) ?: archive(PARENT_Z, px, py) ?: disk.get(pkey)?.also { parents.put(pkey, it) } ?: run {
                        if (LocalBasemapTiles.cacheOnly) return null // held offline: nothing is asked of the network
                        if (!network) return null
                        val url = req.url.toString().replace("/$z/$x/$y.pbf", "/$PARENT_Z/$px/$py.pbf")
                        val resp = chain.proceed(req.newBuilder().url(url).removeHeader("If-None-Match").removeHeader("If-Modified-Since").build())
                        if (!resp.isSuccessful) return resp
                        val b = runCatching { resp.body?.byteStream()?.use { app.vela.core.net.BoundedRead.readAtMost(it, MvtCutter.MAX_TILE_BYTES) } }.getOrNull()
                        resp.close()
                        b?.also {
                            parents.put(pkey, it)
                            disk.put(pkey, it)
                        } ?: return bad(req) // unreadable or over the cap
                    }
                    (behind { MvtCutter.open(parent) } ?: run {
                        android.util.Log.w("VelaSubTiles", "parent $px/$py refused (${parent.size} B)")
                        return bad(req)
                    }).also { p -> synchronized(parsedKeep) { parsedKeep[pkey] = p } }
                }
            }
        } finally {
            locks.remove(pkey, lock)
        }
        val kid = behind { parsed.child(d, x - (px shl d), y - (py shl d), wide = WIDE) } ?: return bad(req)
        children.put(key, kid)
        return ok(req, kid)
    }

    /** A parent that cannot be cut: an error, so MapLibre keeps drawing the z14 tile it holds. */
    private fun bad(req: Request): Response = Response.Builder().request(req).protocol(okhttp3.Protocol.HTTP_1_1).code(502)
        .message("bad parent").body(ByteArray(0).toResponseBody(null)).build()

    private fun ok(req: Request, bytes: ByteArray): Response = Response.Builder()
        .request(req).protocol(okhttp3.Protocol.HTTP_1_1).code(200).message("OK")
        .header("Content-Type", "application/x-protobuf")
        .header("Cache-Control", LIFE)
        .body(bytes.toResponseBody("application/x-protobuf".toMediaType()))
        .build()
}
