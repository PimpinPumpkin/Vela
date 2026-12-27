package app.vela.ui.place

import android.content.Context
import app.vela.core.phototext.OfflineAddonFile
import app.vela.core.phototext.OfflineAddonManifest
import app.vela.core.phototext.OfflineAddonPack
import app.vela.core.phototext.OfflineChecksum
import app.vela.core.phototext.OfflinePhotoManifest
import app.vela.core.phototext.OfflineScript
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import java.util.zip.GZIPInputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request

/**
 * The offline photo translation add-on on disk: `files/photo-translate/<path>` per manifest file, and a `<pack id>.ok`
 * marker written only after every file of the pack matched its size and SHA-256. Installed-ness is that marker plus the
 * sizes (a cheap check per call; the full hash runs at download time), so a half-finished or tampered download is never
 * loaded. Settings reads [state]; [MapViewModel] drives downloads through downloadLaunch.
 */
internal object OfflinePhotoAddon {
    data class State(
        val installed: Set<String> = emptySet(),
        val downloadingId: String? = null,
        /** 0..1 while bytes arrive, null while waiting to start. */
        val pct: Float? = null,
        val verifying: Boolean = false,
    )

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state.asStateFlow()

    val manifest: OfflineAddonManifest get() = OfflinePhotoManifest.catalog

    fun root(context: Context): File = File(context.filesDir, "photo-translate")

    fun file(context: Context, f: OfflineAddonFile): File = File(root(context), f.path)

    private fun marker(context: Context, pack: OfflineAddonPack) = File(root(context), pack.id + ".ok")

    fun isInstalled(context: Context, pack: OfflineAddonPack): Boolean =
        marker(context, pack).isFile && pack.files.all { file(context, it).let { f -> f.isFile && f.length() == it.size } }

    fun installedTranslators(context: Context): List<OfflineAddonPack> = manifest.translators.filter { isInstalled(context, it) }

    /** The readers that installed language packs carry for scripts the base reader cannot write. */
    fun scriptReaders(context: Context): Map<OfflineScript, File> = installedTranslators(context).mapNotNull { pack ->
        val reader = pack.readerFile ?: return@mapNotNull null
        OfflineScript.values().firstOrNull { it.id in pack.scripts }?.let { it to file(context, reader) }
    }.toMap()

    /** The scripts with a reader of their own among the languages [langs] (a country's). */
    fun scriptsWritten(langs: List<String>): Set<OfflineScript> = manifest.translators.filter { it.from in langs && it.readerFile != null }
        .flatMap { it.scripts }.mapNotNull { id -> OfflineScript.values().firstOrNull { it.id == id } }.toSet()

    fun readerInstalled(context: Context): Boolean = manifest.reader?.let { isInstalled(context, it) } == true

    /** The ids of every installed pack (reader and translators). */
    fun installedIds(context: Context): Set<String> = manifest.packs.filter { isInstalled(context, it) }.map { it.id }.toSet()

    /** The reader plus at least one translator: offline translation can run. */
    fun ready(context: Context): Boolean =
        manifest.reader?.let { isInstalled(context, it) } == true && installedTranslators(context).isNotEmpty()

    fun refresh(context: Context) {
        val ids = manifest.packs.filter { isInstalled(context, it) }.map { it.id }.toSet()
        _state.value = _state.value.copy(installed = ids)
    }

    fun markStart(id: String) { _state.value = _state.value.copy(downloadingId = id, pct = null, verifying = false) }
    fun markDone() { _state.value = _state.value.copy(downloadingId = null, pct = null, verifying = false) }

    private val client: OkHttpClient by lazy {
        // No call timeout: a 40 MB file on a slow link legitimately takes minutes; a stalled read still times out.
        OkHttpClient.Builder().connectTimeout(20, TimeUnit.SECONDS).readTimeout(30, TimeUnit.SECONDS).build()
    }

    /**
     * Downloads every file of [pack] not already present and verified, then writes the marker. Each file streams to
     * `<name>.part` (gunzipped on the fly when the manifest says gzip), its SHA-256 is computed while writing, and only a
     * file whose size and hash match is renamed into place: a cut connection or a wrong file leaves no file behind.
     * [active] is polled per chunk; false aborts into the same cleanup. Returns true when the pack is installed.
     */
    suspend fun download(context: Context, pack: OfflineAddonPack, active: () -> Boolean): Boolean = withContext(Dispatchers.IO) {
        val total = pack.downloadBytes.coerceAtLeast(1)
        var done = 0L
        try {
            for (f in pack.files) {
                val dest = file(context, f)
                val wire = if (f.downloadSize > 0) f.downloadSize else f.size
                if (dest.isFile && dest.length() == f.size && OfflineChecksum.matches(dest, f)) {
                    done += wire
                    continue
                }
                if (!active()) return@withContext false
                dest.parentFile?.mkdirs()
                val part = File(dest.path + ".part")
                val ok = fetchOne(f, part, active) { n ->
                    _state.value = _state.value.copy(pct = ((done + n).toFloat() / total).coerceIn(0f, 1f))
                }
                if (!ok) { part.delete(); return@withContext false }
                dest.delete()
                if (!part.renameTo(dest)) { part.delete(); return@withContext false }
                done += wire
            }
            _state.value = _state.value.copy(verifying = true)
            // Every file of the pack, shared ones included, must match before the marker exists.
            if (!pack.files.all { OfflineChecksum.matches(file(context, it), it) }) return@withContext false
            marker(context, pack).writeText(pack.files.joinToString("\n") { it.sha256 })
            true
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            android.util.Log.w(PHOTO_TRANSLATE_TAG, "addon download failed: $e")
            false
        } finally {
            refresh(context)
        }
    }

    private fun fetchOne(f: OfflineAddonFile, part: File, active: () -> Boolean, progress: (Long) -> Unit): Boolean {
        val req = Request.Builder().url(f.url).header("User-Agent", "Mozilla/5.0").build()
        client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) return false
            val body = resp.body ?: return false
            val md = MessageDigest.getInstance("SHA-256")
            var wire = 0L
            val counting = object : java.io.FilterInputStream(body.byteStream()) {
                override fun read(b: ByteArray, off: Int, len: Int): Int = super.read(b, off, len).also { if (it > 0) wire += it }
            }
            val input = if (f.gzip) GZIPInputStream(counting, 64 * 1024) else counting
            var written = 0L
            input.use { inp ->
                part.outputStream().use { out ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        if (!active()) return false
                        val n = inp.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n); md.update(buf, 0, n)
                        written += n
                        if (written > f.size) return false // more bytes than the manifest lists: not our file
                        progress(wire)
                    }
                }
            }
            val sha = md.digest().joinToString("") { "%02x".format(it) }
            return written == f.size && sha == f.sha256
        }
    }

    /**
     * Removes [pack]: its marker, and each of its files that no other INSTALLED pack lists (the translation engine is shared
     * by every language pair). The caller releases loaded sessions first, so no model is mapped while its file goes.
     */
    fun delete(context: Context, pack: OfflineAddonPack) {
        marker(context, pack).delete()
        val keep = manifest.packs.filter { it.id != pack.id && isInstalled(context, it) }.flatMap { p -> p.files.map { it.path } }.toSet()
        pack.files.filter { it.path !in keep }.forEach { file(context, it).delete() }
        refresh(context)
    }
}
