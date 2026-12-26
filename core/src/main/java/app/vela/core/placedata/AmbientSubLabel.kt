package app.vela.core.placedata

import app.vela.core.model.LatLng
import app.vela.core.model.LiveBusyness
import app.vela.core.model.distanceTo

/**
 * Which second line, if any, a place name on the browse map carries (Google draws a smaller line under
 * some names). Pure: it reads only what an opened place sheet already left in memory and never asks for
 * anything, so the map costs no request. One line only, in this order:
 *  1. the live busyness words the sheet showed, while the reading is at most [LIVE_MAX_AGE_MS] old;
 *  2. "Top rated" (not built: the map's own response carries no per-place rating label, only a filter chip);
 *  3. [recentlyViewedText], while the place was opened within [VIEWED_LABEL_MAX_AGE_MS] (the opened-places
 *     record, [Viewed]) or closed within [VIEWED_WINDOW_MS] ([Seen], the pin window of the last closed place).
 */
object AmbientSubLabel {
    /** A live reading older than this is stale and is never drawn. */
    const val LIVE_MAX_AGE_MS = 30L * 60_000L

    /** How long a closed place counts as just closed (the view model's pin window). */
    const val VIEWED_WINDOW_MS = 120_000L

    /** How long an opened place keeps "Recently viewed" under its name. */
    const val VIEWED_LABEL_MAX_AGE_MS = 14L * 24 * 3_600_000L

    /** The newest opened places kept in memory. */
    const val VIEWED_CAP = 200

    private const val SAME_PLACE_M = 150.0
    private const val MAX_SEEN = 24

    /** A place the user opened: when it was closed and the live reading its sheet held, if any. */
    data class Seen(val name: String, val location: LatLng, val live: LiveBusyness?, val viewedAtMs: Long, val category: String? = null)

    /** One entry of the opened-places record: [id] when it has one, and when the sheet was opened. */
    data class Viewed(val id: String?, val name: String, val location: LatLng, val atMs: Long)

    /** [seen] with [place] in front (an older copy of the same place replaced), capped, and without entries that can no longer give a line. */
    fun remember(seen: List<Seen>, place: Seen, nowMs: Long): List<Seen> =
        (listOf(place) + seen.filterNot { sameAs(it, place.name, place.location) })
            .filter { gives(it, nowMs) }
            .take(MAX_SEEN)

    /** The entries of [all] viewed within [VIEWED_LABEL_MAX_AGE_MS] of [nowMs], newest first, at most [VIEWED_CAP]. */
    fun newestViewed(all: List<Viewed>, nowMs: Long): List<Viewed> =
        all.filter { nowMs - it.atMs in 0..VIEWED_LABEL_MAX_AGE_MS }.sortedByDescending { it.atMs }.take(VIEWED_CAP)

    /** The second line for the place [name] at [location] ([id] when the caller has one), or null. */
    fun lineFor(
        seen: List<Seen>, viewed: List<Viewed>, name: String, location: LatLng, nowMs: Long, recentlyViewedText: String, id: String? = null,
    ): String? {
        val s = seen.firstOrNull { sameAs(it, name, location) }
        val live = s?.live
        if (live != null && nowMs - live.atMs in 0..LIVE_MAX_AGE_MS && live.label.isNotBlank()) return live.label
        if (s != null && nowMs - s.viewedAtMs in 0..VIEWED_WINDOW_MS) return recentlyViewedText
        if (viewed.any { v -> nowMs - v.atMs in 0..VIEWED_LABEL_MAX_AGE_MS && sameViewed(v, name, location, id) }) return recentlyViewedText
        return null
    }

    /** The ambient features are rebuilt when the place list changed or the remembered set behind the second lines did ([revision]). */
    fun uploadNeeded(listChanged: Boolean, appliedRevision: Int, revision: Int): Boolean = listChanged || appliedRevision != revision

    // ---- The overlay for names a tile layer draws (the open places layers have no `sub` property) ----

    /** At most this many places go to the overlay source. */
    const val OVERLAY_CAP = 200

    /** One overlay point: the place (where the name's pin stands), its second line and how many lines its name wraps to (1..3). */
    data class OverlayLine(val name: String, val location: LatLng, val line: String, val nameLines: Int, val category: String? = null)

    /**
     * The places whose second line the overlay draws: every remembered place ([seen] and [viewed]) that has a line now,
     * once each, except those the ambient layer already holds ([ambient]: it draws its own second line). Newest first
     * (seen before viewed), at most [OVERLAY_CAP].
     */
    fun overlayLines(
        seen: List<Seen>, viewed: List<Viewed>, ambient: List<Pair<String, LatLng>>, nowMs: Long, recentlyViewedText: String,
    ): List<OverlayLine> {
        val out = ArrayList<OverlayLine>()
        fun offer(name: String, at: LatLng, id: String?, category: String?) {
            if (out.size >= OVERLAY_CAP || name.isBlank()) return
            if (out.any { it.name.equals(name, ignoreCase = true) && it.location.distanceTo(at) < SAME_PLACE_M }) return
            if (ambient.any { (n, l) -> n.equals(name, ignoreCase = true) && l.distanceTo(at) < SAME_PLACE_M }) return
            val line = lineFor(seen, viewed, name, at, nowMs, recentlyViewedText, id) ?: return
            out += OverlayLine(name, at, line, nameLineCount(name), category)
        }
        seen.forEach { offer(it.name, it.location, null, it.category) }
        viewed.forEach { offer(it.name, it.location, it.id, null) }
        return out
    }

    // ---- The second line drawn INSIDE the name's own symbol (the open places layers' text-field) ----

