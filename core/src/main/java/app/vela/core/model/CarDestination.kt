package app.vela.core.model

data class CarDestination(val kind: Kind, val place: SavedPlace) {
    enum class Kind { HOME, WORK, SAVED, RECENT }

    companion object {
        fun suggestions(
            home: SavedPlace?, work: SavedPlace?, saved: List<SavedPlace>, recents: List<SavedPlace>, limit: Int,
        ): List<CarDestination> = sequence {
            val seen = mutableSetOf<LatLng>()
            // Home and Work are separate choices even when they lead to the same door.
            for ((kind, place) in listOf(Kind.HOME to home, Kind.WORK to work)) {
                if (place != null) {
                    seen.add(place.location)
                    yield(CarDestination(kind, place))
                }
            }
            val stars = saved.asSequence()
            for (place in stars.filter { it.pinned } + stars.filterNot { it.pinned }) {
                if (place.name.isNotBlank() && seen.add(place.location)) yield(CarDestination(Kind.SAVED, place))
            }
            for (place in recents) {
                if (place.name.isNotBlank() && seen.add(place.location)) yield(CarDestination(Kind.RECENT, place))
            }
        }.take(limit).toList()
    }
}
