package app.vela.core.placedata

import app.vela.core.model.LatLng
import app.vela.core.model.ProviderTotal
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.IOException
import kotlin.coroutines.resume

/** The keyless web sources behind the fallback place details. [label] is the attribution text. */
enum class PlaceDataSource(val label: String) { APPLE("Apple Maps"), BING("Bing"), DUCKDUCKGO("DuckDuckGo") }

/** Whether [url] is a web link a browser can open. */
internal fun isWebLink(url: String): Boolean = WEB_LINK.containsMatchIn(url.trim())
private val WEB_LINK = Regex("""^https?://[^/?#\s]+""", RegexOption.IGNORE_CASE)

/** A field value together with the source that supplied it, so the sheet can credit it. */
data class Sourced<out T>(val value: T, val source: PlaceDataSource)

/** A rating on a 0..5 scale. [isStars] is false for Apple's own 0..100 score rescaled to 5. */
data class RatingInfo(val value: Double, val count: Int?, val provider: String?, val isStars: Boolean)

data class ReviewSnippet(
    val text: String, val rating: Double?, val author: String?, val dateText: String?,
    /** The real author of the review ("Yelp", "Tripadvisor", "Booking.com"); never the carrier
     *  ("Apple Maps"/"Bing") unless that carrier is itself the author. Null when the reply names none. */
    val provider: String? = null,
    /** The provider's stable id for this review, when the reply carries one. */
    val reviewId: String? = null,
    /** The provider's page for the full review, when the reply carries one. */
    val fullReviewUrl: String? = null,
    /** The listing this review belongs to, when the reply names it per review; a merge drops the
     *  review when it differs from the matched place's own listing id (another branch). */
    val listingId: String? = null,
    /** The vendor behind [listingId] ("Yelp", "Tripadvisor"), so a merge only compares ids from the same vendor. */
    val listingProvider: String? = null,
    val authorPhoto: String? = null,
    /** True when [text] is a truncated preview and the full text lives at [fullReviewUrl]. */
    val isPreview: Boolean = false,
)

/** A date-bounded hours set (holiday week), [lines] shaped like Place.hours, Monday first. */
data class SpecialHours(val fromEpochSec: Long?, val toEpochSec: Long?, val lines: List<String>)

/** Hours of a child place such as a hospital's emergency room ([label] = "Emergency Room"). */
data class NamedHours(val label: String, val lines: List<String>)

/** One candidate place as a source returned it; every field is optional except the name. */
data class ParsedPlace(
    val source: PlaceDataSource,
    val name: String,
    val location: LatLng? = null,
    val address: String? = null,
    val phone: String? = null,
    val website: String? = null,
    val category: String? = null,
    val hours: List<String> = emptyList(),
    val specialHours: List<SpecialHours> = emptyList(),
    val statusText: String? = null,
    val rating: RatingInfo? = null,
    val reviews: List<ReviewSnippet> = emptyList(),
    val photoUrls: List<String> = emptyList(),
    /** Per photo, lined up with [photoUrls]: the category chip it is filed under and its ISO date; empty when the source gives none (Apple does for restaurants and hotels). */
    val photoCategories: List<String?> = emptyList(),
    val photoDates: List<String?> = emptyList(),
    val description: String? = null,
    val permanentlyClosed: Boolean = false,
    val temporarilyClosed: Boolean = false,
    /** A page with the menu (Apple's and Bing's "Menu" button, usually Yelp's). */
    val menuUrl: String? = null,
    /** The reservation and ordering buttons with their partners' own pages. */
    val partnerLinks: List<PartnerLink> = emptyList(),
    /** The provider-side listing id of this candidate (Apple's `externalItemId`), when the reply carries one. */
    val listingId: String? = null,
    /** The vendor behind [listingId], so a merge only compares it with a review's id from the same vendor. */
    val listingProvider: String? = null,
    /** Each review provider's own totals (average and count) as the reply states them. */
    val providerTotals: List<ProviderTotal> = emptyList(),
    /** What the source states about the place's features (Apple's amenities, Bing's Details card), see [AboutFromSources]. */
    val features: Map<AboutFeature, Boolean> = emptyMap(),
    /** Apple's price range as currency symbols ("$$"), with its 1..4 level; null when the reply states none. */
    val priceText: String? = null,
    val priceLevel: Int? = null,
)

/** A booking or ordering button of a restaurant: [kind] is Google's action type (1 reserve a table, 4 order online). */
data class PartnerLink(val kind: Int, val url: String)

