package com.shezik.drawanywhere.drawing

import android.graphics.Path
import androidx.compose.ui.geometry.Offset

/** Convex brush footprint, in radii, clockwise in screen coordinates.
 * The upper left cuts into the page, the opposite heel is rounded. */
internal object BrushNib {
    private val x = floatArrayOf(
        -1f, -0.99f, -0.94f, -0.52f, 0.12f, 0.56f, 0.77f, 0.9f, 0.98f, 1f, 0.98f,
        0.92f, 0.82f, 0.68f, 0.51f, 0.30f, 0.03f, -0.25f, -0.50f, -0.71f, -0.87f, -0.96f, -1f
    )
    private val y = floatArrayOf(
        -0.88f, -0.96f, -0.98f, -0.85f, -0.59f, -0.36f, -0.20f, -0.03f, 0.15f, 0.34f, 0.52f,
        0.7f, 0.85f, 0.95f, 1f, 0.98f, 0.88f, 0.73f, 0.52f, 0.26f, -0.04f, -0.34f, -0.64f
    )
    private val nx = FloatArray(x.size) { y[(it + 1) % x.size] - y[it] }
    private val ny = FloatArray(x.size) { x[it] - x[(it + 1) % x.size] }
    private val projection = FloatArray(x.size) { nx[it] * x[it] + ny[it] * y[it] }

    /**
     * Trace the convex hull swept between two scaled copies of the same nib.
     * For each edge, the stamp farther along its outward normal owns that edge.
     * When ownership changes, join the two matching vertices along the common
     * tangent. This also handles a stationary tap and a large pressure jump.
     */
    fun sweep(path: Path, a: Offset, ra: Float, b: Offset, rb: Float) {
        val dx = b.x - a.x
        val dy = b.y - a.y
        val dr = rb - ra
        var previous = false
        for (i in x.indices) {
            val next = nx[i] * dx + ny[i] * dy + projection[i] * dr > 0f
            val center = if (next) b else a
            val radius = if (next) rb else ra
            if (i == 0) {
                path.moveTo(center.x + x[i] * radius, center.y + y[i] * radius)
            } else if (next != previous) {
                path.lineTo(center.x + x[i] * radius, center.y + y[i] * radius)
            }
            val j = if (i == x.lastIndex) 0 else i + 1
            path.lineTo(center.x + x[j] * radius, center.y + y[j] * radius)
            previous = next
        }
        path.close()
    }
}
