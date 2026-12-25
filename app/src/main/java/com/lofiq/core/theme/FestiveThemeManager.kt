package com.lofiq.core.theme

import android.content.Context
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.graphics.Color
import com.google.firebase.FirebaseApp
import com.google.firebase.remoteconfig.FirebaseRemoteConfig
import com.google.firebase.remoteconfig.remoteConfigSettings
import com.lofiq.BuildConfig
import com.lofiq.core.common.DispatcherProvider
import com.lofiq.core.common.LofiQLogger
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.time.LocalDate
import java.time.MonthDay
import javax.inject.Inject
import javax.inject.Singleton

enum class FestivePreset {
    NONE,
    CHRISTMAS,
    NEW_YEAR,
    EID,
    ONAM,
    DIWALI,
    VALENTINES,
    CUSTOM;

    companion object {
        fun fromRaw(raw: String?): FestivePreset {
            return when (raw?.trim()?.lowercase()) {
                "christmas", "xmas" -> CHRISTMAS
                "new_year", "newyear", "new year" -> NEW_YEAR
                "eid", "eid_mubarak", "ramadan" -> EID
                "onam" -> ONAM
                "diwali", "deepavali" -> DIWALI
                "valentines", "valentine" -> VALENTINES
                "custom", "special", "anniversary" -> CUSTOM
                else -> NONE
            }
        }
    }
}

enum class FestiveParticleEffect {
    NONE,
    SNOW,
    SPARKLES,
    CRESCENT_STARS,
    PETALS,
    DIYA_GLOW;

    companion object {
        fun fromRaw(raw: String?, fallback: FestiveParticleEffect): FestiveParticleEffect {
            return when (raw?.trim()?.lowercase()) {
                "none", "off" -> NONE
                "snow", "snowfall" -> SNOW
                "sparkles", "fireworks", "stars" -> SPARKLES
                "crescent", "crescent_stars", "moon" -> CRESCENT_STARS
                "petals", "flowers", "pookalam" -> PETALS
                "diya", "diya_glow", "embers", "lights" -> DIYA_GLOW
                else -> fallback
            }
        }
    }
}

enum class FestiveLogoOrnament {
    NONE,
    SANTA_HAT,
    CROWN,
    CRESCENT,
    POOKALAM,
    DIYA,
    HEART;

    companion object {
        fun fromRaw(raw: String?, fallback: FestiveLogoOrnament): FestiveLogoOrnament {
            return when (raw?.trim()?.lowercase()) {
                "none", "off" -> NONE
                "santa", "santa_hat", "hat" -> SANTA_HAT
                "crown", "party", "spark" -> CROWN
                "crescent", "moon" -> CRESCENT
                "pookalam", "flower" -> POOKALAM
                "diya", "lamp" -> DIYA
                "heart" -> HEART
                else -> fallback
            }
        }
    }
}

@Serializable
data class RemoteFestivePayload(
    val enabled: Boolean = true,
    val id: String = "",
    val preset: String = "",
    val title: String = "",
    val subtitle: String = "",
    val badgeLabel: String = "",
    val startDate: String = "",
    val endDate: String = "",
    val primaryColorHex: String = "",
    val secondaryColorHex: String = "",
    val effect: String = "",
    val logoOrnament: String = "",
    val showGreetingBanner: Boolean? = null,
    val sendNotification: Boolean? = null,
    val notificationTitle: String = "",
    val notificationBody: String = ""
)

@Immutable
data class FestiveThemeState(
    val isActive: Boolean = false,
    val eventId: String = "",
    val preset: FestivePreset = FestivePreset.NONE,
    val title: String = "",
    val subtitle: String = "",
    val badgeLabel: String = "",
    val primaryColor: Color = Color.White,
    val secondaryColor: Color = Color.White,
    val effect: FestiveParticleEffect = FestiveParticleEffect.NONE,
    val logoOrnament: FestiveLogoOrnament = FestiveLogoOrnament.NONE,
    val showGreetingBanner: Boolean = false,
    val shouldSendWishNotification: Boolean = false,
    val wishNotificationTitle: String = "",
    val wishNotificationBody: String = ""
) {
    companion object {
        val NONE = FestiveThemeState()
    }
}

val LocalFestiveTheme = compositionLocalOf { FestiveThemeState.NONE }

