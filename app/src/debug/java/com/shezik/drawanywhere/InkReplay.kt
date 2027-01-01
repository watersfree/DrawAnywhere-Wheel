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

/** Replay a local trace offline. No input hooks, storage access or test data in release. */
object InkReplay {
    @JvmStatic fun main(args: Array<String>) {
        val bitmap = Bitmap.createBitmap(args[2].toInt(), args[3].toInt(), Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        val density = args[4].toFloat()
        val width = args[5].toFloat()
        val controller = DrawController(PenConfig(brush = BrushStyle.Ink, width = width, color = Color.Black))
        var current = -1
        File(args[0]).useLines { lines ->
            for (line in lines.drop(1)) {
                val c = line.split(',')
                val id = c[0].toInt()
                val point = Offset(c[2].toFloat(), c[3].toFloat())
                val up = c[7] == "1"
                val sample = PointerDynamics(c[1].toLong(), c[4].toFloat(), 1f / density,
                    Offset(c[5].toFloat(), c[6].toFloat()), up)
                if (id != current) {
                    require(current == -1 && !up)
                    current = id
                    controller.createStroke(point, sample)
                } else controller.updateLatestStroke(point, sample)
                if (up) {
                    controller.finishStroke()
                    current = -1
                }
            }
        }
        require(current == -1 && controller.strokeList.isNotEmpty())
        val phase = args.getOrNull(6)?.toFloat()?.coerceIn(0f, 1f)
        for ((index, stroke) in controller.strokeList.withIndex()) {
            if (phase == null || stroke.sweepDuration == 0) {
                stroke.render(canvas, paint)
            } else {
                val start = stroke.contacts.indexOfLast {
                    it.time <= stroke.contacts.last().time - stroke.sweepDuration
                }
                val length = (stroke.points.last() - stroke.points[start]).getDistance()
                println("Sweep ${index + 1} ${stroke.sweepDuration} $length")
                stroke.renderAt(canvas, paint, stroke.sweepStart + (phase * stroke.sweepDuration).toLong())
            }
        }
        File(args[1]).outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        println("Rendered ${controller.strokeList.size} strokes at width $width")
    }
}
