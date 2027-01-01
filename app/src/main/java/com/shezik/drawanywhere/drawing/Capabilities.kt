package com.shezik.drawanywhere.drawing

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import androidx.compose.ui.geometry.Offset
import com.shezik.drawanywhere.util.distance
import com.shezik.drawanywhere.util.distancePointToLineSegment
import com.shezik.drawanywhere.util.hitTestRectEdge
import com.shezik.drawanywhere.model.BrushStyle
import com.shezik.drawanywhere.model.Stroke

/** Renders a stroke onto [canvas] using [paint]. */
interface Renderer {
    fun render(stroke: Stroke, canvas: Canvas, paint: Paint, now: Long)
}

/** Tests whether [point] within [radius] hits this stroke. */
interface HitTester {
    fun hitTest(stroke: Stroke, point: Offset, radius: Float): Boolean
}

// ── Concrete renderers ──────────────────────────────────────────────

object PenRenderer : Renderer {
    override fun render(stroke: Stroke, canvas: Canvas, paint: Paint, now: Long) {
        drawInk(stroke, canvas, paint, now = now)
    }

    internal fun drawInk(stroke: Stroke, canvas: Canvas, paint: Paint, scale: Float = 1f, now: Long = Long.MAX_VALUE) {
        val variable = stroke.widths.isNotEmpty()
        if (variable && stroke.brush == BrushStyle.Ink && scale == 1f) {
            InkBrush.draw(stroke, canvas, paint, now)
            return
        }
        paint.strokeWidth = stroke.width * scale
        if (stroke.points.size == 1 && stroke.brush != BrushStyle.Brush) {
            paint.strokeWidth = (stroke.widths.firstOrNull() ?: stroke.width) * scale
            val p = stroke.points.first()
            canvas.drawPoint(p.x, p.y, paint)
            return
        }
        val glow = variable && scale != 1f
        val cached = if (glow) stroke.glowPath else stroke.inkPath
        val path = cached ?: if (variable) buildRibbon(stroke, scale) else buildPath(stroke.points)
        if (stroke.finished && cached == null) {
            if (glow) stroke.glowPath = path else stroke.inkPath = path
        }
        val previousStyle = paint.style
        if (variable) paint.style = Paint.Style.FILL
        canvas.drawPath(path, paint)
        paint.style = previousStyle
    }

    fun buildPath(points: List<Offset>): Path {
        val p = Path()
        if (points.isEmpty()) return p
        p.moveTo(points[0].x, points[0].y)
        for (i in 0 until points.lastIndex) {
            val a = points[i]
            val mid = (a + points[i + 1]) / 2f
            if (i == 0) p.lineTo(mid.x, mid.y) else p.quadTo(a.x, a.y, mid.x, mid.y)
        }
        p.lineTo(points.last().x, points.last().y)
        return p
    }

    /**
     * Follow the same midpoint quadratics as fixed ink. Interpolate radius along the
     * curve and union the nib sweeps or circular strips in one nonzero-winding fill.
     * A translucent stroke therefore has no dark seams or dots at sample boundaries.
     */
    private fun buildRibbon(stroke: Stroke, scale: Float): Path {
        val points = stroke.points
        val widths = stroke.widths
        val path = Path()
        var prev = points.first()
        var radius = widths.first() * scale / 2f
        val angled = stroke.brush == BrushStyle.Brush
        if (!angled) path.addCircle(prev.x, prev.y, radius, Path.Direction.CW)
        if (points.size == 1) {
            BrushNib.sweep(path, prev, radius, prev, radius)
            return path
        }

        fun connect(next: Offset, r: Float) {
            if (angled) {
                BrushNib.sweep(path, prev, radius, next, r)
                prev = next
                radius = r
                return
            }
            val d = next - prev
            val length = d.getDistance()
            if (length > 0.001f) {
                val normal = Offset(d.y, -d.x) / length
                val a = normal * radius
                val b = normal * r
                path.moveTo(prev.x + a.x, prev.y + a.y)
                path.lineTo(next.x + b.x, next.y + b.y)
                path.lineTo(next.x - b.x, next.y - b.y)
                path.lineTo(prev.x - a.x, prev.y - a.y)
                path.close()
            }
            path.addCircle(next.x, next.y, r, Path.Direction.CW)
            prev = next
            radius = r
        }

        for (i in 0 until points.lastIndex) {
            val start = prev
            val startR = radius
            val control = points[i]
            val controlR = widths[i] * scale / 2f
            val end = (control + points[i + 1]) / 2f
            val endR = (widths[i] + widths[i + 1]) * scale / 4f
            // Only subdivide where the quadratic bends away from its chord.
            val bend = (control - (start + end) / 2f).getDistance()
            val steps = if (i == 0) 1 else (1 + kotlin.math.sqrt(bend).toInt()).coerceAtMost(8)
            for (j in 1..steps) {
                val t = j.toFloat() / steps
                val u = 1f - t
                connect(
                    start * (u * u) + control * (2f * t * u) + end * (t * t),
                    startR * u * u + controlR * 2f * t * u + endR * t * t,
                )
            }
        }
        connect(points.last(), widths.last() * scale / 2f)
        return path
    }
}

