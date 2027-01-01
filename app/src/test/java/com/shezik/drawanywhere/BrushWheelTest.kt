package com.shezik.drawanywhere

import androidx.compose.ui.geometry.Offset
import com.shezik.drawanywhere.drawing.PointerDynamics
import com.shezik.drawanywhere.model.BrushStyle
import com.shezik.drawanywhere.model.PenConfig
import com.shezik.drawanywhere.model.PenType
import com.shezik.drawanywhere.view.toolbar.wheelSlots
import org.junit.Assert.*
import org.junit.Test

class BrushWheelTest {
    @Test fun sixAndNineDistinctActionsEvenDuringPassthrough() {
        for (passthrough in listOf(false, true)) {
            val small = wheelSlots(false, passthrough)
            val large = wheelSlots(true, passthrough)
            assertEquals(6, small.size)
            assertEquals(9, large.size)
            assertEquals(6, small.toSet().size)
            assertEquals(9, large.toSet().size)
            assertTrue(large.containsAll(small))
            assertEquals("expand", small.first())
            assertEquals("expand", large.first())
            assertFalse(large.contains("visibility"))
            if (passthrough) assertTrue(small.contains("passthrough"))
        }
    }

    private fun line(brush: BrushStyle, pen: PenType = PenType.Pen): DrawController {
        val c = DrawController(PenConfig(penType = pen, width = 10f, brush = brush))
        c.createStroke(Offset.Zero, PointerDynamics(0, 0.05f))
        for (i in 1..20) {
            c.updateLatestStroke(Offset(i * 5f, 0f), PointerDynamics(i * 10L, if (i < 5) 0.05f else 1f))
        }
        c.finishStroke()
        return c
    }

    @Test fun bothPensKeepTheLoadedBrushWidthThroughLiftOff() {
        for (type in listOf(PenType.Pen, PenType.Laser)) {
            val ink = line(BrushStyle.Ink, type).strokeList.single()
            assertEquals(ink.points.size, ink.widths.size)
            assertTrue(ink.widths.last() > 5 * ink.widths.first())
            val dynamic = line(BrushStyle.Dynamic, type).strokeList.single()
            val brush = line(BrushStyle.Brush, type).strokeList.single()
            assertEquals(21, dynamic.widths.size)
            assertTrue(dynamic.widths.last() > 2 * dynamic.widths.first())
            assertTrue(brush.widths[10] > dynamic.widths[10])
            assertEquals(brush.widths[15], brush.widths.last(), 0.12f)
            assertTrue(brush.widths.all { it > 0f && it.isFinite() })
        }
    }

    @Test fun dynamicPenKeepsLightHairlinesAndTracksPressureIndependentOfVelocity() {
        fun width(pressure: Float, step: Float): Float {
            val c = DrawController(PenConfig(width = 20f, brush = BrushStyle.Dynamic))
            c.createStroke(Offset.Zero, PointerDynamics(0, pressure))
            c.updateLatestStroke(Offset(step, 0f), PointerDynamics(10, pressure))
            return c.strokeList.single().widths.last()
        }
        assertEquals(4f, width(0.12f, 10f), 0.5f)
        assertEquals(17.5f, width(0.5f, 10f), 1f)
        assertEquals(23.2f, width(0.6f, 10f), 1f)
        assertEquals(33.9f, width(0.9f, 10f), 1f)
        assertEquals(width(0.6f, 10f), width(0.6f, 48f), 0.01f)
    }

    @Test fun fingerSpeedFallbackAccountsForZoomAndTime() {
        fun width(step: Float, scale: Float): Float {
            val c = DrawController(PenConfig(brush = BrushStyle.Dynamic))
            c.createStroke(Offset.Zero, PointerDynamics(0))
            for (i in 1..20) {
                c.updateLatestStroke(Offset(i * step, 0f), PointerDynamics(i * 10L, null, scale))
            }
            return c.strokeList.single().widths.last()
        }
        assertTrue(width(2f, 1f) > width(20f, 1f))
        assertEquals(width(10f, 1f), width(5f, 2f), 0.001f)
    }

