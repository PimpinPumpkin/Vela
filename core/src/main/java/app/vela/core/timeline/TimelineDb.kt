package app.vela.core.timeline

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import app.vela.core.model.LatLng
import java.time.LocalDate

/**
 * One detected stay with its user edits: [lat]/[lng] is the visit center, [placeRef] the matched
 * place (null until the offline matcher fills it), [label] the detected name, [labelOverride] a
 * rename, [startOverride]/[endOverride] corrected times (null = detected time stands), and
 * [deleted] hides the visit while keeping the row for auditable history.
 */
data class StoredVisit(
    val id: String,
    val day: String,
    val startMs: Long,
    val endMs: Long,
    val lat: Double,
    val lng: Double,
    val placeRef: String?,
    val label: String?,
    val labelOverride: String?,
    val startOverride: Long?,
    val endOverride: Long?,
    val deleted: Boolean,
) {
    /** What the day view shows: a rename wins over the detected name. */
    fun effectiveLabel(): String? = labelOverride ?: label

    /** What the day view shows: a corrected time wins over the detected time. */
    fun effectiveStartMs(): Long = startOverride ?: startMs

    fun effectiveEndMs(): Long = endOverride ?: endMs
}

/**
 * One detected trip with its user edits: [mode] is the detected mode, [modeOverride] a manual
 * correction, [startOverride]/[endOverride] corrected times (null = detected time stands),
 * [distanceM] the detected length, and [deleted] hides the trip while keeping the row.
 * The path is never copied here: (day, startMs, endMs) points back into the day CSV.
 */
data class StoredTrip(
    val id: String,
    val day: String,
    val startMs: Long,
    val endMs: Long,
    val mode: TimelineSegment.Mode,
    val modeOverride: TimelineSegment.Mode?,
    val startOverride: Long?,
    val endOverride: Long?,
    val distanceM: Double,
    val deleted: Boolean,
) {
    /** What the day view shows: a manual correction wins over the detected mode. */
    fun effectiveMode(): TimelineSegment.Mode = modeOverride ?: mode

    /** What the day view shows: a corrected time wins over the detected time. */
    fun effectiveStartMs(): Long = startOverride ?: startMs

    fun effectiveEndMs(): Long = endOverride ?: endMs
}

/** The visible (non-deleted) rows of one day, oldest first. */
data class DayTimeline(val visits: List<StoredVisit>, val trips: List<StoredTrip>)

/**
 * Stable ids plus segment-to-row mapping, shared by both stores below so a day rebuilt from the
 * same CSV yields the same ids: re-reading never duplicates rows and never drops user edits.
 */
object TimelineDbSync {
    fun visitId(day: LocalDate, startMs: Long, endMs: Long): String = "$day/V$startMs-$endMs"

    fun tripId(day: LocalDate, startMs: Long, endMs: Long): String = "$day/T$startMs-$endMs"

    /** Detected rows for [points]: overrides null, nothing deleted. */
    fun build(day: LocalDate, points: List<TimelinePoint>, transitStops: List<LatLng> = emptyList()): DayTimeline {
        val visits = ArrayList<StoredVisit>()
        val trips = ArrayList<StoredTrip>()
        for (s in TimelineSegmenter.segment(points, transitStops)) {
            when (s) {
                is TimelineSegment.Visit -> visits += StoredVisit(
                    visitId(day, s.startMs, s.endMs), day.toString(), s.startMs, s.endMs,
                    s.center.lat, s.center.lng, null, null, null, null, null, false,
                )
                is TimelineSegment.Move -> trips += StoredTrip(
                    tripId(day, s.startMs, s.endMs), day.toString(), s.startMs, s.endMs,
                    s.mode, null, null, null, s.distanceM, false,
                )
            }
        }
        return DayTimeline(visits, trips)
    }
}

/**
 * The day cache behind the timeline, pure JVM: same ids and merge rules as [TimelineDb], kept in
 * maps so unit tests run without Android. [syncDay] rebuilds a day from its fixes and merges user
 * edits by id (overrides and deletions survive re-reads); rows of the day that no longer segment
 * from the same fixes are pruned.
 */
class TimelineDbMemory {
    private val visits = LinkedHashMap<String, StoredVisit>()
    private val trips = LinkedHashMap<String, StoredTrip>()

