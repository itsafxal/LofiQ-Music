package com.lofiq.feature.onboarding

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items as lazyRowItems
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.WifiOff
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.lofiq.data.model.ArtistCardData
import com.lofiq.feature.home.discovery.ArtistIdentityNormalizer
import com.lofiq.feature.home.discovery.MusicLanguage
import com.lofiq.feature.home.discovery.OnboardingCatalog
import com.lofiq.ui.components.ArtistAvatar
import com.lofiq.ui.components.glass.GlassPreset
import com.lofiq.ui.components.glass.GlassSurface
import com.lofiq.ui.haptics.Haptic
import com.lofiq.ui.haptics.rememberHaptics
import com.lofiq.ui.navigation.LockCompactNavigationWhileActive
import com.lofiq.ui.theme.AccentWhite
import com.lofiq.ui.theme.BackgroundBlack
import com.lofiq.ui.theme.LiquidGlassTokens
import com.lofiq.ui.theme.LocalIsTvDevice
import com.lofiq.ui.theme.isLiquidGlassActive
import com.lofiq.ui.theme.TextPrimary
import com.lofiq.ui.theme.TextSecondary
import com.lofiq.ui.theme.TextTertiary

/**
 * Mandatory first-launch centered Liquid Glass Music Preferences popup overlay
 * (Step 1: >= 3 Languages required -> Step 2: Optional Favourite Artists or Skip Artists).
 * Non-dismissible via scrim tap; Step 2 Back returns to Step 1 while Step 1 allows normal Android Back exit
 * without marking onboarding complete.
 */
