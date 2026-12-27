package app.vela.core.area

import app.vela.core.model.Place

/**
 * When the open place needs its area sheet loaded, whatever way it was opened (suggestion row, results list, map label, recent,
 * saved place, deep link, restore). One decision for every path: a path that sets the selection without calling the load, or
 * that learns the place's type later (a suggestion row has none until the search or details reply names it), still gets its sheet.
 */
object AreaOpenPolicy {
    enum class Step {
        /** Nothing to do: no place, the sheet already belongs to it, or it is not an area. */
        NONE,
        /** The place is an area and its sheet is not loaded for it yet. */
        LOAD,
        /** An untyped place Google gave no type: ask its travel destination whether it is a city ([AreaSheetRepository.untypedCityType]). */
        TRAVEL_PRECHECK,
    }

    fun step(selected: Place?, loadedFor: String?, detailsLoading: Boolean, prechecked: String?): Step = when {
        selected == null || loadedFor == selected.id -> Step.NONE
        AreaClassifier.isArea(selected) -> Step.LOAD
        // Only once the type has had its chance to arrive with the details, and once per place.
        !detailsLoading && prechecked != selected.id && isUntypedCandidate(selected) -> Step.TRAVEL_PRECHECK
        else -> Step.NONE
    }

    /**
     * A place with no type token, no category, no hours and no rating whose name looks like a place name (Turin, Kuala Lumpur, Taipei:
     * big cities whose search reply carries no type). A street address, a dropped pin and any business never qualify.
     */
    fun isUntypedCandidate(p: Place): Boolean =
        p.areaType.isNullOrBlank() && p.category.isNullOrBlank() && p.hours.isEmpty() && p.rating == null &&
            p.name.isNotBlank() && !p.id.startsWith("pin:") &&
            p.name.none { it.isDigit() } && p.address?.any { it.isDigit() } != true &&
            p.name.trim().split(' ').size <= 4 && !AreaClassifier.hasBusinessEvidence(p)

    /** The type a promoted untyped city is given: what Google calls a city, so the whole city sheet follows. */
    const val CITY_TYPE = "locality"
}
