package app.vela.core.timeline

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.time.LocalDate
import java.time.ZoneId

/** Backup to a user-carried file: round trips, passphrase errors, merges and tamper rejection. */
class TimelineBackupTest {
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

    private fun syncedDb(edits: TimelineDbMemory.() -> Unit = {}): TimelineDbMemory {
        val db = TimelineDbMemory()
        db.syncDay(day, dayPoints())
        db.edits()
        return db
    }

    private fun csvs(store: TimelineStore) =
        store.days().associate { it.toString() to File(tmp.root, "$it.csv").readText() }

    @Test fun `round trip without passphrase keeps rows and csvs`() {
        val store = TimelineStore(tmp.root) { ZoneId.of("UTC") }
        dayPoints().forEach { store.append(it) }
        val db = TimelineDbMemory().also { it.syncDay(store, day) }
        db.setVisitLabel(db.day(day).visits.first().id, "Home")
        val text = TimelineBackup.exportText(db.day(day).visits, db.day(day).trips, csvs(store))
        val back = TimelineBackup.open(text)
        assertEquals(csvs(store), back.days)
        assertEquals(2, back.visits.size)
        assertEquals(1, back.trips.size)
        assertEquals("Home", back.visits.first { it.labelOverride == "Home" }.labelOverride)
        assertEquals(dayPoints().size, back.days.getValue(day.toString()).lines().filter { it.isNotBlank() }.size)
    }

    @Test fun `round trip with passphrase needs the same passphrase`() {
        val db = syncedDb { setVisitLabel(day(day).visits.first().id, "Home") }
        val store = TimelineStore(tmp.root) { ZoneId.of("UTC") }
        dayPoints().forEach { store.append(it) }
        val text = TimelineBackup.exportText(
            db.day(day).visits, db.day(day).trips, csvs(store),
            passphrase = "correct horse", iterations = 2_000,
        )
        val back = TimelineBackup.open(text, "correct horse")
        assertEquals("Home", back.visits.single { it.id == db.day(day).visits.first().id }.labelOverride)
        try {
            TimelineBackup.open(text, "wrong horse")
            fail("expected wrong passphrase")
        } catch (e: TimelineBackupException) {
            assertTrue(e.message!!.contains("passphrase", ignoreCase = true))
        }
        try {
            TimelineBackup.open(text)
            fail("expected passphrase required")
        } catch (e: TimelineBackupException) {
            assertTrue(e.message!!.contains("passphrase", ignoreCase = true))
        }
    }

    @Test fun `merge keeps local overrides and fills only gaps`() {
        val db = syncedDb()
        val visit = db.day(day).visits.first()
        val trip = db.day(day).trips.single()
        db.setVisitLabel(visit.id, "Home")
        db.setTripMode(trip.id, TimelineSegment.Mode.WALKING)
        val localV = db.visit(visit.id)!!
        val localT = db.trip(trip.id)!!
        val backupV = localV.toBackup().copy(labelOverride = "Work", startOverride = visit.startMs + min)
        val backupT = localT.toBackup().copy(modeOverride = "CYCLING", startOverride = trip.startMs + min)
        val mergedV = TimelineBackup.mergeVisits(listOf(localV), listOf(backupV), emptySet()).single()
        val mergedT = TimelineBackup.mergeTrips(listOf(localT), listOf(backupT), emptySet()).single()
        // Local edits win; the backup time correction fills the gap the local row leaves empty.
        assertEquals("Home", mergedV.labelOverride)
        assertEquals(visit.startMs + min, mergedV.startOverride)
        assertEquals(TimelineSegment.Mode.WALKING, mergedT.modeOverride)
        assertEquals(trip.startMs + min, mergedT.startOverride)
        // A backup-only row joins only for a newly added day, never for an existing one.
        assertTrue(TimelineBackup.mergeVisits(emptyList(), listOf(backupV), emptySet()).isEmpty())
        assertEquals(1, TimelineBackup.mergeVisits(emptyList(), listOf(backupV), setOf(day.toString())).size)
    }

