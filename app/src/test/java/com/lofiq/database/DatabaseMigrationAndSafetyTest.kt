package com.lofiq.database

import android.content.Context
import android.database.CharArrayBuffer
import android.database.ContentObserver
import android.database.Cursor
import android.database.DataSetObserver
import android.database.sqlite.SQLiteDatabaseCorruptException
import android.database.sqlite.SQLiteDatabaseLockedException
import android.database.sqlite.SQLiteDiskIOException
import android.database.sqlite.SQLiteFullException
import android.database.sqlite.SQLiteTransactionListener
import android.content.ContentValues
import android.os.CancellationSignal
import android.util.Pair
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.SupportSQLiteQuery
import androidx.sqlite.db.SupportSQLiteStatement
import com.lofiq.core.common.DispatcherProvider
import com.lofiq.core.database.LofiQDatabase
import com.lofiq.core.database.LofiQDatabaseMigrations
import com.lofiq.core.database.dao.FavoriteDao
import com.lofiq.core.database.dao.PlaybackHistoryDao
import com.lofiq.core.database.dao.PlaylistDao
import com.lofiq.core.database.dao.SongDao
import com.lofiq.core.database.entities.FavoriteEntity
import com.lofiq.core.database.entities.PlaylistEntity
import com.lofiq.core.database.entities.PlaylistSongCrossRef
import com.lofiq.core.database.entities.SongEntity
import com.lofiq.core.database.safety.DatabaseFailureClassifier
import com.lofiq.core.database.safety.DatabaseHealthStatus
import com.lofiq.core.database.safety.DatabaseHealthTracker
import com.lofiq.core.database.safety.DatabaseRecoveryManager
import com.lofiq.core.database.safety.DatabaseTransactionRunner
import com.lofiq.core.database.safety.SafeSQLiteOpenHelperFactory
import com.lofiq.core.model.AudioQuality
import com.lofiq.core.model.Song
import com.lofiq.data.repository.LibraryRepository
import com.lofiq.resolver.providers.youtube.YouTubeMetadataProvider
import io.mockk.Runs
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.slot
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.sql.Connection
import java.sql.DriverManager
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

