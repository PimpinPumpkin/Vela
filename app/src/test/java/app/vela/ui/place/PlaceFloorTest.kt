package app.vela.ui.place

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PlaceFloorTest {
    @Test fun aFloorPartIsSplitOutOfTheAddress() {
        val s = PlaceFloor.split("1451 W Covell Blvd, Floor 2, Davis, CA 95616")!!
        assertEquals("2", s.floor)
        assertEquals("1451 W Covell Blvd, Davis, CA 95616", s.address)
    }

    @Test fun levelAndOrdinalFormsCount() {
        assertEquals("3", PlaceFloor.split("100 Main St, Level 3, Davis, CA")!!.floor)
        assertEquals("1", PlaceFloor.split("100 Main St, 1st floor, Davis, CA")!!.floor)
        assertEquals("G1", PlaceFloor.split("100 Main St, Fl G1, Davis, CA")!!.floor)
    }

    @Test fun anAddressWithoutAFloorGivesNothing() {
        assertNull(PlaceFloor.split("7007 14 St SW, Davis, CA 95616"))
        assertNull(PlaceFloor.split("Floor 2"))
        assertNull(PlaceFloor.split(null))
        assertNull(PlaceFloor.split("100 Floor Mill Rd, Davis, CA"))
    }
}