    /** Migrate-nothing reader: builds rows from the day CSV on demand; the CSV is only read. */
    fun syncDay(store: TimelineStore, day: LocalDate, transitStops: List<LatLng> = emptyList()): DayTimeline =
        syncDay(day, store.points(day), transitStops)

    fun syncDay(day: LocalDate, points: List<TimelinePoint>, transitStops: List<LatLng> = emptyList()): DayTimeline {
        val built = TimelineDbSync.build(day, points, transitStops)
        for (v in built.visits) {
            val old = visits[v.id]
            // A rebuild keeps the detected name (placeRef/label, written by TimelineMatch via
            // setVisitMatch) as well as the user's edits: same id = same visit, and a changed
            // visit gets a new id with a fresh row anyway.
            visits[v.id] = v.copy(placeRef = v.placeRef ?: old?.placeRef, label = v.label ?: old?.label, labelOverride = old?.labelOverride, startOverride = old?.startOverride, endOverride = old?.endOverride, deleted = old?.deleted ?: false)
        }
        for (t in built.trips) {
            val old = trips[t.id]
            trips[t.id] = t.copy(modeOverride = old?.modeOverride, startOverride = old?.startOverride, endOverride = old?.endOverride, deleted = old?.deleted ?: false)
        }
        val keepV = built.visits.map { it.id }.toSet()
        val keepT = built.trips.map { it.id }.toSet()
        visits.keys.toList().filter { visits[it]?.day == day.toString() && it !in keepV }.forEach { visits.remove(it) }
        trips.keys.toList().filter { trips[it]?.day == day.toString() && it !in keepT }.forEach { trips.remove(it) }
        return day(day)
    }

    /** Visible rows of [day] (deleted hidden), oldest first by effective start. */
    fun day(day: LocalDate): DayTimeline {
        val key = day.toString()
        return DayTimeline(
            visits.values.filter { it.day == key && !it.deleted }.sortedBy { it.effectiveStartMs() },
            trips.values.filter { it.day == key && !it.deleted }.sortedBy { it.effectiveStartMs() },
        )
    }

    /** One row by id, deleted or not (deleted rows stay readable for audit). */
    fun visit(id: String): StoredVisit? = visits[id]

    fun trip(id: String): StoredTrip? = trips[id]

    fun setVisitLabel(id: String, label: String?) {
        visits[id]?.let { visits[id] = it.copy(labelOverride = label?.ifBlank { null }) }
    }

    fun setVisitPlaceRef(id: String, ref: String?) {
        visits[id]?.let { visits[id] = it.copy(placeRef = ref) }
    }

    /**
     * A detected (offline-matcher) name from [TimelineMatch]: fills the detected columns
     * only, never the rename, so a re-match or a re-read can never override a user's edit.
     * Nulls clear a stale detected name (the place left the phone); the rename survives.
     */
    fun setVisitMatch(id: String, placeRef: String?, label: String?) {
        visits[id]?.let { visits[id] = it.copy(placeRef = placeRef, label = label?.ifBlank { null }) }
    }

    fun setVisitDeleted(id: String, deleted: Boolean) {
        visits[id]?.let { visits[id] = it.copy(deleted = deleted) }
    }

    /**
     * Corrected visit times from the edit sheet: nulls keep the detected time, so passing
     * (null, null) clears a previous correction. Times never touch the CSV; the stable id
     * (built from detected times) stays put and the day view shows the effective times.
     */
    fun setVisitTime(id: String, startOverride: Long?, endOverride: Long?) {
        visits[id]?.let { visits[id] = it.copy(startOverride = startOverride, endOverride = endOverride) }
    }

    fun setTripMode(id: String, mode: TimelineSegment.Mode?) {
        trips[id]?.let { trips[id] = it.copy(modeOverride = mode) }
    }

    /**
     * Corrected trip times, same contract as [setVisitTime]: overrides only, never the CSV.
     * The drawn path still comes from the detected (day, startMs, endMs) range in the CSV.
     */
    fun setTripTime(id: String, startOverride: Long?, endOverride: Long?) {
        trips[id]?.let { trips[id] = it.copy(startOverride = startOverride, endOverride = endOverride) }
    }

