package com.shezik.drawanywhere.drawing

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.RectF
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.ColorMatrixColorFilter
import androidx.compose.ui.geometry.Offset
import com.shezik.drawanywhere.model.Stroke
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.PI
import kotlin.math.ceil
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random

/**
 * A moving tuft deposits pigment on paper. Interpolate in travelled distance,
 * not sample number, so the grain stays the same size during a fast sweep.
 */
internal object InkBrush {
    private const val COLUMNS = 8
    private const val STRIDE = 2 * (COLUMNS + 1)
    private const val CAP = 12
    private const val BLOCK = 192

    // Coherent groups of bristles with individual hairs and a rough outer rim.
    // Narrow ridges remain inked as neighbouring hairs run dry.
    private const val LANES = 128
    private val ridges = FloatArray(LANES)
    private val roughness = FloatArray(LANES)
    private val grain = FloatArray(8192)
    init {
        val random = Random(317)
        for (x in ridges.indices) {
            val u = x.toFloat() / LANES
            val group = sin(33f * u + 2.1f * sin(8f * u) + 0.9f)
            ridges[x] = 0.50f + 0.27f * group + 0.12f * sin(85f * u) + 0.22f * (random.nextFloat() - 0.5f)
            roughness[x] = random.nextFloat()
        }
        for (i in grain.indices) grain[i] = random.nextFloat() - 0.5f
    }

    // Most wicking happens while the contact is fresh. Pigment then settles
    // much more slowly. Stop invalidating as soon as the final tone is reached.
    private const val WICK_MS = 620L
    private const val DRY_MS = 3200L
    fun frameDelay(age: Long): Long = when {
        age < WICK_MS -> 40L
        age < DRY_MS -> 160L
        else -> Long.MAX_VALUE
    }

    private class Strip(val mask: Bitmap, val vertices: FloatArray, val depositedAt: Long,
                        val arrival: ByteArray?) {
        // The hairs in front of the current row still form a short,
        // pointed tuft. Compress their forward motion, retaining the
        // individual offsets across each row until the full arc opens.
        private var partial: FloatArray? = null
        fun visible(elapsed: Int): FloatArray? {
            if (arrival == null) return vertices
            if (elapsed >= arrival.last()) {
                partial = null
                return vertices
            }
            if (elapsed < arrival.first()) return null
            val last = arrival.indexOfLast { it <= elapsed }
            val frame = partial ?: FloatArray(vertices.size).also { partial = it }
            val end = (last + 1) * STRIDE
            vertices.copyInto(frame, 0, 0, end)
            val x = vertices[last * STRIDE + COLUMNS]
            val y = vertices[last * STRIDE + COLUMNS + 1]
            val progress = (elapsed + 1f - arrival[last]) / (arrival[last + 1] - arrival[last])
            for (j in end until frame.size step STRIDE) {
                val ahead = j / STRIDE - last - progress
                val reach = 1f / (1f + ahead * 0.085f)
                val dx = (vertices[j + COLUMNS] - x) * (1f - reach)
                val dy = (vertices[j + COLUMNS + 1] - y) * (1f - reach)
                for (k in j until j + STRIDE step 2) {
                    frame[k] = vertices[k] - dx
                    frame[k + 1] = vertices[k + 1] - dy
                }
            }
            return frame
        }
    }
    class Mesh(private val bounds: RectF?) {
        private val strips = ArrayList<Strip>()
        private var stableBlocks = 0
        private val paint = Paint(Paint.FILTER_BITMAP_FLAG)
        private val transfer = if (bounds == null) null else Paint()
        private var lastColor: Int? = null
        private val filters = arrayOfNulls<ColorMatrixColorFilter>(33)

        fun reuse(previous: Mesh?): Int {
            if (previous == null || (bounds == null) != (previous.bounds == null)) return 0
            stableBlocks = previous.stableBlocks
            for (i in 0 until stableBlocks) strips.add(previous.strips[i])
            return stableBlocks * BLOCK
        }

        fun add(mask: Bitmap, vertices: FloatArray, stable: Boolean, time: Long, arrival: ByteArray?) {
            strips.add(Strip(mask, vertices, time, arrival))
            if (stable) stableBlocks++
        }

