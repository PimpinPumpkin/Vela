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