/**
 * Zero-cost seasonal & festive theme controller backed exclusively by Firebase Remote Config
 * and built-in calendar rules (zero Firestore reads/writes and zero CDN/website requests).
 *
 * Keeps LofiQ's Black Liquid Glass untouched outside active holiday windows and automatically
 * expires back to the monochrome baseline once an event ends.
 */
@Singleton
class FestiveThemeManager @Inject constructor(
    @ApplicationContext private val context: Context,
    private val json: Json,
    private val dispatchers: DispatcherProvider,
    private val wishNotificationManager: FestiveWishNotificationManager? = null
) {
    private val managerScope = CoroutineScope(SupervisorJob() + dispatchers.io)
    private val fetchMutex = Mutex()
    private val prefs by lazy {
        context.getSharedPreferences(PREFS_FESTIVE_RC_CACHE, Context.MODE_PRIVATE)
    }

    @Volatile
    private var lastFetchAttemptMs: Long = 0L

    private val _themeState = MutableStateFlow(loadCachedOrDefaultState())
    val themeState: StateFlow<FestiveThemeState> = _themeState.asStateFlow()

    companion object {
        const val RC_KEY_ENABLED = "festive_theme_enabled"
        const val RC_KEY_JSON = "festive_theme_json"
        private const val PREFS_FESTIVE_RC_CACHE = "lofiq_festive_rc_cache"
        private const val CACHE_KEY_ENABLED = "cached_enabled"
        private const val CACHE_KEY_JSON = "cached_json"
        private const val RELEASE_MIN_FETCH_INTERVAL_SEC = 3_600L
        private const val DEBUG_MIN_FETCH_INTERVAL_SEC = 60L
        private const val RESUME_RECHECK_COOLDOWN_MS = 15 * 60 * 1000L
    }

    private fun loadCachedOrDefaultState(): FestiveThemeState {
        val cachedEnabled = runCatching { prefs.getBoolean(CACHE_KEY_ENABLED, true) }.getOrDefault(true)
        val cachedJson = runCatching { prefs.getString(CACHE_KEY_JSON, "") }.getOrNull().orEmpty()
        return resolveFestiveThemeState(
            remoteMasterEnabled = cachedEnabled,
            remoteJson = cachedJson,
            json = json
        )
    }

    fun initialize() {
        managerScope.launch {
            notifyIfEligible(_themeState.value)
        }
        refreshFromRemote(force = false)
    }

    fun reevaluateDateOnly() {
        val currentEnabled = runCatching { prefs.getBoolean(CACHE_KEY_ENABLED, true) }.getOrDefault(true)
        val currentJson = runCatching { prefs.getString(CACHE_KEY_JSON, "") }.getOrNull().orEmpty()
        val resolved = resolveFestiveThemeState(currentEnabled, currentJson, json = json)
        _themeState.value = resolved
    }

    fun refreshOnForegroundResume() {
        reevaluateDateOnly()
        managerScope.launch {
            notifyIfEligible(_themeState.value)
        }
        val now = System.currentTimeMillis()
        if (now - lastFetchAttemptMs >= RESUME_RECHECK_COOLDOWN_MS) {
            refreshFromRemote(force = false)
        }
    }

    suspend fun notifyCurrentWishIfEligible(): Boolean {
        reevaluateDateOnly()
        return notifyIfEligible(_themeState.value)
    }

    private suspend fun notifyIfEligible(state: FestiveThemeState): Boolean {
        return wishNotificationManager?.notifyIfEligible(state) == true
    }

    fun refreshFromRemote(force: Boolean = false) {
        managerScope.launch {
            fetchAndActivate(force = force)
        }
    }

    suspend fun fetchAndActivate(force: Boolean = false): FestiveThemeState = withContext(dispatchers.io) {
        fetchMutex.withLock {
            lastFetchAttemptMs = System.currentTimeMillis()
            runCatching {
                if (FirebaseApp.getApps(context).isEmpty()) {
                    FirebaseApp.initializeApp(context)
                }
                val rc = FirebaseRemoteConfig.getInstance()
                val minIntervalSec = when {
                    force -> 0L
                    BuildConfig.DEBUG -> DEBUG_MIN_FETCH_INTERVAL_SEC
                    else -> RELEASE_MIN_FETCH_INTERVAL_SEC
                }
                val settings = remoteConfigSettings {
                    minimumFetchIntervalInSeconds = minIntervalSec
                }
                rc.setConfigSettingsAsync(settings)
                rc.setDefaultsAsync(
                    mapOf(
                        RC_KEY_ENABLED to true,
                        RC_KEY_JSON to ""
                    )
                )

                val activated = com.google.android.gms.tasks.Tasks.await(rc.fetchAndActivate())
                val remoteEnabled = rc.getBoolean(RC_KEY_ENABLED)
                val remoteJson = rc.getString(RC_KEY_JSON)

                prefs.edit()
                    .putBoolean(CACHE_KEY_ENABLED, remoteEnabled)
                    .putString(CACHE_KEY_JSON, remoteJson)
                    .apply()

                val resolved = resolveFestiveThemeState(
                    remoteMasterEnabled = remoteEnabled,
                    remoteJson = remoteJson,
                    json = json
                )
                _themeState.value = resolved
                notifyIfEligible(resolved)
                LofiQLogger.i(
                    LofiQLogger.Category.APP,
                    "Festive Remote Config synced (activated=$activated, enabled=$remoteEnabled, activePreset=${resolved.preset}, eventId=${resolved.eventId})"
                )
                return@withLock resolved
            }.onFailure { err ->
                LofiQLogger.d(
                    LofiQLogger.Category.APP,
                    "Festive Remote Config fetch deferred, using cached/date fallback: ${err.message}"
                )
            }

            val fallback = loadCachedOrDefaultState()
            _themeState.value = fallback
            fallback
        }
    }
}

