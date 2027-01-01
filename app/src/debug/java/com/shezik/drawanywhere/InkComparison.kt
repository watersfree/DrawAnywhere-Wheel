package com.shezik.drawanywhere

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import com.shezik.drawanywhere.drawing.PointerDynamics
import com.shezik.drawanywhere.model.BrushStyle
import com.shezik.drawanywhere.model.PenConfig
import java.io.File
import kotlin.math.sin

/** Replay the same pressure, sampling interval and path length for each renderer. */
object InkComparison {
    @JvmStatic fun main(args: Array<String>) {
        val corner = "corner" in args
        val bitmap = Bitmap.createBitmap(if (corner) 1900 else 1920, if (corner) 500 else 520, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.drawColor(0xffd4d3c7.toInt())
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
        val controller = DrawController(PenConfig(brush = BrushStyle.Ink, color = Color.Black, width = 112f))
        if (corner) {
            for (i in 0..110) {
                val point = when {
                    i <= 35 -> Offset(100f + 600f * i / 35, 100f)
                    i <= 50 -> Offset(700f, 100f)
                    i <= 70 -> Offset(700f, 100f + 280f * (i - 50) / 20)
                    i <= 96 -> Offset(700f + 560f * (i - 70) / 26, 380f)
                    else -> Offset(1260f + 480f * (i - 96) / 14, 380f - 280f * (i - 96) / 14)
                }
                val pressure = when {
                    i <= 35 -> 0.18f + 0.54f * minOf(1f, i / 18f)
                    i <= 50 -> 0.72f + 0.16f * (i - 35) / 15
                    i <= 70 -> 0.88f
                    i <= 96 -> 0.88f - 0.37f * (i - 70) / 26
                    else -> 0.51f - 0.48f * (i - 96) / 14
                }
                val sample = PointerDynamics(i * 8L, pressure, 0.4f, lifting = i == 110)
                if (i == 0) controller.createStroke(point, sample) else controller.updateLatestStroke(point, sample)
            }
            controller.finishStroke()
        } else for ((row, n) in listOf(140, 155, 32, 110, 112).withIndex()) {
            for (i in 0 until n) {
                val u = i.toFloat() / n
                val p = Offset(90 + 1740 * u, 50f + 100 * row)
                val force = when (row) {
                    0 -> 0.02f + 0.96f * sin(Math.PI * u).toFloat()
                    1, 2 -> 0.65f
                    3 -> 0.10f + 0.15f * (u * 6).toInt()
                    else -> 0.96f
                }
                val sample = PointerDynamics(i * 8L, force, 0.4f)
                if (i == 0) controller.createStroke(p, sample) else controller.updateLatestStroke(p, sample)
            }
            controller.finishStroke()
        }
        for (stroke in controller.strokeList) stroke.render(canvas, paint)
        File(args[0]).outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
}
