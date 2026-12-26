package app.vela.ui.boibo

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import app.vela.ui.dpadHighlight

/**
 * ボイボナビ first-run setup, chained into the WelcomeScreen flow after the
 * Google choice and before the map (and its location/notification asks) exists:
 *   0 ナビゲーター選択 → 1 セリフ濃さ / テーマ連動 → 2 権限の案内 → 3 挨拶
 * Choices persist to `vela_settings` via [BoiboPrefs] as they are made, so even
 * an interrupted setup keeps them. [onDone] continues into the existing
 * onboarding chain (location → notifications), which is where the actual
 * permission dialogs fire - step 2 here is the plain-words heads-up.
 */
@Composable
fun BoiboSetup(onBack: () -> Unit, onDone: () -> Unit) {
    val context = LocalContext.current
    BoiboPrefs.ensureInit(context)
    var step by rememberSaveable { mutableIntStateOf(0) }
    BackHandler {
        if (step > 0) step-- else onBack()
    }
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
        Column(
            Modifier
                .fillMaxSize()
                .windowInsetsPadding(WindowInsets.systemBars)
                .padding(horizontal = 24.dp, vertical = 16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            StepDots(step = step, count = 4)
            Spacer(Modifier.height(16.dp))
            AnimatedContent(
                targetState = step,
                transitionSpec = {
                    val dir = if (targetState > initialState) 1 else -1
                    (slideInHorizontally(tween(320)) { it / 3 * dir } + fadeIn(tween(320))) togetherWith
                        (slideOutHorizontally(tween(320)) { -it / 3 * dir } + fadeOut(tween(220)))
                },
                label = "boibo-setup",
                modifier = Modifier.weight(1f),
            ) { s ->
                when (s) {
                    0 -> NavigatorStep(onNext = { step = 1 })
                    1 -> SerifThemeStep(onNext = { step = 2 })
                    2 -> PermissionStep(onNext = { step = 3 })
                    else -> GreetingStep(onDone = onDone)
                }
            }
        }
    }
}

@Composable
private fun StepDots(step: Int, count: Int) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        repeat(count) { i ->
            Box(
                Modifier
                    .size(width = if (i == step) 22.dp else 8.dp, height = 8.dp)
                    .clip(CircleShape)
                    .background(
                        if (i <= step) MaterialTheme.colorScheme.primary
                        else MaterialTheme.colorScheme.outlineVariant,
                    ),
            )
        }
    }
}

