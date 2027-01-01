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

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.shezik.drawanywhere.drawing.PointerDynamics
import com.shezik.drawanywhere.model.BrushStyle
import com.shezik.drawanywhere.model.PenConfig
import com.shezik.drawanywhere.model.PenType
import com.shezik.drawanywhere.model.StrokeModifier
import com.shezik.drawanywhere.view.canvas.CanvasViewport
import com.shezik.drawanywhere.view.canvas.LockMode
import com.shezik.drawanywhere.view.toolbar.ToolbarEdge
import com.shezik.drawanywhere.view.toolbar.ToolbarOrientation
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

enum class WheelMode { FULL, WRITING, STOWED }

data class ServiceState(
    val toolbarPosition: Offset = Offset(32f, 64f),
    val toolbarActive: Boolean = true,
    val wheelMode: WheelMode = WheelMode.FULL,
    val dockedEdge: ToolbarEdge? = null,
) {
    val wheelReduced get() = wheelMode == WheelMode.WRITING

    // Keep the saved dock while the user can still tap the eye at the wheel's center.
    fun placementEdge(ui: UiState): ToolbarEdge? = when {
        !ui.snapToEdge -> null
        ui.toolbarOrientation == ToolbarOrientation.WHEEL && !ui.canvasVisible && toolbarActive -> null
        else -> dockedEdge
    }
}

data class UiState(
    val canvasVisible: Boolean = true,
    val canvasPassthrough: Boolean = false,
    val autoClearCanvas: Boolean = false,
    val visibleOnStart: Boolean = true,
    val fingerDrawingEnabled: Boolean = true,
    val snapToEdge: Boolean = false,
    val autoHideDockedWheel: Boolean = false,
    val recentColors: List<Color> = emptyList(),

    val currentPenType: PenType = PenType.Pen,
    val penConfigs: Map<PenType, PenConfig> = defaultPenConfigs(),

    val toolbarOrientation: ToolbarOrientation = ToolbarOrientation.WHEEL,
    val firstDrawerOpen: Boolean = canvasVisible,
    val secondDrawerOpen: Boolean = false,

    val firstDrawerButtons: Set<String> = setOf(
        "undo", "clear", "tool_controls", "color_picker", "zoom_lock"
    ),
    val secondDrawerButtons: Set<String> = setOf(
        "passthrough", "redo", "settings"
    ),
    val secondDrawerPinnedButtons: Set<String> = emptySet()
) {
    val currentPenConfig: PenConfig
        get() = penConfigs[currentPenType] ?: PenConfig(penType = currentPenType)
}

fun defaultPenConfigs(): Map<PenType, PenConfig> = PenType.entries.associateWith { type ->
    if (type.isEraser) {
        val w = if (type == PenType.StrokeEraser) 50f else 30f
        PenConfig(penType = type, width = w, color = Color.LightGray)
    } else {
        PenConfig(penType = type)
    }
}

