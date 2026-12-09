package app.vela.car

import app.vela.car.screen.ActiveNavCarScreen
import org.junit.Assert.assertEquals
import org.junit.Test

/** The car's arrival card names the destination as the phone's card does. */
class ArrivalCardTest {
    @Test fun nameThenAddress() {
        assertEquals(listOf("Davis Food Co-op", "620 G St, Davis, CA 95616"), ActiveNavCarScreen.arrivalLines("Davis Food Co-op", "620 G St, Davis, CA 95616"))
    }

    @Test fun anAddressThatIsTheNameIsNotSaidTwice() {
        assertEquals(listOf("1451 W Covell Blvd"), ActiveNavCarScreen.arrivalLines("1451 W Covell Blvd", "1451 w covell blvd"))
    }

    @Test fun blanksAreLeftOut() {
        assertEquals(listOf("620 G St"), ActiveNavCarScreen.arrivalLines("", "620 G St"))
        assertEquals(emptyList<String>(), ActiveNavCarScreen.arrivalLines(" ", ""))
    }
}
