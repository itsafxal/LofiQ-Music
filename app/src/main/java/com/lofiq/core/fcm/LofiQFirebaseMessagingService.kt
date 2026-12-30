package com.lofiq.core.fcm

import android.content.Context
import com.google.firebase.messaging.FirebaseMessaging
import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage
import com.lofiq.core.common.LofiQLogger
import com.lofiq.core.security.SecureCredentialStore
import com.lofiq.core.update.AppUpdateManager
import com.lofiq.data.repository.HomeFeedCacheManager
import com.lofiq.data.sync.BackgroundSyncWorker
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Event-Driven Remote Data & Update Invalidation Service (FCM).
 *
 * Persists FCM registration tokens encrypted via [SecureCredentialStore] without leaving
 * plaintext tokens in SharedPreferences or device backups.
 */
class LofiQFirebaseMessagingService : FirebaseMessagingService() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @EntryPoint
    @InstallIn(SingletonComponent::class)
    interface FcmEntryPoint {
        fun homeFeedCacheManager(): HomeFeedCacheManager
        fun appUpdateManager(): AppUpdateManager
        fun secureCredentialStore(): SecureCredentialStore
        fun festiveThemeManager(): com.lofiq.core.theme.FestiveThemeManager
    }

    private fun getEntryPoint(): FcmEntryPoint {
        return EntryPointAccessors.fromApplication(
            applicationContext,
            FcmEntryPoint::class.java
        )
    }

    override fun onNewToken(token: String) {
        super.onNewToken(token)
        LofiQLogger.i(LofiQLogger.Category.APP, "FCM registration token refreshed")
        subscribeToDefaultTopics()
        serviceScope.launch {
            runCatching {
                val store = getEntryPoint().secureCredentialStore()
                store.putSecret(SECURE_KEY_FCM_TOKEN, token)
                // Remove any legacy plaintext token only after encrypted write succeeds
                val prefs = getSharedPreferences(PREFS_FCM, Context.MODE_PRIVATE)
                prefs.edit()
                    .remove(KEY_FCM_TOKEN)
                    .putLong(KEY_FCM_TIMESTAMP, System.currentTimeMillis())
                    .apply()
            }.onFailure {
                // Fail closed: do not write plaintext fallback token
                LofiQLogger.w(LofiQLogger.Category.APP, "Failed encrypting refreshed FCM token")
            }
        }
    }

    override fun onMessageReceived(remoteMessage: RemoteMessage) {
        super.onMessageReceived(remoteMessage)

        val data = remoteMessage.data
        if (data.isEmpty()) {
            LofiQLogger.d(LofiQLogger.Category.APP, "FCM received empty data payload")
            return
        }

        val action = data["action"] ?: data["type"] ?: ""
        LofiQLogger.i(LofiQLogger.Category.APP, "FCM invalidation event received: action=$action")

        serviceScope.launch {
            try {
                val entryPoint = getEntryPoint()
                migrateLegacyFcmToken(applicationContext, entryPoint.secureCredentialStore())

                when (action.lowercase()) {
                    "catalog_updated", "shelf_invalidation" -> {
                        val shelfId = data["shelf_id"]
                        if (!shelfId.isNullOrBlank()) {
                            entryPoint.homeFeedCacheManager().invalidateShelf(shelfId)
                            LofiQLogger.i(LofiQLogger.Category.CACHE, "FCM invalidated shelf: $shelfId")
                        } else {
                            entryPoint.homeFeedCacheManager().clearAllCaches()
                            LofiQLogger.i(LofiQLogger.Category.CACHE, "FCM invalidated all shelves")
                        }
                        BackgroundSyncWorker.triggerOneTimeSync(applicationContext)
                    }

                    "new_release" -> {
                        entryPoint.homeFeedCacheManager().invalidateShelf("new_releases")
                        BackgroundSyncWorker.triggerOneTimeSync(applicationContext)
                    }

                    "app_update" -> {
                        val targetPlatform = data["platform"]?.trim()?.lowercase().orEmpty()
                        val matchesPlatform = when (targetPlatform) {
                            "tv", "android_tv" -> com.lofiq.BuildConfig.IS_TV_FLAVOR
                            "android", "mobile" -> !com.lofiq.BuildConfig.IS_TV_FLAVOR
                            else -> true
                        }
                        if (!matchesPlatform) {
                            LofiQLogger.d(LofiQLogger.Category.APP, "Ignoring app_update push for other platform=$targetPlatform")
                        } else {
                            val expectedCode = data["version_code"]?.toIntOrNull() ?: -1
                            val firstCheck = entryPoint.appUpdateManager().checkForUpdateAndNotify(applicationContext)
                            val info = firstCheck.getOrNull()
                            if (expectedCode > 0 && (info == null || !info.hasUpdate)) {
                                // Allow brief edge-CDN propagation window if push arrived seconds after deploy
                                delay(2_500L)
                                entryPoint.appUpdateManager().checkForUpdateAndNotify(applicationContext)
                            }
                        }
                    }

                    "refresh_theme", "festive_theme", "festive_wish" -> {
                        val state = entryPoint.festiveThemeManager().fetchAndActivate(force = true)
                        if (state.isActive) {
                            entryPoint.festiveThemeManager().notifyCurrentWishIfEligible()
                        }
                    }

                    else -> {
                        if (data.containsKey("version_code") || data.containsKey("version_name")) {
                            entryPoint.appUpdateManager().checkForUpdateAndNotify(applicationContext)
                        } else {
                            LofiQLogger.d(LofiQLogger.Category.APP, "FCM received unhandled action: $action")
                        }
                    }
                }
            } catch (e: Exception) {
                LofiQLogger.w(LofiQLogger.Category.APP, "Error processing FCM message: ${e.message}")
            }
        }
    }

    override fun onDestroy() {
        serviceScope.cancel()
        super.onDestroy()
    }

    companion object {
        private const val PREFS_FCM = "lofiq_fcm_prefs"
        private const val KEY_FCM_TOKEN = "fcm_token"
        private const val KEY_FCM_TIMESTAMP = "fcm_timestamp"
        internal const val SECURE_KEY_FCM_TOKEN = "fcm_registration_token"

        fun subscribeToDefaultTopics() {
            runCatching {
                val messaging = FirebaseMessaging.getInstance()
                val updateTopic = if (com.lofiq.BuildConfig.IS_TV_FLAVOR) {
                    messaging.unsubscribeFromTopic(AppUpdateManager.TOPIC_UPDATES)
                    AppUpdateManager.TOPIC_TV_UPDATES
                } else {
                    messaging.unsubscribeFromTopic(AppUpdateManager.TOPIC_TV_UPDATES)
                    AppUpdateManager.TOPIC_UPDATES
                }
                messaging.subscribeToTopic(updateTopic)
                messaging.subscribeToTopic(AppUpdateManager.TOPIC_ALL)
                LofiQLogger.i(LofiQLogger.Category.APP, "Subscribed to FCM topics ($updateTopic, ${AppUpdateManager.TOPIC_ALL})")
            }.onFailure { e ->
                LofiQLogger.w(LofiQLogger.Category.APP, "Deferred FCM topic subscription: ${e.message}")
            }
        }

        suspend fun migrateLegacyFcmToken(
            context: Context,
            secureCredentialStore: SecureCredentialStore
        ): Boolean {
            val prefs = context.getSharedPreferences(PREFS_FCM, Context.MODE_PRIVATE)
            return secureCredentialStore.migrateLegacySecret(
                migrationId = "fcm_token_v1",
                keyName = SECURE_KEY_FCM_TOKEN,
                legacyReader = { prefs.getString(KEY_FCM_TOKEN, null) },
                legacyRemover = { prefs.edit().remove(KEY_FCM_TOKEN).apply() }
            )
        }

        suspend fun getSavedToken(context: Context): String? {
            return runCatching {
                val entryPoint = EntryPointAccessors.fromApplication(
                    context.applicationContext,
                    FcmEntryPoint::class.java
                )
                migrateLegacyFcmToken(context, entryPoint.secureCredentialStore())
                entryPoint.secureCredentialStore().getSecret(SECURE_KEY_FCM_TOKEN)
            }.getOrNull()
        }
    }
}
