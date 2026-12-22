package app.vela.ui

import android.content.Context
import androidx.compose.runtime.mutableStateOf

/**
 * "Play voice over Bluetooth" (Settings > Voice, issue #1220), Google Maps' switch of the same
 * name. On by default, which is what Vela has always done. Off, spoken directions and their chimes
 * play from the phone while a Bluetooth car or headset is connected; calls and Vela's car screen
 * are left alone.
 *
 * Mirrored into `app.vela.core.voice.BluetoothVoice.on`, which the voices read, because `:core`
 * never reaches up into an app holder.
 */
object VoiceOverBluetooth {
    val on = mutableStateOf(true)

    private const val KEY = "voice_over_bluetooth"

    private fun prefs(context: Context) =
        context.getSharedPreferences("vela_settings", Context.MODE_PRIVATE)

    fun init(context: Context) {
        on.value = prefs(context).getBoolean(KEY, true)
        app.vela.core.voice.BluetoothVoice.on = on.value
        app.vela.core.voice.BluetoothVoice.fakeBluetooth = { AppTune.localOn("voiceFakeBluetooth") }
    }

    fun set(context: Context, value: Boolean) {
        on.value = value
        app.vela.core.voice.BluetoothVoice.on = value
        prefs(context).edit().putBoolean(KEY, value).apply()
    }
}
