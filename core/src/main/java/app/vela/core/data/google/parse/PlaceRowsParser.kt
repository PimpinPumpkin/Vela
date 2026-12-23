package app.vela.core.data.google.parse

import app.vela.core.config.Calibration
import app.vela.core.data.google.arr
import app.vela.core.data.google.at
import app.vela.core.data.google.dbl
import app.vela.core.data.google.int
import app.vela.core.data.google.str
import app.vela.core.model.CustomerParking
import app.vela.core.model.LatLng
import app.vela.core.model.PlaceRows
import app.vela.core.model.PlaceRowsStore
import app.vela.core.model.SimilarHotel
import kotlinx.serialization.json.JsonElement

/**
 * Rows of the place page from the place record that search and details replies already carry (SPEC 5.4, Place sheet; fixtures under
 * `google/rows`). No request of its own.
 */
internal object PlaceRowsParser {
    fun learn(entries: List<JsonElement>, paths: Map<String, List<Int>>) {
        val fid = (paths["featureId"] ?: Calibration.DEFAULT_PATHS["featureId"])?.toIntArray() ?: return
        for (e in entries) {
            val id = e.at(*fid).str() ?: continue
            val node = e.at(1) ?: continue
            PlaceRowsStore.learn(id, read(node))
        }
    }

    fun read(node: JsonElement): PlaceRows = PlaceRows(
        tableUrl = node.at(46, 0, 0).str()?.takeIf { it.startsWith("http", ignoreCase = true) },
        localAddress = node.at(183, 0).arr()?.firstOrNull { it.at(0).int() == LOCAL_ADDRESS }?.at(1, 0, 0).str()?.trim()?.ifBlank { null },
        country = (node.at(183, 1, 6).str() ?: node.at(243).str())?.trim()?.uppercase()?.takeIf { it.length == 2 },
        parking = parking(node),
        amenities = node.at(64, 2).arr()?.mapNotNull { a ->
            if (a.at(3).int() != 1) return@mapNotNull null
            (a.at(4).int() ?: return@mapNotNull null) to (a.at(2).str()?.trim()?.ifBlank { null } ?: return@mapNotNull null)
        }.orEmpty(),
        lgbtqFriendly = node.at(196, 3).arr()?.firstOrNull { it.at(1, 3).str()?.contains("lgbtq_friendly") == true }?.at(1, 1, 0).str()?.trim()?.ifBlank { null },
        similarHotels = node.at(35, 29, 0).arr()?.mapNotNull(::hotel).orEmpty(),
    )

    /** A lot or garage of the place in its attributes. Street and valet parking are no customer parking. */
    private fun parking(node: JsonElement): CustomerParking? {
        val ids = node.at(100, 1).arr()?.flatMap { it.at(2).arr().orEmpty() }?.filter { it.at(2, 0).int() == 1 }
            ?.mapNotNull { it.at(0).str()?.substringAfterLast('/') }?.filter { it.startsWith("has_parking_lot") || it.startsWith("has_parking_garage") }.orEmpty()
        if (ids.isEmpty()) return null
        val free = ids.any { it.endsWith("_free") }
        val paid = ids.any { it.endsWith("_paid") }
        return CustomerParking(if (free == paid) null else free)
    }

    private fun hotel(e: JsonElement): SimilarHotel? {
        return SimilarHotel(
            featureId = e.at(0, 2).str() ?: return null,
            name = e.at(0, 4).str() ?: return null,
            location = LatLng(e.at(0, 3, 2).dbl() ?: return null, e.at(0, 3, 3).dbl() ?: return null),
            rating = e.at(0, 7).dbl(),
            reviewCount = e.at(0, 8).int(),
            photoUrl = e.at(0, 6, 0, 2, 1).str()?.takeIf { it.contains("googleusercontent") }?.let { it.substringBeforeLast("=w") + "=w500-h270-k-no" },
            line = e.at(1).str()?.trim()?.ifBlank { null },
            price = e.at(3).str()?.trim()?.ifBlank { null },
        )
    }

    /** The kind of the address line in the place's own language, in the record's list of address forms. */
    private const val LOCAL_ADDRESS = 5
}