@Composable
fun MusicOnboardingScreen(
    onFinished: (List<MusicLanguage>, List<String>) -> Unit,
    viewModel: MusicOnboardingViewModel = hiltViewModel(),
    modifier: Modifier = Modifier
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val haptics = rememberHaptics()
    val isGlass = isLiquidGlassActive()

    BackHandler(enabled = state.step > 0 && !state.isSaving) {
        haptics.play(Haptic.Tap)
        viewModel.goToPreviousStep()
    }

    val scrimInteractionSource = remember { MutableInteractionSource() }
    val cardInteractionSource = remember { MutableInteractionSource() }
    val isTvDevice = LocalIsTvDevice.current

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.56f))
            .focusProperties { canFocus = false }
            .clickable(
                interactionSource = scrimInteractionSource,
                indication = null
            ) { /* Mandatory modal: consume outside taps */ }
            .systemBarsPadding()
            .imePadding()
            .padding(horizontal = 16.dp, vertical = 20.dp),
        contentAlignment = Alignment.Center
    ) {
        GlassSurface(
            preset = GlassPreset.MODAL,
            shape = RoundedCornerShape(28.dp),
            borderAlpha = 0.44f,
            hasGlow = true,
            glowColor = Color.Black,
            modifier = Modifier
                .fillMaxWidth()
                .widthIn(max = 520.dp)
                .heightIn(max = 660.dp)
                .then(if (isTvDevice) Modifier.heightIn(max = 480.dp) else Modifier)
                .focusProperties { canFocus = false }
                .clickable(
                    interactionSource = cardInteractionSource,
                    indication = null
                ) {}
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 18.dp)
            ) {
                // Top Bar: Back button (Step 2 only), Step indicator, symmetric spacer (never Skip on Step 1)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    if (state.step > 0) {
                        IconButton(
                            onClick = {
                                if (!state.isSaving) {
                                    haptics.play(Haptic.Tap)
                                    viewModel.goToPreviousStep()
                                }
                            },
                            modifier = Modifier.size(40.dp)
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                                contentDescription = "Back",
                                tint = AccentWhite
                            )
                        }
                    } else {
                        Spacer(modifier = Modifier.size(40.dp))
                    }

                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(
                            text = "Step ${state.step + 1} of 2",
                            style = MaterialTheme.typography.labelMedium.copy(
                                color = TextSecondary,
                                fontWeight = FontWeight.SemiBold,
                                fontSize = 12.sp
                            )
                        )
                        Spacer(modifier = Modifier.height(6.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            repeat(2) { idx ->
                                val active = idx <= state.step
                                Box(
                                    modifier = Modifier
                                        .width(if (active) 28.dp else 18.dp)
                                        .height(4.dp)
                                        .clip(RoundedCornerShape(2.dp))
                                        .background(
                                            if (active) AccentWhite else Color.White.copy(alpha = 0.2f)
                                        )
                                )
                            }
                        }
                    }

                    Spacer(modifier = Modifier.size(40.dp))
                }

                Spacer(modifier = Modifier.height(14.dp))

                if (state.isOffline) {
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = if (isGlass) LiquidGlassTokens.CardGlassFill else Color.White.copy(alpha = 0.06f),
                        border = BorderStroke(1.dp, Color.White.copy(alpha = 0.14f)),
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(bottom = 10.dp)
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.WifiOff,
                                contentDescription = null,
                                tint = TextSecondary,
                                modifier = Modifier.size(15.dp)
                            )
                            Text(
                                text = "Offline mode: choose your languages now and enjoy personalization when online.",
                                style = MaterialTheme.typography.bodySmall.copy(
                                    color = TextSecondary,
                                    fontSize = 11.5.sp
                                )
                            )
                        }
                    }
                }

                AnimatedContent(
                    targetState = state.step,
                    transitionSpec = { fadeIn() togetherWith fadeOut() },
                    label = "onboardingStepTransition",
                    modifier = Modifier.weight(1f)
                ) { currentStep ->
                    if (currentStep == 0) {
                        LanguageSelectionStep(
                            selectedLanguages = state.selectedLanguages,
                            onToggleLanguage = { lang ->
                                haptics.play(Haptic.Tap)
                                viewModel.toggleLanguage(lang)
                            }
                        )
                    } else {
                        ArtistSelectionStep(
                            state = state,
                            onSearchChange = viewModel::updateArtistSearch,
                            onSelectLanguageFilter = { lang ->
                                haptics.play(Haptic.Tap)
                                viewModel.selectArtistLanguageFilter(lang)
                            },
                            onToggleArtist = { name ->
                                haptics.play(Haptic.Tap)
                                viewModel.toggleArtist(name)
                            },
                            onLoadMore = {
                                haptics.play(Haptic.Tap)
                                viewModel.loadMoreArtists()
                            },
                            onRetry = {
                                viewModel.loadSuggestedArtists(state.selectedLanguages, state.artistSearchQuery)
                            }
                        )
                    }
                }

                Spacer(modifier = Modifier.height(12.dp))

                // Bottom CTA Action Bar
                val isPrimaryLoading = state.isSaving
                if (state.step == 0) {
                    val canContinue = state.canProceedFromLanguages && !isPrimaryLoading
                    Surface(
                        onClick = {
                            if (!canContinue) return@Surface
                            haptics.play(Haptic.Select)
                            viewModel.goToNextStep()
                        },
                        enabled = canContinue,
                        shape = RoundedCornerShape(26.dp),
                        color = if (state.canProceedFromLanguages) AccentWhite else Color.White.copy(alpha = 0.12f),
                        border = if (state.canProceedFromLanguages) {
                            null
                        } else {
                            BorderStroke(1.dp, Color.White.copy(alpha = 0.18f))
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 50.dp)
                    ) {
                        Box(
                            modifier = Modifier.padding(vertical = 12.dp, horizontal = 16.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = "Continue",
                                style = MaterialTheme.typography.titleSmall.copy(
                                    color = if (state.canProceedFromLanguages) BackgroundBlack else TextTertiary,
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 15.sp
                                )
                            )
                        }
                    }
                } else {
                    val hasArtistsSelected = state.selectedArtists.isNotEmpty()
                    val canFinishWithArtists = hasArtistsSelected && !isPrimaryLoading
                    Surface(
                        onClick = {
                            if (!canFinishWithArtists) return@Surface
                            haptics.play(Haptic.Select)
                            viewModel.saveAndComplete(onFinished)
                        },
                        enabled = canFinishWithArtists,
                        shape = RoundedCornerShape(26.dp),
                        color = if (hasArtistsSelected) AccentWhite else Color.White.copy(alpha = 0.12f),
                        border = if (hasArtistsSelected) {
                            null
                        } else {
                            BorderStroke(1.dp, Color.White.copy(alpha = 0.18f))
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 50.dp)
                    ) {
                        Box(
                            modifier = Modifier.padding(vertical = 12.dp, horizontal = 16.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            if (isPrimaryLoading) {
                                CircularProgressIndicator(
                                    color = BackgroundBlack,
                                    modifier = Modifier.size(20.dp),
                                    strokeWidth = 2.dp
                                )
                            } else {
                                Text(
                                    text = "Get Started",
                                    style = MaterialTheme.typography.titleSmall.copy(
                                        color = if (hasArtistsSelected) BackgroundBlack else TextTertiary,
                                        fontWeight = FontWeight.Bold,
                                        fontSize = 15.sp
                                    )
                                )
                            }
                        }
                    }

                    Spacer(modifier = Modifier.height(6.dp))

                    TextButton(
                        onClick = {
                            if (!isPrimaryLoading) {
                                haptics.play(Haptic.Tap)
                                viewModel.skipArtistsAndComplete(onFinished)
                            }
                        },
                        enabled = !isPrimaryLoading,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                    ) {
                        Text(
                            text = "Skip Artists",
                            style = MaterialTheme.typography.labelLarge.copy(
                                color = TextSecondary,
                                fontWeight = FontWeight.SemiBold,
                                fontSize = 14.sp
                            )
                        )
                    }
                }
            }
        }
    }
}

