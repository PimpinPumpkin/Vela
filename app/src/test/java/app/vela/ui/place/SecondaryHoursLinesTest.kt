package app.vela.ui.place

import app.vela.core.model.Department
import org.junit.Assert.assertEquals
import org.junit.Test

/** Which department rows become card lines under the main hours status. */
class SecondaryHoursLinesTest {
    private fun d(name: String, status: String?) = Department(name, emptyList(), status, null)

    @Test fun keepsKnownLabelsInGoogleOrderAndDropsDepartments() {
        val out = SecondaryHoursLines.forCard(
            listOf(d("Pharmacy", "Open · Closes 9 PM"), d("Kitchen", "Open · Closes 8:30 PM"), d("Delivery", "Closed · Opens 5 PM")),
        )
        assertEquals(listOf("Kitchen", "Delivery"), out.map { it.name })
    }

    @Test fun dropsSetsClosedUntilALaterDayAndSetsWithoutStatus() {
        val out = SecondaryHoursLines.forCard(
            listOf(d("Brunch", "Closed · Opens 11 AM Sun"), d("Lunch", null), d("Dinner", "Closes soon · 5 PM · Opens 3 PM Tue")),
        )
        assertEquals(listOf("Dinner"), out.map { it.name })
    }

    @Test fun showsAtMostThree() {
        val sets = listOf("Kitchen", "Delivery", "Takeout", "Happy hours", "Brunch").map { d(it, "Open · Closes 9 PM") }
        assertEquals(3, SecondaryHoursLines.forCard(sets).size)
    }

    @Test fun noSetsMeansNoLines() {
        assertEquals(emptyList<Department>(), SecondaryHoursLines.forCard(emptyList()))
    }
}
