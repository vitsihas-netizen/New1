package com.example.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.example.model.SolverConfig
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.solverDataStore: DataStore<Preferences> by preferencesDataStore(name = "solver_settings")

class SettingsRepository(private val context: Context) {

    private object Keys {
        val TAP_DELAY_MS = longPreferencesKey("tap_delay_ms")
        val TAP_DURATION_MS = longPreferencesKey("tap_duration_ms")
        val TOP_CROP_PERCENT = floatPreferencesKey("top_crop_percent")
        val BOTTOM_CROP_PERCENT = floatPreferencesKey("bottom_crop_percent")
        val SIDE_CROP_PERCENT = floatPreferencesKey("side_crop_percent")
        val DARK_THRESHOLD = intPreferencesKey("dark_threshold")
        val REVERIFY_EVERY_N = intPreferencesKey("reverify_every_n")
        val SHOW_DEBUG_OVERLAY = booleanPreferencesKey("show_debug_overlay")
        val AUTO_CONTINUE_NEXT_BATCH = booleanPreferencesKey("auto_continue_next_batch")
    }

    val configFlow: Flow<SolverConfig> = context.solverDataStore.data.map { prefs ->
        SolverConfig(
            tapDelayMs = prefs[Keys.TAP_DELAY_MS] ?: 260L,
            tapDurationMs = prefs[Keys.TAP_DURATION_MS] ?: 35L,
            topCropPercent = prefs[Keys.TOP_CROP_PERCENT] ?: 0.17f,
            bottomCropPercent = prefs[Keys.BOTTOM_CROP_PERCENT] ?: 0.78f,
            sideCropPercent = prefs[Keys.SIDE_CROP_PERCENT] ?: 0.02f,
            darkThreshold = prefs[Keys.DARK_THRESHOLD] ?: 0,
            reverifyEveryN = prefs[Keys.REVERIFY_EVERY_N] ?: 20,
            showDebugOverlay = prefs[Keys.SHOW_DEBUG_OVERLAY] ?: false,
            autoContinueNextBatch = prefs[Keys.AUTO_CONTINUE_NEXT_BATCH] ?: true
        )
    }

    suspend fun updateConfig(transform: (SolverConfig) -> SolverConfig) {
        context.solverDataStore.edit { prefs ->
            val current = SolverConfig(
                tapDelayMs = prefs[Keys.TAP_DELAY_MS] ?: 260L,
                tapDurationMs = prefs[Keys.TAP_DURATION_MS] ?: 35L,
                topCropPercent = prefs[Keys.TOP_CROP_PERCENT] ?: 0.17f,
                bottomCropPercent = prefs[Keys.BOTTOM_CROP_PERCENT] ?: 0.78f,
                sideCropPercent = prefs[Keys.SIDE_CROP_PERCENT] ?: 0.02f,
                darkThreshold = prefs[Keys.DARK_THRESHOLD] ?: 0,
                reverifyEveryN = prefs[Keys.REVERIFY_EVERY_N] ?: 20,
                showDebugOverlay = prefs[Keys.SHOW_DEBUG_OVERLAY] ?: false,
                autoContinueNextBatch = prefs[Keys.AUTO_CONTINUE_NEXT_BATCH] ?: true
            )
            val updated = transform(current)
            prefs[Keys.TAP_DELAY_MS] = updated.tapDelayMs
            prefs[Keys.TAP_DURATION_MS] = updated.tapDurationMs
            prefs[Keys.TOP_CROP_PERCENT] = updated.topCropPercent
            prefs[Keys.BOTTOM_CROP_PERCENT] = updated.bottomCropPercent
            prefs[Keys.SIDE_CROP_PERCENT] = updated.sideCropPercent
            prefs[Keys.DARK_THRESHOLD] = updated.darkThreshold
            prefs[Keys.REVERIFY_EVERY_N] = updated.reverifyEveryN
            prefs[Keys.SHOW_DEBUG_OVERLAY] = updated.showDebugOverlay
            prefs[Keys.AUTO_CONTINUE_NEXT_BATCH] = updated.autoContinueNextBatch
        }
    }
}
