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
import kotlin.math.cos

/** Retrace, diagonal hook, tight loop and two pressure cycles at different sample intervals. */
object InkReversal {
    private val paths = listOf(
        intArrayOf(90, 190, 180, 181, 300, 172, 460, 163, 650, 155, 850, 150, 960, 145, 835, 150, 665, 155, 465, 163, 310, 172, 200, 181, 100, 190),
        intArrayOf(90, 125, 172, 120, 300, 116, 485, 105, 686, 93, 915, 75, 985, 72, 860, 135, 640, 214, 455, 275, 318, 315, 380, 330, 615, 318, 905, 286, 1080, 250),
        intArrayOf(102, 86, 176, 130, 248, 210, 367, 305, 510, 373, 654, 383, 763, 330, 772, 241, 707, 159, 613, 112, 542, 127, 591, 194, 708, 255, 900, 286, 1060, 210),
    )

    @JvmStatic fun main(args: Array<String>) {
        val output = Bitmap.createBitmap(1160, 1720, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(output)
        canvas.drawColor(0xffd4d3c7.toInt())
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        val config = PenConfig(brush = BrushStyle.Ink, color = Color.Black, width = 112f)
        for ((row, path) in paths.withIndex()) {
            val c = DrawController(config)
            for (i in 0 until path.size / 2) {
                val point = Offset(path[2*i].toFloat(), path[2*i+1].toFloat())
                val up = i == path.size / 2 - 1
                val sample = PointerDynamics(i * (if (row == 2) 38L else 40L), if (up) 0f else 1f, 0.4f, lifting = up)
                if (i == 0) c.createStroke(point, sample) else c.updateLatestStroke(point, sample)
            }
            c.finishStroke()
            c.strokeList.single().render(canvas, paint)
            canvas.translate(0f, 480f)
        }
        for (n in listOf(144, 72)) {
            val c = DrawController(config)
            for (i in 0..n) {
                val t = i.toFloat() / n
                val force = 0.5f - 0.46f * cos(4f * Math.PI.toFloat() * t)
                val point = Offset(60f + t * 1040f, 70f)
                val sample = PointerDynamics(i * 1152L / n, force, 0.4f)
                if (i == 0) c.createStroke(point, sample) else c.updateLatestStroke(point, sample)
            }
            c.finishStroke()
            c.strokeList.single().render(canvas, paint)
            canvas.translate(0f, 140f)
        }
        File(args[0]).outputStream().use { output.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
}
