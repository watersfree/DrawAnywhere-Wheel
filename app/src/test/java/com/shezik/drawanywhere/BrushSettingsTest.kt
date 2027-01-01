package com.shezik.drawanywhere

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.preferencesOf
import androidx.datastore.preferences.core.stringPreferencesKey
import com.shezik.drawanywhere.model.BrushSettings
import com.shezik.drawanywhere.model.BrushStyle
import com.shezik.drawanywhere.model.PenConfig
import com.shezik.drawanywhere.model.PenType
import com.shezik.drawanywhere.model.StrokeModifier
import com.shezik.drawanywhere.view.toolbar.ToolbarEdge
import com.shezik.drawanywhere.view.toolbar.ToolbarOrientation
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class BrushSettingsTest {
    private val store = object : DataStore<Preferences> {
        override val data = MutableStateFlow(emptyPreferences())
        override suspend fun updateData(transform: suspend (Preferences) -> Preferences): Preferences =
            transform(data.value).also { data.value = it }
    }
    private val prefs = PreferencesManager(store)
    private val pens = listOf(PenType.Pen, PenType.Laser)

    @Before fun setup() = Dispatchers.setMain(StandardTestDispatcher())
    @After fun teardown() = Dispatchers.resetMain()

    @Test fun hiddenEyeWaitsForIdleEvenWithoutAutomaticWheelHiding() = runTest {
        for (expanded in listOf(false, true)) {
            val vm = DrawViewModel(DrawController(PenConfig()), prefs,
                UiState(snapToEdge = true, secondDrawerOpen = expanded),
                ServiceState(dockedEdge = ToolbarEdge.LEFT), {})
            fun edge() = vm.serviceState.value.placementEdge(vm.uiState.value)
            vm.onEyeClick()
            assertFalse(vm.uiState.value.canvasVisible)
            assertNull(edge())
            assertEquals(ToolbarEdge.LEFT, vm.serviceState.value.dockedEdge)
            advanceTimeBy(2999)
            assertNull(edge())
            advanceTimeBy(1)
            runCurrent()
            assertEquals(ToolbarEdge.LEFT, edge())
            assertFalse(vm.uiState.value.canvasVisible)
            vm.onEyeClick()
            assertTrue(vm.uiState.value.canvasVisible)
            assertEquals(expanded, vm.uiState.value.secondDrawerOpen)
            vm.onServiceStopped()
        }
    }

    @Test fun touchingOrHoveringTheHiddenEyeRestartsTheWholeDelay() = runTest {
        val vm = DrawViewModel(DrawController(PenConfig()), prefs, UiState(snapToEdge = true),
            ServiceState(dockedEdge = ToolbarEdge.RIGHT), {})
        fun edge() = vm.serviceState.value.placementEdge(vm.uiState.value)
        vm.onEyeClick()
        advanceTimeBy(2500)
        vm.onToolbarPressChanged(true)
        vm.onDismissDragStart()
        advanceTimeBy(5000)
        assertNull(edge())
        assertTrue(vm.onDismissDragEnd())
        vm.onToolbarPressChanged(false)
        advanceTimeBy(2999)
        assertNull(edge())
        vm.onWheelHover(true, true)
        advanceTimeBy(5000)
        assertNull(edge())
        assertFalse(vm.uiState.value.canvasVisible)
        vm.onWheelHover(false, false)
        advanceTimeBy(2999)
        assertNull(edge())
        advanceTimeBy(2)
        assertEquals(ToolbarEdge.RIGHT, edge())
        vm.onServiceStopped()
    }

    @Test fun reopeningOrDraggingTheEyeCancelsThePreviousDock() = runTest {
        val vm = DrawViewModel(DrawController(PenConfig()), prefs,
            UiState(snapToEdge = true, autoHideDockedWheel = true),
            ServiceState(dockedEdge = ToolbarEdge.TOP), {}, nearbyEdge = { ToolbarEdge.RIGHT })
        fun edge() = vm.serviceState.value.placementEdge(vm.uiState.value)
        vm.onEyeClick()
        advanceTimeBy(2400)
        vm.onToolbarPressChanged(true)
        vm.onEyeClick()
        vm.onToolbarPressChanged(false)
        advanceTimeBy(1000)
        assertTrue(vm.uiState.value.canvasVisible)
        assertEquals(WheelMode.FULL, vm.serviceState.value.wheelMode)
        assertEquals(ToolbarEdge.TOP, edge())
        vm.onEyeClick()
        vm.onToolbarPressChanged(true)
        vm.onDismissDragStart()
        vm.updateToolbarPosition(Offset(500f, 300f))
        assertTrue(vm.onDismissDragEnd())
        vm.onToolbarPressChanged(false)
        advanceTimeBy(2999)
        assertNull(edge())
        advanceTimeBy(2)
        assertEquals(ToolbarEdge.RIGHT, edge())
        vm.setSnapToEdge(false)
        assertNull(edge())
        vm.onServiceStopped()
    }

    @Test fun dockedNineButtonWheelSleepsWithoutTouchingCanvasOrLosingExpansion() = runTest {
        val controller = DrawController(PenConfig())
        val vm = DrawViewModel(controller, prefs, UiState(autoClearCanvas = true), ServiceState(),
            stopService = {}, nearbyEdge = { ToolbarEdge.LEFT })
        fun waitForIdle() {
            advanceTimeBy(DrawViewModel.TOOLBAR_DIM_DELAY_MS + 1)
            runCurrent()
        }
        vm.toggleSecondDrawer()
        vm.setSnapToEdge(true)
        waitForIdle()
        assertEquals(WheelMode.FULL, vm.serviceState.value.wheelMode)
        vm.setWheelPopupOpen(true)
        vm.setAutoHideDockedWheel(true)
        waitForIdle()
        assertEquals(WheelMode.FULL, vm.serviceState.value.wheelMode)
        vm.setWheelPopupOpen(false)
        vm.startStroke(Offset.Zero, StrokeModifier.None)
        vm.finishStroke()
        assertTrue(vm.serviceState.value.wheelReduced)
        waitForIdle()
        assertEquals(WheelMode.STOWED, vm.serviceState.value.wheelMode)
        assertTrue(vm.uiState.value.canvasVisible)
        assertEquals(1, controller.strokeList.size)
        assertTrue(prefs.getSavedUiState().autoHideDockedWheel)
        vm.resetToolbarTimer() // pointer down comes before the click
        vm.onEyeClick()
        assertEquals(WheelMode.FULL, vm.serviceState.value.wheelMode)
        assertTrue(vm.uiState.value.secondDrawerOpen)
        assertTrue(vm.uiState.value.canvasVisible)
        assertEquals(1, controller.strokeList.size)
        vm.onEyeClick()
        assertFalse(vm.uiState.value.canvasVisible)
        assertTrue(controller.strokeList.isEmpty())
        waitForIdle()
        assertEquals(WheelMode.FULL, vm.serviceState.value.wheelMode)
        vm.onServiceStopped()
    }

    @Test fun draggingStowedEyeAwayRestoresWheelAndPreventsAutoHide() = runTest {
        val vm = DrawViewModel(DrawController(PenConfig()), prefs,
            UiState(snapToEdge = true, autoHideDockedWheel = true),
            ServiceState(dockedEdge = ToolbarEdge.TOP), stopService = {}, nearbyEdge = { null })
        vm.setToolbarActive(false)
        assertEquals(WheelMode.STOWED, vm.serviceState.value.wheelMode)
        vm.onDismissDragStart()
        vm.updateToolbarPosition(Offset(300f, 500f))
        assertTrue(vm.onDismissDragEnd())
        vm.setToolbarActive(false)
        assertNull(vm.serviceState.value.dockedEdge)
        assertEquals(WheelMode.FULL, vm.serviceState.value.wheelMode)
        vm.onServiceStopped()
    }

    @Test fun writingShrinksUntilWheelInteractionWithoutAffectingOtherToolbars() = runTest {
        val vm = DrawViewModel(DrawController(PenConfig()), prefs, UiState(), ServiceState(), {})
        vm.setToolbarActive(false)
        assertFalse(vm.serviceState.value.wheelReduced)
        for (tool in pens) {
            vm.switchToPen(tool)
            vm.startStroke(Offset.Zero, StrokeModifier.None)
            assertTrue(vm.serviceState.value.wheelReduced)
            assertFalse(vm.serviceState.value.toolbarActive)
            vm.finishStroke()
            assertTrue(vm.serviceState.value.wheelReduced)
            vm.resetToolbarTimer()
            assertFalse(vm.serviceState.value.wheelReduced)
            assertTrue(vm.serviceState.value.toolbarActive)
        }
        vm.startStroke(Offset.Zero, StrokeModifier.None)
        vm.finishStroke()
        vm.toggleCanvasVisibility()
        assertFalse(vm.serviceState.value.wheelReduced)
        vm.toggleCanvasVisibility()
        vm.setToolbarOrientation(ToolbarOrientation.HORIZONTAL)
        vm.startStroke(Offset.Zero, StrokeModifier.None)
        assertFalse(vm.serviceState.value.wheelReduced)
        vm.finishStroke()
        vm.onServiceStopped()
    }

    @Test fun dockingIsOptInPersistsAndNeverOverridesDismissal() = runTest {
        var stopped = false
        val vm = DrawViewModel(DrawController(PenConfig()), prefs, UiState(), ServiceState(),
            stopService = { stopped = true }, nearbyEdge = { ToolbarEdge.RIGHT },
            containsDismissTarget = { _, y -> y > 900 })
        vm.onDismissDragStart()
        assertTrue(vm.onDismissDragEnd())
        assertNull(vm.serviceState.value.dockedEdge)
        vm.setSnapToEdge(true)
        vm.onDismissDragStart()
        assertTrue(vm.onDismissDragEnd())
        vm.saveToolbarPosition().join()
        prefs.saveUiState(vm.uiState.value)
        assertTrue(prefs.getSavedUiState().snapToEdge)
        assertEquals(ToolbarEdge.RIGHT, prefs.getSavedServiceState().dockedEdge)
        vm.setSnapToEdge(false)
        runCurrent()
        assertNull(prefs.getSavedServiceState().dockedEdge)
        vm.setSnapToEdge(true)
        vm.onDismissDragStart()
        vm.onDismissDragMove(Offset(500f, 950f))
        assertFalse(vm.onDismissDragEnd())
        runCurrent()
        assertTrue(stopped)
        assertNull(vm.serviceState.value.dockedEdge)
        vm.onServiceStopped()
    }

    @Test fun stylesAreInMenuOrderWithDynamicSelectedForBothTools() = runTest {
        assertEquals(listOf(BrushStyle.Dynamic, BrushStyle.Brush, BrushStyle.Ink), BrushStyle.entries)
        val initial = prefs.getSavedUiState()
        for (pen in PenType.entries) {
            val expected = BrushStyle.Dynamic
            assertEquals(expected, PenConfig(penType = pen).brush)
            assertEquals(expected, initial.penConfigs.getValue(pen).brush)
        }
    }

    @Test fun repeatedSwitchesAndImmediateClosePreserveAllSixSliderPairs() = runTest {
        val initial = prefs.getSavedUiState()
        val controller = DrawController(initial.currentPenConfig)
        val vm = DrawViewModel(controller, prefs, initial, ServiceState(), stopService = {})
        val combos = pens.flatMap { type -> BrushStyle.entries.map { type to it } }
        val values = combos.mapIndexed { i, key ->
            key to BrushSettings(4.25f + 3 * i, 0.25f + 0.12f * i)
        }.toMap()
        for ((key, settings) in values) {
            vm.switchToPen(key.first)
            vm.setBrush(key.second)
            vm.setStrokeWidth(settings.width)
            vm.setStrokeAlpha(settings.alpha)
        }
        vm.setPenColor(Color.Blue)
        for ((type, style) in combos.reversed()) {
            vm.switchToPen(type)
            vm.setBrush(style)
            val expected = values.getValue(type to style)
            val current = vm.uiState.value.currentPenConfig
            assertEquals(expected.width, current.width)
            assertEquals(expected.alpha, current.alpha)
            assertEquals(if (type == PenType.Laser) Color.Blue else Color.Red, current.color)
            vm.startStroke(Offset.Zero, StrokeModifier.None)
            vm.finishStroke()
            val stroke = controller.strokeList.last()
            assertEquals(style, stroke.brush)
            assertEquals(type, stroke.penType)
            assertEquals(expected.width, stroke.width)
            assertEquals(expected.alpha, stroke.alpha)
        }
        vm.setBrush(BrushStyle.Ink)
        vm.switchToPen(PenType.Laser)
        vm.setBrush(BrushStyle.Brush)
        vm.onServiceStopped()
        runCurrent() // Do not wait for the 300 ms auto-save timer.
        val restored = PreferencesManager(store).getSavedUiState()
        assertEquals(vm.uiState.value.penConfigs, restored.penConfigs)
        assertEquals(BrushStyle.Ink, restored.penConfigs.getValue(PenType.Pen).brush)
        assertEquals(BrushStyle.Brush, restored.currentPenConfig.brush)
    }

    @Test fun upgradeMovesSharedValuesToLastBrushOnlyAndDefaultsToDynamicOnce() = runTest {
        store.data.value = preferencesOf(
            stringPreferencesKey("Pen_brush") to "Brush",
            floatPreferencesKey("Pen_width") to 17.5f,
            floatPreferencesKey("Pen_alpha") to 0.33f,
            stringPreferencesKey("Laser_brush") to "Fixed",
            floatPreferencesKey("Laser_width") to 8.25f,
            floatPreferencesKey("Laser_alpha") to 0.7f,
            floatPreferencesKey("Rectangle_width") to 14f,
            floatPreferencesKey("Rectangle_alpha") to 0.5f,
            floatPreferencesKey("PixelEraser_width") to 29f,
        )
        val state = prefs.getSavedUiState()
        val pen = state.currentPenConfig
        val laser = state.penConfigs.getValue(PenType.Laser)
        assertEquals(BrushStyle.Dynamic, pen.brush)
        assertEquals(BrushStyle.Dynamic, laser.brush)
        assertEquals(BrushSettings(17.5f, 0.33f), pen.brushSettings[BrushStyle.Brush])
        assertEquals(BrushSettings(8.25f, 0.7f), laser.brushSettings[BrushStyle.Ink])
        assertEquals(BrushSettings(), laser.brushSettings[BrushStyle.Brush])
        assertEquals(BrushSettings(), pen.brushSettings[BrushStyle.Dynamic])
        assertEquals(14f, state.penConfigs.getValue(PenType.Rectangle).width)
        assertEquals(0.5f, state.penConfigs.getValue(PenType.Rectangle).alpha)
        assertEquals(29f, state.penConfigs.getValue(PenType.PixelEraser).width)
        val updated = state.penConfigs + (PenType.Pen to pen.copy(brush = BrushStyle.Brush))
        prefs.saveUiState(state.copy(penConfigs = updated))
        assertNull(store.data.value[floatPreferencesKey("Pen_width")])
        assertNull(store.data.value[floatPreferencesKey("Laser_alpha")])
        assertEquals(updated, prefs.getSavedUiState().penConfigs)
    }

    @Test fun changingOneSliderPreservesOtherValueAndAllInactiveProfiles() {
        val old = PenConfig(width = 11f, alpha = 0.7f)
        val next = old.withSettings(width = 14f).copy(brush = BrushStyle.Brush)
            .withSettings(alpha = 0.4f)
        assertEquals(BrushSettings(14f, 0.7f), next.brushSettings[BrushStyle.Dynamic])
        assertEquals(BrushSettings(5f, 0.4f), next.brushSettings[BrushStyle.Brush])
        assertEquals(BrushSettings(), next.brushSettings[BrushStyle.Ink])
        assertEquals(11f, old.width)
    }

    @Test fun penHoverRevealsTheRingOnlyAndPausesTheDockTimer() = runTest {
        val vm = DrawViewModel(DrawController(PenConfig()), prefs,
            UiState(snapToEdge = true, autoHideDockedWheel = true, secondDrawerOpen = true),
            ServiceState(dockedEdge = ToolbarEdge.RIGHT), {})
        vm.setToolbarActive(false)
        assertEquals(WheelMode.STOWED, vm.serviceState.value.wheelMode)
        vm.onWheelHover(true, true)
        assertEquals(WheelMode.FULL, vm.serviceState.value.wheelMode)
        assertTrue(vm.uiState.value.secondDrawerOpen)
        advanceTimeBy(4000)
        assertEquals(WheelMode.FULL, vm.serviceState.value.wheelMode)
        vm.onWheelHover(false, false)
        advanceTimeBy(3001)
        assertEquals(WheelMode.STOWED, vm.serviceState.value.wheelMode)
        vm.onEyeClick()
        vm.startStroke(Offset.Zero, StrokeModifier.None)
        vm.finishStroke()
        vm.onWheelHover(true, false)
        assertTrue(vm.serviceState.value.wheelReduced)
        vm.onWheelHover(true, true)
        assertEquals(WheelMode.FULL, vm.serviceState.value.wheelMode)
        vm.onEyeClick()
        vm.onWheelHover(true, true)
        assertFalse(vm.uiState.value.canvasVisible)
        vm.onServiceStopped()
    }

    @Test fun readsWheelFiveFixedSlotAndMatchesFullPressureFootprints() = runTest {
        store.data.value = preferencesOf(
            stringPreferencesKey("Pen_brush") to "Fixed",
            floatPreferencesKey("Pen_Fixed_width") to 32f,
            floatPreferencesKey("Pen_Fixed_alpha") to 0.42f,
            floatPreferencesKey("Laser_Brush_width") to 75f,
        )
        val state = prefs.getSavedUiState()
        assertEquals(BrushStyle.Ink, state.currentPenConfig.brush)
        assertEquals(32f, state.currentPenConfig.width)
        assertEquals(0.42f, state.currentPenConfig.alpha)
        assertEquals(50f, state.penConfigs.getValue(PenType.Laser).brushSettings.getValue(BrushStyle.Brush).width)
        val vm = DrawViewModel(DrawController(state.currentPenConfig), prefs, state, ServiceState(), {})
        for (pen in pens) {
            vm.switchToPen(pen)
            for (brush in BrushStyle.entries) {
                vm.setBrush(brush)
                vm.setStrokeWidth(444f)
                val max = brush.sizeAt(1f)
                assertEquals(1f, brush.fractionAt(max))
                assertEquals(0.4f, brush.fractionAt(brush.sizeAt(0.4f)), 0.00001f)
                assertEquals(BrushStyle.Brush.maxWidth * BrushStyle.Brush.peakSpread,
                    max * brush.peakSpread, 0.001f)
                assertEquals(max, vm.uiState.value.currentPenConfig.width)
                assertEquals(max, vm.uiState.value.currentPenConfig.maxWidth)
            }
        }
        vm.onServiceStopped()
        runCurrent()
        assertEquals(vm.uiState.value.penConfigs, prefs.getSavedUiState().penConfigs)
        assertEquals(50f, PenConfig(penType = PenType.Rectangle).maxWidth)
        assertEquals(50f, PenConfig(penType = PenType.PixelEraser).maxWidth)
    }
}