internal fun resolveFestiveThemeState(
    remoteMasterEnabled: Boolean,
    remoteJson: String?,
    today: LocalDate = LocalDate.now(),
    json: Json = Json { ignoreUnknownKeys = true; isLenient = true }
): FestiveThemeState {
    if (!remoteMasterEnabled) {
        return FestiveThemeState.NONE
    }

    val trimmed = remoteJson?.trim().orEmpty()
    if (trimmed.isNotEmpty() && trimmed != "{}") {
        val payload = runCatching {
            json.decodeFromString(RemoteFestivePayload.serializer(), trimmed)
        }.getOrNull()

        if (payload != null) {
            if (!payload.enabled) {
                // Explicit global disable via JSON payload
                if (payload.startDate.isBlank() && payload.endDate.isBlank()) {
                    return FestiveThemeState.NONE
                }
            } else {
                val parsedPreset = FestivePreset.fromRaw(payload.preset)
                val hasDateWindow = payload.startDate.isNotBlank() || payload.endDate.isNotBlank()
                if (parsedPreset == FestivePreset.NONE && !hasDateWindow) {
                    // Explicit kill switch via preset = "none" with no date window
                    return FestiveThemeState.NONE
                }

                val matchesWindow = if (hasDateWindow) {
                    isDateWithinWindow(today, payload.startDate, payload.endDate)
                } else {
                    true
                }

                if (matchesWindow && parsedPreset != FestivePreset.NONE) {
                    return buildThemeForPreset(
                        preset = parsedPreset,
                        today = today,
                        override = payload
                    )
                }
            }
        }
    }

    // Built-in annual calendar fallback (activates automatically offline or before console override)
    if (isMonthDayWithinWindow(today, "12-24", "12-26")) {
        return buildThemeForPreset(FestivePreset.CHRISTMAS, today)
    }
    if (isMonthDayWithinWindow(today, "12-31", "01-02")) {
        return buildThemeForPreset(FestivePreset.NEW_YEAR, today)
    }

    return FestiveThemeState.NONE
}

