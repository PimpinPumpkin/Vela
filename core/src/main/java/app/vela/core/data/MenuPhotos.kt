package app.vela.core.data

import app.vela.core.data.google.arr
import app.vela.core.data.google.str
import app.vela.core.model.MenuItem
import app.vela.core.model.MenuSection
import app.vela.core.model.Photo
import app.vela.core.model.PlaceMenu
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.jsonObject
import java.net.URI

/** Photos and structured menu data from the gallery and the place's Search panel. */
object MenuPhotos {
    private val SIZE_SUFFIX = Regex("=[wshpc]\\d+[^=]*$")
    private val SKIP_PHOTO = Regex("""streetviewpixels|/a[/-]|ACg8oc|ALV-""")
    private val POSTCODE = Regex("""^\d{4,6}\s+|\s+\d{4,6}$""")
    private val SECTION_BREAK = Regex("""\s+[-–]\s+""")
    private val SPACES = Regex("""\s+""")
    private val PRICE_PATTERN = Regex(
        """^(?:[€$£¥₹₩₪₽₺₱฿₫]|CHF|USD|EUR|GBP|CAD|AUD|NZD|JPY|CNY|KRW|INR|PLN|CZK|SEK|NOK|DKK|RON|HUF|BRL|MXN|SGD|HKD|TWD|THB|ZAR|AED|SAR|CA\$|US\$|A\$|HK\$|S\$|R\$|Rs\.?|kr\.?|zł|Kč|Ft)\s*\d[\d.,\s]*$""" +
            """|^\d[\d.,\s]*(?:[€$£¥₹₩₪₽₺₱฿₫]|CHF|EUR|USD|GBP|PLN|CZK|SEK|NOK|DKK|RON|HUF|kr\.?|zł|Kč|Ft)$""",
        RegexOption.IGNORE_CASE,
    )

    private inline fun merge(existing: List<Photo>, incoming: List<Photo>, combine: (Photo, Photo) -> Photo): Collection<Photo> {
        val photos = linkedMapOf<String, Photo>()
        for (p in existing + incoming) {
            val id = p.url.substringBefore('=')
            photos[id] = photos[id]?.let { combine(it, p) } ?: p
        }
        return photos.values
    }

    /** Named highlights lead even when the visitor gallery arrived first. */
    fun mergeDishes(existing: List<Photo>, incoming: List<Photo>): List<Photo> =
        merge(existing, incoming) { old, new ->
            Photo(
                url = if (new.dishName != null) new.url else old.url,
                postedText = old.postedText ?: new.postedText,
                category = old.category ?: new.category,
                dishName = old.dishName ?: new.dishName,
                popular = old.popular || new.popular,
            )
        }.sortedBy { it.dishName == null }

    fun mergeMenuPages(existing: List<Photo>, incoming: List<Photo>): List<Photo> =
        merge(existing, incoming) { old, new ->
            if (old.postedText == null && new.postedText != null) old.copy(postedText = new.postedText) else old
        }.toList()

    data class MergedGallery(
        val urls: List<String>,
        val dates: List<String?>,
        val categories: List<String?>,
    )

    fun shouldShowMenuTab(
        resolving: Boolean,
        photosHeld: Boolean,
        loadPhotos: Boolean,
        isFoodPlace: Boolean,
        hasMenuPhotos: Boolean,
        hasMenuUrl: Boolean,
        hasMenuSections: Boolean = false,
        canLoadCategories: Boolean,
        currentlyOnMenu: Boolean,
    ): Boolean {
        if (resolving) return false
        if (hasMenuUrl || hasMenuSections) return true
        if (!loadPhotos) return false
        if (hasMenuPhotos) return true
        if (photosHeld) return false
        return isFoodPlace && (canLoadCategories || currentlyOnMenu)
    }

    /** Include the locality for chains, unless it is already in the name. */
    fun buildSearchMenuQuery(name: String, address: String?): String {
        val clean = name.trim().ifEmpty { return "" }
        val parts = address.orEmpty().split(',').map { it.trim() }.filter { it.isNotEmpty() }
        val locality = (parts.getOrNull(1) ?: parts.firstOrNull()).orEmpty().replace(POSTCODE, "").trim()
        val city = locality.substringBefore('-').trim()
        if (locality.length < 2 || locality.none(Char::isLetter) || clean.contains(locality, ignoreCase = true) ||
            (city.length >= 4 && clean.contains(city, ignoreCase = true))
        ) return "$clean menu"
        return "$clean $locality menu"
    }

    private fun clean(text: String) = text.replace('\u00A0', ' ').replace(SPACES, " ").trim()

    fun splitSectionHeading(raw: String): Pair<String, String?> {
        val title = clean(raw)
        val parts = title.split(SECTION_BREAK, limit = 2)
        return if (parts.size == 2 && parts[1].length >= 12) parts[0] to parts[1] else title to null
    }

