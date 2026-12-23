package app.vela.offline

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.util.zip.ZipInputStream

/**
 * The map's fonts and sprite on disk, so the basemap renders with no signal. A labeled vector tile
 * only completes once every glyph range it needs and the style's sprite have RESOLVED; with a
 * remote host that never answers, every such tile stays incomplete and the map is blank. Serving
 * them from `file://` fixes that (`asset://` hung the same way as the network on this engine).
 *
 * The glyph pack is the `map-fonts` release (the Roboto-over-Noto set Vela already serves from its
 * GitHub Pages online), unzipped into `files/glyphs/<stack>/<range>.pbf`; it rides along with the
 * first basemap download. The sprite is bundled in the APK and copied into `files/sprites/` once.
 */
object GlyphPackStore {
    private val PACK_URL: String get() = app.vela.core.config.VelaLinks.mapFontsPack()
    private val mutex = Mutex()
    /** The glyph set's generation. 2 = Google Sans Flex over Roboto over Noto (2026-09-30); a pack
     *  unzipped before that has no marker and reads as 1. The asset name on the release is fixed,
     *  so this is how a phone learns its copy is the older set. */
    private const val PACK_VERSION = 2
    private fun versionFile(context: Context) = File(glyphRoot(context), "version.txt")

    /** Installed, but an older glyph set than the one published. It still draws; [ensureInstalled]
     *  with `refresh` replaces it. */
    fun stale(context: Context): Boolean =
        installed(context) && (runCatching { versionFile(context).readText().trim().toInt() }.getOrDefault(1) < PACK_VERSION)

    private fun glyphRoot(context: Context) = File(StorageLocation.root(context), "glyphs")
    private fun spriteRoot(context: Context) = File(context.filesDir, "sprites")

    /** The bundled Liberty asset asks for Roboto stacks; the pack (and the live style) carry the
     *  composited set under the Noto names. */
    fun stackName(font: String): String = when (font) {
        "Roboto Regular" -> "Noto Sans Regular"
        "Roboto Italic" -> "Noto Sans Italic"
        "Roboto Medium", "Roboto Bold" -> "Noto Sans Bold"
        else -> font
    }

    fun installed(context: Context): Boolean = File(glyphRoot(context), "Noto Sans Regular/0-255.pbf").isFile

    /** The style `glyphs` template for the installed pack, or null when it is not on disk. */
    fun glyphUrl(context: Context): String? {
        if (!installed(context)) return null
        GlyphFallback.overlayPack(context) // the pack has no Medium stack; a no-op once written
        return "file://${glyphRoot(context).absolutePath}/{fontstack}/{range}.pbf"
    }

    /** The style `sprite` base for the copied sprite, or null if the copy failed. */
    fun spriteUrl(context: Context): String? {
        ensureSprite(context)
        return if (File(spriteRoot(context), "ofm.json").isFile) "file://${spriteRoot(context).absolutePath}/ofm" else null
    }

    /** Copy the bundled sprite (OpenFreeMap's, 4 files, ~230 KB) into files/ once. */
    fun ensureSprite(context: Context) {
        val root = spriteRoot(context)
        if (File(root, "ofm@2x.png").isFile) return
        runCatching {
            root.mkdirs()
            for (name in listOf("ofm.json", "ofm.png", "ofm@2x.json", "ofm@2x.png")) {
                context.assets.open("sprites/$name").use { input -> File(root, name).outputStream().use { input.copyTo(it) } }
            }
        }
    }

    /** Download and unzip the glyph pack if it is not installed. True when installed afterwards. */
    suspend fun ensureInstalled(context: Context, http: OkHttpClient, refresh: Boolean = false): Boolean = withContext(Dispatchers.IO) {
        mutex.withLock {
            val root = glyphRoot(context)
            // Staged and swapped beside the pack. The cache folder is always internal and the pack
            // can be on the card, and a rename across volumes fails after the old pack is gone.
            val staging = File(root.parentFile, "glyphs.new")
            val old = File(root.parentFile, "glyphs.old")
            if (!root.exists() && old.exists()) old.renameTo(root) // a swap that was cut short
            // A stale pack is replaced only when asked (the caller checks the connection); a failed
            // refresh leaves the old pack in place, which still draws every label.
            if (installed(context) && !(refresh && stale(context))) return@withLock true
            val tmp = File(context.cacheDir, "map-fonts.zip.tmp")
            val client = http.newBuilder().callTimeout(0, java.util.concurrent.TimeUnit.SECONDS).readTimeout(60, java.util.concurrent.TimeUnit.SECONDS).build()
            runCatching {
                client.newCall(Request.Builder().url(PACK_URL).build()).execute().use { resp ->
                    if (!resp.isSuccessful) error("HTTP ${resp.code}")
                    resp.body!!.byteStream().use { input -> tmp.outputStream().use { input.copyTo(it) } }
                }
                staging.deleteRecursively(); staging.mkdirs()
                ZipInputStream(tmp.inputStream().buffered()).use { zip ->
                    while (true) {
                        val e = zip.nextEntry ?: break
                        if (e.isDirectory || !e.name.endsWith(".pbf")) { zip.closeEntry(); continue }
                        // "<stack>/<range>.pbf", possibly under a top folder in the archive
                        val parts = e.name.split('/').filter { it.isNotBlank() }
                        if (parts.size < 2) { zip.closeEntry(); continue }
                        val out = File(staging, "${parts[parts.size - 2]}/${parts.last()}")
                        out.parentFile?.mkdirs()
                        out.outputStream().use { zip.copyTo(it) }
                        zip.closeEntry()
                    }
                }
                check(File(staging, "Noto Sans Regular/0-255.pbf").isFile) { "pack has no Noto Sans Regular" }
                File(staging, "version.txt").writeText(PACK_VERSION.toString())
                old.deleteRecursively()
                if (root.exists()) check(root.renameTo(old)) { "could not set the old pack aside" }
                if (!staging.renameTo(root)) { old.renameTo(root); error("rename failed") }
                old.deleteRecursively()
                tmp.delete()
                android.util.Log.i("VelaBasemap", "glyph pack installed")
                true
            }.getOrElse {
                tmp.delete(); staging.deleteRecursively()
                android.util.Log.w("VelaBasemap", "glyph pack install failed", it); installed(context)
            }
        }
    }

    fun delete(context: Context) {
        glyphRoot(context).deleteRecursively()
    }
}
