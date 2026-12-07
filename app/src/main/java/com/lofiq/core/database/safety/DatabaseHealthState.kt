package com.lofiq.core.database.safety

import android.database.sqlite.SQLiteCantOpenDatabaseException
import android.database.sqlite.SQLiteConstraintException
import android.database.sqlite.SQLiteDatabaseCorruptException
import android.database.sqlite.SQLiteDatabaseLockedException
import android.database.sqlite.SQLiteDiskIOException
import android.database.sqlite.SQLiteException
import android.database.sqlite.SQLiteFullException
import androidx.room.RoomDatabase
import androidx.room.withTransaction
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Operational health classification of [com.lofiq.core.database.LofiQDatabase].
 * Distinguishes recoverable access issues and unsupported schema transitions from
 * confirmed file corruption so the application never treats every error as corruption
 * and never deletes user libraries silently.
 */
enum class DatabaseHealthStatus {
    HEALTHY,
    MIGRATING,
    UNSUPPORTED_DOWNGRADE,
    UNSUPPORTED_MIGRATION,
    INSUFFICIENT_STORAGE,
    DATABASE_LOCKED,
    TRANSIENT_IO_ERROR,
    CONFIRMED_CORRUPTION
}

data class DatabaseHealthSnapshot(
    val status: DatabaseHealthStatus = DatabaseHealthStatus.HEALTHY,
    val title: String = "",
    val message: String = "",
    val canRetry: Boolean = false,
    val requiresExplicitResetConfirmation: Boolean = false,
    val hasBackupCopy: Boolean = false,
    val errorCode: String = "",
    val updatedAtMs: Long = 0L
) {
    val isDegraded: Boolean
        get() = status != DatabaseHealthStatus.HEALTHY && status != DatabaseHealthStatus.MIGRATING
}

/**
 * Classifies SQLite / Room exceptions accurately without exposing raw paths or personal library contents.
 */
object DatabaseFailureClassifier {

    /**
     * Returns true ONLY when [throwable] represents an actual SQLite, Room schema, or local storage failure.
     * Prevents benign coroutine cancellations, foreign-key/unique constraint races, or JSON/network glitches
     * from surfacing a false "Library Storage Unavailable" modal.
     */
    fun isDatabaseOrStorageFailure(throwable: Throwable?): Boolean {
        if (throwable == null) return false
        var current: Throwable? = throwable
        val visited = HashSet<Throwable>()
        while (current != null && visited.add(current)) {
            if (current is CancellationException) return false
            if (current is SQLiteConstraintException) return false
            if (current is SQLiteDatabaseCorruptException ||
                current is SQLiteFullException ||
                current is SQLiteDatabaseLockedException ||
                current is SQLiteDiskIOException ||
                current is SQLiteCantOpenDatabaseException ||
                current is SQLiteException ||
                current is IOException
            ) {
                return true
            }
            val msg = current.message.orEmpty().lowercase()
            if (msg.contains("downgrade") ||
                (msg.contains("a migration from") && msg.contains("is required")) ||
                msg.contains("room cannot verify the data integrity") ||
                msg.contains("enospc") ||
                msg.contains("database or disk is full") ||
                msg.contains("database is locked") ||
                msg.contains("sqlite_busy") ||
                msg.contains("sqlite_corrupt") ||
                msg.contains("file is not a database") ||
                msg.contains("malformed")
            ) {
                return true
            }
            current = current.cause
        }
        return false
    }