        // An opaque RGB texture stores the initial, absorbed and settled
        // pigment masks. Mixing them on the GPU avoids rebuilding the mesh
        // or stacking translucent copies of the brush during drying.
        private fun tint(color: Int, age: Long): ColorMatrixColorFilter {
            val step = when {
                age <= 0 -> 0
                age < WICK_MS -> (16f * age / WICK_MS).roundToInt()
                age < DRY_MS -> 16 + (16f * (age - WICK_MS) / (DRY_MS - WICK_MS)).roundToInt()
                else -> 32
            }
            filters[step]?.let { return it }
            val alpha = (color ushr 24) / 255f
            val a = (1f - step / 16f).coerceAtLeast(0f)
            val fresh = a * a
            val dry = (step / 16f - 1f).coerceAtLeast(0f)
            val matrix = if (bounds == null) floatArrayOf(
                0f, 0f, 0f, 0f, ((color shr 16) and 255).toFloat(),
                0f, 0f, 0f, 0f, ((color shr 8) and 255).toFloat(),
                0f, 0f, 0f, 0f, (color and 255).toFloat(),
                fresh * alpha, (1f - fresh - dry) * alpha, dry * alpha, 0f, 0f
            ) else floatArrayOf(
                fresh, 1f - fresh - dry, dry, 0f, 0f,
                0f, 0f, 0f, 0f, 0f,
                0f, 0f, 0f, 0f, 0f,
                0f, 0f, 0f, 1f, 0f
            )
            return ColorMatrixColorFilter(matrix).also { filters[step] = it }
        }

        fun draw(canvas: Canvas, color: Int, now: Long, elapsed: Int) {
            // A tightly folded tuft may pass over the same patch many times.
            // Keep the strongest deposit in the red channel of a private
            // layer, then apply colour and opacity once on restore.
            if (lastColor != color) {
                filters.fill(null)
                lastColor = color
                if (transfer != null) {
                    paint.xfermode = PorterDuffXfermode(PorterDuff.Mode.LIGHTEN)
                    transfer.colorFilter = ColorMatrixColorFilter(floatArrayOf(
                        0f, 0f, 0f, 0f, ((color shr 16) and 255).toFloat(),
                        0f, 0f, 0f, 0f, ((color shr 8) and 255).toFloat(),
                        0f, 0f, 0f, 0f, (color and 255).toFloat(),
                        (color ushr 24) / 255f, 0f, 0f, 0f, 0f
                    ))
                }
            }
            val layer = bounds?.let { canvas.saveLayer(it, transfer) }
            for (strip in strips) {
                val vertices = strip.visible(elapsed) ?: continue
                paint.colorFilter = tint(color, now - strip.depositedAt)
                canvas.drawBitmapMesh(strip.mask, COLUMNS, strip.mask.height, vertices, 0, null, 0, paint)
            }
            if (layer != null) canvas.restoreToCount(layer)
        }
    }

    fun draw(stroke: Stroke, canvas: Canvas, paint: Paint, now: Long) {
        val previous = stroke.inkMesh
        val mesh = if (previous != null && !stroke.inkChanged) previous
            else build(stroke, previous).also {
                stroke.inkMesh = it
                stroke.inkChanged = false
            }
        val elapsed = if (stroke.sweeping(now)) (now - stroke.sweepStart).toInt() else Int.MAX_VALUE
        mesh.draw(canvas, paint.color, now, elapsed)
    }

    /** Brush-space coordinates: one row per deposit along the smoothed centreline. */
    private class Track(val stroke: Stroke) {
        val pitch = (stroke.width / 54f).coerceIn(1.2f, 3.6f)
        val columns = (stroke.width * 0.64f).roundToInt().coerceIn(16, 96)
        private val length: Float
        private val count = lastPrint() + 1
        private val angles = FloatArray(count)
        private val pivots = FloatArray(count)
        private val pivotLength = FloatArray(count)
        private val pooling = FloatArray(count)
        var folds = false
        val bounds = RectF()
        private val distance = FloatArray(count)
        // A press followed by a small slip back inside the wet heel leaves
        // the outermost footprint in place. Keep the input samples intact
        // for undo and erasing, end only the rendered strip at that print.
        private fun lastPrint(): Int {
            val points = stroke.points
            val last = points.lastIndex
            if (!stroke.finished || last < 3 || stroke.contacts.isEmpty() ||
                stroke.contacts.last().gather > 0.64f) return last
            val width = stroke.widths[last]
            var start = last
            while (start > 0 && (points[last] - points[start]).getDistance() < width) start--
            val approach = points[last] - points[start]
            if (approach.getDistance() < width * 0.8f) return last
            val axis = unit(approach)
            var best = last
            var lead = 0f
            var path = 0f
            for (i in last - 1 downTo start) {
                path += (points[i + 1] - points[i]).getDistance()
                if (path > width * 0.62f) break
                val d = points[i] - points[last]
                val forward = d.x * axis.x + d.y * axis.y
                if (forward > lead && stroke.widths[i] >= width * 0.94f) {
                    best = i
                    lead = forward
                }
            }
            return best
        }
        // Transport the tuft on its unshifted axis. Following the narrow
        // edge with the tangent would rotate the strip back into a cone.
        private fun axisAt(i: Int) = stroke.points[i] - (stroke.contacts.getOrNull(i)?.edgeShift ?: Offset.Zero)
        private val smoothed = Array(count) { i ->
            if (i == 0 || i == distance.lastIndex) axisAt(i)
            else (axisAt(i - 1) + axisAt(i) * 2f + axisAt(i + 1)) / 4f
        }.also { if (stroke.sweepDuration > 0) softenLift(it) }

