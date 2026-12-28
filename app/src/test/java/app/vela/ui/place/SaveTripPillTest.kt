package app.vela.ui.place

import org.junit.Assert.assertEquals
import org.junit.Test

class SaveTripPillTest {
    @Test fun idleWhenNothingSavedAndNothingRunning() = assertEquals(SaveTripPill.IDLE, saveTripPill(tripSaved = false, saving = false))
    @Test fun savingWhileTheBundleDownloads() = assertEquals(SaveTripPill.SAVING, saveTripPill(tripSaved = false, saving = true))
    @Test fun savedOnceComplete() = assertEquals(SaveTripPill.SAVED, saveTripPill(tripSaved = true, saving = false))
    @Test fun aRunningResaveBeatsTheOldSavedFlag() = assertEquals(SaveTripPill.SAVING, saveTripPill(tripSaved = true, saving = true))
}
