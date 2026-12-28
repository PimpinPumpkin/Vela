package app.vela.core.incident

import app.vela.core.model.LatLng
import app.vela.core.nav.RouteProjection

/** An incident's stretch of the route, in meters from its start. */
class IncidentAhead(val incident: RoadIncident, val fromM: Double, val toM: Double) {
    companion object {
        /** How far an incident's own point may sit from the line and still be placed by it. */
        private const val ON_ROUTE_M = 100.0

        /** Where each of [incidents] lies on [line], in the order they are driven past. */
        fun along(line: List<LatLng>, incidents: List<RoadIncident>): List<IncidentAhead> {
            if (line.size < 2 || incidents.isEmpty()) return emptyList()
            val cum = RouteProjection.cumulative(line)
            return incidents.mapNotNull { inc ->
                val ends = listOfNotNull(inc.line.firstOrNull(), inc.point, inc.line.lastOrNull())
                // A long stretch that crosses the route can have no point of its own near it: its sign places it then.
                val at = ends.mapNotNull { RouteProjection.alongMeters(line, cum, it, ON_ROUTE_M) }
                    .ifEmpty { listOfNotNull(RouteProjection.alongMeters(line, cum, inc.point, Double.MAX_VALUE)) }
                if (at.isEmpty()) null else IncidentAhead(inc, at.min(), at.max())
            }.sortedBy { it.fromM }
        }

        /** The first of [along] not driven past at [traveledM]. */
        fun next(along: List<IncidentAhead>, traveledM: Double): IncidentAhead? = along.firstOrNull { it.toM >= traveledM }
    }
}