    fun setTripDeleted(id: String, deleted: Boolean) {
        trips[id]?.let { trips[id] = it.copy(deleted = deleted) }
    }

    /**
     * Hard deletes: the row is gone, not hidden. Callers also remove the raw fixes from
     * the day CSV (TimelineStore.removePoints for one row, delete for a whole day), so a later
     * syncDay rebuild can never bring the row back.
     */
    fun deleteVisit(id: String) {
        visits.remove(id)
    }

    fun deleteTrip(id: String) {
        trips.remove(id)
    }

    /** Drops every row of [day] (a Google day delete, after the day CSV is deleted). */
    fun deleteDay(day: LocalDate) {
        val key = day.toString()
        visits.keys.toList().filter { visits[it]?.day == key }.forEach { visits.remove(it) }
        trips.keys.toList().filter { trips[it]?.day == key }.forEach { trips.remove(it) }
    }

    /** Drops every row from [start] to [end] inclusive (a Google date-range delete). */
    fun deleteRange(start: LocalDate, end: LocalDate) {
        var d = start
        while (!d.isAfter(end)) {
            deleteDay(d)
            d = d.plusDays(1)
        }
    }

    fun deleteAll() {
        visits.clear()
        trips.clear()
    }

    /** Drops every row older than [cutoff] (the auto-delete prune). */
    fun pruneBefore(cutoff: LocalDate) {
        visits.keys.toList().filter { runCatching { LocalDate.parse(visits[it]?.day) }.getOrNull()?.isBefore(cutoff) == true }.forEach { visits.remove(it) }
        trips.keys.toList().filter { runCatching { LocalDate.parse(trips[it]?.day) }.getOrNull()?.isBefore(cutoff) == true }.forEach { trips.remove(it) }
    }
}

/**
 * The timeline on the phone: one SQLite DB `timeline.db` (plain `SQLiteOpenHelper`, like the pack
 * stores; no Room dependency) holding one row per visit and trip per day, with label and mode
 * overrides plus deletion flags as columns. Fixes are NOT duplicated here: the per-day CSV files
 * stay the fix log and the readable truth, and [syncDay] only reads them, never rewrites them.
 * The one write to a CSV is a true delete: removing one row drops its points from the day file
 * (TimelineStore.removePoints, atomic), deleting a day or a range deletes whole day files.
 */
class TimelineDb(context: Context) : AutoCloseable {
    private val helper = object : SQLiteOpenHelper(context, DB_NAME, null, 2) {
        override fun onCreate(db: SQLiteDatabase) {
            db.execSQL(
                "CREATE TABLE visits(id TEXT PRIMARY KEY, day TEXT, startMs INTEGER, endMs INTEGER, " +
                    "lat REAL, lng REAL, placeRef TEXT, label TEXT, labelOverride TEXT, " +
                    "startOverride INTEGER, endOverride INTEGER, deleted INTEGER)",
            )
            db.execSQL("CREATE INDEX idx_visits_day ON visits(day)")
            db.execSQL(
                "CREATE TABLE trips(id TEXT PRIMARY KEY, day TEXT, startMs INTEGER, endMs INTEGER, " +
                    "mode TEXT, modeOverride TEXT, startOverride INTEGER, endOverride INTEGER, " +
                    "distanceM REAL, deleted INTEGER)",
            )
            db.execSQL("CREATE INDEX idx_trips_day ON trips(day)")
        }

        override fun onUpgrade(db: SQLiteDatabase, old: Int, new: Int) {
            if (old < 2) {
                runCatching { db.execSQL("ALTER TABLE visits ADD COLUMN startOverride INTEGER") }
                runCatching { db.execSQL("ALTER TABLE visits ADD COLUMN endOverride INTEGER") }
                runCatching { db.execSQL("ALTER TABLE trips ADD COLUMN startOverride INTEGER") }
                runCatching { db.execSQL("ALTER TABLE trips ADD COLUMN endOverride INTEGER") }
                return
            }
            db.execSQL("DROP TABLE IF EXISTS visits")
            db.execSQL("DROP TABLE IF EXISTS trips")
            onCreate(db)
        }
    }

