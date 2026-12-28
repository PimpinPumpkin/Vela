package app.vela.ui.camera

import android.content.Context
import androidx.compose.runtime.mutableStateOf
import app.vela.core.data.camera.CameraResolver
import app.vela.core.data.camera.TrafficCamera
import app.vela.data.CameraCollector
import app.vela.ui.TrafficCamerasLayer
import org.json.JSONArray
import org.json.JSONObject

/**
 * The traffic cameras the user pinned, newest first (SPEC 4.9c). Each one is kept whole, not by its row, so a new list never changes or
 * loses it. A pinned still camera collects its pictures while Vela is
 * on screen and the layer is on ([CameraCollector]).
 */
object PinnedCameras {
    val list = mutableStateOf<List<TrafficCamera>>(emptyList())

    fun init(context: Context) {
        list.value = parse(prefs(context).getString(KEY, null).orEmpty())
        sync(context)
    }

    fun has(camera: TrafficCamera): Boolean = list.value.any { it.url == camera.url }

    fun toggle(context: Context, camera: TrafficCamera) {
        list.value = if (has(camera)) list.value.filter { it.url != camera.url } else (listOf(camera) + list.value).take(MAX)
        prefs(context).edit().putString(KEY, text(list.value)).apply()
        sync(context)
    }

    /** Starts or stops the collecting: only still pictures, and only while the Traffic cameras layer is on. */
    fun sync(context: Context) =
        CameraCollector.syncPinned(context, if (TrafficCamerasLayer.on.value) list.value.filter { it.kind == 's' && CameraResolver.of(it) != CameraResolver.MP4 } else emptyList())

    internal fun text(cameras: List<TrafficCamera>): String = JSONArray().apply {
        for (c in cameras) put(
            JSONObject().put("lat", c.lat).put("lng", c.lng).put("kind", c.kind.toString()).put("how", c.resolver).put("cat", c.category)
                .put("refresh", c.refreshS).put("source", c.source).put("country", c.country).put("name", c.name).put("url", c.url),
        )
    }.toString()

    /** Reads the saved list; a broken entry is skipped. */
    internal fun parse(text: String): List<TrafficCamera> {
        val all = runCatching { JSONArray(text) }.getOrNull() ?: return emptyList()
        return (0 until all.length()).mapNotNull { i ->
            runCatching {
                val o = all.getJSONObject(i)
                val kind = o.getString("kind").first()
                TrafficCamera(
                    index = -1, lat = o.getDouble("lat"), lng = o.getDouble("lng"), live = kind == 'h' || kind == 'y', refreshS = o.getInt("refresh"),
                    source = o.getString("source"), country = o.getString("country"), name = o.getString("name"), url = o.getString("url"),
                    resolver = o.getString("how"), category = o.getString("cat"), kind = kind,
                )
            }.getOrNull()
        }
    }

    private fun prefs(c: Context) = c.getSharedPreferences("vela_settings", Context.MODE_PRIVATE)
    private const val KEY = "traffic_cameras_pinned"
    const val MAX = 24
}
