package app.vela.core.indoor

/**
 * Maps OSM tenant tags to the PoiIcons group keys the map draws ("food", "cafe", "shop", "health",
 * "civic", "culture", "sport", "edu", "lodging", "fuel", "parking", "transit", "default"). `:core` cannot
 * call `PoiIcons` (it lives in `:app`), so the keys are duplicated here and pinned by a test.
 */
object IndoorPoiCategory {
    /** Every group key this object can return. */
    val GROUPS = setOf(
        "food", "cafe", "shop", "lodging", "fuel", "parking", "park", "health", "edu", "civic",
        "culture", "sport", "transit", "default",
    )

    private val AMENITY = mapOf(
        "restaurant" to "food", "fast_food" to "food", "bar" to "food", "pub" to "food",
        "food_court" to "food", "ice_cream" to "food", "biergarten" to "food",
        "cafe" to "cafe",
        "bank" to "civic", "atm" to "civic", "post_office" to "civic", "post_box" to "civic",
        "police" to "civic", "townhall" to "civic", "courthouse" to "civic",
        "community_centre" to "civic", "place_of_worship" to "civic",
        "pharmacy" to "health", "doctors" to "health", "dentist" to "health", "clinic" to "health",
        "hospital" to "health", "veterinary" to "health",
        "cinema" to "culture", "theatre" to "culture", "arts_centre" to "culture", "library" to "edu",
        "school" to "edu", "college" to "edu", "university" to "edu", "kindergarten" to "edu",
        "fuel" to "fuel", "charging_station" to "fuel",
        "parking" to "parking", "bicycle_parking" to "parking",
        "bus_station" to "transit", "ferry_terminal" to "transit",
        "fitness_centre" to "sport", "gym" to "sport",
    )

    private val SHOP_FOOD = setOf("bakery", "confectionery", "deli", "ice_cream", "beverages", "butcher", "greengrocer", "pastry", "chocolate", "tea")
    private val SHOP_CAFE = setOf("coffee")
    private val SHOP_HEALTH = setOf("pharmacy", "medical_supply", "hearing_aids")

    /** Tags that are not a tenant: street furniture and plant that OSM puts under amenity=*. */
    private val NOISE_AMENITY = setOf(
        "bench", "waste_basket", "waste_disposal", "recycling", "shelter", "vending_machine",
        "drinking_water", "bicycle_parking", "parking_space", "parking_entrance", "toilets",
        "lounger", "post_box", "telephone", "clock", "give_box", "luggage_locker", "charging_station",
    )

    /** True for an `amenity` value that is furniture, plant or a toilet rather than a labeled tenant. */
    fun isNoiseAmenity(amenity: String?): Boolean = amenity != null && amenity in NOISE_AMENITY

    /** True for a vacant or closed shop (`shop=vacant`, `disused:shop`...): a unit, not a tenant. */
    fun isVacant(tags: Map<String, String>): Boolean =
        tags["shop"] in setOf("vacant", "disused", "empty") ||
            tags.keys.any { it.startsWith("disused:") || it.startsWith("abandoned:") }

    /** The PoiIcons group for a tagged tenant: `amenity` first (a restaurant is food even inside a shop=mall
     *  row), then `shop`, then a name heuristic, then the shop group (a named unit in a mall is a store). */
    fun of(tags: Map<String, String>, name: String?): String {
        val amenity = tags["amenity"]
        if (amenity != null) AMENITY[amenity]?.let { return it }
        val shop = tags["shop"]
        if (shop != null) {
            return when (shop) {
                in SHOP_FOOD -> "food"
                in SHOP_CAFE -> "cafe"
                in SHOP_HEALTH -> "health"
                else -> "shop"
            }
        }
        tags["tourism"]?.let { if (it in setOf("hotel", "motel", "hostel")) return "lodging" }
        tags["leisure"]?.let { if (it in setOf("fitness_centre", "sports_centre")) return "sport" }
        return fromName(name)
    }

    /** Heuristic for a named `indoor=room` with no shop/amenity tag. Falls back to "shop". */
    fun fromName(name: String?): String {
        val n = name?.lowercase() ?: return "shop"
        fun any(vararg k: String) = k.any { it in n }
        return when {
            any("coffee", "cafe", "café", "espresso", "tea house", "teahouse", "bubble tea") -> "cafe"
            any("restaurant", "grill", "kitchen", "bistro", "pizza", "sushi", "noodle", "burger", "bakery",
                "ice cream", "creamery", "donut", "taco", "wok", "deli", "food", "bar ", "pub", "eatery",
                "juice", "smoothie", "pretzel", "fries", "chicken", "sandwich", "yogurt", "gelato") -> "food"
            any("pharmacy", "dental", "dentist", "clinic", "optical", "optometr", "health", "medical", "physio") -> "health"
            any("bank", "credit union", "atm", "post office", "guest services", "customer service", "information") -> "civic"
            any("cinema", "theatre", "theater", "museum", "gallery", "arcade") -> "culture"
            any("fitness", "gym", "yoga", "athletic", "sport") -> "sport"
            any("hotel", "inn ") -> "lodging"
            else -> "shop"
        }
    }
}
