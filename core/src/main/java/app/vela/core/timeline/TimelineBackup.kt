package app.vela.core.timeline

import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/**
 * Backup and restore of the timeline as a user-carried file: Google keeps an
 * encrypted server backup, Vela has no server, so the user saves/loads one JSON file through
 * the system file picker (Storage Access Framework, no new permissions; wiring in
 * TimelinePage). The file holds the raw day CSVs plus the derived visit/trip rows with
 * their overrides, so a restore rebuilds the same stable ids.
 *
 * Crypto is platform-only: AES-256-GCM with a PBKDF2WithHmacSHA256 key (no new dependency;
 * neither Argon2 nor Tink is on the classpath). A stored key check tells a wrong passphrase
 * apart from a damaged file: the check compares first, so GCM failures after a matching
 * check mean tampering.
 *
 * Merge rules (a restore never loses user truth): rows merge by stable id with the local
 * row winning every conflict (overrides and the deleted flag are kept); a backup row fills
 * only override columns the local row leaves empty. Day CSVs merge per day with the local
 * day winning wholesale: a day file already on the phone is never rewritten, days absent
 * from the phone are added. Because import never re-adds points to an existing day and
 * never inserts a row without its day, a hard-deleted visit or trip (row gone, its
 * points gone from the day CSV) stays deleted on the same phone, while a fresh phone with
 * no days restores everything. Whole deleted days on the same phone do come back (a day
 * file absent locally is indistinguishable from a day never recorded); per-day tombstones
 * are the follow-up, proposed in research/timeline-j10.md.
 */
class TimelineBackupException(message: String) : Exception(message)

@Serializable
data class BackupVisit(
    val id: String,
    val day: String,
    val startMs: Long,
    val endMs: Long,
    val lat: Double,
    val lng: Double,
    val placeRef: String? = null,
    val label: String? = null,
    val labelOverride: String? = null,
    val startOverride: Long? = null,
    val endOverride: Long? = null,
    val deleted: Boolean = false,
)

@Serializable
data class BackupTrip(
    val id: String,
    val day: String,
    val startMs: Long,
    val endMs: Long,
    val mode: String,
    val modeOverride: String? = null,
    val startOverride: Long? = null,
    val endOverride: Long? = null,
    val distanceM: Double = 0.0,
    val deleted: Boolean = false,
)

@Serializable
data class BackupPayload(
    val days: Map<String, String> = emptyMap(),
    val visits: List<BackupVisit> = emptyList(),
    val trips: List<BackupTrip> = emptyList(),
    val checksum: String = "",
)

@Serializable
data class BackupFile(
    val format: String = TimelineBackup.FORMAT,
    val version: Int = TimelineBackup.VERSION,
    val exportedAt: Long = 0L,
    val encrypted: Boolean = false,
    val kdf: String? = null,
    val iterations: Int? = null,
    val salt: String? = null,
    val iv: String? = null,
    val keyCheck: String? = null,
    val ciphertext: String? = null,
    val payload: BackupPayload? = null,
)

fun StoredVisit.toBackup() = BackupVisit(
    id, day, startMs, endMs, lat, lng, placeRef, label,
    labelOverride, startOverride, endOverride, deleted,
)

fun StoredTrip.toBackup() = BackupTrip(
    id, day, startMs, endMs, mode.name, modeOverride?.name,
    startOverride, endOverride, distanceM, deleted,
)

object TimelineBackup {
    const val FORMAT = "vela-timeline-backup"
    const val VERSION = 1
    const val ITERATIONS = 210_000
    private const val KDF = "PBKDF2WithHmacSHA256"
    private const val CHECK_LABEL = "vela-timeline-backup-check-v1"
    private val DAY_KEY = Regex("\\d{4}-\\d{2}-\\d{2}")
    private val json = Json

