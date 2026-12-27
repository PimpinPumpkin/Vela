package app.vela.data

import app.vela.core.area.AreaClassifier
import app.vela.core.area.AreaKind
import app.vela.core.area.AreaSheetBuilder
import app.vela.core.area.AreaSheetData
import app.vela.core.area.OpenMeteoClimateParser
import app.vela.core.data.MapDataSource
import app.vela.core.data.NoGoogle
import app.vela.core.model.Place
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlin.coroutines.resume
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.ByteArrayOutputStream
import java.util.Calendar
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton

/**
 * What the page of a city, region or country shows beside the place itself: its climate by month with the best months to
 * visit, the water temperature, hotels, attractions and the weather now. All of it is asked at once when the page opens and
 * kept for half an hour; what does not answer is left out.
 */
@Singleton
class AreaSheetRepository @Inject constructor(
    private val dataSource: MapDataSource,
    private val http: OkHttpClient,
) {
    /** Set by Hilt in the app; tests leave it unset and Google's own month table is skipped. */
    @Inject lateinit var popularTimesFetcher: app.vela.web.WebPopularTimesFetcher
    internal var searchClimateOverride: (suspend (Place, Int) -> app.vela.core.area.ClimateTable?)? = null
    private data class Cached(val atMs: Long, val data: AreaSheetData)

    private val cache = object : LinkedHashMap<String, Cached>(64, 0.75f, true) {
        override fun removeEldestEntry(e: MutableMap.MutableEntry<String, Cached>) = size > CACHE_MAX_ENTRIES
    }

    private val nativeCache = object : LinkedHashMap<String, Pair<Long, String?>>(16, 0.75f, true) {
        override fun removeEldestEntry(e: MutableMap.MutableEntry<String, Pair<Long, String?>>) = size > CACHE_MAX_ENTRIES
    }

    private fun pruneExpired(now: Long) {
        synchronized(cache) { cache.entries.removeIf { now - it.value.atMs >= CACHE_TTL_MS } }
    }

    // Test seams: null in production, where the real sources below run.
    internal var searchOverride: (suspend (String, Place) -> List<Place>)? = null
    internal var climateOverride: (suspend (Place, Int) -> app.vela.core.area.ClimateTable?)? = null
    internal var travelOverride: (suspend (Place, Int) -> app.vela.core.area.TravelSeasons?)? = null
    internal var waterOverride: (suspend (Place) -> Map<Int, Double>?)? = null
    internal var googleFreeOverride: (() -> Boolean)? = null
    internal var nowMsOverride: (() -> Long)? = null
    internal var currentMonthOverride: (() -> Int)? = null

    suspend fun load(place: Place): AreaSheetData {
        val kind = AreaClassifier.classify(place)
        val month = currentMonthOverride?.invoke() ?: currentMonth()
        if (kind == AreaKind.OTHER) {
            return AreaSheetBuilder.build(place, currentMonth = month)
        }
        val free = googleFree()
        val key = cacheKey(place, month, free)
        val now = nowMsOverride?.invoke() ?: System.currentTimeMillis()
        pruneExpired(now)
        synchronized(cache) { cache[key] }?.takeIf { now - it.atMs < CACHE_TTL_MS }?.let { return it.data }
        currentCoroutineContext().ensureActive()
        val data = withContext(Dispatchers.IO) {
            coroutineScope {
                // Started first: a place Google types as a region (Tokyo's prefecture) gets the climate only when its own travel page resolves.
                val travelDeferred = async { fetchTravel(place, month) }
                val hotelsDeferred = async { fetchHotels(place, travelDeferred) }
                val attractionsDeferred = async { fetchAttractions(place) }
                val climateDeferred = async { fetchClimate(place, month, travelDeferred) }
                // Not a Google request: runs in No Google mode too, never under Low data.
                val waterDeferred = async { fetchWater(place) }
                val nativeDeferred = async { fetchNativeName(place, kind) }
                val nowDeferred = async { fetchNow(place) }
                val climates = climateDeferred.await()
                AreaSheetBuilder.build(
                    place = nativeDeferred.await()?.let { place.copy(nativeName = it) } ?: place,
                    searchClimate = climates.first,
                    openMeteoClimate = climates.second,
                    hotels = hotelsDeferred.await(),
                    attractions = attractionsDeferred.await(),
                    currentMonth = month,
                    waterByMonth = waterDeferred.await(),
                    waterYear = Calendar.getInstance().get(Calendar.YEAR),
                    travel = travelDeferred.await(),
                    now = nowDeferred.await(),
                )
            }
        }
        runCatching {
            android.util.Log.i("VelaArea", "header kind=$kind type=${place.areaType ?: "-"} category=${place.category ?: "-"} " +
                "address=\"${place.address ?: ""}\" subtitle=${data.headerSubtitle ?: "none"} icons=" +
                data.climate?.rows?.joinToString("") { it.icon.name.take(2) })
        }
        // Empty is not an answer and is never cached: a data-less result is asked again next time.
        if (hasAnySection(data)) {
            synchronized(cache) { cache[key] = Cached(nowMsOverride?.invoke() ?: System.currentTimeMillis(), data) }
        }
        return data
    }

    internal fun cacheSizeForTests(): Int = synchronized(cache) { cache.size }

    internal fun clearCacheForTests() = synchronized(cache) { cache.clear() }

    private fun hasAnySection(data: AreaSheetData): Boolean =
        data.description != null || data.climate != null || data.hotels.isNotEmpty() || data.attractions.isNotEmpty() || data.now != null

    private suspend fun fetchHotels(place: Place, travel: kotlinx.coroutines.Deferred<app.vela.core.area.TravelSeasons?>): List<Place> {
        // "Where to stay" is a city's section, never a country's, a region's or a continent's.
        // A big city Google types as a region (Tokyo, Seoul) is a city sheet when its own travel page resolved, the same proof the climate card uses.
        val raw0 = AreaClassifier.classify(place)
        val kind = if (raw0 == AreaKind.REGION && !googleFree()) app.vela.core.area.AreaEffectiveKind.of(raw0, travel.await() != null) else raw0
        if (googleFree() || !app.vela.core.area.AreaEffectiveKind.hasHotels(kind)) return emptyList()
        val query = app.vela.core.area.AreaSearchWindow.hotelQuery(place, kind)
        val raw = searchOverride?.let { f ->
            try {
                f(query, place)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                return emptyList()
            }
        } ?: try {
            // Around the AREA's own center with a window sized from its kind,
            // never the user or the map position.
            dataSource.search(
                query, place.location,
                spanMeters = app.vela.core.area.AreaSearchWindow.spanMeters(kind),
                rankFrom = null,
            ).places
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            emptyList()
        }
        // Inside the area's own box only, and only with a photo.
        val inArea = app.vela.core.area.AreaSearchWindow.confine(raw, place.location, kind)
        runCatching { android.util.Log.i("VelaArea", "hotels kind=$kind raw=${raw.size} inArea=${inArea.size} withPhoto=${inArea.count { !it.photoUrls.isNullOrEmpty() }}") }
        return inArea.filter { !it.photoUrls.isNullOrEmpty() }
    }

    /** The name in the area's own language ("Ísland"), for a place that came from a suggestion row (the row's reply has none;
     *  the search reply does). Countries only (a city or region already has its region line); one search by name. */
    private suspend fun fetchNativeName(place: Place, kind: AreaKind): String? {
        if (place.nativeName != null || googleFree() || kind != AreaKind.COUNTRY) return null
        // Once per country for 30 days (a miss too): the sheet's own 30-minute cache would otherwise ask again.
        val ck = "native:" + (place.featureId ?: place.name.lowercase())
        val now = nowMsOverride?.invoke() ?: System.currentTimeMillis()
        synchronized(nativeCache) { nativeCache[ck] }?.takeIf { now - it.first < NATIVE_TTL_MS }?.let { return it.second }
        val found = lookupNativeName(place, kind) ?: run {
            // A failed request is not an answer: only a reply that came back is remembered.
            return null
        }
        synchronized(nativeCache) { nativeCache[ck] = now to found.name }
        return found.name
    }

    private class Found(val name: String?)

    private suspend fun lookupNativeName(place: Place, kind: AreaKind): Found? {
        if (app.vela.core.area.AreaText.headerSubtitle(place, kind) != null) return null
        val hits = searchOverride?.let { f -> try { f(place.name, place) } catch (e: CancellationException) { throw e } catch (e: Exception) { return null } }
            ?: try {
                dataSource.search(place.name, place.location, spanMeters = app.vela.core.area.AreaSearchWindow.spanMeters(kind), rankFrom = null).places
            } catch (e: CancellationException) { throw e } catch (e: Exception) { return null }
        return Found(hits.firstOrNull { it.name.equals(place.name, ignoreCase = true) && app.vela.core.area.AreaClassifier.isArea(it) }?.nativeName)
    }

    private suspend fun fetchAttractions(place: Place): List<Place> {
        if (googleFree() || AreaClassifier.classify(place) == AreaKind.CONTINENT) return emptyList()
        val kind = AreaClassifier.classify(place)
        val query = app.vela.core.area.AreaSearchWindow.attractionQuery(place, kind)
        val raw = searchOverride?.let { f ->
            try {
                f(query, place)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                return emptyList()
            }
        } ?: try {
            dataSource.search(
                query, place.location,
                spanMeters = app.vela.core.area.AreaSearchWindow.spanMeters(kind),
                rankFrom = null,
            ).places
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            emptyList()
        }
        return app.vela.core.area.AreaSearchWindow.favoritesOnly(app.vela.core.area.AreaSearchWindow.confine(raw, place.location, kind), kind)
    }

    private suspend fun fetchClimate(
        place: Place, month: Int, travel: kotlinx.coroutines.Deferred<app.vela.core.area.TravelSeasons?>? = null,
    ): Pair<app.vela.core.area.ClimateTable?, app.vela.core.area.ClimateTable?> {
        // The "When to visit" card is a city's (AreaSheetPolicy): no request for any other kind, except a region whose own travel page resolved.
        val kind = AreaClassifier.classify(place)
        if (kind != AreaKind.CITY && !(kind == AreaKind.REGION && travel?.await() != null)) return null to null
        climateOverride?.let { f ->
            try {
                return null to f(place, month)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                return null to null
            }
        }
        val search = fetchSearchClimate(place, month)
        if (search != null) {
            runCatching { android.util.Log.i("VelaArea", "climate source=search") }
            return search to null
        }
        val meteo = withContext(Dispatchers.IO) {
            try {
                val body = fetchOpenMeteoBody(place) ?: return@withContext null
                OpenMeteoClimateParser.parse(body, month)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                null
            }
        }
        runCatching { android.util.Log.i("VelaArea", "climate source=${if (meteo != null) "openmeteo" else "none"}") }
        return null to meteo
    }

    private suspend fun fetchSearchClimate(place: Place, month: Int): app.vela.core.area.ClimateTable? {
        searchClimateOverride?.let { f ->
            try {
                return f(place, month)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                return null
            }
        }
        if (googleFree() || app.vela.core.data.LowDataMode.enabled) return null
        if (!::popularTimesFetcher.isInitialized) return null
        return try {
            popularTimesFetcher.fetchClimate(place, month)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        }
    }

    private val travelCache = HashMap<String, Pair<Long, app.vela.core.area.TravelSeasons>>()

    /** Season lines and popularity from Google Travel's "When to visit" module (a destination lookup then one keyless POST per city, kept 30 days;
     *  a city only, never under No Google or Low data). Null on any failure: the card then shows no seasons. */
    private suspend fun fetchTravel(place: Place, month: Int): app.vela.core.area.TravelSeasons? {
        // A city, or a big city that Google types as a region (Tokyo's prefecture) when Google Travel has a city of that very name and country.
        val kind = AreaClassifier.classify(place)
        if (kind != AreaKind.CITY && kind != AreaKind.REGION) return null
        return lookupTravel(place, month, cityOnly = kind != AreaKind.CITY)
    }

    private val travelMiss = HashMap<String, Long>()

    /**
     * The place's type when Google gave it none and its own travel destination is a city of its country ("City" or "Capital" on the name
     * and country alone: Turin, Kuala Lumpur, Taipei), else null. One lookup per such place (a miss is remembered for a day; a hit
     * rides the travel cache the sheet's own load then reads), never for a place [AreaOpenPolicy.isUntypedCandidate] refuses.
     */
    suspend fun untypedCityType(place: Place): String? {
        if (!app.vela.core.area.AreaOpenPolicy.isUntypedCandidate(place)) return null
        val month = currentMonthOverride?.invoke() ?: currentMonth()
        return if (lookupTravel(place, month, cityOnly = true, precheck = true) != null) app.vela.core.area.AreaOpenPolicy.CITY_TYPE else null
    }

    private suspend fun lookupTravel(place: Place, month: Int, cityOnly: Boolean, precheck: Boolean = false): app.vela.core.area.TravelSeasons? {
        travelOverride?.let { f -> return try { f(place, month) } catch (e: CancellationException) { throw e } catch (e: Exception) { null } }
        if (googleFree() || app.vela.core.data.LowDataMode.enabled || climateOverride != null) return null
        val key = "${place.name}@${"%.2f".format(Locale.US, place.location.lat)},${"%.2f".format(Locale.US, place.location.lng)}:$month"
        val now = nowMsOverride?.invoke() ?: System.currentTimeMillis()
        synchronized(travelCache) { travelCache[key] }?.takeIf { now - it.first < TRAVEL_TTL_MS }?.let { return it.second }
        if (precheck && synchronized(travelMiss) { travelMiss[key] }?.let { now - it < MISS_TTL_MS } == true) return null
        return withContext(Dispatchers.IO) {
            try {
                val travel = app.vela.core.area.TravelWhenToVisit
                val found = travel.lookup(place.name, place.address, place.location, month, cityOnly = cityOnly) { url, body -> postBody(url, body) }
                val seasons = found.seasons
                runCatching {
                    android.util.Log.i("VelaArea", "travel asked=${found.queries.size}${if (precheck) " (untyped place)" else ""} seasons=${seasons?.let { "peak=${it.peakMonths} off=${it.offMonths}" } ?: "none (${found.failure})"}")
                }
                if (seasons != null) synchronized(travelCache) { travelCache[key] = now to seasons }
                else if (precheck && found.failure == "no candidate") synchronized(travelMiss) { travelMiss[key] = now }
                seasons
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                null
            }
        }
    }

    private fun postBody(url: String, form: String): String? {
        val request = Request.Builder().url(AreaServers.moved(url) ?: return null).header("User-Agent", app.vela.core.VelaConfig.VELA_UA)
            .post(okhttp3.RequestBody.create("application/x-www-form-urlencoded;charset=UTF-8".toMediaType(), form)).build()
        http.newCall(request).execute().use { r ->
            if (!r.isSuccessful) return null
            val src = r.body?.source() ?: return null
            src.request(MAX_CLIMATE_BYTES.toLong())
            return src.buffer.clone().readUtf8()
        }
    }

    /** Monthly average water temperature at the area's center (one Open-Meteo Marine request),
     *  or null: inland, too far from a sea cell, Low data mode, or a failed fetch. */
    private suspend fun fetchWater(place: Place): Map<Int, Double>? {
        if (AreaClassifier.classify(place) != AreaKind.CITY) return null
        waterOverride?.let { f -> return try { f(place) } catch (e: CancellationException) { throw e } catch (e: Exception) { null } }
        // A test that fakes the climate never reaches the network for water either.
        if (climateOverride != null || app.vela.core.data.LowDataMode.enabled) return null
        return withContext(Dispatchers.IO) {
            try {
                val year = Calendar.getInstance().get(Calendar.YEAR)
                val body = fetchBody(app.vela.core.area.WaterClimate.url(place.location.lat, place.location.lng, year)) ?: return@withContext null
                app.vela.core.area.WaterClimate.parse(body, place.location.lat, place.location.lng)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                null
            }
        }
    }

    /** The weather now at the area, or at a country's capital. Not a Google request; not with "Use less data". */
    private suspend fun fetchNow(place: Place): app.vela.core.area.AreaNow? {
        if (climateOverride != null || app.vela.core.data.LowDataMode.enabled) return null // a test that fakes the climate never reaches the network
        val (at, name) = app.vela.core.area.AreaNowParser.pointOf(place) ?: return null
        return withContext(Dispatchers.IO) {
            try {
                fetchBody(app.vela.core.area.AreaNowParser.url(at))?.let { app.vela.core.area.AreaNowParser.parse(it, name) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                null
            }
        }
    }

    private suspend fun fetchOpenMeteoBody(place: Place): String? {
        val calendar = Calendar.getInstance()
        val endYear = calendar.get(Calendar.YEAR) - 1
        val startYear = endYear - 4
        val lat = String.format(Locale.US, "%.4f", place.location.lat)
        val lng = String.format(Locale.US, "%.4f", place.location.lng)
        return fetchBody("https://archive-api.open-meteo.com/v1/archive?latitude=$lat&longitude=$lng" +
            "&start_date=$startYear-01-01&end_date=$endYear-12-31" +
            "&daily=temperature_2m_max,temperature_2m_min,precipitation_sum,weather_code&timezone=auto")
    }

    private suspend fun fetchBody(url: String): String? =
        kotlinx.coroutines.suspendCancellableCoroutine { cont ->
            val address = AreaServers.moved(url) ?: run { cont.resume(null); return@suspendCancellableCoroutine }
            val request = Request.Builder().url(address).header("User-Agent", app.vela.core.VelaConfig.VELA_UA).build()
            val call = http.newCall(request)
            cont.invokeOnCancellation { call.cancel() }
            try {
                call.execute().use { response ->
                    if (!response.isSuccessful) {
                        cont.resume(null)
                        return@use
                    }
                    val body = response.body
                    if (body == null) {
                        cont.resume(null)
                        return@use
                    }
                    // Stream-read with a cap: the 5-year daily reply is about 40 KB, never an unbounded load.
                    body.byteStream().use { stream ->
                        val out = ByteArrayOutputStream()
                        val buffer = ByteArray(8192)
                        var total = 0
                        while (true) {
                            val read = stream.read(buffer)
                            if (read < 0) break
                            total += read
                            if (total > MAX_CLIMATE_BYTES) {
                                cont.resume(null)
                                return@use
                            }
                            out.write(buffer, 0, read)
                        }
                        cont.resume(out.toString(Charsets.UTF_8.name()))
                    }
                }
            } catch (e: CancellationException) {
                cont.cancel(e)
            } catch (e: Exception) {
                if (!cont.isCompleted) cont.resume(null)
            }
        }

    private fun googleFree(): Boolean =
        googleFreeOverride?.invoke() ?: (NoGoogle.enabled || app.vela.ui.GoogleFree.on.value)

    private fun currentMonth(): Int = Calendar.getInstance().get(Calendar.MONTH) + 1

    internal fun cacheKey(place: Place, month: Int, googleFree: Boolean): String =
        "${if (googleFree) "free" else "full"}:$month:${place.featureId ?: place.placeId ?: place.id.ifBlank { "${place.name}@${place.location.lat},${place.location.lng}" }}"

    private companion object {
        const val CACHE_TTL_MS = 30L * 60L * 1000L
        const val CACHE_MAX_ENTRIES = 200
        const val NATIVE_TTL_MS = 30L * 24L * 60L * 60L * 1000L
        const val MAX_CLIMATE_BYTES = 2_000_000
        const val TRAVEL_TTL_MS = 30L * 24L * 60L * 60L * 1000L
        const val MISS_TTL_MS = 24L * 60L * 60L * 1000L
    }
}
