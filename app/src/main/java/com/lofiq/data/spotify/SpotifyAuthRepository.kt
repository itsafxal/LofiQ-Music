package com.lofiq.data.spotify

import android.content.Context
import androidx.annotation.VisibleForTesting
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStoreFile
import com.lofiq.auth.ProviderSyncStatus
import com.lofiq.core.common.DispatcherProvider
import com.lofiq.core.common.LofiQLogger
import com.lofiq.core.database.dao.FavoriteDao
import com.lofiq.core.database.dao.PlaylistDao
import com.lofiq.core.database.dao.SongDao
import com.lofiq.core.database.entities.FavoriteEntity
import com.lofiq.core.database.entities.PlaylistEntity
import com.lofiq.core.database.entities.PlaylistSongCrossRef
import com.lofiq.core.security.SecureCredentialStore
import com.lofiq.core.security.SecureStorageException
import com.lofiq.core.security.SecureStorageStatus
import com.lofiq.core.security.SecurityRedactor
import com.lofiq.data.repository.MusicRepository
import com.lofiq.data.repository.toEntity
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import java.io.IOException
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject
import javax.inject.Singleton

@Serializable
data class SpotifyAccount(
    val name: String = "Spotify User",
    val email: String? = null,
    val avatarUrl: String? = null,
    val id: String? = null,
    val product: String? = null,
    val isLoggedIn: Boolean = false
) {
    companion object {
        val GUEST = SpotifyAccount(name = "Guest", isLoggedIn = false)
    }
}

