package app.vela.core.nav

/** What the basemap's tiles say of one numbered road: its number as they write it, and the tags that name its system and class. */
data class RoadTags(val ref: String, val network: String?, val cls: String?, val routeNetwork: String?)

/** The numbered roads of a drive by number, collected from the tiles as they load, for the turn card's signs. [known]: an earlier [snapshot]. */
class RoadTagTable(known: Map<String, RoadTags> = emptyMap()) {
    private val byKey = LinkedHashMap(known)
    val size: Int get() = byKey.size

    /** Adds a road; the first one seen with a number stays. A `ref` of several numbers is a road of each. */
    fun add(ref: String?, network: String?, cls: String?, routeNetwork: String?) {
        if (ref.isNullOrBlank() || network.isNullOrBlank() && cls.isNullOrBlank() && routeNetwork.isNullOrBlank()) return
        for (one in ref.split(';')) {
            val k = key(one)
            if (k.any { it.isDigit() } && k !in byKey) byKey[k] = RoadTags(one.trim(), network, cls, routeNetwork)
        }
    }

    fun snapshot(): Map<String, RoadTags> = HashMap(byKey)

    companion object {
        private val DIRECTION = Regex("\\s+(?:[NSEW]|NORTH|SOUTH|EAST|WEST)$", RegexOption.IGNORE_CASE)

        /** One number however it is written: "A 1", "A1" and "a-1" are one. */
        private fun key(ref: String) = ref.uppercase().filter { it.isLetterOrDigit() }

        /** The road a sign's [label] names ("M25", "A1 N", "201"). A label or a tile that leaves the letters out matches by the number alone,
         *  when just one road has it. */
        fun find(roads: Map<String, RoadTags>, label: String): RoadTags? {
            val k = key(label.trim().replace(DIRECTION, ""))
            roads[k]?.let { return it }
            val number = k.dropWhile { !it.isDigit() }
            if (number.isEmpty()) return null
            val bare = number == k
            return roads.entries.filter { (o, _) -> o.dropWhile { !it.isDigit() } == number && (bare || o == number) }.map { it.value }.singleOrNull()
        }
    }
}
