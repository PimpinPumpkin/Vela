package app.vela.core.weather

import app.vela.core.model.LatLng
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WeatherFollowTest {
    private val davis = LatLng(38.54, -121.74)
    private val london = LatLng(51.51, -0.13)

    @Test
    fun aPlaceLeftLongAgoDoesNotDecideTheCard() {
        val follow = WeatherFollow<String>()
        follow.want(london) // failed there, its retry and queued calls are still about
        follow.want(davis)
        assertTrue(follow.superseded(london))
        assertFalse(follow.superseded(davis))
        assertTrue(follow.got(davis, "davis"))
        assertEquals("davis", follow.shownAt(davis))
        // An answer for the old place arriving now stays off the card.
        assertFalse(follow.got(london, "london"))
    }

    @Test
    fun theReadingComesBackWithItsTown() {
        val follow = WeatherFollow<String>()
        follow.want(davis)
        follow.got(davis, "davis")
        assertNull(follow.shownAt(london))
        assertEquals("davis", follow.shownAt(davis))
    }
}
