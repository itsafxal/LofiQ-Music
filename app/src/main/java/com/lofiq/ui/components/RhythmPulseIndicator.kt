package com.lofiq.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.lofiq.core.model.PlaybackIntent
import com.lofiq.playback.engine.PlaybackEngine
import com.lofiq.ui.components.glass.GlassPreset
import com.lofiq.ui.components.glass.GlassSurface
import com.lofiq.ui.theme.AccentWhite
import com.lofiq.ui.theme.LocalPerformanceModeEnabled
import com.lofiq.ui.theme.LocalReducedMotionEnabled
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlin.math.PI
import kotlin.math.sin

const val RHYTHM_PULSE_DEBOUNCE_MS = 350L
const val RHYTHM_PULSE_IDLE_RESTORE_MS = 2_000L
internal const val BUFFERING_BLUR_RADIUS_DP = 12f

enum class BufferingPresentationPhase {
    IDLE,
    WAITING_INITIAL_THRESHOLD,
    SHOWING_CENTERED,
    HIDDEN_INTERACTING,
    COUNTDOWN_IDLE_RESTORE
}

data class BufferingPresentationState(
    val phase: BufferingPresentationPhase = BufferingPresentationPhase.IDLE,
    val showMiniPlayerLoading: Boolean = false,
    val showCenteredPulse: Boolean = false,
    val activeTrackKey: String? = null,
    val activeGeneration: Long = 0L
)

/**
 * Lightweight hook allowing Search typing or Full Player / Sheet interactions to notify
 * the single root [BufferingOverlayController] cleanly without duplicating timers.
 */
val LocalBufferingInteractionReporter = staticCompositionLocalOf<(String) -> Unit> { {} }

/**
 * Single authoritative coordinator managing:
 * - 350ms initial threshold before revealing buffering UI (avoids fast-start flashes)
 * - Continuous MiniPlayer loading state across interaction suppression
 * - Immediate hiding & blur removal when user interacts (touch/drag/scroll/fling/typing/nav)
 * - Cancellable 2-second continuous inactivity countdown to restore centered Rhythm Pulse
 *   if and only if the same song/generation is still genuinely buffering
 * - Immediate cleanup on playback ready, pause, offline, error, song switch, or backgrounding
 */
