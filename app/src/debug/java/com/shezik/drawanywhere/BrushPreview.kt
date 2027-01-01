package com.shezik.drawanywhere

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import com.shezik.drawanywhere.drawing.PointerDynamics
import com.shezik.drawanywhere.model.BrushStyle
import com.shezik.drawanywhere.model.PenConfig
import com.shezik.drawanywhere.model.PenType
import java.io.File

/** Off-screen comparison fixture. All strokes are synthetic and rendered by the actual tools. */
object BrushPreview {
    @JvmStatic fun main(args: Array<String>) {
        val inkBrush = "ink" in args
        val bitmap = Bitmap.createBitmap(1260, 570, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.drawColor(if (inkBrush) 0xfff6f3e9.toInt() else 0xff272829.toInt())
        val ink = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        val controller = DrawController(PenConfig(
            penType = if ("laser" in args) PenType.Laser else PenType.Pen,
            color = if (inkBrush) Color(0xff161412) else Color(0xffe60032), width = if (inkBrush) 46f else 16f,
            brush = if (inkBrush) BrushStyle.Ink else if ("dynamic" in args) BrushStyle.Dynamic else BrushStyle.Brush
        ))
        // Each knot specifies location, time from pen-down (ms) and pressure (%).
        fun mark(vararg data: Int) {
            val count = data.size / 4
            fun p(i: Int) = Offset(data[i.coerceIn(0, count - 1)*4].toFloat(), data[i.coerceIn(0,count - 1)*4+1].toFloat())
            fun force(i: Int) = data[i*4+3] / 100f
            controller.createStroke(p(0), PointerDynamics(0, force(0), 0.4f))
            for (i in 0 until count-1) {
                val start = data[i*4+2]
                val ms = data[i*4+6] - start
                val n = maxOf(1, ms/5)
                val a = p(i)
                val b = p(i+1)
                val m = (b-p(i-1)) * 0.42f
                val k = (p(i+2)-a) * 0.42f
                for (j in 1..n) {
                    val t = j.toFloat()/n
                    val u = 1-t
                    val pt = a*(u*u*(1+2*t)) + m*(u*u*t) + b*(t*t*(1+2*u)) - k*(u*t*t)
                    controller.updateLatestStroke(pt, PointerDynamics((start+ms*j/n).toLong(),
                        force(i)*u+force(i+1)*t, 0.4f))
                }
            }
            controller.finishStroke()
        }
        mark(80,187,0,51, 96,216,22,65, 108,311,55,48, 114,333,76,65)
        mark(93,194,0,70, 165,176,56,74, 284,163,94,33, 310,180,124,80,
            298,212,159,83, 220,280,194,52, 133,321,219,20)
        mark(100,336,0,65, 144,322,54,83, 250,290,86,40, 290,280,128,68)
        mark(184,98,0,55, 205,126,36,71, 210,194,69,55, 207,355,97,42, 205,444,121,29, 202,470,147,58)
        mark(588,74,0,51, 617,96,28,78, 594,126,60,68)
        mark(452,203,0,64, 499,207,48,83, 637,180,78,30, 715,160,113,51)
        mark(660,212,0,82, 645,252,50,81, 586,349,80,43, 539,401,115,75, 515,414,136,58)
        mark(505,267,0,54, 548,314,32,68, 620,366,62,41, 742,407,91,16)
        mark(1148,189,0,69, 1117,151,35,82, 1044,151,90,75, 967,218,121,41,
            943,286,161,62, 1003,304,196,78, 1080,258,233,79, 1129,202,251,42)
        mark(1133,189,0,75, 1113,262,67,86, 1094,396,95,53, 1051,478,133,62, 968,490,201,85,
            907,461,245,78, 983,378,283,36, 1155,258,324,20)
        // Synthetic strokes for comparing short turns, long flicks, dots and crossings.
        if ("characters" in args) {
            controller.clearStrokes()
            canvas.drawColor(0xffe1dfd2.toInt())
            controller.setPenConfig(PenConfig(color = Color.Black, brush = BrushStyle.Ink, width = 112f))
            canvas.translate(107f, 27f)
            mark(160,106,0,34, 178,121,45,65, 186,128,73,61)
            mark(44,282,0,23, 109,249,42,38, 231,191,90,62, 260,185,124,70,
                219,244,153,54, 155,313,210,67, 146,331,241,67, 225,289,278,76, 295,267,335,62)
            mark(262,259,0,24, 241,313,31,30, 171,406,89,26, 161,455,125,56, 168,439,148,70)
            mark(143,315,0,14, 223,362,42,38, 271,380,75,61, 266,366,102,65)
            mark(372,102,0,23, 330,167,37,46, 338,198,73,55, 430,173,146,59)
            mark(407,175,0,14, 396,271,48,23, 374,349,87,31, 337,411,149,56, 303,391,189,36)
            mark(292,302,0,5, 406,355,48,30, 572,406,109,53, 676,446,161,9)
            mark(569,111,0,8, 593,154,29,37, 635,69,80,40, 714,34,126,46,
                811,64,189,55, 833,129,241,66, 777,184,269,50, 686,225,320,53,
                747,177,360,61, 797,169,393,57)
            mark(528,344,0,59, 685,256,87,58, 818,221,149,54, 876,223,176,70)
            mark(747,170,0,31, 755,291,68,34, 762,444,124,50, 764,477,170,62)
            mark(715,273,0,15, 634,376,42,42, 501,493,106,37)
            mark(779,319,0,9, 896,357,46,21, 1028,406,95,8)
        }
        // Timings and shapes approximated from the recording, pressures simulated.
        if ("hooks" in args) {
            controller.clearStrokes()
            canvas.drawColor(0xffe1dfd2.toInt())
            controller.setPenConfig(PenConfig(color = Color.Black, brush = BrushStyle.Ink, width = 112f))
            mark(143,103,0,24, 279,32,62,49, 116,193,125,64, 247,162,176,72, 361,157,208,68)
            mark(127,345,0,30, 218,308,72,52, 341,258,125,53, 363,227,168,68)
            mark(276,112,0,36, 226,266,78,52, 256,410,132,72, 331,452,174,86,
                468,422,225,82, 535,310,279,86, 506,181,328,9)
            mark(745,43,0,22, 708,125,39,44, 857,56,103,74, 824,124,152,40, 971,57,192,65,
                940,92,224,65, 1000,87,248,59)
            mark(904,146,0,23, 750,267,61,59, 922,244,108,72, 768,350,171,62)
            mark(884,255,0,42, 854,343,55,57, 908,456,118,76, 1038,446,186,85,
                1133,373,244,89, 1140,244,300,7)
        }
        if ("flick" in args) {
            controller.clearStrokes()
            controller.setPenConfig(PenConfig(color = Color(0xff22211e), brush = BrushStyle.Ink, width = 130f))
            mark(95,238,0,2, 191,153,82,21, 378,104,204,76, 595,148,332,87,
                657,277,454,72, 611,408,580,52, 776,430,723,72, 1025,279,873,67, 1181,114,964,3)
        }
        for (stroke in controller.strokeList) stroke.render(canvas, ink)
        check(ink.style == Paint.Style.STROKE)
        File(args[0]).outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
}