    fun classify(throwable: Throwable?): DatabaseHealthStatus {
        var current: Throwable? = throwable
        val visited = HashSet<Throwable>()
        while (current != null && visited.add(current)) {
            if (current is CancellationException) {
                return DatabaseHealthStatus.HEALTHY
            }
            if (current is SQLiteDatabaseCorruptException) {
                return DatabaseHealthStatus.CONFIRMED_CORRUPTION
            }
            if (current is SQLiteFullException) {
                return DatabaseHealthStatus.INSUFFICIENT_STORAGE
            }
            if (current is SQLiteDatabaseLockedException) {
                return DatabaseHealthStatus.DATABASE_LOCKED
            }
            if (current is SQLiteDiskIOException || current is SQLiteCantOpenDatabaseException) {
                val msg = current.message.orEmpty().lowercase()
                if (msg.contains("enospc") || msg.contains("no space") || msg.contains("full")) {
                    return DatabaseHealthStatus.INSUFFICIENT_STORAGE
                }
                if (msg.contains("not a database") || msg.contains("malformed") || msg.contains("corrupt")) {
                    return DatabaseHealthStatus.CONFIRMED_CORRUPTION
                }
                return DatabaseHealthStatus.TRANSIENT_IO_ERROR
            }

            val message = current.message.orEmpty().lowercase()
            when {
                message.contains("downgrade") -> return DatabaseHealthStatus.UNSUPPORTED_DOWNGRADE
                message.contains("a migration from") && message.contains("is required") ->
                    return DatabaseHealthStatus.UNSUPPORTED_MIGRATION
                message.contains("room cannot verify the data integrity") ->
                    return DatabaseHealthStatus.UNSUPPORTED_MIGRATION
                message.contains("enospc") || message.contains("database or disk is full") ->
                    return DatabaseHealthStatus.INSUFFICIENT_STORAGE
                message.contains("database is locked") || message.contains("sqlite_busy") ->
                    return DatabaseHealthStatus.DATABASE_LOCKED
                message.contains("malformed") ||
                    message.contains("file is not a database") ||
                    message.contains("sqlite_corrupt") ->
                    return DatabaseHealthStatus.CONFIRMED_CORRUPTION
                current is SQLiteException ->
                    return DatabaseHealthStatus.TRANSIENT_IO_ERROR
            }
            current = current.cause
        }
        return DatabaseHealthStatus.TRANSIENT_IO_ERROR
    }

    fun buildSnapshot(
        status: DatabaseHealthStatus,
        hasBackup: Boolean = false,
        detailCode: String = ""
    ): DatabaseHealthSnapshot {
        val now = System.currentTimeMillis()
        return when (status) {
            DatabaseHealthStatus.HEALTHY -> DatabaseHealthSnapshot(
                status = status,
                hasBackupCopy = hasBackup,
                updatedAtMs = now
            )
            DatabaseHealthStatus.MIGRATING -> DatabaseHealthSnapshot(
                status = status,
                title = "Updating Library Storage",
                message = "Safely upgrading your saved playlists, liked songs, and history.",
                hasBackupCopy = hasBackup,
                updatedAtMs = now
            )
            DatabaseHealthStatus.UNSUPPORTED_DOWNGRADE -> DatabaseHealthSnapshot(
                status = status,
                title = "Newer Library Database Detected",
                message = "Your saved playlists and library were created by a newer version of LofiQ. Your data has been preserved safely. Please update to the latest LofiQ version to open your library.",
                canRetry = false,
                requiresExplicitResetConfirmation = false,
                hasBackupCopy = hasBackup,
                errorCode = detailCode.ifBlank { "DB_DOWNGRADE" },
                updatedAtMs = now
            )
            DatabaseHealthStatus.UNSUPPORTED_MIGRATION -> DatabaseHealthSnapshot(
                status = status,
                title = "Library Upgrade Paused",
                message = "LofiQ could not complete a database schema update. Your existing library data was kept intact without deletion. Try restarting or updating the app.",
                canRetry = true,
                requiresExplicitResetConfirmation = false,
                hasBackupCopy = hasBackup,
                errorCode = detailCode.ifBlank { "DB_MIGRATION" },
                updatedAtMs = now
            )
            DatabaseHealthStatus.INSUFFICIENT_STORAGE -> DatabaseHealthSnapshot(
                status = status,
                title = "Low Device Storage",
                message = "Free up internal storage space so LofiQ can safely open and protect your music library.",
                canRetry = true,
                requiresExplicitResetConfirmation = false,
                hasBackupCopy = hasBackup,
                errorCode = detailCode.ifBlank { "DB_STORAGE_FULL" },
                updatedAtMs = now
            )
            DatabaseHealthStatus.DATABASE_LOCKED -> DatabaseHealthSnapshot(
                status = status,
                title = "Library Temporarily Busy",
                message = "Your music database is temporarily locked by another background operation. Tap Retry in a moment.",
                canRetry = true,
                requiresExplicitResetConfirmation = false,
                hasBackupCopy = hasBackup,
                errorCode = detailCode.ifBlank { "DB_LOCKED" },
                updatedAtMs = now
            )
            DatabaseHealthStatus.TRANSIENT_IO_ERROR -> DatabaseHealthSnapshot(
                status = status,
                title = "Library Storage Unavailable",
                message = "LofiQ could not access local database storage. Your files were not deleted. Tap Retry to try again.",
                canRetry = true,
                requiresExplicitResetConfirmation = false,
                hasBackupCopy = hasBackup,
                errorCode = detailCode.ifBlank { "DB_IO_ERROR" },
                updatedAtMs = now
            )
            DatabaseHealthStatus.CONFIRMED_CORRUPTION -> DatabaseHealthSnapshot(
                status = status,
                title = "Library Database Needs Recovery",
                message = "SQLite reported file corruption in LofiQ's local library index. Your downloaded music files in storage remain untouched. You can retry or reset only the damaged database file.",
                canRetry = true,
                requiresExplicitResetConfirmation = true,
                hasBackupCopy = hasBackup,
                errorCode = detailCode.ifBlank { "DB_CORRUPT" },
                updatedAtMs = now
            )
        }
    }
}