    @Test fun brushThinsDuringFastTravelAndReloadsAtSlowdown() {
        fun sample(step: Offset): Float {
            val c = DrawController(PenConfig(brush = BrushStyle.Brush))
            c.createStroke(Offset.Zero, PointerDynamics(0, 0.7f))
            for (i in 1..30) {
                c.updateLatestStroke(step * i.toFloat(), PointerDynamics(i * 10L, 0.7f))
            }
            return c.strokeList.single().widths.last()
        }
        assertTrue(sample(Offset(4f, 0f)) > 2 * sample(Offset(20f, 0f)))
        val c = DrawController(PenConfig(width = 16f, brush = BrushStyle.Brush))
        c.createStroke(Offset.Zero, PointerDynamics(0, 0.66f))
        var x = 0f
        for (i in 1..30) {
            x += if (i in 6..20) 25f else 2f
            c.updateLatestStroke(Offset(x, 0f), PointerDynamics(i * 10L, 0.66f))
        }
        val widths = c.strokeList.single().widths.toList()
        assertTrue(widths[4] > widths[19] * 2)
        assertTrue(widths[29] > widths[19] * 2)
        c.finishStroke()
        assertEquals(widths, c.strokeList.single().widths)
    }

    @Test fun eraserSplitsAndUndoRedoPreserveWidths() {
        val c = line(BrushStyle.Brush)
        val original = c.strokeList.single()
        c.setPenConfig(PenConfig(penType = PenType.PixelEraser, width = 4f))
        c.createStroke(Offset(50f, 0f))
        c.finishStroke()
        val fragments = c.strokeList.toList()
        assertEquals(2, fragments.size)
        assertEquals(original.widths.take(10), fragments.first().widths)
        assertEquals(original.widths.takeLast(10), fragments.last().widths)
        assertTrue(fragments.all { it.brush == BrushStyle.Brush && it.points.size == it.widths.size })
        c.undo()
        assertSame(original, c.strokeList.single())
        c.redo()
        assertEquals(fragments, c.strokeList)
    }

    @Test fun laserStillExpiresAndStaysOutOfHistory() {
        for (style in BrushStyle.entries) {
            val c = line(style, PenType.Laser)
            assertFalse(c.canUndo.value)
            val modified = c.strokeList.single().modifiedAt
            c.removeExpiredStrokes(modified + 2999)
            assertEquals(1, c.strokeList.size)
            c.removeExpiredStrokes(modified + 3001)
            assertTrue(c.strokeList.isEmpty())
        }
    }

    @Test fun stationaryPressureSamplesDoNotCreateInvalidSegments() {
        val c = DrawController(PenConfig(brush = BrushStyle.Brush))
        c.createStroke(Offset.Zero, PointerDynamics(10, Float.NaN))
        c.updateLatestStroke(Offset.Zero, PointerDynamics(10, 2f))
        c.finishStroke()
        val stroke = c.strokeList.single()
        assertEquals(1, stroke.points.size)
        assertTrue(stroke.widths.single().isFinite())
    }

    @Test fun inkFlicksNarrowWhileLoadedHairsStayBroad() {
        fun line(step: Float, pressure: Float?) = DrawController(
            PenConfig(brush = BrushStyle.Ink, width = 40f)
        ).apply {
            createStroke(Offset.Zero, PointerDynamics(0, pressure))
            for (i in 1..40) updateLatestStroke(Offset(i * step, 0f), PointerDynamics(10L * i, pressure))
            finishStroke()
        }.strokeList.single()
        val loaded = line(4f, 0.95f)
        val fast = line(25f, 0.65f)
        assertTrue(loaded.widths[20] > fast.widths[20] * 2f)
        assertTrue(fast.widths.last() < fast.widths[20] / 3f)
        assertTrue(loaded.widths.last() >= loaded.widths[20] * 0.8f)
        assertTrue(line(2f, null).widths[20] > line(20f, null).widths[20])
    }

