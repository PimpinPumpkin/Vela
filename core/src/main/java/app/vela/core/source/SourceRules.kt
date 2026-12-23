package app.vela.core.source

import app.vela.core.config.Calibration
import app.vela.core.config.CalibrationStore
import kotlinx.serialization.json.JsonPrimitive
import java.net.URI
import java.net.URLEncoder

/**
 * What can change at one outside source: addresses, field paths, markers, limits. [SourceDefaults] has the compiled values; the signed
 * calibration (`sources.<key>.<name>`) replaces them one by one, so a renamed field is repaired without an app update.
 */
class SourceRules(val key: String, private val values: Map<String, String>) {
    fun text(name: String): String = values[name].orEmpty()

    fun list(name: String): List<String> = text(name).split(',').map { it.trim() }.filter { it.isNotEmpty() }

    fun number(name: String, def: Long): Long = text(name).toLongOrNull()?.takeIf { it > 0 } ?: def

    /** The address [name] with its `{X}` places filled in and encoded. */
    fun url(name: String, vararg parts: Pair<String, String>): String =
        parts.fold(text(name)) { u, (k, v) -> u.replace("{$k}", URLEncoder.encode(v, "UTF-8").replace("+", "%20")) }

    /** The JSON body [name] with its `{X}` places filled in as JSON text. */
    fun json(name: String, vararg parts: Pair<String, String>): String =
        parts.fold(text(name)) { u, (k, v) -> u.replace("{$k}", JsonPrimitive(v).toString().removeSurrounding("\"")) }

    /** Every place where the pattern [name] fits [body]; `{ID}` in it is [id]. A pattern that does not compile fits nowhere. */
    fun find(name: String, body: String, id: String = ""): List<List<String>> =
        runCatching { Regex(text(name).replace("{ID}", id), RegexOption.IGNORE_CASE).findAll(body).map { it.groupValues }.toList() }.getOrDefault(emptyList())

    val off: Boolean get() = text("off") == "1" // switched off for everybody: broken for good, or it asked us to stop

    companion object {
        /** Compiled values of [key] with [calibration]'s on top. An address on a host the app was not built for is not taken over. */
        fun of(key: String, calibration: Calibration = CalibrationStore.latest): SourceRules {
            val def = SourceDefaults.ALL[key].orEmpty()
            val hosts = def["hosts"].orEmpty().split(',')
            val own = calibration.sources[key].orEmpty().filter { (k, v) ->
                k != "hosts" && (!k.startsWith("url") || runCatching { URI(v.substringBefore('{')).let { it.scheme == "https" && it.host in hosts && it.path.startsWith("/") } }.getOrDefault(false))
            }
            return SourceRules(key, def + own)
        }
    }
}

/** A path is `name.name.0.name`, `|` between places a field may sit in. A marker with `^` must begin the reply, any other occur in it. */
object SourceDefaults {
    /** Values shared by all sources: which one is asked first per need, and what a refusal looks like. */
    const val SHARED = "shared"

