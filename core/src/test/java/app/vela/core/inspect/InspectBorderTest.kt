package app.vela.core.inspect

import app.vela.core.safety.SafetyFetcher
import app.vela.core.safety.SafetyHttp
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** A source whose coverage box crosses a border is asked only for places inside its own country (city centers, no network). */
class InspectBorderTest {
    private val fsa = UkFsaSource(SafetyFetcher(SafetyHttp { _, _, _ -> null }))
    private val nvwa = NvwaSource(InspectionHttp { null })
    private val fasfc = FasfcSource(InspectionHttp { null })

    private fun FoodInspectionSource.at(p: Pair<Double, Double>) = covers(p.first, p.second, null)

    private val dublin = 53.3498 to -6.2603
    private val cork = 51.8985 to -8.4756
    private val belfast = 54.5973 to -5.9301
    private val london = 51.5074 to -0.1278
    private val antwerp = 51.2194 to 4.4025
    private val brussels = 50.8503 to 4.3517
    private val ghent = 51.0543 to 3.7174
    private val leuven = 50.8798 to 4.7005
    private val maastricht = 50.8514 to 5.6910
    private val amsterdam = 52.3676 to 4.9041
    private val eindhoven = 51.4416 to 5.4697

    @Test fun fsaSkipsTheRepublicOfIreland() {
        assertFalse(fsa.at(dublin)); assertFalse(fsa.at(cork))
        assertTrue(fsa.at(belfast)); assertTrue(fsa.at(london))
    }

    @Test fun nvwaSkipsBelgium() {
        for (p in listOf(antwerp, brussels, ghent, leuven)) assertFalse(nvwa.at(p))
        for (p in listOf(maastricht, amsterdam, eindhoven)) assertTrue(nvwa.at(p))
    }

    @Test fun fasfcSkipsTheNetherlands() {
        for (p in listOf(antwerp, brussels, ghent, leuven)) assertTrue(fasfc.at(p))
        for (p in listOf(maastricht, eindhoven)) assertFalse(fasfc.at(p))
    }
}
