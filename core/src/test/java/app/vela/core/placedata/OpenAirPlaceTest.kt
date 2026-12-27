package app.vela.core.placedata

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OpenAirPlaceTest {
    @Test fun openAirSpacesHideTheHoursRow() {
        for (c in listOf("Beach", "Park", "National park", "Mountain peak", "Scenic viewpoint", "Town square", "Plaza", "Neighborhood", "Hiking area", "Lake", "Waterfall", "Nature reserve"))
            assertTrue(c, OpenAirPlace.isOpenAir(c))
    }

    @Test fun businessesKeepHoursNotListed() {
        for (c in listOf(null, "", "Restaurant", "Hotel", "Beach resort", "Beach club", "Amusement park", "Parking lot", "Car park", "Museum", "Skyscraper", "Bar", "Tourist attraction", "Trailer park"))
            assertFalse(c.toString(), OpenAirPlace.isOpenAir(c))
    }
}
