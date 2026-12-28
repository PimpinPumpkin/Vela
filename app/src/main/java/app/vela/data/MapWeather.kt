package app.vela.data

import android.content.Context
import android.util.Log
import androidx.compose.runtime.mutableStateOf
import app.vela.core.model.LatLng
import app.vela.core.model.distanceTo
import app.vela.core.weather.AirQuality
import app.vela.core.weather.Aq
import app.vela.core.weather.WeatherFollow
import app.vela.core.weather.WeatherPolicy
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/**
 * The weather on the map (SPEC 4.9c): the temperature with its icon and the local air quality index under the category chips, and
 * the page a tap opens. Both numbers are Open-Meteo's, which needs no key and no account. It gets the map's center rounded to two
 * decimals (about a kilometer), never the phone's own position, and nothing while the setting is off.
 */
object MapWeather {

    /** What the chip draws. [aq] null hides the AQ row (New Zealand, Hong Kong, or no reading). */
    data class Now(
        val tempC: Double,
        val code: Int,
        val isDay: Boolean,
        val aq: Aq?,
        val cloudCover: Int?,
        val precipMm: Double? = null,
        val snowCm: Double? = null,
    )

    val now = mutableStateOf<Now?>(null)

    /** One hour of the weather sheet strip. [timeMs] is the hour as an epoch instant. */
    data class Hour(val timeMs: Long, val tempC: Double, val code: Int, val cloudCover: Int?, val isDay: Boolean)

    /** What the weather sheet draws, fetched when it opens (the chip reading itself is [Now]). [title] is the
     *  place name of the chip area, null when the lookup failed; [utcOffsetS] is the area own offset. */
    data class Detail(
        val title: String?,
        val tempC: Double,
        val feelsC: Double?,
        val code: Int,
        val cloudCover: Int?,
        val isDay: Boolean,
        val highC: Double?,
        val lowC: Double?,
        val hours: List<Hour>,
        val aq: Aq?,
        val utcOffsetS: Int,
    )

    /** The weather sheet is open (a tap on the chip). */
    val sheetOpen = mutableStateOf(false)

    /** The sheet data for the chip area; null until it loads. */
    val detail = mutableStateOf<Detail?>(null)

    /** True when the last sheet load failed (the sheet says so instead of waiting for ever). */
    val detailFailed = mutableStateOf(false)
    private var detailFor: LatLng? = null
    private var detailAt = 0L

    /** Settings > Map "Weather on the map", on by default. */
    val on = mutableStateOf(true)

    private val mutex = Mutex()
    private var fetchedAt = 0L
    private val follow = WeatherFollow<Now>()
    private var failures = 0
    private var notBefore = 0L
    private var pollJob: Job? = null
    private var retryJob: Job? = null
    private var titleJob: Job? = null
    private val pollScope by lazy { CoroutineScope(SupervisorJob() + Dispatchers.Default) }
    private val placeNames = ConcurrentHashMap<String, String>()

    private data class Bundle(val now: Now, val detail: Detail?)

    private val http: OkHttpClient by lazy {
        OkHttpClient.Builder().callTimeout(15, TimeUnit.SECONDS).build()
    }

    fun init(context: Context) {
        on.value = prefs(context).getBoolean(KEY, true)
    }

    fun set(context: Context, value: Boolean) {
        val ask = switched(value)
        prefs(context).edit().putBoolean(KEY, value).apply()
        // The map has not moved, so no settle of the camera would ask.
        ask?.let { pollScope.launch { refresh(it) } }
    }

    /** The switch itself, and the place to ask for at once: the one the map last settled on, when switched on. */
    internal fun switched(value: Boolean): LatLng? {
        on.value = value
        if (!value) now.value = null
        return follow.wanted.takeIf { value }
    }