@Singleton
class SpotifyAuthRepository @VisibleForTesting internal constructor(
    private val context: Context,
    private val songDao: SongDao,
    private val favoriteDao: FavoriteDao,
    private val playlistDao: PlaylistDao,
    private val musicRepository: MusicRepository,
    private val spotifyImportHelper: SpotifyImportHelper,
    val tokenManager: SpotifyTokenManager,
    val spotifyWebClient: SpotifyWebClient,
    private val dispatchers: DispatcherProvider,
    private val dataStore: DataStore<Preferences>,
    private val secureCredentialStore: SecureCredentialStore,
    private val transactionRunner: com.lofiq.core.database.safety.DatabaseTransactionRunner =
        com.lofiq.core.database.safety.DatabaseTransactionRunner.DIRECT
) {
    @Inject
    constructor(
        @ApplicationContext context: Context,
        songDao: SongDao,
        favoriteDao: FavoriteDao,
        playlistDao: PlaylistDao,
        musicRepository: MusicRepository,
        spotifyImportHelper: SpotifyImportHelper,
        tokenManager: SpotifyTokenManager,
        spotifyWebClient: SpotifyWebClient,
        dispatchers: DispatcherProvider,
        secureCredentialStore: SecureCredentialStore,
        transactionRunner: com.lofiq.core.database.safety.DatabaseTransactionRunner
    ) : this(
        context = context,
        songDao = songDao,
        favoriteDao = favoriteDao,
        playlistDao = playlistDao,
        musicRepository = musicRepository,
        spotifyImportHelper = spotifyImportHelper,
        tokenManager = tokenManager,
        spotifyWebClient = spotifyWebClient,
        dispatchers = dispatchers,
        dataStore = PreferenceDataStoreFactory.create(
            scope = CoroutineScope(dispatchers.io + SupervisorJob()),
            produceFile = { context.preferencesDataStoreFile("lofiq_spotify_preferences") }
        ),
        secureCredentialStore = secureCredentialStore,
        transactionRunner = transactionRunner
    )

    @VisibleForTesting
    internal constructor(
        context: Context,
        songDao: SongDao,
        favoriteDao: FavoriteDao,
        playlistDao: PlaylistDao,
        musicRepository: MusicRepository,
        spotifyImportHelper: SpotifyImportHelper,
        tokenManager: SpotifyTokenManager,
        spotifyWebClient: SpotifyWebClient,
        dispatchers: DispatcherProvider
    ) : this(
        context = context,
        songDao = songDao,
        favoriteDao = favoriteDao,
        playlistDao = playlistDao,
        musicRepository = musicRepository,
        spotifyImportHelper = spotifyImportHelper,
        tokenManager = tokenManager,
        spotifyWebClient = spotifyWebClient,
        dispatchers = dispatchers,
        dataStore = PreferenceDataStoreFactory.create(
            scope = CoroutineScope(dispatchers.io + SupervisorJob()),
            produceFile = { context.preferencesDataStoreFile("lofiq_spotify_preferences") }
        ),
        secureCredentialStore = SecureCredentialStore.getOrCreateForJvmTest(context, dispatchers)
    )

    companion object {
        internal const val SECURE_KEY_SPOTIFY_COOKIES = "spotify_session_cookies"
        internal const val SECURE_KEY_SPOTIFY_EMAIL = "spotify_user_email"
        internal const val SECURE_KEY_SPOTIFY_USER_ID = "spotify_user_id"
    }

    private val _spotifySyncStatus = MutableStateFlow<ProviderSyncStatus>(ProviderSyncStatus.Idle)
    val spotifySyncStatus: StateFlow<ProviderSyncStatus> = _spotifySyncStatus.asStateFlow()

    val secureStorageStatus: StateFlow<SecureStorageStatus> = secureCredentialStore.status

    private object PreferencesKeys {
        val COOKIES = stringPreferencesKey("spotify_cookies")
        val USER_NAME = stringPreferencesKey("spotify_user_name")
        val USER_EMAIL = stringPreferencesKey("spotify_user_email")
        val USER_AVATAR = stringPreferencesKey("spotify_user_avatar")
        val USER_ID = stringPreferencesKey("spotify_user_id")
        val USER_PRODUCT = stringPreferencesKey("spotify_user_product")
        val IS_LOGGED_IN = booleanPreferencesKey("spotify_is_logged_in")
    }

    private val migrationMutex = Mutex()
    private val likedSyncMutex = Mutex()
    private val playlistSyncMutex = Mutex()
    private val sessionGeneration = AtomicLong(0L)

    @Volatile
    private var migrationAttempted = false

    @Volatile
    private var inMemoryCookies: String? = null

    private data class SensitiveSpotifyMetadata(
        val email: String? = null,
        val id: String? = null
    )

    private val sensitiveMetadataFlow = MutableStateFlow(SensitiveSpotifyMetadata())

    init {
        CoroutineScope(dispatchers.io + SupervisorJob()).launch {
            runCatching { ensureInitializedAndMigrated() }
        }
    }

    suspend fun ensureInitializedAndMigrated() = withContext(dispatchers.io) {
        if (migrationAttempted && inMemoryCookies != null) return@withContext
        migrationMutex.withLock {
            if (!migrationAttempted) {
                val cookiesMigrated = secureCredentialStore.migrateLegacySecret(
                    migrationId = "spotify_cookies_v1",
                    keyName = SECURE_KEY_SPOTIFY_COOKIES,
                    legacyReader = { dataStore.data.catch { emit(emptyPreferences()) }.firstOrNull()?.get(PreferencesKeys.COOKIES) },
                    legacyRemover = { dataStore.edit { it.remove(PreferencesKeys.COOKIES) } }
                )
                val emailMigrated = secureCredentialStore.migrateLegacySecret(
                    migrationId = "spotify_email_v1",
                    keyName = SECURE_KEY_SPOTIFY_EMAIL,
                    legacyReader = { dataStore.data.catch { emit(emptyPreferences()) }.firstOrNull()?.get(PreferencesKeys.USER_EMAIL) },
                    legacyRemover = { dataStore.edit { it.remove(PreferencesKeys.USER_EMAIL) } }
                )
                val uidMigrated = secureCredentialStore.migrateLegacySecret(
                    migrationId = "spotify_uid_v1",
                    keyName = SECURE_KEY_SPOTIFY_USER_ID,
                    legacyReader = { dataStore.data.catch { emit(emptyPreferences()) }.firstOrNull()?.get(PreferencesKeys.USER_ID) },
                    legacyRemover = { dataStore.edit { it.remove(PreferencesKeys.USER_ID) } }
                )
                if (cookiesMigrated && emailMigrated && uidMigrated) {
                    migrationAttempted = true
                }
            }

            val decryptedCookies = secureCredentialStore.getSecret(SECURE_KEY_SPOTIFY_COOKIES)
            val decryptedEmail = secureCredentialStore.getSecret(SECURE_KEY_SPOTIFY_EMAIL)
            val decryptedId = secureCredentialStore.getSecret(SECURE_KEY_SPOTIFY_USER_ID)
            inMemoryCookies = decryptedCookies
            sensitiveMetadataFlow.value = SensitiveSpotifyMetadata(
                email = decryptedEmail,
                id = decryptedId
            )

            val wasLoggedIn = dataStore.data.catch { emit(emptyPreferences()) }.firstOrNull()?.get(PreferencesKeys.IS_LOGGED_IN) == true
            if (wasLoggedIn && decryptedCookies.isNullOrBlank() && secureCredentialStore.status.value == SecureStorageStatus.REAUTH_REQUIRED) {
                dataStore.edit { it[PreferencesKeys.IS_LOGGED_IN] = false }
                _spotifySyncStatus.value = ProviderSyncStatus.Failed("Secure storage changed. Please reconnect Spotify.")
            } else if (!wasLoggedIn && _spotifySyncStatus.value !is ProviderSyncStatus.Idle) {
                _spotifySyncStatus.value = ProviderSyncStatus.NotConnected
            }
        }
    }

    val spotifyAccount: Flow<SpotifyAccount> = combine(
        dataStore.data.catch { exception ->
            if (exception is IOException) emit(emptyPreferences()) else throw exception
        },
        sensitiveMetadataFlow
    ) { prefs, sensitive ->
        val isLoggedIn = prefs[PreferencesKeys.IS_LOGGED_IN] ?: false
        if (!isLoggedIn) {
            SpotifyAccount.GUEST
        } else {
            SpotifyAccount(
                name = prefs[PreferencesKeys.USER_NAME] ?: "Spotify User",
                email = sensitive.email ?: prefs[PreferencesKeys.USER_EMAIL],
                avatarUrl = prefs[PreferencesKeys.USER_AVATAR],
                id = sensitive.id ?: prefs[PreferencesKeys.USER_ID],
                product = prefs[PreferencesKeys.USER_PRODUCT],
                isLoggedIn = true
            )
        }
    }

    suspend fun getCookies(): String? = withContext(dispatchers.io) {
        ensureInitializedAndMigrated()
        inMemoryCookies ?: secureCredentialStore.getSecret(SECURE_KEY_SPOTIFY_COOKIES)?.also {
            inMemoryCookies = it
        }
    }

    /**
     * Obtains an active Bearer access token using user session cookies (sp_dc).
     */
    suspend fun getAccessToken(): String? = withContext(dispatchers.io) {
        val rawCookies = getCookies() ?: return@withContext null
        tokenManager.getAccessToken(rawCookies)
    }

    /**
     * Saves captured Spotify web session cookies encrypted at rest and fetches user profile.
     */
    suspend fun saveCookiesAndSyncProfile(cookies: String): Result<SpotifyAccount> = withContext(dispatchers.io) {
        val generation = sessionGeneration.incrementAndGet()
        try {
            ensureInitializedAndMigrated()
            val cleanCookie = tokenManager.extractSpDc(cookies)
            if (cleanCookie.isBlank()) {
                return@withContext Result.failure(IllegalArgumentException("Spotify session token not found"))
            }
            if (sessionGeneration.get() != generation) {
                return@withContext Result.failure(IllegalStateException("Spotify session superseded"))
            }

            _spotifySyncStatus.value = ProviderSyncStatus.LoadingProfile
            // Fail closed: persist ONLY in Keystore-encrypted SecureCredentialStore
            secureCredentialStore.putSecret(SECURE_KEY_SPOTIFY_COOKIES, cleanCookie)
            inMemoryCookies = cleanCookie

            dataStore.edit { prefs ->
                prefs.remove(PreferencesKeys.COOKIES)
                prefs[PreferencesKeys.IS_LOGGED_IN] = true
            }

            val profile = spotifyWebClient.fetchUserProfile(cleanCookie)
            if (sessionGeneration.get() != generation) {
                return@withContext Result.failure(IllegalStateException("Spotify session signed out during sync"))
            }

            if (profile.email != null) {
                secureCredentialStore.putSecret(SECURE_KEY_SPOTIFY_EMAIL, profile.email)
            } else {
                secureCredentialStore.removeSecret(SECURE_KEY_SPOTIFY_EMAIL)
            }
            if (profile.id != null) {
                secureCredentialStore.putSecret(SECURE_KEY_SPOTIFY_USER_ID, profile.id)
            } else {
                secureCredentialStore.removeSecret(SECURE_KEY_SPOTIFY_USER_ID)
            }
            sensitiveMetadataFlow.value = SensitiveSpotifyMetadata(email = profile.email, id = profile.id)

            dataStore.edit { prefs ->
                prefs.remove(PreferencesKeys.COOKIES)
                prefs.remove(PreferencesKeys.USER_EMAIL)
                prefs.remove(PreferencesKeys.USER_ID)
                prefs[PreferencesKeys.USER_NAME] = profile.name
                if (profile.avatarUrl != null) prefs[PreferencesKeys.USER_AVATAR] = profile.avatarUrl
                if (profile.product != null) prefs[PreferencesKeys.USER_PRODUCT] = profile.product
                prefs[PreferencesKeys.IS_LOGGED_IN] = true
            }

            LofiQLogger.i(
                LofiQLogger.Category.NETWORK,
                "[ACCOUNT][SPOTIFY] Encrypted session saved id=${SecurityRedactor.redactIdentifier(profile.id)}"
            )

            CoroutineScope(dispatchers.io).launch {
                if (sessionGeneration.get() == generation) {
                    syncAllSpotifyData()
                }
            }

            Result.success(profile)
        } catch (e: SecureStorageException) {
            if (sessionGeneration.get() == generation) {
                inMemoryCookies = null
                tokenManager.invalidate()
                runCatching { dataStore.edit { it[PreferencesKeys.IS_LOGGED_IN] = false } }
                _spotifySyncStatus.value = ProviderSyncStatus.Failed("Secure credential storage is unavailable. Please reconnect Spotify.")
            }
            LofiQLogger.e(LofiQLogger.Category.NETWORK, "Spotify secure credential save failed")
            Result.failure(IllegalStateException("Secure credential storage is unavailable. Please reconnect Spotify."))
        } catch (e: Exception) {
            _spotifySyncStatus.value = ProviderSyncStatus.Failed(e.message ?: "Spotify auth failed")
            LofiQLogger.e(LofiQLogger.Category.NETWORK, "Spotify auth save failed: ${e.message}")
            Result.failure(e)
        }
    }

    /**
     * Synchronizes all Spotify data (Profile -> Liked Songs -> Playlists + Tracks)
     */
    suspend fun syncAllSpotifyData(): Boolean = withContext(dispatchers.io) {
        val generation = sessionGeneration.get()
        val cookies = getCookies()
        if (cookies.isNullOrBlank()) {
            _spotifySyncStatus.value = ProviderSyncStatus.NotConnected
            return@withContext false
        }

        try {
            _spotifySyncStatus.value = ProviderSyncStatus.LoadingProfile
            val profile = spotifyWebClient.fetchUserProfile(cookies)
            if (sessionGeneration.get() != generation) return@withContext false

            if (profile.email != null) {
                runCatching { secureCredentialStore.putSecret(SECURE_KEY_SPOTIFY_EMAIL, profile.email) }
            }
            if (profile.id != null) {
                runCatching { secureCredentialStore.putSecret(SECURE_KEY_SPOTIFY_USER_ID, profile.id) }
            }
            sensitiveMetadataFlow.value = SensitiveSpotifyMetadata(email = profile.email, id = profile.id)

            dataStore.edit { prefs ->
                prefs[PreferencesKeys.USER_NAME] = profile.name
                if (profile.avatarUrl != null) prefs[PreferencesKeys.USER_AVATAR] = profile.avatarUrl
                if (profile.product != null) prefs[PreferencesKeys.USER_PRODUCT] = profile.product
            }

            _spotifySyncStatus.value = ProviderSyncStatus.SyncingLikedSongs(0, 0)
            val likedCount = syncSpotifyLikedSongs { current, total ->
                _spotifySyncStatus.value = ProviderSyncStatus.SyncingLikedSongs(current, total)
            }
            if (sessionGeneration.get() != generation) return@withContext false

            _spotifySyncStatus.value = ProviderSyncStatus.SyncingPlaylists(0, 0)
            val plCount = syncSpotifyPlaylists { current, total ->
                _spotifySyncStatus.value = ProviderSyncStatus.SyncingPlaylists(current, total)
            }
            if (sessionGeneration.get() != generation) return@withContext false

            _spotifySyncStatus.value = ProviderSyncStatus.Completed(
                likedCount = likedCount,
                playlistCount = plCount,
                timestamp = System.currentTimeMillis()
            )
            true
        } catch (e: Exception) {
            _spotifySyncStatus.value = ProviderSyncStatus.Failed(e.message ?: "Spotify sync failed")
            LofiQLogger.e(LofiQLogger.Category.NETWORK, "syncAllSpotifyData failed: ${e.message}")
            false
        }
    }

    suspend fun getPlaylists(): List<SpotifyPlaylist> = withContext(dispatchers.io) {
        val cookies = getCookies() ?: return@withContext emptyList()
        spotifyWebClient.fetchPlaylists(cookies).first
    }

    suspend fun getLikedSongs(offset: Int = 0, limit: Int = 50): Pair<List<SpotifyTrack>, Int> = withContext(dispatchers.io) {
        val cookies = getCookies() ?: return@withContext Pair(emptyList(), 0)
        spotifyWebClient.fetchLikedSongs(cookies, offset, limit)
    }

    suspend fun getPlaylistTracks(playlistId: String, offset: Int = 0, limit: Int = 100): Pair<List<SpotifyTrack>, Int> = withContext(dispatchers.io) {
        val cookies = getCookies() ?: return@withContext Pair(emptyList(), 0)
        spotifyWebClient.fetchPlaylistTracks(cookies, playlistId, offset, limit)
    }

    suspend fun syncSpotifyLikedSongs(onProgress: (current: Int, total: Int) -> Unit = { _, _ -> }): Int = withContext(dispatchers.io) {
        likedSyncMutex.withLock {
            val cookies = getCookies() ?: return@withLock 0
            var totalSynced = 0
            try {
                var offset = 0
                val limit = 50
                var totalTracks = 1
                var pages = 0
                val maxPages = 20

                val pendingSongs = mutableListOf<com.lofiq.core.database.entities.SongEntity>()
                val pendingFavs = mutableListOf<FavoriteEntity>()

                while (offset < totalTracks && pages < maxPages) {
                    val (tracks, count) = spotifyWebClient.fetchLikedSongs(cookies, offset, limit)
                    totalTracks = count
                    if (tracks.isEmpty()) break
                    pages++

                    val now = System.currentTimeMillis()
                    for ((idx, track) in tracks.withIndex()) {
                        val song = track.toSong()
                        pendingSongs.add(song.toEntity())
                        pendingFavs.add(FavoriteEntity(songId = song.id, addedAt = now - (offset + idx) * 1000L))
                    }

                    totalSynced += tracks.size
                    onProgress(totalSynced, totalTracks)
                    offset += tracks.size

                    // Flush in bounded batches every ~200 tracks so Room observers don't thrash per 50-item page
                    if (pendingSongs.size >= 200 || offset >= totalTracks || pages >= maxPages) {
                        val songsBatch = pendingSongs.toList()
                        val favsBatch = pendingFavs.toList()
                        pendingSongs.clear()
                        pendingFavs.clear()
                        transactionRunner.runInTransaction {
                            songDao.insertOrUpdateAll(songsBatch)
                            favoriteDao.addFavorites(favsBatch)
                        }
                    }
                }
            } catch (e: Exception) {
                LofiQLogger.w(LofiQLogger.Category.NETWORK, "Spotify liked songs sync error: ${e.message}")
            }
            totalSynced
        }
    }

    suspend fun syncSpotifyPlaylists(onProgress: (current: Int, total: Int) -> Unit = { _, _ -> }): Int = withContext(dispatchers.io) {
        playlistSyncMutex.withLock {
            val cookies = getCookies() ?: return@withLock 0
            var playlistsSynced = 0
            try {
                val (playlists, totalPlaylists) = spotifyWebClient.fetchPlaylists(cookies)
                if (playlists.isEmpty()) return@withLock 0

                for (chunk in playlists.chunked(5)) {
                    val chunkPayloads = mutableListOf<Triple<PlaylistEntity, List<com.lofiq.core.database.entities.SongEntity>, List<PlaylistSongCrossRef>>>()
                    for (pl in chunk) {
                        val localPlaylistId = "spotify_pl_${pl.id}"
                        val existingPlaylist = playlistDao.getPlaylistById(localPlaylistId)
                        val playlistEntity = PlaylistEntity(
                            id = localPlaylistId,
                            name = pl.name,
                            description = pl.owner?.let { "Created by $it" }.orEmpty(),
                            artworkUrl = pl.imageUrl.orEmpty(),
                            isSystem = false,
                            createdAt = existingPlaylist?.createdAt ?: System.currentTimeMillis()
                        )
                        val playlistSongs = mutableListOf<com.lofiq.core.database.entities.SongEntity>()
                        val crossRefs = mutableListOf<PlaylistSongCrossRef>()
                        try {
                            val (tracks, _) = spotifyWebClient.fetchPlaylistTracks(cookies, pl.id, 0, 100)
                            val now = System.currentTimeMillis()
                            for ((index, track) in tracks.withIndex()) {
                                val song = track.toSong()
                                playlistSongs.add(song.toEntity())
                                crossRefs.add(
                                    PlaylistSongCrossRef(
                                        playlistId = localPlaylistId,
                                        songId = song.id,
                                        position = index,
                                        addedAt = now
                                    )
                                )
                            }
                        } catch (e: Exception) {
                            LofiQLogger.w(LofiQLogger.Category.NETWORK, "Playlist track sync failed for ${pl.name}: ${e.message}")
                        }
                        chunkPayloads.add(Triple(playlistEntity, playlistSongs, crossRefs))
                        playlistsSynced++
                        onProgress(playlistsSynced, totalPlaylists)
                    }

                    transactionRunner.runInTransaction {
                        for ((plEntity, plSongs, refs) in chunkPayloads) {
                            playlistDao.insertPlaylist(plEntity)
                            if (plSongs.isNotEmpty()) {
                                songDao.insertOrUpdateAll(plSongs)
                                playlistDao.clearPlaylistSongs(plEntity.id)
                                playlistDao.addSongsToPlaylist(refs)
                            }
                        }
                    }
                }
            } catch (e: Exception) {
                LofiQLogger.w(LofiQLogger.Category.NETWORK, "Spotify playlists sync error: ${e.message}")
            }
            playlistsSynced
        }
    }

    /**
     * Disconnects Spotify account independently of YouTube Music and clears encrypted credentials.
     */
    suspend fun signOut() = withContext(dispatchers.io) {
        sessionGeneration.incrementAndGet()
        inMemoryCookies = null
        sensitiveMetadataFlow.value = SensitiveSpotifyMetadata()
        secureCredentialStore.clearAllForNamespace(
            listOf(SECURE_KEY_SPOTIFY_COOKIES, SECURE_KEY_SPOTIFY_EMAIL, SECURE_KEY_SPOTIFY_USER_ID)
        )
        dataStore.edit { prefs ->
            prefs.clear()
        }
        _spotifySyncStatus.value = ProviderSyncStatus.NotConnected
        withContext(dispatchers.main) {
            tokenManager.clearSession()
        }
        LofiQLogger.i(LofiQLogger.Category.NETWORK, "Spotify account disconnected and encrypted credentials cleared")
    }
}
