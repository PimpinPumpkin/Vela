package app.vela.data

import android.content.Context
import app.vela.core.data.transit.OsmStations
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * The station tables on the phone (SPEC 8, Stations from OSM): one gzipped file per catalog
 * region on the `osm-stations` release, listed in `osm-stations-manifest.json`. The file for the
 * region a view of transit stops is in is downloaded once, kept in the storage root's `stations/`
 * folder, fetched again when the manifest says it was rebaked, and handed to [OsmStations], which
 * holds at most [MAX_LOADED] regions. Nothing is asked while dial `osmStations` is off.
 *
 * [ensure] answers false when no region covers the spot, the manifest cannot be read, or the
 * download failed; the stops are then grouped by the feed rules alone. A failure is not kept.
 */
object OsmStationFiles {
    private const val MAX_LOADED = 4
    private const val MANIFEST_TTL_MS = 6L * 60 * 60 * 1000

    private class Region(val id: String, val url: String, val s: Double, val w: Double, val n: Double, val e: Double, val updatedAt: String)

    private val mutex = Mutex()
    @Volatile private var manifest: List<Region> = emptyList()
    @Volatile private var manifestAt = 0L
    @Volatile private var manifestFailedAt = 0L

    private val http: OkHttpClient by lazy {
        OkHttpClient.Builder().callTimeout(0, TimeUnit.SECONDS).readTimeout(60, TimeUnit.SECONDS).build()
    }

    private fun dir(context: Context) = File(app.vela.offline.StorageLocation.root(context), "stations").apply { mkdirs() }

    /** The table for the region holding ([lat], [lng]) is held by [OsmStations], downloading it first
     *  when needed. False when there is none to hold. */
    suspend fun ensure(context: Context, lat: Double, lng: Double): Boolean {
        if (!app.vela.core.data.OpenServiceDials.osmStations()) return false
        val region = regions(context).filter { r ->
            app.vela.offline.RegionPolys.covers(r.id, lat, lng) ?: (lat in r.s..r.n && lng in r.w..r.e)
        }.minByOrNull { (it.n - it.s) * (it.e - it.w) } ?: return false
        return load(context, region)
    }

    /** The manifest, read at most every [MANIFEST_TTL_MS]; a failure keeps the last copy and is
     *  retried after a minute. */
    private suspend fun regions(context: Context): List<Region> {
        val now = System.currentTimeMillis()
        if (manifest.isNotEmpty() && now - manifestAt < MANIFEST_TTL_MS) return manifest
        if (now - manifestFailedAt < 60_000L) return manifest
        val url = app.vela.core.config.VelaLinks.osmStationsManifest()
        val fetched = withContext(Dispatchers.IO) {
            runCatching {
                val body = http.newCall(Request.Builder().url(url).header("User-Agent", app.vela.core.VelaConfig.VELA_UA).build()).execute()
                    .use { if (!it.isSuccessful) error("HTTP ${it.code}"); it.body?.string().orEmpty() }
                val arr = org.json.JSONObject(body).getJSONArray("regions")
                (0 until arr.length()).map { i ->
                    val o = arr.getJSONObject(i); val b = o.getJSONArray("bbox")
                    Region(o.getString("id"), o.getString("url"), b.getDouble(0), b.getDouble(1), b.getDouble(2), b.getDouble(3), o.optString("updatedAt", ""))
                }
            }.getOrNull()
        }
        if (fetched != null) { manifest = fetched; manifestAt = now } else manifestFailedAt = now
        return manifest
    }

    private suspend fun load(context: Context, region: Region): Boolean = mutex.withLock {
        val file = File(dir(context), "${region.id}.bin")
        val stamp = File(dir(context), "${region.id}.updated")
        val stale = region.updatedAt.isNotBlank() && stamp.takeIf { it.exists() }?.readText()?.trim() != region.updatedAt
        if (region.id in OsmStations.regions() && !stale) return@withLock true
        if (!file.exists() || stale) {
            val ok = withContext(Dispatchers.IO) {
                runCatching {
                    // Staged beside the file and swapped in, so a cut download never replaces a good one.
                    val tmp = File(dir(context), "${region.id}.bin.part")
                    http.newCall(Request.Builder().url(region.url).header("User-Agent", app.vela.core.VelaConfig.VELA_UA).build()).execute().use { resp ->
                        if (!resp.isSuccessful) return@runCatching false
                        val bytes = resp.body?.bytes() ?: return@runCatching false
                        if (bytes.size < 2 || bytes[0] != 0x1f.toByte() || bytes[1] != 0x8b.toByte()) return@runCatching false
                        tmp.writeBytes(bytes)
                    }
                    // The old copy moves aside first and comes back if the swap fails.
                    val old = File(dir(context), "${region.id}.bin.old")
                    if (file.exists() && !file.renameTo(old)) return@runCatching false
                    if (!tmp.renameTo(file)) { old.renameTo(file); return@runCatching false }
                    old.delete()
                    stamp.writeText(region.updatedAt)
                    true
                }.getOrDefault(false)
            }
            if (!ok && !file.exists()) return@withLock false
        }
        val table = withContext(Dispatchers.IO) { runCatching { file.inputStream().use { OsmStations.parse(it) } }.getOrNull() }
            ?: return@withLock false
        OsmStations.put(region.id, table)
        android.util.Log.i("VelaTransit", "station table ${region.id}: ${table.stations.size} stations")
        // The regions held, oldest first out.
        held.remove(region.id); held += region.id
        while (held.size > MAX_LOADED) OsmStations.drop(held.removeAt(0))
        true
    }

    private val held = ArrayList<String>()
}
