package app.vela.ui.map

import androidx.lifecycle.SavedStateHandle
import app.vela.core.model.LatLng
import app.vela.core.model.Place

/**
 * What comes back after Android ended Vela in the background: the open place, or the search whose results
 * were showing. It is written into the view model's [SavedStateHandle] as a few plain values, and into a
 * small file for a start that Android gives no saved state. A place is kept as id, name, point, Google id,
 * address, type and category, enough to open it again and look the rest up; a search as its text.
 */
internal object SavedView {
    private const val K_ID = "sv_place_id"
    private const val K_NAME = "sv_place_name"
    private const val K_LAT = "sv_place_lat"
    private const val K_LNG = "sv_place_lng"
    private const val K_FID = "sv_place_fid"
    private const val K_ADDR = "sv_place_addr"
    private const val K_QUERY = "sv_query"
    private const val K_TYPE = "sv_place_type"
    private const val K_CAT = "sv_place_cat"

    /** The open place, reduced to what opens it again. The type and category keep a city a city. */
    data class PlaceRef(
        val id: String, val name: String, val lat: Double, val lng: Double, val featureId: String?, val address: String?,
        val placeType: String? = null, val category: String? = null,
    ) {
        /** A dropped pin is not a looked-up place: it re-opens by long-pressing its point. */
        val isPin: Boolean get() = id.startsWith("pin:")
        fun toPlace(): Place = Place(id = id, name = name, location = LatLng(lat, lng), featureId = featureId, address = address, placeType = placeType, category = category)
    }

    /** What is open right now: the place (or null) and the search query whose list is showing (or null). */
    data class View(val place: PlaceRef?, val query: String?)

    private val SYNTHETIC_PREFIXES = listOf("parking:", "stop:")
    private const val OWN_LOCATION_ID = "me"

    private fun isOwn(id: String) = id == OWN_LOCATION_ID || SYNTHETIC_PREFIXES.any { id.startsWith(it) }
    private fun finite(lat: Double, lng: Double) = lat.isFinite() && lng.isFinite() && lat in -90.0..90.0 && lng in -180.0..180.0

    /**
     * The state to remember, or an empty [View] when nothing worth restoring is open: a drive, a replay or a
     * shortcut assignment owns the screen (a drive resumes from its own saved route), a place of Vela's own making
     * (a parked car, a stop, your own location) has no page to reload.
     */
    fun of(s: MapUiState): View {
        if (s.navigating || s.replaying || s.assigningShortcut != null || s.directionsOpen || s.pickingOrigin || s.pickingDest || s.pickingStop) return View(null, null)
        val sel = s.selected?.takeIf { p -> p.name.isNotBlank() && !isOwn(p.id) && finite(p.location.lat, p.location.lng) }
        val place = sel?.let { PlaceRef(it.id, it.name, it.location.lat, it.location.lng, it.featureId, it.address, it.placeType, it.category) }
        // The list is what you were looking at only while it is showing (no place over it): a place opened from it
        // restores as the place, and Back from there is the plain map.
        val query = s.query.trim().takeIf { it.isNotEmpty() && s.results.isNotEmpty() && s.selected == null }
        return View(place, query)
    }

    fun write(h: SavedStateHandle, v: View) {
        val p = v.place
        h[K_ID] = p?.id; h[K_NAME] = p?.name; h[K_LAT] = p?.lat; h[K_LNG] = p?.lng; h[K_FID] = p?.featureId; h[K_ADDR] = p?.address
        h[K_TYPE] = p?.placeType; h[K_CAT] = p?.category
        h[K_QUERY] = v.query
    }

    fun read(h: SavedStateHandle): View {
        val id = h.get<String>(K_ID)
        val name = h.get<String>(K_NAME)
        val lat = h.get<Double>(K_LAT)
        val lng = h.get<Double>(K_LNG)
        val place = if (id != null && name != null && lat != null && lng != null && finite(lat, lng)) PlaceRef(id, name, lat, lng, h.get<String>(K_FID), h.get<String>(K_ADDR), h.get<String>(K_TYPE), h.get<String>(K_CAT)) else null
        return View(place, h.get<String>(K_QUERY)?.takeIf { it.isNotBlank() })
    }

    // Disk copy of the open view (process death that the system's own saved state did not carry: a start with no saved bundle).
    private const val DISK_PREFS = "vela_saved_view"
    private const val DISK_AT = "at"
    /** A return within this long after the process died restores the open place or list. */
    const val DISK_MAX_AGE_MS = 30L * 60_000L
    /** A disk restore this recent, followed by another start that would restore the same view, is a restore loop. */
    const val RESTORE_LOOP_MS = 3L * 60_000L
    private const val DISK_RESTORED_AT = "restoredAt"

    /** How the previous process ended: the user's force-stop never restores; anything else (too little memory, a crash) does. */
    enum class Exit { USER_STOP, KILLED, UNKNOWN }

    /** From `ApplicationExitInfo.reason` (Android 11+; null when unknown): REASON_USER_REQUESTED 10 and REASON_USER_STOPPED 11 are the user's force-stop. */
    fun exitKind(reason: Int?): Exit = when (reason) {
        null -> Exit.UNKNOWN
        10, 11 -> Exit.USER_STOP
        else -> Exit.KILLED
    }

