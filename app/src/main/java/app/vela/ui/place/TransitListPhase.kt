package app.vela.ui.place

/** What the transit list shows. The empty message is the answer of a fetch that ended; while one is out the list says it is loading. */
internal enum class TransitListPhase { LOADING, EMPTY, ROWS }

internal fun transitListPhase(loading: Boolean, rows: Int): TransitListPhase = when {
    loading -> TransitListPhase.LOADING
    rows == 0 -> TransitListPhase.EMPTY
    else -> TransitListPhase.ROWS
}

