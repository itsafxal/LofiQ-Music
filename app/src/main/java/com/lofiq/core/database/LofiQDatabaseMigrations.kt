package com.lofiq.core.database

import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

/**
 * Authoritative registry of explicit, non-destructive Room schema migrations for [LofiQDatabase].
 *
 * Schema History:
 * - v1 (`v1.0.1` - `v1.2.1`): Initial 9-table schema (`songs`, `artists`, `albums`, `playlists`,
 *   `playlist_songs`, `favorites`, `playback_history`, `queue_snapshot`, `cached_metadata`).
 * - v2 (FIX 20): Adds non-destructive lookup and join performance/integrity indexes on
 *   `songs(providerId)`, `songs(addedAt)`, `playback_history(songId)`, and
 *   `playlist_songs(playlistId, position)`, alongside permanent `exportSchema = true`.
 */
object LofiQDatabaseMigrations {

    val MIGRATION_1_2: Migration = object : Migration(1, 2) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS `index_songs_providerId` ON `songs` (`providerId`)"
            )
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS `index_songs_addedAt` ON `songs` (`addedAt`)"
            )
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS `index_playback_history_songId` ON `playback_history` (`songId`)"
            )
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS `index_playlist_songs_playlistId_position` ON `playlist_songs` (`playlistId`, `position`)"
            )
        }
    }

    val ALL: Array<Migration> = arrayOf(
        MIGRATION_1_2
    )
}
