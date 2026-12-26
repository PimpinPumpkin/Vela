package app.vela.core.inspect

import java.util.Locale

/**
 * Whether a place is one a food-safety authority inspects, read from its category words and Google's type token. A pure list of its own: the map icon
 * grouping (PoiIcons.groupFor) draws icons and misses real food places ("Bar", bagel shop, caterer), so the inspection row does not ask it.
 */
object InspectionFoodPlace {
    private val WORDS = setOf(
        "restaurant", "restaurants", "cafe", "cafes", "coffee", "espresso", "tea", "bar", "bars", "pub", "pubs", "tavern", "brewery", "brewpub", "taproom",
        "bakery", "bakeries", "bagel", "donut", "doughnut", "pastry", "patisserie", "bistro", "brasserie", "diner", "eatery", "canteen", "cafeteria",
        "pizzeria", "pizza", "burger", "sandwich", "sub", "deli", "delicatessen", "butcher", "butchers", "grocery", "supermarket", "greengrocer",
        "caterer", "catering", "takeaway", "takeout", "delivery", "juice", "smoothie", "dessert", "desserts", "candy", "chocolate", "chocolatier",
        "confectionery", "gelato", "creamery", "sushi", "ramen", "noodle", "steakhouse", "barbecue", "bbq", "grill", "kebab", "taqueria", "tacos",
        "buffet", "food", "snack", "fishmonger", "seafood", "dumpling", "winery", "izakaya", "trattoria", "cantina", "gastropub", "chippy",
        "hotdog", "wings", "chicken", "ice", "frozen", "yogurt", "yoghurt", "lounge", "market",
        "cuisine", // a category such as "European Cuisine" or "Asian Cuisine"
    )
    private val TWO_WORD = listOf("hot pot", "hot dog", "fast food", "food truck", "food court", "ice cream", "frozen yogurt", "meal takeaway", "meal delivery", "convenience store")
    /** Food words of the scripts that have no spaces between words ("火鍋餐廳" is a hot pot restaurant): a category in the listing's own language is matched as text. */
    private val NATIVE_FOOD = listOf(
        "餐廳", "餐厅", "餐館", "餐馆", "火鍋", "火锅", "咖啡", "麵包", "面包", "小吃", "酒吧", "茶館", "茶馆",
        "रेस्तरां", "रेस्टुरेन्ट", "रेष्टुरेन्ट", "भोजनालय", "क्याफे", "कैफ़े", "कैफे", "बेकरी", // a map in English shows these for Nepal and Bangladesh all the same (seen 2026-12-25)
        "রেস্তোরাঁ", "রেস্তোঁরা", "রেস্তোরা", "রেস্টুরেন্ট", "ক্যাফে", "বেকারি",
        "レストラン", "カフェ", "居酒屋", "ラーメン", "식당", "카페", "레스토랑",
    )
    private val NOT_FOOD = setOf("barber", "barbershop", "pet", "gas", "hardware", "flea", "stock", "farmers", "bank", "association", "furniture", "tire", "tires", "car", "auto", "laundry", "pharmacy")
    private val LODGING = setOf("hotel", "motel", "inn", "resort", "hostel", "lodging", "guest", "bnb")
    private val NATIVE_LODGING = listOf(
        "विश्रामालय", "होटल", "होटेल", "हॉटेल", "लज", "लॉज", "रिसोर्ट", "रिज़ॉर्ट", "होमस्टे", "अतिथि", "হোটেল", "রিসোর্ট", "রিসর্ট", "লজ", "অতিথি", "হোমস্টে", "სასტუმრო",
    )
    private val LODGING_TOKENS = setOf("LODGING", "HOTEL", "MOTEL", "RESORT", "HOSTEL", "GUEST", "INN")
    private val TYPE_TOKENS = setOf(
        "RESTAURANT", "CAFE", "BAR", "BAKERY", "FOOD", "MEAL", "BREWERY", "PUB", "SUPERMARKET", "GROCERY", "CATERER", "DELI", "PIZZA", "COFFEE", "DESSERT", "ICE",
    )

    /** [categories] are the place's category strings (any of them may be null); [googleType] is the reply's `SearchResult.TYPE_*` token. */
    fun isFoodPlace(categories: List<String?>, googleType: String?): Boolean {
        googleType?.let { t ->
            val toks = t.removePrefix("SearchResult.").split('_', '.').filter { it.isNotEmpty() && it != "TYPE" }
            if (toks.any { it in TYPE_TOKENS } && toks.none { it == "LODGING" || it == "HOTEL" }) return true
        }
        return categories.any { c -> c != null && categoryIsFood(c) }
    }

    fun isFoodPlace(category: String?, googleType: String?): Boolean = isFoodPlace(listOf(category), googleType)

    /** A hotel, resort or guest house that is no food place by [isFoodPlace]: some hygiene lists hold hotels, and those lists are read for it ([FoodInspections.listed]). */
    fun isLodging(category: String?, googleType: String?): Boolean {
        if (googleType != null && googleType.removePrefix("SearchResult.").split('_', '.').any { it in LODGING_TOKENS }) return true
        val text = category?.lowercase(Locale.ROOT) ?: return false
        return NATIVE_LODGING.any { it in text } || text.split(Regex("[^\\p{L}\\p{N}]+")).any { it in LODGING }
    }

    /** Why the place sheet does not ask for an inspection at all (logged as one VelaInspect line), or null when it does. */
    fun skipReason(on: Boolean, offline: Boolean, lowData: Boolean, pin: Boolean, food: Boolean): String? = when {
        !on -> "setting off"
        offline -> "offline"
        lowData -> "low data"
        pin -> "not a place (pin)"
        !food -> "not a food place"
        else -> null
    }

    internal fun categoryIsFood(raw: String): Boolean {
        val text = raw.lowercase(Locale.ROOT).replace(Regex("[^\\p{L}\\p{N}]+"), " ").trim()
        if (text.isEmpty()) return false
        // on the text as it came: the vowel signs of an Indic script are no letters and are gone from [text]
        if (NATIVE_FOOD.any { it in text || it in raw }) return true
        val words = text.split(' ')
        // a hotel is food only when it is also typed as a restaurant, a bar or a cafe
        if (words.any { it in LODGING } && words.none { it in setOf("restaurant", "restaurants", "cafe", "bar", "pub") }) return false
        if (words.any { it in NOT_FOOD } && words.none { it in setOf("restaurant", "restaurants", "cafe", "bakery", "deli") }) return false
        if (TWO_WORD.any { it in text }) return true
        // "market" and "lounge" alone are too loose ("Flea market", "Airport lounge"): they count only beside a food word
        val strong = words.filter { it != "market" && it != "lounge" && it != "ice" && it != "frozen" && it != "food" }
        if (strong.any { it in WORDS }) return true
        return words.contains("food") && words.none { it == "bank" || it == "pantry" }
    }
}