    fun parseMenuLeaves(leaves: List<String>, photoUrl: String? = null): MenuItem? {
        var name: String? = null
        var price: String? = null
        var popular = false
        val description = mutableListOf<String>()
        for (leaf in leaves) {
            val text = leaf.replace('\u00A0', ' ').trim()
            when {
                text.isEmpty() -> continue
                text.equals("popular", ignoreCase = true) -> popular = true
                name == null -> name = text
                price == null && text.length <= 24 && PRICE_PATTERN.matches(text) -> price = text
                !text.equals(name, ignoreCase = true) -> description += text
            }
        }
        return MenuItem(
            name = name ?: return null, description = description.joinToString(" · ").ifBlank { null },
            price = price, popular = popular, photoUrl = validPhotoUrl(photoUrl, "=w300-h300-k-no"),
        )
    }

    fun parseSearchMenuPayload(rawJson: String): PlaceMenu {
        val obj = runCatching { Json.parseToJsonElement(rawJson).jsonObject }.getOrNull() ?: return PlaceMenu()
        val pages = obj["menuPages"].arr().orEmpty().mapNotNull {
            validPhotoUrl(it.str(), "=w1024-h768")?.let { url -> Photo(url) }
        }
        val highlights = obj["highlights"].arr().orEmpty().mapNotNull { el ->
            val dish = el as? JsonObject ?: return@mapNotNull null
            val url = validPhotoUrl(dish["img"].str(), "=w600-h750-k-no") ?: return@mapNotNull null
            val name = dish["name"].str()?.replace('\u00A0', ' ')?.trim()?.ifBlank { null }
            Photo(url, dishName = name, popular = (dish["popular"] as? JsonPrimitive)?.booleanOrNull == true)
        }
        return PlaceMenu(
            menuUrl = validHttpUrl(obj["menuUrl"].str()),
            provider = obj["provider"].str()?.let(::clean)?.ifBlank { null },
            menuPages = pages.distinctBy { it.url.substringBefore('=') },
            highlights = highlights.distinctBy { it.url.substringBefore('=') },
            sections = obj["sections"].arr().orEmpty().mapNotNull { section(it as? JsonObject ?: return@mapNotNull null) },
        )
    }

    private fun section(obj: JsonObject): MenuSection? {
        val raw = obj["title"].str()?.trim()?.takeIf { it.isNotBlank() } ?: return null
        val (title, subtitle) = splitSectionHeading(raw)
        val items = obj["items"].arr().orEmpty().mapNotNull { el ->
            val item = el as? JsonObject ?: return@mapNotNull null
            parseMenuLeaves(item["leaves"].arr().orEmpty().mapNotNull { it.str() }, item["img"].str())
        }
        return if (items.isEmpty()) null else MenuSection(title, subtitle, items)
    }

    private fun httpUri(value: String?): URI? = value?.trim()?.let { runCatching { URI(it) }.getOrNull() }
        ?.takeIf { (it.scheme == "https" || it.scheme == "http") && !it.host.isNullOrEmpty() }

    fun validHttpUrl(value: String?): String? = httpUri(value)?.toString()

    private fun validPhotoUrl(value: String?, sizeSuffix: String): String? {
        val uri = httpUri(value) ?: return null
        if (uri.host != "googleusercontent.com" && !uri.host.endsWith(".googleusercontent.com")) return null
        val url = uri.toString()
        if (SKIP_PHOTO.containsMatchIn(url)) return null
        return url.replace(SIZE_SUFFIX, "") + sizeSuffix
    }

    /** Incoming gallery order first, then the older photos the partial gallery did not reach.
     *  A missing date or category never erases an earlier value for the same image. */
    fun mergeCategorized(
        existingUrls: List<String>,
        existingDates: List<String?>,
        existingCategories: List<String?>,
        incoming: List<Photo>,
        incomingDates: List<String?>,
    ): MergedGallery {
        class Entry(val url: String, val date: String? = null, val category: String? = null) {
            var oldIndex = -1
        }
        val merged = LinkedHashMap<String, Entry>(maxOf(existingUrls.size, incoming.size))
        incoming.forEachIndexed { i, photo ->
            val key = photo.url.substringBefore('=')
            val previous = merged[key]
            val date = incomingDates.getOrNull(i) ?: photo.postedText ?: previous?.date
            merged[key] = Entry(photo.url, date, photo.category ?: previous?.category)
        }
        // Only the first old copy of a photo can supply missing metadata.
        existingUrls.forEachIndexed { i, url ->
            val entry = merged.getOrPut(url.substringBefore('=')) { Entry(url) }
            if (entry.oldIndex < 0) entry.oldIndex = i
        }
        return MergedGallery(
            merged.values.map { it.url },
            merged.values.map { it.date ?: existingDates.getOrNull(it.oldIndex) },
            merged.values.map { it.category ?: existingCategories.getOrNull(it.oldIndex) },
        )
    }
}