    @Test fun inkLoadsGraduallyReleasesTheTipAndRetainsPaperTextureOnErase() {
        val c = DrawController(PenConfig(brush = BrushStyle.Ink, width = 112f))
        for (i in 0..100) {
            val point = Offset(10f * i, 0f)
            val sample = PointerDynamics(8L * i, when (i) {
                in 0..10 -> 0.16f
                in 11..80 -> 0.96f
                else -> 0.12f
            }, 0.4f)
            if (i == 0) c.createStroke(point, sample) else c.updateLatestStroke(point, sample)
        }
        c.finishStroke()
        val ink = c.strokeList.single()
        assertTrue(ink.widths.first() < 1f && ink.widths.last() < 1f)
        assertTrue(ink.widths[10] < 10f && ink.widths[60] in 78f..96f)
        assertTrue(ink.wetness[60] > ink.wetness[10] + 0.4f)
        c.setPenConfig(PenConfig(penType = PenType.PixelEraser, width = 8f))
        c.createStroke(Offset(500f, 0f))
        c.finishStroke()
        assertEquals(2, c.strokeList.size)
        assertEquals(ink.wetness.take(50), c.strokeList.first().wetness)
        assertEquals(ink.wetness.takeLast(50), c.strokeList.last().wetness)
        assertEquals(ink.contacts.take(50), c.strokeList.first().contacts)
        assertEquals(ink.contacts.takeLast(50), c.strokeList.last().contacts)
        c.undo()
        assertSame(ink, c.strokeList.single())
    }

    @Test fun inkRespondsToTiltAndStationaryLoadWithoutLosingTheReleaseCoordinate() {
        fun draw(tilt: Float, wait: Boolean): com.shezik.drawanywhere.model.Stroke {
            val c = DrawController(PenConfig(brush = BrushStyle.Ink, width = 90f))
            fun input(i: Int) = PointerDynamics(8L * i, 0.86f, 0.4f, Offset(0f, tilt))
            c.createStroke(Offset.Zero, input(0))
            if (wait) for (i in 1..20) c.updateLatestStroke(Offset.Zero, input(i))
            for (i in 1..40) c.updateLatestStroke(Offset(i * 8f, 0f), input(i + if (wait) 20 else 0))
            c.updateLatestStroke(Offset(330f, 0f), input(61).copy(pressure = 0f, lifting = true))
            c.finishStroke()
            return c.strokeList.single()
        }
        val moving = draw(0f, false)
        val paused = draw(0.7f, true)
        assertTrue(paused.widths.first() > moving.widths.first() * 10)
        assertEquals(0f, moving.points[30].y, 0.001f)
        assertTrue(paused.points[30].y < -2f)
        assertEquals(330f, paused.points.last().x, 0.001f)
        assertEquals(paused.points[40].y, paused.points.last().y, 1f)
        assertTrue(paused.widths.last() > paused.widths[30] * 0.8f)
    }

    @Test fun wetHairsDeflectOnTheOutsideAndRelaxAfterTheTurn() {
        fun turn(side: Float): List<Float> {
            val c = DrawController(PenConfig(brush = BrushStyle.Ink, width = 84f))
            for (i in 0..56) {
                val point = Offset(minOf(i, 20) * 20f, maxOf(0, i - 20) * side * 20f)
                val input = PointerDynamics(8L * i, 0.74f, 0.4f)
                if (i == 0) c.createStroke(point, input) else c.updateLatestStroke(point, input)
            }
            c.finishStroke()
            val stroke = c.strokeList.single()
            assertEquals(stroke.points.size, stroke.contacts.size)
            return stroke.contacts.map { it.flex }
        }
        val down = turn(1f)
        val up = turn(-1f)
        assertEquals(0f, down[20], 0.001f)
        assertTrue(down[22] > 0.45f)
        assertEquals(down[22], -up[22], 0.001f)
        assertTrue(down[28] > 0.10f)
        assertTrue(down.last() < 0.05f)
    }

