package app.vela.core.placedata

import app.vela.core.model.AboutItem
import app.vela.core.model.AboutSection

/** The About items the keyless sources can state, each with Google's group title and item label. */
enum class AboutFeature(val group: String, val label: String) {
    DINE_IN("Service options", "Dine-in"),
    TAKEOUT("Service options", "Takeout"),
    DELIVERY("Service options", "Delivery"),
    OUTDOOR_SEATING("Service options", "Outdoor seating"),
    DRIVE_THROUGH("Service options", "Drive-through"),
    WHEELCHAIR("Accessibility", "Wheelchair-accessible entrance"),
    ALCOHOL("Offerings", "Alcohol"),
    BEER("Offerings", "Beer"),
    WINE("Offerings", "Wine"),
    COCKTAILS("Offerings", "Cocktails"),
    COFFEE("Offerings", "Coffee"),
    VEGETARIAN("Offerings", "Vegetarian options"),
    VEGAN("Offerings", "Vegan options"),
    HALAL("Offerings", "Halal food"),
    BREAKFAST("Dining options", "Breakfast"),
    LUNCH("Dining options", "Lunch"),
    DINNER("Dining options", "Dinner"),
    DESSERT("Dining options", "Dessert"),
    TABLE_SERVICE("Dining options", "Table service"),
    RESTROOM("Amenities", "Restroom"),
    WIFI("Amenities", "Wi-Fi"),
    RESERVATIONS("Planning", "Accepts reservations"),
    RESERVATIONS_REQUIRED("Planning", "Reservations required"),
    CREDIT_CARDS("Payments", "Credit cards"),
    DEBIT_CARDS("Payments", "Debit cards"),
    NFC("Payments", "NFC mobile payments"),
    CASH_ONLY("Payments", "Cash only"),
}

/**
 * Turns what the keyless sources say about a place (Apple Maps amenities, Bing's Details card, OpenStreetMap tags)
 * into Google's About groups, for a place whose Google reply carries none. Pure.
 *
 * Rules: an item appears only when a source states it; it is NOT offered only when a source says no explicitly
 * (never inferred from silence); when two sources disagree the item is left out; groups come in Google's order and
 * a group with no items is absent.
 */
object AboutFromSources {
    const val OSM_LABEL = "OpenStreetMap"

    /** Google's group order on the About tab. */
    val GROUP_ORDER = listOf(
        "Service options", "Popular for", "Accessibility", "Offerings", "Dining options", "Amenities",
        "Atmosphere", "Planning", "Payments",
    )

    /** The sources in the order their names are shown. */
    private val SOURCE_ORDER = listOf(PlaceDataSource.APPLE.label, PlaceDataSource.BING.label, PlaceDataSource.DUCKDUCKGO.label, OSM_LABEL)

    fun isAccessibility(title: String): Boolean =
        title.contains("accessib", ignoreCase = true) || title.contains("wheelchair", ignoreCase = true)

    /** Whether Google's own groups already say something besides the accessibility group. */
    fun hasFullGroups(about: List<AboutSection>): Boolean =
        about.any { !isAccessibility(it.title) && (it.entries.isNotEmpty() || it.items.isNotEmpty()) }

    /** Groups sorted into Google's order (unknown titles last, in their own order). */
    fun ordered(sections: List<AboutSection>): List<AboutSection> =
        sections.sortedBy { s -> GROUP_ORDER.indexOfFirst { it.equals(s.title, ignoreCase = true) }.let { if (it < 0) GROUP_ORDER.size else it } }

    class Built(val sections: List<AboutSection>, val sources: List<String>)

    /** "Apple Maps", "Apple Maps and OpenStreetMap", "Apple Maps, Bing and OpenStreetMap". */
    fun sourceLine(sources: List<String>): String = when (sources.size) {
        0 -> ""
        1 -> sources[0]
        else -> sources.dropLast(1).joinToString(", ") + " and " + sources.last()
    }

    /** [bySource] maps a source label to what it states. Items two sources contradict are dropped. */
    fun build(bySource: Map<String, Map<AboutFeature, Boolean>>): Built {
        val values = HashMap<AboutFeature, MutableSet<Boolean>>()
        for (m in bySource.values) for ((f, v) in m) values.getOrPut(f) { HashSet() }.add(v)
        val agreed = values.filterValues { it.size == 1 }.mapValues { it.value.first() }
        val sections = AboutFeature.entries.filter { it in agreed }.groupBy { it.group }.map { (title, feats) ->
            val items = feats.map { AboutItem(it.label, agreed.getValue(it)) }
            AboutSection(title, items.map { it.label }, items)
        }
        val used = SOURCE_ORDER.filter { s -> bySource[s].orEmpty().any { (f, v) -> agreed[f] == v } } +
            bySource.keys.filter { it !in SOURCE_ORDER && bySource[it].orEmpty().any { (f, v) -> agreed[f] == v } }
        return Built(ordered(sections), used)
    }

