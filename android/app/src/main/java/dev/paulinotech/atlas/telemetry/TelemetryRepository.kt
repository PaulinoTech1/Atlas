package dev.paulinotech.atlas.telemetry

import android.content.Context
import android.net.Uri
import androidx.room.Room
import androidx.room.withTransaction
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID
import androidx.compose.runtime.Immutable
import dev.paulinotech.atlas.AtlasApplication
import dev.paulinotech.atlas.security.AtlasSecurityAuditLog
import dev.paulinotech.atlas.security.AtlasSecurityGuards
import dev.paulinotech.atlas.security.TitanFileEnvelope
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import net.zetetic.database.sqlcipher.SupportOpenHelperFactory

enum class LegacyMigrationStatus { NONE, IN_PROGRESS, VERIFIED_AND_CLEANED, FAILED_LEGACY_RETAINED }

@Immutable
data class LegacyMigrationReport(
    val status: LegacyMigrationStatus = LegacyMigrationStatus.NONE,
    val legacyRowCount: Int = 0,
    val verifiedRowCount: Int = 0,
    val detail: String = "No legacy plaintext telemetry database present."
)

/** One application-scoped hardware-encrypted Room database (SQLCipher AES-256 + Titan M2 sealed key). */
class TelemetryRepository internal constructor(context: Context) {
    private val app = context.applicationContext
    val encryptedStorageActive: Boolean
    val database: TelemetryDatabase

    private val _legacyMigration = MutableStateFlow(LegacyMigrationReport())
    val legacyMigration = _legacyMigration.asStateFlow()
    private val mutex = Mutex()
    private val migrationMutex = Mutex()

