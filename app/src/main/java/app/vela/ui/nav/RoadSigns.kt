package app.vela.ui.nav

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.vela.core.data.DrivingConvention
import app.vela.core.nav.RoadTagTable
import app.vela.core.nav.RoadTags
import app.vela.core.nav.ShieldType
import app.vela.core.nav.parseRouteRef
import app.vela.ui.map.RoadBadges

/**
 * The signs of a drive's roads outside the US systems. A step says only "M25", "A1" or "1"; the map's tiles say that these are a British
 * motorway, a primary road and the Trans-Canada, so the turn card draws the badge the map draws ([RoadBadges]). The map writes [roads] and
 * [country] as the drive goes on.
 */
internal object RoadSigns {
    /** The numbered roads on the tiles so far, and the country the car is in. */
    class Seen(val roads: Map<String, RoadTags> = emptyMap(), val country: String = DrivingConvention.UNKNOWN)
    var seen by mutableStateOf(Seen())

    /** The badge of the road a sign's [label] names, or null when its number alone has to do. */
    fun badge(label: String, seen: Seen = this.seen): RoadBadges.Badge? {
        val ref = parseRouteRef(label)
        if (ref.type == ShieldType.INTERSTATE || ref.type == ShieldType.US_ROUTE || seen.country == "US" || seen.country == DrivingConvention.UNKNOWN) return null
        RoadTagTable.find(seen.roads, label)?.let { r -> return RoadBadges.of(seen.country, r.network, r.cls, r.routeNetwork, r.ref, drive = true) }
        // The letter alone names a motorway there. An "A1" is a green or a white sign, so without its tags it stays plain.
        return if (seen.country in MOTORWAY_BY_LETTER && MOTORWAY.matches(label.trim())) RoadBadges.of(seen.country, null, "motorway", null, label.trim()) else null
    }

    private val MOTORWAY_BY_LETTER = setOf("GB", "IE", "IM")
    private val MOTORWAY = Regex("M\\d{1,3}")
}
