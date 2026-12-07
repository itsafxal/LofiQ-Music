package com.lofiq.feature.home.discovery

import com.lofiq.core.model.Song

/**
 * Pure JVM-testable dynamic recommendation section planner.
 *
 * Quality First, Quantity Second:
 * Generates natural, meaningful, music-focused shelves anchored in the user's explicit
 * onboarding preferences, listening history, favourite artists, and relevant languages.
 * Never fabricates awkward algorithmic titles, unrelated regional radio shelves, or
 * keyword queries likely to pull rain/ambient/non-musical recordings.
 */
object DynamicShelfPlanner {

    private data class MusicalThemeTemplate(
        val idSuffix: String,
        val titleFormat: String,
        val subtitle: String,
        val queryTemplate: String,
        val moodTag: String? = null,
        val ttlMs: Long = PlannedShelfSpec.DEFAULT_PERSONALIZED_TTL_MS
    )

    private val CURATED_MUSIC_THEMES = listOf(
        MusicalThemeTemplate(
            idSuffix = "melody_mix",
            titleFormat = "Your {LANG} Mix",
            subtitle = "Songs & soundtracks curated for your taste",
            queryTemplate = "{LANG} film hit melody songs official audio"
        ),
        MusicalThemeTemplate(
            idSuffix = "romantic",
            titleFormat = "Romantic Melodies",
            subtitle = "Heartfelt vocals & acoustic love songs",
            queryTemplate = "{LANG} romantic film songs official audio",
            moodTag = "Romantic Melodies"
        ),
        MusicalThemeTemplate(
            idSuffix = "acoustic_chill",
            titleFormat = "Relaxing Music",
            subtitle = "Warm acoustic & mellow vocal recordings",
            queryTemplate = "{LANG} acoustic unplugged film songs official audio",
            moodTag = "Relaxing Music"
        ),
        MusicalThemeTemplate(
            idSuffix = "feel_good",
            titleFormat = "Feel Good Mix",
            subtitle = "Upbeat rhythms & bright favorites",
            queryTemplate = "{LANG} feel good peppy hit songs official audio",
            moodTag = "Feel Good Mix"
        ),
        MusicalThemeTemplate(
            idSuffix = "late_night",
            titleFormat = "Late Night Mix",
            subtitle = "Soft melodies & smooth after-hours tracks",
            queryTemplate = "{LANG} slow melody lofi vocal song official audio",
            moodTag = "Late Night Mix"
        ),
        MusicalThemeTemplate(
            idSuffix = "evergreen_classics",
            titleFormat = "Rediscover Classic Hits",
            subtitle = "Timeless melodies worth revisiting",
            queryTemplate = "{LANG} evergreen melody classic songs official audio",
            ttlMs = PlannedShelfSpec.EVERGREEN_MOOD_TTL_MS
        ),
        MusicalThemeTemplate(
            idSuffix = "indie_gems",
            titleFormat = "Fresh Indie Finds",
            subtitle = "Rising independent vocalists & producers",
            queryTemplate = "{LANG} indie independent music song official audio"
        ),
        MusicalThemeTemplate(
            idSuffix = "morning_mix",
            titleFormat = "Morning Music",
            subtitle = "Fresh acoustic & uplifting tracks to start the day",
            queryTemplate = "{LANG} refreshing morning melody film songs official audio",
            moodTag = "Morning Music"
        ),
        MusicalThemeTemplate(
            idSuffix = "soundtrack_albums",
            titleFormat = "Recommended Soundtracks",
            subtitle = "Complete film albums & original scores",
            queryTemplate = "{LANG} best soundtrack album songs official audio"
        ),
        MusicalThemeTemplate(
            idSuffix = "monsoon_songs",
            titleFormat = "Monsoon & Acoustic Ballads",
            subtitle = "Soulful film ballads & warm vocals",
            queryTemplate = "{LANG} nostalgic acoustic melody film song official audio",
            moodTag = "Relaxing Music"
        ),
        MusicalThemeTemplate(
            idSuffix = "rap_hiphop",
            titleFormat = "{LANG} Rap & Hip-Hop",
            subtitle = "Street beats, lyrical flows & rising MCs",
            queryTemplate = "{LANG} rap hip hop songs official audio",
            moodTag = "Rap & Hip-Hop"
        )
    )

