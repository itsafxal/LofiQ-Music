package com.lofiq.di

import android.content.Context
import androidx.room.Room
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import com.lofiq.core.database.LofiQDatabase
import com.lofiq.core.database.LofiQDatabaseMigrations
import com.lofiq.core.database.dao.*
import com.lofiq.core.database.safety.DatabaseHealthTracker
import com.lofiq.core.database.safety.DatabaseRecoveryManager
import com.lofiq.core.database.safety.DatabaseTransactionRunner
import com.lofiq.core.database.safety.RoomDatabaseTransactionRunner
import com.lofiq.core.database.safety.SafeSQLiteOpenHelperFactory
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object DatabaseModule {

    @Provides
    @Singleton
    fun provideLofiQDatabase(
        @ApplicationContext context: Context,
        recoveryManager: DatabaseRecoveryManager,
        healthTracker: DatabaseHealthTracker
    ): LofiQDatabase {
        return Room.databaseBuilder(
            context,
            LofiQDatabase::class.java,
            LofiQDatabase.DATABASE_NAME
        )
            .openHelperFactory(
                SafeSQLiteOpenHelperFactory(
                    delegate = FrameworkSQLiteOpenHelperFactory(),
                    recoveryManager = recoveryManager,
                    healthTracker = healthTracker
                )
            )
            // Never attach fallbackToDestructiveMigration() / fallbackToDestructiveMigrationOnDowngrade():
            // existing user liked songs, playlists, history, and download records must always be preserved
            // across schema upgrades via explicit tested migrations.
            .addMigrations(*LofiQDatabaseMigrations.ALL)
            .build()
    }

    @Provides
    @Singleton
    fun provideDatabaseTransactionRunner(
        database: LofiQDatabase
    ): DatabaseTransactionRunner = RoomDatabaseTransactionRunner(database)

    @Provides
    fun provideSongDao(database: LofiQDatabase): SongDao = database.songDao()

    @Provides
    fun provideFavoriteDao(database: LofiQDatabase): FavoriteDao = database.favoriteDao()

    @Provides
    fun providePlaylistDao(database: LofiQDatabase): PlaylistDao = database.playlistDao()

    @Provides
    fun provideHistoryDao(database: LofiQDatabase): PlaybackHistoryDao = database.historyDao()

    @Provides
    fun provideQueueSnapshotDao(database: LofiQDatabase): QueueSnapshotDao = database.queueSnapshotDao()

    @Provides
    fun provideMetadataCacheDao(database: LofiQDatabase): MetadataCacheDao = database.metadataCacheDao()
}
