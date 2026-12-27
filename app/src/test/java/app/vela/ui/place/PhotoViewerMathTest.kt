package app.vela.ui.place

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The photo viewer's pan bounds and the sheet hand-off's corner radius. */
class PhotoViewerMathTest {
    private val box = Size(1000f, 2000f)

    @Test fun fitKeepsAspectInsideTheBox() {
        val fitted = fittedPhotoSize(Size(4000f, 3000f), box)
        assertEquals(1000f, fitted.width, 0.01f)
        assertEquals(750f, fitted.height, 0.01f)
    }

    @Test fun unknownImageSizeFallsBackToTheBox() {
        assertEquals(box, fittedPhotoSize(Size.Zero, box))
        assertEquals(box, fittedPhotoSize(Size(Float.NaN, Float.NaN), box))
    }

    @Test fun unzoomedPhotoCannotBeDraggedOffCentre() {
        val fitted = fittedPhotoSize(Size(4000f, 3000f), box)
        assertEquals(Offset.Zero, clampPhotoOffset(Offset(-400f, 300f), 1f, fitted, box))
    }

    @Test fun zoomedPanStopsAtThePhotoEdge() {
        val fitted = fittedPhotoSize(Size(4000f, 3000f), box)
        // 3x: the photo is 3000 px wide in a 1000 px box, so half of the 2000 px overhang is 1000 px a side; it is still
        // 2250 px tall in a 2000 px box, so only 125 px of vertical pan.
        val c = clampPhotoOffset(Offset(-5000f, 900f), 3f, fitted, box)
        assertEquals(-1000f, c.x, 0.01f)
        assertEquals(125f, c.y, 0.01f)
    }

    @Test fun pinchHoldsTheFingerPointStill() {
        // Zooming 2x about a point 100 px right of center moves the content 100 px left of where a center zoom would.
        val o = zoomAbout(Offset.Zero, Offset(100f, 0f), 2f, Offset.Zero)
        assertEquals(-100f, o.x, 0.01f)
        assertEquals(0f, o.y, 0.01f)
    }

    /** A page rides with its backdrop, credit and buttons, as bright as the share of it on screen. */
    @Test
    fun aPageIsAsBrightAsItsShareOnScreen() {
        assertEquals(1f, pageAlpha(pageShift(3, 3, 0f)), 0f)
        assertEquals(0.55f, pageAlpha(pageShift(4, 3, 0.55f)), 0.001f)
        assertEquals(0f, pageAlpha(pageShift(5, 3, 0f)), 0f)
    }

    @Test
    fun theBackdropReachesPastThePageForEveryShape() {
        val page = Size(720f, 1600f)
        for (photo in listOf(Size(1280f, 960f), Size(960f, 1280f), Size(4000f, 300f), Size(300f, 4000f))) {
            val k = backdropScale(photo, page)
            assertTrue("$photo", photo.width * k >= page.width && photo.height * k >= page.height)
        }
    }
}
