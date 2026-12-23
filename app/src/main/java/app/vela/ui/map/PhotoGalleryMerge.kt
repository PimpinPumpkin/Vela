package app.vela.ui.map

import app.vela.core.model.Photo

/**
 * The gallery a finished page walk leaves on the place sheet. The walk replaced whatever the photo
 * RPC had put there, so a limited Google page (which offers only its overview photos) shrank a
 * 10-photo strip to one. Now both sets are kept: the category-tagged one first when only one side
 * is tagged, otherwise the larger one first, then the other's photos it lacks, deduped by image id
 * (the URL path up to the size suffix).
 */
internal fun mergePhotoGallery(shown: List<Photo>, walked: List<Photo>): List<Photo> {
    if (walked.isEmpty()) return shown
    if (shown.isEmpty()) return walked
    val walkTagged = walked.any { it.category != null }
    val walkFirst = if (walkTagged != shown.any { it.category != null }) walkTagged else walked.size >= shown.size
    val (first, second) = if (walkFirst) walked to shown else shown to walked
    // One entry per image id: the first one wins, but takes the post date or category from a duplicate when it has none.
    return (first + second).groupBy { imageKey(it.url) }.values.map { g ->
        g.first().let { f -> f.copy(postedText = f.postedText ?: g.firstNotNullOfOrNull { it.postedText }, category = f.category ?: g.firstNotNullOfOrNull { it.category }) }
    }
}

/** The image id of a photo URL: its path up to the size suffix, without the host. The photo RPC and the page walk
 *  can name one image on different shards (`lh3` and `lh5`), which would otherwise keep both copies. */
internal fun imageKey(url: String): String = url.substringAfter("://").substringAfter('/').substringBefore('=').substringBefore('?')

/** Marks a photo-page cursor as Google Search's pager ([app.vela.core.data.google.parse.SearchPhotosParser]) in
 *  `MapUiState.photosNextToken`, which also holds the Maps `hspqX` cursor; the two are not interchangeable. */
internal const val SEARCH_PHOTO_TOKEN_PREFIX = "s~"

/** The credit for a photo that is not Google's, or null for one that is. */
internal fun photoCredit(url: String): String? {
    val host = url.substringAfter("://").substringBefore('/').lowercase()
    return when {
        host.endsWith("bing.com") -> "Photo: Bing"
        host.endsWith("mzstatic.com") || host.endsWith("4sqi.net") -> "Photo: Apple Maps"
        // Its licenses ask for the author and the license beside the picture.
        host.endsWith("wikimedia.org") -> "Photo: " + (PhotoCredits.of(url)?.author ?: "Wikimedia Commons")
        else -> null
    }
}