/** The partner behind a link, named by its host ("opentable.com" is OpenTable). Unknown hosts have no name. */
object PartnerNames {
    private val BY_LABEL = mapOf(
        "opentable" to "OpenTable", "doordash" to "DoorDash", "ubereats" to "Uber Eats", "grubhub" to "Grubhub",
        "sevenrooms" to "SevenRooms", "yelp" to "Yelp", "skipthedishes" to "SkipTheDishes", "resy" to "Resy",
        "tock" to "Tock", "toasttab" to "Toast", "postmates" to "Postmates", "chownow" to "ChowNow",
    )

    fun of(url: String): String? =
        url.substringAfter("://", url).substringBefore('/').substringBefore('?').lowercase().split('.').firstNotNullOfOrNull { BY_LABEL[it] }
}

class PlaceRequest(val url: String, val headers: Map<String, String>, val jsonBody: String? = null, val formBody: String? = null)

/** The network seam: tests pass a fake, the app passes [OkHttpPlaceHttp]. Null = no usable answer. */
fun interface PlaceHttp {
    suspend fun fetch(req: PlaceRequest): String?
}

/** The browser identity every one of these requests carries: the same one Google gets (`Calibration.userAgent`). */
internal val BROWSER_UA: String get() = PlaceSources.calibration().userAgent

/** OkHttp transport: cancelling the coroutine cancels the call, a non-200 or an oversized body is null. */
class OkHttpPlaceHttp(
    private val client: OkHttpClient,
    private val maxBytes: Long = 6L * 1024 * 1024,
) : PlaceHttp {
    override suspend fun fetch(req: PlaceRequest): String? = suspendCancellableCoroutine { cont ->
        val b = try {
            Request.Builder().url(req.url).apply { req.headers.forEach { (k, v) -> header(k, v) } }
        } catch (e: IllegalArgumentException) { // an address or a header OkHttp refuses: no answer, not a crash
            cont.resume(null)
            return@suspendCancellableCoroutine
        }
        req.jsonBody?.let { b.post(it.toRequestBody("application/json".toMediaType())) }
        req.formBody?.let { b.post(it.toRequestBody("application/x-www-form-urlencoded".toMediaType())) }
        val call = client.newCall(b.build())
        cont.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) { if (cont.isActive) cont.resume(null) }
            override fun onResponse(call: Call, response: Response) {
                // A reset or a stalled read mid-body throws here; OkHttp only logs that once onResponse
                // has run (onFailure is not called), so it must end the wait as no answer, not hang it.
                val text = try {
                    response.use { r ->
                        val body = r.body
                        if (!r.isSuccessful || body == null) null else {
                            val src = body.source()
                            src.request(maxBytes + 1)
                            if (src.buffer.size > maxBytes) null else src.readUtf8()
                        }
                    }
                } catch (e: IOException) { null }
                if (cont.isActive) cont.resume(text)
            }
        })
    }
}

internal fun JsonElement?.obj(): JsonObject? = this as? JsonObject
internal fun JsonElement?.arr(): JsonArray? = this as? JsonArray
internal fun JsonElement?.str(): String? = (this as? JsonPrimitive)?.takeIf { it.isString }?.content
internal fun JsonElement?.num(): Double? = (this as? JsonPrimitive)?.doubleOrNull
internal fun JsonElement?.bool(): Boolean = (this as? JsonPrimitive)?.content == "true"

/** Google-style hours text (the format OsmHours produces): "Monday: 7 AM–10 PM", Monday first. */
internal object HoursText {
    val DAYS = listOf("Monday", "Tuesday", "Wednesday", "Thursday", "Friday", "Saturday", "Sunday")
    const val ALL_DAY = "Open 24 hours"

    fun clock(sec: Int): String {
        val m = (sec / 60) % 1440
        val h = m / 60
        val h12 = if (h % 12 == 0) 12 else h % 12
        val mm = m % 60
        return (if (mm == 0) "$h12" else "$h12:${mm.toString().padStart(2, '0')}") + (if (h < 12) " AM" else " PM")
    }

    fun range(fromSec: Int, toSec: Int): String =
        if (fromSec == 0 && toSec >= 86_400) ALL_DAY else "${clock(fromSec)}–${clock(toSec)}"

    /** [perDay] holds the ranges of Monday..Sunday; a day with none reads "Closed". */
    fun lines(perDay: List<List<String>>): List<String> =
        DAYS.mapIndexed { i, d -> "$d: " + perDay[i].joinToString(", ").ifEmpty { "Closed" } }
}