        // As pressure falls, the measured contact can shift sideways by
        // several pixels in a single event. Join the outgoing sweep to
        // the last belly with a single tangent-continuous curve. Adjust
        // only the print, never the sampled coordinates or event times.
        private fun softenLift(pts: Array<Offset>) {
            val last = pts.lastIndex
            val lift = stroke.contacts.last().time - stroke.sweepDuration
            val joint = stroke.contacts.indexOfLast { it.time <= lift }
            if (joint !in 2 until last) return
            val width = maxOf(stroke.widths[joint] + stroke.contacts[joint].edgeShift.getDistance() * 2f,
                0.59f * stroke.width)
            var a = joint
            while (a > 1 && (pts[joint] - pts[a]).getDistance() < width * 1.18f &&
                lift - stroke.contacts[a].time < 52L) a--
            for (i in a + 1..last) distance[i] = distance[i - 1] + (pts[i] - pts[i - 1]).getDistance()
            val length = distance[last]
            val chord = pts[last] - pts[a]
            if (length < 2f || chord.getDistance() < length * 0.78f) return
            val start = unit(pts[minOf(a + 3, joint)] - pts[maxOf(a - 3, 0)]) * length
            val end = unit(pts[last] - pts[maxOf(joint, last - 3)]) * length
            for (i in a + 1 until last) {
                val t = distance[i] / length
                val v = 1f - t
                pts[i] = pts[a] + chord * (t * t * (3f - 2f * t)) + (start * v - end * t) * (t * v)
            }
        }
        // Dampen a rapid change of direction across two sample intervals.
        // Use less damping at slow corners where the writer plants the heel.
        private val centres = Array(smoothed.size) { i ->
            if (i == 0 || i == smoothed.lastIndex) smoothed[i]
            else {
                val weight = abs(stroke.contacts.getOrNull(i)?.flex ?: 0f)
                val middle = (smoothed[i - 1] + smoothed[i + 1]) * 0.5f
                smoothed[i] + (middle - smoothed[i]) * (weight * 0.27f)
            }
        }
        private val entering = Array(centres.size) { Offset.Zero }
        private val leaving = Array(centres.size) { Offset.Zero }
        val steps: Int
        val stableUntil: Int
        private var segment = 0
        var point = Offset.Zero
        var normal = Offset(-0.8f, 0.6f)
        var radius = 0f
        var wet = 0f
        var flex = 0f
        var outer = 0f
        var compression = 0f
        var separation = 0f
        var gather = 0f
        var shift = 0f
        var side = 0f
        var acrossLean = 0f
        var rake = 0f
        var pool = 0f
        var time = stroke.createdAt

        private fun unit(d: Offset) = d / d.getDistance().coerceAtLeast(0.01f)
        private fun arc(a: Float): Float {
            val pi = PI.toFloat()
            return ((a % (2 * pi)) + 3 * pi) % (2 * pi) - pi
        }

        // Look across the contact patch, not just one event. A steady
        // turn may span many small samples without triggering a pivot.
        // On a pause, time advances while the contact barely moves.
        private fun poolInk() {
            val contacts = stroke.contacts
            if (count < 2 || contacts.isEmpty()) return
            val bend = FloatArray(count)
            val rest = FloatArray(count)
            for (i in 1 until count) {
                val delta = arc(angles[i] - angles[i - 1] - pivots[i - 1])
                bend[i] = bend[i - 1] + abs(delta) + abs(pivots[i])
                val dt = (contacts[i].time - contacts[i - 1].time).coerceIn(0L, 120L)
                val advance = (centres[i] - centres[i - 1]).getDistance()
                val moving = 155f * advance / stroke.widths[i].coerceAtLeast(1f)
                rest[i] = rest[i - 1] + (dt - moving).coerceAtLeast(0f)
            }
            var a = 0
            var b = 0
            val reach = stroke.width * 0.52f
            for (i in centres.indices) {
                while (a < i && distance[i] - distance[a] > reach) a++
                while (b + 1 < count && distance[b + 1] - distance[i] <= reach) b++
                val turn = ((bend[b] - bend[a] - 0.22f) / 1.10f).coerceIn(0f, 1f)
                val dwell = ((rest[b] - rest[a] - 6f) / 38f).coerceIn(0f, 1f)
                val body = (stroke.widths[i] / (stroke.width * 0.32f).coerceAtLeast(1f)).coerceAtMost(1f)
                pooling[i] = maxOf(turn, dwell, abs(contacts[i].flex), contacts[i].compression)
                    .coerceAtMost(1f) * body
            }
            // Let the hairs separate again over a short distance, so
            // there is no hard boundary between the turn and its legs.
            val fade = 1f / (stroke.width * 0.56f).coerceAtLeast(1f)
            for (i in 1 until count) pooling[i] =
                maxOf(pooling[i], pooling[i - 1] - (distance[i] - distance[i - 1]) * fade)
            for (i in count - 2 downTo 0) pooling[i] =
                maxOf(pooling[i], pooling[i + 1] - (distance[i + 1] - distance[i]) * fade)
        }

