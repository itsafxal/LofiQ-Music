package com.lofiq.core.update

import android.app.NotificationManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.lofiq.core.common.LofiQLogger

/**
 * Handles notification actions (e.g. "Later" dismissal) to defer update reminders
 * for 24 hours without repeatedly notifying the user.
 */
class UpdateNotificationReceiver : BroadcastReceiver() {

    companion object {
        const val ACTION_DISMISS = "com.lofiq.action.UPDATE_DISMISS"
        const val EXTRA_VERSION = "extra_version"
        const val EXTRA_VERSION_CODE = "extra_version_code"
    }

    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action == ACTION_DISMISS) {
            val rawVersion = intent.getStringExtra(EXTRA_VERSION)?.trim().orEmpty()
            val version = rawVersion.take(32).filter { it.isLetterOrDigit() || it == '.' || it == '-' }
            if (version.isBlank()) return
            val versionCode = intent.getIntExtra(EXTRA_VERSION_CODE, -1)
            LofiQLogger.d(LofiQLogger.Category.APP, "User deferred update notification for version: $version (code=$versionCode)")

            val prefs = context.getSharedPreferences("lofiq_update_prefs", Context.MODE_PRIVATE)
            prefs.edit().apply {
                putString("last_notified_version", version)
                if (versionCode > 0) {
                    putInt("last_notified_version_code", versionCode)
                }
                putLong("last_notified_timestamp", System.currentTimeMillis())
                apply()
            }

            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
            nm?.cancel(AppUpdateManager.UPDATE_NOTIFICATION_ID)
        }
    }
}