@OptIn(FlowPreview::class)
class DrawViewModel(
    private val controller: DrawController,
    private val preferencesManager: PreferencesManager,
    initialUiState: UiState,
    initialServiceState: ServiceState,
    private val stopService: () -> Unit,
    private val nearbyEdge: (Offset) -> ToolbarEdge? = { null },
    private val containsDismissTarget: (Int, Int) -> Boolean = { _, _ -> false },
) : ViewModel() {
    companion object {
        const val TOOLBAR_DIM_DELAY_MS = 3_000L
        const val TOOLBAR_DIM_ALPHA = 0.72f
        const val TOOLBAR_DIM_DURATION_MS = 300L
    }
    private val _uiState = MutableStateFlow(initialUiState)
    val uiState: StateFlow<UiState> = _uiState.asStateFlow()

    private val _serviceState = MutableStateFlow(initialServiceState)
    val serviceState: StateFlow<ServiceState> = _serviceState.asStateFlow()

    private val _viewport = MutableStateFlow(CanvasViewport())
    val viewport: StateFlow<CanvasViewport> = _viewport.asStateFlow()

    private val _lockMode = MutableStateFlow(LockMode.NONE)
    val lockMode: StateFlow<LockMode> = _lockMode.asStateFlow()

    private val _dismissTarget = MutableStateFlow<DismissTarget>(DismissTarget.Hidden)
    val dismissTarget: StateFlow<DismissTarget> = _dismissTarget.asStateFlow()

    val canUndo: StateFlow<Boolean> = controller.canUndo
    val canRedo: StateFlow<Boolean> = controller.canRedo
    val canClearCanvas: StateFlow<Boolean> = controller.canClearStrokes

    private var dimmingJob: Job? = null
    private var wheelPopupOpen = false
    private var toolbarPressed = false
    private var penOverWheel = false
    private val autoSave = _uiState
        .debounce(300)
        .onEach { state -> preferencesManager.saveUiState(state) }
        .launchIn(viewModelScope)

    init {
        resetToolbarTimer()
    }

    // The launcher and quick settings tile can stop the overlay before debounce finishes.
    fun onServiceStopped() {
        autoSave.cancel()
        dimmingJob?.cancel()
        viewModelScope.launch { preferencesManager.saveUiState(uiState.value) }
    }

    override fun onCleared() {
        super.onCleared()
        dimmingJob?.cancel()
    }

    fun switchToPen(type: PenType) {
        _uiState.update { it.copy(currentPenType = type) }
        controller.setPenConfig(uiState.value.currentPenConfig)
    }

    fun resolvePenType(modifier: StrokeModifier) =
        when (modifier) {
            StrokeModifier.PrimaryButton   -> PenType.StrokeEraser
            StrokeModifier.SecondaryButton -> PenType.StrokeEraser
            StrokeModifier.Both            -> PenType.StrokeEraser
            StrokeModifier.None            -> uiState.value.currentPenType
        }

    private var previousPenType: PenType? = null
    private var isStrokeDown: Boolean = false

    fun startStroke(point: Offset, modifier: StrokeModifier, dynamics: PointerDynamics = PointerDynamics()) {
        finishStroke()

        val newPenType = resolvePenType(modifier)
        if (newPenType != uiState.value.currentPenType) {
            previousPenType = uiState.value.currentPenType
            switchToPen(newPenType)
        }

        controller.createStroke(point, dynamics)
        isStrokeDown = true
        // Keep the wheel small between strokes, including a pause within a word.
        val ui = uiState.value
        if (ui.toolbarOrientation == ToolbarOrientation.WHEEL && ui.canvasVisible &&
            !ui.canvasPassthrough && serviceState.value.wheelMode == WheelMode.FULL) {
            _serviceState.update { it.copy(toolbarActive = false, wheelMode = WheelMode.WRITING) }
        }
    }

    fun updateStroke(point: Offset, dynamics: PointerDynamics = PointerDynamics()) {
        if (!isStrokeDown) return
        controller.updateLatestStroke(point, dynamics)
    }

    fun finishStroke() {
        if (!isStrokeDown) return

        controller.finishStroke()

        previousPenType?.let {
            switchToPen(it)
            previousPenType = null
        }
        isStrokeDown = false
    }

    fun toggleCanvasVisibility() =
        setCanvasVisibility(!uiState.value.canvasVisible)

    fun onEyeClick() {
        if (serviceState.value.wheelMode == WheelMode.STOWED) {
            restoreWheel()
        } else {
            toggleCanvasVisibility()
        }
    }

    fun setCanvasVisibility(visible: Boolean) {
        if (!visible) penOverWheel = false
        if (serviceState.value.wheelMode != WheelMode.FULL || !visible) restoreWheel()
        var currentPassthrough = uiState.value.canvasPassthrough
        var currentPinned = uiState.value.secondDrawerPinnedButtons

        if (uiState.value.autoClearCanvas && !visible) {
            clearCanvas()
            currentPassthrough = false
            currentPinned = getPinSecondDrawerButtonResult("passthrough", false)
        }

        _uiState.update { it.copy(
            canvasVisible = visible,
            canvasPassthrough = currentPassthrough,
            firstDrawerOpen = visible,
            secondDrawerPinnedButtons = currentPinned
        ) }
    }

    fun toggleCanvasPassthrough() =
        setCanvasPassthrough(!uiState.value.canvasPassthrough)

    fun setCanvasPassthrough(passthrough: Boolean) {
        val newPinned = getPinSecondDrawerButtonResult("passthrough", passthrough)
        _uiState.update { it.copy(canvasPassthrough = passthrough, secondDrawerPinnedButtons = newPinned) }
    }

    fun setPenColor(color: Color, trackRecent: Boolean = true) {
        updateCurrentPenConfig { copy(color = color) }
        if (trackRecent) addRecentColor(color)
    }

    fun setPresetColor(color: Color) = setPenColor(color, trackRecent = false)

    private fun addRecentColor(color: Color) {
        val current = uiState.value.recentColors
        if (current.contains(color)) return
        val updated = listOf(color) + current
        _uiState.update { it.copy(recentColors = updated.take(6)) }
    }

    fun setBrush(brush: BrushStyle) {
        if (uiState.value.currentPenType.supportsBrush) updateCurrentPenConfig { copy(brush = brush) }
    }

    fun setStrokeWidth(width: Float) = updateCurrentPenConfig { withSettings(width = width) }

    fun setStrokeAlpha(alpha: Float) = updateCurrentPenConfig { withSettings(alpha = alpha) }

    private fun updateCurrentPenConfig(transform: PenConfig.() -> PenConfig) {
        _uiState.update { state ->
            val configs = state.penConfigs.toMutableMap()
            val current = configs[state.currentPenType] ?: PenConfig(penType = state.currentPenType)
            configs[state.currentPenType] = current.transform()
            state.copy(penConfigs = configs)
        }
        controller.setPenConfig(uiState.value.currentPenConfig)
    }

    fun setToolbarPosition(position: Offset) =
        _serviceState.update { it.copy(toolbarPosition = position) }

    fun updateToolbarPosition(offset: Offset) {
        if (offset == Offset.Zero) return
        _serviceState.update { it.copy(toolbarPosition = it.toolbarPosition + offset, dockedEdge = null) }
    }

    fun saveToolbarPosition() = viewModelScope.launch {
        preferencesManager.saveServiceState(serviceState.value)
    }

    fun clearCanvas() = controller.clearStrokes()
    fun undo() = controller.undo()
    fun redo() = controller.redo()

    private fun restoreWheel() {
        _serviceState.update { it.copy(wheelMode = WheelMode.FULL) }
        resetToolbarTimer()
    }

    fun setWheelPopupOpen(open: Boolean) {
        wheelPopupOpen = open
        resetToolbarTimer()
    }

    /** Hover may reveal a stowed ring, but must never reveal a manually hidden canvas. */
    fun onWheelHover(inside: Boolean, overEye: Boolean) {
        val ui = uiState.value
        if (ui.toolbarOrientation != ToolbarOrientation.WHEEL) return
        if (penOverWheel != inside) {
            penOverWheel = inside
            scheduleDimming()
        }
        if (!inside || !ui.canvasVisible) return
        val state = serviceState.value
        if (overEye && state.wheelMode != WheelMode.FULL) restoreWheel()
        else if (state.wheelMode == WheelMode.FULL && !state.toolbarActive) setToolbarActive(true)
    }

    fun onToolbarPressChanged(pressed: Boolean) {
        if (toolbarPressed == pressed) return
        toolbarPressed = pressed
        resetToolbarTimer()
    }

    fun resetToolbarTimer() {
        setToolbarActive(true)
        scheduleDimming()
    }

    private fun scheduleDimming() {
        dimmingJob?.cancel()
        if (toolbarPressed || wheelPopupOpen || penOverWheel) return
        dimmingJob = viewModelScope.launch {
            delay(TOOLBAR_DIM_DELAY_MS)
            setToolbarActive(false)
        }
    }

    fun setToolbarActive(state: Boolean) {
        val ui = uiState.value
        _serviceState.update {
            val mode = when {
                !state && ui.snapToEdge && ui.autoHideDockedWheel && it.dockedEdge != null &&
                    ui.canvasVisible && ui.toolbarOrientation == ToolbarOrientation.WHEEL &&
                    !wheelPopupOpen -> WheelMode.STOWED
                state && it.wheelReduced -> WheelMode.FULL
                // A press on the stowed eye must finish as "restore", never "hide canvas".
                else -> it.wheelMode
            }
            it.copy(toolbarActive = state, wheelMode = mode)
        }
    }

    fun toggleToolbarOrientation() =
        setToolbarOrientation(
            when (uiState.value.toolbarOrientation) {
                ToolbarOrientation.VERTICAL -> ToolbarOrientation.WHEEL
                ToolbarOrientation.WHEEL -> ToolbarOrientation.HORIZONTAL
                ToolbarOrientation.HORIZONTAL -> ToolbarOrientation.VERTICAL
            }
        )

    fun setToolbarOrientation(orientation: ToolbarOrientation) {
        if (orientation != ToolbarOrientation.WHEEL) {
            penOverWheel = false
            restoreWheel()
        }
        _uiState.update { it.copy(toolbarOrientation = orientation) }
    }

    fun toggleFirstDrawer() =
        setFirstDrawerOpen(!uiState.value.firstDrawerOpen)

    fun setFirstDrawerOpen(state: Boolean) =
        _uiState.update { it.copy(firstDrawerOpen = state) }

    fun toggleSecondDrawer() =
        setSecondDrawerOpen(!uiState.value.secondDrawerOpen)

    fun setSecondDrawerOpen(state: Boolean) =
        _uiState.update { it.copy(secondDrawerOpen = state) }

    fun toggleSecondDrawerPinned(id: String) {
        val currentPinned = uiState.value.secondDrawerPinnedButtons
        pinSecondDrawerButton(id, !currentPinned.contains(id))
    }

    fun pinSecondDrawerButton(id: String, pinned: Boolean) =
        _uiState.update { it.copy(secondDrawerPinnedButtons = getPinSecondDrawerButtonResult(id, pinned)) }

    private fun getPinSecondDrawerButtonResult(id: String, pinned: Boolean): Set<String> {
        val currentPinned = uiState.value.secondDrawerPinnedButtons
        if (currentPinned.contains(id) == pinned) return currentPinned
        return if (pinned) currentPinned + id else currentPinned - id
    }

    fun setAutoClearCanvas(state: Boolean) =
        _uiState.update { it.copy(autoClearCanvas = state) }

    fun setVisibleOnStart(state: Boolean) =
        _uiState.update { it.copy(visibleOnStart = state) }

    fun setFingerDrawingEnabled(state: Boolean) =
        _uiState.update { it.copy(fingerDrawingEnabled = state) }

    fun setSnapToEdge(enabled: Boolean) {
        _uiState.update { it.copy(snapToEdge = enabled) }
        updateDockedEdge()
        saveToolbarPosition()
    }

    fun setAutoHideDockedWheel(enabled: Boolean) {
        _uiState.update { it.copy(autoHideDockedWheel = enabled) }
        restoreWheel()
    }

    private fun updateDockedEdge() {
        val edge = if (uiState.value.snapToEdge) nearbyEdge(serviceState.value.toolbarPosition) else null
        _serviceState.update { it.copy(dockedEdge = edge) }
        if (edge == null && serviceState.value.wheelMode == WheelMode.STOWED) restoreWheel()
    }

    // --- Viewport ---

    fun setViewport(viewport: CanvasViewport) {
        _viewport.value = viewport
    }

    fun cycleLockMode() {
        _lockMode.update { current ->
            when (current) {
                LockMode.NONE -> LockMode.ZOOM
                LockMode.ZOOM -> LockMode.ALL
                LockMode.ALL -> LockMode.NONE
            }
        }
    }

    fun setLockMode(mode: LockMode) {
        _lockMode.value = mode
    }

    fun resetViewport(screenCenter: Offset) {
        _viewport.value = _viewport.value.resetAt(screenCenter)
    }

    fun onDismissDragStart() {
        if (serviceState.value.wheelMode == WheelMode.STOWED) restoreWheel()
        // A stationary long press on the hidden eye must not lose its pending edge.
        if (uiState.value.canvasVisible || uiState.value.toolbarOrientation != ToolbarOrientation.WHEEL)
            _serviceState.update { it.copy(dockedEdge = null) }
        _dismissTarget.value = DismissTarget.Visible(false)
    }

    fun onDismissDragMove(screenPoint: Offset) {
        val active = containsDismissTarget(screenPoint.x.toInt(), screenPoint.y.toInt())
        _dismissTarget.value = DismissTarget.Visible(active)
    }

    /** @return false if the drag ended in a dismiss — caller should skip saving position. */
    fun onDismissDragEnd(): Boolean {
        val target = _dismissTarget.value
        if (target is DismissTarget.Visible && target.active) {
            quitApplication(savePosition = false)
            return false
        }
        if (serviceState.value.dockedEdge == null) updateDockedEdge()
        _dismissTarget.value = DismissTarget.Hidden
        return true
    }

    fun quitApplication(savePosition: Boolean = true) {
        viewModelScope.launch {
            preferencesManager.saveUiState(uiState.value)
            if (savePosition) preferencesManager.saveServiceState(serviceState.value)
            stopService()
        }
    }
}

sealed class DismissTarget {
    object Hidden : DismissTarget()
    data class Visible(val active: Boolean) : DismissTarget()
}
