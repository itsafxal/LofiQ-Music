package com.lofiq.feature.player

import androidx.compose.runtime.Immutable
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource

/**
 * Authoritative presentation state for [FullPlayerSheet] content modes.
 * Unifies Normal Player artwork, integrated immersive Queue, and integrated immersive Lyrics
 * without spawning separate opaque bottom sheets or duplicating playback state.
 */
enum class FullPlayerContentMode {
    NORMAL_PLAYER,
    QUEUE,
    LYRICS
}

@Immutable
data class FullPlayerPresentationState(
    val mode: FullPlayerContentMode = FullPlayerContentMode.NORMAL_PLAYER,
    val isExpanded: Boolean = false
) {
    val isOverlayContentActive: Boolean
        get() = mode != FullPlayerContentMode.NORMAL_PLAYER

    val shouldShowLowerControls: Boolean
        get() = mode == FullPlayerContentMode.NORMAL_PLAYER || !isExpanded

    fun toggleQueue(): FullPlayerPresentationState =
        if (mode == FullPlayerContentMode.QUEUE) {
            FullPlayerPresentationState(FullPlayerContentMode.NORMAL_PLAYER, isExpanded = false)
        } else {
            FullPlayerPresentationState(FullPlayerContentMode.QUEUE, isExpanded = false)
        }

    fun openQueue(): FullPlayerPresentationState =
        if (mode == FullPlayerContentMode.QUEUE) this
        else FullPlayerPresentationState(FullPlayerContentMode.QUEUE, isExpanded = false)

    fun toggleLyrics(): FullPlayerPresentationState =
        if (mode == FullPlayerContentMode.LYRICS) {
            FullPlayerPresentationState(FullPlayerContentMode.NORMAL_PLAYER, isExpanded = false)
        } else {
            FullPlayerPresentationState(FullPlayerContentMode.LYRICS, isExpanded = false)
        }

    fun openLyrics(): FullPlayerPresentationState =
        if (mode == FullPlayerContentMode.LYRICS) this
        else FullPlayerPresentationState(FullPlayerContentMode.LYRICS, isExpanded = false)

    fun expandContent(): FullPlayerPresentationState =
        if (mode == FullPlayerContentMode.NORMAL_PLAYER || isExpanded) this
        else copy(isExpanded = true)

    fun collapseToCompact(): FullPlayerPresentationState =
        if (mode == FullPlayerContentMode.NORMAL_PLAYER || !isExpanded) this
        else copy(isExpanded = false)

    fun toggleExpanded(): FullPlayerPresentationState =
        if (mode == FullPlayerContentMode.NORMAL_PLAYER) this
        else copy(isExpanded = !isExpanded)

    fun closeContent(): FullPlayerPresentationState =
        FullPlayerPresentationState(FullPlayerContentMode.NORMAL_PLAYER, isExpanded = false)
}

/**
 * Shared scroll-driven expansion & boundary collapse nested scroll coordinator.
 * Responds strictly to [NestedScrollSource.UserInput] so programmatic synchronized lyrics
 * scrolling never alters container expansion state, and disables tracking while dragging queue items.
 */
internal fun createImmersiveScrollConnection(
    isImmersiveMode: Boolean,
    isExpandedProvider: () -> Boolean,
    isAtTopBoundaryProvider: () -> Boolean,
    isInteractionBusyProvider: () -> Boolean = { false },
    expandThresholdPx: Float,
    collapseThresholdPx: Float,
    onExpand: () -> Unit,
    onCollapseToCompact: () -> Unit
): NestedScrollConnection {
    var upwardDeltaAccum = 0f
    var downwardBoundaryAccum = 0f

    return object : NestedScrollConnection {
        override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
            if (!isImmersiveMode || source != NestedScrollSource.UserInput || isInteractionBusyProvider()) {
                upwardDeltaAccum = 0f
                downwardBoundaryAccum = 0f
                return Offset.Zero
            }

            if (!isExpandedProvider() && available.y < 0f) {
                downwardBoundaryAccum = 0f
                upwardDeltaAccum += -available.y
                if (upwardDeltaAccum >= expandThresholdPx) {
                    upwardDeltaAccum = 0f
                    onExpand()
                }
            } else if (isExpandedProvider() && available.y > 0f && isAtTopBoundaryProvider()) {
                upwardDeltaAccum = 0f
                downwardBoundaryAccum += available.y
                if (downwardBoundaryAccum >= collapseThresholdPx) {
                    downwardBoundaryAccum = 0f
                    onCollapseToCompact()
                }
            } else {
                if (available.y > 0f) upwardDeltaAccum = 0f
                if (available.y < 0f || !isAtTopBoundaryProvider()) downwardBoundaryAccum = 0f
            }
            return Offset.Zero
        }

        override fun onPostScroll(
            consumed: Offset,
            available: Offset,
            source: NestedScrollSource
        ): Offset {
            if (!isImmersiveMode || source != NestedScrollSource.UserInput || isInteractionBusyProvider()) {
                return Offset.Zero
            }
            if (isExpandedProvider() && available.y > 0f && isAtTopBoundaryProvider()) {
                downwardBoundaryAccum += available.y
                if (downwardBoundaryAccum >= collapseThresholdPx) {
                    downwardBoundaryAccum = 0f
                    onCollapseToCompact()
                }
            }
            return Offset.Zero
        }
    }
}