    /** Refresh for the map at [center]: at most every [TTL_MS] for the same area, at once after a
     *  move of more than [MOVE_M] (another town has other weather). Failures keep the last value
     *  and gate the next attempt behind an exponential backoff. */
    suspend fun refresh(center: LatLng) {
        // Remembered also while off, for the switch ([switched]); nothing is sent then.
        follow.want(center)
        if (!on.value || app.vela.core.data.LowDataMode.enabled) return
        mutex.withLock {
            // Queued behind a slow fetch while the map moved on: the newer request answers.
            if (follow.superseded(center)) return
            val nowMs = System.currentTimeMillis()
            val last = follow.fetchedFor
            val dist = last?.let { center.distanceTo(it) } ?: Double.MAX_VALUE
            if (!WeatherPolicy.shouldRefresh(nowMs, fetchedAt, dist, notBefore)) {
                // Another town under the old town's numbers is worse than no chip; back in their town they return.
                now.value = follow.shownAt(center)
                return
            }
            val lat = Math.round(center.lat * 100) / 100.0
            val lng = Math.round(center.lng * 100) / 100.0
            val res = withContext(Dispatchers.IO) { runCatching { fetchBundle(lat, lng) } }
            val got = res.getOrNull()
            if (got == null) {
                failures += 1
                notBefore = System.currentTimeMillis() + WeatherPolicy.backoffDelayMs(failures)
                Log.d(TAG, "no weather, ${failures} failed, again in ${WeatherPolicy.backoffDelayMs(failures) / 1000} s: ${res.exceptionOrNull()?.javaClass?.simpleName}")
                if (!follow.superseded(center)) now.value = follow.shownAt(center)
                scheduleRetry()
                return
            }
            failures = 0
            notBefore = 0L
            retryJob?.cancel()
            retryJob = null
            val doneMs = System.currentTimeMillis()
            fetchedAt = doneMs
            val inView = follow.got(center, got.now)
            if (on.value) {
                if (inView) now.value = got.now
                got.detail?.let { d ->
                    detail.value = d
                    detailFor = center
                    detailAt = doneMs
                    detailFailed.value = false
                    if (wantsTownName(d.title, sheetOpen.value)) prefetchPlaceName(lat, lng, center)
                }
            }
        }
    }

    /** The town name asks OpenStreetMap, so only an open sheet without one asks; a chip refresh never does. */
    internal fun wantsTownName(title: String?, sheetShown: Boolean): Boolean = title == null && sheetShown

    /** A failed fetch is tried again when its backoff ends, without waiting for the next camera settle (a
     *  still map never settles again, and the chip would stay empty or old for the 20 minute refresh).
     *  It asks for the place wanted THEN, not the one that failed. */
    private fun scheduleRetry() {
        retryJob?.cancel()
        retryJob = pollScope.launch {
            delay((notBefore - System.currentTimeMillis()).coerceAtLeast(0L) + 500L)
            retryJob = null // a success inside refresh cancels the pending retry, never itself
            follow.wanted?.let { refresh(it) }
        }
    }

    /** Loads the sheet data for the area the chip shows. Usually an instant cache hit because [refresh] already
     *  prefetched the full hourly/daily payload in its single Open-Meteo call. */
    suspend fun loadDetail() {
        val center = follow.fetchedFor ?: return
        val nowMs = System.currentTimeMillis()
        val cur = detail.value
        if (cur != null && detailFor == center && nowMs - detailAt < DETAIL_TTL_MS) {
            if (cur.title == null) {
                val lat = Math.round(center.lat * 100) / 100.0
                val lng = Math.round(center.lng * 100) / 100.0
                prefetchPlaceName(lat, lng, center)
            }
            return
        }
        detailFailed.value = false
        val lat = Math.round(center.lat * 100) / 100.0
        val lng = Math.round(center.lng * 100) / 100.0
        val res = withContext(Dispatchers.IO) { runCatching { fetchDetail(lat, lng, now.value?.aq) } }
        val got = res.getOrNull()
        if (got == null) {
            if (detail.value == null || detailFor != center) detailFailed.value = true
            return
        }
        detail.value = got
        detailFor = center
        detailAt = System.currentTimeMillis()
        if (got.title == null) prefetchPlaceName(lat, lng, center)
    }

