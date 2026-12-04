package app.vela.car

import androidx.car.app.model.Action
import androidx.car.app.model.ActionStrip
import androidx.car.app.model.CarColor
import androidx.car.app.model.CarIcon
import androidx.car.app.model.ItemList
import androidx.car.app.model.Row
import androidx.car.app.navigation.model.NavigationTemplate
import org.junit.Assert.assertEquals
import org.junit.Test

/** The drive screen's strip with a faster-route offer: the offer, the voice button and End, which
 *  the car library's navigation limits take (#927). */
class DriveStripTest {
    @Test fun `an offer, the voice button and End fit the drive strip`() {
        val strip = ActionStrip.Builder()
            .addAction(Action.Builder().setTitle("Faster 3 min").setOnClickListener {}.build())
            .addAction(Action.Builder().setIcon(CarIcon.ALERT).setOnClickListener {}.build())
            .addAction(
                Action.Builder().setIcon(CarIcon.ERROR).setFlags(Action.FLAG_PRIMARY)
                    .setBackgroundColor(CarColor.RED).setOnClickListener {}.build(),
            )
            .build()
        NavigationTemplate.Builder().setActionStrip(strip).build()
    }

    @Test(expected = IllegalArgumentException::class)
    fun `a fifth action is refused, so the limits are really checked here`() {
        val strip = ActionStrip.Builder().apply {
            repeat(5) { addAction(Action.Builder().setIcon(CarIcon.ALERT).setOnClickListener {}.build()) }
        }.build()
        NavigationTemplate.Builder().setActionStrip(strip).build()
    }

    @Test fun `overview fits the turn list beside an offer and preview keeps the drive controls and Back`() {
        fun icon() = Action.Builder().setIcon(CarIcon.ALERT).setOnClickListener {}.build()
        val offer = Action.Builder().setTitle("Faster 3 min").setOnClickListener {}.build()
        val voice = icon()
        val end = Action.Builder().setIcon(CarIcon.ERROR).setFlags(Action.FLAG_PRIMARY)
            .setBackgroundColor(CarColor.RED).setOnClickListener {}.build()
        val drive = ActionStrip.Builder().addAction(offer).addAction(voice).addAction(end)
        val map = ActionStrip.Builder().addAction(icon()).addAction(icon()).build()
        val rows = ItemList.Builder().addItem(Row.Builder().setTitle("1. Turn left").setOnClickListener {}.build()).build()
        val preview = upcomingTurnsTemplate("Upcoming turns", rows, drive.build(), map)
        val open = Action.Builder().setTitle("Turns").setIcon(CarIcon.ALERT).setOnClickListener {}.build()
        val overview = NavigationTemplate.Builder().setActionStrip(drive.addAction(open).build()).setMapActionStrip(map).build()
        assertEquals(listOf(offer, voice, end, open), overview.actionStrip!!.actions)
        assertEquals(listOf(offer, voice, end), preview.actionStrip!!.actions)
        assertEquals(overview.mapActionStrip, preview.mapController!!.mapActionStrip)
        assertEquals(Action.BACK, preview.header!!.startHeaderAction)
        assertEquals(rows, preview.itemList)
    }
}