    /** Migrate-nothing reader: builds rows from the day CSV on demand; the CSV is only read. */
    fun syncDay(store: TimelineStore, day: LocalDate, transitStops: List<LatLng> = emptyList()): DayTimeline =
        syncDay(day, store.points(day), transitStops)

    fun syncDay(day: LocalDate, points: List<TimelinePoint>, transitStops: List<LatLng> = emptyList()): DayTimeline {
        val built = TimelineDbSync.build(day, points, transitStops)
        val db = helper.writableDatabase
        db.beginTransaction()
        try {
            val oldV = edits(db, "visits", day)
            for (v in built.visits) {
                val old = oldV[v.id]
                db.insertWithOnConflict("visits", null, ContentValues().apply {
                    put("id", v.id); put("day", v.day)
                    put("startMs", v.startMs); put("endMs", v.endMs)
                    put("lat", v.lat); put("lng", v.lng)
                    // Same merge as the memory store: a rebuild keeps the detected name the
                    // offline matcher wrote as well as the user's edits (same id = same visit).
                    put("placeRef", old?.placeRef ?: v.placeRef); put("label", v.label ?: old?.label)
                    put("labelOverride", old?.labelOverride ?: v.labelOverride)
                    if (old?.startOverride != null) put("startOverride", old.startOverride) else putNull("startOverride")
                    if (old?.endOverride != null) put("endOverride", old.endOverride) else putNull("endOverride")
                    put("deleted", if (old?.deleted == true) 1 else 0)
                }, SQLiteDatabase.CONFLICT_REPLACE)
            }
            for (id in oldV.keys - built.visits.map { it.id }.toSet()) {
                db.delete("visits", "id=?", arrayOf(id))
            }
            val oldT = modeEdits(db, day)
            for (t in built.trips) {
                val old = oldT[t.id]
                db.insertWithOnConflict("trips", null, ContentValues().apply {
                    put("id", t.id); put("day", t.day)
                    put("startMs", t.startMs); put("endMs", t.endMs)
                    put("mode", t.mode.name); put("modeOverride", old?.mode?.name)
                    if (old?.start != null) put("startOverride", old.start) else putNull("startOverride")
                    if (old?.end != null) put("endOverride", old.end) else putNull("endOverride")
                    put("distanceM", t.distanceM)
                    put("deleted", if (old?.deleted == true) 1 else 0)
                }, SQLiteDatabase.CONFLICT_REPLACE)
            }
            for (id in oldT.keys - built.trips.map { it.id }.toSet()) {
                db.delete("trips", "id=?", arrayOf(id))
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        return day(day)
    }

    /** Visible rows of [day] (deleted hidden), oldest first by effective start. */
    fun day(day: LocalDate): DayTimeline {
        val db = helper.readableDatabase
        val visits = ArrayList<StoredVisit>()
        db.rawQuery(
            "SELECT id,day,startMs,endMs,lat,lng,placeRef,label,labelOverride,startOverride,endOverride,deleted FROM visits " +
                "WHERE day=? AND deleted=0 ORDER BY COALESCE(startOverride,startMs)",
            arrayOf(day.toString()),
        ).use { c ->
            while (c.moveToNext()) {
                visits += StoredVisit(
                    c.getString(0), c.getString(1), c.getLong(2), c.getLong(3),
                    c.getDouble(4), c.getDouble(5), c.getString(6), c.getString(7),
                    c.getString(8),
                    if (c.isNull(9)) null else c.getLong(9),
                    if (c.isNull(10)) null else c.getLong(10),
                    c.getInt(11) != 0,
                )
            }
        }
        val trips = ArrayList<StoredTrip>()
        db.rawQuery(
            "SELECT id,day,startMs,endMs,mode,modeOverride,startOverride,endOverride,distanceM,deleted FROM trips " +
                "WHERE day=? AND deleted=0 ORDER BY COALESCE(startOverride,startMs)",
            arrayOf(day.toString()),
        ).use { c ->
            while (c.moveToNext()) {
                trips += StoredTrip(
                    c.getString(0), c.getString(1), c.getLong(2), c.getLong(3),
                    TimelineSegment.Mode.valueOf(c.getString(4)),
                    c.getString(5)?.let { TimelineSegment.Mode.valueOf(it) },
                    if (c.isNull(6)) null else c.getLong(6),
                    if (c.isNull(7)) null else c.getLong(7),
                    c.getDouble(8), c.getInt(9) != 0,
                )
            }
        }
        return DayTimeline(visits, trips)
    }

    /** One row by id, deleted or not (deleted rows stay readable for audit). */
    fun visit(id: String): StoredVisit? {
        helper.readableDatabase.rawQuery(
            "SELECT id,day,startMs,endMs,lat,lng,placeRef,label,labelOverride,startOverride,endOverride,deleted FROM visits WHERE id=?",
            arrayOf(id),
        ).use { c ->
            if (!c.moveToFirst()) return null
            return StoredVisit(
                c.getString(0), c.getString(1), c.getLong(2), c.getLong(3),
                c.getDouble(4), c.getDouble(5), c.getString(6), c.getString(7),
                c.getString(8),
                if (c.isNull(9)) null else c.getLong(9),
                if (c.isNull(10)) null else c.getLong(10),
                c.getInt(11) != 0,
            )
        }
    }

    fun trip(id: String): StoredTrip? {
        helper.readableDatabase.rawQuery(
            "SELECT id,day,startMs,endMs,mode,modeOverride,startOverride,endOverride,distanceM,deleted FROM trips WHERE id=?",
            arrayOf(id),
        ).use { c ->
            if (!c.moveToFirst()) return null
            return StoredTrip(
                c.getString(0), c.getString(1), c.getLong(2), c.getLong(3),
                TimelineSegment.Mode.valueOf(c.getString(4)),
                c.getString(5)?.let { TimelineSegment.Mode.valueOf(it) },
                if (c.isNull(6)) null else c.getLong(6),
                if (c.isNull(7)) null else c.getLong(7),
                c.getDouble(8), c.getInt(9) != 0,
            )
        }
    }

    fun setVisitLabel(id: String, label: String?) {
        helper.writableDatabase.update(
            "visits", ContentValues().apply { put("labelOverride", label?.ifBlank { null }) },
            "id=?", arrayOf(id),
        )
    }

    fun setVisitPlaceRef(id: String, ref: String?) {
        helper.writableDatabase.update(
            "visits", ContentValues().apply { put("placeRef", ref) }, "id=?", arrayOf(id),
        )
    }

    /**
     * A detected (offline-matcher) name from [TimelineMatch]: fills the detected columns
     * only, never the rename, so a re-match or a re-read can never override a user's edit.
     * Nulls clear a stale detected name (the place left the phone); the rename survives.
     */
    fun setVisitMatch(id: String, placeRef: String?, label: String?) {
        helper.writableDatabase.update(
            "visits", ContentValues().apply {
                put("placeRef", placeRef)
                put("label", label?.ifBlank { null })
            },
            "id=?", arrayOf(id),
        )
    }

    fun setVisitDeleted(id: String, deleted: Boolean) {
        helper.writableDatabase.update(
            "visits", ContentValues().apply { put("deleted", if (deleted) 1 else 0) },
            "id=?", arrayOf(id),
        )
    }

    /**
     * Corrected visit times from the edit sheet: nulls keep the detected time, so passing
     * (null, null) clears a previous correction. Times never touch the CSV; the stable id
     * (built from detected times) stays put and the day view shows the effective times.
     */
    fun setVisitTime(id: String, startOverride: Long?, endOverride: Long?) {
        helper.writableDatabase.update(
            "visits", ContentValues().apply {
                if (startOverride != null) put("startOverride", startOverride) else putNull("startOverride")
                if (endOverride != null) put("endOverride", endOverride) else putNull("endOverride")
            },
            "id=?", arrayOf(id),
        )
    }

    fun setTripMode(id: String, mode: TimelineSegment.Mode?) {
        helper.writableDatabase.update(
            "trips", ContentValues().apply { put("modeOverride", mode?.name) }, "id=?", arrayOf(id),
        )
    }

    /**
     * Corrected trip times, same contract as [setVisitTime]: overrides only, never the CSV.
     * The drawn path still comes from the detected (day, startMs, endMs) range in the CSV.
     */
    fun setTripTime(id: String, startOverride: Long?, endOverride: Long?) {
        helper.writableDatabase.update(
            "trips", ContentValues().apply {
                if (startOverride != null) put("startOverride", startOverride) else putNull("startOverride")
                if (endOverride != null) put("endOverride", endOverride) else putNull("endOverride")
            },
            "id=?", arrayOf(id),
        )
    }

    fun setTripDeleted(id: String, deleted: Boolean) {
        helper.writableDatabase.update(
            "trips", ContentValues().apply { put("deleted", if (deleted) 1 else 0) },
            "id=?", arrayOf(id),
        )
    }

    /**
     * Hard deletes: the row is gone, not hidden. Callers also remove the raw fixes from
     * the day CSV (TimelineStore.removePoints for one row, delete for a whole day), so a later
     * syncDay rebuild can never bring the row back.
     */
    fun deleteVisit(id: String) {
        helper.writableDatabase.delete("visits", "id=?", arrayOf(id))
    }

    fun deleteTrip(id: String) {
        helper.writableDatabase.delete("trips", "id=?", arrayOf(id))
    }

    /** Drops every row of [day] (a Google day delete, after the day CSV is deleted). */
    fun deleteDay(day: LocalDate) {
        helper.writableDatabase.delete("visits", "day=?", arrayOf(day.toString()))
        helper.writableDatabase.delete("trips", "day=?", arrayOf(day.toString()))
    }

    /** Drops every row from [start] to [end] inclusive (a Google date-range delete). */
    fun deleteRange(start: LocalDate, end: LocalDate) {
        val db = helper.writableDatabase
        db.delete("visits", "day>=? AND day<=?", arrayOf(start.toString(), end.toString()))
        db.delete("trips", "day>=? AND day<=?", arrayOf(start.toString(), end.toString()))
    }

    fun deleteAll() {
        helper.writableDatabase.delete("visits", null, null)
        helper.writableDatabase.delete("trips", null, null)
    }

    /** Drops every row older than [cutoff] (the auto-delete prune; ISO days order lexically). */
    fun pruneBefore(cutoff: LocalDate) {
        val db = helper.writableDatabase
        db.delete("visits", "day<?", arrayOf(cutoff.toString()))
        db.delete("trips", "day<?", arrayOf(cutoff.toString()))
    }

    override fun close() = helper.close()

    private data class VisitCols(
        val placeRef: String?,
        val label: String?,
        val labelOverride: String?,
        val startOverride: Long?,
        val endOverride: Long?,
        val deleted: Boolean,
    )

    private fun edits(db: SQLiteDatabase, table: String, day: LocalDate): Map<String, VisitCols> {
        val out = LinkedHashMap<String, VisitCols>()
        val cols = if (table == "visits") "id,placeRef,label,labelOverride,startOverride,endOverride,deleted" else "id,placeRef,label,labelOverride,deleted"
        db.rawQuery("SELECT $cols FROM $table WHERE day=?", arrayOf(day.toString())).use { c ->
            while (c.moveToNext()) {
                if (table == "visits") {
                    out[c.getString(0)] = VisitCols(
                        c.getString(1), c.getString(2), c.getString(3),
                        if (c.isNull(4)) null else c.getLong(4),
                        if (c.isNull(5)) null else c.getLong(5),
                        c.getInt(6) != 0,
                    )
                } else {
                    out[c.getString(0)] = VisitCols(c.getString(1), c.getString(2), c.getString(3), null, null, c.getInt(4) != 0)
                }
            }
        }
        return out
    }

    private data class TripCols(
        val mode: TimelineSegment.Mode?,
        val start: Long?,
        val end: Long?,
        val deleted: Boolean,
    )

    private fun modeEdits(db: SQLiteDatabase, day: LocalDate): Map<String, TripCols> {
        val out = LinkedHashMap<String, TripCols>()
        db.rawQuery("SELECT id,modeOverride,startOverride,endOverride,deleted FROM trips WHERE day=?", arrayOf(day.toString())).use { c ->
            while (c.moveToNext()) {
                out[c.getString(0)] = TripCols(
                    c.getString(1)?.let { TimelineSegment.Mode.valueOf(it) },
                    if (c.isNull(2)) null else c.getLong(2),
                    if (c.isNull(3)) null else c.getLong(3),
                    c.getInt(4) != 0,
                )
            }
        }
        return out
    }

    companion object {
        const val DB_NAME = "timeline.db"
    }
}