    /** Resolves and caches the town title off-thread without ever delaying chip or sheet open. */
    private fun prefetchPlaceName(lat: Double, lng: Double, center: LatLng) {
        val key = placeKey(lat, lng)
        placeNames[key]?.let { cached ->
            val d = detail.value
            if (d != null && d.title == null && detailFor == center) detail.value = d.copy(title = cached)
            return
        }
        titleJob?.cancel()
        titleJob = pollScope.launch(Dispatchers.IO) {
            val name = runCatching { app.vela.core.data.NominatimGate.APP.pass { placeName(lat, lng) } }.getOrNull() ?: return@launch
            if (placeNames.size >= MAX_PLACE_CACHE) placeNames.clear()
            placeNames[key] = name
            val d = detail.value
            if (d != null && detailFor == center && d.title != name) detail.value = d.copy(title = name)
        }
    }

    private fun placeKey(lat: Double, lng: Double): String = String.format(Locale.US, "%.2f,%.2f", lat, lng)

    /** App-foreground resume: revalidate the last area (a normal throttled refresh). */
    fun onForeground() {
        if (!on.value) return
        val last = follow.wanted ?: return
        pollScope.launch { refresh(last) }
    }

    /** Periodic revalidation while the map is visible; stops with [stopPolling]. */
    fun startPolling() {
        if (pollJob != null) return
        pollJob = pollScope.launch {
            while (true) {
                delay(TTL_MS)
                val last = follow.wanted ?: continue
                refresh(last)
            }
        }
    }

    fun stopPolling() {
        pollJob?.cancel()
        pollJob = null
        retryJob?.cancel()
        retryJob = null
        titleJob?.cancel()
        titleJob = null
    }

    /** Fetches current conditions + full hourly/daily forecast in ONE Open-Meteo call, in parallel with air quality. */
    private suspend fun fetchBundle(lat: Double, lng: Double): Bundle? = coroutineScope {
        val ll = String.format(Locale.US, "latitude=%.2f&longitude=%.2f", lat, lng)
        val model = WeatherPolicy.modelForLocation(lat, lng)
        val wxDef = async(Dispatchers.IO) {
            forecast(
                "$ll&current=temperature_2m,apparent_temperature,weather_code,cloud_cover,is_day,precipitation,rain,snowfall" +
                    "&hourly=temperature_2m,weather_code,cloud_cover,is_day&daily=temperature_2m_max,temperature_2m_min" +
                    "&forecast_days=2&timezone=auto&timeformat=unixtime",
                model,
            )
        }
        val aqDef = async(Dispatchers.IO) { runCatching { fetchAq(ll, lat, lng) }.getOrNull() }
        val root = wxDef.await() ?: return@coroutineScope null
        val cur = root.optJSONObject("current") ?: return@coroutineScope null
        val temp = cur.optDouble("temperature_2m", Double.NaN).takeUnless { it.isNaN() } ?: return@coroutineScope null
        val aq = aqDef.await()
        val cover = if (cur.has("cloud_cover") && !cur.isNull("cloud_cover")) cur.optInt("cloud_cover") else null
        val rainMm = cur.optDouble("rain", Double.NaN).takeUnless { it.isNaN() }
        val totalPrecipMm = cur.optDouble("precipitation", Double.NaN).takeUnless { it.isNaN() }
        val precipMm = when {
            rainMm != null && totalPrecipMm != null -> maxOf(rainMm, totalPrecipMm)
            else -> rainMm ?: totalPrecipMm
        }
        val snowCm = cur.optDouble("snowfall", Double.NaN).takeUnless { it.isNaN() }
        val nowObj = Now(temp, cur.optInt("weather_code", 0), cur.optInt("is_day", 1) == 1, aq, cover, precipMm, snowCm)
        val detailObj = parseDetail(root, aq, placeNames[placeKey(lat, lng)])
        Bundle(nowObj, detailObj)
    }