@Singleton
class DatabaseHealthTracker @Inject constructor() {
    private val _state = MutableStateFlow(DatabaseHealthSnapshot())
    val state: StateFlow<DatabaseHealthSnapshot> = _state.asStateFlow()

    @Volatile
    private var dismissGeneration = 0L

    private val _dismissedForGeneration = MutableStateFlow(false)
    val dismissedForSession: StateFlow<Boolean> = _dismissedForGeneration.asStateFlow()

    fun reportHealthy() {
        if (_state.value.status != DatabaseHealthStatus.HEALTHY) {
            _state.value = DatabaseFailureClassifier.buildSnapshot(DatabaseHealthStatus.HEALTHY)
            _dismissedForGeneration.value = false
        }
    }

    fun reportMigrating(fromVersion: Int, toVersion: Int, hasBackup: Boolean = false) {
        _state.value = DatabaseFailureClassifier.buildSnapshot(
            status = DatabaseHealthStatus.MIGRATING,
            hasBackup = hasBackup,
            detailCode = "MIGRATE_${fromVersion}_TO_${toVersion}"
        )
    }

    fun reportFailure(throwable: Throwable?, hasBackup: Boolean = false) {
        if (!DatabaseFailureClassifier.isDatabaseOrStorageFailure(throwable)) return
        val status = DatabaseFailureClassifier.classify(throwable)
        if (status == DatabaseHealthStatus.HEALTHY) return
        val current = _state.value.status
        // Preserve confirmed corruption / downgrade priority over secondary transient read failures
        if (current == DatabaseHealthStatus.CONFIRMED_CORRUPTION && status == DatabaseHealthStatus.TRANSIENT_IO_ERROR) {
            return
        }
        if (current == DatabaseHealthStatus.UNSUPPORTED_DOWNGRADE && status == DatabaseHealthStatus.TRANSIENT_IO_ERROR) {
            return
        }
        dismissGeneration++
        _dismissedForGeneration.value = false
        _state.value = DatabaseFailureClassifier.buildSnapshot(
            status = status,
            hasBackup = hasBackup,
            detailCode = throwable?.javaClass?.simpleName.orEmpty()
        )
    }

    fun reportCorruption(hasBackup: Boolean) {
        dismissGeneration++
        _dismissedForGeneration.value = false
        _state.value = DatabaseFailureClassifier.buildSnapshot(
            status = DatabaseHealthStatus.CONFIRMED_CORRUPTION,
            hasBackup = hasBackup,
            detailCode = "SQLITE_ON_CORRUPTION"
        )
    }

    fun dismissNoticeForSession() {
        _dismissedForGeneration.value = true
    }

    fun clearForRetry() {
        _dismissedForGeneration.value = false
        _state.value = DatabaseFailureClassifier.buildSnapshot(DatabaseHealthStatus.HEALTHY)
    }
}

/**
 * Abstraction for executing multi-table DAO operations inside a single atomic Room SQLite transaction
 * while remaining trivially instantiable in pure JVM unit tests.
 */
interface DatabaseTransactionRunner {
    suspend fun <T> runInTransaction(block: suspend () -> T): T

    companion object {
        val DIRECT: DatabaseTransactionRunner = object : DatabaseTransactionRunner {
            override suspend fun <T> runInTransaction(block: suspend () -> T): T = block()
        }
    }
}

class RoomDatabaseTransactionRunner(
    private val database: RoomDatabase
) : DatabaseTransactionRunner {
    override suspend fun <T> runInTransaction(block: suspend () -> T): T {
        return database.withTransaction { block() }
    }
}