    val ALL: Map<String, Map<String, String>> = mapOf(
        SHARED to mapOf(
            "order.RATING" to "fresha,naver,kakao,kayak,wanderlog,tripadvisor,yandex,trip", "order.REVIEWS" to "fresha,kakao,wanderlog,kayak,trip,tripadvisor,komoot,yandex",
            "order.HOURS" to "wanderlog,kakao,fresha,yandex,localch,gelbeseiten,yellowpages,openingstijden", "order.PHONE" to "wanderlog,naver,kakao,yandex,trip,kayak,fresha",
            "order.PHOTOS" to "wanderlog,yandex,kakao,komoot,trip,kayak,naver", "order.AMENITIES" to "wanderlog",
            "timeoutMs" to "4000",
            // Only looked for in a reply that lacks its source's own marker, so a review that says "captcha" does no harm.
            "walls" to "captcha,whaleguard,trip.com-verification,cf-chl,challenge-platform,just a moment,px-cloud,not a robot,are you a robot,are you human,you are human," +
                "access denied,request blocked,pardon our interruption,unusual traffic,type=\"password\",<title>sign in,<title>log in",
        ),
        // One call with Google's own place id: details, up to 23 photos and 8 dated reviews in 4 to 18 KB.
        "wanderlog" to mapOf(
            "hosts" to "wanderlog.com,www.wanderlog.com",
            "urlFind" to "https://wanderlog.com/api/placesAPI/autocomplete/v2?request={REQUEST}",
            "urlPlace" to "https://wanderlog.com/api/placesAPI/getPlaceDetailsAndCardData?placeId={ID}&language=en",
            "mark" to "\"success\":true",
            "rows" to "data", "rowId" to "place_id", "rowName" to "structured_formatting.main_text", "rowAddress" to "structured_formatting.secondary_text",
            "place" to "data.details|data", "card" to "data.cardData",
            "id" to "place_id", "cardId" to "placeId", "name" to "name", "lat" to "geometry.location.lat", "lng" to "geometry.location.lng",
            "address" to "formatted_address", "phone" to "international_phone_number", "googleUrl" to "url",
            "rating" to "rating", "count" to "user_ratings_total",
            "hoursText" to "opening_hours.weekday_text", "hoursPeriods" to "opening_hours.periods",
            "photos" to "photo_urls", "amenities" to "amenities",
            "reviews" to "reviews", "reviewText" to "reviewText", "reviewRating" to "rating", "reviewTime" to "time", "reviewName" to "reviewerName", "reviewId" to "reviewId",
            // Google's About groups in Google's order, `;` between groups. See [WanderlogSource.amenities] for why the order is needed.
            "amenityOrder" to "Outdoor seating,Curbside pickup,No-contact delivery,Delivery,Drive-through,In-store pickup,In-store shopping,Takeout,Dine-in;Fireplace," +
                "Great beer selection,Great cocktails,Great coffee,Great dessert,Great tea selection,Great wine list,Live music,Live performances,Rooftop seating," +
                "Sports;Lunch,Dinner,Solo dining;Assistive hearing loop,Wheelchair accessible elevator,Wheelchair accessible entrance," +
                "Wheelchair accessible parking lot,Wheelchair accessible restroom,Wheelchair accessible seating;Alcohol,Beer,Cocktails,Coffee,Halal food," +
                "Happy hour drinks,Happy hour food,Hard liquor,Healthy options,Late-night food,Quick bite,Small plates,Vegan options,Vegetarian options,Wine;Catering," +
                "Counter service,Seating,Table service;Bar onsite,Gender-neutral restroom,Restroom;Casual,Cozy,Historic,Quiet,Romantic,Trendy,Upscale;College students," +
                "Family-friendly,Groups,LGBTQ+ friendly,Tourists;Accepts reservations,Dinner reservations recommended,Lunch reservations recommended," +
                "Reservations required,Usually a wait;Cash-only,Checks,Debit cards,NFC mobile payments;Good for kids,Good for kids birthday,High chairs,Kids' menu;" +
                "Free parking garage,Free parking lot,Free street parking,Paid parking garage,Paid parking lot,Paid street parking,Valet parking;Dogs allowed," +
                "Dogs allowed inside,Dogs allowed outside",
        ),
        // JSON inside the page. The same fields at the same places in a copy of 2024-12-13.
        "yandex" to mapOf(
            "hosts" to "yandex.com,www.yandex.com,yandex.ru,yandex.com.tr,yandex.eu",
            "urlFind" to "https://yandex.com/maps/?text={NAME}&ll={LNG},{LAT}&z=16",
            "urlReviews" to "https://yandex.com/maps/org/{ID}/reviews/",
            "mark" to "class=\"state-view\"", "json" to "class=\"state-view\"",
            "items" to "stack.0.results.items|stack.0.response.items",
            "id" to "id", "name" to "title", "lng" to "coordinates.0", "lat" to "coordinates.1", "address" to "address", "phones" to "phones", "phone" to "value|number",
            "status" to "status", "closed" to "closed",
            "rating" to "ratingData.ratingValue", "count" to "ratingData.ratingCount", "reviewCount" to "ratingData.reviewCount",
            "hours" to "workingTime", "hoursText" to "workingTimeText",
            "photos" to "photos.items", "photo" to "urlTemplate", "photoSize" to "XXL",
            "reviews" to "reviewResults.reviews", "reviewText" to "text", "reviewRating" to "rating", "reviewTime" to "updatedTime", "reviewName" to "author.name",
            "reviewId" to "reviewId", "reviewLanguage" to "textLanguage", "reviewTranslations" to "textTranslations", "reviewPhotos" to "photos",
        ),
        // schema.org Hotel in the page, and the page's own JSON. The same fields in copies of 2025-06 and 2025-12.
        "kayak" to mapOf(
            "hosts" to "www.kayak.com,kayak.com",
            "urlFind" to "https://www.kayak.com/mvm/smartyv2/search?f=j&s=hotels&where={NAME}",
            // The words before the number are free: the site redirects to the hotel's own address.
            "urlPlace" to "https://www.kayak.com/x-Hotels-x.{ID}.ksp",
            "markFind" to "^[", "mark" to "\"reviewsData\":", "json" to "\"reviewsData\":",
            "hotels" to "hotel,motel,resort,hostel,lodging,guest house,bed & breakfast,bed and breakfast,hôtel,auberge,gasthof,pension,albergo,hostal,parador,pousada,otel," +
                "отель,гостиница,готель,ホテル,旅館,酒店,宾馆,賓館,飯店,호텔,فندق,מלון,โรงแรม,होटल,ξενοδοχείο",
            "rowId" to "hid", "rowName" to "hotelname", "city" to "cityonly", "lat" to "lat", "lng" to "lng",
            "types" to "Hotel,LodgingBusiness,Resort,Hostel,Motel,BedAndBreakfast",
            "name" to "name", "phone" to "telephone", "photos" to "photo", "photo" to "contentUrl",
            "rating" to "aggregateRating.ratingValue", "best" to "aggregateRating.bestRating", "count" to "aggregateRating.ratingCount|aggregateRating.reviewCount",
            "score" to "overallScore", "scoreCount" to "totalReviewAmount",
            "reviews" to "reviews", "reviewText" to "genericComment", "reviewGood" to "positiveComment", "reviewBad" to "negativeComment",
            "reviewScore" to "score", "reviewName" to "author", "reviewTime" to "localizedMonthYear", "reviewId" to "id",
        ),
        // The box Tripadvisor makes for other people's websites; its own pages are walled. The script holds the same HTML twice.
        "tripadvisor" to mapOf(
            "hosts" to "www.tripadvisor.com",
            "urlRating" to "https://www.tripadvisor.com/WidgetEmbed-cdsratingsonlynarrow?border=true&uniq=2&locationId={ID}&lang=en_US&display_version=2",
            "urlReviews" to "https://www.tripadvisor.com/WidgetEmbed-selfserveprop?border=true&popIdx=true&iswide=true&locationId={ID}&display_version=2&uniq=1&rating=true&lang=en_US&nreviews=5&writereviewlink=true",
            "link" to "tripadvisor\\.[a-z.]+/\\S*?-d(\\d+)\\b", "mark" to "taValidate", "unknown" to "informPartnerOfError",
            "name" to "-d{ID}-[^>]*>([^<]+)</a>", "rating" to "bubble_(\\d\\d)\\b", "count" to "([\\d,]+) reviews?\\b",
            "review" to "widSSPQuote\">([^<]+)</span>\\s*<span><a href=\"(https://[^\"]+-d{ID}-(r\\d+)[^\"]*)\"",
        ),
        // A salon's own booking page, schema.org. Only by a link the place itself carries: its city lists had 10 of 133 ordinary salons.
        "fresha" to mapOf(
            "hosts" to "www.fresha.com,fresha.com", "urlPlace" to "https://www.fresha.com/a/{ID}", "link" to "fresha\\.com/(?:[a-z-]{2,5}/)?a/([\\w-]+)",
            "mark" to "application/ld+json", "lat" to "geo.latitude", "lng" to "geo.longitude", "address" to "address.streetAddress", "phone" to "telephone",
            "name" to "name", "crumbs" to "itemListElement", "about" to "description", "aboutRating" to "Rated ([\\d.]+)/5 from ([\\d,]+) reviews?",
            "rating" to "aggregateRating.ratingValue", "best" to "aggregateRating.bestRating", "count" to "aggregateRating.reviewCount|aggregateRating.ratingCount",
            "hours" to "openingHoursSpecification", "reviews" to "review", "reviewText" to "reviewBody", "reviewRating" to "reviewRating.ratingValue",
            "reviewBest" to "reviewRating.bestRating", "reviewTime" to "datePublished", "reviewName" to "author.name",
        ),
        // South Korea. Both search engines take English and Korean names. The same fields in Naver copies of 2025-04 and 2025-12.
        "naver" to mapOf(
            "hosts" to "pcmap.place.naver.com", "urlFind" to "https://pcmap.place.naver.com/place/list?query={NAME}&x={LNG}&y={LAT}",
            "mark" to "__APOLLO_STATE__", "json" to "__APOLLO_STATE__", "row" to "PlaceListBusinessesItem:", "nationwide" to "^(02-?)?1[568]\\d\\d-?\\d{4}$",
            "name" to "name", "lat" to "y", "lng" to "x", "address" to "roadAddress", "phone" to "phone",
            "rating" to "visitorReviewScore", "count" to "visitorReviewCount", "photo" to "imageUrl", "photos" to "imageUrls",
        ),
        "kakao" to mapOf(
            "hosts" to "search.map.kakao.com,place-api.map.kakao.com", "referer" to "https://map.kakao.com/", "nationwide" to "^(02-?)?1[568]\\d\\d-?\\d{4}$",
            "urlFind" to "https://search.map.kakao.com/mapsearch/map.daum?callback=&msFlag=A&sort=0&q={NAME}", "markFind" to "^{",
            "urlPlace" to "https://place-api.map.kakao.com/places/panel3/{ID}", "mark" to "\"confirm_id\"",
            "urlReviews" to "https://place-api.map.kakao.com/places/tab/reviews/kakaomap/{ID}?order=RECOMMENDED&only_photo_review=false", "markReviews" to "\"score_set\"",
            "rows" to "place", "id" to "confirmid", "name" to "name", "lat" to "lat", "lng" to "lon", "address" to "new_address", "phone" to "tel",
            "rating" to "rating_average", "count" to "rating_count", "placeId" to "summary.confirm_id", "placePhone" to "summary.phone_numbers.0.tel",
            "score" to "kakaomap_review.score_set.average_score", "scoreCount" to "kakaomap_review.score_set.review_count",
            "week" to "open_hours.week_from_today.week_periods.0.days", "day" to "day_of_the_week_desc", "time" to "on_days.start_end_time_desc", "closedDay" to "off_days_desc",
            "photos" to "photos.photos", "photo" to "url", "reviews" to "reviews", "reviewText" to "contents", "reviewRating" to "star_rating",
            "reviewTime" to "registered_at", "reviewName" to "meta.owner.nickname", "reviewId" to "review_id", "reviewPhotos" to "photos",
        ),
        // Trip.com's sights: three small JSON posts. Positions are Google's to the meter, names are Chinese and English.
        "trip" to mapOf(
            "hosts" to "www.trip.com,m.ctrip.com", "mark" to "\"Ack\":\"Success\"",
            "urlFind" to "https://www.trip.com/restapi/soa2/30668/search",
            "postFind" to "{\"keyword\":\"{NAME}\",\"lang\":\"en\",\"locale\":\"en-US\",\"currency\":\"USD\",\"tab\":\"all\",\"pageIndex\":1,\"pageSize\":20,\"head\":{\"locale\":\"en-US\",\"currency\":\"USD\",\"platform\":\"online\",\"cid\":\"1\"}}",
            "urlPlace" to "https://www.trip.com/restapi/soa2/19974/getTripSightOverview",
            "postPlace" to "{\"poiId\":{ID},\"head\":{\"locale\":\"en-US\",\"currency\":\"USD\",\"extension\":[{\"name\":\"locale\",\"value\":\"en-US\"},{\"name\":\"platform\",\"value\":\"Online\"}]}}",
            "urlReviews" to "https://m.ctrip.com/restapi/soa2/13444/json/getCommentCollapseList",
            "postReviews" to "{\"arg\":{\"channelType\":2,\"collapseType\":0,\"commentTagId\":0,\"pageIndex\":1,\"pageSize\":10,\"poiId\":{ID},\"sourceType\":1,\"sortType\":3,\"starType\":0}," +
                "\"head\":{\"cid\":\"\",\"ctok\":\"\",\"cver\":\"1.0\",\"lang\":\"01\",\"sid\":\"8888\",\"syscode\":\"09\",\"auth\":\"\",\"extension\":[]}}",
            "rows" to "data", "type" to "type", "sight" to "sight", "rowId" to "poiId", "rowLat" to "lat", "rowLng" to "lon", "rowRating" to "commentScore", "rowCount" to "commentCount",
            "id" to "basicInfo.poiId", "names" to "basicInfo.poiName,basicInfo.poiEnglishName", "lat" to "basicInfo.coordinate.latitude", "lng" to "basicInfo.coordinate.longitude",
            "phones" to "basicInfo.telephone", "rating" to "comment.commentScore", "count" to "comment.commentCount", "photos" to "imageInfo.imageList",
            "reviews" to "result.items", "reviewText" to "originContent", "reviewChinese" to "content", "reviewLanguage" to "languageType", "reviewRating" to "score",
            "reviewTime" to "publishTime", "reviewName" to "userInfo.userNick", "reviewId" to "commentId", "reviewPhotos" to "images", "reviewPhoto" to "imageSrcUrl",
        ),
        // Komoot's highlights: hikers' tips and photos of peaks, lakes, trails. Its score is no star rating and is not used.
        "komoot" to mapOf(
            "hosts" to "api.komoot.de", "mark" to "\"page\":",
            "urlFind" to "https://api.komoot.de/v007/highlights/?center={LAT},{LNG}&max_distance=1000&limit=20&sport_types=hike",
            "urlTips" to "https://api.komoot.de/v007/highlights/{ID}/tips/", "urlPhotos" to "https://api.komoot.de/v007/highlights/{ID}/images/?limit=20",
            "outdoors" to "mountain|peak|\\blakes?\\b|hiking|trail|waterfall|beach|viewpoint|scenic|vista|national park|state park|nature|valley|canyon|forest|" +
                "island|\\briver|\\bcave|volcano|glacier|\\bpass\\b|\\brock|\\bhill|\\bcliff|geological",
            "filler" to "view,views,viewpoint,of,from,at,and,on,lake,summit,peak,mount,mt,trail,path,waterfall,falls,national,state,park,nature,reserve",
            "rows" to "_embedded.items", "id" to "id", "name" to "name", "lat" to "mid_point.lat", "lng" to "mid_point.lng", "front" to "_embedded.front_image.src", "photo" to "src",
            "reviewText" to "text", "reviewLanguage" to "text_language", "reviewTranslation" to "translated_text", "reviewTranslated" to "translated_text_language",
            "reviewTime" to "created_at", "reviewName" to "_embedded.creator.display_name", "reviewId" to "id",
        ),
        // Search and typing without Google or when it refuses ([SearchSources]). Answers without a key; a 498 or 499 one day would ask for one.
        "arcgis" to mapOf(
            "hosts" to "geocode.arcgis.com", "none" to "\"code\":400", "markSuggest" to "\"suggestions\":", "mark" to "\"candidates\":", "markReverse" to "\"address\":",
            "urlSuggest" to "https://geocode.arcgis.com/arcgis/rest/services/World/GeocodeServer/suggest?text={TEXT}&location={LNG},{LAT}&maxSuggestions=5&f=json",
            "urlFind" to "https://geocode.arcgis.com/arcgis/rest/services/World/GeocodeServer/findAddressCandidates?singleLine={TEXT}&magicKey={KEY}&location={LNG},{LAT}" +
                "&maxLocations=8&outFields=PlaceName,Place_addr,Phone,URL,Type,Addr_type,City,Country&f=json",
            "urlReverse" to "https://geocode.arcgis.com/arcgis/rest/services/World/GeocodeServer/reverseGeocode?location={LNG},{LAT}&langCode={LANG}&f=json",
            "suggestions" to "suggestions", "suggestion" to "text", "key" to "magicKey", "many" to "isCollection",
            "rows" to "candidates", "lat" to "location.y", "lng" to "location.x", "box" to "extent.xmin,extent.ymin,extent.xmax,extent.ymax", "score" to "score", "minScore" to "90",
            "name" to "attributes.PlaceName", "address" to "attributes.Place_addr", "phone" to "attributes.Phone", "web" to "attributes.URL", "type" to "attributes.Type",
            "kind" to "attributes.Addr_type", "country" to "attributes.Country", "loose" to "road,boulevard,highway,parkway,square,court,expressway",
        ),
        // Directories, for opening hours only. `town` finds what they search by in the place's address, `tableRow` the rows of the visible table.
        "gelbeseiten" to mapOf(
            "boxes" to "47.2,5.85,55.1,15.05", "hosts" to "www.gelbeseiten.de", "mark" to "www.gelbeseiten.de", "town" to "\\b(\\d{5})\\b", "days" to "Mo,Di,Mi,Do,Fr,Sa,So",
            "urlFind" to "https://www.gelbeseiten.de/suche/{NAME}/{WHERE}", "urlPlace" to "https://www.gelbeseiten.de/gsbiz/{ID}",
            "row" to "<article class=\"mod mod-Treffer\"[^>]*data-realid=\"([0-9a-f-]{36})\"[\\s\\S]*?mod-Treffer__name\"[^>]*>([^<]+)<[\\s\\S]*?adress-text\">([\\s\\S]*?)</div>([\\s\\S]*?)</article>",
            "rowHours" to "oeffnungszeitKompakt__text", "rowPhone" to "mod-TelefonnummerKompakt__phoneNumber[\\s\\S]*?>([^<]+)</a>",
            "name" to "name", "lat" to "latitude", "lng" to "longitude", "hours" to "openingHours", "tableRow" to "Oeffnungszeiten__tag\">([^<]+)</span>([\\s\\S]*?)</div>",
        ),
        "yellowpages" to mapOf(
            "boxes" to "41.6,-141.1,83.2,-52.6", "hosts" to "www.yellowpages.ca", "mark" to "\"@graph\"", "days" to "Mo,Tu,We,Th,Fr,Sa,Su",
            "town" to "([^,]+), *(AB|BC|MB|NB|NL|NS|NT|NU|ON|PE|QC|SK|YT|Alberta|British Columbia|Manitoba|New Brunswick|Newfoundland and Labrador|Nova Scotia|Ontario|" +
                "Prince Edward Island|Quebec|Québec|Saskatchewan|Yukon)\\b",
            "urlFind" to "https://www.yellowpages.ca/search/si/1/{NAME}/{WHERE}", "urlPlace" to "https://www.yellowpages.ca",
            "rows" to "itemListElement", "rowItem" to "item", "rowLink" to "url", "link" to "yellowpages\\.ca(/bus/[^?#\"\\s]+\\.html)",
            "name" to "name", "lat" to "geo.latitude", "lng" to "geo.longitude", "address" to "address.streetAddress", "phone" to "telephone",
            "hours" to "openingHoursSpecification", "tableRow" to "class ?=\"timeOpen\"[^>]*datetime=\"(\\w\\w) ([^\"]+)\"",
        ),
        "localch" to mapOf(
            "boxes" to "45.8,5.9,47.85,10.55", "abroad" to "\\b\\d{5}\\b", "hosts" to "www.local.ch", "mark" to "searchInformation", "markPlace" to "application/ld+json",
            "urlFind" to "https://www.local.ch/en/q?what={PHONE}", "urlPlace" to "https://www.local.ch", "link" to "(/en/d/[^\"\\\\?# ]+-{ID})(?![\\w-])",
            "entry" to "\"entry\":\\{\"id\":\"[\\w-]+\"", "entryMark" to "\"entry\":", "id" to "id", "name" to "title", "address" to "address.streetLine",
            "lat" to "location.coordinates.latitude", "lng" to "location.coordinates.longitude", "contacts" to "contacts", "contact" to "value",
            "kind" to "openingHours.__typename", "kindGiven" to "CustomerProvidedOpeningHours", "hours" to "openingHoursSpecification", "week" to "\"dailyOpeningHours\":",
            "day" to "day", "spans" to "intervals", "spanKind" to "intervalType", "spanOpen" to "OPEN", "clock" to "start.hour,start.minute,end.hour,end.minute",
        ),
        "openingstijden" to mapOf(
            "boxes" to "50.7,3.3,53.6,7.25", "hosts" to "www.openingstijden.nl", "mark" to "www.openingstijden.nl/build/", "town" to "\\b\\d{4} ?[A-Z]{2},? +([\\p{L}' -]+)",
            "urlPlace" to "https://www.openingstijden.nl/{NAME}/{TOWN}/{STREET}/", "days" to "Ma,Di,Wo,Do,Vr,Za,Zo",
            "name" to "name", "lat" to "geo.latitude", "lng" to "geo.longitude", "address" to "address.streetAddress", "phone" to "telephone",
            "hours" to "openingHoursSpecification", "tableRows" to "7", "tableRow" to "class=\"day\">\\s*(\\w+)[\\s\\S]*?class=\"hours--block is-time\">([\\s\\S]*?)</div>",
        ),
    )
}