class BufferingOverlayController(
    private val scope: CoroutineScope,
    private val initialDebounceMs: Long = RHYTHM_PULSE_DEBOUNCE_MS,
    private val idleRestoreDelayMs: Long = RHYTHM_PULSE_IDLE_RESTORE_MS
) {
    private val _state = MutableStateFlow(BufferingPresentationState())
    val state: StateFlow<BufferingPresentationState> = _state.asStateFlow()

    private var currentTrackKey: String? = null
    private var currentGeneration: Long = 0L
    private var isActivelyBuffering: Boolean = false
    private var isForegroundActive: Boolean = true

    private var activeContinuousSources = mutableSetOf<String>()
    private var suppressedByInteraction: Boolean = false
    private var thresholdPassedForEpisode: Boolean = false
    private var interactionToken: Long = 0L

    private var initialDebounceJob: Job? = null
    private var idleRestoreJob: Job? = null

    fun onPlaybackSignal(
        isBuffering: Boolean,
        trackKey: String?,
        generation: Long
    ) {
        val songOrGenChanged = trackKey != currentTrackKey || generation != currentGeneration
        if (songOrGenChanged) {
            cancelTimers()
            currentTrackKey = trackKey
            currentGeneration = generation
            suppressedByInteraction = false
            thresholdPassedForEpisode = false
            interactionToken++
            // Clear stale pointer flags across hard selection switches only if not actively held
            activeContinuousSources.remove("scroll_fling")
            activeContinuousSources.remove("nav_transition")
        }

        isActivelyBuffering = isBuffering

        if (!isBuffering || trackKey == null || !isForegroundActive) {
            cancelTimers()
            suppressedByInteraction = false
            thresholdPassedForEpisode = false
            interactionToken++
            emitIdleState()
            return
        }

        if (songOrGenChanged || (!thresholdPassedForEpisode && initialDebounceJob?.isActive != true)) {
            startInitialThresholdTimer(expectedTrack = trackKey, expectedGen = generation)
        } else if (thresholdPassedForEpisode) {
            publishCurrentBufferingPhase()
        }
    }

    fun onForegroundChanged(isForeground: Boolean) {
        isForegroundActive = isForeground
        if (!isForeground) {
            cancelTimers()
            activeContinuousSources.clear()
            suppressedByInteraction = false
            thresholdPassedForEpisode = false
            interactionToken++
            emitIdleState()
        } else if (isActivelyBuffering && currentTrackKey != null) {
            startInitialThresholdTimer(expectedTrack = currentTrackKey!!, expectedGen = currentGeneration)
        }
    }

    /**
     * Marks an ongoing continuous interaction (e.g., active pointer press/drag, active fling).
     * While any continuous source is active, the centered overlay remains hidden and the
     * 2-second restoration countdown will NOT run until every continuous source finishes.
     */
    fun onContinuousInteractionStarted(source: String) {
        activeContinuousSources.add(source)
        suppressOverlayNow()
    }

    fun onContinuousInteractionEnded(source: String) {
        val removed = activeContinuousSources.remove(source)
        if (removed && activeContinuousSources.isEmpty() && isActivelyBuffering && isForegroundActive) {
            if (suppressedByInteraction) {
                scheduleIdleRestoration()
            } else {
                publishCurrentBufferingPhase()
            }
        }
    }

    /**
     * Reports a discrete interaction tick (e.g., scroll delta, Search typing keystroke, sheet toggle,
     * route transition, swipe). Immediately hides the centered overlay and restarts the 2-second
     * inactivity countdown unless a continuous hold/drag is currently open.
     */
    fun onTransientInteraction(@Suppress("UNUSED_PARAMETER") reason: String = "interaction") {
        suppressOverlayNow()
        if (activeContinuousSources.isEmpty() && isActivelyBuffering && isForegroundActive) {
            scheduleIdleRestoration()
        }
    }

    fun dispose() {
        cancelTimers()
        activeContinuousSources.clear()
    }

    private fun suppressOverlayNow() {
        interactionToken++
        idleRestoreJob?.cancel()
        idleRestoreJob = null
        if (!isActivelyBuffering) return
        suppressedByInteraction = true
        _state.value = BufferingPresentationState(
            phase = BufferingPresentationPhase.HIDDEN_INTERACTING,
            showMiniPlayerLoading = thresholdPassedForEpisode,
            showCenteredPulse = false,
            activeTrackKey = currentTrackKey,
            activeGeneration = currentGeneration
        )
    }

    private fun startInitialThresholdTimer(expectedTrack: String, expectedGen: Long) {
        initialDebounceJob?.cancel()
        _state.value = BufferingPresentationState(
            phase = if (suppressedByInteraction) {
                BufferingPresentationPhase.HIDDEN_INTERACTING
            } else {
                BufferingPresentationPhase.WAITING_INITIAL_THRESHOLD
            },
            showMiniPlayerLoading = false,
            showCenteredPulse = false,
            activeTrackKey = expectedTrack,
            activeGeneration = expectedGen
        )
        initialDebounceJob = scope.launch {
            delay(initialDebounceMs)
            if (!isActivelyBuffering || !isForegroundActive ||
                currentTrackKey != expectedTrack || currentGeneration != expectedGen
            ) {
                return@launch
            }
            thresholdPassedForEpisode = true
            publishCurrentBufferingPhase()
        }
    }

    private fun scheduleIdleRestoration() {
        idleRestoreJob?.cancel()
        val expectedTrack = currentTrackKey ?: return
        val expectedGen = currentGeneration
        val expectedToken = interactionToken
        if (!isActivelyBuffering || !isForegroundActive || activeContinuousSources.isNotEmpty()) {
            return
        }

        _state.value = BufferingPresentationState(
            phase = BufferingPresentationPhase.COUNTDOWN_IDLE_RESTORE,
            showMiniPlayerLoading = thresholdPassedForEpisode,
            showCenteredPulse = false,
            activeTrackKey = expectedTrack,
            activeGeneration = expectedGen
        )

        idleRestoreJob = scope.launch {
            delay(idleRestoreDelayMs)
            if (!isActivelyBuffering ||
                !isForegroundActive ||
                activeContinuousSources.isNotEmpty() ||
                currentTrackKey != expectedTrack ||
                currentGeneration != expectedGen ||
                interactionToken != expectedToken
            ) {
                return@launch
            }
            suppressedByInteraction = false
            thresholdPassedForEpisode = true
            _state.value = BufferingPresentationState(
                phase = BufferingPresentationPhase.SHOWING_CENTERED,
                showMiniPlayerLoading = true,
                showCenteredPulse = true,
                activeTrackKey = expectedTrack,
                activeGeneration = expectedGen
            )
        }
    }

    private fun publishCurrentBufferingPhase() {
        val track = currentTrackKey
        if (!isActivelyBuffering || track == null || !isForegroundActive) {
            emitIdleState()
            return
        }
        val continuousActive = activeContinuousSources.isNotEmpty()
        val countdownActive = idleRestoreJob?.isActive == true
        val showCentered = thresholdPassedForEpisode && !suppressedByInteraction && !continuousActive
        val phase = when {
            showCentered -> BufferingPresentationPhase.SHOWING_CENTERED
            continuousActive -> BufferingPresentationPhase.HIDDEN_INTERACTING
            countdownActive -> BufferingPresentationPhase.COUNTDOWN_IDLE_RESTORE
            suppressedByInteraction -> BufferingPresentationPhase.HIDDEN_INTERACTING
            else -> BufferingPresentationPhase.WAITING_INITIAL_THRESHOLD
        }
        _state.value = BufferingPresentationState(
            phase = phase,
            showMiniPlayerLoading = thresholdPassedForEpisode,
            showCenteredPulse = showCentered,
            activeTrackKey = track,
            activeGeneration = currentGeneration
        )
    }

    private fun emitIdleState() {
        _state.value = BufferingPresentationState(
            phase = BufferingPresentationPhase.IDLE,
            showMiniPlayerLoading = false,
            showCenteredPulse = false,
            activeTrackKey = currentTrackKey,
            activeGeneration = currentGeneration
        )
    }

    private fun cancelTimers() {
        initialDebounceJob?.cancel()
        initialDebounceJob = null
        idleRestoreJob?.cancel()
        idleRestoreJob = null
    }
}

