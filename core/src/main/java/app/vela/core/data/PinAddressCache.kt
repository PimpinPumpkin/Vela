package app.vela.core.data

import app.vela.core.model.LatLng
import app.vela.core.model.Place
import app.vela.core.util.AtomicFiles
import java.io.File
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json

/**
 * Earlier answers of the reverse geocode (a dropped pin's address and the like,
 * [app.vela.core.data.google.GoogleMapsDataSource.reverseGeocode]), kept on the phone so a second
 * look at the same spot asks no service. Nominatim's usage policy asks apps to cache.
 *
 * Keyed on the point rounded to 1/[CELLS_PER_DEG] of a degree (11 m north to south, 9 m east to
 * west at Davis). An answer is kept [MAX_AGE_MS]; past [MAX_ENTRIES] answers the oldest go
 * first. Only answers are stored, never a failure. One JSON file in the app's cache folder,
 * written whole on each new answer; a file that does not parse reads as empty. Safe to call from
 * any thread.
 */
class PinAddressCache(
    private val file: File,
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val maxEntries: Int = MAX_ENTRIES,
) {
    @Serializable
    internal data class Entry(
        val key: String,
        val savedAtMs: Long,
        val name: String,
        val address: String? = null,
        val atLat: Double? = null,
        val atLng: Double? = null,
    )

    private val lock = Any()

    /** Oldest first. Read from [file] on first use, under [lock] only. */
    private var entries: LinkedHashMap<String, Entry>? = null

    /** The answer kept for [at]'s cell, as a pin at [at], or null when none is kept or it is too old. */
    fun get(at: LatLng): Place? = synchronized(lock) {
        val map = loaded()
        val key = keyOf(at)
        val e = map[key] ?: return null
        if (clock() - e.savedAtMs > MAX_AGE_MS) {
            map.remove(key)
            return null
        }
        val matched = if (e.atLat != null && e.atLng != null) LatLng(e.atLat, e.atLng) else null
        Place(id = "pin:${at.lat},${at.lng}", name = e.name, location = at, address = e.address, addressAt = matched)
    }

    /** Keeps [place], the answer for [at], replacing any older one for the same cell. */
    fun put(at: LatLng, place: Place) = synchronized(lock) {
        val map = loaded()
        val key = keyOf(at)
        map.remove(key)
        map[key] = Entry(key, clock(), place.name, place.address, place.addressAt?.lat, place.addressAt?.lng)
        trim(map)
        save(map)
    }

    /** Forgets every answer, on disk too. */
    fun clear() = synchronized(lock) {
        entries = LinkedHashMap()
        runCatching { file.delete() }
        Unit
    }

    private fun loaded(): LinkedHashMap<String, Entry> {
        entries?.let { return it }
        val read = runCatching {
            if (file.isFile) json.decodeFromString(ListSerializer(Entry.serializer()), file.readText()) else emptyList()
        }.getOrDefault(emptyList())
        val map = LinkedHashMap<String, Entry>()
        for (e in read.sortedBy { it.savedAtMs }) map[e.key] = e
        trim(map)
        entries = map
        return map
    }

    /** Drops answers past [MAX_AGE_MS], then the oldest past [maxEntries]. */
    private fun trim(map: LinkedHashMap<String, Entry>) {
        val now = clock()
        map.values.removeAll { now - it.savedAtMs > MAX_AGE_MS }
        val it = map.values.iterator()
        while (map.size > maxEntries && it.hasNext()) { it.next(); it.remove() }
    }

    private fun save(map: LinkedHashMap<String, Entry>) {
        runCatching {
            file.parentFile?.mkdirs()
            AtomicFiles.writeText(file, json.encodeToString(ListSerializer(Entry.serializer()), map.values.toList()))
        }
    }

    companion object {
        /** The file's name in the app's cache folder. */
        const val FILE_NAME = "pin_addresses.json"
        const val MAX_AGE_MS = 30L * 24 * 60 * 60 * 1000
        const val MAX_ENTRIES = 2_000
        /** Rounding of the key: 10,000 cells to a degree. */
        const val CELLS_PER_DEG = 10_000.0

        private val json = Json { ignoreUnknownKeys = true }

        /** The cell [at] falls in. */
        internal fun keyOf(at: LatLng): String =
            "${Math.round(at.lat * CELLS_PER_DEG)},${Math.round(at.lng * CELLS_PER_DEG)}"
    }
}
