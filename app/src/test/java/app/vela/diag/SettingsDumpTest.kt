package app.vela.diag

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SettingsDumpTest {
    @Test fun switchesAreAlwaysWritten() {
        assertTrue(SettingsDump.keep("flock_cameras_on", true))
        assertTrue(SettingsDump.keep("nav_on_lock_screen", false))
        assertTrue(SettingsDump.keep("spoken_road_names", true))
        assertTrue(SettingsDump.keep("block_google_telemetry", true))
        assertTrue(SettingsDump.keep("contacts_search", true))
    }

    @Test fun numbersThatCouldBeAPositionOrATimeAreLeftOut() {
        assertFalse(SettingsDump.keep("lat", 38.54f))
        assertFalse(SettingsDump.keep("theme_sun_lng", -121.7f))
        assertFalse(SettingsDump.keep("start_view_loc", 3))
        assertFalse(SettingsDump.keep("last_update_check_ms", 1L))
        assertFalse(SettingsDump.keep("region_autopatch_at", 1L))
        assertTrue(SettingsDump.keep("arrow_size", 2))
        assertTrue(SettingsDump.keep("flock_detour", 1))
    }

    @Test fun textIsAShortOptionUnderAKeyThatCannotHoldAPlace() {
        assertTrue(SettingsDump.keep("route_line_width", "thick"))
        assertTrue(SettingsDump.keep("clock_mode", "auto"))
        assertTrue(SettingsDump.keep("map_names", "local_en"))
        assertFalse(SettingsDump.keep("ui_font_name", "Inter"))
        assertFalse(SettingsDump.keep("trip_name_on_save", "Work"))
        assertFalse(SettingsDump.keep("voice_search_provider", "org.example.asr"))
        assertFalse(SettingsDump.keep("home", "x"))
        assertFalse(SettingsDump.keep("route_line_width", "a long free text value here"))
    }
}
