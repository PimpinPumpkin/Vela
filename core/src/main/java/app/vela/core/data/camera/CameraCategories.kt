package app.vela.core.data.camera

/** The category chips of the browse sheet, in display order; [key] is the list category (null = every camera). */
enum class CameraCategoryChip(val key: String?) {
    ALL(null), TRAFFIC("traffic"), CITY("city_street"), BEACH("beach_nature"), AIRPORT("airport"), RAIL("rail"), OTHER("other");

    /** True for the chips that list one non-traffic category worldwide. */
    val worldwide: Boolean get() = key != null && key != "traffic"
}

/** One row of a worldwide category list: the camera and its distance from the map center. */
data class CameraDistance(val camera: TrafficCamera, val km: Double)

/** The views that are no road, for the pins and for the chips of the browse list (SPEC 4.9c). */
object CameraCategories {
    /** Camera count per category name, over the whole list. */
    fun counts(ds: TrafficCameraDataset): Map<String, Int> {
        val n = IntArray(TrafficCameraDataset.CATEGORIES.size)
        for (i in 0 until ds.size) n[TrafficCameraDataset.CATEGORIES.indexOf(ds.category(i)).coerceAtLeast(0)]++
        return TrafficCameraDataset.CATEGORIES.indices.associate { TrafficCameraDataset.CATEGORIES[it] to n[it] }
    }

    /** Every camera of [category] that is [offered], nearest to the point first. Built off the main thread. */
    fun nearest(ds: TrafficCameraDataset, category: String, lat: Double, lng: Double, offered: (Int) -> Boolean = { true }): List<CameraDistance> {
        val hits = ArrayList<Pair<Int, Double>>()
        for (i in 0 until ds.size) if (ds.category(i) == category && offered(i)) hits.add(i to CameraBrowseModel.distanceKm(lat, lng, ds.lat(i), ds.lng(i)))
        hits.sortBy { it.second }
        return hits.map { CameraDistance(ds.camera(it.first), it.second) }
    }
}
