package app.vela.ui.map

import app.vela.core.area.AreaDescription
import app.vela.core.model.PlaceDetails
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Area blurb loss (review A1 follow-up): whichever reply lands first, the
 *  sheet ends up with the description. Both arrival orders run through
 *  mergedAreaDescription: details-first is folded by loadAreaSheet at publish,
 *  sheet-first is folded by backfillAreaDescription. */
class AreaBlurbA1Test {
    private val details = PlaceDetails(
        editorialSummary = "Davis is a city in California.",
        descriptionSourceLabel = "Wikipedia",
        descriptionSourceUrl = "https://en.wikipedia.org/wiki/Davis,_California",
    )

    @Test fun detailsFirstSheetPublishKeepsTheBlurb() {
        // The details beat the sheet load: loadAreaSheet publishes data with no
        // description, and must fold the already-received blurb in.
        val merged = mergedAreaDescription(null, details)
        assertEquals("Davis is a city in California.", merged!!.text)
        assertEquals("Wikipedia", merged.sourceLabel)
    }

    @Test fun sheetFirstBackfillKeepsSheetTextAndFillsSources() {
        // The sheet beat the details: the backfill must keep the sheet's text
        // and only fill the sources the sheet lacks.
        val sheet = AreaDescription("Sheet blurb.")
        val merged = mergedAreaDescription(sheet, details)
        assertEquals("Sheet blurb.", merged!!.text)
        assertEquals("Wikipedia", merged.sourceLabel)
        assertEquals("https://en.wikipedia.org/wiki/Davis,_California", merged.sourceUrl)
    }

    @Test fun noBlurbEitherSideStaysNull() {
        assertNull(mergedAreaDescription(null, PlaceDetails()))
        val sheet = AreaDescription("Sheet blurb.")
        assertEquals(sheet, mergedAreaDescription(sheet, PlaceDetails()))
    }
}
