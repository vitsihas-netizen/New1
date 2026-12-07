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
        val BOX_LEFT = floatPreferencesKey("box_left")
        val BOX_TOP = floatPreferencesKey("box_top")
        val BOX_RIGHT = floatPreferencesKey("box_right")
        val BOX_BOTTOM = floatPreferencesKey("box_bottom")
        val AUTO_RESIZE_BOX = booleanPreferencesKey("auto_resize_box")
        val DARK_THRESHOLD = intPreferencesKey("dark_threshold")
        val REVERIFY_EVERY_N = intPreferencesKey("reverify_every_n")
        val SHOW_DEBUG_OVERLAY = booleanPreferencesKey("show_debug_overlay")
        val AUTO_CONTINUE_NEXT_BATCH = booleanPreferencesKey("auto_continue_next_batch")
        val AUTO_PLAY_NEXT_LEVEL = booleanPreferencesKey("auto_play_next_level")
        val NEXT_LEVEL_WAIT_SEC = intPreferencesKey("next_level_wait_sec")
        val CONFIG_VERSION = intPreferencesKey("config_version")
    }

    val configFlow: Flow<SolverConfig> = context.applicationContext.solverDataStore.data.map { prefs ->
        val migrated = (prefs[Keys.CONFIG_VERSION] ?: 0) >= 3
        SolverConfig(
            tapDelayMs = if (migrated) (prefs[Keys.TAP_DELAY_MS] ?: 85L) else 85L,
            tapDurationMs = if (migrated) (prefs[Keys.TAP_DURATION_MS] ?: 28L) else 28L,
            boxLeft = prefs[Keys.BOX_LEFT] ?: 0.02f,
            boxTop = prefs[Keys.BOX_TOP] ?: 0.16f,
            boxRight = prefs[Keys.BOX_RIGHT] ?: 0.98f,
            boxBottom = prefs[Keys.BOX_BOTTOM] ?: 0.83f,
            autoResizeBox = prefs[Keys.AUTO_RESIZE_BOX] ?: true,
            darkThreshold = prefs[Keys.DARK_THRESHOLD] ?: 0,
            reverifyEveryN = if (migrated) (prefs[Keys.REVERIFY_EVERY_N] ?: 0) else 0,
            showDebugOverlay = prefs[Keys.SHOW_DEBUG_OVERLAY] ?: false,
            autoContinueNextBatch = prefs[Keys.AUTO_CONTINUE_NEXT_BATCH] ?: true,
            autoPlayNextLevel = prefs[Keys.AUTO_PLAY_NEXT_LEVEL] ?: true,
            nextLevelWaitSec = (prefs[Keys.NEXT_LEVEL_WAIT_SEC] ?: 5).coerceIn(1, 15)
        )
    }

    suspend fun updateConfig(transform: (SolverConfig) -> SolverConfig) {
        context.applicationContext.solverDataStore.edit { prefs ->
            val migrated = (prefs[Keys.CONFIG_VERSION] ?: 0) >= 3
            val current = SolverConfig(
                tapDelayMs = if (migrated) (prefs[Keys.TAP_DELAY_MS] ?: 85L) else 85L,
                tapDurationMs = if (migrated) (prefs[Keys.TAP_DURATION_MS] ?: 28L) else 28L,
                boxLeft = prefs[Keys.BOX_LEFT] ?: 0.02f,
                boxTop = prefs[Keys.BOX_TOP] ?: 0.16f,
                boxRight = prefs[Keys.BOX_RIGHT] ?: 0.98f,
                boxBottom = prefs[Keys.BOX_BOTTOM] ?: 0.83f,
                autoResizeBox = prefs[Keys.AUTO_RESIZE_BOX] ?: true,
                darkThreshold = prefs[Keys.DARK_THRESHOLD] ?: 0,
                reverifyEveryN = if (migrated) (prefs[Keys.REVERIFY_EVERY_N] ?: 0) else 0,
                showDebugOverlay = prefs[Keys.SHOW_DEBUG_OVERLAY] ?: false,
                autoContinueNextBatch = prefs[Keys.AUTO_CONTINUE_NEXT_BATCH] ?: true,
                autoPlayNextLevel = prefs[Keys.AUTO_PLAY_NEXT_LEVEL] ?: true,
                nextLevelWaitSec = (prefs[Keys.NEXT_LEVEL_WAIT_SEC] ?: 5).coerceIn(1, 15)
            )
            val updated = transform(current)
            prefs[Keys.TAP_DELAY_MS] = updated.tapDelayMs
            prefs[Keys.TAP_DURATION_MS] = updated.tapDurationMs
            prefs[Keys.BOX_LEFT] = updated.boxLeft
            prefs[Keys.BOX_TOP] = updated.boxTop
            prefs[Keys.BOX_RIGHT] = updated.boxRight
            prefs[Keys.BOX_BOTTOM] = updated.boxBottom
            prefs[Keys.AUTO_RESIZE_BOX] = updated.autoResizeBox
            prefs[Keys.DARK_THRESHOLD] = updated.darkThreshold
            prefs[Keys.REVERIFY_EVERY_N] = updated.reverifyEveryN
            prefs[Keys.SHOW_DEBUG_OVERLAY] = updated.showDebugOverlay
            prefs[Keys.AUTO_CONTINUE_NEXT_BATCH] = updated.autoContinueNextBatch
            prefs[Keys.AUTO_PLAY_NEXT_LEVEL] = updated.autoPlayNextLevel
            prefs[Keys.NEXT_LEVEL_WAIT_SEC] = updated.nextLevelWaitSec.coerceIn(1, 15)
            prefs[Keys.CONFIG_VERSION] = 3
        }
    }
}
