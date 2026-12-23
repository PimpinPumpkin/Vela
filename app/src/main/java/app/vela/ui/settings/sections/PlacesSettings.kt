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
        }
        Spacer(Modifier.height(8.dp))
        SettingsGroup(title = stringResource(R.string.settings_live_numbers)) {
            FeedRows()
            GroupDivider()
            OtherSiteRows(app.vela.data.OtherSiteSwitches.LIVE)
        }
        Spacer(Modifier.height(8.dp))
        SettingsGroup(title = stringResource(R.string.settings_other_sites)) { OtherSiteRows(app.vela.data.OtherSiteSwitches.ALL) }
        Spacer(Modifier.height(24.dp))
    }
}

/** One switch per open feed (SPEC 5.14). */
@Composable
private fun FeedRows() {
    val context = LocalContext.current
    val rows = listOf(
        Triple(app.vela.core.feed.Feed.THEME_PARKS, R.string.settings_feed_theme_parks, R.string.settings_feed_rides_hint),
        Triple(app.vela.core.feed.Feed.QUEUE_TIMES, R.string.settings_feed_queue_times, R.string.settings_feed_rides_hint),
        Triple(app.vela.core.feed.Feed.MOBIDATA_BW, R.string.settings_feed_mobidata, R.string.settings_feed_mobidata_hint),
        Triple(app.vela.core.feed.Feed.HONG_KONG, R.string.settings_feed_hong_kong, R.string.settings_feed_city_hint),
        Triple(app.vela.core.feed.Feed.SINGAPORE, R.string.settings_feed_singapore, R.string.settings_feed_city_hint),
        Triple(app.vela.core.feed.Feed.DGEG, R.string.settings_feed_dgeg, R.string.settings_feed_dgeg_hint),
    )
    rows.forEachIndexed { i, (feed, label, hint) ->
        if (i > 0) GroupDivider()
        ToggleRow(
            label = stringResource(label),
            checked = app.vela.ui.FeedSwitches.isOn(feed),
            onCheckedChange = { app.vela.ui.FeedSwitches.set(context, feed, it) },
            hint = stringResource(hint),
        )
    }
}

/** One switch per site (SPEC 5.15, 5.16). */
@Composable
private fun OtherSiteRows(sites: List<app.vela.data.OtherSite>) {
    val context = LocalContext.current
    sites.forEachIndexed { i, s ->
        if (i > 0) GroupDivider()
        ToggleRow(
            label = stringResource(s.label),
            checked = app.vela.data.OtherSiteSwitches.on(s.key),
            onCheckedChange = { app.vela.data.OtherSiteSwitches.set(context, s.key, it) },
            hint = stringResource(s.hint),
        )
    }
}