internal data class RhythmPulseDimensions(
    val pulseAreaDp: Dp,
    val orbSizeDp: Dp,
    val iconSizeDp: Dp
)

/**
 * Pure JVM-testable responsive sizing helper matching the final LofiQ Rhythm Pulse spec:
 * 48-56dp centered music-note icon inside a 110-130dp total circular pulse area.
 */
internal fun computeRhythmPulseDimensions(smallestScreenWidthDp: Int): RhythmPulseDimensions = when {
    smallestScreenWidthDp < 360 -> RhythmPulseDimensions(
        pulseAreaDp = 114.dp,
        orbSizeDp = 70.dp,
        iconSizeDp = 48.dp
    )
    smallestScreenWidthDp >= 600 -> RhythmPulseDimensions(
        pulseAreaDp = 130.dp,
        orbSizeDp = 82.dp,
        iconSizeDp = 56.dp
    )
    else -> RhythmPulseDimensions(
        pulseAreaDp = 124.dp,
        orbSizeDp = 76.dp,
        iconSizeDp = 52.dp
    )
}

/**
 * Pure JVM-testable helper returning target RenderEffect blur radius for buffering backdrops.
 */
internal fun computeBufferingBlurTargetDp(
    isBuffering: Boolean,
    supportsRenderEffectBlur: Boolean,
    reduceMotion: Boolean
): Dp = if (isBuffering && supportsRenderEffectBlur && !reduceMotion) {
    BUFFERING_BLUR_RADIUS_DP.dp
} else {
    0.dp
}