        init {
            for (i in centres.indices) {
                val p = centres[i]
                val r = stroke.widths[i] + 2f
                val deposit = p + (stroke.contacts.getOrNull(i)?.edgeShift ?: Offset.Zero)
                bounds.union(deposit.x - r, deposit.y - r, deposit.x + r, deposit.y + r)
                // During lift the last sensor samples can be much closer
                // together than a single hair bundle. Use a short chord to
                // orient it instead of following sub-pixel release jitter.
                val span = if ((stroke.contacts.getOrNull(i)?.gather ?: 0f) > 0.04f) r * 0.22f else 0f
                var left = maxOf(0, i - 1)
                var right = minOf(i + 1, centres.lastIndex)
                while (left > 0 && i - left < 6 && (p - centres[left]).getDistance() < span) left--
                while (right < centres.lastIndex && right - i < 6 &&
                    (centres[right] - p).getDistance() < span) right++
                val incoming = unit(p - centres[left])
                val outgoing = unit(centres[right] - p)
                val tangent = incoming + outgoing
                // At a reversal the bisector becomes undefined. Roll the
                // contact patch around the heel before taking the return leg.
                val advance = if (i == 0) 0f else (p - centres[i - 1]).getDistance()
                val reversal = incoming.x * outgoing.x + incoming.y * outgoing.y < -0.72f
                // Small tremors and the receding contact on lift must not
                // spin the whole brush. Roll only on a sustained retrace.
                val ahead = (centres[minOf(i + 8, centres.lastIndex)] - p).getDistance()
                val pivot = reversal && ahead > r * 0.54f
                val target = if (reversal) atan2(incoming.y, incoming.x) else atan2(tangent.y, tangent.x)
                val angle = if (i == 0 || pivot) target else {
                    val prev = angles[i - 1] + pivots[i - 1]
                    val limit = advance * 3.5f / r + (ahead / r - 0.32f).coerceAtLeast(0f) * 2.5f
                    prev + arc(target - prev).coerceIn(-limit, limit)
                }
                entering[i] = Offset(cos(angle), sin(angle))
                leaving[i] = if (pivot) outgoing else entering[i]
                if (pivot) {
                    pivots[i] = arc(atan2(outgoing.y, outgoing.x) - angle)
                    pivotLength[i] = abs(pivots[i]) * r * 0.54f
                    folds = true
                }
                if (i == 0) {
                    angles[0] = angle
                    continue
                }
                // Follow the short arc between directions and add deposits
                // along the outside of a corner, even at near-zero pen speed.
                val turn = arc(angle - angles[i - 1] - pivots[i - 1])
                angles[i] = angle
                val sweep = abs(turn) * r * 0.52f
                if (sweep > advance * 0.58f || abs(turn) > 0.85f ||
                    abs(stroke.contacts.getOrNull(i)?.flex ?: 0f) > 0.46f) folds = true
                distance[i] = distance[i - 1] + maxOf(advance, sweep) + pivotLength[i]
            }
            length = distance.last()
            poolInk()
            steps = ceil(length / pitch).toInt()
            // Allow eight samples for retrace detection and three for
            // smoothed centres and the adjacent segment.
            stableUntil = ((distance[(centres.lastIndex - 11).coerceAtLeast(0)] -
                1.1f * stroke.width).coerceAtLeast(0f) / pitch).toInt()
        }

