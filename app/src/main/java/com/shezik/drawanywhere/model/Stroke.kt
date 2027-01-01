package com.shezik.drawanywhere.model

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import com.shezik.drawanywhere.drawing.InkBrush

enum class StrokeModifier {
    None, PrimaryButton, SecondaryButton, Both
}

/** Core and outer deflections are signed. Compression affects both sides on a reversal. */
data class InkSample(
    val time: Long,
    val flex: Float,
    val outer: Float = flex,
    val compression: Float = 0f,
    val separation: Float = 0f,
    val gather: Float = 0f,
    // Store the pen vector in screen axes. Its projection changes as the
    // hairs turn, including while the tip pivots without moving.
    val lean: Offset = Offset.Zero,
    // Offset of the surviving hairs from the axis of the whole tuft.
    // It is included in the stroke point for hit testing and the laser.
    val edgeShift: Offset = Offset.Zero,
) {
    fun toward(next: InkSample, t: Float) = InkSample(
        time + ((next.time - time) * t).toLong(),
        flex + (next.flex - flex) * t,
        outer + (next.outer - outer) * t,
        compression + (next.compression - compression) * t,
        separation + (next.separation - separation) * t,
        gather + (next.gather - gather) * t,
        lean + (next.lean - lean) * t,
        edgeShift + (next.edgeShift - edgeShift) * t,
    )
}

data class Stroke(
    internal val _points: MutableList<Offset> = mutableListOf(),
    val color: Color,
    val width: Float,
    val alpha: Float,
    val penType: PenType = PenType.Pen,
    val createdAt: Long = System.currentTimeMillis(),
    var modifiedAt: Long = createdAt,
    val brush: BrushStyle = BrushStyle.Dynamic,
    // Nib sizes in world pixels, one per point for variable-width ink only.
    internal val widths: MutableList<Float> = mutableListOf(),
    // Ink transfer at each brush sample, preserved when an eraser splits the stroke.
    internal val wetness: MutableList<Float> = mutableListOf(),
    internal val contacts: MutableList<InkSample> = mutableListOf(),
) {
    val points: List<Offset> get() = _points

    // Outside the data class constructor: edits/copies must not share cached geometry.
    internal var finished = false
    internal var inkPath: Path? = null
    internal var glowPath: Path? = null
    internal var inkMesh: InkBrush.Mesh? = null
    internal var inkChanged = true
    // Only a just-finished stroke has a moving tip. Erased fragments,
    // exports and settled strokes use the complete geometry immediately.
    internal var sweepStart = 0L
    internal var sweepDuration = 0
    internal fun sweeping(now: Long) = sweepDuration > 0 && now - sweepStart in 0L until sweepDuration.toLong()

    // Off-screen previews use the settled result. The live view supplies a
    // common frame time so wet ink can continue to spread between pen events.
    fun render(canvas: Canvas, paint: Paint) =
        renderAt(canvas, paint, if (penType == PenType.Pen) Long.MAX_VALUE else System.currentTimeMillis())

    internal fun renderAt(canvas: Canvas, paint: Paint, now: Long) {
        if (_points.isEmpty()) return
        paint.strokeWidth = width
        val argb = color.toArgb()
        val combinedAlpha = (color.alpha * alpha * 255).toInt().coerceIn(0, 255)
        paint.color = (argb and 0x00FFFFFF) or (combinedAlpha shl 24)
        penType.renderer.render(this, canvas, paint, now)
    }
}

sealed class DrawAction {
    data class AddStroke(val stroke: Stroke) : DrawAction()
    data class EraseStroke(val stroke: Stroke) : DrawAction()
    data class ClearStrokes(val strokes: List<Stroke>) : DrawAction()
    data class CanvasSnapshot(val before: List<Stroke>, val after: List<Stroke>) : DrawAction()

    /** Returns this action with ephemeral strokes removed, or null if nothing remains. */
    fun withoutEphemeral(): DrawAction? = when (this) {
        is AddStroke -> if (stroke.penType.isEphemeral) null else this
        is EraseStroke -> if (stroke.penType.isEphemeral) null else this
        is ClearStrokes -> {
            val f = strokes.filter { !it.penType.isEphemeral }
            if (f.isEmpty()) null else copy(strokes = f)
        }
        is CanvasSnapshot -> {
            val b = before.filter { !it.penType.isEphemeral }
            val a = after.filter { !it.penType.isEphemeral }
            if (b.isEmpty() && a.isEmpty()) null
            else if (b == before && a == after) this
            else copy(before = b, after = a)
        }
    }
}
