package app.vela.parking

import android.content.Context
import android.net.Uri
import androidx.compose.runtime.mutableStateOf
import app.vela.core.data.ParkingStore
import app.vela.core.model.ParkingTimer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/** The running parking timer, for the button's pill and the sheet: every change goes to the store
 *  and the alarm with it. Main thread. */
class ParkingTimers(
    private val context: Context,
    private val store: ParkingStore,
    private val scope: CoroutineScope,
    private val reader: SignReader,
) {
    val current = mutableStateOf(store.timer())

    /** The photo of a sign: being read, or read. [text] is null when nothing on it could be trusted. */
    data class Sign(val reading: Boolean, val text: String? = null)

    val sign = mutableStateOf<Sign?>(null)
    private var reading: Job? = null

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
        reading?.cancel()
        sign.value = null
    }

    /** Where the camera app writes the photo of a sign. One at a time, in the cache. */
    fun photoUri(): Uri {
        photo().parentFile?.mkdirs()
        return androidx.core.content.FileProvider.getUriForFile(context, context.packageName + ".fileprovider", photo())
    }

    private fun photo() = File(context.cacheDir, "parking/sign.jpg")

    /** Reads the photo that was just taken, and deletes it. */
    fun readSign() {
        reading?.cancel()
        sign.value = Sign(reading = true)
        reading = scope.launch {
            val text = withContext(Dispatchers.IO) { reader.read(photo()).also { photo().delete() } }
            sign.value = Sign(reading = false, text)
        }
    }

    /** The sign's own limit, counted from when the timer was started. */
    fun limit(minutes: Int) { current.value?.let { put(it.copy(endsAtMs = it.startedAtMs + minutes * 60_000L, alerted = false)) } }

    private fun put(timer: ParkingTimer) {
        ParkingAlarm.cancel(context)
        store.saveTimer(timer)
        ParkingAlarm.set(context, timer.endsAtMs)
        current.value = timer
    }

    private fun now() = System.currentTimeMillis()
}
