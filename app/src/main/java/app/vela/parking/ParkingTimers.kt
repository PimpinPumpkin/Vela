package app.vela.parking

import android.content.Context
import androidx.compose.runtime.mutableStateOf
import app.vela.core.data.ParkingStore
import app.vela.core.model.ParkingTimer

/** The running parking timer, for the button's pill and the sheet: every change goes to the store
 *  and the alarm with it. Main thread. */
class ParkingTimers(private val context: Context, private val store: ParkingStore) {
    val current = mutableStateOf(store.timer())

    init {
        // An update of the app or a cleared alarm list must not lose it.
        current.value?.let { if (it.minutesLeft(now()) != null) ParkingAlarm.set(context, it.endsAtMs) }
    }

    fun start(minutes: Int) = put(ParkingTimer.start(minutes, now(), current.value?.note.orEmpty()))

    fun extend(minutes: Int) { current.value?.let { put(it.extended(minutes, now())) } }

    fun note(text: String) {
        val timer = (current.value ?: return).copy(note = text)
        // The alarm may have come since: its mark in the store stays.
        store.saveTimer(timer.copy(alerted = timer.alerted || store.timer()?.alerted == true))
        current.value = timer
    }

    fun end() {
        if (current.value == null) return
        store.saveTimer(null)
        ParkingAlarm.cancel(context)
        current.value = null
    }

    private fun put(timer: ParkingTimer) {
        ParkingAlarm.cancel(context)
        store.saveTimer(timer)
        ParkingAlarm.set(context, timer.endsAtMs)
        current.value = timer
    }

    private fun now() = System.currentTimeMillis()
}