    private fun buildRapQueryForLanguage(language: MusicLanguage, year: Int): String = when (language) {
        MusicLanguage.ENGLISH -> "hip hop rap hits new songs $year official audio"
        else -> "${language.searchPrefix} rap hip hop independent songs $year official audio"
    }

    private fun hasRapListeningAffinity(profile: PersonalizedTasteProfile): Boolean {
        if (profile.preferredMoods.contains("Rap & Hip-Hop")) return true
        if (profile.recentSearchQueries.any { it.contains("rap", ignoreCase = true) || it.contains("hip hop", ignoreCase = true) || it.contains("hip-hop", ignoreCase = true) }) return true
        return profile.recentSeedSongs.any { song ->
            val combined = "${song.title} ${song.album} ${song.artist}".lowercase()
            combined.contains("rap") || combined.contains("hip hop") || combined.contains("hip-hop") || combined.contains("cypher")
        }
    }

    /**
     * Dynamically constructs filter chips tailored to the user's preferred/inferred languages
     * and top artist, avoiding irrelevant language clutter.
     */
    fun computeCategories(profile: PersonalizedTasteProfile): List<String> {
        return buildList {
            add("All")
            add("Made For You")
            profile.topArtists.firstOrNull()?.let { add(it.displayName) }

            val relevantLangs = computeRelevantLanguagePool(profile)
            relevantLangs.take(4).forEach { add(it.displayName) }

            add("Trending")
            add("Rap & Hip-Hop")
            add("Romantic")
            add("Chill")
        }.distinct()
    }

    /**
     * Returns languages genuinely supported by explicit user choices or significant listening history.
     * Never injects unrelated regional languages into an established user's primary pool.
     */
    fun computeRelevantLanguagePool(profile: PersonalizedTasteProfile): List<MusicLanguage> {
        val combined = LinkedHashSet<MusicLanguage>()
        combined.addAll(profile.explicitLanguages)
        if (profile.explicitLanguages.isEmpty()) {
            combined.addAll(profile.languageProfile.significantLanguages(0.14))
        } else {
            profile.languageProfile.orderedLanguages.forEach { lang ->
                if (profile.languageProfile.weightFraction(lang) >= 0.22) {
                    combined.add(lang)
                }
            }
        }
        if (combined.isEmpty()) {
            return listOf(
                MusicLanguage.MALAYALAM,
                MusicLanguage.TAMIL,
                MusicLanguage.HINDI,
                MusicLanguage.ENGLISH
            )
        }
        return combined.toList()
    }

