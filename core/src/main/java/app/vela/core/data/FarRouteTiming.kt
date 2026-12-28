package app.vela.core.data

/**
 * One logcat line per route stage under the tag `VelaFarRoute`: elapsed milliseconds from a [start] token and the
 * Java heap in use, counts and sizes only, never a coordinate or a place name. Read it on a phone with
 * `adb logcat -s VelaFarRoute`. [start] uses the monotonic clock; the log call is guarded so unit tests (no Android
 * runtime) simply skip it. No per-frame caller uses this.
 */
object FarRouteTiming {
    /** A start token for [log]. */
    fun start(): Long = System.nanoTime()

    /** Logs `stage=<stage> ms=<elapsed> heap=<MB>M <detail>` for the time since [start]. */
    fun log(stage: String, start: Long, detail: String = "") {
        val ms = (System.nanoTime() - start) / 1_000_000
        // heap = the Java heap in use right now (MB): a long trip's fetches are measured against the app's heap limit.
        val rt = Runtime.getRuntime()
        val heapMb = (rt.totalMemory() - rt.freeMemory()) shr 20
        runCatching { android.util.Log.i("VelaFarRoute", "stage=$stage ms=$ms heap=${heapMb}M $detail".trim()) }
    }
}
