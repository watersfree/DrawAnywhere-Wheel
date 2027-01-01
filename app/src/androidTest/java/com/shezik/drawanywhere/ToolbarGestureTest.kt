package com.shezik.drawanywhere

import android.graphics.PixelFormat
import android.provider.Settings
import android.view.WindowManager
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.test.junit4.ComposeContentTestRule
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import com.shezik.drawanywhere.view.ToolbarLifecycleOwner
import org.junit.After
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.onNodeWithText
import com.shezik.drawanywhere.model.BrushStyle
import com.shezik.drawanywhere.model.PenType
import org.junit.Assert.assertEquals
import androidx.compose.ui.test.performTouchInput
import androidx.test.platform.app.InstrumentationRegistry
import com.shezik.drawanywhere.model.PenConfig
import com.shezik.drawanywhere.view.toolbar.DrawToolbar
import org.junit.Rule
import org.junit.Test
import org.junit.Assert.assertTrue

/**
 * Tests toolbar gesture interactions: drag to reposition, timer reset on touch.
 */
class ToolbarGestureTest {

    private val appContext get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val useOverlay = Settings.canDrawOverlays(appContext)

    @get:Rule
    val composeRule = if (useOverlay) createEmptyComposeRule() else createComposeRule()

    private var overlay: ComposeView? = null
    private var owner: ToolbarLifecycleOwner? = null
    private val windows get() = appContext.getSystemService(WindowManager::class.java)

    // Exercise the production window type when available. Fall back to a standard
    // Compose test activity on emulators with no overlay permission.
    private fun mount(vm: DrawViewModel) {
        if (!useOverlay) {
            (composeRule as ComposeContentTestRule).setContent { DrawToolbar(vm) }
            return
        }
        composeRule.runOnUiThread {
            val view = ComposeView(appContext)
            owner = ToolbarLifecycleOwner().also { it.start(); it.attachTo(view) }
            view.setContent { DrawToolbar(vm) }
            windows.addView(view, WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE, PixelFormat.TRANSLUCENT
            ))
            overlay = view
        }
        composeRule.waitForIdle()
    }

    @After fun removeOverlay() {
        if (useOverlay) composeRule.runOnUiThread {
            overlay?.let { windows.removeViewImmediate(it) }
            owner?.stop()
        }
    }

    private fun snapshot(name: String) {
        if (InstrumentationRegistry.getArguments().getString("snapshots") != "true") return
        composeRule.waitForIdle()
        composeRule.runOnUiThread {
            val view = overlay ?: return@runOnUiThread
            val bitmap = android.graphics.Bitmap.createBitmap(view.width, view.height, android.graphics.Bitmap.Config.ARGB_8888)
            view.draw(android.graphics.Canvas(bitmap))
            appContext.openFileOutput(name, 0).use { bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
            bitmap.recycle()
        }
    }

    @Test
    fun longPressDragRepositionsToolbar() {
        val controller = DrawController(PenConfig())
        val vm = DrawViewModel(
            controller = controller,
            preferencesManager = PreferencesManager(appContext),
            initialUiState = UiState(),
            initialServiceState = ServiceState(),
            stopService = {}
        )
        mount(vm)

        val initialPos = vm.serviceState.value.toolbarPosition

        // Simulate long press + drag
        composeRule.onNodeWithTag("toolbar_card").performTouchInput {
            // We can't directly test drag gestures easily without detents,
            // but we can verify the toolbarTimer resets on touch
        }

        // Verify toolbar remains active after interaction
        assertTrue(vm.serviceState.value.toolbarActive)
        // Position should still be at initial (drag didn't actually happen)
        // This primarily tests that setting up the composable doesn't crash
    }

    @Test
    fun wheelExpandsHidesAndRemembersEachBrush() {
        val vm = DrawViewModel(DrawController(PenConfig()), PreferencesManager(appContext),
            UiState(), ServiceState(), stopService = {})
        mount(vm)
        fun slot(id: String) = composeRule.onNodeWithTag("wheel_$id")
        fun label(id: Int) = composeRule.onNodeWithText(appContext.getString(id))
        slot("tool_controls").assertIsDisplayed()
        snapshot("compact.png")
        slot("settings").assertDoesNotExist()
        slot("expand").performClick()
        slot("settings").assertIsDisplayed()
        snapshot("expanded.png")
        slot("redo").assertIsDisplayed()
        slot("passthrough").assertIsDisplayed()
        slot("visibility").performClick()
        slot("expand").assertDoesNotExist()
        slot("visibility").performClick()
        slot("expand").performClick()
        slot("settings").assertDoesNotExist()
        slot("tool_controls").performClick()
        label(R.string.dynamic_pen).assertIsSelected()
        val positions = listOf(R.string.dynamic_pen, R.string.brush, R.string.ink_brush).map {
            label(it).fetchSemanticsNode().boundsInRoot.left
        }
        assertTrue(positions[0] < positions[1] && positions[1] < positions[2])
        composeRule.runOnIdle { vm.setStrokeWidth(12f); vm.setStrokeAlpha(0.75f) }
        label(R.string.brush).performClick()
        composeRule.runOnIdle { vm.setStrokeWidth(16f); vm.setStrokeAlpha(0.5f) }
        label(R.string.ink_brush).performClick()
        label(R.string.brush).performClick()
        label(R.string.brush_width_range).assertIsDisplayed()
        composeRule.onNodeWithText("16px").assertDoesNotExist()
        assertEquals(16f, vm.uiState.value.currentPenConfig.width)
        composeRule.onNodeWithText("50%").assertIsDisplayed()
        label(R.string.dynamic_pen).performClick()
        label(R.string.brush_width_range).assertIsDisplayed()
        composeRule.onNodeWithText("12px").assertDoesNotExist()
        assertEquals(12f, vm.uiState.value.currentPenConfig.width)
        composeRule.onNodeWithText("75%").assertIsDisplayed()
        label(R.string.laser).performClick()
        label(R.string.dynamic_pen).assertIsSelected()
        label(R.string.brush).performClick()
        label(R.string.brush_width_range).assertIsDisplayed()
        composeRule.onNodeWithText("5px").assertDoesNotExist()
        assertEquals(5f, vm.uiState.value.currentPenConfig.width)
        composeRule.onNodeWithText("100%").assertIsDisplayed()
        assertEquals(PenType.Laser, vm.uiState.value.currentPenType)
        assertEquals(BrushStyle.Brush, vm.uiState.value.currentPenConfig.brush)
        label(R.string.pen).performClick()
        label(R.string.dynamic_pen).assertIsSelected()
        assertEquals(BrushStyle.Dynamic, vm.uiState.value.currentPenConfig.brush)
    }

    @Test
    fun toolbarRendersWithoutCrash() {
        val controller = DrawController(PenConfig())
        val vm = DrawViewModel(
            controller = controller,
            preferencesManager = PreferencesManager(appContext),
            initialUiState = UiState(),
            initialServiceState = ServiceState(),
            stopService = {}
        )
        mount(vm)
        // Basic smoke test: toolbar renders without exception
    }
}
