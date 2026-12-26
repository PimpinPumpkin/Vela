package app.vela.core.location

/**
 * What a search box entry that holds a plus code asks for. A full code ("84CWG7V5+XR") names a spot by
 * itself. A short code ("G7V5+XR") needs a place to count from: the map's center or the user when nothing
 * else is typed, the town typed after it ("G7V5+XR Davis") when there is one.
 */
sealed interface PlusCodeQuery {
    /** The spot the code names, the middle of its cell. */
    data class At(val lat: Double, val lng: Double) : PlusCodeQuery

    /** A short code with a town after it: the town is searched, then the code is placed next to it. */
    data class NearTown(val code: String, val town: String) : PlusCodeQuery

    companion object {
        /**
         * Null when [text] holds no plus code, or a bare short code with no reference ([refLat] and [refLng]
         * null) to count from: that entry is an ordinary search.
         */
        fun of(text: String, refLat: Double?, refLng: Double?): PlusCodeQuery? {
            val found = PlusCode.find(text) ?: return null
            if (PlusCode.isFull(found.code)) return PlusCode.decode(found.code)?.let { At(it.centerLat, it.centerLon) }
            if (!PlusCode.isShort(found.code)) return null
            if (found.rest.isNotBlank()) return NearTown(found.code, found.rest)
            if (refLat == null || refLng == null) return null
            return recover(found.code, refLat, refLng)
        }

        /** The short [query] placed next to [townLat], [townLng]; null when the code cannot be placed there. */
        fun placeNear(query: NearTown, townLat: Double, townLng: Double): At? = recover(query.code, townLat, townLng)

        private fun recover(shortCode: String, lat: Double, lng: Double): At? {
            val full = runCatching { PlusCode.recoverNearest(shortCode, lat, lng) }.getOrNull() ?: return null
            return PlusCode.decode(full)?.let { At(it.centerLat, it.centerLon) }
        }
    }
}
