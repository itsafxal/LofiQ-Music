package com.lofiq.core.database.safety

import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import com.lofiq.core.common.LofiQLogger

/**
 * Intercepts Room's [SupportSQLiteOpenHelper.Factory] lifecycle cleanly:
 * - Overrides [SupportSQLiteOpenHelper.Callback.onCorruption] so Android never silently
 *   deletes a potentially recoverable user library database.
 * - Creates a transactionally consistent pre-migration recovery snapshot before running
 *   schema upgrades (`onUpgrade`).
 * - Blocks accidental downgrades without destructive data loss (`onDowngrade`).
 * - Feeds exact failure classification into [DatabaseHealthTracker].
 */
class SafeSQLiteOpenHelperFactory(
    private val delegate: SupportSQLiteOpenHelper.Factory,
    private val recoveryManager: DatabaseRecoveryManager,
    private val healthTracker: DatabaseHealthTracker
) : SupportSQLiteOpenHelper.Factory {

    override fun create(configuration: SupportSQLiteOpenHelper.Configuration): SupportSQLiteOpenHelper {
        val safeConfig = SupportSQLiteOpenHelper.Configuration.builder(configuration.context)
            .name(configuration.name)
            .callback(SafeOpenCallback(configuration.callback, recoveryManager, healthTracker))
            .noBackupDirectory(configuration.useNoBackupDirectory)
            .build()
        return delegate.create(safeConfig)
    }

    internal class SafeOpenCallback(
        private val delegateCallback: SupportSQLiteOpenHelper.Callback,
        private val recoveryManager: DatabaseRecoveryManager,
        private val healthTracker: DatabaseHealthTracker
    ) : SupportSQLiteOpenHelper.Callback(delegateCallback.version) {

        override fun onConfigure(db: SupportSQLiteDatabase) {
            delegateCallback.onConfigure(db)
        }

        override fun onCreate(db: SupportSQLiteDatabase) {
            try {
                delegateCallback.onCreate(db)
            } catch (t: Throwable) {
                healthTracker.reportFailure(t, hasBackup = recoveryManager.hasAnyBackup())
                throw t
            }
        }

        override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) {
            val backupFile = runCatching {
                recoveryManager.createConsistentPreMigrationBackup(db, oldVersion, newVersion)
            }.getOrNull()
            val hasBackup = backupFile != null || recoveryManager.hasAnyBackup()
            healthTracker.reportMigrating(oldVersion, newVersion, hasBackup = hasBackup)
            try {
                delegateCallback.onUpgrade(db, oldVersion, newVersion)
            } catch (t: Throwable) {
                LofiQLogger.e(
                    LofiQLogger.Category.DATABASE,
                    "Database migration v$oldVersion->v$newVersion failed safely without destructive wipe",
                    t
                )
                healthTracker.reportFailure(t, hasBackup = hasBackup)
                throw t
            }
        }

        override fun onDowngrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) {
            val error = IllegalStateException(
                "Unsupported database downgrade from v$oldVersion to v$newVersion; existing user data preserved."
            )
            LofiQLogger.e(
                LofiQLogger.Category.DATABASE,
                "Blocked destructive database downgrade v$oldVersion->v$newVersion",
                error
            )
            healthTracker.reportFailure(error, hasBackup = recoveryManager.hasAnyBackup())
            throw error
        }

        override fun onOpen(db: SupportSQLiteDatabase) {
            try {
                delegateCallback.onOpen(db)
                healthTracker.reportHealthy()
            } catch (t: Throwable) {
                healthTracker.reportFailure(t, hasBackup = recoveryManager.hasAnyBackup())
                throw t
            }
        }

        override fun onCorruption(db: SupportSQLiteDatabase) {
            // Deliberately do NOT invoke super.onCorruption(db) because Android's default handler
            // unconditionally deletes the database file and destroys potentially recoverable user data.
            val salvaged = runCatching {
                recoveryManager.salvageSnapshotOnCorruption(db.path)
            }.getOrNull()
            healthTracker.reportCorruption(hasBackup = salvaged != null || recoveryManager.hasAnyBackup())
            LofiQLogger.e(
                LofiQLogger.Category.DATABASE,
                "SQLite reported database corruption; preserved database on disk instead of silent auto-deletion"
            )
        }
    }
}
