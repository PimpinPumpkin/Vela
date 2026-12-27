package app.vela.core.source

import app.vela.core.model.Place
import app.vela.core.model.MenuSection
import kotlinx.serialization.Serializable

/** What the place page can still use. A source is only asked for what is missing. */
enum class SourceNeed { RATING, REVIEWS, HOURS, PHONE, PHOTOS, AMENITIES, MENU, FACTS }

/** [value] on a scale of 1 to [best] (5 at Wanderlog and Yandex, 10 at KAYAK). */
@Serializable
data class SourceRating(val value: Double, val best: Double, val count: Int? = null)

/** [date] is an ISO day, or "Oct 2024" where the source gives only the month. [text] is in [language]; [translation] is the source's own, in the
 *  reader's language. With a [link], [text] is only the opening and the whole review is behind the link. */
@Serializable
data class SourceReview(
    val text: String, val rating: Double? = null, val author: String? = null, val date: String? = null, val language: String? = null,
    val translation: String? = null, val photos: List<String> = emptyList(), val id: String? = null,
    val link: String? = null,
)

/** What a specialist site knows that Google does not: a church's service times, a beach's patrol and water. */
@Serializable
data class SourceFacts(val title: String, val lines: List<String>)

/** One place as one source has it. [label] is the credit to show, [origin] whose data it really is ("Google" behind Wanderlog). */
@Serializable
data class SourcePlace(
    val label: String, val origin: String? = null, val rating: SourceRating? = null, val reviews: List<SourceReview> = emptyList(),
    val hours: List<String> = emptyList(), // "Monday: 7 AM–10 PM", Monday first, the shape of Place.hours; empty when unknown
    val hoursOfWeek: Boolean = false, // the hours of the week it was read in, holidays included: they mean nothing after it
    val phone: String? = null, val photos: List<String> = emptyList(),
    val amenities: List<String> = emptyList(), // Google's About item names, in English
    val readAt: Long = 0L, // epoch ms
    val page: String? = null, // the place's page at the source, for a reader who wants more
    val facts: SourceFacts? = null,
    val credits: Map<String, String> = emptyMap(), // photo to "author, license", which must be shown with it
    val until: Long? = null, // epoch ms after which its facts are no longer true (a beach's patrol today)
    val menu: List<MenuSection> = emptyList(),
) {
    fun has(): Set<SourceNeed> = setOfNotNull(
        SourceNeed.RATING.takeIf { rating != null }, SourceNeed.REVIEWS.takeIf { reviews.isNotEmpty() }, SourceNeed.HOURS.takeIf { hours.isNotEmpty() },
        SourceNeed.PHONE.takeIf { phone != null }, SourceNeed.PHOTOS.takeIf { photos.isNotEmpty() },
        SourceNeed.AMENITIES.takeIf { amenities.isNotEmpty() }, SourceNeed.FACTS.takeIf { facts != null },
        SourceNeed.MENU.takeIf { menu.isNotEmpty() },
    )
}

/** One question: [need] of [place]. [withoutGoogle] is "Use Vela without Google", [enabled] the source's own switch by its key, [links] every web
 *  address already known for the place (website, booking and partner links): a Tripadvisor or Fresha link among them names the place there.
 *  At most [most] sources are asked; with [every] each of them is asked for everything, not only for what the ones before it lacked.
 *  [why] = the reason a source is not [enabled], for the log; null leaves it out of the line. */
class SourceAsk(
    val place: Place, val need: Set<SourceNeed>, val withoutGoogle: Boolean, val lowData: Boolean = false, val language: String = "en",
    val links: List<String> = emptyList(), val most: Int = Int.MAX_VALUE, val every: Boolean = false,
    val why: (String) -> String? = { "switch" }, val enabled: (String) -> Boolean = { true },
)
