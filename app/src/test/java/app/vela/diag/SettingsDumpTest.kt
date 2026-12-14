package app.vela.diag

import org.junit.Assert.assertEquals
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
        // The car screen switches on Settings > Android Auto keep the keys they had under Navigation.
        assertTrue(SettingsDump.keep("car_lanes_on", false))
        assertTrue(SettingsDump.keep("car_route_bar_on", true))
        assertTrue(SettingsDump.keep("car_speed_on", true))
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

    // ---- The drive's location: note ----

    private val allProviders = listOf("passive", "network", "fused", "gps")

    @Test fun aPhoneWithoutTheGrapheneOsKeysListsItsProviders() {
        val note = SettingsDump.locationNote(true, allProviders, listOf("passive", "gps", "fused"), false) { -1 }
        assertEquals("providers passive,gps,fused (off network); geocoder none", note)
    }

    @Test fun aRefusedGrapheneOsKeyKeepsTheProviders() {
        // GrapheneOS declares its keys without @Readable: its settings provider throws for an app.
        val note = SettingsDump.locationNote(true, allProviders, listOf("passive", "network", "gps"), true) {
            throw SecurityException("Settings key: <$it> is not readable")
        }
        assertEquals(
            "providers passive,network,gps (off fused); geocoder present; grapheneos network_location=unreadable " +
                "force_disable_supl=unreadable psds_server=unreadable geocoder=unreadable",
            note,
        )
    }

    @Test fun aReadableGrapheneOsChoiceIsNamed() {
        val values = mapOf("network_location" to 2, "force_disable_supl" to 1, "psds_server" to 0, "geocoder" to 9)
        val note = SettingsDump.locationNote(null, listOf("gps"), listOf("gps"), null) { values[it] ?: -1 }
        assertEquals("providers gps; grapheneos network_location=grapheneos_proxy force_disable_supl=off psds_server=grapheneos geocoder=9", note)
    }

    @Test fun theNoteIsNeverEmpty() {
        assertEquals("location off; providers none (off passive,network,fused,gps)", SettingsDump.locationNote(false, allProviders, emptyList(), null) { -1 })
        assertEquals("providers unknown", SettingsDump.locationNote(null, null, null, null) { -1 })
    }
}
