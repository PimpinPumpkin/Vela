package app.vela.ui.theme

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The map's own light or dark, and when "Day and night while navigating" can change anything. */
class MapThemeTest {
    private fun own(mode: MapThemeMode, drive: Boolean = false, night: Boolean) = mapDarkOwn(mode, drive) { night }

    @Test fun `follow leaves the answer to the app`() {
        assertNull(own(MapThemeMode.FOLLOW, night = true))
        assertNull(own(MapThemeMode.FOLLOW, night = false))
    }

    @Test fun `light and dark hold day and night`() {
        assertEquals(false, own(MapThemeMode.LIGHT, night = true))
        assertEquals(true, own(MapThemeMode.DARK, night = false))
        assertEquals(true, own(MapThemeMode.AMOLED, night = false))
    }

    @Test fun `auto goes by the sun`() {
        assertEquals(true, own(MapThemeMode.AUTO, night = true))
        assertEquals(false, own(MapThemeMode.AUTO, night = false))
    }

    @Test fun `day and night while driving goes by the sun in every mode`() {
        for (m in MapThemeMode.entries) {
            assertEquals(m.name, true, own(m, drive = true, night = true))
            assertEquals(m.name, false, own(m, drive = true, night = false))
        }
    }

    @Test fun `the sun is not read for a fixed map`() {
        for (m in listOf(MapThemeMode.LIGHT, MapThemeMode.DARK, MapThemeMode.AMOLED, MapThemeMode.FOLLOW)) {
            mapDarkOwn(m, false) { throw AssertionError("night read for ${m.name}") }
        }
    }

    @Test fun `the stored mode reads back, and an unknown name is follow`() {
        assertEquals(MapThemeMode.FOLLOW, AppTheme.mapModeFrom(null))
        for (m in MapThemeMode.entries) assertEquals(m, AppTheme.mapModeFrom(m.name))
        // A build from before AUTO reads it the same way, as a name its enum lacks.
        assertEquals(MapThemeMode.FOLLOW, AppTheme.mapModeFrom("SOMETHING_NEWER"))
    }

    @Test fun `the driving toggle shows unless app and map already go by the sun`() {
        assertFalse(navDayNightMatters(ThemeMode.AUTO, MapThemeMode.FOLLOW))
        assertFalse(navDayNightMatters(ThemeMode.AUTO, MapThemeMode.AUTO))
        assertTrue(navDayNightMatters(ThemeMode.AUTO, MapThemeMode.LIGHT))
        assertTrue(navDayNightMatters(ThemeMode.AUTO, MapThemeMode.DARK))
        for (app in ThemeMode.entries.filter { it != ThemeMode.AUTO }) {
            for (map in MapThemeMode.entries) assertTrue("$app $map", navDayNightMatters(app, map))
        }
    }

    @Test fun `an app on AMOLED stays black, and the switch blacks out only the dark that comes by itself`() {
        for (drive in listOf(false, true)) assertTrue(appBlackOwn(ThemeMode.AMOLED, drive, amoledDark = false))
        assertTrue(appBlackOwn(ThemeMode.SYSTEM, false, amoledDark = true))
        assertTrue(appBlackOwn(ThemeMode.AUTO, false, amoledDark = true))
        assertFalse(appBlackOwn(ThemeMode.SYSTEM, false, amoledDark = false))
        // Dark picked by hand is gray, unless it is a night drive under day and night.
        assertFalse(appBlackOwn(ThemeMode.DARK, false, amoledDark = true))
        assertTrue(appBlackOwn(ThemeMode.DARK, true, amoledDark = true))
        assertTrue(appBlackOwn(ThemeMode.LIGHT, true, amoledDark = true))
    }

    @Test fun `a map that follows an AMOLED app is black with no switch on`() {
        assertTrue(mapBlackOwn(MapThemeMode.FOLLOW, ThemeMode.AMOLED, amoledDark = false, appBlack = true))
        assertFalse(mapBlackOwn(MapThemeMode.FOLLOW, ThemeMode.DARK, amoledDark = true, appBlack = false))
    }

    @Test fun `dark and AMOLED maps are fixed`() {
        for (app in ThemeMode.entries) for (sw in listOf(false, true)) for (black in listOf(false, true)) {
            assertTrue(mapBlackOwn(MapThemeMode.AMOLED, app, sw, black))
            assertFalse(mapBlackOwn(MapThemeMode.DARK, app, sw, black))
        }
    }

    @Test fun `a map dark by itself is black on an AMOLED app or with the switch`() {
        for (m in listOf(MapThemeMode.AUTO, MapThemeMode.LIGHT)) {
            assertTrue(mapBlackOwn(m, ThemeMode.AMOLED, false, appBlack = false))
            assertTrue(mapBlackOwn(m, ThemeMode.LIGHT, true, appBlack = false))
            assertFalse(mapBlackOwn(m, ThemeMode.DARK, false, appBlack = false))
        }
    }

    @Test fun `the AMOLED switch shows only where something turns dark by itself`() {
        assertTrue(amoledDarkMatters(ThemeMode.SYSTEM, MapThemeMode.FOLLOW, false))
        assertTrue(amoledDarkMatters(ThemeMode.AUTO, MapThemeMode.FOLLOW, false))
        assertTrue(amoledDarkMatters(ThemeMode.LIGHT, MapThemeMode.AUTO, false))
        assertTrue(amoledDarkMatters(ThemeMode.DARK, MapThemeMode.DARK, true))
        assertFalse(amoledDarkMatters(ThemeMode.DARK, MapThemeMode.FOLLOW, false))
        assertFalse(amoledDarkMatters(ThemeMode.LIGHT, MapThemeMode.LIGHT, false))
        for (map in MapThemeMode.entries) assertFalse(amoledDarkMatters(ThemeMode.AMOLED, map, true))
    }
}
