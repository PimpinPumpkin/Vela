package app.vela.ui.settings

import java.util.Locale

/** Navigation matches routes case-insensitively: the map and its settings need separate paths. */
internal const val MAP_ROUTE = "main/map"

/** HUB is the list Settings opens on. APP_DISPLAY, NAV_GROUP and VELA are pages that list other pages
 *  ([HubGroups]); each other destination is one Settings page. QUICK_CHIPS is under Search, so it is in
 *  no list and Back returns to Search. */
internal enum class SettingsSection {
    HUB, APP_DISPLAY, NAV_GROUP, NOTIFICATIONS, VELA,
    APPEARANCE, MAP, PLACES, NAVIGATION, VOICE, ANDROID_AUTO, SEARCH, OFFLINE, SAVED_PLACES,
    PRIVACY, PERFORMANCE, DIAGNOSTICS, BACKUP, ABOUT, QUICK_CHIPS;

    val route: String get() = "settings/${name.lowercase(Locale.ROOT)}"
}

/** The page [this] is listed on, or null when the hub lists it itself. */
internal fun SettingsSection.groupParent(): SettingsSection? =
    HubGroups.entries.firstOrNull { (_, pages) -> pages.any { it.section == this } }?.key

/** Opens Settings on [section], with the pages above it one Back away each. [label] is a row to scroll to
 *  and light up, as a match in the settings search does. */
internal fun androidx.navigation.NavController.openSettingsPage(section: SettingsSection, label: String? = null) {
    val parent = section.groupParent()
    if (parent == null || currentDestination?.route != parent.route) {
        if (!popBackStack(SettingsSection.HUB.route, false)) navigate(SettingsSection.HUB.route) { launchSingleTop = true }
        parent?.let { navigate(it.route) }
    }
    navigate(section.route)
    currentBackStackEntry?.savedStateHandle?.set("highlight", label)
}
