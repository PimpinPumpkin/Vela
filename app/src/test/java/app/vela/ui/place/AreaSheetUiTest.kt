package app.vela.ui.place

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.WbSunny
import app.vela.R
import app.vela.core.area.AreaDescription
import app.vela.core.area.AreaKind
import app.vela.core.area.AreaSheetData
import app.vela.core.area.WeatherIconKind
import app.vela.core.model.LatLng
import app.vela.core.model.Place
import app.vela.core.model.PlaceDetails
import app.vela.ui.Units
import app.vela.ui.map.mergedAreaDescription
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class AreaSheetUiTest {
    @Test fun tempFollowsUnitSetting() {
        Units.imperial.value = false
        assertEquals(20, areaTemp(20.0))
        assertEquals("C", areaTempUnit())
        Units.imperial.value = true
        assertEquals(68, areaTemp(20.0))
        assertEquals("F", areaTempUnit())
        Units.imperial.value = false
    }

    @Test fun linkUrlAcceptsOnlyHttpSchemes() {
        assertEquals("https://en.wikipedia.org/wiki/Davis,_California", areaLinkUrl("https://en.wikipedia.org/wiki/Davis,_California"))
        assertEquals("HTTPS://example.com/x", areaLinkUrl("HTTPS://example.com/x"))
        assertEquals("http://example.com/x", areaLinkUrl("http://example.com/x"))
        assertNull(areaLinkUrl("httpfoo://evil"))
        assertNull(areaLinkUrl("http:evil"))
        assertNull(areaLinkUrl("javascript:alert(1)"))
        assertNull(areaLinkUrl(null))
        assertNull(areaLinkUrl("  "))
    }

    @Test fun attractionCategoryHasNoStrayDotWithoutRating() {
        assertEquals("Museum", attractionCategoryText(null, "Museum"))
        assertEquals(" · Museum", attractionCategoryText(4.5, "Museum"))
        assertNull(attractionCategoryText(4.5, null))
        assertNull(attractionCategoryText(null, "   "))
    }

    @Test fun weatherIconsAreDistinctPerKind() {
        assertSame(Icons.Filled.WbSunny, weatherIcon(WeatherIconKind.SUNNY))
        val icons = WeatherIconKind.entries.map { weatherIcon(it) }
        for (i in icons.indices) for (j in icons.indices) {
            if (i != j) assertNotSame(icons[i], icons[j])
        }
    }

    @Test fun weatherKindFollowsCode() {
        assertEquals(WeatherIconKind.SUNNY, areaWeatherKind(0, 0))
        assertEquals(WeatherIconKind.PARTLY_CLOUDY, areaWeatherKind(2, null))
        assertEquals(WeatherIconKind.CLOUDY, areaWeatherKind(3, null))
        assertEquals(WeatherIconKind.CLOUDY, areaWeatherKind(45, null))
        assertEquals(WeatherIconKind.RAIN, areaWeatherKind(51, null))
        assertEquals(WeatherIconKind.RAIN, areaWeatherKind(61, null))
        assertEquals(WeatherIconKind.SNOW, areaWeatherKind(71, null))
        assertEquals(WeatherIconKind.RAIN, areaWeatherKind(95, null))
    }

    @Test fun conditionWordFollowsCode() {
        assertEquals(R.string.weather_sky_clear, areaConditionRes(0, 0, true))
        assertEquals(R.string.weather_sky_clear_night, areaConditionRes(0, 0, false))
        assertEquals(R.string.weather_sky_partly, areaConditionRes(2, null, true))
        assertEquals(R.string.weather_sky_rain, areaConditionRes(61, null, true))
        assertEquals(R.string.weather_sky_snow, areaConditionRes(71, null, true))
        assertEquals(R.string.weather_sky_thunder, areaConditionRes(95, null, true))
    }

    @Test fun lateSummaryCreatesSheetDescription() {
        val got = mergedAreaDescription(
            null,
            PlaceDetails(editorialSummary = "Davis is a city.", descriptionSourceLabel = "Wikipedia", descriptionSourceUrl = "https://en.wikipedia.org/wiki/Davis"),
        )
        assertEquals(AreaDescription("Davis is a city.", "Wikipedia", "https://en.wikipedia.org/wiki/Davis"), got)
    }

    @Test fun labelWithoutSummaryCreatesNothing() {
        assertNull(mergedAreaDescription(null, PlaceDetails(descriptionSourceLabel = "Wikipedia")))
        val old = AreaDescription("Davis is a city.")
        assertSame(old, mergedAreaDescription(old, PlaceDetails()))
    }

    @Test fun backfillKeepsTextAndFillsBlanks() {
        val got = mergedAreaDescription(
            AreaDescription("Davis is a city."),
            PlaceDetails(editorialSummary = "Other text.", descriptionSourceLabel = "Wikipedia", descriptionSourceUrl = "https://en.wikipedia.org/wiki/Davis"),
        )
        assertEquals(AreaDescription("Davis is a city.", "Wikipedia", "https://en.wikipedia.org/wiki/Davis"), got)
    }

    @Test fun aboutHiddenOnlyWhenRegionAndWeatherAbsent() {
        val bare = Place(id = "g:davis", name = "Davis", location = LatLng(38.5449, -121.7405), areaType = "locality")
        val data = AreaSheetData(place = bare, kind = AreaKind.CITY)
        // MapWeather.now defaults to null on a fresh test JVM: no region and no weather means no section.
        assertFalse(areaAboutVisible(bare, data))
        assertTrue(areaAboutVisible(bare, data.copy(regionLine = "Sacramento Valley, CA")))
    }
}