@Composable
private fun StepTitle(title: String, body: String) {
    Text(title, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
    Spacer(Modifier.height(8.dp))
    Text(
        body,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        textAlign = TextAlign.Center,
    )
    Spacer(Modifier.height(24.dp))
}

@Composable
private fun BoiboPrimaryButton(label: String, onClick: () -> Unit) {
    Box(
        Modifier
            .fillMaxWidth()
            .height(52.dp)
            .dpadHighlight(RoundedCornerShape(24.dp))
            .clip(RoundedCornerShape(24.dp))
            .background(MaterialTheme.colorScheme.primary)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(label, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onPrimary)
    }
}

/** Step 0: who guides you. β v0.1 bundles ナースロボ_タイプＴ; the others are
 *  shown as 準備中 (選んだ声だけダウンロード方式は今後). */
@Composable
private fun NavigatorStep(onNext: () -> Unit) {
    var auditionNote by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxSize()) {
        Column(
            Modifier.weight(1f).verticalScroll(rememberScrollState()),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            StepTitle(
                "ナビゲーターを選んでください",
                "案内音声のキャラクターです。あとから設定で変更できます。",
            )
            BoiboCharacters.all.forEach { ch ->
                val selected = ch.available
                val shape = RoundedCornerShape(20.dp)
                Surface(
                    shape = shape,
                    color = if (selected) MaterialTheme.colorScheme.surfaceContainerHigh else MaterialTheme.colorScheme.surface,
                    border = BorderStroke(
                        if (selected) 2.dp else 1.dp,
                        if (selected) ch.color else MaterialTheme.colorScheme.outlineVariant,
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .alpha(if (ch.available) 1f else 0.55f)
                        .dpadHighlight(shape)
                        .clip(shape)
                        .selectable(selected = selected, enabled = ch.available, role = Role.RadioButton, onClick = {}),
                ) {
                    Row(
                        Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        BoiboNavigatorIcon(size = 44.dp, color = ch.color)
                        Spacer(Modifier.width(14.dp))
                        Column(Modifier.weight(1f)) {
                            Text(ch.name, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                            Text(
                                if (ch.available) ch.note else "準備中（今後のアップデートで追加予定）",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        if (ch.available) {
                            RadioButton(selected = true, onClick = null)
                        } else {
                            Text("準備中", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
                Spacer(Modifier.height(10.dp))
            }
            // 試聴プレースホルダ: 音声担当の合成が繋がったらここでサンプルセリフを再生する。
            // TODO(voice): 試聴ボタンに VoicevoxSynth のサンプル再生を接続する。
            TextButton(
                onClick = { auditionNote = true },
                modifier = Modifier.dpadHighlight(RoundedCornerShape(24.dp)),
            ) { Text("▶ 試聴する") }
            if (auditionNote) {
                Text(
                    "試聴はβ版では準備中です。案内音声はナビ開始時に流れます。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                )
            }
            Spacer(Modifier.height(8.dp))
            Text(
                BoiboCharacters.nurseRobo.credit,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Spacer(Modifier.height(12.dp))
        BoiboPrimaryButton("次へ", onNext)
    }
}

/** Step 1: how talkative the navigator is, and whether the app colors follow her. */
@Composable
private fun SerifThemeStep(onNext: () -> Unit) {
    val context = LocalContext.current
    // セリフ濃さ 0=控えめ / 1=標準 / 2=たっぷり, derived from the persisted pair.
    var richness by rememberSaveable {
        mutableIntStateOf(
            when {
                !BoiboPrefs.serif.value -> 0
                BoiboPrefs.infoFreq.value >= 3 -> 2
                else -> 1
            },
        )
    }
    fun applyRichness(v: Int) {
        richness = v
        when (v) {
            0 -> { BoiboPrefs.setSerif(context, false); BoiboPrefs.setInfoFreq(context, 1) }
            1 -> { BoiboPrefs.setSerif(context, true); BoiboPrefs.setInfoFreq(context, 2) }
            else -> { BoiboPrefs.setSerif(context, true); BoiboPrefs.setInfoFreq(context, 3) }
        }
    }
    Column(Modifier.fillMaxSize()) {
        Column(
            Modifier.weight(1f).verticalScroll(rememberScrollState()),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            StepTitle(
                "セリフの濃さ",
                "案内文をキャラクターらしいセリフ調にする度合いです。設定でいつでも変えられます。",
            )
            listOf(
                Triple(0, "控えめ", "案内は短く事務的に。インフォメーションも少なめ"),
                Triple(1, "標準", "セリフ調の案内＋節目のインフォメーション"),
                Triple(2, "たっぷり", "セリフ調＋インフォメーション多め。にぎやか派向け"),
            ).forEach { (v, title, body) ->
                val selected = richness == v
                val shape = RoundedCornerShape(20.dp)
                Surface(
                    shape = shape,
                    color = if (selected) MaterialTheme.colorScheme.surfaceContainerHigh else MaterialTheme.colorScheme.surface,
                    border = BorderStroke(
                        if (selected) 2.dp else 1.dp,
                        if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant,
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .dpadHighlight(shape)
                        .clip(shape)
                        .selectable(selected = selected, role = Role.RadioButton, onClick = { applyRichness(v) }),
                ) {
                    Row(
                        Modifier.padding(start = 8.dp, end = 18.dp, top = 14.dp, bottom = 14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(selected = selected, onClick = null, modifier = Modifier.padding(horizontal = 10.dp))
                        Column {
                            Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                            Text(body, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
                Spacer(Modifier.height(10.dp))
            }
            Spacer(Modifier.height(10.dp))
            // テーマ連動: アプリの色をナビゲーターのテーマカラーに寄せる。
            val shape = RoundedCornerShape(20.dp)
            Surface(
                shape = shape,
                color = MaterialTheme.colorScheme.surface,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .dpadHighlight(shape)
                        .clip(shape)
                        .toggleable(
                            value = BoiboPrefs.themeLink.value,
                            role = Role.Switch,
                            onValueChange = { BoiboPrefs.setThemeLink(context, it) },
                        )
                        .padding(horizontal = 18.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    BoiboNavigatorIcon(size = 36.dp)
                    Spacer(Modifier.width(14.dp))
                    Column(Modifier.weight(1f)) {
                        Text("テーマカラー連動", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                        Text(
                            "アプリの色をナースロボ_タイプＴの緑に合わせます",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Switch(checked = BoiboPrefs.themeLink.value, onCheckedChange = null)
                }
            }
        }
        Spacer(Modifier.height(12.dp))
        BoiboPrimaryButton("次へ", onNext)
    }
}

/** Step 2: plain-words heads-up before the system permission dialogs, which the
 *  existing onboarding chain fires right after setup (location, then notifications). */
@Composable
private fun PermissionStep(onNext: () -> Unit) {
    Column(Modifier.fillMaxSize()) {
        Column(
            Modifier.weight(1f).verticalScroll(rememberScrollState()),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            StepTitle(
                "権限について",
                "このあと、2つの許可をお願いします。どちらも後から変更できます。",
            )
            PermissionCard(
                title = "位置情報",
                body = "現在地の表示とナビゲーションに使います。許可しなくても地図の検索・閲覧はできます。",
            )
            Spacer(Modifier.height(10.dp))
            PermissionCard(
                title = "通知",
                body = "案内中の次の動きを通知に表示します。許可しなくてもナビは使えます。",
            )
            Spacer(Modifier.height(16.dp))
            Text(
                "「次へ」を押すと、許可の確認ダイアログが順に表示されます。",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
        }
        Spacer(Modifier.height(12.dp))
        BoiboPrimaryButton("次へ", onNext)
    }
}

@Composable
private fun PermissionCard(title: String, body: String) {
    Surface(
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(horizontal = 18.dp, vertical = 14.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.height(4.dp))
            Text(body, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/** Step 3: the navigator's greeting, then into the map + permission chain.
 *  TODO(voice): 挨拶セリフの再生を接続する (音声担当の仕組み確定後)。 */
@Composable
private fun GreetingStep(onDone: () -> Unit) {
    Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
        Spacer(Modifier.weight(1f))
        BoiboNavigatorIcon(size = 96.dp)
        Spacer(Modifier.height(24.dp))
        Text(
            boiboGreetingText(),
            style = MaterialTheme.typography.titleMedium,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(16.dp))
        Text(
            "実際の交通規則に従って運転してください",
            style = MaterialTheme.typography.bodyMedium,
            color = Color(0xFFB26A00),
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(6.dp))
        Text(
            BoiboCharacters.nurseRobo.credit,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.weight(1f))
        BoiboPrimaryButton("はじめる", onDone)
    }
}