    init {
        database = openEncryptedDatabase(app)
        encryptedStorageActive = true
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            retryLegacyMigration()
        }
    }

    val preferences = TelemetryPreferences(app)
    val dao = database.measurements()
    // Process-scoped origin avoids ever comparing elapsed timestamps from different boots/processes.
    val bootId: String = UUID.randomUUID().toString()

    suspend fun shredAll(): Int = mutex.withLock {
        val count = dao.totalCount()
        dao.deleteAll()
        count
    }

    /** Safely runs or retries legacy plaintext DB migration, verifying migrated rows before removing old files. */
    suspend fun retryLegacyMigration(): LegacyMigrationReport = migrationMutex.withLock {
        val legacyFile = app.getDatabasePath(LEGACY_DB_NAME)
        if (!legacyFile.isFile || legacyFile.length() == 0L) {
            val clean = LegacyMigrationReport(
                status = LegacyMigrationStatus.NONE,
                detail = "No legacy plaintext telemetry database present."
            )
            _legacyMigration.value = clean
            return@withLock clean
        }
        _legacyMigration.value = LegacyMigrationReport(
            status = LegacyMigrationStatus.IN_PROGRESS,
            detail = "Migrating and verifying legacy plaintext telemetry database…"
        )
        val result = migrateLegacyDatabase(
            targetDb = database,
            targetMutex = mutex,
            legacyFile = legacyFile,
            openLegacy = { Room.databaseBuilder(app, TelemetryDatabase::class.java, LEGACY_DB_NAME).build() }
        )
        _legacyMigration.value = result
        result
    }

    suspend fun save(rows: List<Measurement>): Int = mutex.withLock {
        val settings = preferences.values.first()
        database.withTransaction {
            val inserted = dao.insert(rows).count { it != -1L }
            prune(settings)
            inserted
        }
    }

    /** Applies retention inside the caller's transaction and returns how many saved records it removed. */
    private suspend fun prune(value: StoragePreferences): Int {
        val before = dao.totalCount()
        dao.expire(System.currentTimeMillis() - value.retentionDays * 86_400_000L)
        dao.cap(value.maximumRows)
        return before - dao.totalCount()
    }

    suspend fun maintain(): Int = mutex.withLock { database.withTransaction { prune(preferences.values.first()) } }

    /** B5: how many saved records applying [value] would remove now. Read-only; nothing is deleted. */
    suspend fun previewRemoval(value: StoragePreferences): Int = mutex.withLock {
        val total = dao.totalCount()
        val expired = dao.countOlderThan(RetentionMath.cutoffMillis(System.currentTimeMillis(), value.retentionDays))
        RetentionMath.removalCount(total, expired, value.maximumRows)
    }

    /** B5: persists only the export-redaction default; retention limits are untouched and nothing is pruned. */
    suspend fun setRedactExport(redact: Boolean) = mutex.withLock {
        preferences.set(preferences.values.first().copy(redactExport = redact))
    }

    suspend fun configure(value: StoragePreferences): Int = mutex.withLock {
        preferences.set(value)
        database.withTransaction { prune(value) }
    }

    /**
     * Snapshots under the mutex and a short Room transaction into a private cache file, then copies that file to the
     * document provider with no lock or transaction held, so slow or failing providers never block saves.
     */
    suspend fun export(
        uri: Uri,
        redact: Boolean,
        requireEncryption: Boolean = false,
        passphraseChars: CharArray? = null
    ): Int = withContext(Dispatchers.IO) {
        require(uri.scheme == "content") { "A document-provider URI is required." }
        if (requireEncryption) {
            check(passphraseChars != null && passphraseChars.size >= 8) {
                "Encrypted export aborted: passphrase unavailable — no document was written."
            }
        }
        val stagingDir = File(app.cacheDir, "export").apply { mkdirs() }
        // A process killed mid-export cannot run its cleanup; drop such leftovers (they may contain identifiers).
        val stale = System.currentTimeMillis() - 3_600_000L
        stagingDir.listFiles()?.filter { it.lastModified() < stale }?.forEach { AtlasSecurityGuards.secureDeleteFile(it) }
        val count = TelemetryExport.stageThenCopy(
            staging = File.createTempFile("atlas-export-", ".json", stagingDir),
            snapshot = { writer ->
                mutex.withLock {
                    database.withTransaction {
                        prune(preferences.values.first())
                        val total = dao.totalCount()
                        TelemetryJson.writePaged(writer, total, redact, System.currentTimeMillis()) { offset -> dao.exportPage(offset) }
                        total
                    }
                }
            },
            requireEncryption = requireEncryption,
            passphraseChars = passphraseChars
        ) { app.contentResolver.openOutputStream(uri, "wt") ?: error("Document provider did not open a stream.") }
        AtlasSecurityAuditLog.record(
            "TELEMETRY_EXPORTED",
            "Exported $count record(s) · redacted=$redact · encrypted=${requireEncryption || passphraseChars != null}"
        )
        count
    }

    companion object {
        const val LEGACY_DB_NAME = "atlas-telemetry.db"
        const val ENCRYPTED_DB_NAME = "atlas-telemetry-enc.db"

        fun get(context: Context): TelemetryRepository = (context.applicationContext as AtlasApplication).telemetry

        fun legacyMigrationReport(context: Context): LegacyMigrationReport = try {
            get(context).legacyMigration.value
        } catch (_: Exception) {
            val legacyFile = context.applicationContext.getDatabasePath(LEGACY_DB_NAME)
            if (legacyFile.isFile && legacyFile.length() > 0L) {
                LegacyMigrationReport(
                    status = LegacyMigrationStatus.FAILED_LEGACY_RETAINED,
                    detail = "Legacy plaintext telemetry database remains on disk; retry migration."
                )
            } else {
                LegacyMigrationReport()
            }
        }

        fun isLegacyPlaintextDbPresent(context: Context): Boolean {
            val f = context.applicationContext.getDatabasePath(LEGACY_DB_NAME)
            return f.isFile && f.length() > 0L
        }

        /**
         * Verifiable, fail-safe legacy telemetry migration:
         * 1. Reads rows from [openLegacy].
         * 2. Inserts into [targetDb] inside a single transaction under [targetMutex].
         * 3. Verifies EVERY distinct dedupeKey is present in [targetDb] before touching the old files.
         * 4. Only after exact verification succeeds, securely overwrites and deletes legacy SQLite files.
         * On any failure or count mismatch, retains the legacy DB untouched and records a non-sensitive audit entry.
         */
        internal suspend fun migrateLegacyDatabase(
            targetDb: TelemetryDatabase,
            targetMutex: Mutex,
            legacyFile: File,
            openLegacy: () -> TelemetryDatabase,
            deleteFiles: (List<File>) -> Unit = { files -> files.forEach { AtlasSecurityGuards.secureDeleteFile(it) } }
        ): LegacyMigrationReport {
            if (!legacyFile.isFile || legacyFile.length() == 0L) {
                return LegacyMigrationReport(LegacyMigrationStatus.NONE)
            }
            return try {
                val legacyDb = openLegacy()
                val rows = try {
                    legacyDb.measurements().exportRows()
                } finally {
                    legacyDb.close()
                }
                val distinctKeys = rows.map { it.dedupeKey }.distinct()
                val verifiedCount = targetMutex.withLock {
                    if (rows.isNotEmpty()) {
                        targetDb.withTransaction { targetDb.measurements().insert(rows) }
                    }
                    // Verify every migrated dedupeKey is readable in the encrypted DB before removing legacy files
                    distinctKeys.chunked(450).sumOf { chunk ->
                        targetDb.measurements().countByDedupeKeys(chunk)
                    }
                }
                check(verifiedCount == distinctKeys.size) {
                    "Migration verification mismatch (verified $verifiedCount of ${distinctKeys.size} distinct records); legacy DB retained."
                }
                deleteFiles(
                    listOf(
                        legacyFile,
                        File(legacyFile.path + "-wal"),
                        File(legacyFile.path + "-shm"),
                        File(legacyFile.path + "-journal")
                    )
                )
                check(!legacyFile.exists()) {
                    "Legacy plaintext DB file could not be removed after verified migration."
                }
                AtlasSecurityAuditLog.record(
                    "LEGACY_DB_MIGRATION_VERIFIED",
                    "Migrated & verified $verifiedCount record(s); removed legacy plaintext DB"
                )
                LegacyMigrationReport(
                    status = LegacyMigrationStatus.VERIFIED_AND_CLEANED,
                    legacyRowCount = distinctKeys.size,
                    verifiedRowCount = verifiedCount,
                    detail = "Verified $verifiedCount migrated record(s) in encrypted SQLCipher DB and removed legacy plaintext DB."
                )
            } catch (e: Exception) {
                AtlasSecurityAuditLog.record(
                    "LEGACY_DB_MIGRATION_FAILED",
                    "Legacy plaintext DB retained untouched (${e.javaClass.simpleName})"
                )
                LegacyMigrationReport(
                    status = LegacyMigrationStatus.FAILED_LEGACY_RETAINED,
                    detail = "Legacy plaintext telemetry DB migration failed (${e.javaClass.simpleName}: ${e.message ?: "error"}). Old database was kept untouched; tap Retry Migration."
                )
            }
        }

        fun isEncryptedStorageActive(context: Context): Boolean = try {
            get(context).encryptedStorageActive
        } catch (_: Exception) {
            false
        } catch (_: LinkageError) {
            false
        }

        internal fun openEncryptedDatabase(
            app: Context,
            loadLibrary: () -> Unit = { System.loadLibrary("sqlcipher") }
        ): TelemetryDatabase {
            var passBytes: ByteArray? = null
            try {
                loadLibrary()
                passBytes = TitanFileEnvelope.getOrCreateDatabasePassphrase(app)
                val factory = SupportOpenHelperFactory(passBytes.copyOf())
                val db = Room.databaseBuilder(app, TelemetryDatabase::class.java, ENCRYPTED_DB_NAME)
                    .openHelperFactory(factory)
                    .build()
                try {
                    db.openHelper.writableDatabase // Force key and schema validation before reporting success.
                } catch (failure: Throwable) {
                    db.close()
                    throw failure
                }
                dev.paulinotech.atlas.security.AtlasSecurityAuditLog.record("SQLCIPHER_MOUNTED", "Encrypted Room DB active (AES-256 + Titan M2 key)")
                return db
            } finally {
                AtlasSecurityGuards.wipeBytes(passBytes)
            }
        }
    }
}
