package app.vela.ui.boibo

import android.content.Context
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.graphics.Color

/**
 * ボイボナビ (VOICEVOX navigator) UI-side preferences. β v0.1 (CI build 3).
 *
 * Persisted in the shared `vela_settings` SharedPreferences under the `voicevox_*`
 * keys below. The voice-synthesis side reads the SAME keys with the SAME types:
 *  - [KEY_STYLE]      Int     speaker/style id (ナースロボ_タイプＴ: 47 ノーマル / 48 楽々 / 49 恐怖 / 50 内緒話)
 *  - [KEY_SPEED]      Float   話速 (1.0 = normal)
 *  - [KEY_PITCH]      Float   音高 (0.0 = normal)
 *  - [KEY_INTONATION] Float   抑揚 (1.0 = normal)
 *  - [KEY_VOLUME]     Float   音量 (1.0 = normal)
 *  - [KEY_SERIF]      Boolean セリフ調 ON/OFF
 *  - [KEY_INFO_FREQ]  Int     インフォ頻度 0=なし / 1=少なめ / 2=標準 / 3=多め
 *  - [KEY_THEME_LINK] Boolean キャラテーマカラー連動 ON/OFF
 *
 * Process-wide reactive holder, same shape as `DynamicColor` / `Onboarding`:
 * reading a state in a composable recomposes it when the setting flips.
 * [ensureInit] is idempotent and cheap; call it from any composable that has a
 * Context before reading (VelaTheme, the opening screen, settings, setup).
 */
object BoiboPrefs {
    const val PREFS = "vela_settings"
    const val KEY_STYLE = "voicevox_style"
    const val KEY_SPEED = "voicevox_speed"
    const val KEY_PITCH = "voicevox_pitch"
    const val KEY_INTONATION = "voicevox_intonation"
    const val KEY_VOLUME = "voicevox_volume"
    const val KEY_SERIF = "voicevox_serif"
    const val KEY_INFO_FREQ = "voicevox_info_freq"
    const val KEY_THEME_LINK = "voicevox_theme_link"

    const val DEFAULT_STYLE = 47
    const val DEFAULT_SPEED = 1.0f
    const val DEFAULT_PITCH = 0.0f
    const val DEFAULT_INTONATION = 1.0f
    const val DEFAULT_VOLUME = 1.0f
    const val DEFAULT_SERIF = true
    const val DEFAULT_INFO_FREQ = 2
    const val DEFAULT_THEME_LINK = true

    val style = mutableStateOf(DEFAULT_STYLE)
    val speed = mutableStateOf(DEFAULT_SPEED)
    val pitch = mutableStateOf(DEFAULT_PITCH)
    val intonation = mutableStateOf(DEFAULT_INTONATION)
    val volume = mutableStateOf(DEFAULT_VOLUME)
    val serif = mutableStateOf(DEFAULT_SERIF)
    val infoFreq = mutableStateOf(DEFAULT_INFO_FREQ)
    val themeLink = mutableStateOf(DEFAULT_THEME_LINK)

    @Volatile private var inited = false

    fun ensureInit(context: Context) {
        if (inited) return
        synchronized(this) {
            if (inited) return
            val p = prefs(context)
            style.value = p.getInt(KEY_STYLE, DEFAULT_STYLE)
            speed.value = p.getFloat(KEY_SPEED, DEFAULT_SPEED)
            pitch.value = p.getFloat(KEY_PITCH, DEFAULT_PITCH)
            intonation.value = p.getFloat(KEY_INTONATION, DEFAULT_INTONATION)
            volume.value = p.getFloat(KEY_VOLUME, DEFAULT_VOLUME)
            serif.value = p.getBoolean(KEY_SERIF, DEFAULT_SERIF)
            infoFreq.value = p.getInt(KEY_INFO_FREQ, DEFAULT_INFO_FREQ)
            themeLink.value = p.getBoolean(KEY_THEME_LINK, DEFAULT_THEME_LINK)
            inited = true
        }
    }

    fun setStyle(context: Context, value: Int) {
        style.value = value
        prefs(context).edit().putInt(KEY_STYLE, value).apply()
    }

    fun setSpeed(context: Context, value: Float) {
        speed.value = value
        prefs(context).edit().putFloat(KEY_SPEED, value).apply()
    }

    fun setPitch(context: Context, value: Float) {
        pitch.value = value
        prefs(context).edit().putFloat(KEY_PITCH, value).apply()
    }

    fun setIntonation(context: Context, value: Float) {
        intonation.value = value
        prefs(context).edit().putFloat(KEY_INTONATION, value).apply()
    }

    fun setVolume(context: Context, value: Float) {
        volume.value = value
        prefs(context).edit().putFloat(KEY_VOLUME, value).apply()
    }

    fun setSerif(context: Context, value: Boolean) {
        serif.value = value
        prefs(context).edit().putBoolean(KEY_SERIF, value).apply()
    }

    fun setInfoFreq(context: Context, value: Int) {
        infoFreq.value = value.coerceIn(0, 3)
        prefs(context).edit().putInt(KEY_INFO_FREQ, infoFreq.value).apply()
    }

    fun setThemeLink(context: Context, value: Boolean) {
        themeLink.value = value
        prefs(context).edit().putBoolean(KEY_THEME_LINK, value).apply()
    }

    private fun prefs(c: Context) = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}

/** One selectable navigator character. Only the bundled character is [available]
 *  in β v0.1; the rest render as 準備中 (download-on-select comes later).
 *  Theme colors are the character-bible candidates (公式HEX未確認の提案値を含む);
 *  no official artwork is used anywhere - icons are self-drawn from name + color. */
data class BoiboCharacter(
    val name: String,
    val credit: String,
    val color: Color,
    val available: Boolean,
    val note: String,
)

object BoiboCharacters {
    /** ナースロボ_タイプＴ - the bundled β v0.1 navigator. Green #00B050 + white,
     *  red-sugar red as the accent (character bible). */
    val nurseRobo = BoiboCharacter(
        name = "ナースロボ_タイプＴ",
        credit = "VOICEVOX:ナースロボ_タイプＴ",
        color = Color(0xFF00B050),
        available = true,
        note = "体調を気遣う、丁寧でふんわりした案内",
    )

    val all: List<BoiboCharacter> = listOf(
        nurseRobo,
        BoiboCharacter("ずんだもん", "VOICEVOX:ずんだもん", Color(0xFF8FD14F), false, "元気なタメ口案内"),
        BoiboCharacter("四国めたん", "VOICEVOX:四国めたん", Color(0xFFF28BB4), false, "お嬢様風の案内"),
        BoiboCharacter("春日部つむぎ", "VOICEVOX:春日部つむぎ", Color(0xFFFFC93C), false, "ギャル口調の案内"),
        BoiboCharacter("雨晴はう", "VOICEVOX:雨晴はう", Color(0xFF28C4EC), false, "敬語多めの案内"),
        BoiboCharacter("波音リツ", "VOICEVOX:波音リツ", Color(0xFFE03A31), false, "クールな案内"),
    )

    /** Style id -> label for the bundled character (47-50). */
    val nurseStyles: List<Pair<Int, String>> = listOf(
        47 to "ノーマル",
        48 to "楽々",
        49 to "恐怖",
        50 to "内緒話",
    )
}