    /** What to open on start and the one VelaRestore line saying why. */
    data class Decision(val view: View, val why: String)

    /**
     * The saved-state bundle wins when it carries a view. With none (the system started the app fresh), the disk copy restores when it is
     * at most [DISK_MAX_AGE_MS] old and the last process did not end by the user's force-stop.
     */
    fun decide(state: View, disk: View?, ageMs: Long, exit: Exit, sinceDiskRestoreMs: Long? = null): Decision {
        val empty = View(null, null)
        if (state.place != null || state.query != null) return Decision(state, "restored from saved state")
        if (disk == null || (disk.place == null && disk.query == null)) return Decision(empty, "nothing restored: nothing was open (exit=$exit)")
        if (exit == Exit.USER_STOP) return Decision(empty, "nothing restored: the user force-stopped the app")
        if (ageMs < 0 || ageMs > DISK_MAX_AGE_MS) return Decision(empty, "nothing restored: the open view is ${ageMs / 60_000} min old (limit ${DISK_MAX_AGE_MS / 60_000})")
        // The same view was put back from disk moments before the process died again: re-opening it would repeat the death
        // (a phone short of memory reopened one page six times in nine minutes).
        if (sinceDiskRestoreMs != null && sinceDiskRestoreMs in 0..RESTORE_LOOP_MS) {
            return Decision(empty, "nothing restored: the same view was restored ${sinceDiskRestoreMs / 1000} s ago and the app died again (loop guard)")
        }
        return Decision(disk, "restored from the disk copy after exit=$exit, ${ageMs / 1000} s old")
    }


    fun writeDisk(ctx: android.content.Context, v: View, nowMs: Long) {
        val e = ctx.getSharedPreferences(DISK_PREFS, android.content.Context.MODE_PRIVATE).edit()
        val p = v.place
        if (p == null && v.query == null) e.clear()
        else {
            // The restore mark stays only while the restored view itself is what is open.
            val sp = ctx.getSharedPreferences(DISK_PREFS, android.content.Context.MODE_PRIVATE)
            if (sp.getString(K_ID, null) != p?.id || sp.getString(K_QUERY, null) != v.query) e.remove(DISK_RESTORED_AT)
            e.putLong(DISK_AT, nowMs).putString(K_ID, p?.id).putString(K_NAME, p?.name).putString(K_FID, p?.featureId).putString(K_ADDR, p?.address)
                .putString(K_TYPE, p?.placeType).putString(K_CAT, p?.category).putString(K_QUERY, v.query)
            if (p != null) e.putString(K_LAT, p.lat.toString()).putString(K_LNG, p.lng.toString()) else e.remove(K_LAT).remove(K_LNG)
        }
        e.apply()
    }

    /** The disk copy and its write time, or null. */
    fun readDisk(ctx: android.content.Context): Pair<View, Long>? {
        val sp = ctx.getSharedPreferences(DISK_PREFS, android.content.Context.MODE_PRIVATE)
        val at = sp.getLong(DISK_AT, 0L).takeIf { it > 0L } ?: return null
        val id = sp.getString(K_ID, null)
        val name = sp.getString(K_NAME, null)
        val lat = sp.getString(K_LAT, null)?.toDoubleOrNull()
        val lng = sp.getString(K_LNG, null)?.toDoubleOrNull()
        val place = if (id != null && name != null && lat != null && lng != null && finite(lat, lng))
            PlaceRef(id, name, lat, lng, sp.getString(K_FID, null), sp.getString(K_ADDR, null), sp.getString(K_TYPE, null), sp.getString(K_CAT, null)) else null
        return View(place, sp.getString(K_QUERY, null)?.takeIf { it.isNotBlank() }) to at
    }

    /** When the disk copy was last put back on screen (wall clock ms), or null. */
    fun diskRestoredAt(ctx: android.content.Context): Long? =
        ctx.getSharedPreferences(DISK_PREFS, android.content.Context.MODE_PRIVATE).getLong(DISK_RESTORED_AT, 0L).takeIf { it > 0L }

    fun markDiskRestored(ctx: android.content.Context, nowMs: Long) {
        ctx.getSharedPreferences(DISK_PREFS, android.content.Context.MODE_PRIVATE).edit().putLong(DISK_RESTORED_AT, nowMs).apply()
    }

    /** The user left on purpose (the activity finished): the disk copy goes, so the next start is the plain map. */
    fun clearDisk(ctx: android.content.Context) { ctx.getSharedPreferences(DISK_PREFS, android.content.Context.MODE_PRIVATE).edit().clear().apply() }

    /** Restore only onto a bare map: a deep link or a tap that got there first wins. */
    fun canRestoreOnto(s: MapUiState): Boolean =
        s.selected == null && s.results.isEmpty() && s.query.isBlank() && !s.searching && !s.navigating && !s.replaying && !s.directionsOpen &&
            !s.pickingOrigin && !s.pickingDest && !s.pickingStop && s.assigningShortcut == null
}
