package app.vela.ui.map

import org.junit.Assert.assertEquals
import org.junit.Test

class ResultCardLookTest {
    @Test fun chipSearchUsesTheDisplayName() = assertEquals("Parks", resultSheetTitle("Parks", "Parks"))

    @Test fun typedTextStaysAsTyped() = assertEquals("parks", resultSheetTitle(" parks ", null))

    @Test fun nameSearchKeepsTheTypedText() = assertEquals("safeway", resultSheetTitle("safeway", null))

    @Test fun emptyQueryStaysEmpty() = assertEquals("", resultSheetTitle("  ", "Parks"))
}

class ResultsScrollRestoreTest {
    @Test fun sameSearchRestores() = assertEquals(8 to 42, resultsScrollRestore("parks" to 3, 8, 42, "parks" to 3))

    @Test fun newEpochStartsAtTheTop() = assertEquals(0 to 0, resultsScrollRestore("parks" to 3, 8, 42, "parks" to 4))

    @Test fun otherQueryStartsAtTheTop() = assertEquals(0 to 0, resultsScrollRestore("parks" to 3, 8, 42, "coffee" to 3))

    @Test fun nothingSavedStartsAtTheTop() = assertEquals(0 to 0, resultsScrollRestore(null, 0, 0, "parks" to 1))
}

class ResultChipSetTest {
    @Test fun parksAndGasHaveNoPriceChip() {
        for (k in listOf("Parks", "parks", "Gas station", "gas", "Petrol station")) assertEquals(k, false, resultChipHasPrice(k))
    }

    @Test fun foodCoffeeParkingKeepPrice() {
        for (k in listOf("Restaurants", "coffee", "Parking", null, "")) assertEquals(k, true, resultChipHasPrice(k))
    }
}

class ResultStreetLineTest {
    private val addr = "303 Cedar Ave Unit 400, Davis, CA 95616, United States"

    @Test fun aCardWithoutPhotosShowsTheStreet() = assertEquals("303 Cedar Ave Unit 400", resultStreetLine(addr, false, false))

    @Test fun photosHideItAndAGasStationKeepsIt() {
        assertEquals(null, resultStreetLine(addr, false, true))
        assertEquals("303 Cedar Ave Unit 400", resultStreetLine(addr, true, true))
    }

    @Test fun noAddressNoLine() {
        assertEquals(null, resultStreetLine(null, false, false))
        assertEquals(null, resultStreetLine("  , Davis", false, false))
    }
}
