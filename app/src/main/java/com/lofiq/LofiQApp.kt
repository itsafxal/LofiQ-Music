package com.lofiq

import android.app.Activity
import android.app.Application
import android.content.ComponentCallbacks2
import android.os.Bundle
import coil.Coil
import coil.ImageLoader
import coil.ImageLoaderFactory
import coil.disk.DiskCache
import coil.memory.MemoryCache
import com.google.firebase.FirebaseApp
import com.google.firebase.appcheck.AppCheckProviderFactory
import com.google.firebase.appcheck.FirebaseAppCheck
import com.google.firebase.appcheck.playintegrity.PlayIntegrityAppCheckProviderFactory
import com.lofiq.core.common.DevicePerformanceManager
import com.lofiq.core.common.LocalAudioArtworkFetcher
import com.lofiq.core.common.LofiQLogger
import com.lofiq.core.update.AppUpdateManager
import dagger.hilt.android.HiltAndroidApp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import javax.inject.Inject

@HiltAndroidApp
class LofiQApp : Application(), ImageLoaderFactory {

    @Inject
    lateinit var appUpdateManager: AppUpdateManager

    @Inject
    lateinit var playbackEngine: com.lofiq.playback.engine.PlaybackEngine

    @Inject
    lateinit var libraryRepository: com.lofiq.data.repository.LibraryRepository

    @Inject
    lateinit var okHttpClient: dagger.Lazy<OkHttpClient>

    @Inject
    lateinit var resolutionCache: dagger.Lazy<com.lofiq.resolver.cache.ResolutionCache>

    @Inject
    lateinit var homeFeedCacheManager: dagger.Lazy<com.lofiq.data.repository.HomeFeedCacheManager>

    @Inject
    lateinit var festiveThemeManager: dagger.Lazy<com.lofiq.core.theme.FestiveThemeManager>

    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    companion object {
        @Volatile
        var isAppInForeground: Boolean = false
            private set

        private val _isForegroundFlow = kotlinx.coroutines.flow.MutableStateFlow(false)
        val isForegroundFlow: kotlinx.coroutines.flow.StateFlow<Boolean> = _isForegroundFlow.asStateFlow()
    }

    override fun onCreate() {
        super.onCreate()

        val defaultHandler = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            android.util.Log.e("CRASH_LOFIQ", "FATAL CRASH in thread ${thread.name}: ${throwable.message}", throwable)
            try {
                val prefs = getSharedPreferences("lofiq_crash_state", android.content.Context.MODE_PRIVATE)
                prefs.edit()
                    .putString("last_error", throwable.message ?: throwable.javaClass.simpleName)
                    .putString("last_stack_trace", android.util.Log.getStackTraceString(throwable))
                    .putLong("crash_timestamp", System.currentTimeMillis())
                    .commit()
            } catch (_: Throwable) {}
            defaultHandler?.uncaughtException(thread, throwable)
        }

