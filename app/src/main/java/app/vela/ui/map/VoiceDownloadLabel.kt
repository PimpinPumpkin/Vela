package app.vela.ui.map

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import app.vela.R
import app.vela.core.voice.PiperVoice

/** The heads-up card's button for a missing voice: "Download Vela voice (67 MB)". The voice is
 *  offered as the Vela voice, not by the speaker's name ("HFC Female"), which means nothing on a
 *  card; the voice library names it. Outside [MapScreen], which is at its size limits. */
@Composable
internal fun voiceDownloadLabel(v: PiperVoice): String =
    stringResource(R.string.mapscreen_download_voice, stringResource(R.string.mapscreen_vela_voice), v.sizeMb)