    @Test fun retraceReleasesStoredBendAndOuterHairsFollowTheCore() {
        fun samples(dx: Float, dy: Float) = DrawController(
            PenConfig(brush = BrushStyle.Ink, width = 106f)
        ).apply {
            for (i in 0..70) {
                val point = Offset(20f * minOf(i, 24), 0f) + Offset(dx, dy) * maxOf(0, i - 24).toFloat()
                val input = PointerDynamics(i * 8L, 0.9f, 0.4f)
                if (i == 0) createStroke(point, input) else updateLatestStroke(point, input)
            }
            finishStroke()
        }.strokeList.single().contacts
        val back = samples(-20f, 0f)
        val corner = samples(0f, 20f)
        assertTrue(back.all { it.flex == 0f && it.outer == 0f })
        assertTrue(back.take(25).all { it.compression == 0f })
        assertTrue(back.drop(25).maxOf { it.compression } > 0.22f)
        assertTrue(back.drop(28).minOf { it.compression } < -0.005f)
        assertEquals(0f, back.last().compression, 0.001f)
        assertTrue(corner[26].flex > corner[26].outer)
        assertTrue(corner[31].flex < corner[31].outer)
        assertEquals(0f, corner.last().outer, 0.01f)
    }

    @Test fun continuousLiftAndPressTrackAtDifferentSamplingRates() {
        fun sample(ms: Int) = DrawController(PenConfig(brush = BrushStyle.Ink, width = 112f)).apply {
            for (t in 0..1152 step ms) {
                val pressure = 0.5f - 0.46f * kotlin.math.cos(4f * Math.PI.toFloat() * t / 1152)
                val point = Offset(t * 0.9f, 21f)
                val input = PointerDynamics(t.toLong(), pressure, 0.4f)
                if (t == 0) createStroke(point, input) else updateLatestStroke(point, input)
            }
            finishStroke()
        }.strokeList.single()
        val slow = sample(16)
        val fast = sample(4)
        for (i in slow.points.indices) {
            assertEquals(slow.widths[i], fast.widths[4 * i], 1.5f)
            assertEquals(slow.wetness[i], fast.wetness[4 * i], 0.023f)
        }
        assertTrue(fast.wetness.zipWithNext().all { (a, b) -> kotlin.math.abs(a-b) < 0.035f })
        assertTrue(fast.widths[80] > fast.widths[144] * 5f)
        assertTrue(fast.wetness[80] > fast.wetness[144] + 0.4f)
    }

    @Test fun liftingWithoutTravelDoesNotDeleteThePrintedHeel() {
        val c = DrawController(PenConfig(brush = BrushStyle.Ink, width = 80f))
        c.createStroke(Offset.Zero, PointerDynamics(0, 0.2f))
        for (i in 1..35) c.updateLatestStroke(Offset(i * 6f, 0f), PointerDynamics(8L * i, 0.95f))
        val ink = c.strokeList.single()
        val heel = ink.widths.last()
        val tone = ink.wetness.last()
        for (i in 36..60) c.updateLatestStroke(Offset(210f, 0f), PointerDynamics(i * 8L, 0.05f))
        assertTrue(ink.widths.last() >= heel && ink.wetness.last() >= tone)
        c.updateLatestStroke(Offset(215f, 0f), PointerDynamics(488L, 0.05f))
        assertTrue(ink.widths.last() < heel / 3f)
        c.finishStroke()
        assertTrue(ink.widths[35] >= heel && ink.wetness[35] >= tone)
        assertTrue(ink.widths.last() < 1f)
    }

