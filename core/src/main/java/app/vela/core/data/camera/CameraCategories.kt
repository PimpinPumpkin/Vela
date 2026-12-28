package app.vela.core.data.camera

/** The views that are no road: cities, beaches, airports, railways (SPEC 4.9c). */
object CameraCategories {
    /** Rows whose category is not traffic (about 2,000), in row order. */
    fun nonTraffic(ds: TrafficCameraDataset): IntArray {
        var n = 0
        val out = IntArray(ds.size.coerceAtMost(NON_TRAFFIC_CAP))
        for (i in 0 until ds.size) if (ds.category(i) != "traffic") { if (n == out.size) break; out[n++] = i }
        return out.copyOf(n)
    }

    private const val NON_TRAFFIC_CAP = 20_000
}
