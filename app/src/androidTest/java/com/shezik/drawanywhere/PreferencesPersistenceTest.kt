package com.shezik.drawanywhere

import androidx.compose.ui.geometry.Offset
import androidx.test.platform.app.InstrumentationRegistry
import com.shezik.drawanywhere.model.BrushStyle
import com.shezik.drawanywhere.model.PenType
import com.shezik.drawanywhere.view.toolbar.ToolbarOrientation
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

class PreferencesPersistenceTest {

    private val appContext get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Test
    fun uiStateSaveAndLoadRoundTrip() = runTest {
        val prefs = PreferencesManager(appContext)
        val original = UiState(
            canvasVisible = false,
            autoClearCanvas = true,
            visibleOnStart = false,
            currentPenType = PenType.StrokeEraser,
            toolbarOrientation = ToolbarOrientation.VERTICAL,
            firstDrawerOpen = false
        )
        prefs.saveUiState(original)
        val restored = prefs.getSavedUiState()

        assertEquals(original.canvasVisible, restored.canvasVisible)
        assertEquals(original.autoClearCanvas, restored.autoClearCanvas)
        assertEquals(original.currentPenType, restored.currentPenType)
        assertEquals(original.toolbarOrientation, restored.toolbarOrientation)
        assertEquals(original.firstDrawerOpen, restored.firstDrawerOpen)
        // Note: canvasPassthrough is NOT persisted (transient state)
    }

    @Test
    fun penAndLaserStylesRoundTripIndependently() = runTest {
        val prefs = PreferencesManager(appContext)
        val original = prefs.getSavedUiState()
        val configs = defaultPenConfigs().toMutableMap()
        configs[PenType.Pen] = configs.getValue(PenType.Pen).copy(brush = BrushStyle.Dynamic)
        configs[PenType.Laser] = configs.getValue(PenType.Laser).copy(brush = BrushStyle.Brush)
        try {
            prefs.saveUiState(UiState(penConfigs = configs))
            val state = prefs.getSavedUiState()
            assertEquals(BrushStyle.Dynamic, state.penConfigs.getValue(PenType.Pen).brush)
            assertEquals(BrushStyle.Brush, state.penConfigs.getValue(PenType.Laser).brush)
            assertEquals(BrushStyle.Dynamic, state.penConfigs.getValue(PenType.Rectangle).brush)
        } finally {
            prefs.saveUiState(original)
        }
    }

    @Test
    fun serviceStateSaveAndLoadRoundTrip() = runTest {
        val prefs = PreferencesManager(appContext)
        val original = ServiceState(toolbarPosition = Offset(123f, 456f))
        prefs.saveServiceState(original)
        val restored = prefs.getSavedServiceState()

        assertEquals(original.toolbarPosition.x, restored.toolbarPosition.x)
        assertEquals(original.toolbarPosition.y, restored.toolbarPosition.y)
        // Note: toolbarActive is NOT persisted (transient state)
    }

    @Test
    fun defaultStateIsReturnedWhenFresh() = runTest {
        val prefs = PreferencesManager(appContext)
        val state = prefs.getSavedUiState()

        assertTrue(state.canvasVisible)
        assertFalse(state.canvasPassthrough)
        assertEquals(PenType.Pen, state.currentPenType)
        assertEquals(ToolbarOrientation.WHEEL, state.toolbarOrientation)
    }
}
