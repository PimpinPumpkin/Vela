package app.vela.core.replay

/**
 * A nav trace's `gyro_dps` column played back by time: the yaw rate that turned the drive arrow on
 * each recorded frame, NaN where the arrow followed the road ahead instead. The adb dial
 * `gyroTrace` (SPEC 11.5) makes the arrow read it in place of the phone's gyroscope, so a mock
 * drive of a recorded trip on a phone lying on a desk turns its arrow as the drive's did.
 *
 * Reads a trip's own trace ([TripNavTrace.COLUMNS], `t_ms` from the trip's start) and the shared
 * ring export (`t_s`), by their column line. Rows keep the file's order; a row out of order is
 * dropped.
 */
class GyroPlayback private constructor(private val tMs: LongArray, private val dps: FloatArray) {

    /** How many rows were read. */
    val rows: Int get() = tMs.size

    /** The first and last row's time, on the trace's clock. */
    val firstMs: Long get() = tMs.first()
    val lastMs: Long get() = tMs.last()

    /**
     * The yaw rate the trace recorded at [traceMs] on its own clock: the last row at or before it,
     * NaN when that row has none (the arrow followed the road), before the first row, or more than
     * [GAP_MS] after the row (a gap in the drawing, or the end).
     */
    fun at(traceMs: Long): Float {
        if (tMs.isEmpty() || traceMs < tMs[0]) return Float.NaN
        var lo = 0
        var hi = tMs.size - 1
        while (lo < hi) {
            val mid = (lo + hi + 1) ushr 1
            if (tMs[mid] <= traceMs) lo = mid else hi = mid - 1
        }
        return if (traceMs - tMs[lo] > GAP_MS) Float.NaN else dps[lo]
    }

    companion object {
        /** A row stands for this long after its time; the arrow drops a reading this old
         *  (`VelaMapView.GYRO_FRESH_MS`). */
        const val GAP_MS = 250L

        /** The trace in [lines], or null when it has no time and `gyro_dps` columns or no rows. */
        fun parse(lines: Sequence<String>): GyroPlayback? {
            var tCol = -1
            var seconds = false
            var gCol = -1
            var n = 0
            var ts = LongArray(1024)
            var gs = FloatArray(1024)
            for (line in lines) {
                if (line.isBlank() || line.startsWith("#")) continue
                val f = line.split(',')
                if (f[0] == "t_ms" || f[0] == "t_s") {
                    // A second column line (the export's events) ends the rows.
                    if (tCol >= 0) break
                    tCol = 0
                    seconds = f[0] == "t_s"
                    gCol = f.indexOf("gyro_dps")
                    if (gCol < 0) return null
                    continue
                }
                if (tCol < 0) continue
                val t = if (seconds) f[0].toDoubleOrNull()?.let { (it * 1000.0).toLong() } else f[0].toLongOrNull()
                if (t == null || (n > 0 && t < ts[n - 1])) continue
                if (n == ts.size) { ts = ts.copyOf(n * 2); gs = gs.copyOf(n * 2) }
                ts[n] = t
                gs[n] = f.getOrNull(gCol)?.toFloatOrNull() ?: Float.NaN
                n++
            }
            if (n == 0) return null
            return GyroPlayback(ts.copyOf(n), gs.copyOf(n))
        }
    }
}