/**
 * Pure JVM-testable helper determining whether playback buffering UI is eligible to activate.
 */
internal fun isPlaybackActivelyBuffering(
    isPlayerBuffering: Boolean,
    playbackIntent: PlaybackIntent,
    isWaitingForNetwork: Boolean,
    hasPlaybackError: Boolean = false
): Boolean = isPlayerBuffering &&
    playbackIntent == PlaybackIntent.PLAY &&
    !isWaitingForNetwork &&
    !hasPlaybackError

/**
 * Pure helper returning (radiusFraction, alpha) for an expanding concentric pulse wave.
 */
internal fun computePulseWaveGeometry(phase: Float): Pair<Float, Float> {
    val clamped = phase.coerceIn(0f, 1f)
    val radiusFraction = 0.44f + (clamped * 0.56f)
    val alpha = (1f - clamped) * (1f - clamped) * 0.65f
    return radiusFraction to alpha
}

/**
 * Shared debounced buffering collector keyed per `(trackKey, playbackSessionGeneration)` so:
 * - MiniPlayer loading stays active continuously even when centered Rhythm Pulse hides during scroll
 * - Fast startups (< [delayMs]) never flash loading UI
 * - Selecting another song immediately invalidates prior buffering state and restarts for the latest generation
 * - Pause, error, waiting-for-network, or playback readiness clears immediately
 * - Does not observe high-frequency `playerState` position ticks
 */
@Composable
fun rememberDebouncedPlaybackBuffering(
    playbackEngine: PlaybackEngine,
    delayMs: Long = RHYTHM_PULSE_DEBOUNCE_MS
): Boolean {
    val isBuffering by playbackEngine.isBufferingFlow.collectAsStateWithLifecycle()
    val trackKey by playbackEngine.currentTrackIdFlow.collectAsStateWithLifecycle()
    val sessionGeneration by playbackEngine.playbackSessionGeneration.collectAsStateWithLifecycle()
    var visible by remember(trackKey, sessionGeneration) { mutableStateOf(false) }

    LaunchedEffect(isBuffering, trackKey, sessionGeneration) {
        if (isBuffering) {
            delay(delayMs)
            visible = true
        } else {
            visible = false
        }
    }
    return visible
}

/**
 * Authoritative global LofiQ Rhythm Pulse buffering indicator rendered cleanly at screen center.
 *
 * Displays a luminous 48-56dp music-note Liquid Glass core with three softly expanding and fading
 * circular pulse rings and gentle breathing/floating motion inside a 114-130dp circular footprint.
 *
 * Uses brisk exit when suppressed by user interaction, never displays visible loading text,
 * never intercepts user gestures, and stops all animation ticks immediately when hidden.
 */
@Composable
fun RhythmPulseIndicator(
    visible: Boolean,
    accentColor: Color = AccentWhite,
    floatingLevelA: Boolean = true,
    modifier: Modifier = Modifier
) {
    AnimatedVisibility(
        visible = visible,
        enter = fadeIn(tween(240)) + scaleIn(initialScale = 0.88f, animationSpec = tween(240)),
        exit = fadeOut(tween(140)) + scaleOut(targetScale = 0.92f, animationSpec = tween(140)),
        modifier = modifier
    ) {
        RhythmPulseContent(
            accentColor = accentColor,
            floatingLevelA = floatingLevelA
        )
    }
}

