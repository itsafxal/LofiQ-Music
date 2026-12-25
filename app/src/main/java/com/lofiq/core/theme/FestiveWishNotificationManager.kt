package com.lofiq.core.theme

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.BitmapFactory
import android.os.Build
import androidx.compose.ui.graphics.toArgb
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.lofiq.MainActivity
import com.lofiq.R
import com.lofiq.core.common.LofiQLogger
import com.lofiq.core.datastore.LofiQPreferences
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Posts once-per-event holiday & New Year wish notifications (e.g. "Happy New Year 2027! ✨",
 * "Merry Christmas! ❄️", Eid, Onam, Diwali) without duplicating notifications on repeated
 * app launches or background checks.
 */
@Singleton
class FestiveWishNotificationManager @Inject constructor(
    @ApplicationContext private val context: Context,
    private val preferences: LofiQPreferences
) {
    private val notifyMutex = Mutex()
    private val prefs by lazy {
        context.getSharedPreferences(PREFS_FESTIVE_WISHES, Context.MODE_PRIVATE)
    }

    companion object {
        const val CHANNEL_ID = "lofiq_festive_wishes"
        private const val PREFS_FESTIVE_WISHES = "lofiq_festive_wish_notifications"
        private const val KEY_NOTIFIED_PREFIX = "notified_event_"
        private const val REQUEST_CODE_OPEN_WISH = 6201

        fun createNotificationChannel(context: Context) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val channel = NotificationChannel(
                    CHANNEL_ID,
                    "Festive Wishes & Greetings",
                    NotificationManager.IMPORTANCE_HIGH
                ).apply {
                    description = "Seasonal greetings such as New Year and festival wishes from LofiQ Music"
                    setShowBadge(true)
                    enableVibration(true)
                    lockscreenVisibility = android.app.Notification.VISIBILITY_PUBLIC
                    enableLights(true)
                }
                val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
                nm?.createNotificationChannel(channel)
            }
        }

        internal fun computeNotificationId(eventId: String): Int {
            val offset = (eventId.hashCode() and 0x7FFFFFFF) % 800
            return 6200 + offset
        }
    }

    suspend fun notifyIfEligible(state: FestiveThemeState): Boolean = notifyMutex.withLock {
        if (!state.isActive || !state.shouldSendWishNotification) return@withLock false
        if (state.eventId.isBlank() || state.wishNotificationTitle.isBlank()) return@withLock false

        val userOptedIn = runCatching { preferences.festiveThemeEnabled.first() }.getOrDefault(true)
        if (!userOptedIn) return@withLock false

        val notifiedKey = "$KEY_NOTIFIED_PREFIX${state.eventId}"
        if (runCatching { prefs.getBoolean(notifiedKey, false) }.getOrDefault(false)) {
            return@withLock false
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(
                    context,
                    android.Manifest.permission.POST_NOTIFICATIONS
                ) != PackageManager.PERMISSION_GRANTED
            ) {
                return@withLock false
            }
        }

        createNotificationChannel(context)
        val notificationManager = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
            ?: return@withLock false

        val launchIntent = (context.packageManager.getLaunchIntentForPackage(context.packageName)
            ?: Intent(context, MainActivity::class.java)).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val contentIntent = PendingIntent.getActivity(
            context,
            REQUEST_CODE_OPEN_WISH,
            launchIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val largeIcon = runCatching {
            BitmapFactory.decodeResource(context.resources, R.drawable.app_logo_transparent)
        }.getOrNull()

        val bodyText = state.wishNotificationBody.ifBlank {
            state.subtitle.ifBlank { "Celebrate with curated music on LofiQ Music." }
        }

        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_widget_music_note)
            .apply {
                if (largeIcon != null) setLargeIcon(largeIcon)
            }
            .setSubText("LofiQ Wishes")
            .setContentTitle(state.wishNotificationTitle)
            .setContentText(bodyText)
            .setStyle(NotificationCompat.BigTextStyle().bigText(bodyText))
            .setContentIntent(contentIntent)
            .setAutoCancel(true)
            .setOnlyAlertOnce(true)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setColor(state.primaryColor.toArgb())
            .build()

        return runCatching {
            notificationManager.notify(computeNotificationId(state.eventId), notification)
            prefs.edit().putBoolean(notifiedKey, true).apply()
            LofiQLogger.i(
                LofiQLogger.Category.APP,
                "Posted festive wish notification for eventId=${state.eventId} title='${state.wishNotificationTitle}'"
            )
            true
        }.getOrElse { err ->
            LofiQLogger.w(LofiQLogger.Category.APP, "Failed posting festive wish notification: ${err.message}")
            false
        }
    }
}
