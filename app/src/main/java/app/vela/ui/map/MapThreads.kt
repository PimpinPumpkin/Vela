package app.vela.ui.map

import android.os.Process
import android.view.View
import org.maplibre.android.maps.MapView
import org.maplibre.android.maps.renderer.surfaceview.MapLibreSurfaceView
import java.io.File

/**
 * Which of MapLibre's own threads goes first (SPEC 13). MapLibre sets no priority: the thread that draws the map is a plain
 * Java thread (nice 0), while the tile workers are native threads started from the main thread and take over its -10. So
 * in a zoom, just when tiles arrive, four workers push the drawing off the fast cores. This turns the two around.
 */
internal object MapThreads {
    /** What Android gives its own render thread. */
    const val GL_NICE = -10

    /** A thread's normal priority, still outside the background group (10 and up), where tiles would come late. */
    const val WORKER_NICE = 0

    private val WORKER = Regex("Worker \\d+")

    /** The workers by the name MapLibre gives them ("Worker 1", "Worker 2" and so on). */
    fun isWorker(threadName: String): Boolean = WORKER.matches(threadName)

    /** Call once for each [mv], after its `onCreate`. A map drawn into a texture keeps its drawing thread's priority. */
    fun attach(mv: MapView) {
        (mv.renderView as? MapLibreSurfaceView)?.let { rv ->
            raise(rv)
            // The view ends its drawing thread when it leaves the window and starts a new one when it returns.
            rv.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
                override fun onViewAttachedToWindow(v: View) = raise(rv)
                override fun onViewDetachedFromWindow(v: View) = Unit
            })
        }
        // The workers start with the renderer and live as long as a map does.
        Thread({
            File("/proc/self/task").listFiles()?.forEach { t ->
                val tid = t.name.toIntOrNull() ?: return@forEach
                runCatching { if (isWorker(File(t, "comm").readText().trim())) Process.setThreadPriority(tid, WORKER_NICE) }
            }
        }, "vela-map-prio").apply { isDaemon = true }.start()
    }

    private fun raise(rv: MapLibreSurfaceView) = rv.queueEvent { runCatching { Process.setThreadPriority(GL_NICE) } }
}
