package app.vela.core.timeline

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.time.LocalDate
import java.time.ZoneId

/** The day cache: CSV fixes in, stable visit/trip rows out, edits winning over detected values. */
class TimelineDbTest {
    @get:Rule val tmp = TemporaryFolder()

    private val min = 60_000L
    private val day = LocalDate.of(1970, 1, 1)
    private fun pt(minute: Int, lat: Double, lng: Double) = TimelinePoint(minute * min, lat, lng, 10.0)

    // A stay in Davis, a drive across town, a stay there: visit, trip, visit.
    private fun dayPoints() = buildList {
        for (m in 0..20 step 2) add(pt(m, 38.5449 + (m % 3) * 0.00005, -121.7405))
        for (k in 1..9) add(pt(20 + k, 38.5449 - k * 0.0045, -121.7405 + k * 0.0050))
        for (m in 30..60 step 5) add(pt(m, 38.5195, -121.7150 + (m % 2) * 0.00004))
    }

    private fun storedDay(): Pair<TimelineStore, File> {
        val store = TimelineStore(tmp.root) { ZoneId.of("UTC") }
        dayPoints().forEach { store.append(it) }
        return store to File(tmp.root, "$day.csv")
    }

    @Test fun `a day round trips from its csv into the db`() {
        val (store, csv) = storedDay()
        val before = csv.readBytes()
        val db = TimelineDbMemory()
        val synced = db.syncDay(store, day)
        assertEquals(2, synced.visits.size)
        assertEquals(1, synced.trips.size)
        assertEquals(TimelineSegment.Mode.DRIVING, synced.trips.single().mode)
        assertEquals(synced, db.day(day))
        // The CSV stays the readable truth: same fixes, same bytes, never rewritten.
        assertEquals(dayPoints().size, store.points(day).size)
        assertTrue(before.contentEquals(csv.readBytes()))
    }

    @Test fun `an override wins over detected values`() {
        val db = TimelineDbMemory()
        db.syncDay(day, dayPoints())
        val trip = db.day(day).trips.single()
        db.setTripMode(trip.id, TimelineSegment.Mode.WALKING)
        assertEquals(TimelineSegment.Mode.WALKING, db.day(day).trips.single().effectiveMode())
        assertEquals(TimelineSegment.Mode.DRIVING, db.trip(trip.id)?.mode)
        val visit = db.day(day).visits.first()
        db.setVisitLabel(visit.id, "Home")
        assertEquals("Home", db.day(day).visits.first { it.id == visit.id }.effectiveLabel())
        db.setVisitLabel(visit.id, null)
        assertEquals(null, db.visit(visit.id)?.labelOverride)
    }

    @Test fun `a deletion hides a visit but keeps its row`() {
        val db = TimelineDbMemory()
        db.syncDay(day, dayPoints())
        val visit = db.day(day).visits.first()
        db.setVisitDeleted(visit.id, true)
        assertTrue(db.day(day).visits.none { it.id == visit.id })
        assertEquals(true, db.visit(visit.id)?.deleted)
    }

    @Test fun `re-reading the same csv is idempotent and keeps edits`() {
        val db = TimelineDbMemory()
        val first = db.syncDay(day, dayPoints())
        val trip = first.trips.single()
        val visit = first.visits.first()
        db.setTripMode(trip.id, TimelineSegment.Mode.CYCLING)
        db.setVisitDeleted(visit.id, true)
        val second = db.syncDay(day, dayPoints())
        assertEquals(first.visits.map { it.id }.toSet(), second.visits.map { it.id }.toSet() + visit.id)
        assertEquals(first.trips.map { it.id }, second.trips.map { it.id })
        assertEquals(TimelineSegment.Mode.CYCLING, db.trip(trip.id)?.effectiveMode())
        assertEquals(true, db.visit(visit.id)?.deleted)
        val third = db.syncDay(day, dayPoints())
        assertEquals(second.visits.map { it.id }.sorted(), third.visits.map { it.id }.sorted())
        assertEquals(second.trips.map { it.id }.sorted(), third.trips.map { it.id }.sorted())
    }

