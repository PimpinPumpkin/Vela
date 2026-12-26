package app.vela.ui.map

import android.content.Context
import android.net.ConnectivityManager
import android.util.LruCache
import app.vela.core.gtiles.GCrossings
import app.vela.core.gtiles.GTileKey
import app.vela.core.model.LatLng
import app.vela.core.net.NetHealth
import app.vela.ui.AppLocale
import app.vela.ui.GoogleMapDetail
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * The crosswalks on Google's street tiles, for the street paint ([StreetPaintFeed]). The browse map asks for none: it reads the tiles its
 * ground brought ([GoogleAreas]). A drive draws from coarser ground, so it asks for the street tiles of the road ahead.
 */
internal object StreetTiles {
    /** The road just ahead: 700 m at 38 degrees, as far as the drive's view reaches. */
    private const val NEXT_TILES = 4
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val bars = LruCache<GTileKey, DoubleArray>(800)
    @Volatile private var job: Job? = null

    /** Counts up when street tiles came: [crossings] may know more. */
    val came get() = GoogleMapDetail.source.streetsCame

    /** The drive's road ahead lies on these street tiles, the nearest first. When the road just ahead has none on the phone, one request brings all that are
     *  missing, at most one in 20 seconds with those of the ground ([app.vela.core.gtiles.GTileSource.mayAsk]). */
    fun wantRoad(context: Context, keys: List<GTileKey>) {
        val source = GoogleMapDetail.source; val lang = language()
        if (!GoogleMapDetail.active || job?.isActive == true || keys.take(NEXT_TILES).none { source.lacks(lang, it) } || !source.mayAsk(moving = true) || !online(context)) return
        job = scope.launch { source.fetch(keys, lang, AppLocale.effective().country.lowercase().ifEmpty { "us" }) }
    }

    /** The crosswalks on the street tiles kept for [box] (south, west, north, east): of the browse map's any zoom, of a drive's ([far]) the widest. Reads files: worker. */
    fun crossings(box: DoubleArray, far: Boolean): List<List<LatLng>> {
        if (!GoogleMapDetail.active) return emptyList()
        val lang = language()
        val b = GoogleAreasPlan.Box(GoogleAreasPlan.worldX(box[1]), GoogleAreasPlan.worldY(box[2]), GoogleAreasPlan.worldX(box[3]), GoogleAreasPlan.worldY(box[0]))
        val got = HashMap<GTileKey, DoubleArray>()
        for (z in GCrossings.TILES..(if (far) GCrossings.TILES else GCrossings.TILES + 2)) for (k in GoogleAreasPlan.cover(b, z)) {
            if ((GCrossings.TILES until z).any { GTileKey(it, k.x shr (z - it), k.y shr (z - it)) in got }) continue // the wider tile has them all
            got[k] = bars.get(k) ?: GoogleMapDetail.source.tile(lang, k)?.let(GCrossings::bars)?.also { bars.put(k, it) } ?: continue
        }
        return GCrossings.walks(got)
    }

    private fun online(context: Context) = NetHealth.recentlyOnline() || (context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager)?.activeNetwork != null

    /** The language the ground's tiles are asked and kept in. */
    private fun language(): String {
        val l = AppLocale.effective()
        return if (l.country.isNotEmpty() && l.language in setOf("zh", "pt")) "${l.language}-${l.country}" else l.language
    }
}