internal fun buildThemeForPreset(
    preset: FestivePreset,
    today: LocalDate = LocalDate.now(),
    override: RemoteFestivePayload? = null
): FestiveThemeState {
    if (preset == FestivePreset.NONE) return FestiveThemeState.NONE

    val (defaultTitle, defaultSubtitle, defaultBadge, defaultPrimary, defaultSecondary, defaultEffect, defaultOrnament, defaultId, defaultWishTitle, defaultWishBody, defaultCalendarNotify) = when (preset) {
        FestivePreset.CHRISTMAS -> PresetDefaults(
            title = "Merry Christmas",
            subtitle = "Warm winter sounds & festive Liquid Glass cheer",
            badge = "Merry Christmas",
            primary = Color(0xFFD92B3A),
            secondary = Color(0xFF0E7C5B),
            effect = FestiveParticleEffect.SNOW,
            ornament = FestiveLogoOrnament.SANTA_HAT,
            defaultId = "christmas_${today.year}",
            wishTitle = "Merry Christmas! ❄️",
            wishBody = "Warm wishes & cozy Liquid Glass melodies from LofiQ Music. Tap to celebrate!",
            calendarNotify = isMonthDayWithinWindow(today, "12-25", "12-26")
        )
        FestivePreset.NEW_YEAR -> {
            val yearNum = if (today.monthValue == 12) today.year + 1 else today.year
            PresetDefaults(
                title = "Happy New Year $yearNum",
                subtitle = "Fresh rhythms & radiant beats for the year ahead",
                badge = "New Year $yearNum",
                primary = Color(0xFFF59E0B),
                secondary = Color(0xFFCBD5E1),
                effect = FestiveParticleEffect.SPARKLES,
                ornament = FestiveLogoOrnament.CROWN,
                defaultId = "new_year_$yearNum",
                wishTitle = "Happy New Year $yearNum! ✨",
                wishBody = "Wishing you a joyful, music-filled $yearNum from LofiQ Music. Tap to start your New Year vibe!",
                // Send automatic calendar wish when New Year arrives (Jan 1 - Jan 2), not early on Dec 31
                calendarNotify = isMonthDayWithinWindow(today, "01-01", "01-02")
            )
        }
        FestivePreset.EID -> PresetDefaults(
            title = "Eid Mubarak",
            subtitle = "Peaceful melodies & warm golden nights",
            badge = "Eid Mubarak",
            primary = Color(0xFF059669),
            secondary = Color(0xFFFBBF24),
            effect = FestiveParticleEffect.CRESCENT_STARS,
            ornament = FestiveLogoOrnament.CRESCENT,
            defaultId = "eid_${today.year}",
            wishTitle = "Eid Mubarak! 🌙",
            wishBody = "Peace, joy & serene melodies from LofiQ Music.",
            calendarNotify = true
        )
        FestivePreset.ONAM -> PresetDefaults(
            title = "Happy Onam",
            subtitle = "Golden harvest tunes & timeless Kerala melodies",
            badge = "Happy Onam",
            primary = Color(0xFFEAB308),
            secondary = Color(0xFF16A34A),
            effect = FestiveParticleEffect.PETALS,
            ornament = FestiveLogoOrnament.POOKALAM,
            defaultId = "onam_${today.year}",
            wishTitle = "Happy Onam! 🌼",
            wishBody = "Golden Onam wishes & timeless Kerala melodies on LofiQ Music.",
            calendarNotify = true
        )
        FestivePreset.DIWALI -> PresetDefaults(
            title = "Happy Diwali",
            subtitle = "Glowing lights, warmth & celebratory music",
            badge = "Happy Diwali",
            primary = Color(0xFFEA580C),
            secondary = Color(0xFFF59E0B),
            effect = FestiveParticleEffect.DIYA_GLOW,
            ornament = FestiveLogoOrnament.DIYA,
            defaultId = "diwali_${today.year}",
            wishTitle = "Happy Diwali! 🪔",
            wishBody = "May your festival of lights shine bright with great music on LofiQ.",
            calendarNotify = true
        )
        FestivePreset.VALENTINES -> PresetDefaults(
            title = "Love & Melodies",
            subtitle = "Handpicked romantic classics & acoustic warmth",
            badge = "Special",
            primary = Color(0xFFE11D48),
            secondary = Color(0xFFF472B6),
            effect = FestiveParticleEffect.SPARKLES,
            ornament = FestiveLogoOrnament.HEART,
            defaultId = "valentines_${today.year}",
            wishTitle = "Happy Valentine's Day ❤️",
            wishBody = "Romantic melodies & timeless love songs curated for you on LofiQ Music.",
            calendarNotify = true
        )
        FestivePreset.CUSTOM -> PresetDefaults(
            title = "Special Celebration",
            subtitle = "Curated festive vibes on LofiQ Music",
            badge = "Special",
            primary = Color(0xFFA855F7),
            secondary = Color(0xFF38BDF8),
            effect = FestiveParticleEffect.SPARKLES,
            ornament = FestiveLogoOrnament.CROWN,
            defaultId = "custom_${today.year}_${today.monthValue}_${today.dayOfMonth}",
            wishTitle = "Warm Wishes from LofiQ Music ✨",
            wishBody = "Celebrate today with specially curated beats on LofiQ Music.",
            calendarNotify = true
        )
        FestivePreset.NONE -> return FestiveThemeState.NONE
    }

    val resolvedTitle = override?.title?.trim()?.ifBlank { null } ?: defaultTitle
    val resolvedSubtitle = override?.subtitle?.trim()?.ifBlank { null } ?: defaultSubtitle
    val resolvedBadge = override?.badgeLabel?.trim()?.ifBlank { null } ?: defaultBadge
    val resolvedId = override?.id?.trim()?.ifBlank { null } ?: defaultId
    val resolvedPrimary = parseColorHex(override?.primaryColorHex) ?: defaultPrimary
    val resolvedSecondary = parseColorHex(override?.secondaryColorHex) ?: defaultSecondary
    val resolvedEffect = FestiveParticleEffect.fromRaw(override?.effect, defaultEffect)
    val resolvedOrnament = FestiveLogoOrnament.fromRaw(override?.logoOrnament, defaultOrnament)
    val showBanner = override?.showGreetingBanner ?: true
    val shouldNotify = override?.sendNotification ?: if (override != null) true else defaultCalendarNotify
    val resolvedWishTitle = override?.notificationTitle?.trim()?.ifBlank { null } ?: defaultWishTitle
    val resolvedWishBody = override?.notificationBody?.trim()?.ifBlank { null } ?: defaultWishBody

    return FestiveThemeState(
        isActive = true,
        eventId = resolvedId,
        preset = preset,
        title = resolvedTitle,
        subtitle = resolvedSubtitle,
        badgeLabel = resolvedBadge,
        primaryColor = resolvedPrimary,
        secondaryColor = resolvedSecondary,
        effect = resolvedEffect,
        logoOrnament = resolvedOrnament,
        showGreetingBanner = showBanner,
        shouldSendWishNotification = shouldNotify,
        wishNotificationTitle = resolvedWishTitle,
        wishNotificationBody = resolvedWishBody
    )
}