        fun at(index: Int) {
            val s = minOf(length, index * pitch)
            while (segment + 1 < centres.lastIndex && distance[segment + 1] < s) segment++
            val a = segment
            val b = minOf(a + 1, centres.lastIndex)
            val arrival = distance[b] - pivotLength[b]
            val before = if (pivotLength[b] > 0f)
                1f - (arrival - s).coerceAtLeast(0f) / stroke.widths[b].coerceAtLeast(1f) else 0f
            val after = if (pivotLength[a] > 0f)
                1f - (s - distance[a]) / stroke.widths[a].coerceAtLeast(1f) else 0f
            val turnover = maxOf(0f, before, after)
            val t = ((s - distance[a]) / (arrival - distance[a]).coerceAtLeast(0.001f)).coerceIn(0f, 1f)
            // Hermite interpolation keeps the tangents continuous through
            // sparse corners. At a pivot, rotate the bundle on the spot.
            val chord = centres[b] - centres[a]
            val departure = angles[a] + pivots[a]
            val turn = arc(angles[b] - departure)
            val handle = chord.getDistance() * (1f - 0.24f * abs(turn))
            val start = leaving[a] * handle
            val end = entering[b] * handle
            val v = 1f - t
            point = centres[a] + chord * (t * t * (3f - 2f * t)) +
                (start * v - end * t) * (t * v)
            val tangent = chord * (6f * t * v) + start * (v * (1f - 3f * t)) + end * (t * (3f * t - 2f))
            val len = tangent.getDistance()
            val rolling = if (pivotLength[b] > 0f) ((s - arrival) / pivotLength[b]).coerceIn(0f, 1f) else 0f
            normal = if (rolling > 0f) {
                val theta = angles[b] + rolling * pivots[b]
                Offset(-sin(theta), cos(theta))
            } else if (len > 0.01f && abs(turn) < 1.8f && chord.getDistance() > stroke.widths[a] * 0.18f)
                Offset(-tangent.y, tangent.x) / len
            else Offset(-sin(departure + turn * t), cos(departure + turn * t))
            if (stroke.contacts.isNotEmpty()) {
                val from = stroke.contacts[a]
                val to = stroke.contacts[b]
                val offset = from.edgeShift + (to.edgeShift - from.edgeShift) * t
                point += offset
                shift = offset.x * normal.x + offset.y * normal.y
                time = from.time + ((to.time - from.time) * t).toLong()
                flex = from.flex + (to.flex - from.flex) * t
                outer = from.outer + (to.outer - from.outer) * t
                compression = from.compression + (to.compression - from.compression) * t
                separation = from.separation + (to.separation - from.separation) * t
                gather = from.gather + (to.gather - from.gather) * t
                val p = maxOf(turnover, pooling[a] + (pooling[b] - pooling[a]) * t)
                pool = p * p * (3f - 2f * p) * (1f - gather * gather)
                val lean = from.lean + (to.lean - from.lean) * t
                // A single pen angle can be broadside on the entry and
                // lengthwise on the exit. Resolve it against this row.
                val across = lean.x * normal.x + lean.y * normal.y
                acrossLean = across
                val along = lean.x * normal.y - lean.y * normal.x
                side = (1.24f * across + 0.40f * flex + 0.21f * outer).coerceIn(-1f, 1f)
                rake = along.coerceIn(-1f, 1f)
                if (rolling > 0f) compression += 0.36f * sin(rolling * PI.toFloat())
            }
            val widths = stroke.widths
            radius = maxOf(0.64f, interpolate(widths, a, b, t) * 0.54f)
            val load = stroke.wetness
            wet = if (load.isEmpty()) 0.7f else interpolate(load, a, b, t)
        }

        // Monotone Hermite interpolation smooths alternating pressure
        // without ringing beyond a local minimum or maximum.
        private fun interpolate(values: List<Float>, a: Int, b: Int, t: Float): Float {
            val delta = values[b] - values[a]
            if (delta == 0f) return values[a]
            fun slope(d: Float) = if (d * delta <= 0f) 0f else 2f * d * delta / (d + delta)
            val first = if (a == 0) delta else slope(values[a] - values[a - 1])
            val last = if (b == values.lastIndex) delta else slope(values[b + 1] - values[b])
            return values[a] + t * (delta + (1f - t) * ((first - delta) * (1f - t) + (delta - last) * t))
        }
    }