    /**
     * One JSON file's text from live rows plus raw day CSVs ([day] to CSV text). Blank
     * [passphrase] writes it plainly; otherwise the payload is AES-GCM sealed. Day keys
     * outside YYYY-MM-DD are dropped, never written to disk on import.
     */
    fun exportText(
        visits: List<StoredVisit>,
        trips: List<StoredTrip>,
        csvs: Map<String, String>,
        exportedAt: Long = System.currentTimeMillis(),
        passphrase: String? = null,
        iterations: Int = ITERATIONS,
    ): String {
        val payload = sealedPayload(csvs, visits.map { it.toBackup() }, trips.map { it.toBackup() })
        if (passphrase.isNullOrBlank()) {
            return json.encodeToString(BackupFile(exportedAt = exportedAt, payload = payload))
        }
        require(iterations in 1_000..5_000_000) { "iterations out of range" }
        val salt = ByteArray(16).also { SecureRandom().nextBytes(it) }
        val iv = ByteArray(12).also { SecureRandom().nextBytes(it) }
        val key = derive(passphrase, salt, iterations)
        val ct = Cipher.getInstance("AES/GCM/NoPadding").apply {
            init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, iv))
        }.doFinal(json.encodeToString(payload).toByteArray(Charsets.UTF_8))
        val b64 = Base64.getEncoder()
        return json.encodeToString(
            BackupFile(
                exportedAt = exportedAt, encrypted = true, kdf = KDF, iterations = iterations,
                salt = b64.encodeToString(salt), iv = b64.encodeToString(iv),
                keyCheck = keyCheckHex(key), ciphertext = b64.encodeToString(ct),
            ),
        )
    }

    /** Parses and verifies a file from [exportText]: wrong passphrase, damage and format each fail distinctly. */
    fun open(text: String, passphrase: String? = null): BackupPayload {
        val file = runCatching { json.decodeFromString<BackupFile>(text) }.getOrNull()
            ?: throw TimelineBackupException("Not a Vela timeline backup file.")
        if (file.format != FORMAT) throw TimelineBackupException("Not a Vela timeline backup file.")
        if (file.version > VERSION) throw TimelineBackupException("This backup needs a newer Vela.")
        if (file.version < VERSION) throw TimelineBackupException("This backup file is damaged.")
        if (!file.encrypted) {
            val payload = file.payload ?: throw TimelineBackupException("This backup file is damaged.")
            return checked(payload)
        }
        if (passphrase.isNullOrBlank()) throw TimelineBackupException("Enter the passphrase for this backup.")
        val iterations = file.iterations
        if (file.kdf != KDF || iterations == null || iterations !in 1_000..5_000_000) {
            throw TimelineBackupException("This backup file is damaged.")
        }
        val dec = Base64.getDecoder()
        val salt = runCatching { dec.decode(file.salt) }.getOrNull()
        val iv = runCatching { dec.decode(file.iv) }.getOrNull()
        val ct = runCatching { dec.decode(file.ciphertext) }.getOrNull()
        val check = file.keyCheck
        if (salt == null || salt.size != 16 || iv == null || iv.size != 12 || ct == null || check == null) {
            throw TimelineBackupException("This backup file is damaged.")
        }
        val key = derive(passphrase, salt, iterations)
        if (!MessageDigest.isEqual(keyCheckHex(key).toByteArray(), check.toByteArray())) {
            throw TimelineBackupException("Wrong passphrase.")
        }
        val plain = runCatching {
            Cipher.getInstance("AES/GCM/NoPadding").apply {
                init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, iv))
            }.doFinal(ct)
        }.getOrNull() ?: throw TimelineBackupException("This backup file is damaged.")
        val payload = runCatching { json.decodeFromString<BackupPayload>(plain.toString(Charsets.UTF_8)) }.getOrNull()
            ?: throw TimelineBackupException("This backup file is damaged.")
        return checked(payload)
    }

    /** Day CSVs merged per day: a local day wins wholesale and is never rewritten; absent days are added. */
    fun mergeCsvs(local: Map<String, String>, backup: Map<String, String>): Map<String, String> {
        val out = LinkedHashMap(local)
        for ((day, csv) in backup) if (day !in out && DAY_KEY.matches(day)) out[day] = csv
        return out
    }

    /**
     * Rows merged by stable id for one store: local rows win every conflict (overrides and
     * the deleted flag are kept, so deleted stays deleted); backup rows fill only ids the
     * local store lacks AND only for [addableDays] (days the import just added), so a row
     * hard-deleted from an existing day is never resurrected. Null local overrides are
     * filled from the backup row.
     */
    fun mergeVisits(local: List<StoredVisit>, backup: List<BackupVisit>, addableDays: Set<String>): List<StoredVisit> {
        val byId = backup.associateBy { it.id }
        val localIds = local.map { it.id }.toSet()
        val out = local.map { v ->
            val b = byId[v.id] ?: return@map v
            v.copy(
                placeRef = v.placeRef ?: b.placeRef, label = v.label ?: b.label,
                labelOverride = v.labelOverride ?: b.labelOverride,
                startOverride = v.startOverride ?: b.startOverride,
                endOverride = v.endOverride ?: b.endOverride,
            )
        }
        val added = backup.filter { it.id !in localIds && it.day in addableDays && DAY_KEY.matches(it.day) }
        return out + added.map { it.toStored() }
    }

    /** Same contract as [mergeVisits] for trips. */
    fun mergeTrips(local: List<StoredTrip>, backup: List<BackupTrip>, addableDays: Set<String>): List<StoredTrip> {
        val byId = backup.associateBy { it.id }
        val localIds = local.map { it.id }.toSet()
        val out = local.map { t ->
            val b = byId[t.id] ?: return@map t
            t.copy(
                modeOverride = t.modeOverride ?: runCatching { b.modeOverride?.let { TimelineSegment.Mode.valueOf(it) } }.getOrNull(),
                startOverride = t.startOverride ?: b.startOverride,
                endOverride = t.endOverride ?: b.endOverride,
            )
        }
        val added = backup.filter { it.id !in localIds && it.day in addableDays && DAY_KEY.matches(it.day) }
        return out + added.map { it.toStored() }
    }

    private fun sealedPayload(csvs: Map<String, String>, visits: List<BackupVisit>, trips: List<BackupTrip>): BackupPayload {
        val days = csvs.filterKeys { DAY_KEY.matches(it) }.toSortedMap()
        val canon = BackupPayload(days, visits.sortedBy { it.id }, trips.sortedBy { it.id }, "")
        return canon.copy(checksum = shaHex(json.encodeToString(canon).toByteArray(Charsets.UTF_8)))
    }

    private fun checked(payload: BackupPayload): BackupPayload {
        for (t in payload.trips) {
            runCatching { TimelineSegment.Mode.valueOf(t.mode) }.getOrNull()
                ?: throw TimelineBackupException("This backup file is damaged.")
            if (t.modeOverride != null) {
                runCatching { TimelineSegment.Mode.valueOf(t.modeOverride) }.getOrNull()
                    ?: throw TimelineBackupException("This backup file is damaged.")
            }
        }
        val canon = BackupPayload(
            payload.days.toSortedMap(), payload.visits.sortedBy { it.id },
            payload.trips.sortedBy { it.id }, "",
        )
        if (!MessageDigest.isEqual(
                shaHex(json.encodeToString(canon).toByteArray(Charsets.UTF_8)).toByteArray(),
                payload.checksum.toByteArray(),
            )
        ) {
            throw TimelineBackupException("This backup file is damaged.")
        }
        return payload
    }

    private fun BackupVisit.toStored() = StoredVisit(
        id, day, startMs, endMs, lat, lng, placeRef, label,
        labelOverride, startOverride, endOverride, deleted,
    )

    private fun BackupTrip.toStored() = StoredTrip(
        id, day, startMs, endMs,
        TimelineSegment.Mode.valueOf(mode),
        modeOverride?.let { TimelineSegment.Mode.valueOf(it) },
        startOverride, endOverride, distanceM, deleted,
    )

    private fun derive(passphrase: String, salt: ByteArray, iterations: Int): ByteArray {
        val spec = PBEKeySpec(passphrase.toCharArray(), salt, iterations, 256)
        return runCatching {
            SecretKeyFactory.getInstance(KDF).generateSecret(spec).encoded.also { spec.clearPassword() }
        }.getOrElse { spec.clearPassword(); throw it }
    }

    private fun keyCheckHex(key: ByteArray): String =
        shaHex(key + CHECK_LABEL.toByteArray(Charsets.UTF_8))

    private fun shaHex(bytes: ByteArray): String {
        val d = MessageDigest.getInstance("SHA-256").digest(bytes)
        return buildString(d.size * 2) { for (b in d) append("%02x".format(b)) }
    }
}
