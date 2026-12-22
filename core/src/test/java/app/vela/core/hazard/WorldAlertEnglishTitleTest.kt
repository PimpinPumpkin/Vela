package app.vela.core.hazard

import org.junit.Assert.assertEquals
import org.junit.Test

class WorldAlertEnglishTitleTest {
    @Test fun moderateLevelWithExtremeEventDropsLevel() {
        assertEquals("Extreme Temperature Warning", WorldAlertEnglish.title("Moderate", "Extreme Temperature"))
    }

    @Test fun moderateLevelWithSevereEventDropsLevel() {
        assertEquals("Severe Thunderstorm Warning", WorldAlertEnglish.title("Moderate", "Severe Thunderstorm"))
    }

    @Test fun severeLevelWithMinorEventDropsLevel() {
        assertEquals("Minor Flood Warning", WorldAlertEnglish.title("Severe", "Minor Flood"))
    }

    @Test fun severeLevelWithModerateEventDropsLevel() {
        assertEquals("Moderate Rain Warning", WorldAlertEnglish.title("Severe", "Moderate Rain"))
    }

    @Test fun normalTitlesKeepLevel() {
        assertEquals("Moderate Wind Warning", WorldAlertEnglish.title("Moderate", "Wind"))
        assertEquals("Moderate Snow Ice Warning", WorldAlertEnglish.title("Moderate", "Snow Ice"))
        assertEquals("Severe Heat Wave Warning", WorldAlertEnglish.title("Severe", "Heat Wave"))
    }

    @Test fun weatherLevelStillGivesWeatherWarning() {
        assertEquals("Weather Warning", WorldAlertEnglish.title("Weather", "Wind"))
        assertEquals("Weather Warning", WorldAlertEnglish.title("Weather", "Extreme Temperature"))
    }
}
