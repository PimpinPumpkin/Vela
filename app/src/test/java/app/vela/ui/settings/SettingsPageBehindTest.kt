package app.vela.ui.settings

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** When an opaque page stands behind the settings pages. */
class SettingsPageBehindTest {
    private val hub = SettingsSection.HUB.route
    private val page = SettingsSection.entries.first { it != SettingsSection.HUB }.route

    @Test fun `between two pages, both ways, and under a page at rest`() {
        assertTrue(pageBehind(hub, page))
        assertTrue(pageBehind(page, hub))
        assertTrue(pageBehind(page, page))
    }

    @Test fun `never where the map is to be seen`() {
        assertFalse("a back swipe on the hub uncovers the map", pageBehind(hub, hub))
        assertFalse(pageBehind(MAP_ROUTE, hub))
        assertFalse(pageBehind(hub, MAP_ROUTE))
        assertFalse(pageBehind(null, hub))
    }
}