@Composable
private fun RhythmPulseContent(
    accentColor: Color,
    floatingLevelA: Boolean
) {
    val isPerfMode = LocalPerformanceModeEnabled.current
    val isReducedMotion = LocalReducedMotionEnabled.current
    val reduceMotion = isPerfMode || isReducedMotion
    val smallestWidthDp = LocalConfiguration.current.smallestScreenWidthDp
    val dims = remember(smallestWidthDp) { computeRhythmPulseDimensions(smallestWidthDp) }

    val animPhaseState: androidx.compose.runtime.State<Float>?
    val animBreathingState: androidx.compose.runtime.State<Float>?
    if (reduceMotion) {
        animPhaseState = null
        animBreathingState = null
    } else {
        val transition = rememberInfiniteTransition(label = "lofiqRhythmPulse")
        animPhaseState = transition.animateFloat(
            initialValue = 0f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 1_650, easing = LinearEasing),
                repeatMode = RepeatMode.Restart
            ),
            label = "rhythmPulseRingPhase"
        )
        animBreathingState = transition.animateFloat(
            initialValue = 0f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 1_900, easing = LinearEasing),
                repeatMode = RepeatMode.Restart
            ),
            label = "rhythmPulseBreathing"
        )
    }

    val effectiveAccent = if (accentColor.alpha < 0.2f) AccentWhite else accentColor
    val haloColors = remember(effectiveAccent) {
        listOf(
            effectiveAccent.copy(alpha = 0.26f),
            effectiveAccent.copy(alpha = 0.08f),
            Color.Transparent
        )
    }

    Box(
        modifier = Modifier
            .size(dims.pulseAreaDp)
            .semantics {
                contentDescription = "Buffering audio"
            },
        contentAlignment = Alignment.Center
    ) {
        // Read ring phase strictly inside Canvas draw phase -> 0 Compose recompositions per frame
        Canvas(modifier = Modifier.fillMaxSize()) {
            val maxRadius = size.minDimension / 2f

            // Soft circular radial ambient halo keeping contrast clean without any square box or dark card
            drawCircle(
                brush = Brush.radialGradient(
                    colors = haloColors,
                    radius = maxRadius
                ),
                radius = maxRadius
            )

            if (!reduceMotion && animPhaseState != null) {
                val pulsePhase = animPhaseState.value
                val strokeBase = 2.2.dp.toPx()

                val (r1Frac, a1) = computePulseWaveGeometry(pulsePhase)
                drawCircle(
                    color = effectiveAccent.copy(alpha = a1),
                    radius = maxRadius * r1Frac,
                    style = Stroke(width = strokeBase)
                )

                val (r2Frac, a2) = computePulseWaveGeometry((pulsePhase + 0.33f) % 1f)
                drawCircle(
                    color = AccentWhite.copy(alpha = a2 * 0.78f),
                    radius = maxRadius * r2Frac,
                    style = Stroke(width = strokeBase * 0.85f)
                )

                val (r3Frac, a3) = computePulseWaveGeometry((pulsePhase + 0.66f) % 1f)
                drawCircle(
                    color = effectiveAccent.copy(alpha = a3 * 0.70f),
                    radius = maxRadius * r3Frac,
                    style = Stroke(width = strokeBase * 0.72f)
                )
            } else {
                drawCircle(
                    color = effectiveAccent.copy(alpha = 0.32f),
                    radius = maxRadius * 0.76f,
                    style = Stroke(width = 1.6.dp.toPx())
                )
            }
        }

        GlassSurface(
            preset = if (floatingLevelA) GlassPreset.FLOATING else GlassPreset.DARK,
            shape = CircleShape,
            borderAlpha = 0.42f,
            hasGlow = true,
            glowColor = effectiveAccent,
            modifier = Modifier
                .size(dims.orbSizeDp)
                .graphicsLayer {
                    if (!reduceMotion && animBreathingState != null) {
                        val wave = sin(animBreathingState.value * 2f * PI.toFloat())
                        val s = 1.0f + (wave * 0.045f)
                        scaleX = s
                        scaleY = s
                        translationY = wave * 2.dp.toPx()
                    }
                }
        ) {
            Box(
                modifier = Modifier.fillMaxSize(),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Rounded.MusicNote,
                    contentDescription = null,
                    tint = AccentWhite,
                    modifier = Modifier.size(dims.iconSizeDp)
                )
            }
        }
    }
}
