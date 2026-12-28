package app.vela.ui.map

import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.Process
import android.os.SystemClock
import android.util.Log
import androidx.annotation.Keep
import java.io.File
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.MapView

/**
 * While the map moves, its drawing thread has the fast cores and the work beside it (the engine's tile workers, our background
 * threads, the collector) runs on the others (SPEC 13). Left to themselves they share: on a phone with two fast and six slow cores,
 * whichever thread woke first sits on a fast one. Lower priorities for the workers alone changed nothing in a measurement, this did.
 * At rest every thread is free again, so tiles load as fast as before.
 *
 * Android has no Java call for it, hence `cpp/velacores.c`, built by `scripts/build-map-cores.sh`. A build without that library
 * changes nothing. Where the kernel refuses, the workers go to background priority for the move instead. Phones with one kind of
 * core, or too few of them, are left alone. Dial `debug.vela.tune.cores 0`.
 */
internal object MapCores {
    /** Which cores, as bit masks: [draw] for the drawing thread, [rest] for the work beside it. */
    data class Split(val draw: Long, val rest: Long)

    /**
     * [speeds]: how much each core does, or how fast it runs, by its number. The drawing thread may use every core that is no slow one: never a single core, which may be
     * taken by something else. Two of the fastest are kept free of the other work, no more: a phone with five fast ones still loads its tiles on three of them. Null: no difference worth it.
     */
    fun split(speeds: List<Long>): Split? {
        if (speeds.size < 6 || speeds.any { it <= 0 }) return null
        val slow = speeds.min()
        val fast = speeds.indices.filter { speeds[it] > slow * 1.12 }
        if (fast.size < 2 || speeds.size - fast.size < 2) return null
        val kept = fast.sortedWith(compareByDescending<Int> { speeds[it] }.thenByDescending { it }).take(2)
        fun mask(of: Iterable<Int>) = of.fold(0L) { m, i -> m or (1L shl i) }
        return Split(mask(fast), mask(speeds.indices.filter { it !in kept }))
    }

    /** By the name the kernel knows it by: the engine's workers, Kotlin's shared pools, the garbage collector. */
    fun beside(name: String): Boolean = name.startsWith("Worker ") || name.startsWith("DefaultDisp") || name == "HeapTaskDaemon"

    private const val TAG = "VelaCores"
    private const val REST_MS = 350L
    /** Threads come and go; so often they are looked for again while the map moves. */
    private const val LOOK_MS = 1_500L

    private var cores: Split? = null
    private var all = 0L
    @Volatile private var drawTid = 0
    @Volatile private var refused = false
    private val held = HashMap<Int, Int>() // thread to its priority before
    private val main = Handler(Looper.getMainLooper())
    private val hand by lazy { Handler(HandlerThread("vela-cores", Process.THREAD_PRIORITY_DEFAULT).apply { start() }.looper) }
    private var ready = false
    private var moving = false
    private var stepAt = 0L
    private var lookedAt = 0L

    /** A map is made. Main thread. */
    fun attach(mv: MapView, map: MapLibreMap) {
        if ((app.vela.ui.AppTune.local("cores") ?: 1.0) < 0.5) return
        map.addOnCameraMoveListener { moved() }
        val view = mv.renderView as? org.maplibre.android.maps.renderer.surfaceview.MapLibreSurfaceView ?: return
        view.queueEvent { drawTid = Process.myTid() }
        if (!ready) hand.post {
            val n = Runtime.getRuntime().availableProcessors()
            fun read(file: String) = (0 until n).map { i -> runCatching { File("/sys/devices/system/cpu/cpu$i/$file").readText().trim().toLong() }.getOrDefault(0L) }
            var s = split(read("cpu_capacity")) ?: split(read("cpufreq/cpuinfo_max_freq"))
            val built = s == null || runCatching { System.loadLibrary("velacores") }.isSuccess
            if (!built) s = null
            Log.i(TAG, s?.let { "drawing ${it.draw.toString(16)}, beside it ${it.rest.toString(16)}" }
                ?: if (built) "one kind of core, left alone" else "built without libvelacores, left alone")
            all = (1L shl n) - 1
            if (built) for (ms in listOf(500L, 4_000L)) hand.postDelayed({ for ((tid, name) in threads()) level(tid, name) }, ms)
            main.post { cores = s; ready = true }
        }
    }

    /** Every step of the camera: a finger, a fling, a flight, a drive. Main thread. */
    private fun moved() {
        if (cores == null) return
        val now = SystemClock.uptimeMillis()
        stepAt = now
        if (moving && now - lookedAt < LOOK_MS) return
        lookedAt = now
        if (!moving) { moving = true; main.postDelayed(::rests, REST_MS) }
        hand.post { part() }
    }

    private fun rests() {
        val left = stepAt + REST_MS - SystemClock.uptimeMillis()
        if (left > 0) { main.postDelayed(::rests, left); return }
        moving = false
        hand.post { free() }
    }

    private val comm = ByteArray(32)
    private fun threads(): List<Pair<Int, String>> = File("/proc/self/task").list().orEmpty().mapNotNull { t ->
        runCatching { t.toInt() to java.io.FileInputStream("/proc/self/task/$t/comm").use { name(it, comm) } }.getOrNull()
    }

    /**
     * A thread's name, through a [room] that is used again. `readText` takes two buffers of 16 kB for these few letters: for each of the app's threads every 1.5 s that was all of a drive's
     * large garbage (reg96, 2026-12-25). Read anew at every look all the same, for a number whose thread has ended goes to another one.
     */
    fun name(from: java.io.InputStream, room: ByteArray): String = String(room, 0, from.read(room).coerceAtLeast(0)).trim()

    private fun put(tid: Int, mask: Long): Boolean {
        if (refused) return false
        val e = runCatching { allow(tid, mask) }.getOrDefault(-1)
        if (e == 0 || e == ESRCH) return true
        refused = true
        Log.w(TAG, "the kernel refused ($e), by priority only")
        return false
    }

    private fun part() {
        val c = cores ?: return
        if (drawTid != 0) put(drawTid, c.draw)
        for ((tid, name) in threads()) {
            if (!beside(name)) continue
            val was = runCatching { Process.getThreadPriority(tid) }.getOrNull() ?: continue
            level(tid, name)
            if (tid in held) continue
            held[tid] = maxOf(was, Process.THREAD_PRIORITY_DEFAULT)
            if (!put(tid, c.rest) && was < Process.THREAD_PRIORITY_BACKGROUND) runCatching { Process.setThreadPriority(tid, Process.THREAD_PRIORITY_BACKGROUND) }
        }
    }

    /** Some of the engine's workers inherit the interface's own priority, as high as the drawing thread's (-10): they have no business there, moving or not. */
    private fun level(tid: Int, name: String) {
        if (name.startsWith("Worker ")) runCatching { if (Process.getThreadPriority(tid) < 0) Process.setThreadPriority(tid, Process.THREAD_PRIORITY_DEFAULT) }
    }

    private fun free() {
        if (drawTid != 0) put(drawTid, all)
        for ((tid, was) in held) if (!put(tid, all)) runCatching { Process.setThreadPriority(tid, was) }
        held.clear()
    }

    private const val ESRCH = 3 // the thread has ended

    /** Lets the thread [tid] of this process run on the cores of [mask]; 0, or the error's number. */
    @Keep @JvmStatic private external fun allow(tid: Int, mask: Long): Int
}
