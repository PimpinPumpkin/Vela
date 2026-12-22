package app.vela.ui.map

import app.vela.core.data.OfflineAddressStore
import app.vela.core.data.PinTitle
import app.vela.core.model.Place

/**
 * The pin a tapped house-number label becomes (SPEC 5.5). We KNOW the number the user aimed at,
 * so it leads, and the reverse geocode gives only the street and town: a reverse geocode can snap
 * to a neighbor (tapped 1020, got 1040), which is exactly the "doesn't snap to the house number"
 * complaint. A business or landmark Google names at the spot is not the house: the pin stays an
 * address.
 */
internal object HouseNumberPin {
    private val LEADING_NUMBER = Regex("^\\s*\\d+\\S*\\s+")

    /** [immediate] (the tap's own pin, named [number]) filled from the reverse geocode [geo], with
     *  [tileStreet] the map's own road under the label. */
    fun of(immediate: Place, number: String, geo: Place?, tileStreet: String?): Place {
        if (geo == null) return immediate.copy(address = number)
        val geoAddress = geo.address
        // An address that does not start with the pin's name has no street: Google named a
        // landmark there and gave only its town ("Big Ben" / "London SW1A 2JR, UK"). The map's own
        // road is the street then, or the number stands alone.
        if (geoAddress != null && !geoAddress.startsWith(geo.name)) {
            return if (tileStreet.isNullOrBlank()) immediate.copy(address = number)
            else immediate.copy(name = "$number $tileStreet", address = "$number $tileStreet, $geoAddress")
        }
        val base = geoAddress ?: geo.name
        if (!base.any { it.isLetter() }) return immediate.copy(address = number)
        // Strip the house number the reverse geocode came with, then set the tapped one in the same
        // place: in front, or behind the street where it is written there ("Unter den Linden 77").
        val line = base.substringBefore(',').trim()
        val behind = PinTitle.numberBehind(line)
        val rest = if (behind) line.substringBeforeLast(' ').trim() + base.trim().removePrefix(line)
        else base.replaceFirst(LEADING_NUMBER, "")
        // Street veto (issue #231): the tapped number is authoritative, but the
        // STREET came from the reverse geocode, which snaps to the nearest
        // addressable point - around a corner that is routinely a different road,
        // composing "right number, wrong street". When the map's own road under
        // the label disagrees (normalized so Ave/Avenue line up), the tile street
        // wins and the geocode keeps only the locality tail.
        val street = rest.substringBefore(',').trim()
        val tail = rest.substringAfter(',', "").let { t -> if (t.isBlank()) "" else ",$t" }
        // Round two (issue #231, 2026-09-14): the veto only applies when the geocode
        // snapped to a DIFFERENT number. When the geocode answers with the tapped
        // number itself, its road is that address node's own street and wins; the
        // veto had been moving a side-street house onto the bigger road drawn
        // beside it.
        val geoNumber = if (behind) line.substringAfterLast(' ') else base.trim().takeWhile { !it.isWhitespace() }
        val sameNumber = geoNumber.equals(number.trim(), ignoreCase = true)
        val fixed = if (
            !sameNumber &&
            !tileStreet.isNullOrBlank() &&
            OfflineAddressStore.normalizeStreet(street) != OfflineAddressStore.normalizeStreet(tileStreet)
        ) "$tileStreet$tail" else rest
        val road = fixed.substringBefore(',').trim()
        val addr = if (behind) "$road $number" + fixed.trim().removePrefix(road) else "$number $fixed"
        return immediate.copy(name = addr.substringBefore(",").trim(), address = addr)
    }
}
