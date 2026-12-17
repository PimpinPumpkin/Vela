package app.vela.ui.boibo

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.vela.ui.dpadHighlight
import app.vela.ui.settings.GroupDivider
import app.vela.ui.settings.Hint
import app.vela.ui.settings.SelectableRow
import app.vela.ui.settings.SettingsGroup
import app.vela.ui.settings.ToggleRow
import app.vela.ui.settings.settingsAnchor

/**
 * The VOICEVOX section at the top of Settings > Voice: navigator character,
 * style, 話速/音高/抑揚/音量, セリフ調, インフォ頻度, テーマ連動, and the credit.
 * Everything persists to `vela_settings` under the `voicevox_*` keys (see
 * [BoiboPrefs]) - the same keys the voice-synthesis side reads.
 *
 * [topRow] is the settings page's first-focus bridge; this section is first on
 * the page now, so its first row carries it.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun BoiboSettingsSection(topRow: Modifier = Modifier) {
    val context = LocalContext.current
    BoiboPrefs.ensureInit(context)
    var auditionNote by remember { mutableStateOf(false) }

    SettingsGroup {
        Text(
            "VOICEVOX",
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.settingsAnchor("VOICEVOX").padding(start = 20.dp, top = 12.dp, bottom = 4.dp),
        )
        // Current navigator, with the self-drawn badge (no official artwork).
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            BoiboNavigatorIcon(size = 44.dp)
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    BoiboCharacters.nurseRobo.name,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    BoiboCharacters.nurseRobo.note,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            // 試聴プレースホルダ。
            // TODO(voice): 試聴ボタンに VoicevoxSynth のサンプル再生を接続する。
            TextButton(
                onClick = { auditionNote = true },
                modifier = Modifier.dpadHighlight(RoundedCornerShape(24.dp)),
            ) { Text("▶ 試聴") }
        }
        if (auditionNote) {
            Hint("試聴はβ版では準備中です。案内音声はナビ開始時に流れます。")
        }
        GroupDivider()

        // キャラ選択: β v0.1 は同梱のナースロボ_タイプＴのみ。他は準備中。
        Text(
            "ナビゲーター",
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.settingsAnchor("ナビゲーター").padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 4.dp),
        )
        BoiboCharacters.all.forEachIndexed { i, ch ->
            SelectableRow(
                label = if (ch.available) ch.name else "${ch.name}（準備中）",
                selected = ch.available,
                enabled = ch.available,
                onClick = { /* β v0.1: 同梱キャラのみ。ダウンロード方式は今後 */ },
                modifier = if (i == 0) topRow else Modifier,
            )
        }
        GroupDivider()

        // スタイル (speaker id 47-50)。
        Text(
            "スタイル",
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.settingsAnchor("スタイル").padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 4.dp),
        )
        FlowRow(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            BoiboCharacters.nurseStyles.forEach { (id, label) ->
                FilterChip(
                    selected = BoiboPrefs.style.value == id,
                    onClick = { BoiboPrefs.setStyle(context, id) },
                    label = { Text(label) },
                    shape = CircleShape,
                    modifier = Modifier.dpadHighlight(CircleShape),
                )
            }
        }
        Hint("通常案内はノーマル／楽々、内緒話は夜間の小声モード向けです。")
        GroupDivider()

        // 話速 / 音高 / 抑揚 / 音量スライダー。
        BoiboSlider(
            label = "話速",
            valueText = "%.2fx".format(BoiboPrefs.speed.value),
            value = BoiboPrefs.speed.value,
            range = 0.5f..2.0f,
            step = 0.05f,
            onChange = { BoiboPrefs.setSpeed(context, it) },
        )
        BoiboSlider(
            label = "音高",
            valueText = "%+.2f".format(BoiboPrefs.pitch.value),
            value = BoiboPrefs.pitch.value,
            range = -0.15f..0.15f,
            step = 0.01f,
            onChange = { BoiboPrefs.setPitch(context, it) },
        )
        BoiboSlider(
            label = "抑揚",
            valueText = "%.2f".format(BoiboPrefs.intonation.value),
            value = BoiboPrefs.intonation.value,
            range = 0f..2.0f,
            step = 0.05f,
            onChange = { BoiboPrefs.setIntonation(context, it) },
        )
        BoiboSlider(
            label = "音量",
            valueText = "%.2f".format(BoiboPrefs.volume.value),
            value = BoiboPrefs.volume.value,
            range = 0f..2.0f,
            step = 0.05f,
            onChange = { BoiboPrefs.setVolume(context, it) },
        )
        GroupDivider()

        ToggleRow(
            label = "セリフ調の案内",
            checked = BoiboPrefs.serif.value,
            onCheckedChange = { BoiboPrefs.setSerif(context, it) },
            hint = "案内文をキャラクターらしい言い回しにします。OFFで短い事務的な案内になります。",
        )
        Text(
            "インフォメーション頻度",
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.settingsAnchor("インフォメーション頻度").padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 4.dp),
        )
        FlowRow(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf(0 to "なし", 1 to "少なめ", 2 to "標準", 3 to "多め").forEach { (v, label) ->
                FilterChip(
                    selected = BoiboPrefs.infoFreq.value == v,
                    onClick = { BoiboPrefs.setInfoFreq(context, v) },
                    label = { Text(label) },
                    shape = CircleShape,
                    modifier = Modifier.dpadHighlight(CircleShape),
                )
            }
        }
        Hint("起動時・到着時などのインフォメーションセリフの頻度です。")
        ToggleRow(
            label = "テーマカラー連動",
            checked = BoiboPrefs.themeLink.value,
            onCheckedChange = { BoiboPrefs.setThemeLink(context, it) },
            hint = "アプリの色をナビゲーターのテーマカラー（緑）に合わせます。",
        )
        GroupDivider()
        Hint("VOICEVOX:ナースロボ_タイプＴ")
        Hint("このアプリはVOICEVOXの利用規約に基づいて作成されています。実際の交通規則に従って運転してください。")
        Spacer(Modifier.height(4.dp))
    }
}

/** One labelled slider row, stepped, with D-pad left/right adjusting it in place
 *  (the NavigationSettings slider pattern, docs/dpad.md). */
@Composable
private fun BoiboSlider(
    label: String,
    valueText: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    step: Float,
    onChange: (Float) -> Unit,
) {
    fun stepped(v: Float): Float =
        (kotlin.math.round(v / step) * step).coerceIn(range.start, range.endInclusive)
    Column(Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(label, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
            Text(
                valueText,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Slider(
            value = value,
            onValueChange = { val s = stepped(it); if (s != value) onChange(s) },
            valueRange = range,
            modifier = Modifier
                .onKeyEvent { ev ->
                    if (ev.key == Key.DirectionLeft || ev.key == Key.DirectionRight) {
                        if (ev.type == KeyEventType.KeyDown) {
                            val delta = if (ev.key == Key.DirectionRight) step else -step
                            val next = stepped(value + delta)
                            if (next != value) onChange(next)
                        }
                        true
                    } else {
                        false
                    }
                }
                .dpadHighlight(RoundedCornerShape(12.dp)),
        )
    }
}
