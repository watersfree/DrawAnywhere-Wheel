package com.shezik.drawanywhere

import androidx.compose.ui.unit.IntOffset
import com.shezik.drawanywhere.view.toolbar.ToolbarBounds
import com.shezik.drawanywhere.view.toolbar.ToolbarEdge
import com.shezik.drawanywhere.view.toolbar.WheelLayout
import org.junit.Assert.*
import org.junit.Test
import kotlin.math.abs

class WheelLayoutTest {
    @Test fun eyeCornersAndPassthroughCanvasStayWithinAndroidsOpacityLimit() {
        for (limit in listOf(0f, 0.5f, 0.75f, 0.8f, 1f)) {
            val alpha = WheelLayout.sharedOpacity(limit)
            val combined = 1f - (1f - alpha) * (1f - alpha)
            assertTrue(alpha in 0f..1f)
            assertTrue(combined <= limit)
            assertEquals(limit, combined, 0.003f)
        }
    }

    @Test fun noCenterDriftAcrossVisibilitySizeOrDensityChanges() {
        for (d in listOf(1f, 1.25f, 2.5f, 2.625f, 3.5f)) {
            for (expanded in listOf(false, true)) for (supportsRegion in listOf(false, true)) {
                val normal = WheelLayout.geometry(d, expanded, true, false, supportsRegion)
                val small = WheelLayout.geometry(d, expanded, true, true, supportsRegion)
                val hidden = WheelLayout.geometry(d, expanded, false, false, supportsRegion)
                assertEquals(0.8f, small.touchDiameter.toFloat() / normal.touchDiameter, 0.005f)
                assertTrue(hidden.touchDiameter < small.touchDiameter)
                for (g in listOf(normal, small, hidden)) {
                    val eye = g.windowOrigin(127) + g.windowSize / 2f
                    assertTrue(abs(eye - (127 + g.normalSize / 2f)) <= 0.5f)
                    if (supportsRegion) assertEquals(normal.windowSize, g.windowSize)
                    else if (g == hidden) assertEquals(g.eyeSize, g.windowSize)
                    else assertEquals(g.touchDiameter + g.normalSize -
                        WheelLayout.geometry(d, false, true, false, false).touchDiameter, g.windowSize)
                }
            }
        }
    }

    @Test fun tabletInputShrinksToTheEyeWithoutMovingTheWindow() {
        val normal = WheelLayout.geometry(2.5f, false, true, false, true)
        val writing = WheelLayout.geometry(2.5f, false, true, true, true)
        val hidden = WheelLayout.geometry(2.5f, false, false, false, true)
        assertEquals(listOf(430, 430, 430), listOf(normal, writing, hidden).map { it.windowSize })
        assertEquals(listOf(410, 328, 130), listOf(normal, writing, hidden).map { it.touchDiameter })
    }

    @Test fun nearestEdgeWithinThresholdWinsAndMiddleIsFree() {
        val bounds = ToolbarBounds(10, 60, 2850, 1700, 430, 430)
        fun at(x: Int, y: Int) = bounds.nearbyEdge(IntOffset(x, y), 2.5f)
        assertEquals(ToolbarEdge.LEFT, at(80, 400))
        assertNull(at(81, 400))
        assertEquals(ToolbarEdge.RIGHT, at(2360, 400))
        assertEquals(ToolbarEdge.TOP, at(46, 70))
        assertEquals(ToolbarEdge.BOTTOM, at(550, 1260))
        assertNull(at(1200, 700))
        assertEquals(IntOffset(2420, 400), bounds.place(IntOffset(2360, 400), ToolbarEdge.RIGHT))
        assertEquals(IntOffset(2360, 400), bounds.place(IntOffset(2360, 400), null))
    }

    @Test fun edgeStaysDockedAfterExpansionRotationAndHiding() {
        for (right in listOf(1800, 2880)) for (expanded in listOf(false, true)) {
            for (visible in listOf(false, true)) {
                val g = WheelLayout.geometry(2.5f, expanded, visible, false, true)
                val size = g.placementSize(visible)
                val bounds = ToolbarBounds(0, 60, right, 1710, size, size, g.margin(visible))
                val origin = bounds.place(IntOffset(100, 500), ToolbarEdge.RIGHT)
                val windowBounds = ToolbarBounds(0, 60, right, 1710, g.windowSize, g.windowSize)
                val placement = g.place(origin, null, windowBounds)
                assertEquals(right, placement.window.x + g.windowSize)
                if (!visible) assertEquals(right,
                    placement.window.x + placement.eye.x + (g.windowSize + g.eyeSize) / 2)
                assertEquals(500, origin.y)
            }
        }
    }

