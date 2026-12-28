package app.vela.ui.map

import android.os.SystemClock
import android.view.MotionEvent
import android.view.View

/**
 * The map's work at rest waits for the finger (SPEC 13). Much of it asks the map what is drawn (`queryRenderedFeatures`), a
 * round trip from the main thread into the thread that draws, 37 to 55 ms in a dense view. The camera also counts as at rest
 * between two strokes and while a sheet over the map is dragged, and there such a query is a frame the finger feels.
 */
internal object TouchGate {
    /** After the last finger lifts: a second stroke, or a sheet settling, follows within this. */
    const val AFTER_UP_MS = 250L
    private const val LOOK_AGAIN_MS = 100L

    @Volatile private var down = false
    @Volatile private var upAt = 0L

    /** Every touch on the window, map and sheets alike (`MainActivity.dispatchTouchEvent`). */
    fun onTouch(action: Int, now: Long = SystemClock.uptimeMillis()) {
        when (action) {
            MotionEvent.ACTION_DOWN -> down = true
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> { down = false; upAt = now }
        }
    }

    /** No finger on the screen, and none a moment ago. */
    fun free(now: Long = SystemClock.uptimeMillis()): Boolean = !down && now - upAt >= AFTER_UP_MS

    /** Runs [work] now, or once the screen is [free]; [slot] holds what waits, for the caller to cancel. */
    fun whenFree(view: View, slot: Array<Runnable?>, work: () -> Unit) {
        if (free()) { slot[0] = null; work(); return }
        val later = Runnable { whenFree(view, slot, work) }
        slot[0] = later
        view.postDelayed(later, LOOK_AGAIN_MS)
    }
}
