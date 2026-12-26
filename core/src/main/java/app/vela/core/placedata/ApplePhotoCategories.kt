package app.vela.core.placedata

import java.time.Instant
import java.time.ZoneOffset

/** Apple's photo categories and dates, written the way the Photos tab's chips and captions read them. */
internal object ApplePhotoCategories {
    private const val APPLE_EPOCH_OFFSET = 978_307_200L

    /** The chip name for a CATEGORIZED_PHOTOS group: Google's words for the two it shares, Apple's own name for the rest; null for the all-photos group. */
    fun label(id: String?, name: String?): String? {
        if (id == null || id == "all_photos") return null
        return when (id) {
            "foodanddrink" -> "Food & drink"
            "atmosphere" -> "Vibe"
            "exterior" -> "Exterior"
            "from_owner" -> "By owner"
            else -> name?.trim()?.takeIf { it.isNotEmpty() } ?: id.replace('_', ' ').replaceFirstChar { it.uppercase() }
        }
    }

    /** Apple's `dateAdded` (seconds from 2001-01-01 UTC) as the ISO day the gallery stores ("2024-04-18"); null for none. */
    fun isoDate(seconds: Double?): String? {
        if (seconds == null || !seconds.isFinite() || seconds <= 0.0) return null
        return Instant.ofEpochSecond(seconds.toLong() + APPLE_EPOCH_OFFSET).atZone(ZoneOffset.UTC).toLocalDate().toString()
    }
}
