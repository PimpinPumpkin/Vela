package app.vela.core.data.google.parse

import app.vela.core.config.Calibration
import app.vela.core.data.google.arr
import app.vela.core.data.google.at
import app.vela.core.data.google.dbl
import app.vela.core.data.google.int
import app.vela.core.data.google.str
import app.vela.core.model.DirectoryGroup
import app.vela.core.model.DirectoryPlace
import app.vela.core.model.LatLng
import app.vela.core.model.PlaceDirectory
import kotlinx.serialization.json.JsonElement

/**
 * The places inside an airport or a mall ("Directory"). Only the reply for one place carries it, a results list does not. Paths are
 * relative to a result entry, from [Calibration.paths]:
 * - `directoryPlaces`: entries `[kind, P]`, with P[0][0] the feature id, P[1] the name, P[2][0][0] a thumbnail on a few of them, P[3] = [lat, lng], P[4][0] the rating, P[4][2]
 *   the review count and P[5][0][0] the category;
 * - `directoryGroups`: `[label, [[feature id], ...]]` for each group.
 * Checked against live replies for Sacramento International Airport (164 places, 8 groups) and Arden Fair (161, 9) on 2026-12-22.
 */
object DirectoryParser {
    fun parse(entry: JsonElement, ownFeatureId: String?, paths: Map<String, List<Int>>): PlaceDirectory? {
        fun list(key: String): List<JsonElement> {
            var cur: JsonElement? = entry
            for (i in paths[key] ?: Calibration.DEFAULT_PATHS.getValue(key)) cur = cur.at(i)
            return cur.arr().orEmpty()
        }
        val places = list("directoryPlaces").mapNotNull { e ->
            val p = e.at(1)
            DirectoryPlace(
                featureId = p.at(0, 0).str()?.takeIf { ':' in it && it != ownFeatureId } ?: return@mapNotNull null,
                name = p.at(1).str()?.trim()?.ifEmpty { null } ?: return@mapNotNull null,
                location = LatLng(p.at(3, 0).dbl() ?: return@mapNotNull null, p.at(3, 1).dbl() ?: return@mapNotNull null),
                category = p.at(5, 0, 0).str()?.trim()?.ifEmpty { null },
                rating = p.at(4, 0).dbl(),
                reviewCount = p.at(4, 2).int(),
                photoUrl = p.at(2, 0, 0).str()?.takeIf { it.startsWith("https://") && "googleusercontent" in it },
            )
        }.distinctBy { it.featureId }
        if (places.isEmpty()) return null
        val known = places.mapTo(HashSet()) { it.featureId }
        val groups = list("directoryGroups").mapNotNull { g ->
            val label = g.at(0).str()?.trim()?.ifEmpty { null } ?: return@mapNotNull null
            val ids = g.at(1).arr().orEmpty().mapNotNull { it.at(0).str() }.filter { it in known }
            if (ids.isEmpty()) null else DirectoryGroup(label, ids)
        }
        return PlaceDirectory(groups, places)
    }

    /** A thumbnail at [px]: Google's own address asks for an 86 px square. */
    fun sized(url: String, px: Int): String = url.replace(Regex("=w\\d+-h\\d+[^/]*$"), "=w$px-h$px-p-k-no")
}