    private suspend fun fetchDetail(lat: Double, lng: Double, existingAq: Aq?): Detail? = coroutineScope {
        val ll = String.format(Locale.US, "latitude=%.2f&longitude=%.2f", lat, lng)
        val model = WeatherPolicy.modelForLocation(lat, lng)
        val wxDef = async(Dispatchers.IO) {
            forecast(
                "$ll&current=temperature_2m,apparent_temperature,weather_code,cloud_cover,is_day" +
                    "&hourly=temperature_2m,weather_code,cloud_cover,is_day&daily=temperature_2m_max,temperature_2m_min" +
                    "&forecast_days=2&timezone=auto&timeformat=unixtime",
                model,
            )
        }
        val aqDef = if (existingAq != null) null else async(Dispatchers.IO) { runCatching { fetchAq(ll, lat, lng) }.getOrNull() }
        val root = wxDef.await() ?: return@coroutineScope null
        val aq = existingAq ?: aqDef?.await()
        parseDetail(root, aq, placeNames[placeKey(lat, lng)])
    }

    private fun fetchAq(ll: String, lat: Double, lng: Double): Aq? {
        // Air quality is a separate service; a miss there still shows the temperature.
        // The index is local: US AQI in Canada/the US/UK, EAQI/ATMO/LQI/ICA/LKI in
        // Europe, AQC in Australia, CAI/TW/PSI/JP in Asia, none in New Zealand and Hong Kong.
        val aqJson = get("https://air-quality-api.open-meteo.com/v1/air-quality?$ll&current=us_aqi,pm2_5,pm10,nitrogen_dioxide,ozone")
            ?.optJSONObject("current") ?: return null
        fun d(k: String) = aqJson.optDouble(k, Double.NaN).takeUnless { it.isNaN() } ?: 0.0
        val us = aqJson.optDouble("us_aqi", Double.NaN).takeUnless { it.isNaN() }?.let { Math.round(it).toInt() }
        return AirQuality.compute(AirQuality.kindFor(lat, lng), d("pm2_5"), d("pm10"), d("nitrogen_dioxide"), d("ozone"), us)
    }

    private fun parseDetail(root: JSONObject, aq: Aq?, title: String?): Detail? {
        fun d(o: JSONObject?, k: String) = o?.optDouble(k, Double.NaN)?.takeUnless { it.isNaN() }
        val cur = root.optJSONObject("current") ?: return null
        val temp = d(cur, "temperature_2m") ?: return null
        val nowS = cur.optLong("time", System.currentTimeMillis() / 1000)
        val hourly = root.optJSONObject("hourly")
        val times = hourly?.optJSONArray("time")
        val temps = hourly?.optJSONArray("temperature_2m")
        val codes = hourly?.optJSONArray("weather_code")
        val covers = hourly?.optJSONArray("cloud_cover")
        val days = hourly?.optJSONArray("is_day")
        val hours = ArrayList<Hour>()
        if (times != null && temps != null) {
            for (i in 0 until times.length()) {
                val t = times.optLong(i)
                if (t <= nowS || temps.isNull(i) || hours.size >= HOURS_SHOWN) continue
                hours.add(
                    Hour(
                        t * 1000, temps.optDouble(i),
                        if (codes != null && !codes.isNull(i)) codes.optInt(i) else 0,
                        if (covers != null && !covers.isNull(i)) covers.optInt(i) else null,
                        days == null || days.isNull(i) || days.optInt(i) == 1,
                    ),
                )
            }
        }
        if (hours.isEmpty()) return null
        val daily = root.optJSONObject("daily")
        var high = daily?.optJSONArray("temperature_2m_max")?.let { if (it.length() > 0 && !it.isNull(0)) it.optDouble(0) else null }
        var low = daily?.optJSONArray("temperature_2m_min")?.let { if (it.length() > 0 && !it.isNull(0)) it.optDouble(0) else null }
        if ((high == null || low == null) && times != null && temps != null) {
            // A model with no daily block: the hours of the local day give the same pair.
            val off = root.optInt("utc_offset_seconds", 0)
            val today = Math.floorDiv(nowS + off, 86_400L)
            val vals = (0 until times.length())
                .filter { Math.floorDiv(times.optLong(it) + off, 86_400L) == today && !temps.isNull(it) }
                .map { temps.optDouble(it) }
            if (vals.isNotEmpty()) { high = vals.max(); low = vals.min() }
        }
        return Detail(
            title = title,
            tempC = temp,
            feelsC = d(cur, "apparent_temperature"),
            code = cur.optInt("weather_code", 0),
            cloudCover = if (cur.has("cloud_cover") && !cur.isNull("cloud_cover")) cur.optInt("cloud_cover") else null,
            isDay = cur.optInt("is_day", 1) == 1,
            highC = high,
            lowC = low,
            hours = hours,
            aq = aq,
            utcOffsetS = root.optInt("utc_offset_seconds", 0),
        )
    }

