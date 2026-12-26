package app.vela.ui.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Every Settings page is in the hub or in one group page, once ([HubRows], [HubGroups]). */
class SettingsReachabilityTest {
    @Test fun `the hub has seven pages and a second way to Navigation`() {
        assertEquals(1, HubRows.count { it.highlightRes != null })
        val alias = HubRows.single { it.highlightRes != null }
        assertEquals(SettingsSection.NAVIGATION, alias.section)
        val canonical = HubRows.map { it.section } - SettingsSection.NAVIGATION
        assertEquals(
            setOf(
                SettingsSection.APP_DISPLAY,
                SettingsSection.NAV_GROUP,
                SettingsSection.PRIVACY,
                SettingsSection.OFFLINE,
                SettingsSection.NOTIFICATIONS,
                SettingsSection.ABOUT,
                SettingsSection.VELA,
            ),
            canonical.toSet(),
        )
        assertEquals("a hub target appears twice: $canonical", canonical.toSet().size, canonical.size)
    }

    @Test fun `group pages list each grouped spoke exactly once`() {
        assertEquals(
            setOf(SettingsSection.APP_DISPLAY, SettingsSection.NAV_GROUP, SettingsSection.VELA),
            HubGroups.keys,
        )
        val members = HubGroups.values.flatten().map { it.section }
        assertEquals(
            setOf(
                SettingsSection.APPEARANCE,
                SettingsSection.MAP,
                SettingsSection.PLACES,
                SettingsSection.NAVIGATION,
                SettingsSection.VOICE,
                SettingsSection.ANDROID_AUTO,
                SettingsSection.SEARCH,
                SettingsSection.SAVED_PLACES,
                SettingsSection.BACKUP,
                SettingsSection.PERFORMANCE,
                SettingsSection.DIAGNOSTICS,
            ),
            members.toSet(),
        )
        assertEquals("a grouped spoke appears twice: $members", members.toSet().size, members.size)
    }

    @Test fun `every section is reachable from the hub mapping exactly once`() {
        val canonical = HubRows.map { it.section }.toSet() - SettingsSection.NAVIGATION
        val grouped = HubGroups.values.flatten().map { it.section }.toSet()
        // Quick search buttons is opened from Search.
        val all = setOf(SettingsSection.HUB, SettingsSection.QUICK_CHIPS) + canonical + grouped
        assertEquals(SettingsSection.entries.toSet(), all)
        for ((group, members) in HubGroups) {
            assertTrue("$group is not a hub row", group in canonical)
            for (m in members) assertEquals("$m should live under $group", group, m.section.groupParent())
        }
        for (s in canonical) assertNull("$s should hang straight off the hub", s.groupParent())
    }
}
