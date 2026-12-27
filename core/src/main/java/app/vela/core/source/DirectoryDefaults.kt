package app.vela.core.source

/**
 * The compiled rules of the directories ([DirectorySource], [CommonsSource]); the signed calibration
 * replaces them one by one like every other source's. `boxes` = where, `mail` = how an address there ends, `kinds` / `written` = patterns the place's category / name must
 * fit, `shape` = json (a list at `rows`), stream (the list right after `json`), schema (schema.org of `types`), cards (pieces of HTML after `card`);
 * the same with `Own` for the place's own page. `tidy` = what is taken out of names on both sides, `region` = a field that must be the place's
 * state or town, `freshMs` = how long the answer is true.
 */
internal object DirectoryDefaults {
    private const val FOOD = "restaurant|take.?away|take.?out|fast food|pizz|burger|caf[eé]|coffee|sandwich|bakery|dessert|ice cream|kebab|chicken|bistro|diner|grill|sushi|cuisine|noodle|ramen|izakaya|tea house|bar\\b|pub\\b|food"
    private const val JAPANESE = "[\\u3040-\\u30ff\\u4e00-\\u9fff]"
    private const val JAPAN = "24,122.9,31.5,131.5;31,129.5,34.9,132;33.5,131,45.6,145.9"
    private const val AMERICA = "17.6,-125,71.5,-52.6;51,-170,71.5,-125;18.9,-160.3,22.3,-154.7"
    private const val SCHEMA = "application/ld+json"

