package app.vela.ui.place

import app.vela.core.model.PlaceList
import org.junit.Assert.assertEquals
import org.junit.Test

class SaveSheetOrderTest {
    private fun list(id: String) = PlaceList(id = id, name = id)

    @Test fun theDefaultListsComeFirstInTheirOwnOrder() {
        val shown = saveSheetOrder(listOf("mine", PlaceList.TRAVEL_PLANS, "other", PlaceList.FAVORITES).map(::list))
        assertEquals(listOf(PlaceList.FAVORITES, PlaceList.TRAVEL_PLANS, "mine", "other"), shown.map { it.id })
    }

    @Test fun withoutThemTheListsKeepTheirOrder() {
        assertEquals(listOf("b", "a"), saveSheetOrder(listOf("b", "a").map(::list)).map { it.id })
    }
}
