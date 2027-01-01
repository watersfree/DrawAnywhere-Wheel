package com.shezik.drawanywhere

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.view.InputDevice
import android.view.MotionEvent
import androidx.test.platform.app.InstrumentationRegistry
import com.shezik.drawanywhere.drawing.LaserRenderer
import com.shezik.drawanywhere.model.BrushStyle
import com.shezik.drawanywhere.model.PenType
import com.shezik.drawanywhere.view.canvas.CanvasTouchHandler
import org.junit.Assert.*
import org.junit.Test

class BrushRenderingTest {
    private fun pressureStroke(type: PenType, brush: BrushStyle): DrawController {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val controller = DrawController(defaultPenConfigs().getValue(type))
        val vm = DrawViewModel(controller, PreferencesManager(context), UiState(currentPenType = type),
            ServiceState(), stopService = {})
        vm.setBrush(brush)
        vm.setStrokeWidth(16f)
        val touch = CanvasTouchHandler(vm, {})
        val props = arrayOf(MotionEvent.PointerProperties().apply {
            id = 0
            toolType = MotionEvent.TOOL_TYPE_STYLUS
        })
        fun coords(i: Int) = arrayOf(MotionEvent.PointerCoords().apply {
            x = 20f + 6f * i
            y = 50f
            pressure = if (i <= 9) 0.04f else 0.95f
        })
        fun event(i: Int, action: Int) = MotionEvent.obtain(
            10L, 10L + i * 10, action, 1, props, coords(i), 0, 0, 1f, 1f, 0, 0,
            InputDevice.SOURCE_STYLUS, 0)
        fun send(e: MotionEvent) {
            touch.handleEvent(e)
            e.recycle()
        }
        send(event(0, MotionEvent.ACTION_DOWN))
        val move = event(1, MotionEvent.ACTION_MOVE)
        for (i in 2..32) move.addBatch(10L + i * 10, coords(i), 0)
        send(move)
        send(event(32, MotionEvent.ACTION_UP))
        return controller
    }

    @Test fun batchedStylusPressureChangesRenderedWidthAndBrushTip() {
        for (type in listOf(PenType.Pen, PenType.Laser)) {
            for (brush in listOf(BrushStyle.Dynamic, BrushStyle.Brush)) {
                val stroke = pressureStroke(type, brush).strokeList.single()
                assertEquals(33, stroke.points.size)
                val bitmap = Bitmap.createBitmap(240, 100, Bitmap.Config.ARGB_8888)
                val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    style = Paint.Style.STROKE
                    strokeCap = Paint.Cap.ROUND
                }
                stroke.render(Canvas(bitmap), paint)
                assertEquals(Paint.Style.STROKE, paint.style)
                fun thickness(x: Int) = (0 until bitmap.height).count { Color.alpha(bitmap.getPixel(x, it)) > 180 }
                assertTrue(thickness(50) > 0)
                assertTrue(thickness(140) > thickness(50) * 1.8f)
                if (brush == BrushStyle.Brush) assertTrue(thickness(210) >= thickness(140) * 0.8f)
                if (type == PenType.Laser) {
                    assertTrue(Color.alpha(bitmap.getPixel(140, 70)) in 1..150)
                    bitmap.eraseColor(Color.TRANSPARENT)
                    LaserRenderer.render(stroke, Canvas(bitmap), paint, stroke.modifiedAt + 2750)
                    assertTrue(Color.alpha(bitmap.getPixel(140, 50)) in 1..140)
                }
                bitmap.recycle()
            }
        }
    }
}
