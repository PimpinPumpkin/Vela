package app.vela.offline

import android.content.Context
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap

/**
 * The map's letters from the app itself. It sits in the HTTP client MapLibre uses
 * ([LocalBasemapTiles.installIntoMapLibre]) and answers glyph requests from the ranges in `assets/glyphs`
 * (`scripts/build-map-letters.py`):
 *
 *  - FIRST for the two faces the map's names are written in ([LOCAL_FIRST_STACKS]), which the font host does not
 *    have: "Noto Sans Regular" is Roboto Regular and "Noto Sans Medium" is Google Sans Medium, both for Latin,
 *    Greek, Cyrillic, Vietnamese and punctuation. Other scripts come from the host's "Noto Sans Regular".
 *  - for the other stacks only when the host fails (no DNS, a timeout, an HTTP error), and failing that from
 *    OpenFreeMap's own Noto glyphs, the host the tiles already need. Without it every name in a stack that was not
 *    cached yet was missing while the host was down.
 */
class GlyphFallback(
    private val host: () -> String,
    private val bundled: (stack: String, range: String) -> ByteArray?,
) : Interceptor {

    override fun intercept(chain: Interceptor.Chain): Response {
        val req = chain.request()
        val url = req.url.toString()
        val fontsBase = host()
        val key = parse(url, fontsBase) ?: parse(url, OFM_FONTS)?.takeIf { it.first in LOCAL_FIRST_STACKS } ?: return chain.proceed(req)
        val (stack, range) = key
        if (stack in LOCAL_FIRST_STACKS) bundled(stack, range)?.let { bytes -> return pbfResponse(req, bytes) }
        // The host has no Medium: ranges outside the bundle (CJK, Arabic, Thai) come from Regular.
        if (stack == MEDIUM_STACK) {
            val regBase = if (url.startsWith(fontsBase.trimEnd('/') + "/")) fontsBase.trimEnd('/') else OFM_FONTS
            val regReq = req.newBuilder().url("$regBase/${encodeStack(REGULAR_FALLBACK_STACK)}/$range.pbf").build()
            var regFail: IOException? = null
            val regResp = try { chain.proceed(regReq) } catch (e: IOException) { regFail = e; null }
            if (regResp != null && (regResp.isSuccessful || regResp.code == 304)) return regResp
            regResp?.close()
            bundled(REGULAR_FALLBACK_STACK, range)?.let { bytes -> return pbfResponse(req, bytes) }
            if (regBase != OFM_FONTS) {
                val ofmReg = req.newBuilder().url("$OFM_FONTS/${encodeStack(REGULAR_FALLBACK_STACK)}/$range.pbf").build()
                return try { chain.proceed(ofmReg) } catch (e: IOException) { throw regFail ?: e }
            }
            throw regFail ?: IOException("glyph $stack/$range unavailable")
        }
        var failure: IOException? = null
        val first = try {
            chain.proceed(req)
        } catch (e: IOException) {
            failure = e
            null
        }
        // 304 is MapLibre's own conditional request answered: its cached copy is the good one.
        if (first != null && (first.isSuccessful || first.code == 304)) return first
        first?.close()
        bundled(stack, range)?.let { bytes ->
            return pbfResponse(req, bytes)
        }
        val alt = req.newBuilder().url("$OFM_FONTS/${encodeStack(stack)}/$range.pbf").build()
        return try {
            chain.proceed(alt)
        } catch (e: IOException) {
            throw failure ?: e
        }
    }

    private fun pbfResponse(req: okhttp3.Request, bytes: ByteArray): Response = Response.Builder()
        .request(req)
        .protocol(Protocol.HTTP_1_1)
        .code(200)
        .message("OK")
        .header("Content-Type", "application/x-protobuf")
        .body(bytes.toResponseBody("application/x-protobuf".toMediaType()))
        .build()

    private fun encodeStack(stack: String): String =
        java.net.URLEncoder.encode(stack, "UTF-8").replace("+", "%20")

    companion object {
        /** OpenFreeMap's plain Noto glyphs; the live Liberty style's own glyph host. */
        const val OFM_FONTS = "https://tiles.openfreemap.org/fonts"
        const val MEDIUM_STACK = "Noto Sans Medium"
        private const val REGULAR_FALLBACK_STACK = "Noto Sans Regular"
        val LOCAL_FIRST_STACKS = setOf(REGULAR_FALLBACK_STACK, MEDIUM_STACK)
        internal val BUNDLED_RANGES = listOf("0-255", "256-511", "768-1023", "1024-1279", "7680-7935", "8192-8447")
        /** Raise when the bundled glyph files change, so an installed offline pack is given them again. */
        private const val FACES_VERSION = "1"
        private val FILE = Regex("""^([^/?#]+)/(\d+-\d+)\.pbf(?:[?#].*)?$""")

        /** (stack, range) when [url] is a glyph request to [fontsBase], else null. */
        fun parse(url: String, fontsBase: String): Pair<String, String>? {
            val base = fontsBase.trimEnd('/') + "/"
            if (!url.startsWith(base)) return null
            val m = FILE.find(url.substring(base.length)) ?: return null
            val stack = runCatching { java.net.URLDecoder.decode(m.groupValues[1].replace("+", "%2B"), "UTF-8") }.getOrNull() ?: return null
            return stack to m.groupValues[2]
        }

        private val cache = ConcurrentHashMap<String, ByteArray>()

        @Volatile private var appContext: Context? = null

        /** Called once from [app.vela.ui.map.MapFonts.init] so the bundled ranges can be read. */
        fun attach(context: Context) {
            val app = context.applicationContext
            appContext = app
            Thread { overlayPack(app) }.start()
        }

        private fun asset(stack: String, range: String): ByteArray? {
            val k = "$stack/$range"
            return cache[k] ?: appContext?.let { c ->
                runCatching { c.assets.open("glyphs/$k.pbf").use { it.readBytes() } }.getOrNull()?.also { cache[k] = it }
            }
        }

        /** The interceptor wired to the app's assets; [host] is asked at every request, as the address can be changed remotely. */
        fun forApp(host: () -> String): GlyphFallback = GlyphFallback(host, ::asset)

        /** The installed offline pack is read from `file://`, which never passes this interceptor, and it has no Medium
         *  stack at all: a label asking for Medium waited for a file that does not exist. This writes the bundled faces
         *  into the pack and completes the Medium folder. Does nothing without a pack or when it is already done. */
        @Synchronized fun overlayPack(context: Context) {
            runCatching {
                val root = File(StorageLocation.root(context), "glyphs")
                val done = File(root, "bundled-faces.txt")
                if (!File(root, "$REGULAR_FALLBACK_STACK/0-255.pbf").isFile || (done.isFile && done.readText() == FACES_VERSION)) return
                overlay(root, ::asset)
                done.writeText(FACES_VERSION)
            }.onFailure { android.util.Log.w("VelaGlyphs", "offline pack faces not written", it) }
        }

        internal fun overlay(root: File, bundled: (stack: String, range: String) -> ByteArray?) {
            val medium = File(root, MEDIUM_STACK).apply { mkdirs() }
            for (stack in LOCAL_FIRST_STACKS) for (range in BUNDLED_RANGES) {
                val bytes = bundled(stack, range) ?: continue
                val tmp = File(root, "$stack/$range.tmp").apply { writeBytes(bytes) }
                val out = File(root, "$stack/$range.pbf")
                if (!tmp.renameTo(out)) { tmp.copyTo(out, overwrite = true); tmp.delete() }
            }
            // The other scripts draw in Regular, as they do online: links, or copies where the storage has no links.
            File(root, REGULAR_FALLBACK_STACK).listFiles().orEmpty().filter { it.name.endsWith(".pbf") }.forEach { f ->
                val m = File(medium, f.name)
                if (!m.exists()) runCatching { android.system.Os.symlink(f.absolutePath, m.absolutePath) }
                if (!m.exists()) f.copyTo(m, overwrite = true)
            }
        }
    }
}