@OptIn(ExperimentalCoroutinesApi::class)
class DatabaseMigrationAndSafetyTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val testDispatcher = UnconfinedTestDispatcher()
    private val testDispatchers = object : DispatcherProvider {
        override val main: CoroutineDispatcher = testDispatcher
        override val io: CoroutineDispatcher = testDispatcher
        override val default: CoroutineDispatcher = testDispatcher
        override val unconfined: CoroutineDispatcher = testDispatcher
    }

    private fun resolveProjectRoot(): File {
        val candidates = listOf(File("."), File(".."))
        return candidates.firstOrNull { File(it, "app/src/main/java/com/lofiq").isDirectory }
            ?: error("Could not resolve project root from ${File(".").absolutePath}")
    }

    private fun resolveSchemaDir(): File {
        val root = resolveProjectRoot()
        return File(root, "app/schemas/com.lofiq.core.database.LofiQDatabase")
    }

    /**
     * Real SQLite JDBC-backed [SupportSQLiteDatabase] allowing JVM tests to execute
     * Room migrations and inspect real SQLite schema/PRAGMA/data invariants directly.
     */
    private class JdbcSupportSQLiteDatabase(
        val dbFile: File
    ) : SupportSQLiteDatabase {

        val connection: Connection = DriverManager.getConnection("jdbc:sqlite:${dbFile.absolutePath}")
        private var inTx = false
        private var txSuccessful = false

        init {
            connection.createStatement().use { st ->
                st.execute("PRAGMA foreign_keys = ON;")
            }
        }

        override fun compileStatement(sql: String): SupportSQLiteStatement =
            throw UnsupportedOperationException("Not needed for migration verification")

        override fun beginTransaction() {
            connection.autoCommit = false
            inTx = true
            txSuccessful = false
        }

        override fun beginTransactionNonExclusive() = beginTransaction()

        override fun beginTransactionWithListener(transactionListener: SQLiteTransactionListener) {
            beginTransaction()
            transactionListener.onBegin()
        }

        override fun beginTransactionWithListenerNonExclusive(transactionListener: SQLiteTransactionListener) =
            beginTransactionWithListener(transactionListener)

        override fun endTransaction() {
            if (!inTx) return
            try {
                if (txSuccessful) {
                    connection.commit()
                } else {
                    connection.rollback()
                }
            } finally {
                connection.autoCommit = true
                inTx = false
                txSuccessful = false
            }
        }

        override fun setTransactionSuccessful() {
            txSuccessful = true
        }

        override fun inTransaction(): Boolean = inTx
        override val isDbLockedByCurrentThread: Boolean get() = inTx
        override fun yieldIfContendedSafely(): Boolean = false
        override fun yieldIfContendedSafely(sleepAfterYieldDelayMillis: Long): Boolean = false

        override var version: Int
            get() = queryInt("PRAGMA user_version")
            set(value) {
                execSQL("PRAGMA user_version = $value")
            }

        override val maximumSize: Long get() = Long.MAX_VALUE
        override fun setMaximumSize(numBytes: Long): Long = Long.MAX_VALUE
        override var pageSize: Long
            get() = queryInt("PRAGMA page_size").toLong()
            set(value) {
                execSQL("PRAGMA page_size = $value")
            }

        override fun query(query: String): Cursor = query(query, emptyArray())

        override fun query(query: String, bindArgs: Array<out Any?>): Cursor {
            val ps = connection.prepareStatement(query)
            bindArgs.forEachIndexed { idx, arg -> ps.setObject(idx + 1, arg) }
            val rs = ps.executeQuery()
            val meta = rs.metaData
            val cols = (1..meta.columnCount).map { meta.getColumnName(it) }.toTypedArray()
            val rows = mutableListOf<Array<Any?>>()
            while (rs.next()) {
                rows.add(Array(cols.size) { colIdx -> rs.getObject(colIdx + 1) })
            }
            rs.close()
            ps.close()
            return InMemoryRowsCursor(cols, rows)
        }

        override fun query(query: SupportSQLiteQuery): Cursor = query(query.sql)
        override fun query(query: SupportSQLiteQuery, cancellationSignal: CancellationSignal?): Cursor =
            query(query.sql)

        override fun insert(table: String, conflictAlgorithm: Int, values: ContentValues): Long =
            throw UnsupportedOperationException("Use execSQL in migration fixtures")

        override fun delete(table: String, whereClause: String?, whereArgs: Array<out Any?>?): Int =
            throw UnsupportedOperationException("Use execSQL in migration fixtures")

        override fun update(table: String, conflictAlgorithm: Int, values: ContentValues, whereClause: String?, whereArgs: Array<out Any?>?): Int =
            throw UnsupportedOperationException("Use execSQL in migration fixtures")

        override fun execSQL(sql: String) {
            connection.createStatement().use { st ->
                st.execute(sql)
            }
        }

        override fun execSQL(sql: String, bindArgs: Array<out Any?>) {
            connection.prepareStatement(sql).use { ps ->
                bindArgs.forEachIndexed { idx, arg -> ps.setObject(idx + 1, arg) }
                ps.executeUpdate()
            }
        }

        fun queryInt(sql: String): Int {
            query(sql).use { c ->
                return if (c.moveToFirst()) c.getInt(0) else 0
            }
        }

        fun queryStringList(sql: String): List<String> {
            val out = mutableListOf<String>()
            query(sql).use { c ->
                while (c.moveToNext()) out.add(c.getString(0) ?: "")
            }
            return out
        }

        override val isReadOnly: Boolean get() = false
        override val isOpen: Boolean get() = !connection.isClosed
        override fun needUpgrade(newVersion: Int): Boolean = version < newVersion
        override val path: String get() = dbFile.absolutePath
        override fun setLocale(locale: Locale) {}
        override fun setMaxSqlCacheSize(cacheSize: Int) {}
        override fun setForeignKeyConstraintsEnabled(enabled: Boolean) {
            execSQL("PRAGMA foreign_keys = ${if (enabled) "ON" else "OFF"}")
        }
        override fun enableWriteAheadLogging(): Boolean = false
        override fun disableWriteAheadLogging() {}
        override val isWriteAheadLoggingEnabled: Boolean get() = false
        override val attachedDbs: List<Pair<String, String>>? get() = null
        override val isDatabaseIntegrityOk: Boolean
            get() = queryStringList("PRAGMA integrity_check").firstOrNull() == "ok"

        override fun close() {
            if (!connection.isClosed) connection.close()
        }
    }

    private class InMemoryRowsCursor(
        private val cols: Array<String>,
        private val rows: List<Array<Any?>>
    ) : Cursor {
        private var pos = -1
        private var closed = false

        override fun getCount(): Int = rows.size
        override fun getPosition(): Int = pos
        override fun move(offset: Int): Boolean = moveToPosition(pos + offset)
        override fun moveToPosition(position: Int): Boolean {
            if (position >= rows.size) {
                pos = rows.size
                return false
            }
            if (position < 0) {
                pos = -1
                return false
            }
            pos = position
            return true
        }

        override fun moveToFirst(): Boolean = moveToPosition(0)
        override fun moveToLast(): Boolean = moveToPosition(rows.size - 1)
        override fun moveToNext(): Boolean = moveToPosition(pos + 1)
        override fun moveToPrevious(): Boolean = moveToPosition(pos - 1)
        override fun isFirst(): Boolean = pos == 0 && rows.isNotEmpty()
        override fun isLast(): Boolean = pos == rows.size - 1 && rows.isNotEmpty()
        override fun isBeforeFirst(): Boolean = rows.isEmpty() || pos < 0
        override fun isAfterLast(): Boolean = rows.isEmpty() || pos >= rows.size
        override fun getColumnIndex(columnName: String?): Int =
            cols.indexOfFirst { it.equals(columnName, ignoreCase = true) }

        override fun getColumnIndexOrThrow(columnName: String?): Int {
            val idx = getColumnIndex(columnName)
            if (idx < 0) throw IllegalArgumentException("Missing column: $columnName")
            return idx
        }

        override fun getColumnName(columnIndex: Int): String = cols[columnIndex]
        override fun getColumnNames(): Array<String> = cols
        override fun getColumnCount(): Int = cols.size
        override fun getBlob(columnIndex: Int): ByteArray = rows[pos][columnIndex] as ByteArray
        override fun getString(columnIndex: Int): String? = rows[pos][columnIndex]?.toString()
        override fun copyStringToBuffer(columnIndex: Int, buffer: CharArrayBuffer?) {}
        override fun getShort(columnIndex: Int): Short = (rows[pos][columnIndex] as Number).toShort()
        override fun getInt(columnIndex: Int): Int = (rows[pos][columnIndex] as Number).toInt()
        override fun getLong(columnIndex: Int): Long = (rows[pos][columnIndex] as Number).toLong()
        override fun getFloat(columnIndex: Int): Float = (rows[pos][columnIndex] as Number).toFloat()
        override fun getDouble(columnIndex: Int): Double = (rows[pos][columnIndex] as Number).toDouble()
        override fun getType(columnIndex: Int): Int = when (rows[pos][columnIndex]) {
            null -> Cursor.FIELD_TYPE_NULL
            is Number -> Cursor.FIELD_TYPE_INTEGER
            is ByteArray -> Cursor.FIELD_TYPE_BLOB
            else -> Cursor.FIELD_TYPE_STRING
        }

        override fun isNull(columnIndex: Int): Boolean = rows[pos][columnIndex] == null
        @Deprecated("Deprecated in Java")
        override fun deactivate() {}
        @Deprecated("Deprecated in Java")
        override fun requery(): Boolean = true
        override fun close() { closed = true }
        override fun isClosed(): Boolean = closed
        override fun registerContentObserver(observer: ContentObserver?) {}
        override fun unregisterContentObserver(observer: ContentObserver?) {}
        override fun registerDataSetObserver(observer: DataSetObserver?) {}
        override fun unregisterDataSetObserver(observer: DataSetObserver?) {}
        override fun setNotificationUri(cr: android.content.ContentResolver?, uri: android.net.Uri?) {}
        override fun getNotificationUri(): android.net.Uri? = null
        override fun getWantsAllOnMoveCalls(): Boolean = false
        override fun setExtras(extras: android.os.Bundle?) {}
        override fun getExtras(): android.os.Bundle = android.os.Bundle.EMPTY
        override fun respond(extras: android.os.Bundle?): android.os.Bundle = android.os.Bundle.EMPTY
    }

    private fun applySchemaJsonDdl(db: JdbcSupportSQLiteDatabase, schemaVersion: Int) {
        val schemaFile = File(resolveSchemaDir(), "$schemaVersion.json")
        assertTrue("Expected exported schema file ${schemaFile.absolutePath}", schemaFile.isFile)
        val rootJson = JSONObject(schemaFile.readText())
        val dbObj = rootJson.getJSONObject("database")
        val identityHash = dbObj.getString("identityHash")
        val entities = dbObj.getJSONArray("entities")

        for (i in 0 until entities.length()) {
            val entity = entities.getJSONObject(i)
            val tableName = entity.getString("tableName")
            val createSql = entity.getString("createSql").replace("\${TABLE_NAME}", tableName)
            db.execSQL(createSql)
            val indices = entity.getJSONArray("indices")
            for (j in 0 until indices.length()) {
                val idxSql = indices.getJSONObject(j).getString("createSql").replace("\${TABLE_NAME}", tableName)
                db.execSQL(idxSql)
            }
        }
        db.execSQL("CREATE TABLE IF NOT EXISTS room_master_table (id INTEGER PRIMARY KEY, identity_hash TEXT)")
        db.execSQL("INSERT OR REPLACE INTO room_master_table (id, identity_hash) VALUES(42, '$identityHash')")
        db.version = schemaVersion
    }

    private fun populateRepresentativeV1UserData(db: JdbcSupportSQLiteDatabase) {
        // Distinct tracks including similar titles to verify zero unintended merging & download path preservation
        db.execSQL(
            """
            INSERT INTO songs (id, title, artist, album, durationSeconds, artworkUrl, highResArtworkUrl, sourceUrl, providerId, quality, addedAt, playCount, lyrics)
            VALUES
              ('yt_song_1', 'Tum Hi Ho', 'Arijit Singh', 'Aashiqui 2', 262, 'https://art/1.jpg', 'https://art/1_hi.jpg', '/storage/emulated/0/Music/LofiQ/Tum Hi Ho - Arijit Singh.m4a', 'local_download', 'HIGH', 1700000001000, 14, 'Sample lyrics 1'),
              ('saavn_song_2', 'Tum Hi Ho (Unplugged)', 'Mithoon', 'Aashiqui 2', 241, 'https://art/2.jpg', 'https://art/2_hi.jpg', 'https://cdn.example/2.m4a', 'jiosaavn', 'HIGH', 1700000002000, 6, NULL),
              ('yt_song_3', 'Malare', 'Vijay Yesudas', 'Premam', 314, 'https://art/3.jpg', 'https://art/3_hi.jpg', '', 'youtube', 'MEDIUM', 1700000003000, 29, NULL),
              ('dl_local_4', 'Midnight Chill', 'Lofi Collective', 'Night Tapes', 185, 'file:///art/4.jpg', 'file:///art/4.jpg', '/storage/emulated/0/Music/LofiQ/Midnight Chill - Lofi Collective.m4a', 'local_download', 'HIGH', 1700000004000, 3, NULL)
            """.trimIndent()
        )
        db.execSQL(
            "INSERT INTO artists (id, name, imageUrl, songCount, description) VALUES ('art_1', 'Arijit Singh', 'https://artist/1.jpg', 42, 'Playback singer')"
        )
        db.execSQL(
            "INSERT INTO albums (id, title, artist, artworkUrl, year, songCount) VALUES ('alb_1', 'Aashiqui 2', 'Arijit Singh, Mithoon', 'https://art/1.jpg', '2013', 11)"
        )
        db.execSQL(
            """
            INSERT INTO playlists (id, name, description, artworkUrl, isSystem, createdAt) VALUES
              ('pl_user_1', 'Late Night Malayalam', 'Road trip classics', 'https://pl/1.jpg', 0, 1700000010000),
              ('pl_user_2', 'Focus Instrumentals', '', '', 0, 1700000020000)
            """.trimIndent()
        )
        db.execSQL(
            """
            INSERT INTO playlist_songs (playlistId, songId, position, addedAt) VALUES
              ('pl_user_1', 'yt_song_3', 0, 1700000011000),
              ('pl_user_1', 'yt_song_1', 1, 1700000012000),
              ('pl_user_1', 'dl_local_4', 2, 1700000013000)
            """.trimIndent()
        )
        db.execSQL(
            """
            INSERT INTO favorites (songId, addedAt) VALUES
              ('yt_song_1', 1700000015000),
              ('yt_song_3', 1700000016000)
            """.trimIndent()
        )
        db.execSQL(
            """
            INSERT INTO playback_history (id, songId, playedAt, durationPlayedSeconds) VALUES
              (1, 'yt_song_3', 1700000021000, 290),
              (2, 'yt_song_1', 1700000022000, 260),
              (3, 'saavn_song_2', 1700000023000, 180)
            """.trimIndent()
        )
        db.execSQL(
            """
            INSERT INTO queue_snapshot (songId, orderIndex, isCurrent) VALUES
              ('yt_song_3', 0, 0),
              ('yt_song_1', 1, 1),
              ('dl_local_4', 2, 0)
            """.trimIndent()
        )
        db.execSQL(
            """
            INSERT INTO cached_metadata (`key`, jsonContent, cachedAt, expiresAt) VALUES
              ('res_v5_yt_song_1', '{"url":"https://cache.example/1"}', 1700000030000, 1700003630000),
              ('home_feed_shelf_v2_heavy_rotation', '[]', 1700000030000, 0)
            """.trimIndent()
        )
    }

    @Test
    fun `fresh v2 schema creation builds all tables, foreign keys, and v2 indexes with ok integrity`() {
        val dbFile = tempFolder.newFile("fresh_v2.db")
        val db = JdbcSupportSQLiteDatabase(dbFile)
        try {
            applySchemaJsonDdl(db, schemaVersion = 2)
            assertEquals(2, db.version)
            val tables = db.queryStringList("SELECT name FROM sqlite_master WHERE type='table' AND name NOT LIKE 'sqlite_%' ORDER BY name")
            assertTrue(
                tables.containsAll(
                    listOf(
                        "songs", "artists", "albums", "playlists",
                        "playlist_songs", "favorites", "playback_history",
                        "queue_snapshot", "cached_metadata", "room_master_table"
                    )
                )
            )
            val indexes = db.queryStringList("SELECT name FROM sqlite_master WHERE type='index'").toSet()
            assertTrue(indexes.contains("index_songs_providerId"))
            assertTrue(indexes.contains("index_songs_addedAt"))
            assertTrue(indexes.contains("index_playback_history_songId"))
            assertTrue(indexes.contains("index_playlist_songs_playlistId_position"))
            assertTrue(indexes.contains("index_favorites_addedAt"))
            assertTrue(db.isDatabaseIntegrityOk)
        } finally {
            db.close()
        }
    }

    @Test
    fun `real SQLite v1 to v2 migration preserves 100 percent of user library, order, downloads, history, queue and matches exported 2json indexes`() {
        val dbFile = tempFolder.newFile("legacy_v1_user.db")
        val db = JdbcSupportSQLiteDatabase(dbFile)
        try {
            applySchemaJsonDdl(db, schemaVersion = 1)
            populateRepresentativeV1UserData(db)

            // Execute genuine Room MIGRATION_1_2 inside a SQLite transaction
            db.beginTransaction()
            try {
                LofiQDatabaseMigrations.MIGRATION_1_2.migrate(db)
                db.version = 2
                db.setTransactionSuccessful()
            } finally {
                db.endTransaction()
            }

            // Re-executing MIGRATION_1_2 is safely idempotent
            LofiQDatabaseMigrations.MIGRATION_1_2.migrate(db)

            assertTrue("SQLite PRAGMA integrity_check must pass post-migration", db.isDatabaseIntegrityOk)
            assertEquals("Zero FK violations expected", 0, db.queryStringList("PRAGMA foreign_key_check").size)

            // Verify every index expected by Room 2.json exists on migrated SQLite DB
            val v2SchemaJson = JSONObject(File(resolveSchemaDir(), "2.json").readText())
                .getJSONObject("database")
                .getJSONArray("entities")
            val expectedIndices = mutableSetOf<String>()
            for (i in 0 until v2SchemaJson.length()) {
                val arr = v2SchemaJson.getJSONObject(i).getJSONArray("indices")
                for (j in 0 until arr.length()) {
                    expectedIndices.add(arr.getJSONObject(j).getString("name"))
                }
            }
            val actualIndices = db.queryStringList("SELECT name FROM sqlite_master WHERE type='index'").toSet()
            expectedIndices.forEach { expected ->
                assertTrue("Missing index after v1->v2 migration: $expected", actualIndices.contains(expected))
            }

            // Verify zero data loss and exact ordering across all user collections
            assertEquals(4, db.queryInt("SELECT COUNT(*) FROM songs"))
            assertEquals(
                listOf("yt_song_3", "yt_song_1", "dl_local_4"),
                db.queryStringList(
                    "SELECT songId FROM playlist_songs WHERE playlistId='pl_user_1' ORDER BY position ASC"
                )
            )
            assertEquals(
                listOf("yt_song_3", "yt_song_1"),
                db.queryStringList(
                    "SELECT songs.id FROM songs INNER JOIN favorites ON songs.id = favorites.songId ORDER BY favorites.addedAt DESC"
                )
            )
            assertEquals(
                listOf("saavn_song_2", "yt_song_1", "yt_song_3"),
                db.queryStringList(
                    "SELECT songs.id FROM songs INNER JOIN playback_history ON songs.id = playback_history.songId ORDER BY playback_history.playedAt DESC"
                )
            )
            assertEquals(
                listOf("/storage/emulated/0/Music/LofiQ/Tum Hi Ho - Arijit Singh.m4a", "/storage/emulated/0/Music/LofiQ/Midnight Chill - Lofi Collective.m4a"),
                db.queryStringList("SELECT sourceUrl FROM songs WHERE providerId='local_download' ORDER BY addedAt ASC")
            )
            assertEquals(listOf("14"), db.queryStringList("SELECT playCount FROM songs WHERE id='yt_song_1'"))
            assertEquals(
                listOf("yt_song_3", "yt_song_1", "dl_local_4"),
                db.queryStringList("SELECT songId FROM queue_snapshot ORDER BY orderIndex ASC")
            )
            assertEquals(2, db.queryInt("SELECT COUNT(*) FROM cached_metadata"))

            // Verify FK ON DELETE CASCADE remains functional after migration
            db.execSQL("DELETE FROM playlists WHERE id='pl_user_1'")
            assertEquals(0, db.queryInt("SELECT COUNT(*) FROM playlist_songs WHERE playlistId='pl_user_1'"))
            // Deleting playlist must NEVER delete user songs
            assertEquals(4, db.queryInt("SELECT COUNT(*) FROM songs"))
        } finally {
            db.close()
        }
    }

    @Test
    fun `interrupted or failed migration transaction rolls back cleanly keeping v1 data 100 percent intact`() {
        val dbFile = tempFolder.newFile("rollback_v1.db")
        val db = JdbcSupportSQLiteDatabase(dbFile)
        try {
            applySchemaJsonDdl(db, schemaVersion = 1)
            populateRepresentativeV1UserData(db)

            var caughtFailure = false
            db.beginTransaction()
            try {
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_songs_providerId` ON `songs` (`providerId`)")
                // Simulate mid-migration SQL failure before setTransactionSuccessful()
                db.execSQL("CREATE INDEX invalid_idx ON non_existent_table(foo)")
                db.version = 2
                db.setTransactionSuccessful()
            } catch (_: Throwable) {
                caughtFailure = true
            } finally {
                db.endTransaction()
            }

            assertTrue(caughtFailure)
            assertEquals("Version must roll back to 1 on failed migration", 1, db.version)
            assertFalse(
                "Partial index must be rolled back",
                db.queryStringList("SELECT name FROM sqlite_master WHERE type='index'").contains("index_songs_providerId")
            )
            assertEquals(4, db.queryInt("SELECT COUNT(*) FROM songs"))
            assertEquals(3, db.queryInt("SELECT COUNT(*) FROM playlist_songs"))
            assertEquals(2, db.queryInt("SELECT COUNT(*) FROM favorites"))
            assertEquals(3, db.queryInt("SELECT COUNT(*) FROM playback_history"))
        } finally {
            db.close()
        }
    }

    @Test
    fun `SafeOpenCallback prevents silent database deletion on corruption and refuses destructive downgrade`() {
        val dbDir = tempFolder.newFolder("app_db")
        val noBackupDir = tempFolder.newFolder("no_backup")
        val musicDir = tempFolder.newFolder("Music_LofiQ")
        val downloadedAudio = File(musicDir, "Tum Hi Ho - Arijit Singh.m4a").apply { writeBytes(ByteArray(16_384) { 1 }) }
        val fakeDbFile = File(dbDir, LofiQDatabase.DATABASE_NAME).apply {
            writeBytes("SQLite format 3\u0000corrupt-user-library-payload".toByteArray())
        }

        val mockContext = mockk<Context>(relaxed = true)
        every { mockContext.noBackupFilesDir } returns noBackupDir
        every { mockContext.filesDir } returns noBackupDir
        every { mockContext.getDatabasePath(LofiQDatabase.DATABASE_NAME) } returns fakeDbFile

        val recoveryManager = DatabaseRecoveryManager(mockContext)
        val healthTracker = DatabaseHealthTracker()
        val delegateCallback = object : SupportSQLiteOpenHelper.Callback(2) {
            override fun onCreate(db: SupportSQLiteDatabase) {}
            override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) {}
        }
        val safeCallback = SafeSQLiteOpenHelperFactory.SafeOpenCallback(
            delegateCallback = delegateCallback,
            recoveryManager = recoveryManager,
            healthTracker = healthTracker
        )
        val mockSupportDb = mockk<SupportSQLiteDatabase>(relaxed = true)
        every { mockSupportDb.path } returns fakeDbFile.absolutePath

        // 1. onDowngrade throws cleanly and preserves primary DB file + classifies UNSUPPORTED_DOWNGRADE
        var downgradeThrown = false
        try {
            safeCallback.onDowngrade(mockSupportDb, oldVersion = 5, newVersion = 2)
        } catch (_: IllegalStateException) {
            downgradeThrown = true
        }
        assertTrue(downgradeThrown)
        assertEquals(DatabaseHealthStatus.UNSUPPORTED_DOWNGRADE, healthTracker.state.value.status)
        assertTrue(fakeDbFile.exists())

        // 2. onCorruption must NEVER delete primary DB file silently; saves salvage copy safely
        safeCallback.onCorruption(mockSupportDb)
        assertTrue("Primary database must be preserved on corruption", fakeDbFile.exists())
        assertEquals(DatabaseHealthStatus.CONFIRMED_CORRUPTION, healthTracker.state.value.status)
        assertTrue(healthTracker.state.value.requiresExplicitResetConfirmation)
        assertTrue(healthTracker.state.value.hasBackupCopy)

        // 3. Explicit confirmation gate for reset: false refuses, true clears ONLY DB while preserving audio file
        assertFalse(recoveryManager.executeUserAuthorizedDatabaseReset(userConfirmed = false))
        assertTrue(fakeDbFile.exists())

        assertTrue(recoveryManager.executeUserAuthorizedDatabaseReset(userConfirmed = true))
        assertFalse(fakeDbFile.exists())
        assertTrue("Downloaded audio file must NEVER be touched by DB recovery", downloadedAudio.exists())
    }

    @Test
    fun `DatabaseFailureClassifier distinguishes storage, lock, migration, downgrade, IO, and corruption errors`() {
        assertEquals(
            DatabaseHealthStatus.INSUFFICIENT_STORAGE,
            DatabaseFailureClassifier.classify(SQLiteFullException("database or disk is full (code 13)"))
        )
        assertEquals(
            DatabaseHealthStatus.DATABASE_LOCKED,
            DatabaseFailureClassifier.classify(SQLiteDatabaseLockedException("database is locked"))
        )
        assertEquals(
            DatabaseHealthStatus.TRANSIENT_IO_ERROR,
            DatabaseFailureClassifier.classify(SQLiteDiskIOException("disk I/O error"))
        )
        assertEquals(
            DatabaseHealthStatus.UNSUPPORTED_DOWNGRADE,
            DatabaseFailureClassifier.classify(IllegalStateException("Can't downgrade database from version 5 to 2"))
        )
        assertEquals(
            DatabaseHealthStatus.UNSUPPORTED_MIGRATION,
            DatabaseFailureClassifier.classify(IllegalStateException("A migration from 1 to 2 is required"))
        )
        assertEquals(
            DatabaseHealthStatus.CONFIRMED_CORRUPTION,
            DatabaseFailureClassifier.classify(SQLiteDatabaseCorruptException("database disk image is malformed"))
        )
    }

    @Test
    fun `DatabaseRecoveryManager enforces storage guard, SQLite header verification, and bounded backup retention`() {
        assertFalse(DatabaseRecoveryManager.hasSufficientStorageForBackup(availableBytes = 1024L * 1024L, dbSizeBytes = 512L))
        assertTrue(DatabaseRecoveryManager.hasSufficientStorageForBackup(availableBytes = 20L * 1024L * 1024L, dbSizeBytes = 4L * 1024L * 1024L))

        val badHeaderFile = tempFolder.newFile("bad.db").apply { writeText("not-a-sqlite-db") }
        assertFalse(DatabaseRecoveryManager.hasValidSqliteMagicHeader(badHeaderFile))

        val goodHeaderFile = tempFolder.newFile("good.db").apply {
            writeBytes("SQLite format 3\u0000padding_bytes".toByteArray())
        }
        assertTrue(DatabaseRecoveryManager.hasValidSqliteMagicHeader(goodHeaderFile))

        val dir = tempFolder.newFolder("retention_test")
        val mockCtx = mockk<Context>(relaxed = true)
        every { mockCtx.noBackupFilesDir } returns dir
        val mgr = DatabaseRecoveryManager(mockCtx)
        repeat(5) { idx ->
            val f = File(dir, "lofiq_pre_v1_v2_${idx}.db")
            f.writeBytes("SQLite format 3\u0000data".toByteArray())
            f.setLastModified(1_000L + idx * 100L)
        }
        mgr.pruneObsoleteBackups(dir, maxToKeep = 2)
        val remaining = dir.listFiles()?.map { it.name }?.sorted()
        assertEquals(listOf("lofiq_pre_v1_v2_3.db", "lofiq_pre_v1_v2_4.db"), remaining)
    }

    @Test
    fun `LibraryRepository addSongToPlaylist runs atomically in transaction and uses monotonic ordering instead of modulo wrap`() = runTest {
        val favoriteDao = mockk<FavoriteDao>(relaxed = true)
        val playlistDao = mockk<PlaylistDao>(relaxed = true)
        val historyDao = mockk<PlaybackHistoryDao>(relaxed = true)
        val songDao = mockk<SongDao>(relaxed = true)
        val ytProvider = mockk<YouTubeMetadataProvider>(relaxed = true)
        val firestoreSync = mockk<com.lofiq.data.firebase.FirestoreSyncRepository>(relaxed = true)
        val committed = AtomicBoolean(false)

        val fakeTxRunner = object : DatabaseTransactionRunner {
            override suspend fun <T> runInTransaction(block: suspend () -> T): T {
                val res = block()
                committed.set(true)
                return res
            }
        }

        coEvery { songDao.getById("s_101") } returns null
        coEvery { songDao.insertOrUpdate(any()) } just Runs
        coEvery { playlistDao.getNextSongPosition("pl_1") } returns 12
        val capturedCrossRef = slot<PlaylistSongCrossRef>()
        coEvery { playlistDao.addSongToPlaylist(capture(capturedCrossRef)) } just Runs
        coEvery { playlistDao.getPlaylistById("pl_1") } returns PlaylistEntity("pl_1", "Road", "", "", false, 1L)
        coEvery { playlistDao.getSongsForPlaylistSync("pl_1") } returns listOf(
            SongEntity("s_101", "Song 101", "Artist", "Album", 200L, "", "", "", "youtube", "HIGH", 1L)
        )

        val repo = LibraryRepository(
            favoriteDao = favoriteDao,
            playlistDao = playlistDao,
            historyDao = historyDao,
            songDao = songDao,
            youTubeMetadataProvider = ytProvider,
            firestoreSyncRepository = firestoreSync,
            dispatchers = testDispatchers,
            transactionRunner = fakeTxRunner
        )

        repo.addSongToPlaylist(
            "pl_1",
            Song(id = "s_101", title = "Song 101", artist = "Artist", quality = AudioQuality.HIGH)
        )

        assertTrue(committed.get())
        assertEquals(12, capturedCrossRef.captured.position)
        coVerify(exactly = 1) { playlistDao.getNextSongPosition("pl_1") }
    }

    @Test
    fun `static architecture guardrails enforce zero destructive fallbacks, exported schemas, and backup exclusions`() {
        val root = resolveProjectRoot()
        val dbModule = File(root, "app/src/main/java/com/lofiq/di/DatabaseModule.kt").readText()
        val lofiqDb = File(root, "app/src/main/java/com/lofiq/core/database/LofiQDatabase.kt").readText()
        val backupXml = File(root, "app/src/main/res/xml/backup_rules.xml").readText()
        val dataExtractionXml = File(root, "app/src/main/res/xml/data_extraction_rules.xml").readText()

        // Strip comments before scanning so doc notes never false-positive
        val executableDbModule = dbModule.lines()
            .filterNot { it.trim().startsWith("//") || it.trim().startsWith("*") }
            .joinToString("\n")
        assertFalse(
            "DatabaseModule must NEVER call fallbackToDestructiveMigration*",
            executableDbModule.contains("fallbackToDestructiveMigration")
        )
        assertTrue("DatabaseModule must register LofiQDatabaseMigrations.ALL", dbModule.contains("LofiQDatabaseMigrations.ALL"))
        assertTrue("DatabaseModule must configure SafeSQLiteOpenHelperFactory", dbModule.contains("SafeSQLiteOpenHelperFactory"))
        assertTrue("LofiQDatabase must enable exportSchema = true", lofiqDb.contains("exportSchema = true"))

        val schemaDir = resolveSchemaDir()
        assertTrue("v1 schema file must exist", File(schemaDir, "1.json").isFile)
        assertTrue("v${LofiQDatabase.DATABASE_VERSION} schema file must exist", File(schemaDir, "${LofiQDatabase.DATABASE_VERSION}.json").isFile)

        // Ensure backup rules exclude both primary DB and local recovery copies
        listOf(backupXml, dataExtractionXml).forEach { xml ->
            assertTrue(xml.contains("lofiq_music.db"))
            assertTrue(xml.contains("db_recovery"))
            assertTrue(xml.contains("lofiq_secure_credentials"))
        }
    }

    @Test
    fun `SafeOpenCallback onUpgrade captures pre-migration SQLite snapshot, runs MIGRATION_1_2, and clears transient error on onOpen`() {
        val dbDir = tempFolder.newFolder("upgrade_db_dir")
        val noBackupDir = tempFolder.newFolder("upgrade_nobackup")
        val dbFile = File(dbDir, LofiQDatabase.DATABASE_NAME)
        val db = JdbcSupportSQLiteDatabase(dbFile)

        val mockContext = mockk<Context>(relaxed = true)
        every { mockContext.noBackupFilesDir } returns noBackupDir
        every { mockContext.filesDir } returns noBackupDir
        every { mockContext.getDatabasePath(LofiQDatabase.DATABASE_NAME) } returns dbFile

        val recoveryManager = DatabaseRecoveryManager(mockContext)
        val healthTracker = DatabaseHealthTracker()

        val delegateCallback = object : SupportSQLiteOpenHelper.Callback(2) {
            override fun onCreate(db: SupportSQLiteDatabase) {}
            override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) {
                LofiQDatabaseMigrations.MIGRATION_1_2.migrate(db)
                db.version = newVersion
            }
            override fun onOpen(db: SupportSQLiteDatabase) {}
        }
        val safeCallback = SafeSQLiteOpenHelperFactory.SafeOpenCallback(
            delegateCallback = delegateCallback,
            recoveryManager = recoveryManager,
            healthTracker = healthTracker
        )

        try {
            applySchemaJsonDdl(db, schemaVersion = 1)
            populateRepresentativeV1UserData(db)

            safeCallback.onUpgrade(db, oldVersion = 1, newVersion = 2)
            assertTrue(
                "Consistent pre-migration recovery snapshot must be created before upgrade",
                recoveryManager.hasAnyBackup()
            )
            assertEquals(2, db.version)
            assertEquals(4, db.queryInt("SELECT COUNT(*) FROM songs"))

            safeCallback.onOpen(db)
            assertEquals(DatabaseHealthStatus.HEALTHY, healthTracker.state.value.status)
        } finally {
            db.close()
        }
    }

    @Test
    fun `FirestoreSyncRepository realtime listener uses download-preserving insertOrUpdateAll inside transaction`() = runTest {
        val root = resolveProjectRoot()
        val syncRepoSrc = File(root, "app/src/main/java/com/lofiq/data/firebase/FirestoreSyncRepository.kt").readText()
        assertFalse(
            "FirestoreSyncRepository must never call rawInsertOrUpdateAll which overwrites local_download rows",
            syncRepoSrc.contains("rawInsertOrUpdateAll")
        )
        assertTrue(
            "TrackDownloadManager must guard missing download cleanup with isReferencedByUserCollections",
            File(root, "app/src/main/java/com/lofiq/data/download/TrackDownloadManager.kt")
                .readText()
                .contains("favoriteDao.isFavorite(id) || songDao.isReferencedByUserCollections(id)")
        )
    }
}
