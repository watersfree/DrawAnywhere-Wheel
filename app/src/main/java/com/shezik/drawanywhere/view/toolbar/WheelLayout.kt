package com.shezik.drawanywhere.view.toolbar

import androidx.compose.ui.unit.IntOffset
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** All dimensions are in dp until resolved for a particular overlay. */
internal object WheelLayout {
    const val COMPACT = 164
    const val EXPANDED = 208
    const val EYE = 52
    const val PADDING = 4
    const val WRITING_SCALE = 0.80f

    fun diameter(expanded: Boolean) = if (expanded) EXPANDED else COMPACT

    // For two overlapping windows Android combines opacity as 1 - (1 - alpha)^2.
    fun sharedOpacity(limit: Float) = (1f - sqrt(1f - limit) - 0.001f).coerceAtLeast(0f)

    data class Placement(val window: IntOffset, val eye: IntOffset)

    /** Persist the normal six-button origin, independent of any temporary appearance. */
    data class Geometry(
        val normalSize: Int,
        val fullSize: Int,
        val windowSize: Int,
        val touchDiameter: Int,
        val eyeSize: Int,
    ) {
        val eyeOnly get() = touchDiameter == eyeSize

        // The hidden eye travels all the way through the wheel's shadow padding.
        // The saved position always refers to the open wheel.
        fun eyeOffset(edge: ToolbarEdge?): IntOffset {
            val travel = (fullSize - eyeSize) / 2
            return when (edge) {
                ToolbarEdge.LEFT -> IntOffset(-travel, 0)
                ToolbarEdge.RIGHT -> IntOffset(travel, 0)
                ToolbarEdge.TOP -> IntOffset(0, -travel)
                ToolbarEdge.BOTTOM -> IntOffset(0, travel)
                null -> IntOffset.Zero
            }
        }

        // A manually hidden eye can be dragged all the way to the edge. A
        // temporarily stowed wheel keeps its open anchor for the return slide.
        fun placementSize(canvasVisible: Boolean) = if (canvasVisible) fullSize else eyeSize
        fun margin(canvasVisible: Boolean) = (placementSize(canvasVisible) - normalSize) / 2
        fun windowOrigin(origin: Int) = origin + (normalSize - windowSize) / 2

        fun place(origin: IntOffset, stowedEdge: ToolbarEdge?, screen: ToolbarBounds): Placement {
            val centerAligned = IntOffset(windowOrigin(origin.x), windowOrigin(origin.y))
            if (!eyeOnly) return Placement(centerAligned, IntOffset.Zero)
            val desired = centerAligned + eyeOffset(stowedEdge)
            // Keep the window at its open position near an edge. Resizing and
            // repositioning it together can trigger a second, vertical system slide.
            val window = screen.place(desired, null)
            return Placement(window, desired - window)
        }
    }

    fun geometry(
        density: Float, expanded: Boolean, visible: Boolean, reduced: Boolean, supportsRegion: Boolean,
    ): Geometry {
        val padding = 2 * (PADDING * density).roundToInt()
        val normal = (COMPACT * density).roundToInt() + padding
        val ring = (diameter(expanded) * density).roundToInt()
        val eye = (EYE * density).roundToInt()
        val hit = when {
            !visible -> eye
            reduced -> (ring * WRITING_SCALE).roundToInt()
            else -> ring
        }
        // Keep a stable frame when Android supports circular input regions.
        val window = when {
            supportsRegion -> ring + padding
            !visible -> eye
            else -> hit + padding
        }
        return Geometry(normal, ring + padding, window, hit, eye)
    }
}

enum class ToolbarEdge { LEFT, RIGHT, TOP, BOTTOM }

/** Bounds of the saved toolbar origin, excluding system bars and cutouts. */
internal class ToolbarBounds(
    left: Int, top: Int, right: Int, bottom: Int,
    width: Int, height: Int, margin: Int = 0,
) {
    private val minX = left + margin
    private val minY = top + margin
    private val maxX = maxOf(minX, right - width + margin)
    private val maxY = maxOf(minY, bottom - height + margin)

    fun place(origin: IntOffset, edge: ToolbarEdge?): IntOffset = IntOffset(
        when (edge) {
            ToolbarEdge.LEFT -> minX
            ToolbarEdge.RIGHT -> maxX
            else -> origin.x.coerceIn(minX, maxX)
        },
        when (edge) {
            ToolbarEdge.TOP -> minY
            ToolbarEdge.BOTTOM -> maxY
            else -> origin.y.coerceIn(minY, maxY)
        },
    )

    fun nearbyEdge(origin: IntOffset, density: Float): ToolbarEdge? {
        val point = place(origin, null)
        val distances = mapOf(
            ToolbarEdge.LEFT to point.x - minX, ToolbarEdge.RIGHT to maxX - point.x,
            ToolbarEdge.TOP to point.y - minY, ToolbarEdge.BOTTOM to maxY - point.y,
        )
        return distances.minBy { it.value }.takeIf { it.value <= 28f * density }?.key
    }
}
