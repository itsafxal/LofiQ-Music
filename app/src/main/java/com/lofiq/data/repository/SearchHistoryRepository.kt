package com.lofiq.data.repository

import android.content.Context
import androidx.annotation.VisibleForTesting
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStoreFile
import com.lofiq.core.model.RecentSearchItem
import com.lofiq.core.model.Song
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class SearchHistoryRepository @VisibleForTesting internal constructor(
    private val dataStore: DataStore<Preferences>,
    private val json: Json
) {
    @Inject
    constructor(
        @ApplicationContext context: Context,
        json: Json
    ) : this(
        dataStore = PreferenceDataStoreFactory.create(
            scope = CoroutineScope(Dispatchers.IO + SupervisorJob()),
            produceFile = { context.preferencesDataStoreFile("lofiq_search_history") }
        ),
        json = json
    )

    companion object {
        const val MAX_HISTORY_ITEMS = 25
        internal val LEGACY_SEARCH_QUERIES_KEY = stringPreferencesKey("recent_search_queries")
        internal val RECENT_SEARCH_ITEMS_KEY = stringPreferencesKey("recent_search_items_v2")
    }

    val recentSearches: Flow<List<RecentSearchItem>> = dataStore.data
        .catch { exception ->
            if (exception is IOException) emit(emptyPreferences()) else throw exception
        }
        .map { prefs -> decodeItems(prefs) }

    suspend fun addSong(song: Song) {
        val sanitizedSong = song.copy(lyrics = null)
        val entry = RecentSearchItem.SongEntry(
            song = sanitizedSong,
            timestampMs = System.currentTimeMillis()
        )
        dataStore.edit { prefs ->
            val existing = decodeItems(prefs)
            val updated = (listOf(entry) + existing.filterNot { it.historyKey == entry.historyKey })
                .take(MAX_HISTORY_ITEMS)
            persistItems(prefs, updated)
        }
    }

    suspend fun addQuery(query: String) {
        val trimmed = query.trim()
        if (trimmed.length < 2) return

        val entry = RecentSearchItem.QueryEntry(
            query = trimmed,
            timestampMs = System.currentTimeMillis()
        )
        dataStore.edit { prefs ->
            val existing = decodeItems(prefs)
            // Deduplicate and collapse partial prefix fragments only among QueryEntry items;
            // never remove saved SongEntry items when a text query is submitted.
            val updated = (listOf(entry) + existing.filterNot { item ->
                item is RecentSearchItem.QueryEntry && (
                    item.query.equals(trimmed, ignoreCase = true) ||
                    (trimmed.startsWith(item.query, ignoreCase = true) && item.query.length < trimmed.length) ||
                    (item.query.startsWith(trimmed, ignoreCase = true) && trimmed.length < item.query.length)
                )
            }).take(MAX_HISTORY_ITEMS)
            persistItems(prefs, updated)
        }
    }

    suspend fun removeItem(historyKey: String) {
        dataStore.edit { prefs ->
            val existing = decodeItems(prefs)
            val updated = existing.filterNot { it.historyKey == historyKey }
            persistItems(prefs, updated)
        }
    }

    suspend fun removeQuery(query: String) {
        removeItem("query:${query.trim().lowercase()}")
    }

    suspend fun clearHistory() {
        dataStore.edit { prefs ->
            // Persist an explicit empty list so legacy migration never re-imports deleted queries.
            prefs[RECENT_SEARCH_ITEMS_KEY] = json.encodeToString(emptyList<RecentSearchItem>())
            prefs.remove(LEGACY_SEARCH_QUERIES_KEY)
        }
    }

    private fun decodeItems(prefs: Preferences): List<RecentSearchItem> {
        val v2Raw = prefs[RECENT_SEARCH_ITEMS_KEY]
        if (v2Raw != null) {
            return runCatching {
                json.decodeFromString<List<RecentSearchItem>>(v2Raw)
                    .distinctBy { it.historyKey }
                    .take(MAX_HISTORY_ITEMS)
            }.getOrDefault(emptyList())
        }

        // Migrate legacy plain-text search history seamlessly on first read
        val legacyRaw = prefs[LEGACY_SEARCH_QUERIES_KEY] ?: return emptyList()
        return runCatching {
            val legacyList = json.decodeFromString<List<String>>(legacyRaw)
            val cleaned = legacyList.filter { item ->
                item.isNotBlank() && legacyList.none { other ->
                    other.length > item.length && other.startsWith(item, ignoreCase = true)
                }
            }
            val baseTime = System.currentTimeMillis()
            cleaned.mapIndexed { index, q ->
                RecentSearchItem.QueryEntry(
                    query = q.trim(),
                    timestampMs = baseTime - index
                )
            }
                .distinctBy { it.historyKey }
                .take(MAX_HISTORY_ITEMS)
        }.getOrDefault(emptyList())
    }

    private fun persistItems(
        prefs: androidx.datastore.preferences.core.MutablePreferences,
        items: List<RecentSearchItem>
    ) {
        prefs[RECENT_SEARCH_ITEMS_KEY] = json.encodeToString(items)
        prefs.remove(LEGACY_SEARCH_QUERIES_KEY)
    }
}
