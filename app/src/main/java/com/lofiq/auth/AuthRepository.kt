package com.lofiq.auth

import android.content.Context
import android.webkit.CookieManager
import androidx.annotation.VisibleForTesting
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStoreFile
import com.lofiq.core.common.DispatcherProvider
import com.lofiq.core.common.LofiQLogger
import com.lofiq.core.security.SecureCredentialStore
import com.lofiq.core.security.SecureStorageException
import com.lofiq.core.security.SecureStorageStatus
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
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class AuthRepository @VisibleForTesting internal constructor(
    private val context: Context,
    private val okHttpClient: OkHttpClient,
    private val json: Json,
    private val dispatchers: DispatcherProvider,
    private val dataStore: DataStore<Preferences>,
    private val secureCredentialStore: SecureCredentialStore
) {
    @Inject
    constructor(
        @ApplicationContext context: Context,
        okHttpClient: OkHttpClient,
        json: Json,
        dispatchers: DispatcherProvider,
        secureCredentialStore: SecureCredentialStore
    ) : this(
        context = context,
        okHttpClient = okHttpClient,
        json = json,
        dispatchers = dispatchers,
        dataStore = PreferenceDataStoreFactory.create(
            scope = CoroutineScope(dispatchers.io + SupervisorJob()),
            produceFile = { context.preferencesDataStoreFile("lofiq_auth_preferences") }
        ),
        secureCredentialStore = secureCredentialStore
    )

    @VisibleForTesting
    internal constructor(
        context: Context,
        okHttpClient: OkHttpClient,
        json: Json,
        dispatchers: DispatcherProvider
    ) : this(
        context = context,
        okHttpClient = okHttpClient,
        json = json,
        dispatchers = dispatchers,
        dataStore = PreferenceDataStoreFactory.create(
            scope = CoroutineScope(dispatchers.io + SupervisorJob()),
            produceFile = { context.preferencesDataStoreFile("lofiq_auth_preferences") }
        ),
        secureCredentialStore = SecureCredentialStore.getOrCreateForJvmTest(context, dispatchers)
    )

    companion object {
        internal const val SECURE_KEY_YTM_COOKIES = "ytm_session_cookies"
        internal const val SECURE_KEY_YTM_EMAIL = "ytm_user_email"
        internal const val SECURE_KEY_YTM_CHANNEL_ID = "ytm_user_channel_id"
    }

    private object PreferencesKeys {
        // Legacy keys cleaned up once migrated into AndroidKeyStore-encrypted SecureCredentialStore
        val COOKIES = stringPreferencesKey("auth_cookies")
        val USER_NAME = stringPreferencesKey("user_name")
        val USER_EMAIL = stringPreferencesKey("user_email")
        val USER_AVATAR = stringPreferencesKey("user_avatar")
        val USER_CHANNEL_ID = stringPreferencesKey("user_channel_id")
        val IS_LOGGED_IN = booleanPreferencesKey("is_logged_in")
    }

    private val migrationMutex = Mutex()
    private val sessionGeneration = AtomicLong(0L)

    @Volatile
    private var migrationAttempted = false

    @Volatile
    private var inMemoryCookies: String? = null

    private data class SensitiveAccountMetadata(
        val email: String? = null,
        val channelId: String? = null
    )

    private val sensitiveMetadataFlow = MutableStateFlow(SensitiveAccountMetadata())

    val secureStorageStatus: StateFlow<SecureStorageStatus> = secureCredentialStore.status

    init {
        CoroutineScope(dispatchers.io + SupervisorJob()).launch {
            runCatching { ensureInitializedAndMigrated() }
        }
    }

    /**
     * Performs verified, idempotent one-time migration of legacy plaintext YTM credentials
     * into Keystore-encrypted [SecureCredentialStore] and populates in-memory session state.
     */
    suspend fun ensureInitializedAndMigrated() = withContext(dispatchers.io) {
        if (migrationAttempted && inMemoryCookies != null) return@withContext
        migrationMutex.withLock {
            if (!migrationAttempted) {
                val cookiesMigrated = secureCredentialStore.migrateLegacySecret(
                    migrationId = "ytm_cookies_v1",
                    keyName = SECURE_KEY_YTM_COOKIES,
                    legacyReader = { dataStore.data.catch { emit(emptyPreferences()) }.firstOrNull()?.get(PreferencesKeys.COOKIES) },
                    legacyRemover = { dataStore.edit { it.remove(PreferencesKeys.COOKIES) } }
                )
                val emailMigrated = secureCredentialStore.migrateLegacySecret(
                    migrationId = "ytm_email_v1",
                    keyName = SECURE_KEY_YTM_EMAIL,
                    legacyReader = { dataStore.data.catch { emit(emptyPreferences()) }.firstOrNull()?.get(PreferencesKeys.USER_EMAIL) },
                    legacyRemover = { dataStore.edit { it.remove(PreferencesKeys.USER_EMAIL) } }
                )
                val channelMigrated = secureCredentialStore.migrateLegacySecret(
                    migrationId = "ytm_channel_id_v1",
                    keyName = SECURE_KEY_YTM_CHANNEL_ID,
                    legacyReader = { dataStore.data.catch { emit(emptyPreferences()) }.firstOrNull()?.get(PreferencesKeys.USER_CHANNEL_ID) },
                    legacyRemover = { dataStore.edit { it.remove(PreferencesKeys.USER_CHANNEL_ID) } }
                )
                if (cookiesMigrated && emailMigrated && channelMigrated) {
                    migrationAttempted = true
                }
            }

            val decryptedCookies = secureCredentialStore.getSecret(SECURE_KEY_YTM_COOKIES)
            val decryptedEmail = secureCredentialStore.getSecret(SECURE_KEY_YTM_EMAIL)
            val decryptedChannelId = secureCredentialStore.getSecret(SECURE_KEY_YTM_CHANNEL_ID)
            inMemoryCookies = decryptedCookies
            sensitiveMetadataFlow.value = SensitiveAccountMetadata(
                email = decryptedEmail,
                channelId = decryptedChannelId
            )

            // Only reset IS_LOGGED_IN on permanent key invalidation/corruption so transient Keystore unavailability
            // never destroys legacy recovery opportunities while still failing closed on cookie reads.
            val wasLoggedIn = dataStore.data.catch { emit(emptyPreferences()) }.firstOrNull()?.get(PreferencesKeys.IS_LOGGED_IN) == true
            if (wasLoggedIn && decryptedCookies.isNullOrBlank() && secureCredentialStore.status.value == SecureStorageStatus.REAUTH_REQUIRED) {
                dataStore.edit { it[PreferencesKeys.IS_LOGGED_IN] = false }
            }
        }
    }

    val userAccount: Flow<UserAccount> = combine(
        dataStore.data.catch { emit(emptyPreferences()) },
        sensitiveMetadataFlow,
        secureCredentialStore.status
    ) { prefs, sensitive, _ ->
        val isLoggedIn = prefs[PreferencesKeys.IS_LOGGED_IN] ?: false
        if (!isLoggedIn) {
            UserAccount.GUEST
        } else {
            UserAccount(
                name = prefs[PreferencesKeys.USER_NAME] ?: "YouTube Music User",
                email = sensitive.email ?: prefs[PreferencesKeys.USER_EMAIL],
                avatarUrl = prefs[PreferencesKeys.USER_AVATAR],
                channelId = sensitive.channelId ?: prefs[PreferencesKeys.USER_CHANNEL_ID],
                isLoggedIn = true
            )
        }
    }

    val rawCookies: Flow<String?> = userAccount.map { account ->
        if (account.isLoggedIn) getCookies() else null
    }

    fun getCachedCookies(): String? = inMemoryCookies

    fun getCachedAuthHeaders(): Map<String, String> {
        val cookies = inMemoryCookies ?: return emptyMap()
        val sapisid = AuthCryptoUtils.extractSapisid(cookies) ?: return emptyMap()
        val authHash = AuthCryptoUtils.generateSapisidHash(sapisid)

        return mapOf(
            "Cookie" to cookies,
            "Authorization" to authHash,
            "Origin" to "https://music.youtube.com",
            "X-Origin" to "https://music.youtube.com",
            "Referer" to "https://music.youtube.com/",
            "X-YouTube-Client-Name" to "67",
            "X-YouTube-Client-Version" to "1.20261011.16.00",
            "X-Goog-AuthUser" to "0",
            "User-Agent" to "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/128.0.0.0 Safari/537.36"
        )
    }

    suspend fun getCookies(): String? = withContext(dispatchers.io) {
        ensureInitializedAndMigrated()
        inMemoryCookies ?: secureCredentialStore.getSecret(SECURE_KEY_YTM_COOKIES)?.also {
            inMemoryCookies = it
        }
    }

    suspend fun getAuthHeaders(): Map<String, String> = withContext(dispatchers.io) {
        val cookies = getCookies() ?: return@withContext emptyMap()
        val sapisid = AuthCryptoUtils.extractSapisid(cookies) ?: return@withContext emptyMap()
        val authHash = AuthCryptoUtils.generateSapisidHash(sapisid)

        mapOf(
            "Cookie" to cookies,
            "Authorization" to authHash,
            "Origin" to "https://music.youtube.com",
            "X-Origin" to "https://music.youtube.com",
            "Referer" to "https://music.youtube.com/",
            "X-YouTube-Client-Name" to "67",
            "X-YouTube-Client-Version" to "1.20261011.16.00",
            "X-Goog-AuthUser" to "0",
            "User-Agent" to "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/128.0.0.0 Safari/537.36"
        )
    }

    suspend fun saveCookiesAndSyncProfile(cookies: String, preExtractedAccount: UserAccount? = null): Result<UserAccount> = withContext(dispatchers.io) {
        val generation = sessionGeneration.incrementAndGet()
        try {
            ensureInitializedAndMigrated()
            val sapisid = AuthCryptoUtils.extractSapisid(cookies)
            if (sapisid.isNullOrBlank()) {
                return@withContext Result.failure(IllegalArgumentException("Invalid cookies: SAPISID not found"))
            }

            // Guard against stale async completion overwriting a newer signOut/login
            if (sessionGeneration.get() != generation) {
                return@withContext Result.failure(IllegalStateException("Authentication session superseded"))
            }

            // Fail closed: persist cookies ONLY inside Keystore-encrypted SecureCredentialStore
            secureCredentialStore.putSecret(SECURE_KEY_YTM_COOKIES, cookies)
            inMemoryCookies = cookies

            dataStore.edit { prefs ->
                prefs.remove(PreferencesKeys.COOKIES)
                prefs[PreferencesKeys.IS_LOGGED_IN] = true
            }

            val profile = fetchUserProfile(cookies)
            if (sessionGeneration.get() != generation) {
                return@withContext Result.failure(IllegalStateException("Authentication session signed out during sync"))
            }

            val finalProfile = if (profile.isLoggedIn && profile.name.isNotBlank() && profile.name != "Guest" && profile.name != "YouTube Music User") {
                profile
            } else if (preExtractedAccount != null && preExtractedAccount.name.isNotBlank() && preExtractedAccount.name != "Guest" && preExtractedAccount.name != "YouTube Music User") {
                preExtractedAccount.copy(isLoggedIn = true)
            } else if (profile.isLoggedIn && !profile.avatarUrl.isNullOrBlank()) {
                profile
            } else {
                UserAccount(
                    name = preExtractedAccount?.name?.takeIf { it.isNotBlank() } ?: "YouTube Music User",
                    email = preExtractedAccount?.email ?: profile.email,
                    avatarUrl = preExtractedAccount?.avatarUrl ?: profile.avatarUrl,
                    channelId = preExtractedAccount?.channelId ?: profile.channelId,
                    isLoggedIn = true
                )
            }

            if (finalProfile.email != null) {
                secureCredentialStore.putSecret(SECURE_KEY_YTM_EMAIL, finalProfile.email)
            } else {
                secureCredentialStore.removeSecret(SECURE_KEY_YTM_EMAIL)
            }
            if (finalProfile.channelId != null) {
                secureCredentialStore.putSecret(SECURE_KEY_YTM_CHANNEL_ID, finalProfile.channelId)
            } else {
                secureCredentialStore.removeSecret(SECURE_KEY_YTM_CHANNEL_ID)
            }
            sensitiveMetadataFlow.value = SensitiveAccountMetadata(
                email = finalProfile.email,
                channelId = finalProfile.channelId
            )

            dataStore.edit { prefs ->
                prefs.remove(PreferencesKeys.COOKIES)
                prefs.remove(PreferencesKeys.USER_EMAIL)
                prefs.remove(PreferencesKeys.USER_CHANNEL_ID)
                prefs[PreferencesKeys.USER_NAME] = finalProfile.name
                if (finalProfile.avatarUrl != null) prefs[PreferencesKeys.USER_AVATAR] = finalProfile.avatarUrl
                prefs[PreferencesKeys.IS_LOGGED_IN] = true
            }

            LofiQLogger.i(LofiQLogger.Category.PLAYBACK, "[ACCOUNT][YOUTUBE] Encrypted session saved cleanly")
            Result.success(finalProfile)
        } catch (e: SecureStorageException) {
            if (sessionGeneration.get() == generation) {
                inMemoryCookies = null
                runCatching { dataStore.edit { it[PreferencesKeys.IS_LOGGED_IN] = false } }
            }
            LofiQLogger.e(LofiQLogger.Category.PLAYBACK, "Secure credential storage unavailable during YouTube auth")
            Result.failure(IllegalStateException("Secure credential storage is unavailable on this device. Please reconnect your account."))
        } catch (e: Exception) {
            LofiQLogger.e(LofiQLogger.Category.PLAYBACK, "Auth sync failed: ${e.message}")
            Result.failure(e)
        }
    }

    suspend fun fetchUserProfile(cookies: String): UserAccount = withContext(dispatchers.io) {
        val sapisid = AuthCryptoUtils.extractSapisid(cookies) ?: return@withContext UserAccount.GUEST
        val jsonMediaType = "application/json; charset=utf-8".toMediaType()

        // 1. Try YouTube Music Innertube account_menu
        try {
            val ytMusicAuthHash = AuthCryptoUtils.generateSapisidHash(sapisid, "https://music.youtube.com")
            val musicPayload = buildJsonObject {
                putJsonObject("context") {
                    putJsonObject("client") {
                        put("clientName", "WEB_REMIX")
                        put("clientVersion", "1.20261011.16.00")
                        put("hl", "en")
                        put("gl", "IN")
                    }
                }
            }.toString()

            val musicReq = Request.Builder()
                .url("https://music.youtube.com/youtubei/v1/account/account_menu?key=AIzaSyC9XL3ZjWddXya6X74dJoCTL-WEYFDNX30&prettyPrint=false")
                .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/128.0.0.0 Safari/537.36")
                .header("Referer", "https://music.youtube.com/")
                .header("Origin", "https://music.youtube.com")
                .header("X-Origin", "https://music.youtube.com")
                .header("X-YouTube-Client-Name", "67")
                .header("X-YouTube-Client-Version", "1.20261011.16.00")
                .header("X-Goog-AuthUser", "0")
                .header("Cookie", cookies)
                .header("Authorization", ytMusicAuthHash)
                .post(musicPayload.toRequestBody(jsonMediaType))
                .build()

            val response = okHttpClient.newCall(musicReq).execute()
            if (response.isSuccessful) {
                val body = response.body?.string()
                if (!body.isNullOrBlank()) {
                    val parsed = parseUserProfileFromElement(json.parseToJsonElement(body))
                    if (parsed != null && parsed.isLoggedIn) {
                        LofiQLogger.i(LofiQLogger.Category.PLAYBACK, "[ACCOUNT][YOUTUBE] Profile request completed status=200 profileFound=true")
                        return@withContext parsed
                    }
                }
            } else {
                LofiQLogger.w(LofiQLogger.Category.PLAYBACK, "[ACCOUNT][YOUTUBE] Profile request status=${response.code}")
            }
        } catch (e: Exception) {
            LofiQLogger.w(LofiQLogger.Category.PLAYBACK, "[ACCOUNT][YOUTUBE] fetchUserProfile music account_menu error: ${e.message}")
        }

        // 2. Try YouTube standard web account_menu with proper YouTube origin
        try {
            val ytAuthHash = AuthCryptoUtils.generateSapisidHash(sapisid, "https://www.youtube.com")
            val ytPayload = buildJsonObject {
                putJsonObject("context") {
                    putJsonObject("client") {
                        put("clientName", "WEB")
                        put("clientVersion", "2.20251013.03.00")
                        put("hl", "en")
                        put("gl", "IN")
                    }
                }
            }.toString()

            val ytReq = Request.Builder()
                .url("https://www.youtube.com/youtubei/v1/account/account_menu?key=AIzaSyAO_FJ2SlqU8Q4STEHLGCilw_Y9_11qcW8&prettyPrint=false")
                .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/128.0.0.0 Safari/537.36")
                .header("Referer", "https://www.youtube.com/")
                .header("Origin", "https://www.youtube.com")
                .header("X-Origin", "https://www.youtube.com")
                .header("X-YouTube-Client-Name", "1")
                .header("X-YouTube-Client-Version", "2.20251013.03.00")
                .header("X-Goog-AuthUser", "0")
                .header("Cookie", cookies)
                .header("Authorization", ytAuthHash)
                .post(ytPayload.toRequestBody(jsonMediaType))
                .build()

            val response = okHttpClient.newCall(ytReq).execute()
            if (response.isSuccessful) {
                val body = response.body?.string()
                if (!body.isNullOrBlank()) {
                    val parsed = parseUserProfileFromElement(json.parseToJsonElement(body))
                    if (parsed != null && parsed.isLoggedIn) {
                        return@withContext parsed
                    }
                }
            }
        } catch (e: Exception) {
            LofiQLogger.w(LofiQLogger.Category.PLAYBACK, "fetchUserProfile youtube account_menu error: ${e.message}")
        }

        // 3. Fallback: query browse endpoint for FEmusic_library_landing
        try {
            val ytMusicAuthHash = AuthCryptoUtils.generateSapisidHash(sapisid, "https://music.youtube.com")
            val browsePayload = buildJsonObject {
                putJsonObject("context") {
                    putJsonObject("client") {
                        put("clientName", "WEB_REMIX")
                        put("clientVersion", "1.20261011.16.00")
                        put("hl", "en")
                        put("gl", "IN")
                    }
                }
                put("browseId", "FEmusic_library_landing")
            }.toString()

            val browseRequest = Request.Builder()
                .url("https://music.youtube.com/youtubei/v1/browse?key=AIzaSyC9XL3ZjWddXya6X74dJoCTL-WEYFDNX30&prettyPrint=false")
                .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/128.0.0.0 Safari/537.36")
                .header("Referer", "https://music.youtube.com/")
                .header("Origin", "https://music.youtube.com")
                .header("X-Origin", "https://music.youtube.com")
                .header("X-YouTube-Client-Name", "67")
                .header("X-YouTube-Client-Version", "1.20261011.16.00")
                .header("X-Goog-AuthUser", "0")
                .header("Cookie", cookies)
                .header("Authorization", ytMusicAuthHash)
                .post(browsePayload.toRequestBody(jsonMediaType))
                .build()

            val browseResp = okHttpClient.newCall(browseRequest).execute()
            if (browseResp.isSuccessful) {
                val body = browseResp.body?.string()
                if (!body.isNullOrBlank()) {
                    val parsed = parseUserProfileFromElement(json.parseToJsonElement(body))
                    if (parsed != null && parsed.isLoggedIn) {
                        return@withContext parsed
                    }
                }
            }
        } catch (e: Exception) {
            LofiQLogger.w(LofiQLogger.Category.PLAYBACK, "fetchUserProfile browse fallback error: ${e.message}")
        }

        // 4. Fallback: Parse HTML from music.youtube.com directly
        try {
            val htmlReq = Request.Builder()
                .url("https://music.youtube.com/")
                .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/128.0.0.0 Safari/537.36")
                .header("Cookie", cookies)
                .get()
                .build()

            val htmlResp = okHttpClient.newCall(htmlReq).execute()
            if (htmlResp.isSuccessful) {
                val html = htmlResp.body?.string().orEmpty()
                val parsed = parseUserProfileFromHtml(html)
                if (parsed != null && parsed.isLoggedIn) {
                    return@withContext parsed
                }
            }
        } catch (e: Exception) {
            LofiQLogger.w(LofiQLogger.Category.PLAYBACK, "fetchUserProfile html fallback error: ${e.message}")
        }

        UserAccount.GUEST
    }

    private fun parseUserProfileFromHtml(html: String): UserAccount? {
        try {
            val pattern = java.util.regex.Pattern.compile("""(?:window\["ytInitialData"\]|var ytInitialData|ytInitialData)\s*=\s*(\{.+?\});""", java.util.regex.Pattern.DOTALL)
            val matcher = pattern.matcher(html)
            if (matcher.find()) {
                val jsonStr = matcher.group(1)
                if (!jsonStr.isNullOrBlank()) {
                    val element = json.parseToJsonElement(jsonStr)
                    val parsed = parseUserProfileFromElement(element)
                    if (parsed != null) return parsed
                }
            }

            val avatarPattern = java.util.regex.Pattern.compile("""https://lh3\.googleusercontent\.com/[a-zA-Z0-9_\-=]+""")
            val avatarMatcher = avatarPattern.matcher(html)
            val avatarUrl = if (avatarMatcher.find()) avatarMatcher.group(0) else null

            val namePattern = java.util.regex.Pattern.compile(""""USER_NAME":\s*"([^"]+)"""")
            val nameMatcher = namePattern.matcher(html)
            val userName = if (nameMatcher.find()) nameMatcher.group(1) else null

            if (!userName.isNullOrBlank() || !avatarUrl.isNullOrBlank()) {
                return UserAccount(
                    name = userName ?: "YouTube Music User",
                    email = null,
                    avatarUrl = avatarUrl,
                    channelId = null,
                    isLoggedIn = true
                )
            }
        } catch (_: Exception) {}
        return null
    }

    fun parseUserProfileFromElement(element: JsonElement): UserAccount? {
        var foundName: String? = null
        var foundEmail: String? = null
        var foundAvatar: String? = null
        var foundHandle: String? = null
        var foundChannelId: String? = null

        fun traverse(el: JsonElement) {
            when (el) {
                is JsonObject -> {
                    if (el.containsKey("activeAccountHeaderRenderer")) {
                        val header = el["activeAccountHeaderRenderer"]?.jsonObject
                        if (header != null) {
                            val nameRuns = header["accountName"]?.jsonObject?.get("runs")?.jsonArray
                            val name = nameRuns?.firstOrNull()?.jsonObject?.get("text")?.jsonPrimitive?.contentOrNull
                                ?: header["accountName"]?.jsonObject?.get("simpleText")?.jsonPrimitive?.contentOrNull

                            val emailRuns = header["email"]?.jsonObject?.get("runs")?.jsonArray
                            val email = emailRuns?.firstOrNull()?.jsonObject?.get("text")?.jsonPrimitive?.contentOrNull
                                ?: header["email"]?.jsonObject?.get("simpleText")?.jsonPrimitive?.contentOrNull

                            val handleRuns = header["channelHandle"]?.jsonObject?.get("runs")?.jsonArray
                            val handle = handleRuns?.firstOrNull()?.jsonObject?.get("text")?.jsonPrimitive?.contentOrNull
                                ?: header["channelHandle"]?.jsonObject?.get("simpleText")?.jsonPrimitive?.contentOrNull

                            val thumbs = (header["accountPhoto"]?.jsonObject ?: header["avatar"]?.jsonObject)
                                ?.get("thumbnails")?.jsonArray
                            val avatar = thumbs?.lastOrNull()?.jsonObject?.get("url")?.jsonPrimitive?.contentOrNull

                            val channelBrowseId = header["serviceEndpoint"]?.jsonObject
                                ?.get("browseEndpoint")?.jsonObject?.get("browseId")?.jsonPrimitive?.contentOrNull
                                ?: header["navigationEndpoint"]?.jsonObject
                                    ?.get("browseEndpoint")?.jsonObject?.get("browseId")?.jsonPrimitive?.contentOrNull
                                ?: header["endpoint"]?.jsonObject
                                    ?.get("browseEndpoint")?.jsonObject?.get("browseId")?.jsonPrimitive?.contentOrNull

                            val highResAvatar = if (avatar?.contains("googleusercontent.com") == true || avatar?.contains("ggpht.com") == true) {
                                avatar.replace(Regex("""=s\d+.*"""), "=s512").replace(Regex("""=w\d+-h\d+.*"""), "=w512-h512")
                            } else avatar

                            if (!name.isNullOrBlank()) foundName = name
                            if (!email.isNullOrBlank()) foundEmail = email
                            if (!handle.isNullOrBlank()) foundHandle = handle
                            if (!avatar.isNullOrBlank()) foundAvatar = highResAvatar
                            if (!channelBrowseId.isNullOrBlank()) foundChannelId = channelBrowseId
                        }
                    }

                    if (el.containsKey("googleAccountHeaderRenderer")) {
                        val header = el["googleAccountHeaderRenderer"]?.jsonObject
                        if (header != null) {
                            val name = header["name"]?.jsonObject?.get("simpleText")?.jsonPrimitive?.contentOrNull
                                ?: header["name"]?.jsonObject?.get("runs")?.jsonArray?.firstOrNull()?.jsonObject?.get("text")?.jsonPrimitive?.contentOrNull
                            val email = header["email"]?.jsonObject?.get("simpleText")?.jsonPrimitive?.contentOrNull
                                ?: header["email"]?.jsonObject?.get("runs")?.jsonArray?.firstOrNull()?.jsonObject?.get("text")?.jsonPrimitive?.contentOrNull
                            val thumbs = header["avatar"]?.jsonObject?.get("thumbnails")?.jsonArray
                            val avatar = thumbs?.lastOrNull()?.jsonObject?.get("url")?.jsonPrimitive?.contentOrNull

                            if (!name.isNullOrBlank() && foundName == null) foundName = name
                            if (!email.isNullOrBlank() && foundEmail == null) foundEmail = email
                            if (!avatar.isNullOrBlank() && foundAvatar == null) foundAvatar = avatar
                        }
                    }

                    if (el.containsKey("musicAccountButtonRenderer")) {
                        val btn = el["musicAccountButtonRenderer"]?.jsonObject
                        if (btn != null) {
                            val thumbs = btn["avatar"]?.jsonObject?.get("thumbnails")?.jsonArray
                                ?: btn["accountPhoto"]?.jsonObject?.get("thumbnails")?.jsonArray
                            val avatar = thumbs?.lastOrNull()?.jsonObject?.get("url")?.jsonPrimitive?.contentOrNull
                            if (!avatar.isNullOrBlank() && foundAvatar == null) foundAvatar = avatar

                            val label = btn["accessibility"]?.jsonObject?.get("accessibilityData")?.jsonObject?.get("label")?.jsonPrimitive?.contentOrNull
                            if (!label.isNullOrBlank()) {
                                if (label.contains("(") && label.contains(")")) {
                                    val emailPart = label.substringAfter("(").substringBefore(")").trim()
                                    val namePart = label.substringBefore("(").replace("Google Account:", "").replace("Account information for", "").trim()
                                    if (namePart.isNotBlank() && foundName == null) foundName = namePart
                                    if (emailPart.isNotBlank() && foundEmail == null) foundEmail = emailPart
                                } else if (label.contains("for ")) {
                                    val namePart = label.substringAfter("for ").trim()
                                    if (namePart.isNotBlank() && foundName == null) foundName = namePart
                                } else if (label.contains("Google Account:")) {
                                    val namePart = label.substringAfter("Google Account:").trim()
                                    if (namePart.isNotBlank() && foundName == null) foundName = namePart
                                }
                            }
                        }
                    }

                    if (el.containsKey("accountItemRenderer")) {
                        val item = el["accountItemRenderer"]?.jsonObject
                        if (item != null) {
                            val name = item["accountName"]?.jsonObject?.get("runs")?.jsonArray?.firstOrNull()?.jsonObject?.get("text")?.jsonPrimitive?.contentOrNull
                                ?: item["accountName"]?.jsonObject?.get("simpleText")?.jsonPrimitive?.contentOrNull
                            val email = item["accountEmail"]?.jsonObject?.get("runs")?.jsonArray?.firstOrNull()?.jsonObject?.get("text")?.jsonPrimitive?.contentOrNull
                                ?: item["accountEmail"]?.jsonObject?.get("simpleText")?.jsonPrimitive?.contentOrNull
                            val thumbs = item["accountPhoto"]?.jsonObject?.get("thumbnails")?.jsonArray
                            val avatar = thumbs?.lastOrNull()?.jsonObject?.get("url")?.jsonPrimitive?.contentOrNull

                            val channelBrowseId = item["serviceEndpoint"]?.jsonObject
                                ?.get("browseEndpoint")?.jsonObject?.get("browseId")?.jsonPrimitive?.contentOrNull

                            if (!name.isNullOrBlank() && foundName == null) foundName = name
                            if (!email.isNullOrBlank() && foundEmail == null) foundEmail = email
                            if (!avatar.isNullOrBlank() && foundAvatar == null) foundAvatar = avatar
                            if (!channelBrowseId.isNullOrBlank() && foundChannelId == null) foundChannelId = channelBrowseId
                        }
                    }

                    for ((_, v) in el) {
                        traverse(v)
                    }
                }
                is JsonArray -> {
                    for (item in el) {
                        traverse(item)
                    }
                }
                else -> {}
            }
        }

        traverse(element)

        return if (foundName != null || foundAvatar != null || foundEmail != null) {
            UserAccount(
                name = foundName ?: foundEmail?.substringBefore("@") ?: "YouTube Music User",
                email = foundEmail ?: foundHandle,
                avatarUrl = foundAvatar,
                channelId = foundChannelId ?: foundHandle,
                isLoggedIn = true
            )
        } else {
            null
        }
    }

    suspend fun signOut() = withContext(dispatchers.io) {
        sessionGeneration.incrementAndGet()
        inMemoryCookies = null
        sensitiveMetadataFlow.value = SensitiveAccountMetadata()
        secureCredentialStore.clearAllForNamespace(
            listOf(SECURE_KEY_YTM_COOKIES, SECURE_KEY_YTM_EMAIL, SECURE_KEY_YTM_CHANNEL_ID)
        )
        dataStore.edit { prefs ->
            prefs.remove(PreferencesKeys.COOKIES)
            prefs.remove(PreferencesKeys.USER_NAME)
            prefs.remove(PreferencesKeys.USER_EMAIL)
            prefs.remove(PreferencesKeys.USER_AVATAR)
            prefs.remove(PreferencesKeys.USER_CHANNEL_ID)
            prefs[PreferencesKeys.IS_LOGGED_IN] = false
        }
        withContext(dispatchers.main) {
            // Clear ONLY Google / YouTube cookies so Spotify's WebView session remains independent
            runCatching {
                val cm = CookieManager.getInstance()
                val ytDomains = listOf(
                    "https://music.youtube.com" to ".youtube.com",
                    "https://www.youtube.com" to ".youtube.com",
                    "https://youtube.com" to ".youtube.com",
                    "https://accounts.google.com" to ".google.com"
                )
                for ((url, cookieDomain) in ytDomains) {
                    val names = cm.getCookie(url)?.split(";")
                        ?.map { it.substringBefore("=").trim() }
                        ?.filter { it.isNotBlank() }
                        .orEmpty()
                    for (name in names) {
                        val expired = "$name=; Max-Age=0; Expires=Thu, 01 Jan 1970 00:00:00 GMT; Path=/"
                        cm.setCookie(url, expired)
                        cm.setCookie(url, "$expired; Domain=$cookieDomain")
                    }
                }
                cm.flush()
            }
        }
        LofiQLogger.i(LofiQLogger.Category.PLAYBACK, "YouTube Music session disconnected and encrypted credentials cleared")
    }
}