    /** One source's facts: later states of the same item that disagree cancel the item inside that source. */
    private class Facts {
        val map = LinkedHashMap<AboutFeature, Boolean>()
        private val clash = HashSet<AboutFeature>()
        fun put(f: AboutFeature, v: Boolean) {
            val old = map[f]
            if (old != null && old != v) clash += f else map[f] = v
        }
        fun done(): Map<AboutFeature, Boolean> = map.filterKeys { it !in clash }
    }

    /** Apple's `amenityV2` ids with their `amenityPresent` flag; ids it does not know are skipped. */
    fun fromApple(amenities: List<Pair<String, Boolean>>): Map<AboutFeature, Boolean> {
        val f = Facts()
        for ((id, present) in amenities) {
            val key = id.lowercase()
            fun set(vararg fs: AboutFeature) = fs.forEach { f.put(it, present) }
            // A "yes" for a part says nothing about the others, and a "no" for a part (no gender-neutral restroom) says nothing about the whole.
            when {
                key.endsWith("services.take_out") || key.endsWith("services.takeout") -> set(AboutFeature.TAKEOUT)
                key.endsWith("services.delivery") -> set(AboutFeature.DELIVERY)
                key.endsWith("outdoor_dining") || key.endsWith("outdoor_seating") -> set(AboutFeature.OUTDOOR_SEATING)
                key.endsWith("drive_through") || key.endsWith("drivethrough") -> set(AboutFeature.DRIVE_THROUGH)
                key.endsWith("wheelchair_accessible") -> set(AboutFeature.WHEELCHAIR)
                key.endsWith("barservice.beer_wine") -> { set(AboutFeature.BEER, AboutFeature.WINE); if (present) f.put(AboutFeature.ALCOHOL, true) }
                key.endsWith("barservice.full_bar") || key.endsWith("barservice.cocktails") -> { set(AboutFeature.COCKTAILS); if (present) f.put(AboutFeature.ALCOHOL, true) }
                key.endsWith("specialdiets.vegetarian") -> set(AboutFeature.VEGETARIAN)
                key.endsWith("specialdiets.vegan") -> set(AboutFeature.VEGAN)
                key.endsWith("specialdiets.halal") -> set(AboutFeature.HALAL)
                key.endsWith("mealoptions.breakfast") -> set(AboutFeature.BREAKFAST)
                key.endsWith("mealoptions.lunch") -> set(AboutFeature.LUNCH)
                key.endsWith("mealoptions.dinner") -> set(AboutFeature.DINNER)
                key.endsWith("mealoptions.dessert") -> set(AboutFeature.DESSERT)
                key.endsWith("accepts_reservations") -> set(AboutFeature.RESERVATIONS)
                key.endsWith("reservations.required") || key.endsWith("reservations_required") -> set(AboutFeature.RESERVATIONS_REQUIRED)
                key.contains("techfeatures.wifi") -> set(AboutFeature.WIFI)
                key.contains("crossbusiness.restrooms.") -> if (present) f.put(AboutFeature.RESTROOM, true)
                key.endsWith("payments.creditcard") -> set(AboutFeature.CREDIT_CARDS)
                key.endsWith("payments.debitcard") -> set(AboutFeature.DEBIT_CARDS)
                key.endsWith("payments.applepay") || key.endsWith("payments.contactless_pay") -> set(AboutFeature.NFC)
                key.endsWith("payments.cash_only") -> set(AboutFeature.CASH_ONLY)
            }
        }
        return f.done()
    }

    /** Bing's Details card lists only what a place offers (check marks): every label is an offered item. */
    fun fromBing(labels: List<String>): Map<AboutFeature, Boolean> {
        val f = Facts()
        for (raw in labels) when (raw.trim().lowercase()) {
            "pick-up", "pickup", "takeout" -> f.put(AboutFeature.TAKEOUT, true)
            "delivery" -> f.put(AboutFeature.DELIVERY, true)
            "dine-in" -> f.put(AboutFeature.DINE_IN, true)
            "outdoor seating" -> f.put(AboutFeature.OUTDOOR_SEATING, true)
            "drive-through" -> f.put(AboutFeature.DRIVE_THROUGH, true)
            "accessible", "wheelchair accessible" -> f.put(AboutFeature.WHEELCHAIR, true)
            "serves alcohol" -> f.put(AboutFeature.ALCOHOL, true)
            "serves beer" -> f.put(AboutFeature.BEER, true)
            "serves wine" -> f.put(AboutFeature.WINE, true)
            "serves cocktails" -> f.put(AboutFeature.COCKTAILS, true)
            "serves coffee" -> f.put(AboutFeature.COFFEE, true)
            "vegetarian options" -> f.put(AboutFeature.VEGETARIAN, true)
            "vegan options" -> f.put(AboutFeature.VEGAN, true)
            "halal food" -> f.put(AboutFeature.HALAL, true)
            "breakfast" -> f.put(AboutFeature.BREAKFAST, true)
            "lunch" -> f.put(AboutFeature.LUNCH, true)
            "dinner" -> f.put(AboutFeature.DINNER, true)
            "dessert" -> f.put(AboutFeature.DESSERT, true)
            "table service" -> f.put(AboutFeature.TABLE_SERVICE, true)
            "restroom", "restrooms" -> f.put(AboutFeature.RESTROOM, true)
            "wi-fi", "free wi-fi" -> f.put(AboutFeature.WIFI, true)
            "accepts reservations", "reservations" -> f.put(AboutFeature.RESERVATIONS, true)
            "reservations required" -> f.put(AboutFeature.RESERVATIONS_REQUIRED, true)
            "credit cards" -> f.put(AboutFeature.CREDIT_CARDS, true)
            "debit cards" -> f.put(AboutFeature.DEBIT_CARDS, true)
            "nfc mobile payments" -> f.put(AboutFeature.NFC, true)
            "cash only" -> f.put(AboutFeature.CASH_ONLY, true)
        }
        return f.done()
    }

