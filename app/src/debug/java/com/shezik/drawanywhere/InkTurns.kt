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

/** Sparse stylus traces. Keep positions and timing unchanged between builds. */
object InkTurns {
    private val paths = listOf(
        intArrayOf(100, 130, 160, 120, 240, 110, 370, 90, 510, 90, 420, 170, 330, 250, 220, 350, 330, 310, 490, 270, 680, 220, 890, 150, 1080, 90),
        intArrayOf(80, 160, 420, 110, 690, 90, 410, 340, 750, 240, 1060, 120),
        intArrayOf(110, 150, 180, 180, 250, 220, 310, 260, 410, 290, 510, 310, 610, 290, 700, 230, 760, 160, 740, 100, 650, 80, 530, 120, 410, 230, 450, 340, 680, 370, 1000, 270),
    )
    @JvmStatic fun main(args: Array<String>) {
        val bitmap = Bitmap.createBitmap(1160, 1440, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.drawColor(0xffd4d3c7.toInt())
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        for ((row, path) in paths.withIndex()) {
            val count = path.size / 2
            val controller = DrawController(PenConfig(brush = BrushStyle.Ink, color = Color.Black, width = 112f))
            for (i in 0 until count) {
                val pt = Offset(path[i*2].toFloat(), path[i*2+1].toFloat())
                val lifting = i == count - 1
                val dynamics = PointerDynamics(i * listOf(45L, 37L, 42L)[row],
                    if (lifting) 0f else 1f, 0.4f, lifting = lifting)
                if (i == 0) controller.createStroke(pt, dynamics) else controller.updateLatestStroke(pt, dynamics)
            }
            controller.finishStroke()
            val stroke = controller.strokeList.single()
            val age = args.getOrNull(1)?.toLongOrNull()
            if (age == null) stroke.render(canvas, paint)
            else stroke.renderAt(canvas, paint, stroke.createdAt + age)
            canvas.translate(0f, 480f)
        }
        File(args[0]).outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
}
