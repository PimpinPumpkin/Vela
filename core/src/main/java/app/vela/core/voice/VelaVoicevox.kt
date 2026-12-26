package app.vela.core.voice

import android.content.Context

/**
 * The bundled VOICEVOX voice engine （ボイボナビ）: voicevox_core 0.17.1 running the
 * ナースロボ_タイプＴ model (11.vvm, style ids 47-50) in-process. The native runtime, the
 * model and the Open JTalk dictionary are NOT in git — CI fetches them into the paths below
 * before building (see .github/workflows/voivonavi.yml), so a build without them simply has
 * no VOICEVOX engine to pick ([isReady] is false) and guidance falls back as before.
 *
 * Kept UI-agnostic in `:core` like [VelaPiper]; `:app`'s `VoicevoxSynth` does the synthesis.
 * The `voicevox_*` preference keys are shared with the settings UI (ui/boibo/BoiboPrefs),
 * which writes them; the synth reads them per utterance from `vela_settings`.
 */
object VelaVoicevox {
    const val ENGINE_ID = "vela.voicevox" // STABLE — do not change (VoiceGuide routing + the voice_engine pref)
    const val LABEL = "VOICEVOX:ナースロボ_タイプＴ" // the credit form the character's terms require

    /** Where CI places the model + dictionary inside the APK (assets, extracted on first use). */
    const val ASSET_DIR = "voicevox"
    const val MODEL_ASSET = "$ASSET_DIR/11.vvm"
    const val DICT_ASSET_DIR = "$ASSET_DIR/dict"

    /** ナースロボ_タイプＴ style ids in 11.vvm: 47 ノーマル / 48 楽々 / 49 恐怖 / 50 内緒話. */
    val STYLE_IDS = listOf(47, 48, 49, 50)
    const val DEFAULT_STYLE_ID = 47

    // SharedPreferences (`vela_settings`) keys, written by the settings UI, read by the synth.
    const val PREF_STYLE = "voicevox_style" // Int, one of STYLE_IDS
    const val PREF_SPEED = "voicevox_speed" // Float, speedScale (1.0 = normal)
    const val PREF_PITCH = "voicevox_pitch" // Float, pitchScale (0.0 = normal)
    const val PREF_INTONATION = "voicevox_intonation" // Float, intonationScale (1.0 = normal)
    const val PREF_VOLUME = "voicevox_volume" // Float, volumeScale (1.0 = normal)
    const val PREF_SERIF = "voicevox_serif" // Boolean, セリフ調 (character phrasing) on/off
    const val PREF_INFO_FREQ = "voicevox_info_freq" // Int 0=なし 1=少なめ 2=標準 3=多め

    @Volatile private var readyCache: Boolean? = null

    /** True when this build actually carries the model + dictionary (the CI-placed assets).
     *  Checked once per process: the asset list is the registry, like [VelaPiper]'s folders. */
    fun isReady(context: Context): Boolean {
        readyCache?.let { return it }
        val ready = runCatching {
            val assets = context.applicationContext.assets
            val top = assets.list(ASSET_DIR).orEmpty()
            "11.vvm" in top && "sys.dic" in assets.list(DICT_ASSET_DIR).orEmpty()
        }.getOrDefault(false)
        readyCache = ready
        return ready
    }
}
