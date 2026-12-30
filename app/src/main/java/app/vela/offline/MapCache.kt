package app.vela.offline

import app.vela.ui.AppTune

/**
 * How much of the map stays on the phone between visits (SPEC 7.5, The browsing cache). MapLibre
 * keeps the tiles it streamed in one database and drops the oldest past 50 MB, which an evening of
 * looking around a city fills, so the same streets were downloaded again the next day.
 */
internal object MapCache {
    /** The cache's size, on a phone with room for it. Dial `mapCacheMb`. */
    const val MAX_MB = 300.0
    /** MapLibre's own size, the least it is set to. */
    const val MIN_MB = 50.0
    /** At most this part of the phone's storage: 160 MB of 32 GB. */
    const val STORAGE_SHARE = 0.005

    fun sizeMb(storageMb: Double, maxMb: Double = MAX_MB): Double =
        (storageMb * STORAGE_SHARE).coerceAtMost(maxMb).coerceAtLeast(MIN_MB)

    /** Sets the size for this process: MapLibre goes back to its own at every launch. Called with
     *  MapLibre up, on the main thread; the work is on the engine's file thread. */
    fun apply(context: android.content.Context) {
        val storageMb = runCatching { context.filesDir.totalSpace / 1_000_000.0 }.getOrDefault(0.0)
        val mb = sizeMb(storageMb, AppTune.value("mapCacheMb", MAX_MB).coerceIn(MIN_MB, 2_000.0))
        org.maplibre.android.offline.OfflineManager.getInstance(context).setMaximumAmbientCacheSize(
            (mb * 1_000_000).toLong(),
            object : org.maplibre.android.offline.OfflineManager.FileSourceCallback {
                override fun onSuccess() { android.util.Log.i("VelaLocalTiles", "map cache: up to ${mb.toInt()} MB") }
                override fun onError(message: String) { android.util.Log.w("VelaLocalTiles", "map cache size not set: $message") }
            },
        )
    }
}