    /** The sheet title: the town the chip area is in, from OpenStreetMap Nominatim at town zoom (the position
     *  is already rounded to about a kilometer, and only a town name comes back). */
    private fun placeName(lat: Double, lng: Double): String? {
        val url = String.format(Locale.US, "https://nominatim.openstreetmap.org/reverse?format=jsonv2&zoom=10&addressdetails=1&lat=%.2f&lon=%.2f", lat, lng)
        val at = WeatherPolicy.moved(url, app.vela.core.config.CalibrationStore.latest.mapWeatherServers) ?: return null
        val req = Request.Builder().url(at).header("User-Agent", app.vela.core.VelaConfig.VELA_UA).build()
        val body = http.newCall(req).execute().use { r -> if (r.isSuccessful) r.body?.string() else null } ?: return null
        val a = JSONObject(body).optJSONObject("address") ?: return null
        for (k in arrayOf("city", "town", "village", "hamlet", "suburb", "municipality", "county", "state")) {
            a.optString(k, "").takeIf { it.isNotBlank() }?.let { return it }
        }
        return null
    }

    /** The forecast reply for [model], or for Open-Meteo's own best match when that model has no data at the spot.
     *  The regional picks are boxes, and a box takes in places its model does not cover (the US blend answers
     *  "No data is available for this location" in Alaska, Hawaii and Puerto Rico), which left the chip on the
     *  last town's numbers for ever. */
    private fun forecast(query: String, model: String): JSONObject? {
        val base = "https://api.open-meteo.com/v1/forecast?$query"
        val first = get("$base&models=$model")
        if (first != null || model == WeatherPolicy.FALLBACK_MODEL) return first
        Log.d(TAG, "model $model has no data here, asking ${WeatherPolicy.FALLBACK_MODEL}")
        return get("$base&models=${WeatherPolicy.FALLBACK_MODEL}")
    }

    private fun get(url: String): JSONObject? {
        val at = WeatherPolicy.moved(url, app.vela.core.config.CalibrationStore.latest.mapWeatherServers) ?: return null
        val req = Request.Builder().url(at).header("User-Agent", app.vela.core.VelaConfig.VELA_UA).build()
        return http.newCall(req).execute().use { r -> if (!r.isSuccessful) null else r.body?.string()?.let(::JSONObject) }
    }

    private fun prefs(c: Context) = c.getSharedPreferences("vela_settings", Context.MODE_PRIVATE)
    private const val TAG = "VelaWeather"
    private const val DETAIL_TTL_MS = 10 * 60 * 1000L
    private const val HOURS_SHOWN = 12
    private const val MAX_PLACE_CACHE = 64
    private const val KEY = "map_weather_on"
    private const val TTL_MS = WeatherPolicy.TTL_MS
    private const val MOVE_M = WeatherPolicy.MOVE_M
}