    @Test fun stylusUpExtendsBothSolidNibsWithoutDroppingPressure() {
        for (style in listOf(BrushStyle.Dynamic, BrushStyle.Brush)) {
            val c = DrawController(PenConfig(brush = style, width = 20f))
            c.createStroke(Offset.Zero, PointerDynamics(0, 0.8f))
            for (i in 1..20) c.updateLatestStroke(Offset(i * 4f, 0f), PointerDynamics(8L * i, 0.8f))
            c.updateLatestStroke(Offset(84f, 0f), PointerDynamics(168L, 0f, lifting = true))
            c.finishStroke()
            val s = c.strokeList.single()
            assertEquals(Offset(84f, 0f), s.points.last())
            assertEquals(s.widths[20], s.widths.last(), 0.05f)
        }
    }

    @Test fun bristlesSeparateOnAccelerationAndRegroupOnSlowPress() {
        val c = DrawController(PenConfig(brush = BrushStyle.Ink, width = 98f))
        c.createStroke(Offset.Zero, PointerDynamics(0, 0.65f))
        var x = 0f
        for (i in 1..65) {
            x += if (i in 16..35) 24f else 3f
            c.updateLatestStroke(Offset(x, 0f), PointerDynamics(8L * i, 0.65f))
        }
        val contacts = c.strokeList.single().contacts
        assertEquals(0f, contacts[15].separation, 0.001f)
        assertTrue(contacts[35].separation > 0.6f)
        assertTrue(contacts[38].separation > 0.3f)
        assertTrue(contacts.last().separation < 0.03f)
    }

    @Test fun sparseLiftGathersInStagesAndEndsOnTheLastCoordinate() {
        val c = DrawController(PenConfig(brush = BrushStyle.Ink, width = 100f))
        c.createStroke(Offset.Zero, PointerDynamics(0, 0.86f))
        for (i in 1..60) c.updateLatestStroke(Offset(i * 6f, 0f), PointerDynamics(8L * i, 0.86f))
        c.updateLatestStroke(Offset(580f, 0f), PointerDynamics(520, 0f, lifting = true))
        c.finishStroke()
        val s = c.strokeList.single()
        assertEquals(Offset(580f, 0f), s.points.last())
        assertEquals(s.points.size, s.contacts.size)
        assertEquals(s.points.size, s.wetness.size)
        assertEquals(s.points.size, s.widths.size)
        assertTrue(s.widths.takeLast(5).zipWithNext().all { (a,b) -> a > b })
        assertTrue(s.contacts.takeLast(5).zipWithNext().all { (a,b) -> a.gather < b.gather && a.time < b.time })
        assertEquals(1f, s.contacts.last().gather, 0.001f)
        assertTrue(s.widths.last() < 1f)
    }

    @Test fun midPressureOpensTheBellyOppositeToTheShaft() {
        fun line(pressure: Float, angle: Float) = DrawController(
            PenConfig(brush = BrushStyle.Ink, width = 112f)
        ).apply {
            for (i in 0..96) {
                val input = PointerDynamics(i * 4L, pressure, 0.4f, Offset(0f, angle))
                val p = Offset(5f * i, 0f)
                if (i == 0) createStroke(p, input) else updateLatestStroke(p, input)
            }
        }.strokeList.single()
        val middle = line(0.38f, -0.36f)
        assertTrue(middle.widths.last() in 55f..75f)
        assertTrue(middle.points.last().y in 13f..25f)
        assertEquals(-middle.points.last().y, line(0.38f, 0.36f).points.last().y, 0.01f)
        assertTrue(line(0.22f, 0f).widths.last() < middle.widths.last() * 0.6f)
        assertTrue(line(0.8f, 0f).widths.last() > middle.widths.last())
    }