    @Test fun `a visit time correction wins and survives a re-read`() {
        val db = TimelineDbMemory()
        db.syncDay(day, dayPoints())
        val visit = db.day(day).visits.first()
        val newStart = visit.startMs + 5 * min
        val newEnd = visit.endMs - 5 * min
        db.setVisitTime(visit.id, newStart, newEnd)
        assertEquals(newStart, db.day(day).visits.first { it.id == visit.id }.effectiveStartMs())
        assertEquals(newEnd, db.day(day).visits.first { it.id == visit.id }.effectiveEndMs())
        // The stable id still comes from the detected times, not the correction.
        assertEquals(visit.id, db.visit(visit.id)?.id)
        db.syncDay(day, dayPoints())
        assertEquals(newStart, db.visit(visit.id)?.effectiveStartMs())
        assertEquals(newEnd, db.visit(visit.id)?.effectiveEndMs())
        // Clearing restores the detected times.
        db.setVisitTime(visit.id, null, null)
        assertEquals(visit.startMs, db.visit(visit.id)?.effectiveStartMs())
        assertEquals(visit.endMs, db.visit(visit.id)?.effectiveEndMs())
    }

    @Test fun `a trip mode and time correction wins and clears`() {
        val db = TimelineDbMemory()
        db.syncDay(day, dayPoints())
        val trip = db.day(day).trips.single()
        db.setTripMode(trip.id, TimelineSegment.Mode.TRANSIT)
        db.setTripTime(trip.id, trip.startMs + min, trip.endMs - min)
        assertEquals(TimelineSegment.Mode.TRANSIT, db.day(day).trips.single().effectiveMode())
        assertEquals(trip.startMs + min, db.trip(trip.id)?.effectiveStartMs())
        db.syncDay(day, dayPoints())
        assertEquals(TimelineSegment.Mode.TRANSIT, db.trip(trip.id)?.effectiveMode())
        assertEquals(trip.startMs + min, db.trip(trip.id)?.effectiveStartMs())
        db.setTripMode(trip.id, null)
        db.setTripTime(trip.id, null, null)
        assertEquals(trip.mode, db.trip(trip.id)?.effectiveMode())
        assertEquals(trip.startMs, db.trip(trip.id)?.effectiveStartMs())
    }

    @Test fun `remove then undo restores the visit and the trip`() {
        val db = TimelineDbMemory()
        db.syncDay(day, dayPoints())
        val visit = db.day(day).visits.first()
        val trip = db.day(day).trips.single()
        db.setVisitDeleted(visit.id, true)
        db.setTripDeleted(trip.id, true)
        assertTrue(db.day(day).visits.none { it.id == visit.id })
        assertTrue(db.day(day).trips.none { it.id == trip.id })
        // Undo: the rows were kept, only hidden.
        db.setVisitDeleted(visit.id, false)
        db.setTripDeleted(trip.id, false)
        assertTrue(db.day(day).visits.any { it.id == visit.id })
        assertTrue(db.day(day).trips.any { it.id == trip.id })
        assertEquals(visit.id, db.visit(visit.id)?.id)
        assertEquals(trip.id, db.trip(trip.id)?.id)
    }

    @Test fun `a picked place writes ref plus rename and the rename survives re-match`() {
        val db = TimelineDbMemory()
        db.syncDay(day, dayPoints())
        val visit = db.day(day).visits.first()
        db.setVisitMatch(visit.id, "pack/1", "Detected Shop")
        db.setVisitLabel(visit.id, "Picked Place")
        db.setVisitPlaceRef(visit.id, "saved/2")
        assertEquals("Picked Place", db.day(day).visits.first { it.id == visit.id }.effectiveLabel())
        // A later detected re-match rewrites detected columns only; the rename stands.
        db.setVisitMatch(visit.id, "pack/9", "Other Shop")
        assertEquals("Picked Place", db.day(day).visits.first { it.id == visit.id }.effectiveLabel())
        assertEquals("pack/9", db.visit(visit.id)?.placeRef)
    }

