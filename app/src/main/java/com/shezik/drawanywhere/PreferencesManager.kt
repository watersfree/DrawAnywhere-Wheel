/*
DrawAnywhere: An Android application that lets you draw on top of other apps.
Copyright (C) 2025-2026 shezik

This program is free software: you can redistribute it and/or modify it under the
terms of the GNU Affero General Public License as published by the Free Software
Foundation, either version 3 of the License, or any later version.

This program is distributed in the hope that it will be useful, but WITHOUT ANY
WARRANTY; without even the implied warranty of MERCHANTABILITY or FITNESS FOR A
PARTICULAR PURPOSE. See the GNU Affero General Public License for more details.

You should have received a copy of the GNU Affero General Public License along
with this program. If not, see <https://www.gnu.org/licenses/>.
 */

package com.shezik.drawanywhere

import android.content.Context
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import com.shezik.drawanywhere.model.BrushSettings
import com.shezik.drawanywhere.model.BrushStyle
import com.shezik.drawanywhere.model.PenConfig
import com.shezik.drawanywhere.model.PenType
import com.shezik.drawanywhere.view.toolbar.ToolbarEdge
import com.shezik.drawanywhere.view.toolbar.ToolbarOrientation
import androidx.compose.ui.graphics.toArgb
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.first

val Context.dataStore: DataStore<Preferences> by preferencesDataStore(name = "settings")

class PreferencesManager(private val store: DataStore<Preferences>) {
    constructor(context: Context) : this(context.dataStore)

    private object PreferencesKeys {
        val CURRENT_PEN_TYPE = stringPreferencesKey("current_pen_type")
        val TOOLBAR_POSITION_X = floatPreferencesKey("toolbar_position_x")
        val TOOLBAR_POSITION_Y = floatPreferencesKey("toolbar_position_y")
        val SNAP_TO_EDGE = booleanPreferencesKey("snap_to_edge")
        val AUTO_HIDE_DOCKED_WHEEL = booleanPreferencesKey("auto_hide_docked_wheel")
        val DOCKED_EDGE = stringPreferencesKey("docked_edge")
        val TOOLBAR_ORIENTATION = stringPreferencesKey("toolbar_orientation")
        val AUTO_CLEAR_CANVAS = booleanPreferencesKey("auto_clear_canvas")
        val VISIBLE_ON_START = booleanPreferencesKey("visible_on_start")
        val FINGER_DRAWING_ENABLED = booleanPreferencesKey("finger_drawing_enabled")
        val RECENT_COLORS = stringPreferencesKey("recent_colors")

        // Pen-specific keys (for saving multiple pens)
        fun brushKey(penType: PenType) = stringPreferencesKey("${penType.name}_brush")
        fun penColorKey(penType: PenType) = intPreferencesKey("${penType.name}_color")
        fun penWidthKey(penType: PenType) = floatPreferencesKey("${penType.name}_width")
        fun penAlphaKey(penType: PenType) = floatPreferencesKey("${penType.name}_alpha")
        fun brushWidthKey(type: PenType, style: BrushStyle) =
            floatPreferencesKey("${type.name}_${style.storageName}_width")
        fun brushAlphaKey(type: PenType, style: BrushStyle) =
            floatPreferencesKey("${type.name}_${style.storageName}_alpha")
    }

    private inline fun <reified T : Enum<T>> getEnumValueOrDefault(
        value: String?,
        defaultValue: T
    ): T {
        if (value == null) return defaultValue
        return try {
            enumValueOf<T>(value)
        } catch (_: IllegalArgumentException) {
            defaultValue
        }
    }

    private fun readPenConfig(prefs: Preferences, defaults: PenConfig): PenConfig {
        val type = defaults.penType
        val width = prefs[PreferencesKeys.penWidthKey(type)]
        val alpha = prefs[PreferencesKeys.penAlphaKey(type)]
        if (type.isEraser) return defaults.withSettings(width = width ?: defaults.width)

        val color = prefs[PreferencesKeys.penColorKey(type)]?.let { Color(it) } ?: defaults.color
        if (!type.supportsBrush) {
            return defaults.copy(color = color).withSettings(width ?: defaults.width, alpha ?: defaults.alpha)
        }

        // Through wheel.3 each tool had one shared pair. Keep it with the brush
        // that was in use and make Dynamic the initial selection on upgrade.
        val legacy = width != null || alpha != null
        val savedName = prefs[PreferencesKeys.brushKey(type)]
        val savedBrush = BrushStyle.entries.firstOrNull { it.storageName == savedName }
            ?: if (legacy) BrushStyle.Ink else defaults.brush
        val settings = BrushStyle.entries.associateWith { style ->
            val fallback = if (legacy && style == savedBrush)
                BrushSettings(width ?: defaults.width, alpha ?: defaults.alpha)
            else defaults.brushSettings.getValue(style)
            BrushSettings(
                width = (prefs[PreferencesKeys.brushWidthKey(type, style)] ?: fallback.width).coerceIn(1f, style.maxWidth),
                alpha = prefs[PreferencesKeys.brushAlphaKey(type, style)] ?: fallback.alpha,
            )
        }
        return defaults.copy(color = color, brush = if (legacy) defaults.brush else savedBrush,
            brushSettings = settings)
    }

