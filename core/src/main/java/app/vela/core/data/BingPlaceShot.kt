package app.vela.core.data

import app.vela.core.model.LatLng
import app.vela.core.model.bearingTo
import app.vela.core.model.distanceTo
import okhttp3.OkHttpClient

/**
 * Bing's small picture of a place, for the window above the place card (SPEC 10.7): the nearest
 * picture, looking at the place, as a 90 degree cut at the horizon.
 */
object BingPlaceShot {
    /** A picture taken farther than this from the place is not a picture of it. */
    const val MAX_DISTANCE_M = 60.0

    const val WIDTH = 256
    const val HEIGHT = 153

    /** The flat picture the cut is taken from: four cuts wide. */
    private const val AROUND = WIDTH * 4

    /** Closer than this, "toward the place" means nothing and the cut looks the way the car drove. */
    private const val MIN_AIM_M = 3.0

    /** The reply's types and category words for somewhere with no one spot to stand: a country down to a neighborhood. */
    private val AREAS = setOf(
        "continent", "country", "state", "us_state", "province", "region", "county", "locality", "postal_town",
        "city", "town", "village", "hamlet", "municipality", "colloquial_city", "colloquial_area",
        "neighborhood", "sublocality", "sublocality1", "sublocality_level_1",
    )

    /** Whether a place is an area, which gets no picture: one street of a city is not the city. */
    fun isArea(placeType: String?, category: String?): Boolean = listOfNotNull(placeType, category).any {
        val word = it.trim().lowercase().replace(' ', '_').replace('-', '_')
        word in AREAS || word.startsWith("administrative_area") || word.endsWith("_province") ||
            word.endsWith("_prefecture") || word.endsWith("_administrative_region")
    }

    /** The [WIDTH] by [HEIGHT] picture of [place] as ARGB pixels, or null with none near or a failed request. */
    suspend fun picture(http: OkHttpClient, place: LatLng, decode: (ByteArray) -> IntArray?): IntArray? {
        val pano = BingStreetside.pano(http, place) ?: return null
        val from = LatLng(pano.lat, pano.lng)
        val away = from.distanceTo(place)
        if (away > MAX_DISTANCE_M) return null
        // Level 1: 24 tiles, faces of 512 px.
        val faces = BingStreetside.faces(http, pano.panoId, 1, decode) ?: return null
        BingCubeBlend.equalize(faces)
        return cut(faces, pano.headingDeg, if (away > MIN_AIM_M) from.bearingTo(place) else pano.headingDeg)
    }

    /** The large picture on the page of an address or a stop: the nearest one as a photo [w] by [h] pixels and
     *  [LARGE_FOV] degrees wide, or null. [level] 2 is 96 tiles, 1 is 24. */
    suspend fun large(http: OkHttpClient, place: LatLng, level: Int, w: Int, h: Int, decode: (ByteArray) -> IntArray?): IntArray? {
        val pano = BingStreetside.pano(http, place) ?: return null
        val from = LatLng(pano.lat, pano.lng)
        val away = from.distanceTo(place)
        if (away > MAX_DISTANCE_M) return null
        val faces = BingStreetside.faces(http, pano.panoId, level, decode) ?: return null
        BingCubeBlend.equalize(faces)
        return BingStreetside.photo(faces, if (away > MIN_AIM_M) from.bearingTo(place) - pano.headingDeg else 0.0, w, h, LARGE_FOV)
    }

    const val LARGE_FOV = 80.0

    /** The view toward [facingDeg] out of a cube whose first face looks along [headingDeg]. */
    internal fun cut(faces: List<IntArray>, headingDeg: Double, facingDeg: Double): IntArray {
        val out = IntArray(WIDTH * HEIGHT)
        val left = ((0.5 + (facingDeg - headingDeg) / 360.0).mod(1.0) * AROUND).toInt() - WIDTH / 2
        val top = AROUND / 4 - HEIGHT / 2
        BingStreetside.toEquirect(faces, AROUND) { y, row ->
            val j = y - top
            if (j in 0 until HEIGHT) for (i in 0 until WIDTH) out[j * WIDTH + i] = row[(left + i).mod(AROUND)]
        }
        return out
    }
}
