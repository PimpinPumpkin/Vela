package app.vela.ui.settings.sections

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.vela.ui.boibo.BoiboSettingsSection
import app.vela.ui.settings.SettingsScaffold

/**
 * ボイボナビ: the dedicated VOICEVOX settings page, reached from the big hero
 * card at the very top of the Settings hub. The navigator settings are the
 * point of this fork, so they get their own front-and-center page instead of
 * being buried inside the generic Voice section.
 */
@Composable
internal fun VoicevoxSettingsScreen(onBack: () -> Unit) {
    SettingsScaffold("VOICEVOX", onBack) { topRow ->
        Spacer(Modifier.height(4.dp))
        BoiboSettingsSection(topRow = topRow)
        Spacer(Modifier.height(24.dp))
    }
}
