package app.vela.service

import app.vela.service.NavServiceMode.ARRIVED
import app.vela.service.NavServiceMode.CAR
import app.vela.service.NavServiceMode.DRIVE
import app.vela.service.NavServiceMode.OFF
import org.junit.Assert.assertEquals
import org.junit.Test

class NavServiceModeTest {
    /** One step of the service: the car screen up or not, and the drive's state. */
    private data class Step(val car: Boolean, val navigating: Boolean = false, val arrived: Boolean = false)

    private fun run(vararg steps: Step, from: NavServiceMode = OFF): List<NavServiceMode> {
        var mode = from
        return steps.map { s -> NavServiceMode.next(mode, s.car, s.navigating, s.arrived).also { mode = it } }
    }

    @Test
    fun carWithNoDriveHoldsTheCarCard() {
        assertEquals(CAR, NavServiceMode.next(OFF, car = true, navigating = false, arrived = false))
        assertEquals(OFF, NavServiceMode.next(OFF, car = false, navigating = false, arrived = false))
    }

    @Test
    fun aDriveSwapsTheCarCardAndItsEndSwapsItBack() {
        // Connect, start a drive, end it with End, disconnect.
        assertEquals(
            listOf(CAR, DRIVE, DRIVE, CAR, OFF),
            run(Step(true), Step(true, navigating = true), Step(true, navigating = true), Step(true), Step(false)),
        )
    }

    @Test
    fun anArrivalWithTheCarUpGoesBackToTheCarCard() {
        assertEquals(
            listOf(CAR, DRIVE, CAR, CAR, OFF),
            run(Step(true), Step(true, navigating = true), Step(true, arrived = true), Step(true), Step(false)),
        )
    }

    @Test
    fun theCarGoingAfterAnArrivalDoesNotBringTheArrivalCardBack() {
        // Arrived with the car up, Done never tapped, then the car disconnects.
        assertEquals(listOf(DRIVE, CAR, OFF), run(Step(true, navigating = true), Step(true, arrived = true), Step(false, arrived = true)))
    }

    @Test
    fun anArrivalWithNoCarLeavesTheArrivalCard() {
        assertEquals(listOf(DRIVE, ARRIVED), run(Step(false, navigating = true), Step(false, arrived = true)))
        // A service started on an arrived drive with no car: as before, the arrival card.
        assertEquals(ARRIVED, NavServiceMode.next(OFF, car = false, navigating = false, arrived = true))
    }

    @Test
    fun theCarGoingMidDriveKeepsTheDrive() {
        assertEquals(
            listOf(CAR, DRIVE, DRIVE, ARRIVED),
            run(Step(true), Step(true, navigating = true), Step(false, navigating = true), Step(false, arrived = true)),
        )
    }

    @Test
    fun aCarConnectingMidDriveKeepsTheDriveCard() {
        assertEquals(listOf(DRIVE, DRIVE, CAR), run(Step(false, navigating = true), Step(true, navigating = true), Step(true)))
    }

    @Test
    fun aPhoneDriveWithNoCarEndsTheServiceAsBefore() {
        assertEquals(listOf(DRIVE, OFF), run(Step(false, navigating = true), Step(false)))
    }
}