    /** OpenStreetMap tags; the values are explicit yes / no, so a "no" is a real NOT offered mark. */
    fun fromOsm(tags: Map<String, String>): Map<AboutFeature, Boolean> {
        val f = Facts()
        fun yn(key: String, feature: AboutFeature, yes: Set<String> = setOf("yes"), no: Set<String> = setOf("no")) {
            when (tags[key]?.trim()?.lowercase()) { in yes -> f.put(feature, true); in no -> f.put(feature, false) }
        }
        yn("takeaway", AboutFeature.TAKEOUT, setOf("yes", "only"))
        yn("delivery", AboutFeature.DELIVERY)
        yn("outdoor_seating", AboutFeature.OUTDOOR_SEATING)
        yn("drive_through", AboutFeature.DRIVE_THROUGH)
        yn("diet:vegetarian", AboutFeature.VEGETARIAN, setOf("yes", "only"))
        yn("diet:vegan", AboutFeature.VEGAN, setOf("yes", "only"))
        yn("diet:halal", AboutFeature.HALAL, setOf("yes", "only"))
        yn("wheelchair", AboutFeature.WHEELCHAIR, setOf("yes", "designated"))
        yn("toilets", AboutFeature.RESTROOM)
        yn("alcohol", AboutFeature.ALCOHOL)
        yn("payment:credit_cards", AboutFeature.CREDIT_CARDS)
        yn("payment:debit_cards", AboutFeature.DEBIT_CARDS)
        yn("payment:contactless", AboutFeature.NFC)
        yn("internet_access", AboutFeature.WIFI, setOf("wlan", "wifi", "yes"))
        when (tags["reservation"]?.trim()?.lowercase()) {
            "yes", "recommended" -> f.put(AboutFeature.RESERVATIONS, true)
            "required" -> { f.put(AboutFeature.RESERVATIONS, true); f.put(AboutFeature.RESERVATIONS_REQUIRED, true) }
            "no" -> f.put(AboutFeature.RESERVATIONS, false)
        }
        if (tags["payment:cash"]?.trim()?.lowercase() == "only") f.put(AboutFeature.CASH_ONLY, true)
        if (tags["cuisine"]?.split(';')?.any { it.trim().equals("coffee_shop", ignoreCase = true) } == true) f.put(AboutFeature.COFFEE, true)
        return f.done()
    }

    /** DuckDuckGo Local's `amenities` object (`outdoor_seating`, `restaurant_takeout`, `wifi_free`, ...). */
    fun fromDuckDuckGo(amenities: Map<String, Boolean>): Map<AboutFeature, Boolean> {
        val f = Facts()
        for ((rawKey, present) in amenities) {
            when (rawKey.trim().lowercase()) {
                "restaurant_takeout", "takeout" -> f.put(AboutFeature.TAKEOUT, present)
                "restaurant_delivery", "delivery" -> f.put(AboutFeature.DELIVERY, present)
                "outdoor_seating" -> f.put(AboutFeature.OUTDOOR_SEATING, present)
                "drive_thru", "drive_through" -> f.put(AboutFeature.DRIVE_THROUGH, present)
                "wheelchair_accessible" -> f.put(AboutFeature.WHEELCHAIR, present)
                "wifi_free" -> if (present) f.put(AboutFeature.WIFI, true)
                "wifi_paid" -> if (present) f.put(AboutFeature.WIFI, true)
                "accepts_credit_cards", "credit_cards" -> f.put(AboutFeature.CREDIT_CARDS, present)
                "reservations", "accepts_reservations" -> f.put(AboutFeature.RESERVATIONS, present)
                "alcohol", "full_bar" -> f.put(AboutFeature.ALCOHOL, present)
                "beer_and_wine" -> {
                    f.put(AboutFeature.BEER, present)
                    f.put(AboutFeature.WINE, present)
                    if (present) f.put(AboutFeature.ALCOHOL, true)
                }
            }
        }
        return f.done()
    }
}