    private fun build(stroke: Stroke, previous: Mesh? = null): Mesh {
        val track = Track(stroke)
        val mesh = Mesh(if (track.folds) track.bounds else null)
        val w = track.columns
        val origin = stroke.points.first()
        val seed = (origin.x.roundToInt() * 13 + origin.y.roundToInt() * 17) and 8191
        var start = mesh.reuse(previous)
        do {
            // Keep the short moving tip on a single mesh, including on a
            // stroke that happens to finish just past a strip boundary.
            val end = if (stroke.sweepDuration > 0 && track.steps - start <= 2 * BLOCK)
                track.steps else minOf(track.steps, start + BLOCK)
            val first = if (start == 0) -CAP else start
            val last = if (end == track.steps) end + CAP else end
            val count = last - first
            val vertices = FloatArray((count + 1) * STRIDE)
            val pixels = IntArray(count * w)
            var arrival: ByteArray? = null
            var depositedAt = stroke.createdAt
            for (row in first..last) {
                val along = row.coerceIn(0, track.steps)
                track.at(along)
                if (stroke.sweepDuration > 0) {
                    val ms = track.time - stroke.contacts.last().time + stroke.sweepDuration
                    if (ms > 0) {
                        if (arrival == null) arrival = ByteArray(count + 1)
                        arrival[row - first] = ms.toByte()
                    }
                }
                if (row == first + count / 2) depositedAt = track.time
                val cap = (row - along).toFloat() / CAP
                val normal = track.normal
                val forward = Offset(normal.y, -normal.x)
                val radius = track.radius
                val spread = radius + minOf(4.2f, radius * 0.15f)
                // During a curved lift the trailing side stays behind a little
                // longer. The final hair still lands on the input coordinate.
                val lean = (track.outer * 0.48f + track.flex * 0.22f - track.side * 0.42f) * track.gather *
                    (1f - (abs(track.shift) * 0.12f).coerceAtMost(1f))
                val centre = track.point + forward * (cap * spread) - normal * ((radius - 0.64f) * lean)
                // The planted belly is slightly flattened by the shaft.
                // Turning the tangent should not sweep a perfect circle.
                val flatten = track.pool * (track.rake * track.rake -
                    track.acrossLean * track.acrossLean).coerceIn(-0.35f, 0.35f)
                var cursor = (row - first) * STRIDE
                for (j in 0..COLUMNS) {
                    val lane = 2f * j / COLUMNS - 1f
                    // The outside of a bend runs farther. Its loose hairs
                    // remain behind the heel, then spring back onto the path.
                    val pull = track.flex + (track.outer - track.flex) * lane * lane
                    val drag = maxOf(0f, -lane * pull) * (1f - track.gather) * (1f - 0.85f * track.pool)
                    val press = track.compression * lane * lane * (1f - 0.78f * track.pool)
                    val edge = lane * track.side * (1f - track.gather) * (1f - 0.65f * track.pool)
                    val v = centre + normal * (spread * lane * (1f + 0.14f * drag + 0.16f * press +
                        0.10f * edge + 0.16f * flatten)) -
                        forward * (radius * ((drag + 0.65f * press) * (0.33f + 0.13f * ridges[j * 15]) -
                            0.19f * edge))
                    vertices[cursor++] = v.x
                    vertices[cursor++] = v.y
                }
                if (row < last) {
                    val tip = if (row < 0 || row >= track.steps) (cap + 0.5f / CAP) * spread / radius else 0f
                    deposit(pixels, (row - first) * w, w, row + seed, tip, track, centre, spread)
                }
            }
            absorb(pixels, w)
            val mask = Bitmap.createBitmap(pixels, w, count, Bitmap.Config.ARGB_8888)
            mesh.add(mask, vertices, end < track.steps && end <= track.stableUntil, depositedAt, arrival)
            start = end
        } while (start < track.steps)
        return mesh
    }