    @Test fun `deleted stays deleted through merge and restore`() {
        val store = TimelineStore(tmp.root) { ZoneId.of("UTC") }
        dayPoints().forEach { store.append(it) }
        val db = TimelineDbMemory().also { it.syncDay(store, day) }
        val visit = db.day(day).visits.first()
        val trip = db.day(day).trips.single()
        // A hidden row keeps its flag even when the backup shows it visible.
        db.setVisitDeleted(visit.id, true)
        val hidden = TimelineBackup.mergeVisits(
            listOf(db.visit(visit.id)!!), listOf(db.visit(visit.id)!!.toBackup().copy(deleted = false)), emptySet(),
        ).single()
        assertTrue(hidden.deleted)
        db.setVisitDeleted(visit.id, false)
        // A hard delete (row gone, points gone) is not resurrected: the local day CSV wins,
        // so the resync rebuilds only what is still recorded.
        val text = TimelineBackup.exportText(db.day(day).visits, db.day(day).trips, csvs(store))
        val backup = TimelineBackup.open(text)
        store.removePoints(day, visit.startMs, visit.endMs)
        db.deleteVisit(visit.id)
        val merged = TimelineBackup.mergeCsvs(csvs(store), backup.days)
        assertEquals(store.points(day).size, merged.getValue(day.toString()).lines().filter { it.isNotBlank() }.size)
        val rebuilt = db.syncDay(store, day)
        assertTrue(rebuilt.visits.none { it.id == visit.id })
        assertTrue(
            TimelineBackup.mergeVisits(rebuilt.visits, backup.visits, emptySet()).none { it.id == visit.id },
        )
        assertEquals(1, rebuilt.trips.size)
        // The surviving visit is intact; the trip re-segments around the removed points.
        assertEquals(1, rebuilt.visits.size)
    }

    @Test fun `tampered files are rejected plain and encrypted`() {
        val store = TimelineStore(tmp.root) { ZoneId.of("UTC") }
        dayPoints().forEach { store.append(it) }
        val db = TimelineDbMemory().also {
            it.syncDay(store, day)
            it.setVisitLabel(it.day(day).visits.first().id, "Home")
        }
        val plain = TimelineBackup.exportText(db.day(day).visits, db.day(day).trips, csvs(store))
        try {
            TimelineBackup.open(plain.replace("Home", "Homf"))
            fail("expected tamper rejection")
        } catch (e: TimelineBackupException) {
            assertTrue(e.message!!.contains("damaged", ignoreCase = true))
        }
        val enc = TimelineBackup.exportText(
            db.day(day).visits, db.day(day).trips, csvs(store),
            passphrase = "s3cret", iterations = 2_000,
        )
        val key = "\"ciphertext\":\""
        val at = enc.indexOf(key) + key.length
        val swapped = enc.substring(0, at) +
            (if (enc[at] == 'A') 'B' else 'A') + enc.substring(at + 1)
        try {
            TimelineBackup.open(swapped, "s3cret")
            fail("expected tamper rejection")
        } catch (e: TimelineBackupException) {
            assertTrue(e.message!!.contains("damaged", ignoreCase = true))
        }
        try {
            TimelineBackup.open("""{"format":"other","version":1}""")
            fail("expected format rejection")
        } catch (e: TimelineBackupException) {
            assertTrue(e.message!!.contains("backup", ignoreCase = true))
        }
    }

    @Test fun `existing day csvs are never overwritten, missing days are added`() {
        val merged = TimelineBackup.mergeCsvs(
            mapOf("1970-01-01" to "local"),
            mapOf("1970-01-01" to "backup", "1970-01-02" to "new", "../evil" to "x"),
        )
        assertEquals("local", merged.getValue("1970-01-01"))
        assertEquals("new", merged.getValue("1970-01-02"))
        assertTrue("../evil" !in merged)
    }
}