    /**
     * Plans the next relevant recommendation batch for [selectedCategory] at page [batch].
     * Returns empty once all high-value, user-relevant artist/radio/language/mood sections
     * have been planned so discovery ends gracefully rather than manufacturing filler.
     */
    fun planBatch(
        profile: PersonalizedTasteProfile,
        selectedCategory: String,
        batch: Int,
        currentYear: Int,
        alreadyPlannedKeys: Set<String>,
        sessionSeed: Int = 0,
        sessionDiscoveredArtists: List<String> = emptyList(),
        sessionDiscoveredSeeds: List<Song> = emptyList()
    ): List<PlannedShelfSpec> {
        if (batch < 0 || selectedCategory != "All") {
            return planCategorySpecificBatch(
                profile = profile,
                category = selectedCategory,
                batch = batch,
                currentYear = currentYear,
                alreadyPlannedKeys = alreadyPlannedKeys,
                sessionSeed = sessionSeed,
                sessionDiscoveredArtists = sessionDiscoveredArtists,
                sessionDiscoveredSeeds = sessionDiscoveredSeeds
            )
        }

        val candidates = mutableListOf<PlannedShelfSpec>()
        val langPool = computeRelevantLanguagePool(profile)
        val primaryLang = langPool.firstOrNull() ?: MusicLanguage.MALAYALAM
        val secondaryLang = langPool.getOrNull(1)

        when (batch) {
            0 -> {
                // 1. Favourite Artists Spotlight (top 2 explicit/learned artists)
                val topArtists = prioritizeOnboardingAndLearnedArtists(profile).take(2)
                topArtists.forEachIndexed { idx, artistName ->
                    val canonical = ArtistIdentityNormalizer.canonicalKey(artistName)
                    val artistLang = profile.topArtists.firstOrNull { it.canonicalKey == canonical }?.primaryLanguage
                        ?: primaryLang
                    candidates += PlannedShelfSpec(
                        cacheKey = "dyn_artist_$canonical",
                        shelfId = "shelf_dyn_artist_$canonical",
                        title = if (idx == 0) "More from $artistName" else "Best of $artistName",
                        subtitle = if (idx == 0) "Essential songs & collaborations" else "Top tracks matched to your taste",
                        type = DiscoveryShelfType.ARTIST_SPOTLIGHT,
                        query = "$artistName hit songs official audio",
                        limit = 16,
                        language = artistLang,
                        artistFocus = artistName,
                        ttlMs = PlannedShelfSpec.DEFAULT_PERSONALIZED_TTL_MS
                    )
                }

                // 2. Primary Language Mix + New Releases
                candidates += PlannedShelfSpec(
                    cacheKey = "dyn_mix_${primaryLang.name.lowercase()}",
                    shelfId = "shelf_mix_${primaryLang.name.lowercase()}",
                    title = "Your ${primaryLang.displayName} Mix",
                    subtitle = "Tailored ${primaryLang.displayName} songs for you",
                    type = DiscoveryShelfType.LANGUAGE_MIX,
                    query = "${primaryLang.searchPrefix} hit melody songs official audio",
                    limit = 18,
                    language = primaryLang,
                    ttlMs = PlannedShelfSpec.DEFAULT_PERSONALIZED_TTL_MS
                )

                candidates += PlannedShelfSpec(
                    cacheKey = "dyn_new_${primaryLang.name.lowercase()}",
                    shelfId = "shelf_new_${primaryLang.name.lowercase()}",
                    title = "${primaryLang.displayName} New Releases",
                    subtitle = "Fresh $currentYear singles & soundtracks",
                    type = DiscoveryShelfType.LANGUAGE_NEW_RELEASES,
                    query = "${primaryLang.searchPrefix} latest new songs $currentYear official audio",
                    limit = 18,
                    language = primaryLang,
                    ttlMs = PlannedShelfSpec.NEW_RELEASES_TTL_MS
                )

                // 3. Seeded Radio Mix ("Because You Listened To...")
                profile.recentSeedSongs.firstOrNull()?.let { seedTrack ->
                    val cleanTitle = seedTrack.title.take(34)
                    candidates += PlannedShelfSpec(
                        cacheKey = "dyn_radio_0_${seedTrack.id}",
                        shelfId = "shelf_radio_${seedTrack.id}",
                        title = "Because you listened to $cleanTitle",
                        subtitle = "Songs & artists with a similar sound",
                        type = DiscoveryShelfType.BASED_ON_SONG,
                        query = "${ArtistIdentityNormalizer.canonicalDisplayName(seedTrack.artist)} hit songs official audio",
                        limit = 18,
                        seedVideoId = seedTrack.id,
                        ttlMs = PlannedShelfSpec.DEFAULT_PERSONALIZED_TTL_MS
                    )
                }

                // 4. Secondary Relevant Language (ONLY if user selected or listens to a second language)
                if (secondaryLang != null) {
                    candidates += PlannedShelfSpec(
                        cacheKey = "dyn_mix_${secondaryLang.name.lowercase()}",
                        shelfId = "shelf_mix_${secondaryLang.name.lowercase()}",
                        title = "${secondaryLang.displayName} Favorites",
                        subtitle = "Popular & melodic picks in ${secondaryLang.displayName}",
                        type = DiscoveryShelfType.LANGUAGE_MIX,
                        query = "${secondaryLang.searchPrefix} top hit songs $currentYear official audio",
                        limit = 16,
                        language = secondaryLang,
                        ttlMs = PlannedShelfSpec.DEFAULT_PERSONALIZED_TTL_MS
                    )
                }

                // 5. Trending in Preferred Language(s)
                candidates += PlannedShelfSpec(
                    cacheKey = "trending_pref_${primaryLang.name.lowercase()}",
                    shelfId = "shelf_trending_pref",
                    title = "Trending in ${primaryLang.displayName}",
                    subtitle = "Rising tracks listeners are replaying now",
                    type = DiscoveryShelfType.TRENDING_PREFERRED,
                    query = "${primaryLang.searchPrefix} trending songs $currentYear official audio",
                    limit = 18,
                    language = primaryLang,
                    ttlMs = PlannedShelfSpec.TRENDING_TTL_MS
                )
            }

            1 -> {
                // 3rd priority artist
                val prioritizedArtists = prioritizeOnboardingAndLearnedArtists(profile)
                prioritizedArtists.getOrNull(2)?.let { artist3 ->
                    val canonical = ArtistIdentityNormalizer.canonicalKey(artist3)
                    candidates += PlannedShelfSpec(
                        cacheKey = "dyn_artist_$canonical",
                        shelfId = "shelf_dyn_artist_$canonical",
                        title = "More from $artist3",
                        subtitle = "Popular hits & soundtrack favorites",
                        type = DiscoveryShelfType.MORE_FROM_ARTIST,
                        query = "$artist3 best songs official audio",
                        limit = 16,
                        language = primaryLang,
                        artistFocus = artist3
                    )
                }

                // Clean musical Mood section matched to primary language
                val moodTheme = CURATED_MUSIC_THEMES[1 + (sessionSeed % 4)] // Romantic / Relaxing / Feel Good / Late Night
                candidates += PlannedShelfSpec(
                    cacheKey = "dyn_theme_${moodTheme.idSuffix}_${primaryLang.name.lowercase()}",
                    shelfId = "shelf_theme_${moodTheme.idSuffix}_${primaryLang.name.lowercase()}",
                    title = moodTheme.titleFormat.replace("{LANG}", primaryLang.displayName),
                    subtitle = moodTheme.subtitle,
                    type = DiscoveryShelfType.MOOD_MIX,
                    query = moodTheme.queryTemplate.replace("{LANG}", primaryLang.searchPrefix),
                    limit = 16,
                    language = primaryLang,
                    ttlMs = moodTheme.ttlMs
                )

                // Second seed radio if available
                profile.recentSeedSongs.getOrNull(1)?.let { secondSeed ->
                    candidates += PlannedShelfSpec(
                        cacheKey = "dyn_radio_1_${secondSeed.id}",
                        shelfId = "shelf_radio_${secondSeed.id}",
                        title = "Similar to ${secondSeed.title.take(30)}",
                        subtitle = "Related tracks & artists",
                        type = DiscoveryShelfType.BASED_ON_SONG,
                        query = "${ArtistIdentityNormalizer.canonicalDisplayName(secondSeed.artist)} similar songs official audio",
                        limit = 16,
                        seedVideoId = secondSeed.id
                    )
                }

                // Search-based section (clean musical phrasing)
                profile.recentSearchQueries.firstOrNull()?.takeIf { it.length >= 3 }?.let { searchSeed ->
                    val cleanKey = ArtistIdentityNormalizer.canonicalKey(searchSeed)
                    candidates += PlannedShelfSpec(
                        cacheKey = "dyn_search_$cleanKey",
                        shelfId = "shelf_search_seed_$cleanKey",
                        title = "Songs you might love",
                        subtitle = "Inspired by your search for $searchSeed",
                        type = DiscoveryShelfType.BECAUSE_YOU_SEARCHED,
                        query = "$searchSeed song official audio",
                        limit = 16,
                        language = primaryLang
                    )
                }

                // Language-relevant Rap & Hip-Hop Discovery (adapts dynamically to user rap affinity)
                val rapAffinity = hasRapListeningAffinity(profile)
                candidates += PlannedShelfSpec(
                    cacheKey = "dyn_rap_${primaryLang.name.lowercase()}",
                    shelfId = "shelf_rap_${primaryLang.name.lowercase()}",
                    title = if (rapAffinity) "Because You Listen to ${primaryLang.displayName} Rap" else "${primaryLang.displayName} Rap & Hip-Hop",
                    subtitle = "Rising MCs, cyphers & fresh street beats",
                    type = DiscoveryShelfType.MOOD_MIX,
                    query = buildRapQueryForLanguage(primaryLang, currentYear),
                    limit = 18,
                    language = primaryLang,
                    ttlMs = PlannedShelfSpec.DEFAULT_PERSONALIZED_TTL_MS
                )
                if (rapAffinity) {
                    candidates += PlannedShelfSpec(
                        cacheKey = "dyn_rap_releases_${primaryLang.name.lowercase()}_$currentYear",
                        shelfId = "shelf_rap_releases_${primaryLang.name.lowercase()}",
                        title = "New ${primaryLang.displayName} Rap Releases",
                        subtitle = "Fresh hip-hop drops & independent artists",
                        type = DiscoveryShelfType.DISCOVER_NEW,
                        query = "${primaryLang.searchPrefix} new rap songs $currentYear official audio",
                        limit = 16,
                        language = primaryLang,
                        ttlMs = PlannedShelfSpec.NEW_RELEASES_TTL_MS
                    )
                }

                // 3rd user language if user listens to 3+ languages
                langPool.getOrNull(2)?.let { thirdLang ->
                    candidates += PlannedShelfSpec(
                        cacheKey = "dyn_mix_${thirdLang.name.lowercase()}",
                        shelfId = "shelf_mix_${thirdLang.name.lowercase()}",
                        title = "${thirdLang.displayName} Discoveries",
                        subtitle = "Selected tracks in ${thirdLang.displayName}",
                        type = DiscoveryShelfType.LANGUAGE_MIX,
                        query = "${thirdLang.searchPrefix} hit melody songs $currentYear official audio",
                        limit = 16,
                        language = thirdLang
                    )
                }
            }

            else -> {
                // Quality-gated deeper pagination (batch >= 2):
                // Draws strictly from deeper user/discovered artists, valid song radio seeds,
                // search history, and curated themes in ONLY the user's relevant languages.
                val artistPool = (prioritizeOnboardingAndLearnedArtists(profile) + sessionDiscoveredArtists)
                    .distinctBy { ArtistIdentityNormalizer.canonicalKey(it) }

                artistPool.getOrNull(batch + 1)?.let { nextArtist ->
                    val canonical = ArtistIdentityNormalizer.canonicalKey(nextArtist)
                    val isExplicitOrKnown = profile.topArtists.any { it.canonicalKey == canonical }
                    candidates += PlannedShelfSpec(
                        cacheKey = "dyn_artist_$canonical",
                        shelfId = "shelf_dyn_artist_$canonical",
                        title = if (isExplicitOrKnown) "Best of $nextArtist" else "Discover $nextArtist",
                        subtitle = "Curated songs & collaborations",
                        type = DiscoveryShelfType.MORE_FROM_ARTIST,
                        query = "$nextArtist hit songs official audio",
                        limit = 16,
                        language = primaryLang,
                        artistFocus = nextArtist
                    )
                }

                val combinedSeeds = (profile.recentSeedSongs + sessionDiscoveredSeeds)
                    .distinctBy { ArtistIdentityNormalizer.canonicalTrackIdentity(it) }
                combinedSeeds.getOrNull(batch)?.let { seed ->
                    candidates += PlannedShelfSpec(
                        cacheKey = "dyn_radio_${batch}_${seed.id}",
                        shelfId = "shelf_radio_${seed.id}",
                        title = "Because you liked ${seed.title.take(28)}",
                        subtitle = "Songs in a similar style",
                        type = DiscoveryShelfType.BASED_ON_SONG,
                        query = "${ArtistIdentityNormalizer.canonicalDisplayName(seed.artist)} songs official audio",
                        limit = 16,
                        seedVideoId = seed.id
                    )
                }

                profile.recentSearchQueries.getOrNull(batch - 1)?.takeIf { it.length >= 3 }?.let { query ->
                    val cleanKey = ArtistIdentityNormalizer.canonicalKey(query)
                    candidates += PlannedShelfSpec(
                        cacheKey = "dyn_search_$cleanKey",
                        shelfId = "shelf_search_seed_$cleanKey",
                        title = "Recommended from \"$query\"",
                        subtitle = "Based on your recent search",
                        type = DiscoveryShelfType.BECAUSE_YOU_SEARCHED,
                        query = "$query songs official audio",
                        limit = 16,
                        language = primaryLang
                    )
                }

                // Pair ONLY user-relevant languages with clean musical themes (no unrelated languages!)
                val langCount = langPool.size.coerceAtLeast(1)
                val themeCount = CURATED_MUSIC_THEMES.size
                for (slot in 0..1) {
                    val step = (batch - 2) * 2 + slot + sessionSeed
                    val cycle = step / (themeCount * langCount)
                    if (cycle >= 1) continue // Never loop endless synthetic permutations once curated themes finish
                    val theme = CURATED_MUSIC_THEMES[(step + slot * 2) % themeCount]
                    val targetLang = langPool[(step + (step / themeCount)) % langCount]
                    val cacheKey = "dyn_theme_${theme.idSuffix}_${targetLang.name.lowercase()}"
                    if (!alreadyPlannedKeys.contains(cacheKey)) {
                        val renderedTitle = if (theme.titleFormat.contains("{LANG}")) {
                            theme.titleFormat.replace("{LANG}", targetLang.displayName)
                        } else if (langPool.size > 1) {
                            "${targetLang.displayName} • ${theme.titleFormat}"
                        } else {
                            theme.titleFormat
                        }
                        candidates += PlannedShelfSpec(
                            cacheKey = cacheKey,
                            shelfId = "shelf_theme_${theme.idSuffix}_${targetLang.name.lowercase()}",
                            title = renderedTitle,
                            subtitle = theme.subtitle,
                            type = if (theme.moodTag != null) DiscoveryShelfType.MOOD_MIX else DiscoveryShelfType.DISCOVER_NEW,
                            query = theme.queryTemplate.replace("{LANG}", targetLang.searchPrefix),
                            limit = 16,
                            language = targetLang,
                            ttlMs = theme.ttlMs
                        )
                    }
                }
            }
        }

        return candidates.filter { spec ->
            !profile.dismissedShelfIds.contains(spec.shelfId) &&
                !alreadyPlannedKeys.contains(spec.cacheKey)
        }
    }

