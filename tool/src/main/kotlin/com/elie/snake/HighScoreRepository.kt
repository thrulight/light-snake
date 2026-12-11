package com.elie.snake

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

class HighScoreRepository(private val dataStore: DataStore<Preferences>) {
    private val bestScoreKey = intPreferencesKey("best_score")
    private val keypadEnabledKey = booleanPreferencesKey("keypad_enabled")
    private val goThroughWallsKey = booleanPreferencesKey("go_through_walls")
    private val remainingPlayMillisKey = longPreferencesKey("remaining_play_millis")
    private val cooldownEndEpochMillisKey = longPreferencesKey("cooldown_end_epoch_millis")

    val bestScoreFlow: Flow<Int> = dataStore.data
        .map { prefs -> prefs[bestScoreKey] ?: 0 }

    val keypadEnabledFlow: Flow<Boolean> = dataStore.data
        .map { prefs -> prefs[keypadEnabledKey] ?: false }

    val goThroughWallsFlow: Flow<Boolean> = dataStore.data
        .map { prefs -> prefs[goThroughWallsKey] ?: false }

    val remainingPlayMillisFlow: Flow<Long> = dataStore.data
        .map { prefs -> prefs[remainingPlayMillisKey] ?: MAX_PLAY_MILLIS }

    val cooldownEndEpochMillisFlow: Flow<Long> = dataStore.data
        .map { prefs -> prefs[cooldownEndEpochMillisKey] ?: 0L }

    suspend fun saveBestScore(score: Int) {
        dataStore.edit { prefs ->
            val current = prefs[bestScoreKey] ?: 0
            if (score > current) {
                prefs[bestScoreKey] = score
            }
        }
    }

    suspend fun saveKeypadEnabled(enabled: Boolean) {
        dataStore.edit { prefs ->
            prefs[keypadEnabledKey] = enabled
        }
    }

    suspend fun saveGoThroughWalls(enabled: Boolean) {
        dataStore.edit { prefs ->
            prefs[goThroughWallsKey] = enabled
        }
    }

    suspend fun saveTimerState(remainingPlayMillis: Long, cooldownEndEpochMillis: Long) {
        dataStore.edit { prefs ->
            prefs[remainingPlayMillisKey] = remainingPlayMillis
            prefs[cooldownEndEpochMillisKey] = cooldownEndEpochMillis
        }
    }
}