    private fun deposit(pixels: IntArray, start: Int, w: Int, row: Int, tip: Float, track: Track,
                        centre: Offset, spread: Float) {
        val radius = track.radius
        val gathered = track.gather * (2f - track.gather)
        val wet = track.wet + (0.77f - track.wet).coerceAtLeast(0f) * gathered
        val dry = 1f - wet
        val shift = 3f * sin(row * 0.016f) + 1.2f * sin(row * 0.045f)
        val drift = 0.038f * grain[(row * 71) and 8191]
        val poolAtHeel = track.pool
        // Add pigment mostly to saturated strokes. User opacity still
        // multiplies the complete mask once, including at reversals.
        val amount = 0.416f + 0.34f * wet - (if (track.folds) 0.038f else 0.014f) * wet * wet -
            track.separation * dry * dry * 0.085f + 0.086f * wet * wet * wet * (1f - 0.72f * gathered)
        val grainStrength = 0.063f + 0.19f * dry * dry
        val phase = (row and 31) / 32f
        val envelope = phase * phase * (3f - 2f * phase)
        val pool = (row shr 5) * 97
        val split = (dry * 1.15f + track.separation * 0.65f).coerceAtMost(1f) * (1f - gathered) *
            (1f - 0.95f * poolAtHeel)
        val opening = split * (0.38f + 0.62f * track.separation) * (1f - poolAtHeel)
        // Two independent scales of replenishment. Adjacent bundles have
        // different reach, so even a straight sweep has no fixed white rails.
        val slow = (row shr 6) * 163
        val blend = (row and 63) / 64f
        val broad = blend * blend * (3f - 2f * blend)
        val skew = 0.18f * track.outer + 0.075f * sin(row * 0.026f)
        val bias = track.side * (1f - gathered) * (1f - 0.94f * poolAtHeel) *
            ((radius - 1f) * 0.25f).coerceIn(0f, 1f)
        // Keep the lanes in the original tuft as one side peels away.
        // Squeezing all the hairs into the final millimetre would erase
        // the small separations visible on an oblique cut.
        val fray = (abs(track.shift) / 7f).coerceAtMost(1f) * ((radius - 1f) / 3f).coerceIn(0f, 1f)
        val fullRadius = radius + abs(track.shift)
        // Measure bundle spacing from the loaded edge in paper units.
        // The distance between hairs survives the loss of contact width.
        val spacing = (3.2f + fullRadius * 0.075f + 0.17f * shift).coerceIn(3.6f, 6.6f)
        val parting = fray * (0.18f + 2.1f * maxOf(0f, -track.rake) +
            track.separation + 0.32f * abs(track.side)).coerceAtMost(1f)
        val bearing = if (track.shift < 0f) -1f else 1f
        for (x in 0 until w) {
            val across = ((x + 0.5f) * 2f / w - 1f) * spread
            val u = across / radius
            val bend = track.flex + (track.outer - track.flex) * u * u
            val outside = (-bend * u + track.compression * u * u * 0.60f).coerceIn(0f, 1f) *
                (1f - 0.96f * poolAtHeel)
            val station = (across + track.shift) / fullRadius
            val lane = ((station + 1f) * 0.5f * LANES + (shift + bend * 9f - track.compression * u * 13f) * (1f - station * station))
                .toInt().coerceIn(0, LANES - 1)
            // Sampling the paper in world units keeps the broken patches
            // round even when the bristle bundle narrows on a quick flick.
            val paper = u * radius * 0.56f + 128f + drift * 18f
            val px = paper.toInt()
            val g = row * 113 + px
            val noise = grain[g and 8191] * (1 - (paper - px)) +
                grain[(g + 1) and 8191] * (paper - px)
            // Neighbouring hairs share a slowly changing ink supply. Isolated
            // skips follow the paper, longer streaks follow the moving tuft.
            val index = pool + (lane shr 2) * 13
            val supply = grain[index and 8191] * (1f - envelope) + grain[(index + 97) and 8191] * envelope
            val group = slow + ((lane + 3) / 11) * 29
            val bundle = grain[group and 8191] * (1f - broad) + grain[(group + 163) and 8191] * broad
            val hair = (ridges[lane] - 0.5f) * 0.64f + (roughness[lane] - 0.5f) * 0.36f
            val d = abs(u)
            val outer = d * d
            // Load the bearing side and let the loose edge skip. Preserve
            // the paper colour in those gaps even on a transparent canvas.
            val weight = bias * u
            val loose = maxOf(0f, -weight)
            // A run of low supply opens a channel *inside* the loose
            // side of the bundle. The bearing side stays connected.
            val streak = opening * (track.separation * 2.6f).coerceAtMost(1f) *
                (loose * 3.4f + 0.18f * outer).coerceAtMost(1f) *
                (0.45f - bundle * 0.8f - supply - hair).coerceIn(0f, 1f)
            val peeling = fray * (0.55f - 0.45f * u * track.shift / fullRadius)
            val rim = 0.94f + peeling * (hair * 0.54f + supply * 0.35f + noise * 0.24f) +
                (1f - gathered) * (drift + noise * (0.07f + dry * 0.14f) +
                (hair * 0.13f + (split * 0.28f + abs(track.flex) * 0.08f) * supply) * (1f - poolAtHeel) +
                opening * (bundle * 0.17f - skew * u)) + loose * (0.3f * supply + 0.15f * noise)
            var coverage = ((rim - d) * 12f + 0.5f).coerceIn(0f, 1f)
            if (parting > 0f) {
                val depth = radius - bearing * across
                // The lighter side splays further, so the last few
                // strands no longer run at a constant spacing.
                val bundleAt = depth / (spacing + 0.042f * depth)
                val indexAt = bundleAt.toInt()
                val offset = grain[(indexAt * 71 + 39) and 8191]
                val notch = abs(bundleAt - indexAt - 0.49f - 0.4f * offset)
                val looseEdge = depth / radius - 1.01f + supply * 0.82f + 1.16f * offset
                val channel = ((looseEdge * 0.36f - notch + 0.36f * noise - 0.58f * hair) * 6f)
                    .coerceIn(0f, 1f) * ((depth - 1.6f) * 0.8f).coerceIn(0f, 1f)
                val wisp = ((1.26f - abs(depth - spacing * 1.14f) + 0.68f * noise) * 2f)
                    .coerceIn(0f, 1f) * (1f - radius / 15f).coerceIn(0f, 1f)
                coverage *= 1f - parting * maxOf(channel, (wisp * 2.8f).coerceAtMost(1f))
            }
            if (tip != 0f) {
                // A planted heel releases in uneven clusters along a slant.
                // A gathered tip has only a few touching hairs left.
                val heel = if (tip > 0f && track.steps > 0) (1f - gathered) *
                    ((radius - 2f) / 10f).coerceIn(0f, 1f) else 0f
                val edge = sqrt(maxOf(0f, 1f - outer))
                val flat = heel * (abs(track.side) * 2.6f).coerceAtMost(1f)
                val end = (0.88f - 0.39f * heel - 0.34f * flat) * edge +
                    heel * (0.28f + 0.20f * bundle) + 0.34f * flat +
                    (0.13f + 0.4f * dry + 0.05f * heel) * hair +
                    (0.07f + 0.24f * dry + 0.09f * heel) * (roughness[lane] - 0.5f) +
                    0.12f * u * (1f - flat) + supply * (split * 0.28f + heel * 0.14f)
                val slant = ((0.18f + 0.48f * heel) * weight + 0.13f * track.rake +
                    0.32f * flat * track.side * u) *
                    (if (tip > 0f) 1f else -1f)
                // A broad stop still has several loaded bundles on the
                // paper. Tilt cuts their leading edge on the bias.
                val splay = if (tip > 0f && track.steps > 0) (1f - track.gather * track.gather) *
                    (1f - 0.78f * poolAtHeel) *
                    ((radius - 3f) / 13f).coerceIn(0f, 1f) * ((0.74f - track.wet) * 4f).coerceIn(0f, 1f) *
                    (0.25f * track.separation + abs(track.side) * (0.32f + 0.98f * bundle +
                        0.58f * supply + 1.18f * hair) + 1.22f * track.side * u) else 0f
                coverage *= ((end + slant + splay - abs(tip)) * 13f + 0.5f).coerceIn(0f, 1f)
            }
            val contact = peeling * (hair + supply * 0.85f - 0.31f) +
                (hair * 0.51f + supply * 0.54f) * split +
                opening * (bundle * 0.73f - 0.12f - skew * u) +
                noise * 0.69f + wet * 1.09f - 0.28f * outer + 0.22f -
                outside * (0.52f - hair * 0.49f) * (1f - gathered) +
                weight * (0.31f + 0.14f * dry) + loose * (0.42f * supply + 0.27f * hair) - streak * 1.02f
            val gap = maxOf((2.4f - radius).coerceIn(0f, 1f), (contact * 3.9f).coerceIn(0f, 1f))
            val strands = hair * (0.054f + split * 0.15f) + supply * (0.032f + 0.11f * split) +
                bundle * (0.022f + 0.095f * opening) + outside * (hair * 0.21f - 0.06f)
            val paperX = centre.x + track.normal.x * across
            val paperY = centre.y + track.normal.y * across
            val fibre = grain[((paperX * 0.2f + paperY * 0.09f).toInt() +
                131 * (paperY * 0.31f - paperX * 0.08f).toInt()) and 8191]
            val tone = amount + grainStrength * noise * (1f - 0.44f * poolAtHeel) +
                strands * (1f - 0.90f * poolAtHeel) + 0.008f * poolAtHeel +
                abs(tip) * wet * 0.1f * (1f - poolAtHeel) + fibre * (0.034f + dry * 0.055f + 0.013f * poolAtHeel) +
                weight * (0.13f + 0.10f * dry)
            val alpha = (255 * tone * coverage * gap).roundToInt().coerceIn(0, 255)
            val moisture = (wet * wet * (1f - 0.69f * outside) * (radius * 0.23f).coerceAtMost(1f))
            val wick = ((0.68f + fibre * 0.62f) * moisture * 255f).toInt().coerceIn(0, 255)
            pixels[start + x] = (wick shl 8) or alpha
        }
    }

    // Transport pigment along the paper grain. Prefer sideways flow at
    // wet borders, leaving the gaps in dry, fast strokes mostly open.
    private fun absorb(pixels: IntArray, width: Int) {
        val source = pixels.copyOf()
        for (i in pixels.indices) {
            val a = source[i] and 255
            val wick = source[i] ushr 8
            val x = i % width
            val l = if (x == 0) 0 else source[i - 1] and 255
            val r = if (x == width - 1) 0 else source[i + 1] and 255
            val top = if (i < width) a else source[i - width] and 255
            val bottom = if (i >= pixels.size - width) a else source[i + width] and 255
            val near = (3 * (l + r) + top + bottom) / 8
            val far = if (x < 2 || x >= width - 2) near
                else ((source[i - 2] and 255) + (source[i + 2] and 255)) / 2
            val influx = maxOf(0, near - a) + maxOf(0, far - a) / 3
            val wet = (a + (influx - maxOf(0, a - near) / 5) * wick / 256).coerceIn(0, 255)
            val dry = wet - wet * wick / 5600
            pixels[i] = 0xff000000.toInt() or (a shl 16) or (wet shl 8) or dry
        }
    }
}
