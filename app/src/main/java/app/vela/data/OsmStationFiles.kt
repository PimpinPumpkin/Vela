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
 * region on the `osm-stations` release, listed in `osm-stations-manifest.json`, kept in the
 * storage root's `stations/` folder as `<region>.bin` with a `<region>.updated` stamp beside it
 * (the manifest's `updatedAt`, then the region's box).
 *
 * A region's offline download brings its table ([download]) and removing the region removes it
 * ([delete]). With dial `osmStations` on, [ensure] hands [OsmStations] the table of the region a
 * view of transit stops is in: a table already on the phone first, which needs no network, else
 * the smallest region the manifest has there, downloaded once and again when the manifest says it
 * was rebaked. [OsmStations] holds at most [MAX_LOADED] regions.
 *
 * [ensure] answers false when no table covers the spot or the download failed; the stops are then
 * grouped by the feed rules alone. A failure is not kept.
 */
object OsmStationFiles {
    private const val MAX_LOADED = 4
    private const val MANIFEST_TTL_MS = 6L * 60 * 60 * 1000

    private class Region(
        val id: String, val url: String,
        val s: Double, val w: Double, val n: Double, val e: Double,
        val updatedAt: String, val sizeKb: Int,
    )

    private val mutex = Mutex()
    @Volatile private var manifest: List<Region> = emptyList()
    @Volatile private var manifestAt = 0L
    @Volatile private var manifestFailedAt = 0L
    /** The regions [OsmStations] holds from here, oldest first. */
    private val held = ArrayList<String>()

    private val http: OkHttpClient by lazy {
        OkHttpClient.Builder().callTimeout(0, TimeUnit.SECONDS).readTimeout(60, TimeUnit.SECONDS).build()
    }

    private fun dir(context: Context) = File(app.vela.offline.StorageLocation.root(context), "stations").apply { mkdirs() }
    private fun fileOf(context: Context, id: String) = File(dir(context), "$id.bin")
    private fun stampOf(context: Context, id: String) = File(dir(context), "$id.updated")

    /** The table for the region holding ([lat], [lng]) is held by [OsmStations], downloading it
     *  first when needed. False when there is none to hold or dial `osmStations` is off. */
    suspend fun ensure(context: Context, lat: Double, lng: Double): Boolean {
        if (!app.vela.core.data.OpenServiceDials.osmStations()) return false
        val rows = regions(context)
        val id = withContext(Dispatchers.IO) { installed(context) }
            .filter { (id, box) -> covers(id, box, lat, lng) }
            .minByOrNull { (_, box) -> box?.let { (it[2] - it[0]) * (it[3] - it[1]) } ?: Double.MAX_VALUE }?.first
            ?: rows.filter { covers(it.id, doubleArrayOf(it.s, it.w, it.n, it.e), lat, lng) }
                .minByOrNull { (it.n - it.s) * (it.e - it.w) }?.id
            ?: return false
        return mutex.withLock {
            val replaced = rows.firstOrNull { it.id == id }?.let { fetch(context, it) } ?: false
            load(context, id, replaced)
        }
    }

    /**
     * [regionId]'s table on the phone, downloaded when missing or rebaked: a step of the region's
     * offline download and of its Update (SPEC 7.1), whatever dial `osmStations` says, so turning
     * the dial on needs no download where the region is installed. True when the table is on the
     * phone afterward.
     */
    suspend fun download(context: Context, regionId: String): Boolean {
        val row = regions(context).firstOrNull { it.id == regionId }
        return mutex.withLock {
            val replaced = row?.let { fetch(context, it) } ?: false
            // A table already held is read again once replaced.
            if (replaced && regionId in OsmStations.regions()) load(context, regionId, replaced = true)
            withContext(Dispatchers.IO) { fileOf(context, regionId).exists() }
        }
    }

    /** Each region's table size in KB from the manifest, for a region's download size; empty when
     *  the manifest cannot be read. */
    suspend fun sizesKb(context: Context): Map<String, Int> = regions(context).associate { it.id to it.sizeKb }

    /** [regionId]'s table gone from the phone and from memory: the region was removed. */
    fun delete(context: Context, regionId: String) {
        for (name in listOf("$regionId.bin", "$regionId.updated", "$regionId.bin.part", "$regionId.bin.old")) {
            runCatching { File(dir(context), name).delete() }
        }
        synchronized(held) { held.remove(regionId) }
        OsmStations.drop(regionId)
    }

    /** Every table out of memory: all offline data was deleted. */
    fun forgetAll() {
        val ids = synchronized(held) { held.toList().also { held.clear() } }
        ids.forEach { OsmStations.drop(it) }
    }

    private fun covers(id: String, box: DoubleArray?, lat: Double, lng: Double): Boolean =
        app.vela.offline.RegionPolys.covers(id, lat, lng)
            ?: box?.let { app.vela.offline.RegionPolys.boxCovers(it[0], it[1], it[2], it[3], lat, lng) }
            ?: false

    /** The tables on the phone, each with the box its stamp keeps (null when it keeps none). */
    private fun installed(context: Context): List<Pair<String, DoubleArray?>> =
        dir(context).listFiles { f -> f.name.endsWith(".bin") }.orEmpty().map { f ->
            val id = f.name.removeSuffix(".bin")
            val box = runCatching {
                stampOf(context, id).readLines().getOrNull(1)?.split(',')?.map { it.trim().toDouble() }
                    ?.takeIf { it.size == 4 }?.toDoubleArray()
            }.getOrNull()
            id to box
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
                    Region(
                        o.getString("id"), o.getString("url"), b.getDouble(0), b.getDouble(1), b.getDouble(2), b.getDouble(3),
                        o.optString("updatedAt", ""), o.optInt("sizeKb", 0),
                    )
                }
            }.getOrNull()
        }
        if (fetched != null) { manifest = fetched; manifestAt = now } else manifestFailedAt = now
        return manifest
    }

    /** [region]'s file downloaded when it is missing or the manifest says it was rebaked. True when
     *  a new file replaced what was there. Called under [mutex]. */
    private suspend fun fetch(context: Context, region: Region): Boolean = withContext(Dispatchers.IO) {
        val file = fileOf(context, region.id)
        val stamp = stampOf(context, region.id)
        val stale = region.updatedAt.isNotBlank() && stamp.takeIf { it.exists() }?.readLines()?.firstOrNull()?.trim() != region.updatedAt
        if (file.exists() && !stale) return@withContext false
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
            stamp.writeText("${region.updatedAt}\n${region.s},${region.w},${region.n},${region.e}\n")
            true
        }.getOrDefault(false)
    }

    /** [id]'s table into [OsmStations], read again when [replaced]. Called under [mutex]. */
    private suspend fun load(context: Context, id: String, replaced: Boolean): Boolean {
        if (id in OsmStations.regions() && !replaced) {
            synchronized(held) { held.remove(id); held += id }
            return true
        }
        val file = fileOf(context, id)
        val table = withContext(Dispatchers.IO) {
            runCatching { file.takeIf { it.exists() }?.inputStream()?.use { OsmStations.parse(it) } }.getOrNull()
        } ?: return false
        OsmStations.put(id, table)
        android.util.Log.i("VelaTransit", "station table $id: ${table.stations.size} stations")
        // The regions held, oldest first out.
        val out = synchronized(held) {
            held.remove(id); held += id
            buildList { while (held.size > MAX_LOADED) add(held.removeAt(0)) }
        }
        out.forEach { OsmStations.drop(it) }
        return true
    }
}
