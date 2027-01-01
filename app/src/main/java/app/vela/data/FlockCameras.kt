package app.vela.data

import android.content.Context
import app.vela.core.data.AlprCamera
import app.vela.core.model.LatLng
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * The ALPR / Flock surveillance-camera dataset, queried ON-DEVICE.
 *
 * The cameras are the community DeFlock project's OpenStreetMap nodes (`surveillance:type=ALPR`). The whole
 * global set is tiny (~124k points), so instead of a live Overpass query per viewport (slow, and it 504s
 * under load) the map layer + route "passes N cameras" count read a compact baked file: gzipped TSV
 * `lat<TAB>lon<TAB>operator`, read once off the main thread ([app.vela.core.data.PlateCameraTable]).
 *
 * TWO tiers of that file, newest wins:
 *  - a **bundled** floor in `assets/flock_cameras.bin` (+ its version in `assets/flock_cameras_version.txt`),
 *    so a fresh install has cameras immediately and offline;
 *  - a **hosted** copy on the `flock-cameras` GitHub release, refreshed by CI (weekly cron), which
 *    [refresh] downloads to `filesDir/flock/cameras.bin` when the manifest version beats what's installed -
 *    so camera data updates WITHOUT shipping an app release (the user's ask 2026-07-13).
 *
 * `OverpassAlprCameras` stays as the fallback for the brief window before the file finishes loading.
 */
object FlockCameras {
    private const val BUNDLED = "flock_cameras.bin"
    private const val BUNDLED_VER = "flock_cameras_version.txt"
    /** The file in memory, null until it is read. A newer file replaces the whole of it. */
    @Volatile private var table: app.vela.core.data.PlateCameraTable? = null

    val isLoaded: Boolean get() = table != null
    val size: Int get() = table?.size ?: 0

    private fun dir(context: Context) = File(context.filesDir, "flock").apply { mkdirs() }
    private fun downloadedBin(context: Context) = File(dir(context), "cameras.bin")
    private fun downloadedVer(context: Context) = File(dir(context), "version.txt")

    private fun bundledVersion(context: Context): Int =
        runCatching { context.assets.open(BUNDLED_VER).bufferedReader().use { it.readText() }.trim().toInt() }
            .getOrDefault(0)

    private fun downloadedVersion(context: Context): Int {
        val d = downloadedVer(context)
        if (!downloadedBin(context).exists() || !d.exists()) return -1
        return d.readText().trim().toIntOrNull() ?: -1
    }

    /** The newest version available locally: max of the downloaded copy and the bundled floor. */
    private fun installedVersion(context: Context): Int =
        maxOf(downloadedVersion(context), bundledVersion(context))

    /**
     * Parse the newest available file once, off the main thread. Safe to call repeatedly (a loaded call
     * no-ops). NEWEST WINS BY VERSION, not by mere presence: an app update can ship a bundled floor
     * fresher than an old hosted download (this is exactly how the 4-column direction data rolled out),
     * and preferring any existing download served the stale 3-column file - the camera facing cones
     * showed off the Overpass fallback at launch, then vanished when this loaded (device report,
     * 2026-07-23). A download older than the bundled floor is deleted so refresh() comparisons and the
     * next launch stay consistent.
     */
    suspend fun ensureLoaded(context: Context) {
        if (isLoaded) return
        withContext(Dispatchers.IO) {
            if (isLoaded) return@withContext
            val dl = downloadedBin(context)
            val useDownload = downloadedVersion(context) >= bundledVersion(context) && dl.exists()
            if (!useDownload && dl.exists()) {
                runCatching { dl.delete(); downloadedVer(context).delete() }
            }
            val stream = if (useDownload) runCatching { dl.inputStream() }.getOrNull()
                else runCatching { context.assets.open(BUNDLED) }.getOrNull()
            if (stream != null) runCatching { table = app.vela.core.data.PlateCameraTable.read(stream) }
        }
    }

    private val downloadHttp: OkHttpClient by lazy {
        OkHttpClient.Builder().callTimeout(0, TimeUnit.SECONDS).readTimeout(60, TimeUnit.SECONDS).build()
    }

    /**
     * Check the hosted manifest and, if it carries a newer version than what's on disk, download the fresh
     * dataset and reload from it. Best-effort: any network/parse failure keeps the current data. Called once
     * per launch after [ensureLoaded], so camera data can update without an app release.
     */
    suspend fun refresh(context: Context, manifestUrl: String) = withContext(Dispatchers.IO) {
        runCatching {
            val body = downloadHttp.newCall(Request.Builder().url(manifestUrl).build()).execute()
                .use { if (!it.isSuccessful) return@withContext; it.body?.string().orEmpty() }
            // org.json, not kotlinx.serialization: the :app module stays off kotlinx (a deliberate boundary).
            val obj = org.json.JSONObject(body)
            val version = obj.optInt("version", -1); if (version < 0) return@withContext
            val url = obj.optString("url", ""); if (url.isBlank()) return@withContext
            if (version <= installedVersion(context)) return@withContext
            // Download to a temp file, validate the gzip magic, then atomically swap into place.
            val tmp = File(dir(context), "cameras.bin.tmp")
            downloadHttp.newCall(Request.Builder().url(url).build()).execute().use { resp ->
                if (!resp.isSuccessful) return@withContext
                val bytes = resp.body?.bytes() ?: return@withContext
                if (bytes.size < 2 || bytes[0] != 0x1f.toByte() || bytes[1] != 0x8b.toByte()) return@withContext // not gzip
                tmp.writeBytes(bytes)
            }
            val target = downloadedBin(context)
            if (!tmp.renameTo(target)) { tmp.copyTo(target, overwrite = true); tmp.delete() }
            downloadedVer(context).writeText(version.toString())
            table = app.vela.core.data.PlateCameraTable.read(target.inputStream()) // hot-swap the in-memory set to the fresh data
        }
        Unit
    }

    /** Cameras inside the bbox, for DRAWING. Empty if not loaded yet (caller falls back to Overpass). */
    fun inBox(south: Double, west: Double, north: Double, east: Double): List<AlprCamera> =
        table?.inBox(south, west, north, east).orEmpty()

    /** Cameras within [meters] of any SEGMENT of [polyline] that can see traffic on it, for the
     *  route count and the nav alerts. Empty if not loaded.
     *  45 m, not the old 120 (issue #527): a camera on a parallel alternate a block over, or on
     *  the frontage road, counted against a route that never passes it, so a camera-free route
     *  badged "1 camera". A roadside ALPR sits within a lane or two of the way it watches, and a
     *  divided highway's far carriageway is mostly past 45 m, so this counts what you drive past.
     *  DIRECTION-AWARE (2026-09-16): a camera with a known facing counts only when that facing is
     *  within 50 degrees of the nearest route segment's axis, either way along it; a plate reader
     *  aimed across the road reads cross traffic. Untagged cameras count. Rule in :core
     *  [app.vela.core.nav.CameraFacing]. */
    fun along(polyline: List<LatLng>, meters: Double = 45.0): List<AlprCamera> =
        table?.along(polyline, meters).orEmpty()
}
