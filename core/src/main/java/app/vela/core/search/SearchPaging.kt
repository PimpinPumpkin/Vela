package app.vela.core.search

/**
 * A search for a NAME shows its first page of results; the next two are asked only when the list is
 * scrolled near its end. A kind of place or a chain still gets all three at once, for a map full of pins.
 */
object SearchPaging {
    const val LATER_PAGES = 2

    /** Whether the last row in view is within about a screen ([inView] rows) of the list's end. */
    fun nearEnd(lastInView: Int, total: Int, inView: Int): Boolean = total > 0 && lastInView >= total - 1 - inView.coerceAtLeast(1)
}
