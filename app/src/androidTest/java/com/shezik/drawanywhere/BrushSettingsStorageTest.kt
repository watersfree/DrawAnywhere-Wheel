package com.shezik.drawanywhere

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import com.shezik.drawanywhere.model.BrushSettings
import com.shezik.drawanywhere.model.BrushStyle
import com.shezik.drawanywhere.model.PenType
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Use a real file, isolated from the installed app's settings, across cold opens. */
class BrushSettingsStorageTest {
    @get:Rule val folder = TemporaryFolder()

    private suspend fun openStore(block: suspend (DataStore<Preferences>) -> Unit) {
        val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
        try {
            block(PreferenceDataStoreFactory.create(scope = scope) {
                folder.root.resolve("brushes.preferences_pb")
            })
        } finally {
            scope.coroutineContext.job.cancelAndJoin()
        }
    }

    @Test fun sixSettingsSurviveReopenAndAnEditToJustOneBrush() = runBlocking {
        val configs = defaultPenConfigs().toMutableMap()
        for ((i, type) in listOf(PenType.Pen, PenType.Laser).withIndex()) {
            var config = configs.getValue(type)
            for ((j, style) in BrushStyle.entries.withIndex()) {
                val index = i * 3 + j
                config = config.copy(brush = style).withSettings(5.5f + index, 0.25f + 0.1f * index)
            }
            configs[type] = config.copy(brush = if (i == 0) BrushStyle.Brush else BrushStyle.Ink)
        }
        openStore { PreferencesManager(it).saveUiState(UiState(penConfigs = configs)) }
        openStore {
            val prefs = PreferencesManager(it)
            val restored = prefs.getSavedUiState()
            assertEquals(configs, restored.penConfigs)
            configs[PenType.Pen] = restored.currentPenConfig.withSettings(alpha = 0.91f)
            prefs.saveUiState(restored.copy(penConfigs = configs))
        }
        openStore { assertEquals(configs, PreferencesManager(it).getSavedUiState().penConfigs) }
    }

    @Test fun oldSharedSliderValuesMigrateOnlyOnce() = runBlocking {
        openStore { store ->
            store.edit {
                it[stringPreferencesKey("Pen_brush")] = "Fixed"
                it[floatPreferencesKey("Pen_width")] = 12.5f
                it[floatPreferencesKey("Pen_alpha")] = 0.67f
                it[stringPreferencesKey("Laser_brush")] = "Dynamic"
                it[floatPreferencesKey("Laser_width")] = 20.5f
                it[floatPreferencesKey("Laser_alpha")] = 0.75f
            }
        }
        openStore {
            val prefs = PreferencesManager(it)
            val state = prefs.getSavedUiState()
            val pen = state.currentPenConfig
            assertEquals(BrushStyle.Dynamic, pen.brush)
            assertEquals(BrushSettings(12.5f, 0.67f), pen.brushSettings[BrushStyle.Ink])
            assertEquals(BrushSettings(20.5f, 0.75f),
                state.penConfigs.getValue(PenType.Laser).brushSettings[BrushStyle.Dynamic])
            prefs.saveUiState(state.copy(penConfigs = state.penConfigs +
                (PenType.Pen to pen.copy(brush = BrushStyle.Ink).withSettings(width = 11f))))
        }
        openStore {
            val pen = PreferencesManager(it).getSavedUiState().currentPenConfig
            assertEquals(BrushStyle.Ink, pen.brush)
            assertEquals(11f, pen.width)
            assertEquals(0.67f, pen.alpha)
        }
    }
}