private data class PresetDefaults(
    val title: String,
    val subtitle: String,
    val badge: String,
    val primary: Color,
    val secondary: Color,
    val effect: FestiveParticleEffect,
    val ornament: FestiveLogoOrnament,
    val defaultId: String,
    val wishTitle: String,
    val wishBody: String,
    val calendarNotify: Boolean
)

private fun parseColorHex(raw: String?): Color? {
    val clean = raw?.trim()?.removePrefix("#").orEmpty()
    if (clean.length != 6 && clean.length != 8) return null
    val value = clean.toLongOrNull(16) ?: return null
    return if (clean.length == 6) {
        Color((0xFF000000L or value).toInt())
    } else {
        Color(value.toInt())
    }
}

internal fun isDateWithinWindow(
    today: LocalDate,
    startRaw: String,
    endRaw: String
): Boolean {
    val start = startRaw.trim()
    val end = endRaw.trim().ifBlank { start }

    // Full ISO-8601 date check (e.g. 2026-12-25)
    val startFull = runCatching { LocalDate.parse(start) }.getOrNull()
    val endFull = runCatching { LocalDate.parse(end) }.getOrNull()
    if (startFull != null && endFull != null) {
        return !today.isBefore(startFull) && !today.isAfter(endFull)
    }

    // Annual Month-Day check (e.g. 12-24 .. 12-26, or 12-31 .. 01-02)
    return isMonthDayWithinWindow(today, start, end)
}

internal fun isMonthDayWithinWindow(
    today: LocalDate,
    startMdRaw: String,
    endMdRaw: String
): Boolean {
    val startMd = parseMonthDay(startMdRaw) ?: return false
    val endMd = parseMonthDay(endMdRaw) ?: startMd
    val todayMd = MonthDay.of(today.monthValue, today.dayOfMonth)
    return if (!startMd.isAfter(endMd)) {
        !todayMd.isBefore(startMd) && !todayMd.isAfter(endMd)
    } else {
        // Year wrap-around window (e.g. 12-31 .. 01-02)
        !todayMd.isBefore(startMd) || !todayMd.isAfter(endMd)
    }
}

private fun parseMonthDay(raw: String): MonthDay? {
    val clean = raw.trim()
    val parts = clean.split("-")
    if (parts.size != 2) return null
    val month = parts[0].toIntOrNull() ?: return null
    val day = parts[1].toIntOrNull() ?: return null
    return runCatching { MonthDay.of(month, day) }.getOrNull()
}
