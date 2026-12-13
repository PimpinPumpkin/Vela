package app.vela.ui

import android.content.Context
import androidx.compose.runtime.mutableStateOf

/**
 * "Play voice during phone calls" (Settings > Voice, issue #1107), Google Maps' switch of the same
 * name. On by default: directions play during a call as call audio, at the call's volume on the
 * call's output. Off, guidance and its chimes are silent while a call is on.
 *
 * Mirrored into `app.vela.core.voice.CallVoice.speakInCalls`, which `VoiceGuide` and `PiperSynth`
 * read, because `:core` never reaches up into an app holder.
 */
object VoiceInCalls {
    val on = mutableStateOf(true)

    private const val KEY = "voice_in_calls"

    private fun prefs(context: Context) =
        context.getSharedPreferences("vela_settings", Context.MODE_PRIVATE)

    fun init(context: Context) {
        on.value = prefs(context).getBoolean(KEY, true)
        app.vela.core.voice.CallVoice.speakInCalls = on.value
    }

    fun set(context: Context, value: Boolean) {
        on.value = value
        app.vela.core.voice.CallVoice.speakInCalls = value
        prefs(context).edit().putBoolean(KEY, value).apply()
    }
}
