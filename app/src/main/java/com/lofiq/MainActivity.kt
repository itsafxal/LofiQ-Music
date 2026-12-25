 package com.lofiq

import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.view.View
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.fillMaxSize
import androidx.core.content.ContextCompat
import androidx.media3.common.util.UnstableApi
import com.lofiq.playback.engine.PlaybackEngine
import com.lofiq.playback.service.LofiQMediaSessionService
import com.lofiq.ui.navigation.MainScreen
import com.lofiq.ui.performance.enforceHighRefreshRate
import com.lofiq.ui.performance.resolvePerformanceRefreshRate
import com.lofiq.ui.performance.supportedPerformanceRefreshRates
import com.lofiq.ui.theme.LofiQTheme
import com.lofiq.core.common.LofiQLogger
import dagger.hilt.android.AndroidEntryPoint
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import javax.inject.Inject

@UnstableApi
@AndroidEntryPoint
class MainActivity : ComponentActivity() {

    @Inject
    lateinit var playbackEngine: PlaybackEngine

    @Inject
    lateinit var sleepTimerManager: com.lofiq.playback.timer.SleepTimerManager

    @Inject
    lateinit var downloadManager: com.lofiq.data.download.TrackDownloadManager

    @Inject
    lateinit var libraryRepository: com.lofiq.data.repository.LibraryRepository

    @Inject
    lateinit var musicRepository: com.lofiq.data.repository.MusicRepository

    @Inject
    lateinit var appUpdateManager: com.lofiq.core.update.AppUpdateManager

    @Inject
    lateinit var homeFeedCacheManager: com.lofiq.data.repository.HomeFeedCacheManager

    @Inject
    lateinit var listenTogetherManager: com.lofiq.feature.sync.ListenTogetherManager

    @Inject
    lateinit var spotifyImportHelper: com.lofiq.data.spotify.SpotifyImportHelper

    @Inject
    lateinit var appIconManager: com.lofiq.core.common.AppIconManager

    @Inject
    lateinit var networkQualityMonitor: com.lofiq.core.common.NetworkQualityMonitor

    @Inject
    lateinit var secureCredentialStore: com.lofiq.core.security.SecureCredentialStore

    @Inject
    lateinit var databaseHealthTracker: com.lofiq.core.database.safety.DatabaseHealthTracker

    @Inject
    lateinit var databaseRecoveryManager: com.lofiq.core.database.safety.DatabaseRecoveryManager

    @Inject
    lateinit var audioPipelineMonitor: com.lofiq.playback.engine.AudioPipelineMonitor

    @Inject
    lateinit var festiveThemeManager: com.lofiq.core.theme.FestiveThemeManager

    private var pendingUpdatePrompt by mutableStateOf(false)
    private var autoStartDownload by mutableStateOf(false)

