package app.vela.core.data

import app.vela.core.model.LatLng
import app.vela.core.model.Place
import app.vela.core.model.distanceTo
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.Request
import java.net.URLEncoder

/**
 * **Photon** (photon.komoot.io) - komoot's community OSM geocoder, keyless with a fair-use policy,
 * built exactly for search-as-you-type. Two roles: with Google on it answers ADDRESS suggestions,
 * because Google's keyless ranking is great for businesses but barely honors the location bias for
 * a partial house address ("123 main st" led with matches states away), while Photon takes a
 * lat/lon bias and ranks around it; that is one small call per typed pause, only when the query
 * LOOKS like an address (digits leading). With "Use Vela without Google" on ([NoGoogle]) it answers
 * EVERY search (GoogleMapsDataSource.search), names and addresses alike.
 */
object PhotonGeocoder {
    private const val BASE = "https://photon.komoot.io/api/"
    private val json = Json { ignoreUnknownKeys = true }

    /** Does this query read as a street address (house number first)? Those are the queries
     *  Google's keyless suggest ranks badly and Photon ranks well. */
    /** The UI languages Photon answers in. */
    val LANGS = setOf("en", "de", "fr")

    fun looksLikeAddress(q: String): Boolean = Regex("""^\d+\s+\S+""").containsMatchIn(q.trim())

    /** Address suggestions near [near], nearest-biased by Photon itself. Empty on any failure. */
    fun suggest(http: OkHttpClient, q: String, near: LatLng?, lang: String = "en", limit: Int = 4, hardBox: Boolean = true): List<Place> {
        if (Rest.on()) return emptyList()
        val url = buildString {
            append(BASE).append("?q=").append(URLEncoder.encode(q, "UTF-8")).append("&limit=").append(limit)
            // A HARD metro bbox (~±60 km), not the soft lat/lon bias: probed live, the bias still
            // let a famous far "123 Main Street" outrank every nearby one, while the bbox returns
            // only matches around you - which is what a partial house address means.
            // [hardBox] false = the soft bias instead, for a full SEARCH (the no-Google search
            // path): a city across the state is a legitimate answer there, and the box hides it.
            near?.let {
                if (hardBox) {
                    val dLat = 0.55
                    val dLng = 0.55 / Math.cos(Math.toRadians(it.lat)).coerceAtLeast(0.2)
                    append("&bbox=").append(it.lng - dLng).append(",").append(it.lat - dLat)
                        .append(",").append(it.lng + dLng).append(",").append(it.lat + dLat)
                } else {
                    append("&lat=").append(it.lat).append("&lon=").append(it.lng)
                }
            }
            // Photon only speaks a few UI languages; anything else falls back to default names.
            if (lang in LANGS) append("&lang=").append(lang)
        }
        val body = runCatching {
            http.newCall(Request.Builder().url(url).header("User-Agent", app.vela.core.VelaConfig.VELA_UA).build())
                .execute().use { if (it.isSuccessful) it.body?.string() else { Rest.answered(it.code); null } }
        }.onFailure(Rest::failed).getOrNull() ?: return emptyList()
        val parsed = runCatching { json.decodeFromString<PhotonResp>(body) }.getOrNull() ?: return emptyList()
        return parsed.features.mapNotNull { f ->
            val c = f.geometry?.coordinates ?: return@mapNotNull null
            if (c.size < 2) return@mapNotNull null
            val loc = LatLng(c[1], c[0])
            val p = f.properties ?: return@mapNotNull null
            // "123 Main St" style street line; Photon splits number/street/name.
            val streetLine = listOfNotNull(p.housenumber, p.street).joinToString(" ").ifBlank { null }
            val locality = listOfNotNull(p.city ?: p.district, p.state, p.postcode).joinToString(", ").ifBlank { null }
            // A NAMED feature (a tower, a park, a city, a shop) is its name, with its kind as the
            // category (issue #652: the Tour Eiffel showed as "5 Avenue Anatole France, Address").
            // A bare house or street stays an address, as before.
            val named = p.name != null && p.osm_key != "highway" && !(p.osm_key == "place" && p.osm_value == "house")
            val primary = when {
                named -> p.name!!
                streetLine != null -> streetLine
                else -> p.name ?: return@mapNotNull null
            }
            val kind = if (named) p.osm_value?.replace('_', ' ')?.replaceFirstChar { it.uppercase() } else null
            Place(
                id = "photon:${p.osm_id ?: "${loc.lat},${loc.lng}"}",
                name = primary,
                location = loc,
                category = kind ?: "Address",
                address = listOfNotNull(if (named) streetLine else primary, locality, if (named) p.country else null)
                    .joinToString(", "),
                distanceMeters = near?.distanceTo(loc),
                osmKind = app.vela.core.model.OsmKind(p.osm_key, p.osm_value, p.type, extentOf(p.extent)),
            )
        }
    }

    /**
     * Photon is a free public server with a fair-use limit. After a 429, a 5xx or a timeout nothing is asked of it for [MS]: a search
     * then answers from what the phone has at once instead of waiting for it again, and the server is left alone.
     */
    internal object Rest {
        const val MS = 120_000L
        @Volatile var clock: () -> Long = { System.nanoTime() / 1_000_000 }
        @Volatile private var from: Long? = null

        fun on(): Boolean = from?.let { clock() - it < MS } == true
        fun answered(code: Int) { if (code == 429 || code in 500..599) from = clock() }

        /** A timeout only. No network is not the server's doing, and a thread stopped by us says "interrupted". */
        fun failed(e: Throwable) { if (e is java.io.InterruptedIOException && e.message != "interrupted") from = clock() }
        fun end() { from = null }
    }

    /** Photon's `extent`, `[west, north, east, south]`, as bounds; null when absent or malformed. */
    private fun extentOf(e: List<Double>?): app.vela.core.model.LatLngBounds? {
        if (e == null || e.size != 4 || e.any { !it.isFinite() } || e[3] > e[1]) return null
        return app.vela.core.model.LatLngBounds(south = e[3], west = e[0], north = e[1], east = e[2])
    }

    @Serializable
    private data class PhotonResp(val features: List<Feature> = emptyList())

    @Serializable
    private data class Feature(val geometry: Geometry? = null, val properties: Props? = null)

    @Serializable
    private data class Geometry(val coordinates: List<Double> = emptyList())

    @Serializable
    private data class Props(
        val name: String? = null,
        val housenumber: String? = null,
        val street: String? = null,
        val city: String? = null,
        val district: String? = null,
        val state: String? = null,
        val postcode: String? = null,
        val osm_id: Long? = null,
        val osm_key: String? = null,
        val osm_value: String? = null,
        /** Photon's own kind for the hit: house, street, locality, district, city, county, state, country or other. */
        val type: String? = null,
        /** An area's box: west, north, east, south. */
        val extent: List<Double>? = null,
        val country: String? = null,
    )
}
