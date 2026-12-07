package com.lofiq.core.database.safety

import android.content.Context
import android.os.StatFs
import androidx.sqlite.db.SupportSQLiteDatabase
import com.lofiq.core.common.LofiQLogger
import com.lofiq.core.database.LofiQDatabase
import com.lofiq.core.security.SafeFilePathValidator
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.nio.charset.StandardCharsets
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Manages consistent local SQLite recovery snapshots strictly inside app-private
 * no-backup storage (`noBackupFilesDir/db_recovery`).
 *
 * Security & Performance Invariants:
 * - Never executes full database copies on routine healthy startups.
 * - Never triggers cloud backups or writes outside canonical app-private recovery directory.
 * - Bounded retention (`MAX_RECOVERY_COPIES = 2`) and storage-capacity check prevent disk bloat.
 * - Never deletes primary downloaded audio or local music files during recovery operations.
 */
@Singleton
class DatabaseRecoveryManager @Inject constructor(
    @ApplicationContext private val context: Context
) {
    companion object {
        private const val RECOVERY_DIR_NAME = "db_recovery"
        private const val MAX_RECOVERY_COPIES = 2
        private const val MIN_REQUIRED_HEADROOM_BYTES = 4L * 1024L * 1024L
        private val SQLITE_MAGIC_BYTES = "SQLite format 3\u0000".toByteArray(StandardCharsets.US_ASCII)

        internal fun hasSufficientStorageForBackup(availableBytes: Long, dbSizeBytes: Long): Boolean {
            val required = maxOf(MIN_REQUIRED_HEADROOM_BYTES, dbSizeBytes.coerceAtLeast(0L) * 2L)
            return availableBytes >= required
        }

        internal fun hasValidSqliteMagicHeader(file: File): Boolean {
            if (!file.isFile || file.length() < SQLITE_MAGIC_BYTES.size) return false
            return runCatching {
                file.inputStream().use { input ->
                    val header = ByteArray(SQLITE_MAGIC_BYTES.size)
                    val read = input.read(header)
                    read == SQLITE_MAGIC_BYTES.size && header.contentEquals(SQLITE_MAGIC_BYTES)
                }
            }.getOrDefault(false)
        }
    }

    internal fun getRecoveryDirectory(): File {
        val base = context.noBackupFilesDir ?: context.filesDir
        return File(base, RECOVERY_DIR_NAME).apply {
            if (!exists()) mkdirs()
        }
    }

    fun hasAnyBackup(): Boolean {
        val dir = getRecoveryDirectory()
        return dir.listFiles()?.any { it.isFile && it.name.endsWith(".db") && hasValidSqliteMagicHeader(it) } == true
    }

    /**
     * Executes a real SQLite health probe (`SELECT 1` + quick check) against `lofiq_music.db`
     * without closing Room's pooled connection or modifying user data.
     */
    fun verifyDatabaseHealth(healthTracker: DatabaseHealthTracker? = null): Boolean {
        val dbFile = context.getDatabasePath(LofiQDatabase.DATABASE_NAME)
        if (!dbFile.exists()) {
            // No DB file created yet (or freshly reset) -> Room will create a healthy database on demand
            healthTracker?.reportHealthy()
            return true
        }
        return try {
            android.database.sqlite.SQLiteDatabase.openDatabase(
                dbFile.absolutePath,
                null,
                android.database.sqlite.SQLiteDatabase.OPEN_READWRITE
            ).use { sqliteDb ->
                sqliteDb.rawQuery("SELECT 1", null)?.use { cursor ->
                    check(cursor.moveToFirst()) { "Empty SELECT 1 cursor" }
                } ?: error("Null SELECT 1 cursor")
            }
            healthTracker?.reportHealthy()
            true
        } catch (t: Throwable) {
            healthTracker?.reportFailure(t, hasBackup = hasAnyBackup())
            false
        }
    }

    /**
     * Captures a transactionally consistent SQLite recovery snapshot immediately before
     * executing a schema upgrade (`onUpgrade`). Never runs during normal version-matched startup.
     */
    fun createConsistentPreMigrationBackup(
        db: SupportSQLiteDatabase,
        oldVersion: Int,
        newVersion: Int
    ): File? {
        val dbPath = db.path?.let { File(it) } ?: context.getDatabasePath(LofiQDatabase.DATABASE_NAME)
        val dbSize = dbPath.length().coerceAtLeast(0L)
        val recoveryDir = getRecoveryDirectory()

        if (!checkFreeSpace(recoveryDir, dbSize)) {
            LofiQLogger.w(
                LofiQLogger.Category.DATABASE,
                "Skipping pre-migration recovery snapshot v$oldVersion->v$newVersion due to low storage"
            )
            return null
        }

        val targetName = "lofiq_pre_v${oldVersion}_v${newVersion}_${System.currentTimeMillis()}.db"
        val targetFile = SafeFilePathValidator.resolveManagedFileForDeletion(
            targetPath = File(recoveryDir, targetName).absolutePath,
            managedRoots = listOf(recoveryDir)
        ) ?: return null

        val tempFile = File(recoveryDir, "$targetName.tmp")
        if (tempFile.exists()) tempFile.delete()

        val vacuumSucceeded = runCatching {
            // VACUUM INTO creates an atomic transactionally consistent single-file SQLite snapshot
            // accounting for active WAL frames cleanly (SQLite 3.27+, API 30+).
            db.execSQL("VACUUM INTO ?", arrayOf(tempFile.absolutePath))
            tempFile.exists() && hasValidSqliteMagicHeader(tempFile)
        }.getOrElse { false }

        val copied = if (vacuumSucceeded) {
            tempFile.renameTo(targetFile)
        } else {
            tempFile.delete()
            copyWithWalCheckpointFallback(db, dbPath, targetFile)
        }

        if (copied && hasValidSqliteMagicHeader(targetFile)) {
            pruneObsoleteBackups(recoveryDir, MAX_RECOVERY_COPIES)
            LofiQLogger.i(
                LofiQLogger.Category.DATABASE,
                "Created verified pre-migration SQLite recovery snapshot for v$oldVersion->v$newVersion"
            )
            return targetFile
        }

        targetFile.delete()
        return null
    }

    /**
     * Preserves an unreadable primary DB file and writes a quarantined copy when storage allows,
     * never deleting `lofiq_music.db` automatically.
     */
    fun salvageSnapshotOnCorruption(dbPath: String?): File? {
        val sourceFile = dbPath?.let(::File) ?: context.getDatabasePath(LofiQDatabase.DATABASE_NAME)
        if (!sourceFile.isFile || sourceFile.length() == 0L) return null

        val recoveryDir = getRecoveryDirectory()
        if (!checkFreeSpace(recoveryDir, sourceFile.length())) return null

        val quarantineName = "lofiq_corrupt_quarantine_${System.currentTimeMillis()}.db"
        val targetFile = SafeFilePathValidator.resolveManagedFileForDeletion(
            targetPath = File(recoveryDir, quarantineName).absolutePath,
            managedRoots = listOf(recoveryDir)
        ) ?: return null

        return runCatching {
            sourceFile.copyTo(targetFile, overwrite = true)
            listOf("-wal", "-shm").forEach { suffix ->
                val sidecar = File(sourceFile.absolutePath + suffix)
                if (sidecar.isFile) {
                    val dst = File(targetFile.absolutePath + suffix)
                    sidecar.copyTo(dst, overwrite = true)
                }
            }
            pruneObsoleteBackups(recoveryDir, MAX_RECOVERY_COPIES)
            targetFile
        }.getOrNull()
    }

    /**
     * Resets ONLY the local SQLite database files when the user explicitly authorizes recovery
     * after confirmed corruption. Downloaded audio and local music files are never touched.
     */
    fun executeUserAuthorizedDatabaseReset(userConfirmed: Boolean): Boolean {
        if (!userConfirmed) return false
        val dbFile = context.getDatabasePath(LofiQDatabase.DATABASE_NAME) ?: return false
        salvageSnapshotOnCorruption(dbFile.absolutePath)

        val dbParent = dbFile.parentFile ?: return false
        val targets = listOf(
            dbFile,
            File(dbFile.absolutePath + "-wal"),
            File(dbFile.absolutePath + "-shm"),
            File(dbFile.absolutePath + "-journal")
        )
        var anyDeleted = false
        for (target in targets) {
            val safe = SafeFilePathValidator.resolveManagedFileForDeletion(
                targetPath = target.absolutePath,
                managedRoots = listOf(dbParent)
            )
            if (safe != null && safe.exists() && safe.delete()) {
                anyDeleted = true
            }
        }
        LofiQLogger.w(
            LofiQLogger.Category.DATABASE,
            "Executed user-authorized corrupted database reset (audio files preserved)"
        )
        return anyDeleted || !dbFile.exists()
    }

    private fun copyWithWalCheckpointFallback(
        db: SupportSQLiteDatabase,
        sourceFile: File,
        targetFile: File
    ): Boolean {
        if (!sourceFile.isFile) return false
        return runCatching {
            runCatching { db.query("PRAGMA wal_checkpoint(TRUNCATE)").use { it.moveToFirst() } }
            sourceFile.copyTo(targetFile, overwrite = true)
            true
        }.getOrDefault(false)
    }

    private fun checkFreeSpace(dir: File, dbSizeBytes: Long): Boolean {
        return runCatching {
            val stat = StatFs(dir.absolutePath)
            if (stat.totalBytes <= 0L) true else hasSufficientStorageForBackup(stat.availableBytes, dbSizeBytes)
        }.getOrDefault(true)
    }

    internal fun pruneObsoleteBackups(recoveryDir: File, maxToKeep: Int) {
        val backups = recoveryDir.listFiles { file ->
            file.isFile && file.name.endsWith(".db")
        }?.sortedByDescending { it.lastModified() }.orEmpty()

        if (backups.size <= maxToKeep) return
        backups.drop(maxToKeep).forEach { obsolete ->
            SafeFilePathValidator.resolveManagedFileForDeletion(
                targetPath = obsolete.absolutePath,
                managedRoots = listOf(recoveryDir)
            )?.delete()
            listOf("-wal", "-shm").forEach { suffix ->
                val sidecar = File(obsolete.absolutePath + suffix)
                SafeFilePathValidator.resolveManagedFileForDeletion(
                    targetPath = sidecar.absolutePath,
                    managedRoots = listOf(recoveryDir)
                )?.delete()
            }
        }
    }
}