    private fun prioritizeOnboardingAndLearnedArtists(profile: PersonalizedTasteProfile): List<String> {
        return (profile.topArtists.map { it.displayName } + profile.explicitArtists)
            .distinctBy { ArtistIdentityNormalizer.canonicalKey(it) }
    }

    private fun planCategorySpecificBatch(
        profile: PersonalizedTasteProfile,
        category: String,
        batch: Int,
        currentYear: Int,
        alreadyPlannedKeys: Set<String>,
        sessionSeed: Int,
        sessionDiscoveredArtists: List<String> = emptyList(),
        sessionDiscoveredSeeds: List<Song> = emptyList()
    ): List<PlannedShelfSpec> {
        val candidates = mutableListOf<PlannedShelfSpec>()
        val matchedLang = MusicLanguage.fromDisplayName(category)
        val relevantPool = computeRelevantLanguagePool(profile)
        val primaryLang = relevantPool.firstOrNull() ?: MusicLanguage.MALAYALAM

        when {
            category == "Made For You" -> {
                if (batch == 0) {
                    prioritizeOnboardingAndLearnedArtists(profile).take(4).forEachIndexed { idx, artistName ->
                        val canonical = ArtistIdentityNormalizer.canonicalKey(artistName)
                        candidates += PlannedShelfSpec(
                            cacheKey = "dyn_artist_$canonical",
                            shelfId = "shelf_mfy_artist_$canonical",
                            title = if (idx % 2 == 0) "Your Daily Mix • $artistName" else "More from $artistName",
                            subtitle = "Curated from your likes & listening",
                            type = DiscoveryShelfType.ARTIST_SPOTLIGHT,
                            query = "$artistName hit songs official audio",
                            limit = 18,
                            language = primaryLang,
                            artistFocus = artistName
                        )
                    }
                    profile.recentSeedSongs.take(2).forEachIndexed { idx, seed ->
                        candidates += PlannedShelfSpec(
                            cacheKey = "dyn_radio_${idx}_${seed.id}",
                            shelfId = "shelf_mfy_radio_${seed.id}",
                            title = "Because you listened to ${seed.title.take(28)}",
                            subtitle = "Related tracks for you",
                            type = DiscoveryShelfType.BASED_ON_SONG,
                            query = "${ArtistIdentityNormalizer.canonicalDisplayName(seed.artist)} songs official audio",
                            limit = 18,
                            seedVideoId = seed.id
                        )
                    }
                } else {
                    val targetLang = relevantPool[(batch - 1) % relevantPool.size.coerceAtLeast(1)]
                    val themeIdx = (batch + sessionSeed) % CURATED_MUSIC_THEMES.size
                    val theme = CURATED_MUSIC_THEMES[themeIdx]
                    val radioSeed = (profile.recentSeedSongs + sessionDiscoveredSeeds).getOrNull(batch + 1)
                    if (radioSeed != null) {
                        candidates += PlannedShelfSpec(
                            cacheKey = "dyn_mfy_radio_${batch}_${radioSeed.id}",
                            shelfId = "shelf_mfy_radio_${radioSeed.id}",
                            title = "Similar to ${radioSeed.title.take(28)}",
                            subtitle = "Tailored recommendations",
                            type = DiscoveryShelfType.BASED_ON_SONG,
                            query = "${ArtistIdentityNormalizer.canonicalDisplayName(radioSeed.artist)} similar tracks",
                            limit = 16,
                            seedVideoId = radioSeed.id
                        )
                    }
                    candidates += PlannedShelfSpec(
                        cacheKey = "dyn_mfy_${theme.idSuffix}_${targetLang.name.lowercase()}_$batch",
                        shelfId = "shelf_mfy_${theme.idSuffix}_$batch",
                        title = theme.titleFormat.replace("{LANG}", targetLang.displayName),
                        subtitle = theme.subtitle,
                        type = DiscoveryShelfType.DISCOVER_NEW,
                        query = theme.queryTemplate.replace("{LANG}", targetLang.searchPrefix),
                        limit = 16,
                        language = targetLang
                    )
                }
            }

            profile.topArtists.any { it.displayName.equals(category, ignoreCase = true) } -> {
                val artist = profile.topArtists.first { it.displayName.equals(category, ignoreCase = true) }
                if (batch == 0) {
                    candidates += PlannedShelfSpec(
                        cacheKey = "dyn_artist_${artist.canonicalKey}",
                        shelfId = "shelf_focus_artist_best",
                        title = "Best of ${artist.displayName}",
                        subtitle = "Top tracks & signature releases",
                        type = DiscoveryShelfType.ARTIST_SPOTLIGHT,
                        query = "${artist.displayName} top hit songs official audio",
                        limit = 20,
                        artistFocus = artist.displayName
                    )
                    candidates += PlannedShelfSpec(
                        cacheKey = "dyn_artist_collab_${artist.canonicalKey}",
                        shelfId = "shelf_focus_artist_collab",
                        title = "${artist.displayName} Soundtracks & Collaborations",
                        subtitle = "Albums & featured recordings",
                        type = DiscoveryShelfType.MORE_FROM_ARTIST,
                        query = "${artist.displayName} album soundtrack songs official audio",
                        limit = 18,
                        artistFocus = artist.displayName
                    )
                } else {
                    candidates += PlannedShelfSpec(
                        cacheKey = "dyn_artist_radio_${artist.canonicalKey}_$batch",
                        shelfId = "shelf_focus_artist_radio_$batch",
                        title = "Similar to ${artist.displayName}",
                        subtitle = "Artists & songs matching this style",
                        type = DiscoveryShelfType.DISCOVER_NEW,
                        query = "${artist.displayName} similar artists songs official audio",
                        limit = 16,
                        seedVideoId = artist.sampleSongs.firstOrNull()?.id
                    )
                }
            }

            matchedLang != null -> {
                if (batch == 0) {
                    candidates += PlannedShelfSpec(
                        cacheKey = "dyn_new_${matchedLang.name.lowercase()}",
                        shelfId = "shelf_cat_new_${matchedLang.name.lowercase()}",
                        title = "${matchedLang.displayName} New Releases",
                        subtitle = "Fresh $currentYear singles & soundtracks",
                        type = DiscoveryShelfType.LANGUAGE_NEW_RELEASES,
                        query = "${matchedLang.searchPrefix} latest hit songs $currentYear official audio",
                        limit = 20,
                        language = matchedLang,
                        ttlMs = PlannedShelfSpec.NEW_RELEASES_TTL_MS
                    )
                    candidates += PlannedShelfSpec(
                        cacheKey = "dyn_mix_${matchedLang.name.lowercase()}",
                        shelfId = "shelf_cat_mix_${matchedLang.name.lowercase()}",
                        title = "Your ${matchedLang.displayName} Mix",
                        subtitle = "Popular & classic melodies",
                        type = DiscoveryShelfType.LANGUAGE_MIX,
                        query = "${matchedLang.searchPrefix} best melody songs official audio",
                        limit = 18,
                        language = matchedLang
                    )
                }
                val startIdx = (batch * 2) % CURATED_MUSIC_THEMES.size
                if (batch * 2 < CURATED_MUSIC_THEMES.size) {
                    listOf(
                        CURATED_MUSIC_THEMES[startIdx],
                        CURATED_MUSIC_THEMES[(startIdx + 1) % CURATED_MUSIC_THEMES.size]
                    ).forEach { theme ->
                        candidates += PlannedShelfSpec(
                            cacheKey = "dyn_theme_${theme.idSuffix}_${matchedLang.name.lowercase()}",
                            shelfId = "shelf_cat_${theme.idSuffix}_${matchedLang.name.lowercase()}",
                            title = theme.titleFormat.replace("{LANG}", matchedLang.displayName),
                            subtitle = theme.subtitle,
                            type = DiscoveryShelfType.MOOD_MIX,
                            query = theme.queryTemplate.replace("{LANG}", matchedLang.searchPrefix),
                            limit = 16,
                            language = matchedLang
                        )
                    }
                } else {
                    val artistBatchOffset = (batch * 2) - CURATED_MUSIC_THEMES.size
                    val langArtists = OnboardingCatalog.suggestedArtistsForLanguages(listOf(matchedLang))
                    langArtists.drop(artistBatchOffset).take(2).forEach { artistName ->
                        val canonical = ArtistIdentityNormalizer.canonicalKey(artistName)
                        candidates += PlannedShelfSpec(
                            cacheKey = "dyn_cat_artist_${matchedLang.name.lowercase()}_$canonical",
                            shelfId = "shelf_cat_artist_${matchedLang.name.lowercase()}_$canonical",
                            title = "Best of $artistName",
                            subtitle = "${matchedLang.displayName} essentials & favorites",
                            type = DiscoveryShelfType.ARTIST_SPOTLIGHT,
                            query = "$artistName ${matchedLang.searchPrefix} hit songs official audio",
                            limit = 16,
                            language = matchedLang,
                            artistFocus = artistName
                        )
                    }
                }
            }

            else -> {
                // "Trending", "Rap & Hip-Hop", "Romantic", "Chill" scoped to user's relevant languages
                if (category.equals("Rap & Hip-Hop", ignoreCase = true)) {
                    if (batch < relevantPool.size) {
                        val targetLang = relevantPool[batch]
                        candidates += PlannedShelfSpec(
                            cacheKey = "dyn_rap_${targetLang.name.lowercase()}",
                            shelfId = "shelf_rap_${targetLang.name.lowercase()}",
                            title = if (batch == 0) "${targetLang.displayName} Rap & Hip-Hop" else "${targetLang.displayName} Street & Rap Hits",
                            subtitle = "Underground flows, drill & hip-hop tracks in ${targetLang.displayName}",
                            type = DiscoveryShelfType.MOOD_MIX,
                            query = buildRapQueryForLanguage(targetLang, currentYear),
                            limit = 18,
                            language = targetLang
                        )
                    } else if (batch == relevantPool.size) {
                        candidates += PlannedShelfSpec(
                            cacheKey = "dyn_rap_indie_$currentYear",
                            shelfId = "shelf_rap_indie_$currentYear",
                            title = "Indian & Indie Hip-Hop Spotlight",
                            subtitle = "Independent rappers, producers & fresh cyphers",
                            type = DiscoveryShelfType.DISCOVER_NEW,
                            query = "indian hip hop rap underground artists new songs $currentYear official audio",
                            limit = 18,
                            language = primaryLang
                        )
                    }
                } else if (batch < relevantPool.size) {
                    val targetLang = relevantPool[batch]
                    val querySuffix = when {
                        category.equals("Romantic", ignoreCase = true) -> "romantic melody film songs official audio"
                        category.equals("Chill", ignoreCase = true) -> "acoustic mellow lofi vocal songs official audio"
                        else -> "trending hit songs $currentYear official audio"
                    }
                    candidates += PlannedShelfSpec(
                        cacheKey = "dyn_chip_${ArtistIdentityNormalizer.canonicalKey(category)}_${targetLang.name.lowercase()}",
                        shelfId = "shelf_chip_${ArtistIdentityNormalizer.canonicalKey(category)}_${targetLang.name.lowercase()}",
                        title = if (batch == 0) "$category in ${targetLang.displayName}" else "${targetLang.displayName} $category",
                        subtitle = "Curated ${targetLang.displayName} music matching $category",
                        type = if (category.equals("Trending", ignoreCase = true)) {
                            DiscoveryShelfType.TRENDING_PREFERRED
                        } else {
                            DiscoveryShelfType.MOOD_MIX
                        },
                        query = "${targetLang.searchPrefix} $querySuffix",
                        limit = 18,
                        language = targetLang,
                        ttlMs = if (category == "Trending") PlannedShelfSpec.TRENDING_TTL_MS else PlannedShelfSpec.DEFAULT_PERSONALIZED_TTL_MS
                    )
                }
            }
        }

        return candidates.filter { spec ->
            !profile.dismissedShelfIds.contains(spec.shelfId) &&
                !alreadyPlannedKeys.contains(spec.cacheKey)
        }
    }

    fun computeBalancedLanguagePool(profile: PersonalizedTasteProfile): List<MusicLanguage> =
        computeRelevantLanguagePool(profile)
}