    @Test fun releaseCarriesOnlyMovingHairsAndKeepsTheContactPoint() {
        fun gesture(lift: Boolean, pause: Boolean) = DrawController(
            PenConfig(brush = BrushStyle.Ink, width = 100f)
        ).apply {
            for (i in 0..80) {
                val force = if (lift && i > 74) 0.43f - (i - 74) * 0.04f else 0.43f
                val input = PointerDynamics(i * 4L, force, 0.4f)
                val point = Offset(7f * i, 0f)
                if (i == 0) createStroke(point, input) else updateLatestStroke(point, input)
            }
            val end = Offset(560f, 0f)
            updateLatestStroke(end, PointerDynamics(if (pause) 400L else 324L, 0f, 0.4f, lifting = true))
            finishStroke()
        }.strokeList.single()
        val moving = gesture(true, false)
        assertTrue(moving.points.contains(Offset(560f, 0f)))
        assertTrue(moving.points.last().x in 575f..664f)
        assertTrue(moving.widths.last() < 1f)
        assertEquals(moving.points.size, moving.contacts.size)
        assertEquals(moving.points.size, moving.wetness.size)
        assertEquals(560f, gesture(true, true).points.last().x, 0f)
        assertEquals(560f, gesture(false, false).points.last().x, 0f)
    }

    @Test fun pressureVelocityAndAccelerationShapeTheRunOut() {
        fun runOut(v: Float, accel: Float = 0f, drop: Float = 0.24f, dt: Int = 4): Float {
            val c = DrawController(PenConfig(brush = BrushStyle.Ink, width = 112f))
            // Same lift velocity, with different acceleration over the last 64 ms.
            var x = 0f
            for (ms in 0..320 step dt) {
                val t = (ms - 320).coerceAtLeast(-64)
                val input = PointerDynamics(ms.toLong(), 0.46f - drop * (1f + t / 24f).coerceAtLeast(0f), 0.4f)
                if (ms == 0) c.createStroke(Offset.Zero, input) else {
                    x += (v + accel * (t - dt / 2f)) * dt / 0.4f
                    c.updateLatestStroke(Offset(x, 0f), input)
                }
            }
            c.updateLatestStroke(Offset(x, 0f), PointerDynamics(324L, 0f, 0.4f, lifting = true))
            c.finishStroke()
            val s = c.strokeList.single()
            assertTrue(s.contacts.takeLast(8).zipWithNext().all { (a,b) -> b.time > a.time })
            return s.points.last().x - x
        }
        val steady = runOut(0.76f)
        val faster = runOut(0.76f, 0.007f)
        val braking = runOut(0.76f, -0.007f)
        assertTrue("acceleration $faster $steady $braking", faster > steady && steady > braking)
        assertTrue(runOut(1.24f) > steady && steady > runOut(0.37f))
        assertTrue(runOut(0.76f, drop = 0.06f) < steady)
        assertEquals(steady, runOut(0.76f, dt = 8), 5f)
    }

    @Test fun sideLiftBendsGraduallyAndMirrorsWithThePen() {
        fun flick(side: Float) = DrawController(PenConfig(brush = BrushStyle.Ink, width = 112f)).apply {
            for (i in 0..80) {
                val pressure = 0.50f - (i - 74).coerceAtLeast(0) * 0.046f
                val input = PointerDynamics(i * 4L, pressure, 0.4f, Offset(0f, side))
                val point = Offset(12f * i, 0f)
                if (i == 0) createStroke(point, input) else updateLatestStroke(point, input)
            }
            updateLatestStroke(Offset(960f, 0f), PointerDynamics(324, 0f, 0.4f, lifting = true))
            finishStroke()
        }.strokeList.single()
        val a = flick(0.46f)
        val b = flick(-0.46f)
        assertTrue(a.points.size >= 88)
        assertTrue(a.widths.takeLast(8).zipWithNext().all { (p,q) -> p > q })
        assertTrue(a.points[84].y < a.points.last().y - 1f)
        for (i in 80..a.points.lastIndex) {
            assertEquals(a.points[i].y, -b.points[i].y, 0.01f)
            assertEquals(a.widths[i], b.widths[i], 0.01f)
        }
    }

