package app.vela.ui.place

import app.vela.core.model.TransitStopTime
import org.junit.Assert.assertEquals
import org.junit.Test

class LinePageTest {
    @Test fun aRowSaysScheduledOnlyWithoutALiveTime() {
        val plain = TransitStopTime(name = "A", timeText = "8:34 AM")
        val late = plain.copy(scheduledText = "8:33 AM", delayMin = 1)
        assertEquals(CallStatus.SCHEDULED, callStatus(plain, past = false))
        assertEquals(CallStatus.LATE, callStatus(late, past = false))
        assertEquals(CallStatus.DEPARTED_LATE, callStatus(late, past = true))
        assertEquals(CallStatus.ON_TIME, callStatus(plain.copy(realtime = true), past = false))
    }

    @Test fun aDirectionInBracketsIsNotTheStopsName() {
        assertEquals("8th & K Station (NB)", shortStopName("8th & K Station (NB)"))
        assertEquals("Tsawwassen", shortStopName("Vancouver (Tsawwassen) Ferry Terminal"))
    }

    @Test fun onlyABarePlatformGetsTheWord() {
        assertEquals(true, platformNamesItself("Platform 2"))
        for (bare in listOf("2", "B", "Pos. 3")) assertEquals(false, platformNamesItself(bare))
    }
}
