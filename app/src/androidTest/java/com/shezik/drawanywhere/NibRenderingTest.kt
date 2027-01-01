package com.shezik.drawanywhere

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import androidx.compose.ui.geometry.Offset
import com.shezik.drawanywhere.drawing.PointerDynamics
import com.shezik.drawanywhere.drawing.InkBrush
import com.shezik.drawanywhere.model.BrushStyle
import com.shezik.drawanywhere.model.PenConfig
import com.shezik.drawanywhere.model.PenType
import org.junit.Assert.*
import org.junit.Test

/** Tests only the production renderer. No activity, foreground canvas or saved preferences. */
class NibRenderingTest {
    private fun render(
        points: List<Offset>, type: PenType = PenType.Pen, alpha: Float = 1f,
        brush: BrushStyle = BrushStyle.Brush, pressure: Float = 0.7f
    ): Bitmap {
        val c = DrawController(PenConfig(penType = type, brush = brush, width = 16f, alpha = alpha))
        for ((i, p) in points.withIndex()) {
            val sample = PointerDynamics(i * 10L, pressure, 0.4f)
            if (i == 0) c.createStroke(p, sample) else c.updateLatestStroke(p, sample)
        }
        c.finishStroke()
        val result = Bitmap.createBitmap(300, 300, Bitmap.Config.ARGB_8888)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
        }
        c.strokeList.single().render(Canvas(result), paint)
        assertEquals(Paint.Style.STROKE, paint.style)
        return result
    }

    private fun Bitmap.opacity(x: Int, y: Int) = Color.alpha(getPixel(x, y))
    private fun Bitmap.thickness(x: Int) = (0 until height).count { opacity(x, it) > 180 }

    @Test fun wetRimSpreadsWhileCentreSettlesAndThenStops() {
        val c = DrawController(PenConfig(brush = BrushStyle.Ink, width = 112f,
            color = androidx.compose.ui.graphics.Color(0xffb02248), alpha = 0.75f))
        for (i in 0..165) {
            val point = Offset(24f + 4 * i, 80f)
            val input = PointerDynamics(i * 8L, 0.97f, 0.4f)
            if (i == 0) c.createStroke(point, input) else c.updateLatestStroke(point, input)
        }
        c.finishStroke()
        val stroke = c.strokeList.single()
        fun draw(age: Long): Bitmap {
            val bitmap = Bitmap.createBitmap(750, 160, Bitmap.Config.ARGB_8888)
            stroke.renderAt(Canvas(bitmap), Paint(), stroke.createdAt + age)
            return bitmap
        }
        val fresh = draw(0)
        val damp = draw(2100)
        val dry = draw(5000)
        assertTrue(dry.sameAs(draw(9000)))
        assertTrue(fresh.sameAs(draw(0)))
        assertEquals(Long.MAX_VALUE, InkBrush.frameDelay(5000L))
        assertTrue(InkBrush.frameDelay(100L) < InkBrush.frameDelay(1000L))
        var fringe = 0
        var fade = 0
        for (x in 300..650) {
            fade += fresh.opacity(x, 80) - dry.opacity(x, 80)
            for (y in 0 until 160) {
                if (fresh.opacity(x, y) < 35 && damp.opacity(x, y) > fresh.opacity(x, y) + 8) fringe++
                assertTrue(dry.opacity(x, y) <= 192)
            }
            assertEquals(0, dry.opacity(x, 8))
        }
        assertTrue("Feathered pixels $fringe", fringe > 90)
        assertTrue("Change at centre $fade", fade > 350)
        val rgb = dry.getPixel(440, 80)
        assertTrue(Color.red(rgb) in 173..179 && Color.green(rgb) in 31..37 && Color.blue(rgb) in 69..75)
        c.undo()
        assertTrue(c.strokeList.isEmpty())
        c.redo()
        assertSame(stroke, c.strokeList.single())
        assertTrue(dry.sameAs(draw(9000)))
    }

    @Test fun maxSliderGivesComparableFullPressureFootprints() {
        for (type in listOf(PenType.Pen, PenType.Laser)) {
            val widths = BrushStyle.entries.map { brush ->
                val config = PenConfig(penType = type, brush = brush).withSettings(width = brush.sizeAt(1f))
                val c = DrawController(config)
                for (i in 0..230) {
                    val input = PointerDynamics(10L * i, 1f, 0.4f)
                    val p = Offset(40f + i, 120f)
                    if (i == 0) c.createStroke(p, input) else c.updateLatestStroke(p, input)
                }
                c.finishStroke()
                val image = Bitmap.createBitmap(340, 240, Bitmap.Config.ARGB_8888)
                c.strokeList.single().render(Canvas(image), Paint(Paint.ANTI_ALIAS_FLAG))
                (145..195).map { x -> (0 until image.height).count { image.opacity(x, it) >= 150 } }.average()
            }
            println("$type full-pressure widths $widths")
            val standard = widths[BrushStyle.Brush.ordinal]
            assertTrue(standard > 0 && widths.all { it in standard * 0.93..standard * 1.07 })
        }
    }

    @Test fun cachedActiveInkMatchesFreshRasterAcrossTurnsAndPressureChanges() {
        val c = DrawController(PenConfig(brush = BrushStyle.Ink, width = 86f))
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        fun image() = Bitmap.createBitmap(1150, 360, Bitmap.Config.ARGB_8888)
        val active = image()
        for (i in 0..300) {
            val p = Offset(40f + (if (i < 165) i else 330 - i) * 6f, if (i < 165) 100f else 240f)
            val input = PointerDynamics(8L * i, if (i < 80) 0.42f else 0.96f, 0.4f)
            if (i == 0) c.createStroke(p, input) else c.updateLatestStroke(p, input)
            if (i % 10 != 0) continue
            active.eraseColor(Color.TRANSPARENT)
            val stroke = c.strokeList.single()
            stroke.render(Canvas(active), paint)
            if (i % 50 == 0 || i == 170) {
                val fresh = image()
                stroke.copy().render(Canvas(fresh), paint)
                assertTrue("stale strip at sample $i", active.sameAs(fresh))
            }
        }
        c.finishStroke()
        val finished = c.strokeList.single()
        val fresh = image()
        finished.copy().render(Canvas(fresh), paint)
        active.eraseColor(Color.TRANSPARENT)
        finished.render(Canvas(active), paint)
        assertTrue(active.sameAs(fresh))
    }

    @Test fun inclinedNibBroadensOneDiagonalAndNarrowsTheOther() {
        val up = (0..40).map { Offset(50f + it * 5f, 250f - it * 5f) }
        val down = up.map { Offset(it.x, 300f - it.y) }
        val broad = render(up).thickness(150)
        val narrow = render(down).thickness(150)
        assertTrue("diagonals $broad vs $narrow", broad > narrow * 1.5f)
        assertEquals(broad, render(up.reversed()).thickness(150))
        assertEquals(render(up, brush = BrushStyle.Dynamic).thickness(150),
            render(down, brush = BrushStyle.Dynamic).thickness(150))
    }

    @Test fun tapLeavesAnAngledFootprint() {
        val tap = render(listOf(Offset(150f, 150f)))
        assertTrue(tap.opacity(139, 139) > 200)
        assertTrue(tap.opacity(161, 139) == 0)
        assertTrue(tap.opacity(150, 150) > 200)
    }

    @Test fun constantLoadDoesNotCollapseAtTheEnd() {
        val points = (0..40).map { Offset(50f + 5f * it, 150f) }
        for (pen in listOf(PenType.Pen, PenType.Laser)) {
            val image = render(points, pen)
            // The angled heel starts cutting into the last nib radius.
            assertEquals(image.thickness(150), image.thickness(225))
            assertTrue(image.thickness(240) >= image.thickness(150) * 0.85f)
            assertTrue(image.thickness(150) > render(points, pen, pressure = 0.04f).thickness(150) * 1.7)
            if (pen == PenType.Laser) assertTrue(image.opacity(155, 174) in 20..150)
        }
    }

    @Test fun fastTurnsDoNotLeaveSeamsOrDoubleOpacity() {
        val points = listOf(Offset(40f, 150f), Offset(150f, 150f), Offset(260f, 150f),
            Offset(150f, 150f), Offset(40f, 150f))
        val image = render(points, alpha = 0.5f)
        for (x in 42..215) assertTrue("gap or overlap at $x", image.opacity(x, 150) in 125..129)
    }

    @Test fun inkHasFibresAndHonoursOpacityAcrossMeshBoundaries() {
        val points = (0..128).map { Offset(20f + it * 2f, 150f) }
        val ink = render(points, brush = BrushStyle.Ink)
        val half = render(points, brush = BrushStyle.Ink, alpha = 0.5f)
        for (x in 40..250) {
            assertTrue("centre at $x", ink.opacity(x, 150) > 130)
            assertTrue("alpha at $x = " + half.opacity(x, 150) + " full " + ink.opacity(x, 150), half.opacity(x, 150) in 60..129)
        }
        assertTrue((140..160).map { ink.opacity(135, it) }.distinct().size > 6)
        assertTrue(render(listOf(Offset(150f, 150f)), brush = BrushStyle.Ink).opacity(150, 150) > 100)
        val laser = render(points, PenType.Laser, brush = BrushStyle.Ink)
        // Find the outside of the textured core independently of its tone.
        val edge = (150 until ink.height).last { ink.opacity(155, it) > 0 }
        assertTrue(edge > 150)
        for (y in edge + 1..edge + 3) {
            assertEquals(0, ink.opacity(155, y))
            assertTrue("glow at $y = ${laser.opacity(155, y)}", laser.opacity(155, y) in 20..150)
        }
        assertEquals(0, laser.opacity(155, 185))
    }

    @Test fun partialAndCompleteInkStripsHaveBothCapsAndAContinuousCore() {
        for (count in listOf(2, 3, 64, 65, 66, 128, 129, 130)) {
            val points = List(count) { Offset(16f + it * 2, 150f) }
            val bitmap = render(points, brush = BrushStyle.Ink, pressure = 1f)
            // A moving brush enters on its tip at x=16. A short dab
            // spreads behind the contact point, as does a loaded heel.
            val start = if (count <= 3) 14 else 16
            if (count > 3) assertEquals(0, bitmap.opacity(14, 150))
            for (x in start..(16 + 2 * count)) {
                assertTrue("count=$count x=$x", bitmap.opacity(x, 150) > 60)
            }
        }
    }

    @Test fun fastInkBreaksUpAndHeavyPressureDarkensAcrossLongStrips() {
        fun swipe(n: Int, pressure: Float): Bitmap {
            val c = DrawController(PenConfig(brush = BrushStyle.Ink, width = 112f))
            for (i in 0..n) {
                val point = Offset(50f + 3600f * i / n, 60f)
                val sample = PointerDynamics(i * 8L, pressure, 0.4f)
                if (i == 0) c.createStroke(point, sample) else c.updateLatestStroke(point, sample)
            }
            c.finishStroke()
            val output = Bitmap.createBitmap(3720, 120, Bitmap.Config.ARGB_8888)
            val stroke = c.strokeList.single()
            stroke.render(Canvas(output), Paint())
            val cached = Bitmap.createBitmap(output.width, output.height, output.config!!)
            stroke.render(Canvas(cached), Paint())
            assertTrue(output.sameAs(cached))
            return output
        }
        val slow = swipe(320, 0.65f)
        val fast = swipe(66, 0.65f)
        val full = swipe(320, 0.96f)
        fun mean(ink: Bitmap) = (1550..1950).map { ink.opacity(it, 60) }.average()
        assertTrue(mean(full) > mean(slow) + 12)
        assertTrue(mean(slow) > mean(fast) + 40)
        assertTrue((1550..1950).any { fast.opacity(it, 60) < 60 })
        assertTrue((1550..1950).any { fast.opacity(it, 60) > 100 })
        for (x in 500..3590) assertTrue("gap at $x", full.opacity(x, 60) > 155)
    }

    @Test fun sideLoadFollowsTiltAcrossTravelAndNotScreenY() {
        fun balance(direction: Offset, tilt: Offset): Double {
            val c = DrawController(PenConfig(brush = BrushStyle.Ink, width = 94f))
            val normal = Offset(-direction.y, direction.x)
            val origin = Offset(90f, 90f)
            for (i in 0..100) {
                val p = origin + direction * (i * 6f)
                val input = PointerDynamics(i * 8L, 0.68f, 0.4f, tilt)
                if (i == 0) c.createStroke(p, input) else c.updateLatestStroke(p, input)
            }
            c.finishStroke()
            val image = Bitmap.createBitmap(800, 800, Bitmap.Config.ARGB_8888)
            val s = c.strokeList.single()
            s.render(Canvas(image), Paint())
            // Compare tone relative to the actual centreline, independent
            // of the lateral translation of the contact patch.
            return (42..80).map { i ->
                fun alpha(d: Float): Int {
                    val point = s.points[i] + normal * d
                    return image.opacity(point.x.toInt(), point.y.toInt())
                }
                alpha(17f) - alpha(-17f)
            }.average()
        }
        val right = Offset(1f, 0f)
        val down = Offset(0f, 1f)
        val a = balance(right, down * 0.68f)
        val b = balance(right, down * -0.68f)
        val c = balance(down, right * -0.68f)
        val d = balance(right, right * 0.68f)
        println("Tilt balance $a $b $c axial $d")
        assertTrue(a > 12 && b < -12 && c > 12)
        assertTrue(kotlin.math.abs(d) < 12)
    }

    @Test fun obliqueLiftLeavesSeparateHairsBehindAConnectedPoint() {
        val c = DrawController(PenConfig(brush = BrushStyle.Ink, width = 112f))
        for (i in 0..80) {
            val point = Offset(100f + 12f * i, 125f)
            val pressure = 0.46f - (i - 74).coerceAtLeast(0) * 0.041f
            val sample = PointerDynamics(i * 4L, pressure, 0.4f, Offset(-0.36f, -0.33f))
            if (i == 0) c.createStroke(point, sample) else c.updateLatestStroke(point, sample)
        }
        c.updateLatestStroke(Offset(1060f, 125f), PointerDynamics(324, 0f, 0.4f, lifting = true))
        c.finishStroke()
        val image = Bitmap.createBitmap(1300, 250, Bitmap.Config.ARGB_8888)
        c.strokeList.single().render(Canvas(image), Paint())
        fun section(x: Int) = (20..230).filter { image.opacity(x, it) > 64 }
        val tip = (1299 downTo 1060).first { section(it).isNotEmpty() }
        val tail = (tip - 35..tip).map { section(it) }
        assertTrue(tail.all { it.isNotEmpty() })
        assertTrue(tail.count { ys -> ys.zipWithNext().any { (a,b) -> b - a > 2 } } >= 3)
        assertTrue(tail.takeLast(4).all { it.last() - it.first() < 6 })
    }

    @Test fun tiltedReleaseRetainsOneEdgeAndFlipsWhenTheShaftFlips() {
        fun offset(direction: Offset, tilt: Float): Float {
            val c = DrawController(PenConfig(brush = BrushStyle.Ink, width = 112f))
            val normal = Offset(-direction.y, direction.x)
            val origin = Offset(120f, 120f)
            val end = origin + direction * 560f
            for (i in 0..80) {
                val point = origin + direction * (7f * i)
                val pressure = 0.46f - (i - 74).coerceAtLeast(0) * 0.041f
                val input = PointerDynamics(i * 4L, pressure, 0.4f, normal * tilt)
                if (i == 0) c.createStroke(point, input) else c.updateLatestStroke(point, input)
            }
            c.updateLatestStroke(end, PointerDynamics(324, 0f, 0.4f, lifting = true))
            c.finishStroke()
            val image = Bitmap.createBitmap(880, 880, Bitmap.Config.ARGB_8888)
            c.strokeList.single().render(Canvas(image), Paint())
            fun section(s: Int) = (-95..95).filter {
                val p = origin + direction * s.toFloat() + normal * it.toFloat()
                image.opacity(p.x.toInt(), p.y.toInt()) > 64
            }
            val tip = (740 downTo 560).first { section(it).isNotEmpty() }
            val body = section(480)
            val hairs = section(tip - 4)
            val radius = (body.last() - body.first()) / 2f
            assertTrue(radius > 20f && hairs.size < radius / 2)
            return (hairs.average().toFloat() - (body.first() + body.last()) / 2f) / radius
        }
        for (axis in listOf(Offset(1f, 0f), Offset(0f, 1f))) {
            val a = offset(axis, -0.44f)
            val b = offset(axis, 0.44f)
            val upright = offset(axis, 0f)
            assertTrue("edge positions $a $b $upright", a < -0.65f && b > 0.65f &&
                kotlin.math.abs(upright) < 0.15f)
        }
    }

    @Test fun releaseAdvancesAcrossFramesAndSettlesWithoutChangingEarlierInk() {
        val c = DrawController(PenConfig(brush = BrushStyle.Ink, width = 90f))
        for (i in 0..100) {
            val point = Offset(20f + 10f * i, 70f)
            val input = PointerDynamics(i * 4L, 0.52f - maxOf(i - 94, 0) * 0.05f, 0.4f)
            if (i == 0) c.createStroke(point, input) else c.updateLatestStroke(point, input)
        }
        c.updateLatestStroke(Offset(1020f, 70f), PointerDynamics(404, 0f, 0.4f, lifting = true))
        c.finishStroke()
        val s = c.strokeList.single()
        assertTrue(s.sweepDuration in 12..56)
        fun frame(t: Long) = Bitmap.createBitmap(1200, 140, Bitmap.Config.ARGB_8888).also {
            s.renderAt(Canvas(it), Paint(), t)
        }
        val front = listOf(0, 1, 2, 3).map {
            val image = frame(s.sweepStart + it * s.sweepDuration / 3)
            assertTrue(image.opacity(610, 70) > 110)
            (1199 downTo 0).first { x -> image.opacity(x, 70) > 50 }
        }
        assertTrue("tip $front", front.zipWithNext().all { (a,b) -> b > a })
        val settled = frame(Long.MAX_VALUE)
        s.inkMesh = null
        assertTrue(settled.sameAs(frame(Long.MAX_VALUE)))
    }

    @Test fun fastDryHairsMeetInASingleInkedTip() {
        val c = DrawController(PenConfig(brush = BrushStyle.Ink, width = 112f))
        for (i in 0..48) {
            val point = Offset(40f + 54f * i, 60f)
            val input = PointerDynamics(i * 8L, 0.65f, 0.4f)
            if (i == 0) c.createStroke(point, input) else c.updateLatestStroke(point, input)
        }
        c.finishStroke()
        val image = Bitmap.createBitmap(2700, 120, Bitmap.Config.ARGB_8888)
        c.strokeList.single().render(Canvas(image), Paint())
        fun bands(x: Int) = (10..110).count { image.opacity(x, it) > 72 && image.opacity(x, it - 1) <= 72 }
        val end = 40 + 54 * 48
        assertTrue((end - 600..end - 150).count { bands(it) >= 3 } > 110)
        for (x in end - 22..end - 5) {
            assertEquals("split tip at $x", 1, bands(x))
            assertTrue(image.opacity(x, 60) > 100)
        }
        fun width(back: Int) = (10..110).count { image.opacity(end - back, it) > 72 }
        assertTrue(width(45) > width(24) && width(24) > width(8))
        assertEquals(0, image.opacity(end + 3, 60))
    }

    @Test fun loadedHairpinDoesNotDrawConcentricStripes() {
        val c = DrawController(PenConfig(brush = BrushStyle.Ink, width = 112f))
        val path = (0..99).map { Offset(90f + 4f * it, 165f) } +
            (0..42).map {
                val a = (Math.PI * it / 42).toFloat()
                Offset(490f + 54f * kotlin.math.sin(a), 219f - 54f * kotlin.math.cos(a))
            } + (1..100).map { Offset(490f - 4f * it, 273f) }
        path.forEachIndexed { i, point ->
            val sample = PointerDynamics(i * 5L, 0.75f, 0.4f, Offset(-0.34f, -0.33f))
            if (i == 0) c.createStroke(point, sample) else c.updateLatestStroke(point, sample)
        }
        c.finishStroke()
        val image = Bitmap.createBitmap(720, 400, Bitmap.Config.ARGB_8888)
        c.strokeList.single().render(Canvas(image), Paint())
        // Average along arcs in the belly so paper grain cancels, but
        // a persistent light or dark track at any radius remains visible.
        val bands = (33..81).map { r ->
            (-36..36).map { i ->
                val a = 1.12 * i / 36
                image.opacity(Math.round(515 + r * kotlin.math.cos(a)).toInt(),
                    Math.round(243 + r * kotlin.math.sin(a)).toInt())
            }.average()
        }
        assertTrue("striped turn ${bands.min()}..${bands.max()}", bands.max() - bands.min() < 10)
        assertTrue(bands.min() > 157)
    }

    @Test fun heavyStopCanPrintDeeperInkWhileRespectingTheOpacityControl() {
        fun press(alpha: Float): Bitmap {
            val c = DrawController(PenConfig(brush = BrushStyle.Ink, width = 112f, alpha = alpha))
            for (i in 0..130) {
                val p = Offset(60f + minOf(i, 100) * 4f, 90f)
                val sample = PointerDynamics(5L * i, 1f, 0.4f, Offset(-0.34f, -0.33f))
                if (i == 0) c.createStroke(p, sample) else c.updateLatestStroke(p, sample)
            }
            c.finishStroke()
            return Bitmap.createBitmap(620, 220, Bitmap.Config.ARGB_8888).also {
                c.strokeList.single().render(Canvas(it), Paint())
            }
        }
        val full = press(1f)
        val half = press(0.50f)
        assertTrue((402..475).map { full.opacity(it, 116) }.average() > 191)
        for (x in 380..492) {
            assertTrue(half.opacity(x, 116) <= 128)
            assertEquals(full.opacity(x, 116) * 0.5f, half.opacity(x, 116).toFloat(), 2f)
        }
    }

    @Test fun inkFoldDoesNotStackFullOpacityOverItself() {
        val path = (0..46).map { Offset(35f + 5f * it, 150f) }
        val image = render(path + path.asReversed(), alpha = 0.5f, brush = BrushStyle.Ink)
        for (x in 70..240) assertTrue("fold at $x", image.opacity(x, 150) in 60..128)
    }

    @Test fun repeatedRedReversalsDoNotLeaveOpaqueWedgesOrTintTheBackground() {
        val c = DrawController(PenConfig(brush = BrushStyle.Ink, width = 76f,
            color = androidx.compose.ui.graphics.Color(0xffd42b35), alpha = 0.58f))
        for (i in 0..260) {
            val pt = Offset(72f + 4f * (65 - kotlin.math.abs(i % 130 - 65)), 111f)
            val input = PointerDynamics(i * 8L, 0.82f, 0.4f)
            if (i == 0) c.createStroke(pt, input) else c.updateLatestStroke(pt, input)
        }
        c.finishStroke()
        val bitmap = Bitmap.createBitmap(420, 220, Bitmap.Config.ARGB_8888)
        c.strokeList.single().render(Canvas(bitmap), Paint())
        for (x in 80..332) {
            val a = bitmap.opacity(x, 111)
            assertTrue("opacity at $x was $a", a in 70..124)
            assertEquals(0, bitmap.opacity(x, 66))
            val tint = bitmap.getPixel(x, 111)
            assertTrue(Color.red(tint) in 209..215 && Color.green(tint) in 40..46 && Color.blue(tint) in 50..56)
        }
        assertTrue(bitmap.opacity(342, 111) >= 60)
    }
}
