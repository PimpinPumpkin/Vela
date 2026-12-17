package app.vela.voice

import android.content.Context
import app.vela.core.voice.VelaPiper
import app.vela.core.voice.VelaVoicevox
import app.vela.core.voice.VoiceGuide

/**
 * Starts the guidance voice the way it was left: the saved engine (`voice_engine`), the
 * in-process synth wired in when that is the engine (Piper or VOICEVOX), [VoiceGuide.init],
 * and the saved speed and volume. One door for the phone's map and the car screen: a process
 * the car started never builds the map's view model, and a [VoiceGuide] that was never
 * started holds every line it is given.
 *
 * Safe to call again. An engine already started is left alone ([VoiceGuide.initedFor]), so the
 * phone opening during a car drive neither cuts a line nor loads a voice twice. Picking
 * another engine in Settings goes through [VoiceGuide.init] directly and writes the pref this reads.
 * Call on the main thread.
 */
object GuidanceVoiceSetup {
    /** Restores the voice onto [voice] and returns the engine it speaks with (null: the system's
     *  default text-to-speech). */
    fun ensure(
        context: Context,
        voice: VoiceGuide,
        piperSynth: PiperSynth,
        voicevoxSynth: VoicevoxSynth,
    ): String? {
        val ctx = context.applicationContext
        // A pre-browser flat Piper install (filesDir/piper/*.onnx) moves into the per-voice folders
        // the voice browser expects: rename only, and a no-op once done.
        VelaPiper.migrateFlatLayoutIfNeeded(ctx)
        val prefs = ctx.getSharedPreferences("vela_settings", Context.MODE_PRIVATE)
        val engine = engineFrom(
            prefs.getString("voice_engine", null),
            piperReady = VelaPiper.isReady(ctx),
            voicevoxReady = VelaVoicevox.isReady(ctx),
        )
        when (engine) {
            VelaPiper.ENGINE_ID -> voice.neural = piperSynth
            VelaVoicevox.ENGINE_ID -> voice.neural = voicevoxSynth
        }
        // A voice that cannot speak the guidance language says so; the phone's map replaces this
        // with its card, and with no map it goes to the log.
        if (voice.langUnavailable == null) {
            voice.langUnavailable = { lang -> android.util.Log.i("VelaDirections", "no voice for the guidance language ($lang)") }
        }
        if (!voice.initedFor(engine)) voice.init(engine)
        val speed = prefs.getFloat("voice_speed", app.vela.core.config.CalibrationStore.latest.defaultVoiceSpeed)
        voice.setRate(speed.coerceIn(0.5f, 2.0f)) // PiperSynth.speed's range
        voice.setVolume(prefs.getFloat("voice_volume", 1.0f)) // the guidance volume (issue #245)
        return engine
    }

    /**
     * The engine guidance starts on from the saved pick [saved]. Each in-process engine
     * (`vela.piper`, `vela.voicevox`) is honoured as itself — never rounded to another one —
     * as long as it can actually speak ([piperReady] / [voicevoxReady]); when it cannot, and
     * when nothing was saved or a removed neural voice (`vela.kokoro`, `vela.matcha`) was, the
     * bundled VOICEVOX voice wins when this build carries it （ボイボナビ's default voice),
     * then an installed Piper voice, then the system default (null). A system engine the user
     * picked stays.
     */
    fun engineFrom(saved: String?, piperReady: Boolean, voicevoxReady: Boolean): String? {
        fun fallback(): String? = when {
            voicevoxReady -> VelaVoicevox.ENGINE_ID
            piperReady -> VelaPiper.ENGINE_ID
            else -> null
        }
        return when {
            saved == VelaVoicevox.ENGINE_ID -> if (voicevoxReady) saved else fallback()
            saved == VelaPiper.ENGINE_ID -> if (piperReady) saved else fallback()
            saved == null || saved.startsWith("vela.") -> fallback()
            else -> saved
        }
    }
}