    val ALL: Map<String, Map<String, String>> = mapOf(
        // One list per postcode (100 to 190 KB packed, 500 to 900 restaurants), then the 30 newest ratings. 55 of 200 ordinary places.
        "justeat" to mapOf(
            "hosts" to "uk.api.just-eat.io,menu-globalmenucdn.je-apis.com", "boxes" to "49.8,-8.7,60.9,1.8", "kinds" to FOOD, "timeoutMs" to "6000",
            "zip" to "\\b[A-Z]{1,2}\\d[A-Z\\d]? ?\\d[A-Z]{2}\\b", "urlFind" to "https://uk.api.just-eat.io/discovery/uk/restaurants/enriched/bypostcode/{ZIP}",
            "mark" to "\"restaurants\":", "shape" to "stream", "json" to "\"restaurants\":", "split" to "1",
            "id" to "id", "name" to "name", "lat" to "address.location.coordinates.1", "lng" to "address.location.coordinates.0", "address" to "address.firstLine",
            "rating" to "rating.starRating", "count" to "rating.count", "pageId" to "uniqueName", "urlPage" to "https://www.just-eat.co.uk/restaurants-{ID}/menu",
            "urlReviews" to "https://uk.api.just-eat.io/restaurants/uk/{ID}/reviews", "markReviews" to "\"reviews\":", "reviews" to "reviews",
            "reviewText" to "customerComments", "reviewRating" to "ratingAverage", "reviewBest" to "maxRating", "reviewTime" to "rateDate", "reviewName" to "customerName", "reviewId" to "reviewId",
            "urlMenu" to "https://menu-globalmenucdn.je-apis.com/{ID}_uk_manifest.json", "markMenu" to "\"Menus\":", "urlItems" to "https://menu-globalmenucdn.je-apis.com/{ID}", "markItems" to "\"Items\":",
            "menuItems" to "ItemsUrl", "sections" to "Menus.0.Categories", "sectionName" to "Name", "sectionDishes" to "ItemIds",
            "dishes" to "Items", "dishId" to "Id", "dishName" to "Name", "dishText" to "Description", "dishSizes" to "Variations", "dishPrice" to "BasePrice",
        ),
        // Every kind of place in Czechia. Its score is a percentage. 4 of 10 ordinary places with a rating. Slow from abroad.
        "firmy" to mapOf(
            "hosts" to "www.firmy.cz", "boxes" to "48.5,12,51.1,18.9", "mail" to "\\b\\d{3} \\d{2}\\b", "timeoutMs" to "8000", "urlFind" to "https://www.firmy.cz/?q={NAME}%20{TOWN}", "mark" to SCHEMA,
            "shape" to "schema", "types" to "LocalBusiness", "tidy" to "[,\\s]+(?:s\\.? ?r\\.? ?o\\.?|a\\. ?s\\.|spol\\..*|v\\. ?o\\. ?s\\.)$=>",
            "name" to "name", "lat" to "geo.latitude", "lng" to "geo.longitude", "address" to "address.streetAddress", "phone" to "telephone", "page" to "url",
            "rating" to "aggregateRating.ratingValue", "best" to "aggregateRating.bestRating", "count" to "aggregateRating.ratingCount", "scale" to "100",
        ),
        // Hospitals and clinics in Japan: a small list by name, then the place's own page with position, phone, rating and dated reviews.
        "caloo" to mapOf(
            "hosts" to "caloo.jp", "boxes" to JAPAN, "written" to JAPANESE, "kinds" to "hospital|clinic|doctor|dentist|dental|medical|physician|病院|医院|クリニック|診療所|歯科|内科|外科|眼科|皮膚科|小児科",
            "strict" to "own", "urlFind" to "https://caloo.jp/apis/hospitals_autocomplete?text={NAME}", "mark" to "\"candidates\":", "rows" to "candidates", "tidy" to "^.*(?:法人|機構)\\S*[\\s\\u3000]+=>",
            "urlOwn" to "https://caloo.jp/hospitals/detail/{ID}", "markOwn" to "MedicalOrganization", "shapeOwn" to "schema", "typesOwn" to "MedicalOrganization",
            "id" to "id", "name" to "name", "lat" to "location.geo.latitude", "lng" to "location.geo.longitude", "phone" to "telephone",
            "rating" to "aggregateRating.ratingValue", "count" to "aggregateRating.ratingCount", "reviews" to "review", "reviewTitle" to "headline", "reviewText" to "reviewBody",
            "reviewRating" to "reviewRating.ratingValue", "reviewBest" to "reviewRating.bestRating", "reviewTime" to "dateCreated", "reviewName" to "author.name",
        ),
        // Sights in Japan. Pages in Shift_JIS, the name encoded twice, as its own search box does. No position: the town or the phone must be the place's.
        "jalan" to mapOf(
            "hosts" to "www.jalan.net", "boxes" to JAPAN, "written" to JAPANESE, "charset" to "Shift_JIS",
            "kinds" to "museum|gallery|\\bzoo|aquarium|park|garden|castle|palace|temple|shrine|attraction|monument|landmark|hot spring|onsen|observation|historic|theme|viewpoint|" +
                "博物館|美術館|動物園|水族館|公園|庭園|城|寺|神社|温泉|観光|名所|記念|展望|資料館",
            "strict" to "own", "urlFind" to "https://www.jalan.net/kankou/kw_{NAME}/", "mark" to SCHEMA, "shape" to "schema", "types" to "LocalBusiness",
            "page" to "url", "markOwn" to SCHEMA, "shapeOwn" to "schema", "typesOwn" to "LocalBusiness", "region" to "address.addressLocality",
            "name" to "name", "phone" to "telephone", "rating" to "aggregateRating.ratingValue", "count" to "aggregateRating.ratingCount",
        ),
        // Hong Kong only (asked for Macao it answers with Hong Kong); each row has the English and the Chinese name.
        "openrice" to mapOf(
            "hosts" to "www.openrice.com", "boxes" to "22.1,113.8,22.6,114.45", "prefix" to "+852 ", "kinds" to "$FOOD|餐廳|餐厅|咖啡|酒樓|酒楼|食|麵|面",
            "urlFind" to "https://www.openrice.com/api/v2/search?uiLang=en&uiCity=hongkong&page=1&whatwhere={NAME}", "mark" to "\"paginationResult\":", "rows" to "paginationResult.results",
            "name" to "name,nameOtherLang", "lat" to "mapLatitude", "lng" to "mapLongitude", "address" to "address", "phones" to "phones", "page" to "shortenUrl",
            "rating" to "scoreOverall", "count" to "reviewCount", "photos" to "photos", "photo" to "urls.full", "tidy" to "\\s*[(（][^)）]*[)）]\\s*$=>",
        ),
        // The parents' rating, not the site's own school score.
        "greatschools" to mapOf(
            "hosts" to "www.greatschools.org", "boxes" to AMERICA, "mail" to "\\b[A-Z]{2},? +\\d{5}\\b", "kinds" to "elementary|middle school|high school|primary|secondary|preschool|kindergarten|charter|public school|private school|catholic school|magnet|^school$|academy",
            "urlFind" to "https://www.greatschools.org/search/search.page?q={NAME}%20{TOWN}", "mark" to "gon.search=", "json" to "gon.search=", "rows" to "schools",
            "name" to "name", "lat" to "lat|geo.latitude", "lng" to "lon|geo.longitude", "address" to "address.street1,address.streetAddress", "base" to "https://www.greatschools.org", "page" to "links.profile",
            "rating" to "parentRating|aggregateRating.ratingValue", "count" to "numReviews|aggregateRating.reviewCount", "markOwn" to SCHEMA, "shapeOwn" to "schema", "typesOwn" to "School,Preschool,ElementarySchool,MiddleSchool,HighSchool",
            "reviews" to "review", "reviewText" to "reviewBody", "reviewRating" to "reviewRating.ratingValue", "reviewBest" to "reviewRating.bestRating", "reviewTime" to "datePublished", "reviewName" to "author.name",
        ),
        // The US government's own stars for hospitals and nursing homes, official open data, by ZIP code; the street or the phone decides.
        "cms" to mapOf(
            "hosts" to "data.cms.gov", "boxes" to "$AMERICA;13.2,144.5,13.8,145.1", "kinds" to "(?<!animal |veterinary |pet )hospital|medical center|nursing home|skilled nursing", "zip" to "\\b\\d{5}\\b(?!.*\\b\\d{5}\\b)",
            "sets" to "nursing=4pq5-n9py;.*=xubh-q36u", "urlFind" to "https://data.cms.gov/provider-data/api/1/datastore/query/{SET}/0?limit=60&conditions%5B0%5D%5Bproperty%5D=zip_code&conditions%5B0%5D%5Bvalue%5D={ZIP}",
            "mark" to "\"results\":", "rows" to "results", "name" to "facility_name|provider_name", "address" to "address|provider_address", "phone" to "telephone_number", "lat" to "latitude", "lng" to "longitude",
            "rating" to "hospital_overall_rating|overall_rating", "urlPage" to "https://www.medicare.gov/care-compare/",
        ),
        // Ski areas of the US and Canada, by state and name: rating and the 10 newest reviews. 6 of 11.
        "onthesnow" to mapOf(
            "hosts" to "www.onthesnow.com", "boxes" to AMERICA, "kinds" to "\\bski (?:resort|area|slope)|snowboard|winter sports", "tidy" to "\\s+(?:(?:ski|mountain) )?(?:ski area|area|resort)$=>",
            "urlFind" to "https://www.onthesnow.com/{REGION}/{SLUG}/reviews", "mark" to SCHEMA, "shape" to "schema", "types" to "SkiResort", "region" to "address.addressRegion",
            "name" to "name", "page" to "url", "rating" to "aggregateRating.ratingValue", "count" to "aggregateRating.ratingCount|aggregateRating.reviewCount",
            "reviews" to "review", "reviewText" to "reviewBody", "reviewTime" to "datePublished", "reviewName" to "author.name",
        ),
        // Parks and reserves in Africa, by name; the country the page names must be the place's. 9 of 12.
        "safaribookings" to mapOf(
            "hosts" to "www.safaribookings.com", "boxes" to "-35,-18,17.6,51.5", "kinds" to "national park|reserve|game|wildlife|conservation|nature|\\bpark",
            "tidy" to "\\bmaasai\\b=>Masai;;\\s+holidays$=>", "filler" to "national,park,game,reserve,conservation,area,nature,private,crater,the",
            "urlFind" to "https://www.safaribookings.com/{SLUG}", "mark" to SCHEMA, "shape" to "schema", "types" to "Product", "regionText" to "data-countryname=\"([^\"]+)\"",
            "name" to "name", "rating" to "aggregateRating.ratingValue", "best" to "aggregateRating.bestRating", "count" to "aggregateRating.reviewCount",
        ),
        // Service times of Catholic churches, 30 around a point; each row says when the parish last confirmed it.
        "masstimes" to mapOf(
            "hosts" to "apiv4.updateparishdata.org", "kinds" to "catholic|cathedral|basilica|church|chapel|shrine|parish|kościół|bazylika|kathedrale|kirche|iglesia|catedral|église|cathédrale|igreja|chiesa|cattedrale|教会|聖堂",
            "urlFind" to "https://apiv4.updateparishdata.org/Churchs/?lat={LAT}&long={LNG}&pg=1", "mark" to "^[", "split" to "1", "name" to "name", "lat" to "latitude", "lng" to "longitude", "address" to "church_address_street_address", "phone" to "phone_number",
            "tidy" to "\\s*\\[[^\\]]*\\]=>;;\\bSt\\b\\.?=>Saint;;['’]s\\b=>;;\\b(?:roman )?catholic\\b=>;;\\b(?:church|parish)\\b=>;;^the\\s=>", "rows" to "",
            "seen" to "last_update", "maxDays" to "730", "times" to "church_worship_times", "service" to "service_typename", "services" to "Weekend,Week Days", "day" to "day_of_week", "start" to "time_start", "note" to "comment",
        ),
        // Surf Life Saving Australia. Its 0 means "not said". True for the day only.
        "beachsafe" to mapOf(
            "hosts" to "beachsafe.org.au", "boxes" to "-44,112.5,-9,154", "kinds" to "beach|\\bcove\\b|\\bbay\\b|swimming|surf", "freshMs" to "10800000", "tidy" to "\\s+beach$=>",
            "urlFind" to "https://beachsafe.org.au/api/v4/map/beaches?neCoords%5B%5D={N}&neCoords%5B%5D={E}&swCoords%5B%5D={S}&swCoords%5B%5D={W}", "mark" to "\"beaches\":", "rows" to "beaches",
            "name" to "title", "lat" to "latitude", "lng" to "longitude", "patrolled" to "is_patrolled_today.flag", "patrolFrom" to "is_patrolled_today.start", "patrolTo" to "is_patrolled_today.end",
            "status" to "status", "unpatrolled" to "Unpatrolled", "water" to "weather.water_temperatures", "hazards" to "hazards", "hazard" to "label", "yes" to "has_toilet=Toilets;has_parking=Parking;has_dogs_allowed=Dogs allowed",
        ),
        // Pictures taken within 200 m that name the place. A documented address; it wants to know who asks.
        "commons" to mapOf(
            "hosts" to "commons.wikimedia.org", "agent" to app.vela.core.VelaConfig.VELA_UA, "error" to "error", "mark" to "^{",
            "kinds" to "museum|gallery|\\bzoo|aquarium|\\bpark\\b|garden|palace|castle|cathedral|basilica|church|mosque|temple|shrine|synagogue|monument|landmark|memorial|attraction|hospital|university|stadium|" +
                "arena|theat|opera|library|station|bridge|tower|lighthouse|historic|square|town hall|city hall|observation|beach|mountain|peak|waterfall|\\blake",
            "urlFind" to "https://commons.wikimedia.org/w/api.php?action=query&format=json&generator=geosearch&ggscoord={LAT}%7C{LNG}&ggsradius=200&ggslimit=50&ggsnamespace=6&prop=imageinfo&iiprop=url%7Cextmetadata%7Cmime&iiurlwidth=1280" +
                "&iiextmetadatafilter=Artist%7CLicenseShortName%7CObjectName%7CCategories%7CImageDescription",
            "rows" to "query.pages", "photo" to "imageinfo.0.thumburl", "type" to "imageinfo.0.mime", "types" to "image/jpeg,image/png,image/webp", "filler" to "the,of,and,at,de,la,le",
            "words" to "title,imageinfo.0.extmetadata.ObjectName.value,imageinfo.0.extmetadata.Categories.value,imageinfo.0.extmetadata.ImageDescription.value",
            "author" to "imageinfo.0.extmetadata.Artist.value", "license" to "imageinfo.0.extmetadata.LicenseShortName.value",
        ),
    )
}