    @Test fun rollingTheLoadedFootSpendsPartOfItsForwardReach() {
        fun draw(rotation: Float): Float {
            val d = com.shezik.drawanywhere.drawing.BrushDynamics(BrushStyle.Ink, 112f)
            for (i in 0..80) {
                val angle = rotation * (i - 73).coerceAtLeast(0)
                val delta = Offset(kotlin.math.cos(angle), kotlin.math.sin(angle)) * 6f
                d.sample(delta, PointerDynamics(i * 4L, 0.56f - (i - 75).coerceAtLeast(0) * 0.07f, 0.4f))
            }
            d.sample(Offset.Zero, PointerDynamics(324, 0f, 0.4f, lifting = true))
            return requireNotNull(d.ink?.releaseSweep(480f)).length
        }
        val bent = draw(0.14f)
        assertEquals(bent, draw(-0.14f), 0.1f)
        assertTrue(bent > 10f && bent < 0.86f * draw(0f))
    }

    @Test fun hookAfterAContinuousTurnCanExitAcrossTheIncomingStroke() {
        val d = com.shezik.drawanywhere.drawing.BrushDynamics(BrushStyle.Ink, 112f)
        for (i in 0..60) d.sample(Offset(0f, 6f), PointerDynamics(i * 4L, 0.5f, 0.4f))
        val exit = listOf(-1 to 4, -2 to 3, -3 to 2, -4 to 1, -4 to 0, -4 to 0,
            -4 to -1, -5 to -2, -5 to -3, -5 to -4, -6 to -5, -7 to -7)
        exit.forEachIndexed { i, (x, y) ->
            d.sample(Offset(x.toFloat(), y.toFloat()),
                PointerDynamics(244L + i * 4, 0.5f - (i - 6).coerceAtLeast(0) * 0.07f, 0.4f))
        }
        d.sample(Offset.Zero, PointerDynamics(292, 0f, 0.4f, lifting = true))
        val tail = requireNotNull(d.ink?.releaseSweep(410f))
        assertTrue(tail.direction.x < -0.5f && tail.direction.y < 0f)
        assertTrue(tail.length in 10f..62f)
    }

    @Test fun slipAfterAPlantedStopDoesNotLaunchASecondTail() {
        val s = DrawController(PenConfig(brush = BrushStyle.Ink, width = 112f)).apply {
            createStroke(Offset.Zero, PointerDynamics(0, 0.48f, 0.4f))
            for (i in 1..100) updateLatestStroke(Offset(5f * minOf(i, 60), 0f),
                PointerDynamics(i * 4L, 0.48f, 0.4f))
            for (i in 1..4) updateLatestStroke(Offset(300f - 6f * i, 0f),
                PointerDynamics(400 + i * 4L, 0.48f - i * 0.09f, 0.4f))
            updateLatestStroke(Offset(276f, 0f), PointerDynamics(420, 0f, 0.4f, lifting = true))
            finishStroke()
        }.strokeList.single()
        assertEquals(276f, s.points.last().x, 0.01f)
        assertTrue(s.widths.last() > s.widths[60] * 0.7f)
    }

    @Test fun samePressureWithFasterMotionTransfersLessInkForBothTools() {
        for (type in listOf(PenType.Pen, PenType.Laser)) {
            fun sample(step: Float, scale: Float): Float {
                val c = DrawController(PenConfig(type, brush = BrushStyle.Ink, width = 112f))
                c.createStroke(Offset.Zero, PointerDynamics(0, 0.65f, scale))
                for (i in 1..32) {
                    c.updateLatestStroke(Offset(i * step, 0f), PointerDynamics(i * 8L, 0.65f, scale))
                }
                return c.strokeList.single().wetness.last()
            }
            val fast = sample(54f, 0.4f)
            assertTrue(fast < sample(11f, 0.4f) * 0.6f)
            assertEquals(fast, sample(27f, 0.8f), 0.001f)
        }
    }
}
