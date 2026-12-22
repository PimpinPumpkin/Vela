package app.vela.ui.timeline

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The Places and Cities tabs show the loading state while the clusters are null, and the "no places" note only for a loaded empty list. */
class PlacesLoadingTest {
    @Test fun nullIsStillLoading() = assertTrue(placesLoading(null))

    @Test fun loadedEmptyIsNotLoading() = assertFalse(placesLoading(emptyList<Int>()))

    @Test fun loadedListIsNotLoading() = assertFalse(placesLoading(listOf(1, 2)))
}