    private val notificationPermissionLauncher = registerForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.RequestPermission()
    ) { isGranted ->
        if (isGranted) {
            lifecycleScope.launch(Dispatchers.IO) {
                runCatching { appUpdateManager.checkForUpdateAndNotify(applicationContext) }
                runCatching { festiveThemeManager.notifyCurrentWishIfEligible() }
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        setTheme(R.style.Theme_LofiQ)
        window.setBackgroundDrawableResource(android.R.color.black)
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        handleUpdateIntent(intent)

        // Pre-warm caches, migrate legacy credentials, ensure launcher alias validity, schedule updates, and silent auth
        lifecycleScope.launch(Dispatchers.IO) {
            runCatching {
                com.lofiq.core.fcm.LofiQFirebaseMessagingService.migrateLegacyFcmToken(
                    applicationContext,
                    secureCredentialStore
                )
            }
            runCatching { appIconManager.ensureValidLauncherAlias() }
            runCatching { homeFeedCacheManager.loadFromDisk() }
            runCatching { downloadManager.ensureLofiQDirectoryExists() }
            runCatching {
                val authResult = listenTogetherManager.ensureFirebaseAuth()
                if (authResult.isSuccess) {
                    LofiQLogger.i(
                        LofiQLogger.Category.APP,
                        "Startup silent Firebase auth verified"
                    )
                } else {
                    LofiQLogger.w(LofiQLogger.Category.APP, "Startup silent Firebase auth deferred: ${authResult.exceptionOrNull()?.message}")
                }
            }
        }

        // Enforce peak display refresh rate (90Hz / 120Hz / 144Hz) with stable frame pacing
        window.enforceHighRefreshRate(this)

        setContent {
            LofiQTheme {
                MainScreen(
                    playbackEngine = playbackEngine,
                    sleepTimerManager = sleepTimerManager,
                    downloadManager = downloadManager,
                    libraryRepository = libraryRepository,
                    musicRepository = musicRepository,
                    syncManager = listenTogetherManager,
                    appUpdateManager = appUpdateManager,
                    spotifyImportHelper = spotifyImportHelper,
                    databaseHealthTracker = databaseHealthTracker,
                    databaseRecoveryManager = databaseRecoveryManager,
                    festiveThemeManager = festiveThemeManager,
                    pendingUpdatePrompt = pendingUpdatePrompt,
                    autoStartDownload = autoStartDownload,
                    onClearUpdateIntent = {
                        pendingUpdatePrompt = false
                        autoStartDownload = false
                    },
                    modifier = androidx.compose.ui.Modifier.fillMaxSize()
                )
            }
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(this, android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
                window.decorView.post {
                    runCatching {
                        if (!isFinishing && !isDestroyed) {
                            notificationPermissionLauncher.launch(android.Manifest.permission.POST_NOTIFICATIONS)
                        }
                    }
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        window.enforceHighRefreshRate(this)
        if (::networkQualityMonitor.isInitialized) {
            networkQualityMonitor.refreshConnectivityState()
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        window.enforceHighRefreshRate(this)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleUpdateIntent(intent)
    }

    private fun handleUpdateIntent(intent: Intent?) {
        if (intent?.getBooleanExtra(com.lofiq.core.update.AppUpdateManager.EXTRA_SHOW_UPDATE, false) == true) {
            pendingUpdatePrompt = true
            if (intent.getBooleanExtra(com.lofiq.core.update.AppUpdateManager.EXTRA_START_DOWNLOAD, false)) {
                autoStartDownload = true
            }
        }
    }

    override fun onKeyDown(keyCode: Int, event: android.view.KeyEvent?): Boolean {
        return when (keyCode) {
            android.view.KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE,
            android.view.KeyEvent.KEYCODE_HEADSETHOOK -> {
                playbackEngine.togglePlayPause()
                true
            }
            android.view.KeyEvent.KEYCODE_MEDIA_PLAY -> {
                playbackEngine.play()
                true
            }
            android.view.KeyEvent.KEYCODE_MEDIA_PAUSE -> {
                playbackEngine.pause()
                true
            }
            android.view.KeyEvent.KEYCODE_MEDIA_NEXT,
            android.view.KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> {
                playbackEngine.next()
                true
            }
            android.view.KeyEvent.KEYCODE_MEDIA_PREVIOUS,
            android.view.KeyEvent.KEYCODE_MEDIA_REWIND -> {
                playbackEngine.previous()
                true
            }
            else -> super.onKeyDown(keyCode, event)
        }
    }

    override fun onDestroy() {
        if (isFinishing) {
            val syncState = listenTogetherManager.syncState.value
            if (syncState is com.lofiq.feature.sync.ListenTogetherState.Connected && !syncState.isHost) {
                com.lofiq.core.common.LofiQLogger.i(
                    com.lofiq.core.common.LofiQLogger.Category.PLAYBACK,
                    "[ACTIVITY] onDestroy while joiner connected -> leaving room"
                )
                listenTogetherManager.leaveRoom()
            }
        }
        super.onDestroy()
    }


}
