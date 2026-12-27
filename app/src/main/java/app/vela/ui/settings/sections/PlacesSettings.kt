package app.vela.ui.settings.sections

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.vela.R
import app.vela.ui.settings.GroupDivider
import app.vela.ui.settings.SettingsGroup
import app.vela.ui.settings.SettingsScaffold
import app.vela.ui.settings.ToggleRow

/**
 * Places sub-screen (was Place pages; 2026-09-17 settings reshuffle): where the map's places come
 * from, what the map draws for them, and the five place-page content toggles.
 */
@Composable
internal fun PlacesSettingsScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    SettingsScaffold(stringResource(R.string.settings_places), onBack) { topRow ->
        Spacer(Modifier.height(4.dp))
        PlacesSourceGroup(topRow)
        Spacer(Modifier.height(8.dp))
        PlacesOnMapGroup()
        Spacer(Modifier.height(8.dp))
        SettingsGroup(title = stringResource(R.string.settings_place_pages)) {
        ReviewAndPhotoRows()
        GroupDivider()
        ToggleRow(
            label = stringResource(R.string.settings_hide_adult),
            checked = app.vela.ui.HideAdult.on.value,
            onCheckedChange = { app.vela.ui.HideAdult.set(context, it) },
            hint = stringResource(R.string.settings_hide_adult_hint),
        )
        GroupDivider()
        ToggleRow(
            label = stringResource(R.string.settings_hide_external_links),
            checked = app.vela.ui.HideExternalLinks.on.value,
            onCheckedChange = { app.vela.ui.HideExternalLinks.set(context, it) },
            hint = stringResource(R.string.settings_hide_external_links_hint),
        )
        GroupDivider()
        ToggleRow(
            label = stringResource(R.string.settings_guide_michelin),
            checked = app.vela.ui.place.GuideAwards.michelin.value,
            onCheckedChange = { app.vela.ui.place.GuideAwards.setMichelin(context, it) },
            hint = stringResource(R.string.settings_guide_michelin_hint),
        )
        GroupDivider()
        ToggleRow(
            label = stringResource(R.string.settings_guide_gault_millau),
            checked = app.vela.ui.place.GuideAwards.gaultMillau.value,
            onCheckedChange = { app.vela.ui.place.GuideAwards.setGaultMillau(context, it) },
            hint = stringResource(R.string.settings_guide_gault_millau_hint),
        )
        GroupDivider()
        ToggleRow(
            label = stringResource(R.string.settings_guide_la_liste),
            checked = app.vela.ui.place.GuideAwards.laListe.value,
            onCheckedChange = { app.vela.ui.place.GuideAwards.setLaListe(context, it) },
            hint = stringResource(R.string.settings_guide_la_liste_hint),
        )
        }
        Spacer(Modifier.height(24.dp))
    }
}
