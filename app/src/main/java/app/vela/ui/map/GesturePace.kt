package app.vela.ui.map

import android.content.Context
import android.os.Build
import android.os.PerformanceHintManager
import android.os.Process
import android.view.View
import androidx.annotation.RequiresApi
import app.vela.ui.AppTune
import kotlin.math.floor
import kotlin.math.max

// The render thread samples p80 every four draws. The UI uses hysteresis to pick a whole refresh count.
internal class GesturePacer {
    private val took = LongArray(WINDOW)
    private val sorted = LongArray(WINDOW)
    private var count = 0
    private var frames = 0 // display frames a step takes, kept for the next gesture

    @Volatile private var mostTakeNs = 0L

    fun drew(ns: Long) {
        took[count++ % WINDOW] = ns
        if (count >= WINDOW && count % 4 == 0) {
            took.copyInto(sorted)
            sorted.sort()
            mostTakeNs = sorted[WINDOW * 4 / 5]
        }
    }

    fun stepNs(hz: Float, fps: Double = FPS): Long {
        if (fps < 1.0 || hz <= 0f) return 0L
        val refresh = 1e9 / hz
        val least = DriveFramePacer.refreshes(hz, fps)
        val most = max(least, floor(LONGEST_MS * 1e6 / refresh + 0.05).toInt())
        var n = frames.coerceIn(least, most)
        val need = mostTakeNs
        if (need > 0L) {
            while (n < most && need > n * refresh * FULL) n++
            while (n > least && need < (n - 1) * refresh * ROOMY) n--
        }
        frames = n
        return (n * refresh).toLong()
    }

    companion object {
        const val FPS = 60.0
        // On a 120 Hz screen the extra wait can cost two refreshes during a pinch.
        fun target(hz: Float, warm: Boolean, velaEngine: Boolean) =
            if (velaEngine && !warm && hz >= 119f) 0.0 else FPS

        const val LONGEST_MS = 25.0
        private const val WINDOW = 15

        private const val FULL = 0.95
        private const val ROOMY = 0.75
    }
}

internal class GesturePace(private val gate: MapDrawGate, private val view: View) {
    private val pacer = GesturePacer()
    private val boost = if (Build.VERSION.SDK_INT >= 31) GestureBoost(view.context) else null
    @Volatile private var stepNs = 0L
    private var hz = 60f
    private var fps = 0.0
    private var lastNs = 0L

    val on get() = stepNs > 0L

    fun begin(followed: Boolean) {
        if (on) return
        gate.drew = report
        if (followed) return
        hz = view.display?.refreshRate?.takeIf { it > 1f } ?: 60f
        val target = GesturePacer.target(hz, HeatCap.warm, app.vela.BuildConfig.VELA_MAP_ENGINE)
        fps = AppTune.value("gestureFps", target).coerceIn(0.0, 240.0)
        stepNs = pacer.stepNs(hz, fps)
        if (stepNs == 0L) return
        lastNs = 0L
        gate.readScreen(view.display, hz)
        gate.holdHand(stepNs)
    }

    fun due(frameNs: Long): Boolean = DriveFramePacer.due(frameNs - lastNs, stepNs, hz)

    fun stepped(frameNs: Long) {
        if (!on) return // The last settle step can end the gesture in this same frame.
        lastNs = frameNs
        val now = pacer.stepNs(hz, fps)
        if (now > 0L && now != stepNs) {
            stepNs = now
            gate.holdHand(now)
        }
        gate.stepped(frameNs)
    }

    fun end() {
        gate.drew = null
        if (!on) return
        stepNs = 0L
        gate.holdHand(0L)
    }

    fun release() {
        end()
        if (Build.VERSION.SDK_INT >= 31) boost?.close()
    }

    // Keep the callback for a followed pinch too. The drive camera handles pacing in that case.
    private val report: (Long) -> Unit = { ns ->
        if (ns <= 200_000_000L) {
            if (on) pacer.drew(ns)
            if (Build.VERSION.SDK_INT >= 31 && !HeatCap.warm) boost?.drew(ns)
        }
    }
}

@RequiresApi(31)
private class GestureBoost(private val context: Context) {
    private var session: PerformanceHintManager.Session? = null
    private var tid = 0
    private var targetNs = 0L

    fun close() {
        runCatching { session?.close() }
        session = null
    }

    fun drew(ns: Long) {
        val want = (AppTune.value("gestureBoostMs", 10.0).coerceIn(0.0, 100.0) * 1e6).toLong()
        if (want == 0L) return
        runCatching {
            val me = Process.myTid()
            if (me != tid) {
                tid = me
                targetNs = want
                close()
                // The main thread's id is the process's: it moves the camera.
                session = context.getSystemService(PerformanceHintManager::class.java)?.createHintSession(intArrayOf(me, Process.myPid()), want)
            }
            val s = session ?: return
            if (want != targetNs) { targetNs = want; s.updateTargetWorkDuration(want) }
            s.reportActualWorkDuration(ns)
        }
    }
}
