package com.shezik.drawanywhere.view.toolbar

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Path
import android.graphics.Region
import android.os.Build
import android.view.MotionEvent
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.AbstractComposeView
import androidx.compose.ui.unit.IntOffset
import com.shezik.drawanywhere.DrawViewModel
import com.shezik.drawanywhere.WheelMode
import kotlin.math.roundToInt

/** Keep the drawn eye, Android's input region and stylus hover test in the same space. */
internal class ToolbarOverlay(context: Context, private val model: DrawViewModel) : AbstractComposeView(context) {
    private var geometry: WheelLayout.Geometry? = null
    private var offset by mutableStateOf(IntOffset.Zero)
    private var target = IntOffset.Zero
    private var slide: ValueAnimator? = null
    private var lastRegion: Pair<WheelLayout.Geometry, IntOffset>? = null
    private var hoverWakeTime: Long? = null
    private var wakeX = 0f
    private var wakeY = 0f
    private var suppressTap = false

    @Composable override fun Content() {
        DrawToolbar(model, eyeOffset = { offset })
    }

    fun updateWheel(wheel: WheelLayout.Geometry?, end: IntOffset, animate: Boolean) {
        geometry = wheel
        // On older releases the service moves the entire eye-sized window.
        if (Build.VERSION.SDK_INT < 33) return
        if (wheel == null || !isAttachedToWindow || !animate) {
            slide?.cancel()
            target = end
            offset = end
        } else if (end != target) {
            val start = offset
            slide?.cancel()
            target = end
            slide = ValueAnimator.ofFloat(0f, 1f).apply {
                duration = if (wheel.eyeOnly) 195 else 155
                addUpdateListener {
                    val t = it.animatedFraction
                    offset = IntOffset(
                        start.x + ((end.x - start.x) * t).roundToInt(),
                        start.y + ((end.y - start.y) * t).roundToInt(),
                    )
                    updateRegion()
                }
                start()
            }
        }
        updateRegion()
    }

    private fun updateRegion() {
        if (Build.VERSION.SDK_INT < 33 || !isAttachedToWindow) return
        val surface = rootSurfaceControl ?: return
        val wheel = geometry
        val centerShift = if (wheel?.eyeOnly == true) offset else IntOffset.Zero
        val key = wheel?.let { it to centerShift }
        if (key == lastRegion) return
        surface.setTouchableRegion(wheel?.let {
            val center = it.windowSize / 2f
            val disk = Path().apply {
                addCircle(center + centerShift.x, center + centerShift.y, it.touchDiameter / 2f, Path.Direction.CW)
            }
            Region().apply { setPath(disk, Region(0, 0, it.windowSize, it.windowSize)) }
        })
        lastRegion = key
    }

    override fun dispatchHoverEvent(event: MotionEvent): Boolean {
        val wheel = geometry
        if (wheel == null || event.getToolType(0) != MotionEvent.TOOL_TYPE_STYLUS)
            return super.dispatchHoverEvent(event)
        if (event.actionMasked == MotionEvent.ACTION_HOVER_EXIT) {
            model.onWheelHover(false, false)
        } else if (event.actionMasked == MotionEvent.ACTION_HOVER_ENTER ||
            event.actionMasked == MotionEvent.ACTION_HOVER_MOVE) {
            val mode = model.serviceState.value.wheelMode
            val dx = event.x - width / 2f - offset.x
            val dy = event.y - height / 2f - offset.y
            val radius = when (mode) {
                WheelMode.WRITING -> (if (model.uiState.value.secondDrawerOpen) 32f else 22f) *
                    resources.displayMetrics.density * WheelLayout.WRITING_SCALE
                else -> wheel.eyeSize / 2f
            }
            val overEye = dx * dx + dy * dy <= radius * radius
            if (overEye && mode != WheelMode.FULL) {
                hoverWakeTime = event.eventTime
                wakeX = event.rawX
                wakeY = event.rawY
            }
            model.onWheelHover(true, overEye)
        }
        return true
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN) {
            model.onWheelHover(false, false)
            // A tap already in flight as the wheel opens must not hit the new
            // sector beneath the old eye, or immediately hide the canvas.
            val dx = event.rawX - wakeX
            val dy = event.rawY - wakeY
            val radius = (geometry?.eyeSize ?: 0) / 2f
            suppressTap = event.getToolType(0) == MotionEvent.TOOL_TYPE_STYLUS &&
                hoverWakeTime?.let { event.eventTime - it in 0..220L } == true &&
                dx * dx + dy * dy <= radius * radius
            hoverWakeTime = null
        }
        return suppressTap || super.dispatchTouchEvent(event)
    }

    override fun onDetachedFromWindow() {
        slide?.cancel()
        lastRegion = null
        super.onDetachedFromWindow()
    }
}