    suspend fun getSavedUiState(): UiState {
        val preferences = store.data.first()
        val defaultUiState = UiState()

        val currentPenType = getEnumValueOrDefault<PenType>(
            preferences[PreferencesKeys.CURRENT_PEN_TYPE],
            defaultUiState.currentPenType)

        val penConfigs = defaultUiState.penConfigs.mapValues { (_, defaults) ->
            readPenConfig(preferences, defaults)
        }

        val visibleOnStart = preferences[PreferencesKeys.VISIBLE_ON_START] ?: defaultUiState.visibleOnStart
        val fingerDrawingEnabled = preferences[PreferencesKeys.FINGER_DRAWING_ENABLED] ?: defaultUiState.fingerDrawingEnabled
        val recentColorsStr = preferences[PreferencesKeys.RECENT_COLORS] ?: ""
        val recentColors = if (recentColorsStr.isNotEmpty())
            recentColorsStr.split(",").mapNotNull { s ->
                try { Color(s.toLong(16).toInt()) } catch (_: Exception) { null }
            }
        else emptyList()

        return UiState(
            currentPenType = currentPenType,
            penConfigs = penConfigs,
            toolbarOrientation = getEnumValueOrDefault<ToolbarOrientation>(
                preferences[PreferencesKeys.TOOLBAR_ORIENTATION],
                defaultUiState.toolbarOrientation),
            autoClearCanvas = preferences[PreferencesKeys.AUTO_CLEAR_CANVAS] ?: defaultUiState.autoClearCanvas,

            visibleOnStart = visibleOnStart,
            fingerDrawingEnabled = fingerDrawingEnabled,
            snapToEdge = preferences[PreferencesKeys.SNAP_TO_EDGE] ?: defaultUiState.snapToEdge,
            autoHideDockedWheel = preferences[PreferencesKeys.AUTO_HIDE_DOCKED_WHEEL] ?: false,
            recentColors = recentColors,
            canvasVisible = visibleOnStart,
            firstDrawerOpen = visibleOnStart
        )
    }

    suspend fun saveUiState(uiState: UiState) {
        store.edit { preferences ->
            preferences[PreferencesKeys.CURRENT_PEN_TYPE] = uiState.currentPenType.name
            preferences[PreferencesKeys.TOOLBAR_ORIENTATION] = uiState.toolbarOrientation.name
            preferences[PreferencesKeys.AUTO_CLEAR_CANVAS] = uiState.autoClearCanvas
            preferences[PreferencesKeys.VISIBLE_ON_START] = uiState.visibleOnStart
            preferences[PreferencesKeys.FINGER_DRAWING_ENABLED] = uiState.fingerDrawingEnabled
            preferences[PreferencesKeys.SNAP_TO_EDGE] = uiState.snapToEdge
            preferences[PreferencesKeys.AUTO_HIDE_DOCKED_WHEEL] = uiState.autoHideDockedWheel
            preferences[PreferencesKeys.RECENT_COLORS] = uiState.recentColors.joinToString(",") { it.toArgb().toString(16).padStart(8, '0') }

            // Save each pen's configuration
            for ((penType, config) in uiState.penConfigs) {
                if (!penType.isEraser) {
                    preferences[PreferencesKeys.penColorKey(penType)] = config.color.toArgb()
                }
                if (penType.supportsBrush) {
                    preferences[PreferencesKeys.brushKey(penType)] = config.brush.storageName
                    for ((style, settings) in config.brushSettings) {
                        preferences[PreferencesKeys.brushWidthKey(penType, style)] = settings.width
                        preferences[PreferencesKeys.brushAlphaKey(penType, style)] = settings.alpha
                    }
                    // Retire the shared keys atomically with the new per-brush values.
                    preferences.remove(PreferencesKeys.penWidthKey(penType))
                    preferences.remove(PreferencesKeys.penAlphaKey(penType))
                } else {
                    preferences[PreferencesKeys.penWidthKey(penType)] = config.width
                    if (!penType.isEraser) preferences[PreferencesKeys.penAlphaKey(penType)] = config.alpha
                }
            }
        }
    }

    suspend fun getSavedServiceState(): ServiceState {
        val preferences = store.data.first()
        val defaultServiceState = ServiceState()

        return ServiceState(
            dockedEdge = ToolbarEdge.entries.firstOrNull { it.name == preferences[PreferencesKeys.DOCKED_EDGE] },
            toolbarPosition = Offset(
                x = preferences[PreferencesKeys.TOOLBAR_POSITION_X] ?: defaultServiceState.toolbarPosition.x,
                y = preferences[PreferencesKeys.TOOLBAR_POSITION_Y] ?: defaultServiceState.toolbarPosition.y
            )
        )
    }

    suspend fun saveServiceState(serviceState: ServiceState) {
        store.edit { preferences ->
            preferences[PreferencesKeys.TOOLBAR_POSITION_X] = serviceState.toolbarPosition.x
            preferences[PreferencesKeys.TOOLBAR_POSITION_Y] = serviceState.toolbarPosition.y
            if (serviceState.dockedEdge == null) preferences.remove(PreferencesKeys.DOCKED_EDGE)
            else preferences[PreferencesKeys.DOCKED_EDGE] = serviceState.dockedEdge.name
        }
    }
}
