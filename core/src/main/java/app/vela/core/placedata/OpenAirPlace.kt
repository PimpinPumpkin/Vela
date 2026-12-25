package app.vela.core.placedata

/**
 * Open-air natural or public spaces (beach, park without gates, mountain, viewpoint, square, neighborhood):
 * Google shows no hours row for them when none is listed, so the sheet must not say "Hours not listed" either.
 * Decided from Google's English category only; a business word vetoes (amusement park, resort, parking...).
 */
object OpenAirPlace {
    private val OPEN_AIR = Regex(
        """beach|\bpark\b|mountain|\bpeak\b|\bsummit\b|\bvolcano|viewpoint|scenic|lookout|overlook|\bsquare\b|\bplaza\b|neighbou?rhood|\bcove\b|\bbay\b|\blake\b|\bfjord\b|waterfall|nature reserve|hiking area|\btrail\b|\bcliff|\bcanyon|\bisland\b|\bplayground\b|\bpromenade\b|\bpier\b|boardwalk|\bglacier\b|\bforest\b|\bmeadow\b|\bdunes?\b|\bwaterfront""",
        RegexOption.IGNORE_CASE,
    )
    private val BUSINESS = Regex(
        """amusement|theme park|water park|trailer|\brv\b|mobile home|car park|parking|business park|industrial|office|park and ride|park & ride|\bzoo\b|safari|resort|hotel|restaurant|\bbar\b|\bcafe\b|club|museum|school|rental|shop|store|campground|golf|ski |skate""",
        RegexOption.IGNORE_CASE,
    )

    fun isOpenAir(category: String?): Boolean {
        val c = category?.trim()?.takeIf { it.isNotEmpty() } ?: return false
        return OPEN_AIR.containsMatchIn(c) && !BUSINESS.containsMatchIn(c)
    }
}