        registerActivityLifecycleCallbacks(object : ActivityLifecycleCallbacks {
            private var startedActivities = 0
            private var isConfigurationChanging = false

            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {}
            override fun onActivityStarted(activity: Activity) {
                if (++startedActivities == 1 && !isConfigurationChanging) {
                    isAppInForeground = true
                    _isForegroundFlow.value = true
                }
            }
            override fun onActivityResumed(activity: Activity) {}
            override fun onActivityPaused(activity: Activity) {}
            override fun onActivityStopped(activity: Activity) {
                isConfigurationChanging = activity.isChangingConfigurations
                if (--startedActivities == 0 && !isConfigurationChanging) {
                    isAppInForeground = false
                    _isForegroundFlow.value = false
                    runCatching {
                        com.lofiq.data.sync.BackgroundSyncWorker.triggerOneTimeSync(this@LofiQApp)
                    }
                }
            }
            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) {}
            override fun onActivityDestroyed(activity: Activity) {}
        })

        // Pre-warm last-used Home screen snapshot + cached shelves immediately off main thread (<10ms)
        appScope.launch {
            runCatching { homeFeedCacheManager.get().prewarmLastHomeSnapshot() }
            runCatching { homeFeedCacheManager.get().loadFromDisk() }
        }

        // Initialize non-critical background components asynchronously to prevent blocking Application.onCreate()
        appScope.launch {
            // Initialize Firebase App Check with Play Integrity (Production) & Debug Provider (Development)
            runCatching {
                FirebaseApp.initializeApp(this@LofiQApp)
                val firebaseAppCheck = FirebaseAppCheck.getInstance()
                val providerFactory: AppCheckProviderFactory = if (BuildConfig.DEBUG) {
                    try {
                        val debugClass = Class.forName("com.google.firebase.appcheck.debug.DebugAppCheckProviderFactory")
                        val method = debugClass.getMethod("getInstance")
                        method.invoke(null) as AppCheckProviderFactory
                    } catch (_: Throwable) {
                        PlayIntegrityAppCheckProviderFactory.getInstance()
                    }
                } else {
                    PlayIntegrityAppCheckProviderFactory.getInstance()
                }
                firebaseAppCheck.installAppCheckProviderFactory(providerFactory)
                LofiQLogger.i(LofiQLogger.Category.APP, "Firebase App Check initialized successfully")
            }.onFailure { e ->
                LofiQLogger.w(LofiQLogger.Category.APP, "Firebase App Check initialization deferred: ${e.message}")
            }

            // Register Update notification channel early & subscribe to release/promo FCM topics
            runCatching {
                appUpdateManager.createUpdateNotificationChannel(this@LofiQApp)
                com.lofiq.core.fcm.LofiQFirebaseMessagingService.subscribeToDefaultTopics()
            }

            // Initialize Firebase Remote Config for seasonal/festive UI themes & wish notifications (0 Firestore reads, 0 Vercel hits)
            runCatching {
                com.lofiq.core.theme.FestiveWishNotificationManager.createNotificationChannel(this@LofiQApp)
                festiveThemeManager.get().initialize()
                com.lofiq.core.theme.FestiveWishWorker.schedulePeriodicWishCheck(this@LofiQApp)
                com.lofiq.core.theme.FestiveWishWorker.scheduleUpcomingHolidayWish(this@LofiQApp)
            }

            // Ensure background periodic update check is always active via WorkManager
            runCatching {
                appUpdateManager.schedulePeriodicUpdateCheck(this@LofiQApp)
            }

            // Ensure periodic live data & image prefetch is active in background (1-2MB data)
            runCatching {
                com.lofiq.data.sync.BackgroundSyncWorker.schedulePeriodicSync(this@LofiQApp)
            }

            // Initialize Home Screen Music Widgets (phones/tablets only; TVs do not host launcher widgets)
            if (!com.lofiq.ui.theme.isTelevisionDevice(this@LofiQApp)) {
                runCatching {
                    com.lofiq.widget.MusicWidgetManager.init(
                        context = this@LofiQApp,
                        playbackEngine = playbackEngine,
                        libraryRepository = libraryRepository
                    )
                }
            }

            // Pre-initialize shared OkHttpClient, DNS resolution & ResolutionCache RAM warm-up off main thread
            runCatching {
                okHttpClient.get()
                listOf(
                    "www.jiosaavn.com",
                    "aac.saavncdn.com",
                    "www.youtube.com",
                    "music.youtube.com",
                    "youtubei.googleapis.com"
                ).forEach { host ->
                    runCatching { java.net.InetAddress.getByName(host) }
                }
            }
            val prewarmLimit = if (DevicePerformanceManager.isLowRamDevice(this@LofiQApp)) 16 else 40
            runCatching {
                resolutionCache.get().prewarmMemoryFromDisk(limit = prewarmLimit)
            }
        }

        LofiQLogger.i(LofiQLogger.Category.APP, "LofiQ Application initialized")
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    override fun newImageLoader(): ImageLoader {
        val isLowRam = DevicePerformanceManager.isLowRamDevice(this)
        return ImageLoader.Builder(this)
            .okHttpClient { okHttpClient.get() }
            .fetcherDispatcher(Dispatchers.IO.limitedParallelism(if (isLowRam) 2 else 4))
            .decoderDispatcher(Dispatchers.IO.limitedParallelism(if (isLowRam) 1 else 2))
            .components {
                add(LocalAudioArtworkFetcher.Factory(this@LofiQApp))
            }
            .memoryCache {
                MemoryCache.Builder(this)
                    .maxSizePercent(if (isLowRam) 0.08 else 0.14)
                    .build()
            }
            .diskCache {
                DiskCache.Builder()
                    .directory(cacheDir.resolve("image_cache"))
                    .maxSizeBytes((if (isLowRam) 36L else 200L) * 1024 * 1024)
                    .build()
            }
            .allowHardware(true)
            .allowRgb565(isLowRam)
            .crossfade(false)
            .build()
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        runCatching {
            val cache = Coil.imageLoader(this).memoryCache ?: return
            if (level >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND ||
                level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW
            ) {
                cache.clear()
            } else {
                cache.trimMemory(level)
            }
        }
    }

    override fun onLowMemory() {
        super.onLowMemory()
        runCatching { Coil.imageLoader(this).memoryCache?.clear() }
    }
}