    @Test fun eyeTouchesEachEdgeWithoutMovingTheOpenWheelAnchor() {
        for (d in listOf(1f, 1.25f, 2.5f, 2.625f, 3.5f)) {
            for (expanded in listOf(false, true)) {
                val g = WheelLayout.geometry(d, expanded, false, false, true)
                val gap = (g.fullSize - g.eyeSize) / 2
                assertEquals(IntOffset(-gap, 0), g.eyeOffset(ToolbarEdge.LEFT))
                assertEquals(IntOffset(gap, 0), g.eyeOffset(ToolbarEdge.RIGHT))
                assertEquals(IntOffset(0, -gap), g.eyeOffset(ToolbarEdge.TOP))
                assertEquals(IntOffset(0, gap), g.eyeOffset(ToolbarEdge.BOTTOM))
                assertTrue(abs(2 * gap + g.touchDiameter - g.fullSize) <= 1)
                assertEquals(g.fullSize, g.windowSize)
                assertEquals(IntOffset.Zero, g.eyeOffset(null))
            }
        }
    }

    @Test fun hiddenEyeSnapsByItsOwnRimAndDragsFreeBeyond28dp() {
        for (expanded in listOf(false, true)) for (supportsRegion in listOf(false, true)) {
            val g = WheelLayout.geometry(2.5f, expanded, false, false, supportsRegion)
            val size = g.placementSize(false)
            val bounds = ToolbarBounds(10, 60, 1810, 2800, size, size, g.margin(false))
            val inset = -g.margin(false)
            for ((edge, rim) in mapOf(
                ToolbarEdge.LEFT to IntOffset(10, 500),
                ToolbarEdge.RIGHT to IntOffset(1810 - size, 500),
                ToolbarEdge.TOP to IntOffset(500, 60),
                ToolbarEdge.BOTTOM to IntOffset(500, 2800 - size),
            )) {
                val anchor = rim - IntOffset(inset, inset)
                val inward = when (edge) {
                    ToolbarEdge.LEFT -> IntOffset(1, 0)
                    ToolbarEdge.RIGHT -> IntOffset(-1, 0)
                    ToolbarEdge.TOP -> IntOffset(0, 1)
                    ToolbarEdge.BOTTOM -> IntOffset(0, -1)
                }
                val near = anchor + inward * 70f
                assertEquals(edge, bounds.nearbyEdge(near, 2.5f))
                assertNull(bounds.nearbyEdge(near + inward, 2.5f))
                val docked = bounds.place(near, edge)
                val screen = ToolbarBounds(10, 60, 1810, 2800, g.windowSize, g.windowSize)
                val placement = g.place(docked, null, screen)
                val gap = (g.windowSize - g.eyeSize) / 2
                assertEquals(rim, placement.window + placement.eye + IntOffset(gap, gap))
                assertEquals(docked, bounds.place(docked, null))
            }
        }
    }

    @Test fun manualHideAndIdleStowKeepTheSameWindowAndEyeHeight() {
        for (expanded in listOf(false, true)) for (edge in ToolbarEdge.entries) {
            val open = WheelLayout.geometry(2.5f, expanded, true, false, true)
            val eye = WheelLayout.geometry(2.5f, expanded, false, false, true)
            fun bounds(size: Int, margin: Int = 0) = ToolbarBounds(0, 60, 1800, 2880, size, size, margin)
            val screen = bounds(open.windowSize)
            val anchor = bounds(open.fullSize, open.margin(true)).place(IntOffset(520, 954), edge)
            val hidden = bounds(eye.eyeSize, eye.margin(false)).place(anchor, edge)
            val initial = open.place(anchor, null, screen)
            val manual = eye.place(hidden, null, screen)
            val idle = eye.place(anchor, edge, screen)
            assertEquals(initial.window, manual.window)
            assertEquals(idle, manual)
            assertEquals(eye.eyeOffset(edge), manual.eye)
        }
    }
}
