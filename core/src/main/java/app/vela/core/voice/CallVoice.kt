package app.vela.core.voice

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioManager

/**
 * Guidance during a phone call (issue #1107).
 *
 * In a call (audio mode `MODE_IN_CALL`, or `MODE_IN_COMMUNICATION` for an internet call) Android
 * plays navigation audio on the call's output, but in the media volume group, at the media volume
 * of that output. On a Bluetooth headset or car the call itself plays at full scale, and the media
 * volume of the call's Bluetooth link is one the user has no way to set: a Pixel 4a's volume tables
 * hold it at the default, 8 of 25, about 33 dB under the call. A line spoken in a call therefore
 * plays as call audio ([Route.CALL], `USAGE_VOICE_COMMUNICATION`): same output, the call's own
 * volume.
 *
 * "Play voice during phone calls" (Settings > Voice, on by default, as Google Maps has it) off
 * drops guidance lines and chimes during a call ([Route.SILENT]). The dial `voiceInCall` 0 keeps
 * the navigation attributes in a call ([Route.GUIDANCE]), as before. A line keeps the attributes
 * it started with.
 */
object CallVoice {
    /** The Settings switch, mirrored from `:app`. */
    @Volatile var speakInCalls = true

    enum class Route { GUIDANCE, CALL, SILENT }

    /** How a line asked in audio [mode] plays. Only the two modes Android itself counts as a call
     *  (AOSP `is_state_in_call`) change anything; ringing does not. */
    fun route(mode: Int, speakInCalls: Boolean, asCallAudio: Boolean): Route {
        val inCall = mode == AudioManager.MODE_IN_CALL || mode == AudioManager.MODE_IN_COMMUNICATION
        return when {
            !inCall -> Route.GUIDANCE
            !speakInCalls -> Route.SILENT
            asCallAudio -> Route.CALL
            else -> Route.GUIDANCE
        }
    }

    /** How a line asked now plays. */
    fun now(context: Context): Route {
        val mode = runCatching { context.getSystemService(AudioManager::class.java)?.mode }.getOrNull()
            ?: AudioManager.MODE_NORMAL
        return route(mode, speakInCalls, app.vela.core.config.CalibrationStore.latest.tune("voiceInCall", 1.0) >= 0.5)
    }

    /** The attributes a line on [route] plays with. */
    fun attributes(route: Route, contentType: Int = AudioAttributes.CONTENT_TYPE_SPEECH): AudioAttributes =
        AudioAttributes.Builder()
            .setUsage(if (route == Route.CALL) AudioAttributes.USAGE_VOICE_COMMUNICATION else AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
            .setContentType(contentType)
            .build()
}
