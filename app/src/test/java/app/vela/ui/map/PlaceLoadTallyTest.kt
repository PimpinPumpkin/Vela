package app.vela.ui.map

import org.junit.Assert.assertEquals
import org.junit.Test

class PlaceLoadTallyTest {
    @Test fun kindsThatGrewAreListedBiggestFirst() {
        val before = mapOf("search" to 10, "images" to 4, "reviews" to 2)
        val after = mapOf("search" to 14, "images" to 4, "reviews" to 3, "page resources" to 31)
        assertEquals(" [page resources 31, search 4, reviews 1]", PlaceLoadTally.kindsSuffix(before, after))
    }

    @Test fun nothingGrewIsEmpty() {
        assertEquals("", PlaceLoadTally.kindsSuffix(mapOf("search" to 3), mapOf("search" to 3)))
        assertEquals("", PlaceLoadTally.kindsSuffix(emptyMap(), emptyMap()))
    }

    @Test fun onlyTheTopKindsAreKept() {
        val after = (1..10).associate { "k$it" to it }
        assertEquals(" [k10 10, k9 9]", PlaceLoadTally.kindsSuffix(emptyMap(), after, top = 2))
    }
}