    /** The tile id of an open place is the place id without this prefix (the map tap builds `overture:<tile id>`). */
    const val OPEN_ID_PREFIX = "overture:"

    /** The places that share one second line: tile ids and names the layer's text-field matches ([ids] first, [names] for the rest). */
    data class LineKeys(val line: String, val ids: List<String>, val names: List<String>)

    /**
     * The remembered places grouped by their second line, for a text-field `match` on the open places layers. An opened place with
     * an open-places id matches by tile id (exact); a place without one (a just-closed [Seen], a Google place) matches by name.
     * Sorted, so equal sets give equal lists and the caller can gate on equality. Empty while nothing gives a line.
     */
    fun placeKeys(seen: List<Seen>, viewed: List<Viewed>, nowMs: Long, recentlyViewedText: String): List<LineKeys> {
        val ids = HashMap<String, MutableSet<String>>()
        val names = HashMap<String, MutableSet<String>>()
        var count = 0
        fun add(name: String, at: LatLng, id: String?) {
            if (count >= OVERLAY_CAP || name.isBlank()) return
            val line = lineFor(seen, viewed, name, at, nowMs, recentlyViewedText, id) ?: return
            val tile = id?.takeIf { it.startsWith(OPEN_ID_PREFIX) }?.removePrefix(OPEN_ID_PREFIX)?.takeIf { it.isNotBlank() }
            if (tile != null) ids.getOrPut(line) { sortedSetOf() }.add(tile) else names.getOrPut(line) { sortedSetOf() }.add(name)
            count++
        }
        seen.forEach { add(it.name, it.location, null) }
        viewed.forEach { add(it.name, it.location, it.id) }
        return (ids.keys + names.keys).toSortedSet().map { LineKeys(it, ids[it]?.toList().orEmpty(), names[it]?.toList().orEmpty()) }
    }

    /** Characters of a name that fit one line of the name layer (text-max-width 7 em of about 0.54 em a glyph). */
    const val NAME_LINE_CHARS = 13

    /** How many lines the name layer wraps [name] to: greedy word wrap at [NAME_LINE_CHARS], a longer word alone on its line, 1 to 3. */
    fun nameLineCount(name: String): Int {
        var lines = 1
        var width = 0
        for (w in name.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }) {
            if (width == 0) width = w.length
            else if (width + 1 + w.length <= NAME_LINE_CHARS) width += 1 + w.length
            else { lines++; width = w.length }
        }
        return lines.coerceIn(1, 3)
    }

    /** The name slots of the places layers (PoiIcons.POI_LABEL_SLOTS): where the name's box sits relative to the point. */
    enum class Slot { RIGHT, LEFT, TOP, BOTTOM }

    private const val NAME_SIZE_PX = 12.5   // the name's mid size (11 to 14 by prominence)
    const val SUB_SCALE = 0.77              // the second line's size against the name's (read off Google Maps)
    private const val LINE_HEIGHT = 1.2     // text-line-height default, in ems
    private const val GAP_EM = 1.2          // POI_LABEL_GAP_EM
    private const val RISE_EM = -1.06       // POI_LABEL_RISE_EM
    private const val TOP_EM = 0.35         // the "top" slot's offset
    private const val BOTTOM_EM = -2.0      // the "bottom" slot's offset

    /** The size the overlay draws at, in sp before the label scale. */
    const val SUB_SIZE_SP = NAME_SIZE_PX * SUB_SCALE

    /**
     * The overlay text's own offset (x, y in ems of the OVERLAY text, y down) for the second line to sit directly under a
     * name of [nameLines] lines placed in [slot]: the name's box is `nameLines` lines tall, so the line goes one name
     * height further down than the name's own anchor, converted from the name's ems to the smaller text's.
     */
    fun subOffsetEm(slot: Slot, nameLines: Int): Pair<Float, Float> {
        val n = nameLines.coerceIn(1, 3)
        val nameH = n * LINE_HEIGHT * NAME_SIZE_PX
        val subH = LINE_HEIGHT * SUB_SIZE_SP
        val gap = GAP_EM * NAME_SIZE_PX
        val px: Pair<Double, Double> = when (slot) {
            Slot.RIGHT -> -gap to (RISE_EM * NAME_SIZE_PX + nameH / 2 + subH / 2)
            Slot.LEFT -> gap to (RISE_EM * NAME_SIZE_PX + nameH / 2 + subH / 2)
            Slot.TOP -> 0.0 to (TOP_EM * NAME_SIZE_PX + nameH)
            Slot.BOTTOM -> 0.0 to (BOTTOM_EM * NAME_SIZE_PX + subH)
        }
        return (px.first / SUB_SIZE_SP).toFloat() to (px.second / SUB_SIZE_SP).toFloat()
    }

    private fun gives(s: Seen, nowMs: Long): Boolean =
        (s.live != null && nowMs - s.live.atMs in 0..LIVE_MAX_AGE_MS) || nowMs - s.viewedAtMs in 0..VIEWED_WINDOW_MS

    private fun sameAs(s: Seen, name: String, location: LatLng) =
        s.name.equals(name, ignoreCase = true) && s.location.distanceTo(location) < SAME_PLACE_M

    /** The place id decides when both sides have one; otherwise the same name within [SAME_PLACE_M]. */
    private fun sameViewed(v: Viewed, name: String, location: LatLng, id: String?): Boolean =
        if (!v.id.isNullOrBlank() && !id.isNullOrBlank()) v.id == id
        else v.name.equals(name, ignoreCase = true) && v.location.distanceTo(location) < SAME_PLACE_M
}
