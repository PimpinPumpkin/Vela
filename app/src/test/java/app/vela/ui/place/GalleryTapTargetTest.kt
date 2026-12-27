package app.vela.ui.place

import org.junit.Assert.assertEquals
import org.junit.Test

/** A tap in the photo viewer turns one page, and is held inside the gallery instead of being lost at either end. */
class GalleryTapTargetTest {
    @Test fun forwardAndBackStepOnePage() {
        assertEquals(3, galleryTapTarget(2, back = false, size = 6))
        assertEquals(1, galleryTapTarget(2, back = true, size = 6))
    }

    @Test fun tapOnTheLastPhotoStaysOnIt() {
        assertEquals(5, galleryTapTarget(5, back = false, size = 6))
    }

    @Test fun tapOnTheFirstPhotoStaysOnIt() {
        assertEquals(0, galleryTapTarget(0, back = true, size = 6))
    }

    @Test fun aTapInterruptingAScrollToTheEndStillLandsOnTheEnd() {
        // The pending target is the last page; the next forward tap used to give size (out of range) and was dropped.
        assertEquals(5, galleryTapTarget(5, back = false, size = 6))
        assertEquals(0, galleryTapTarget(-1, back = false, size = 6))
    }

    @Test fun singlePhotoStaysPut() {
        assertEquals(0, galleryTapTarget(0, back = false, size = 1))
        assertEquals(0, galleryTapTarget(0, back = true, size = 1))
    }
}
