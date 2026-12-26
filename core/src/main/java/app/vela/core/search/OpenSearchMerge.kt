package app.vela.core.search

import app.vela.core.model.Place
import app.vela.core.model.distanceTo
import app.vela.core.util.PlaceNames

/**
 * The list a search shows without Google, or while Google refuses search (SPEC 5.6, Use Vela
 * without Google): the open search's hits (Photon, in Photon's order) beside Vela's own places
 * (the place packs and the places archive, in `OfflineRank` order).
 *
 * Photon weighs a place's importance against its distance from the user, so its first hit for
 * "Berlin" typed anywhere in Germany is the city. Vela's own places hold every place near the view
 * whose name or address carries the typed word ("Air Berlin Technik", a shop on a "Berliner
 * Straße"), and with them first the city was off the list.
 */
object OpenSearchMerge {
    /** Two rows this close with the same name are one place seen by both sources. */
    const val SAME_PLACE_M = 120.0

    /**
     * [open] and [own] as one list for a name [query], close in. With [nameLeads] on: Photon's
     * first hit and its other hits named as typed, in Photon's order; then Vela's own places named
     * as typed; then Vela's other places; then Photon's other hits. A Photon row that Vela's own
     * data also has takes Vela's row, which carries more (hours, phone, website), in Photon's
     * place. With [nameLeads] off, the order before: Vela's own places, then the open rows that
     * are not one of them.
     */
    fun close(query: String, open: List<Place>, own: List<Place>, nameLeads: Boolean): List<Place> {
        if (!nameLeads) return own + open.filterNot { p -> own.any { o -> o.name.equals(p.name, ignoreCase = true) && near(o, p) } }
        val q = PlaceNames.normalized(query)
        fun named(p: Place) = q.isNotEmpty() && PlaceNames.normalized(p.name) == q
        val ownKeys = own.map { PlaceNames.normalized(it.name) }
        val taken = BooleanArray(own.size)
        // The own row that is the same place as [p], once.
        fun ownCopy(p: Place): Place? {
            val key = PlaceNames.normalized(p.name)
            val i = own.indices.firstOrNull { !taken[it] && ownKeys[it] == key && near(own[it], p) } ?: return null
            taken[i] = true
            return own[i]
        }
        val lead = ArrayList<Place>()
        val rest = ArrayList<Place>()
        open.forEachIndexed { i, p -> if (i == 0 || named(p)) lead += (ownCopy(p) ?: p) else rest += p }
        val ownNamed = own.indices.filter { !taken[it] && named(own[it]) }.onEach { taken[it] = true }.map { own[it] }
        val ownOther = own.indices.filter { !taken[it] }.map { own[it] }
        val openOther = rest.filterNot { p -> own.any { o -> PlaceNames.normalized(o.name) == PlaceNames.normalized(p.name) && near(o, p) } }
        return (lead + ownNamed + ownOther + openOther).distinctBy { it.id }
    }

    private fun near(a: Place, b: Place) = a.location.distanceTo(b.location) < SAME_PLACE_M
}
