package app.vela.core.search

import app.vela.core.model.Place

/** Only a normal, unfiltered search with one place has no list left to browse. */
object SingleResult {
    fun directHit(
        places: List<Place>,
        picking: Boolean = false,
        navigating: Boolean = false,
        alongRoute: Boolean = false,
        narrowedToView: Boolean = false,
        openNowFiltered: Boolean = false,
        hasOtherBranches: Boolean = false,
    ): Place? = if (picking || navigating || alongRoute || narrowedToView || openNowFiltered || hasOtherBranches) null
        else places.singleOrNull()
}
