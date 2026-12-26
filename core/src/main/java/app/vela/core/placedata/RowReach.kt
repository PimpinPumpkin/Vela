package app.vela.core.placedata

import app.vela.core.model.LatLng
import app.vela.core.model.Place
import app.vela.core.model.distanceTo

/**
 * How far from a row's own position anything may be that supplies its fields or stands in for it. A name search ignores
 * where the place is: "Nopa" asked beside a San Francisco restaurant also lists a village of that name on another continent,
 * and a row that took the village's identity (or a far match's rating and photos) showed one place wearing another's data.
 * Every match a row or a place page accepts is within [MAX_M] of the row (SPEC 5.9).
 */
object RowReach {
    /** About one kilometer: an open-data point can sit hundreds of meters off its store, never a district away. */
    const val MAX_M = 1000.0

    fun within(row: LatLng, other: LatLng): Boolean = row.distanceTo(other) <= MAX_M

    /** True when an entry kept for [kept] may answer a lookup at [asked]; an entry or a lookup with no position is not refused. */
    fun holds(kept: LatLng?, asked: LatLng?): Boolean = kept == null || asked == null || within(kept, asked)

    /** The [hits] that lie within [MAX_M] of [row]. */
    fun near(hits: List<Place>, row: LatLng): List<Place> = hits.filter { within(row, it.location) }
}
