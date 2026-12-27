package app.vela.core.area

import app.vela.core.model.LatLng

/**
 * The search text for an area's monthly weather. A bare name ("Paris") asks for the famous city of that name; a label stub or a small
 * town of the same name carries what the app knows of where it is: its city, region and country (from its address, else the country
 * at its point), so the table is its own.
 */
object ClimateQuery {
    fun text(name: String, address: String?, location: LatLng?): String =
        TravelWhenToVisit.qualifiedName(name, address, location) + " weather by month"
}
