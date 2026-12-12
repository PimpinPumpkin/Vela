package app.vela.ui.place

import org.junit.Assert.assertEquals
import org.junit.Test

class PlacePhotoTest {
    @Test
    fun stripTileAsksForItsOwnWidth() {
        // The strip's 152 dp tile on a 2.75x screen: 543 px, about a third of the pixels of 1024 by 768.
        assertEquals(543, photoWidthPx(152f, 2.75f))
        assertEquals(395, photoWidthPx(152f, 2f))
        // Never more than the 1024 the gallery reply carries, never a thumbnail too small to crop.
        assertEquals(1024, photoWidthPx(400f, 3.5f))
        assertEquals(200, photoWidthPx(40f, 1f))
    }

    @Test
    fun widthReplacesTheSizeSuffix() {
        val gallery = "https://lh3.googleusercontent.com/gps-cs-s/AB12cd=w1024-h768"
        assertEquals("https://lh3.googleusercontent.com/gps-cs-s/AB12cd=w543", gallery.atWidth(543))
        val hero = "https://lh3.googleusercontent.com/p/AF1Qip=w500-h350-k-no"
        assertEquals("https://lh3.googleusercontent.com/p/AF1Qip=w543", hero.atWidth(543))
    }

    @Test
    fun aFailedPhotoIsAskedTwiceMore() {
        assertEquals(2, PHOTO_RETRY_MS.size)
        assertEquals(listOf(4_000L, 12_000L), PHOTO_RETRY_MS.toList())
    }
}