    @Test fun `day ordering follows effective start after a correction`() {
        val db = TimelineDbMemory()
        db.syncDay(day, dayPoints())
        val visits = db.day(day).visits
        assertEquals(2, visits.size)
        val second = visits[1]
        // Move the second visit before the first: it now reads first.
        db.setVisitTime(second.id, visits[0].startMs - 10 * min, visits[0].startMs - 5 * min)
        assertEquals(second.id, db.day(day).visits.first().id)
    }

    private val day2 = LocalDate.of(1970, 1, 2)

    private fun twoDayStore(): TimelineStore {
        val store = TimelineStore(tmp.root) { ZoneId.of("UTC") }
        dayPoints().forEach { store.append(it) }
        dayPoints().map { it.copy(t = it.t + 24 * 60 * min) }.forEach { store.append(it) }
        return store
    }

    @Test fun `range delete removes whole days, csvs and rows`() {
        val store = twoDayStore()
        val db = TimelineDbMemory()
        db.syncDay(store, day)
        db.syncDay(store, day2)
        assertEquals(2, db.day(day).visits.size)
        assertEquals(2, db.day(day2).visits.size)
        val removed = store.deleteRange(day, day2)
        db.deleteRange(day, day2)
        assertEquals(listOf(day, day2), removed)
        assertTrue(store.days().isEmpty())
        assertTrue(db.day(day).visits.isEmpty())
        assertTrue(db.day(day).trips.isEmpty())
        assertTrue(db.day(day2).visits.isEmpty())
        assertTrue(db.day(day2).trips.isEmpty())
    }

    @Test fun `removing one visit rewrites the day csv and keeps the rest`() {
        val store = TimelineStore(tmp.root) { ZoneId.of("UTC") }
        dayPoints().forEach { store.append(it) }
        val db = TimelineDbMemory()
        db.syncDay(store, day)
        val first = db.day(day).visits.first()
        // Minutes 0..20 step 2: 11 fixes belong to the first visit.
        val kept = store.removePoints(day, first.startMs, first.endMs)
        db.deleteVisit(first.id)
        val rebuilt = db.syncDay(store, day)
        assertEquals(dayPoints().size - 11, kept)
        assertEquals(kept, store.points(day).size)
        assertTrue(rebuilt.visits.none { it.id == first.id })
        assertEquals(1, rebuilt.visits.size)
        assertEquals(1, rebuilt.trips.size)
        // A later re-read still cannot bring the visit back.
        assertTrue(db.syncDay(store, day).visits.none { it.id == first.id })
    }

    @Test fun `prune by age drops old days, csvs and rows`() {
        val store = twoDayStore()
        val db = TimelineDbMemory()
        db.syncDay(store, day)
        db.syncDay(store, day2)
        val pruned = store.pruneBefore(day2)
        db.pruneBefore(day2)
        assertEquals(listOf(day), pruned)
        assertEquals(listOf(day2), store.days())
        assertTrue(db.day(day).visits.isEmpty())
        assertTrue(db.day(day).trips.isEmpty())
        assertEquals(2, db.day(day2).visits.size)
        assertEquals(1, db.day(day2).trips.size)
    }

    @Test fun `deleted rows never reappear after a resync`() {
        val store = TimelineStore(tmp.root) { ZoneId.of("UTC") }
        dayPoints().forEach { store.append(it) }
        val db = TimelineDbMemory()
        db.syncDay(store, day)
        val trip = db.day(day).trips.single()
        store.removePoints(day, trip.startMs, trip.endMs)
        db.deleteTrip(trip.id)
        db.syncDay(store, day)
        assertTrue(db.day(day).trips.isEmpty())
        assertEquals(2, db.day(day).visits.size)
        // And again from the raw store: still gone, visits intact.
        db.syncDay(store, day)
        assertTrue(db.day(day).trips.isEmpty())
        assertEquals(2, db.day(day).visits.size)
    }
}