object RectRenderer : Renderer {
    override fun render(stroke: Stroke, canvas: Canvas, paint: Paint, now: Long) {
        val pts = stroke.points
        if (pts.size < 2) return
        val (p0, p1) = pts[0] to pts[1]
        canvas.drawRect(minOf(p0.x, p1.x), minOf(p0.y, p1.y), maxOf(p0.x, p1.x), maxOf(p0.y, p1.y), paint)
    }
}

object OvalRenderer : Renderer {
    override fun render(stroke: Stroke, canvas: Canvas, paint: Paint, now: Long) {
        val pts = stroke.points
        if (pts.size < 2) return
        val (p0, p1) = pts[0] to pts[1]
        canvas.drawOval(RectF(minOf(p0.x, p1.x), minOf(p0.y, p1.y), maxOf(p0.x, p1.x), maxOf(p0.y, p1.y)), paint)
    }
}

object LaserRenderer : Renderer {
    /** Fraction of TTL before fade begins. */
    private const val FADE_START = 0.7f
    /** Glow width multiplier relative to stroke width. */
    private const val GLOW_WIDTH = 2.5f
    /** Glow alpha as fraction of the stroke's own alpha. */
    private const val GLOW_ALPHA = 0.4f

    override fun render(stroke: Stroke, canvas: Canvas, paint: Paint, now: Long) {
        val ttl = stroke.penType.ttlMs
        val elapsed = now - stroke.modifiedAt

        val fade = if (ttl == null) 1f
            else if (elapsed > ttl) return
            else if (elapsed < ttl * FADE_START) 1f
            else ((ttl - elapsed) / (ttl * (1f - FADE_START))).coerceIn(0f, 1f)

        val baseAlpha = paint.alpha.toFloat()

        // Glow: wider and dimmer, derived from the stroke's own color/alpha
        paint.alpha = (baseAlpha * GLOW_ALPHA * fade).toInt().coerceIn(0, 255)
        PenRenderer.drawInk(stroke, canvas, paint, GLOW_WIDTH)

        // Core: normal width, stroke's full alpha
        paint.alpha = (baseAlpha * fade).toInt().coerceIn(0, 255)
        PenRenderer.drawInk(stroke, canvas, paint)
    }
}

// ── Concrete hit testers ────────────────────────────────────────────

object SegmentHitTester : HitTester {
    override fun hitTest(stroke: Stroke, point: Offset, radius: Float): Boolean {
        val pts = stroke.points
        fun reach(i: Int) = radius + ((stroke.widths.getOrNull(i) ?: stroke.width) - stroke.width) / 2f
        if (pts.size == 1) return distance(pts[0], point) <= reach(0)
        return (0 until pts.lastIndex).any { i ->
            distancePointToLineSegment(point, pts[i], pts[i + 1]) <= maxOf(reach(i), reach(i + 1))
        }
    }
}

object EdgeHitTester : HitTester {
    override fun hitTest(stroke: Stroke, point: Offset, radius: Float): Boolean {
        val pts = stroke.points
        if (pts.size < 2) return false
        val p0 = pts[0]; val p1 = pts[1]
        val left = minOf(p0.x, p1.x); val top = minOf(p0.y, p1.y)
        val right = maxOf(p0.x, p1.x); val bottom = maxOf(p0.y, p1.y)
        return hitTestRectEdge(point, left, top, right, bottom, radius)
    }
}
