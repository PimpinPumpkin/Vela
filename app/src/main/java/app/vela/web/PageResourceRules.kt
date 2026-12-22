package app.vela.web

import android.webkit.WebResourceRequest

/**
 * Subresources a data-only hidden page never needs: images, fonts and media. The popular-times
 * page ([WebPopularTimesFetcher]) loads google.com only to warm a session or run one same-origin
 * `fetch` of the Search result page; nothing is drawn (the view is hidden), so the logo, sprites,
 * icon fonts and thumbnails the page pulls in are requests Google counts and nobody reads. Scripts,
 * stylesheets and the page's own `fetch`/XHR calls are not matched by [skippable], so scripts can
 * still mint session cookies during a warm.
 *
 * Applied only by a page that opts in through [HiddenWebView.skipResource]; the reviews panel, the
 * photo walk and the departures page keep every resource.
 */
internal object PageResourceRules {
    private val IMAGE_EXT = setOf("png", "jpg", "jpeg", "gif", "webp", "avif", "svg", "ico", "bmp")
    private val FONT_EXT = setOf("woff", "woff2", "ttf", "otf", "eot")
    private val MEDIA_EXT = setOf("mp4", "webm", "m4a", "mp3", "ogg", "wav")
    private val IMAGE_HOSTS = listOf("googleusercontent.com", "ggpht.com")
    private val FONT_HOSTS = listOf("fonts.gstatic.com", "fonts.googleapis.com")

    fun skippable(req: WebResourceRequest): Boolean {
        if (req.isForMainFrame) return false
        val url = req.url ?: return false
        val accept = req.requestHeaders?.entries?.firstOrNull { it.key.equals("Accept", true) }?.value
        return skippableUrl(url.host.orEmpty(), url.path.orEmpty(), accept)
    }

    /** The Search fetch/navigation of the popular-times loader reads only the document text:
     *  script bundles, gstatic assets, async widgets and suggestions are never needed. Google's own
     *  pings (`gen_204`, `play.google.com/log`, the account bar) are not matched: a browser always
     *  sends them, and blocking them is the user's choice ([GoogleTelemetry]). */
    internal fun navNoise(host: String, path: String): Boolean {
        val h = host.lowercase()
        if (h.endsWith("gstatic.com")) return true
        return path.startsWith("/xjs/") || path.startsWith("/complete/") || path.startsWith("/async/") ||
            path.startsWith("/sgasync") || path.startsWith("/js/")
    }

    private val ADDRESS_TYPES = setOf("route", "street_address", "postal_code", "premise", "intersection")
    private val AREA_TYPES = setOf("locality", "country", "administrative_area_level_1", "administrative_area_level_2")

    private val STATION_TYPES = setOf("transit_station", "train_station", "subway_station", "tramway_station", "bus_station")

    private fun normalizedType(place: app.vela.core.model.Place): String? =
        place.placeType?.lowercase()?.removePrefix("searchresult.type_")

    /** Whether a Search page navigation (after a JS-required shell) is worth its requests: not when
     *  the place already has popular times (unless [wantLive] asks how busy it is right now), and not
     *  for a station, an address, a category-less area or a dropped pin. */
    fun navWanted(place: app.vela.core.model.Place, wantLive: Boolean = false): Boolean {
        if (!wantLive && place.popularTimes != null) return false
        val type = normalizedType(place)
        if (type in STATION_TYPES) return false
        if (type in ADDRESS_TYPES) return false
        if (type in AREA_TYPES && place.category.isNullOrBlank()) return false
        return !(place.featureId.isNullOrBlank() && place.category.isNullOrBlank())
    }

    /** Whether any hidden popular-times page is worth loading for [place]. A place with no category,
     *  no Google type token and no business signal (rating, review count, hours, phone, website) is
     *  a street address or dropped pin: it has no popular times, so the page would only burn requests. */
    fun popularPageWanted(place: app.vela.core.model.Place): Boolean {
        val type = normalizedType(place)
        if (type in ADDRESS_TYPES) return false
        if (type in AREA_TYPES && place.category.isNullOrBlank()) return false
        if (type != null) return true
        return !place.category.isNullOrBlank() ||
            place.rating != null || place.reviewCount != null || place.hours.isNotEmpty() ||
            !place.phone.isNullOrBlank() || !place.website.isNullOrBlank()
    }

    /** Pure core of [skippable], unit-tested without Android's Uri. */
    internal fun skippableUrl(host: String, path: String, accept: String?): Boolean {
        val h = host.lowercase()
        if (IMAGE_HOSTS.any { h == it || h.endsWith(".$it") }) return true
        if (FONT_HOSTS.contains(h)) return true
        val file = path.substringAfterLast('/')
        val ext = if (file.contains('.')) file.substringAfterLast('.').lowercase() else ""
        if (ext in IMAGE_EXT || ext in FONT_EXT || ext in MEDIA_EXT) return true
        return accept?.trimStart()?.startsWith("image/", ignoreCase = true) == true
    }
}