/**
 * Editable Settings -> Player & UI -> Music Preferences screen reusing the exact same
 * Liquid Glass language and favourite artist selectors cleanly.
 */
@Composable
fun MusicPreferencesScreen(
    onNavigateBack: () -> Unit,
    onPreferencesSaved: (List<MusicLanguage>, List<String>) -> Unit,
    viewModel: MusicOnboardingViewModel = hiltViewModel(),
    modifier: Modifier = Modifier
) {
    LockCompactNavigationWhileActive(key = "music_preferences")
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val haptics = rememberHaptics()

    LaunchedEffect(Unit) {
        viewModel.loadSavedPreferencesIntoEditor()
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(BackgroundBlack.copy(alpha = 0.85f))
            .statusBarsPadding()
            .navigationBarsPadding()
            .padding(horizontal = 20.dp, vertical = 12.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(
                    onClick = {
                        haptics.play(Haptic.Tap)
                        onNavigateBack()
                    }
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                        contentDescription = "Back",
                        tint = AccentWhite
                    )
                }
                Spacer(modifier = Modifier.width(4.dp))
                Column {
                    Text(
                        text = "Music Preferences",
                        style = MaterialTheme.typography.titleLarge.copy(
                            color = AccentWhite,
                            fontWeight = FontWeight.Bold,
                            fontSize = 22.sp
                        )
                    )
                    Text(
                        text = "Shape your HomeScreen recommendations",
                        style = MaterialTheme.typography.bodySmall.copy(
                            color = TextSecondary,
                            fontSize = 12.sp
                        )
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(12.dp))

        // Step switcher pills for effortless editing between Languages & Artists
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            listOf(0 to "Languages (${state.distinctLanguageCount})", 1 to "Artists (${state.selectedArtists.size})").forEach { (tabIdx, label) ->
                val selected = state.step == tabIdx
                Surface(
                    onClick = {
                        haptics.play(Haptic.Tap)
                        if (tabIdx == 0) viewModel.goToPreviousStep() else viewModel.goToNextStep(requireMinimumLanguages = false)
                    },
                    shape = RoundedCornerShape(18.dp),
                    color = if (selected) AccentWhite else LiquidGlassTokens.PillGlassFill,
                    border = if (selected) null else LiquidGlassTokens.specularBorderStroke(),
                    modifier = Modifier.semantics(mergeDescendants = true) {
                        role = Role.Tab
                        this.selected = selected
                    }
                ) {
                    Text(
                        text = label,
                        style = MaterialTheme.typography.labelMedium.copy(
                            color = if (selected) BackgroundBlack else AccentWhite,
                            fontWeight = FontWeight.SemiBold,
                            fontSize = 13.sp
                        ),
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(14.dp))

        Box(modifier = Modifier.weight(1f)) {
            if (state.step == 0) {
                LanguageSelectionStep(
                    selectedLanguages = state.selectedLanguages,
                    onToggleLanguage = { lang ->
                        haptics.play(Haptic.Tap)
                        viewModel.toggleLanguage(lang)
                    }
                )
            } else {
                ArtistSelectionStep(
                    state = state,
                    onSearchChange = viewModel::updateArtistSearch,
                    onSelectLanguageFilter = { lang ->
                        haptics.play(Haptic.Tap)
                        viewModel.selectArtistLanguageFilter(lang)
                    },
                    onToggleArtist = { name ->
                        haptics.play(Haptic.Tap)
                        viewModel.toggleArtist(name)
                    },
                    onLoadMore = {
                        haptics.play(Haptic.Tap)
                        viewModel.loadMoreArtists()
                    },
                    onRetry = {
                        viewModel.loadSuggestedArtists(state.selectedLanguages, state.artistSearchQuery)
                    }
                )
            }
        }

        Spacer(modifier = Modifier.height(10.dp))

        if (!state.canProceedFromLanguages) {
            Text(
                text = "Select at least ${MusicOnboardingViewModel.MIN_REQUIRED_LANGUAGES} languages (${state.distinctLanguageCount}/${MusicOnboardingViewModel.MIN_REQUIRED_LANGUAGES})",
                style = MaterialTheme.typography.bodySmall.copy(
                    color = TextSecondary,
                    fontSize = 12.sp
                ),
                textAlign = TextAlign.Center,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 8.dp)
            )
        }

        val canSavePreferences = state.canProceedFromLanguages && !state.isSaving
        Surface(
            onClick = {
                if (!canSavePreferences) return@Surface
                haptics.play(Haptic.Select)
                viewModel.saveAndComplete { langs, artists ->
                    onPreferencesSaved(langs, artists)
                    onNavigateBack()
                }
            },
            enabled = canSavePreferences,
            shape = RoundedCornerShape(26.dp),
            color = if (state.canProceedFromLanguages) AccentWhite else Color.White.copy(alpha = 0.12f),
            border = if (state.canProceedFromLanguages) {
                null
            } else {
                BorderStroke(1.dp, Color.White.copy(alpha = 0.18f))
            },
            modifier = Modifier
                .fillMaxWidth()
                .height(50.dp)
        ) {
            Box(contentAlignment = Alignment.Center) {
                if (state.isSaving) {
                    CircularProgressIndicator(
                        color = BackgroundBlack,
                        modifier = Modifier.size(20.dp),
                        strokeWidth = 2.dp
                    )
                } else {
                    Text(
                        text = "Save Preferences",
                        style = MaterialTheme.typography.titleSmall.copy(
                            color = if (state.canProceedFromLanguages) BackgroundBlack else TextTertiary,
                            fontWeight = FontWeight.Bold,
                            fontSize = 15.sp
                        )
                    )
                }
            }
        }
        Spacer(modifier = Modifier.height(74.dp))
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun LanguageSelectionStep(
    selectedLanguages: List<MusicLanguage>,
    onToggleLanguage: (MusicLanguage) -> Unit
) {
    val isGlass = isLiquidGlassActive()
    val scrollState = rememberScrollState()
    val distinctCount = selectedLanguages.distinct().size
    val minRequired = MusicOnboardingViewModel.MIN_REQUIRED_LANGUAGES

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(scrollState)
    ) {
        Text(
            text = "What languages do you listen to?",
            style = MaterialTheme.typography.headlineSmall.copy(
                color = AccentWhite,
                fontWeight = FontWeight.Bold,
                fontSize = 22.sp,
                letterSpacing = (-0.4).sp
            )
        )
        Spacer(modifier = Modifier.height(6.dp))
        Text(
            text = if (distinctCount >= minRequired) {
                "$distinctCount of $minRequired+ languages selected • Ready to continue"
            } else {
                "Select at least $minRequired languages ($distinctCount/$minRequired selected)"
            },
            style = MaterialTheme.typography.bodyMedium.copy(
                color = if (distinctCount >= minRequired) AccentWhite.copy(alpha = 0.9f) else TextSecondary,
                fontWeight = if (distinctCount >= minRequired) FontWeight.SemiBold else FontWeight.Normal,
                fontSize = 13.sp
            )
        )

        Spacer(modifier = Modifier.height(16.dp))

        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(9.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            OnboardingCatalog.SUPPORTED_LANGUAGES.forEach { lang ->
                val isSelected = selectedLanguages.contains(lang)
                Surface(
                    onClick = { onToggleLanguage(lang) },
                    shape = RoundedCornerShape(18.dp),
                    color = when {
                        isSelected -> AccentWhite
                        isGlass -> LiquidGlassTokens.CardGlassFill
                        else -> Color.White.copy(alpha = 0.08f)
                    },
                    border = if (isSelected) {
                        BorderStroke(1.5.dp, AccentWhite)
                    } else if (isGlass) {
                        LiquidGlassTokens.specularBorderStroke()
                    } else {
                        BorderStroke(1.dp, Color.White.copy(alpha = 0.14f))
                    },
                    modifier = Modifier.semantics { selected = isSelected }
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Column {
                            Text(
                                text = lang.displayName,
                                style = MaterialTheme.typography.titleSmall.copy(
                                    color = if (isSelected) BackgroundBlack else AccentWhite,
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 14.sp
                                )
                            )
                            if (lang.nativeName != lang.displayName) {
                                Text(
                                    text = lang.nativeName,
                                    style = MaterialTheme.typography.bodySmall.copy(
                                        color = if (isSelected) BackgroundBlack.copy(alpha = 0.72f) else TextSecondary,
                                        fontSize = 11.5.sp
                                    )
                                )
                            }
                        }
                        if (isSelected) {
                            Icon(
                                imageVector = Icons.Rounded.Check,
                                contentDescription = "Selected",
                                tint = BackgroundBlack,
                                modifier = Modifier.size(16.dp)
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ArtistSelectionStep(
    state: MusicOnboardingUiState,
    onSearchChange: (String) -> Unit,
    onSelectLanguageFilter: (MusicLanguage?) -> Unit,
    onToggleArtist: (String) -> Unit,
    onLoadMore: () -> Unit,
    onRetry: () -> Unit
) {
    val isGlass = isLiquidGlassActive()

    Column(modifier = Modifier.fillMaxSize()) {
        Text(
            text = "Choose artists you love",
            style = MaterialTheme.typography.headlineSmall.copy(
                color = AccentWhite,
                fontWeight = FontWeight.Bold,
                fontSize = 22.sp,
                letterSpacing = (-0.4).sp
            )
        )
        Spacer(modifier = Modifier.height(6.dp))
        Text(
            text = if (state.selectedArtists.size >= 2) {
                "${state.selectedArtists.size} artists selected • Ready to get started"
            } else {
                "Recommended: select 2 or more artists (${state.selectedArtists.size} selected) or skip below."
            },
            style = MaterialTheme.typography.bodyMedium.copy(
                color = if (state.selectedArtists.size >= 2) AccentWhite.copy(alpha = 0.9f) else TextSecondary,
                fontWeight = if (state.selectedArtists.size >= 2) FontWeight.SemiBold else FontWeight.Normal,
                fontSize = 13.sp
            )
        )

        Spacer(modifier = Modifier.height(14.dp))

        // Liquid Glass Artist Search Bar
        Surface(
            shape = RoundedCornerShape(18.dp),
            color = if (isGlass) LiquidGlassTokens.PillGlassFill else Color.White.copy(alpha = 0.08f),
            border = if (isGlass) LiquidGlassTokens.specularBorderStroke() else BorderStroke(1.dp, Color.White.copy(alpha = 0.14f)),
            modifier = Modifier
                .fillMaxWidth()
                .height(46.dp)
        ) {
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 14.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    imageVector = Icons.Rounded.Search,
                    contentDescription = "Search artists",
                    tint = TextSecondary,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(modifier = Modifier.width(10.dp))
                Box(modifier = Modifier.weight(1f)) {
                    if (state.artistSearchQuery.isEmpty()) {
                        Text(
                            text = "Search any singer, rapper or band...",
                            style = MaterialTheme.typography.bodyMedium.copy(
                                color = TextTertiary,
                                fontSize = 14.sp
                            )
                        )
                    }
                    BasicTextField(
                        value = state.artistSearchQuery,
                        onValueChange = onSearchChange,
                        singleLine = true,
                        cursorBrush = SolidColor(AccentWhite),
                        textStyle = MaterialTheme.typography.bodyMedium.copy(
                            color = AccentWhite,
                            fontSize = 14.sp
                        ),
                        modifier = Modifier.fillMaxWidth()
                    )
                }
                if (state.artistSearchQuery.isNotEmpty()) {
                    IconButton(
                        onClick = { onSearchChange("") },
                        modifier = Modifier.size(28.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Close,
                            contentDescription = "Clear search",
                            tint = TextSecondary,
                            modifier = Modifier.size(16.dp)
                        )
                    }
                }
            }
        }

        if (state.artistSearchQuery.isBlank() && state.selectedLanguages.size >= 2) {
            Spacer(modifier = Modifier.height(10.dp))
            LazyRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                item(key = "lang_filter_all") {
                    val isSelected = state.activeArtistLanguageFilter == null
                    Surface(
                        onClick = { onSelectLanguageFilter(null) },
                        shape = RoundedCornerShape(16.dp),
                        color = if (isSelected) AccentWhite else if (isGlass) LiquidGlassTokens.CardGlassFill else Color.White.copy(alpha = 0.08f),
                        border = if (isSelected) null else if (isGlass) LiquidGlassTokens.specularBorderStroke() else BorderStroke(1.dp, Color.White.copy(alpha = 0.14f)),
                        modifier = Modifier.semantics(mergeDescendants = true) {
                            role = Role.Tab
                            selected = isSelected
                        }
                    ) {
                        Text(
                            text = "All",
                            style = MaterialTheme.typography.labelMedium.copy(
                                color = if (isSelected) BackgroundBlack else AccentWhite,
                                fontWeight = FontWeight.SemiBold,
                                fontSize = 12.sp
                            ),
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                        )
                    }
                }
                lazyRowItems(
                    items = state.selectedLanguages,
                    key = { it.name }
                ) { lang ->
                    val isSelected = state.activeArtistLanguageFilter == lang
                    Surface(
                        onClick = { onSelectLanguageFilter(lang) },
                        shape = RoundedCornerShape(16.dp),
                        color = if (isSelected) AccentWhite else if (isGlass) LiquidGlassTokens.CardGlassFill else Color.White.copy(alpha = 0.08f),
                        border = if (isSelected) null else if (isGlass) LiquidGlassTokens.specularBorderStroke() else BorderStroke(1.dp, Color.White.copy(alpha = 0.14f)),
                        modifier = Modifier.semantics(mergeDescendants = true) {
                            role = Role.Tab
                            selected = isSelected
                        }
                    ) {
                        Text(
                            text = lang.displayName,
                            style = MaterialTheme.typography.labelMedium.copy(
                                color = if (isSelected) BackgroundBlack else AccentWhite,
                                fontWeight = FontWeight.SemiBold,
                                fontSize = 12.sp
                            ),
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                        )
                    }
                }
            }
        }

        Spacer(modifier = Modifier.height(12.dp))

        if (state.isLoadingArtists && state.suggestedArtists.isEmpty()) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
                contentAlignment = Alignment.Center
            ) {
                CircularProgressIndicator(
                    color = AccentWhite.copy(alpha = 0.8f),
                    modifier = Modifier.size(28.dp),
                    strokeWidth = 2.5.dp
                )
            }
        } else if (state.artistError != null && state.suggestedArtists.isEmpty()) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
                contentAlignment = Alignment.Center
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(
                        text = state.artistError,
                        style = MaterialTheme.typography.bodyMedium.copy(color = TextSecondary),
                        textAlign = TextAlign.Center
                    )
                    Spacer(modifier = Modifier.height(12.dp))
                    TextButton(onClick = onRetry) {
                        Text("Retry", color = AccentWhite, fontWeight = FontWeight.SemiBold)
                    }
                }
            }
        } else {
            LazyVerticalGrid(
                columns = GridCells.Fixed(3),
                contentPadding = PaddingValues(top = 8.dp, bottom = 20.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
                modifier = Modifier.weight(1f)
            ) {
                items(
                    items = state.suggestedArtists,
                    key = { ArtistIdentityNormalizer.canonicalKey(it.name) }
                ) { artist ->
                    val artistKey = ArtistIdentityNormalizer.canonicalKey(artist.name)
                    val isSelected = state.selectedArtists.any {
                        ArtistIdentityNormalizer.canonicalKey(it) == artistKey
                    }
                    OnboardingArtistCircleItem(
                        artist = artist,
                        isSelected = isSelected,
                        onClick = { onToggleArtist(artist.name) }
                    )
                }

                if (!state.isOffline && state.canLoadMoreArtists && state.artistSearchQuery.isBlank() && state.suggestedArtists.isNotEmpty()) {
                    item(
                        key = "load_more_artists_footer",
                        span = { GridItemSpan(3) }
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 6.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            if (state.isLoadingMoreArtists) {
                                CircularProgressIndicator(
                                    color = AccentWhite.copy(alpha = 0.8f),
                                    modifier = Modifier.size(22.dp),
                                    strokeWidth = 2.dp
                                )
                            } else {
                                Surface(
                                    onClick = onLoadMore,
                                    shape = RoundedCornerShape(18.dp),
                                    color = if (isGlass) LiquidGlassTokens.PillGlassFill else Color.White.copy(alpha = 0.08f),
                                    border = if (isGlass) LiquidGlassTokens.specularBorderStroke() else BorderStroke(1.dp, Color.White.copy(alpha = 0.16f))
                                ) {
                                    Text(
                                        text = "Load More Artists",
                                        style = MaterialTheme.typography.labelMedium.copy(
                                            color = AccentWhite,
                                            fontWeight = FontWeight.SemiBold,
                                            fontSize = 12.5.sp
                                        ),
                                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun OnboardingArtistCircleItem(
    artist: ArtistCardData,
    isSelected: Boolean,
    onClick: () -> Unit
) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier
            .clip(RoundedCornerShape(14.dp))
            .semantics { selected = isSelected }
            .clickable(onClick = onClick)
            .padding(4.dp)
    ) {
        Box(contentAlignment = Alignment.Center) {
            Box(
                modifier = Modifier
                    .size(74.dp)
                    .then(
                        if (isSelected) {
                            Modifier.border(2.5.dp, AccentWhite, CircleShape)
                        } else {
                            Modifier.border(1.dp, Color.White.copy(alpha = 0.14f), CircleShape)
                        }
                    )
                    .padding(3.dp)
            ) {
                ArtistAvatar(
                    name = artist.name,
                    artworkUrl = artist.artworkUrl,
                    size = 68.dp
                )
            }
            if (isSelected) {
                Surface(
                    shape = CircleShape,
                    color = AccentWhite,
                    shadowElevation = 2.dp,
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .size(24.dp)
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = Icons.Rounded.Check,
                            contentDescription = "Selected",
                            tint = BackgroundBlack,
                            modifier = Modifier.size(15.dp)
                        )
                    }
                }
            }
        }
        Spacer(modifier = Modifier.height(6.dp))
        Text(
            text = artist.name,
            style = MaterialTheme.typography.bodySmall.copy(
                color = if (isSelected) AccentWhite else TextPrimary.copy(alpha = 0.9f),
                fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                fontSize = 12.sp
            ),
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center
        )
    }
}
