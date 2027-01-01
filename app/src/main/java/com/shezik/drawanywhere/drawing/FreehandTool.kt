package com.shezik.drawanywhere.drawing

import androidx.compose.ui.geometry.Offset
import com.shezik.drawanywhere.model.DrawAction
import com.shezik.drawanywhere.model.Stroke
import kotlin.math.abs

/** A gesture owns its ink even if a laser expires while the pointer is down. */
class FreehandTool(private val ctx: ToolContext) : StrokeTool {
    private val config = ctx.penConfig
    private val profile = BrushDynamics(config.brush, config.width)
    private lateinit var stroke: Stroke
    private val ink = profile.ink
    private var lastInput = Offset.Zero
    private var downTime = 0L
    private var travel = 0f
    private var dabWidth = 0f
    private var dabWetness = 0f
    private var planted = 0

    override fun onStart(point: Offset, dynamics: PointerDynamics) {
        lastInput = point
        downTime = dynamics.timeMs
        stroke = Stroke(
            _points = mutableListOf(point),
            color = config.color,
            width = config.width,
            alpha = config.alpha,
            penType = config.penType,
            brush = config.brush,
        )
        stroke.widths.add(profile.sample(Offset.Zero, dynamics))
        if (ink != null) {
            stroke.wetness.add(ink.wetness)
            stroke.contacts.add(ink.contact(stroke.createdAt))
            dabWidth = ink.dabWidth
            dabWetness = ink.dabWetness
        }
        ctx.strokes.add(stroke)
    }

    override fun onMove(point: Offset, dynamics: PointerDynamics) {
        if (ctx.strokes.lastOrNull() !== stroke) return
        val delta = point - lastInput
        // Android reports zero pressure on UP even for a firm stop.
        if (dynamics.lifting && delta.getDistanceSquared() < 0.0001f) {
            // Android can end on a duplicate coordinate. Record the time
            // of release without replacing ink already printed there.
            if (ink != null) profile.sample(Offset.Zero, dynamics)
            return
        }
        lastInput = point
        val nextWidth = profile.sample(delta, dynamics)
        val contactTime = stroke.createdAt + (dynamics.timeMs - downTime).coerceAtLeast(0L)
        stroke.inkChanged = true
        if (delta.getDistanceSquared() < 0.0001f) {
            // A bundle lifted in place leaves its already printed heel on
            // the paper. Its smaller contact area applies on the next move.
            val end = stroke.widths.lastIndex
            if (ink != null && nextWidth < stroke.widths[end]) planted = end
            stroke.widths[end] = if (ink != null) maxOf(stroke.widths[end], nextWidth) else nextWidth
            if (ink != null) {
                stroke.wetness[end] = maxOf(stroke.wetness[end], ink.wetness)
                stroke.contacts[end] = ink.contact(contactTime)
                if (travel == 0f && ink.dabWidth > dabWidth) {
                    dabWidth = ink.dabWidth
                    dabWetness = ink.dabWetness
                }
            }
            stroke.modifiedAt = System.currentTimeMillis()
            return
        }
        if (ink != null) {
            travel += delta.getDistance()
            stroke.wetness.add(ink.wetness)
            stroke.contacts.add(ink.contact(contactTime))
        }
        stroke.widths.add(nextWidth)
        stroke._points.add(if (ink == null) point else point + ink.bend)
        stroke.modifiedAt = System.currentTimeMillis()
    }

    override fun onFinish() {
        if (ctx.strokes.lastOrNull() !== stroke) return
        if (stroke.points.isEmpty()) {
            ctx.strokes.removeAt(ctx.strokes.lastIndex)
            return
        }
        if (ink != null) {
            finishInk(ink)
            // Finishing may reshape the tail across strip boundaries.
            stroke.inkMesh = null
        }
        stroke.finished = true
        ctx.pushUndo(DrawAction.AddStroke(stroke))
        ctx.notifyChanged()
    }

    private fun extendInk(sweep: InkSweep) {
        val origin = stroke.points.last()
        val front = stroke.contacts.last()
        val width = stroke.widths.last()
        val wet = stroke.wetness.last()
        val axis = sweep.direction
        val normal = Offset(-axis.y, axis.x)
        val lean = normal.x * front.lean.x + normal.y * front.lean.y
        val spring = minOf(width, sweep.length) * (front.outer - lean) * 0.10f
        val turn = sweep.length * sweep.turn * (0.58f + 0.40f * (sweep.turn * lean * 7f).coerceIn(0f, 1f))
        // A time-parametrised arc. The bend relaxes as the outer hairs
        // leave the paper. Never feed these points back into the sensor.
        val intervals = (sweep.duration / 3).coerceIn(8, 16)
        for (i in 1..intervals) {
            val t = i.toFloat() / intervals
            val s = sweep.progress(t)
            val bend = turn * s * s + spring * s * (1f - s)
            stroke._points.add(origin + axis * (sweep.length * s) + normal * bend)
            stroke.contacts.add(front.copy(
                time = front.time + sweep.duration * i / intervals,
                flex = front.flex * (1f - s),
                outer = front.outer * (1f - s * s),
                compression = front.compression * (1f - s),
                separation = front.separation * (1f - t),
            ))
            stroke.widths.add(width)
            stroke.wetness.add(wet)
        }
        if (!stroke.penType.isEphemeral) {
            stroke.sweepStart = System.currentTimeMillis()
            stroke.sweepDuration = sweep.duration
        }
    }

    private fun finishInk(ink: InkContact) {
        val widths = stroke.widths
        var last = widths.lastIndex
        val base = config.width
        if (travel <= base * 0.40f && (last == 0 || ink.heel > 0.25f)) {
            // A short, firm press deposits ink without requiring a long run-up.
            val dab = maxOf(dabWidth, widths.last(), ink.dabWidth)
            val transfer = maxOf(dabWetness, stroke.wetness.last(), ink.dabWetness)
            val size = 1f - 0.54f * (travel / (base * 0.40f).coerceAtLeast(0.01f))
            for (i in widths.indices) {
                val contact = if (last == 0) 1f else 0.64f + 0.36f * i / last
                widths[i] = maxOf(widths[i], dab * size * contact)
                stroke.wetness[i] = transfer
            }
            return
        }
        val sweep = if (planted < last && travel > base * 0.5f) ink.releaseSweep(travel) else null
        if (sweep != null) {
            extendInk(sweep)
            last = widths.lastIndex
        }
        // Release the outer hairs first. Retain the heel if stopped firmly.
        val tail = stroke.points[last] - stroke.points[last - 1]
        val tailLength = tail.getDistance()
        val runOut = if (sweep == null) 0f else
            (sweep.length / (widths[last].coerceAtLeast(1f) * 0.54f) + sweep.unload * 0.32f).coerceIn(0f, 1f)
        val loaded = maxOf(sweep?.brake ?: 0f, ink.heel * (1f - runOut * runOut) *
            (1.6f - tailLength / base.coerceAtLeast(1f)).coerceIn(0f, 1f))
        if (loaded >= 1f || planted == last) return
        // Measure the belly still in contact, even if pressure has already
        // fallen at the last sample. Never reshape a previous planted heel.
        val joint = if (sweep == null) last else stroke.contacts.indexOfLast {
            it.time <= stroke.contacts.last().time - sweep.duration
        }
        var belly = widths[joint]
        var distance = 0f
        for (i in joint downTo planted + 1) {
            belly = maxOf(belly, widths[i])
            if (distance >= base) break
            distance += (stroke.points[i] - stroke.points[i - 1]).getDistance()
        }
        // Project shaft lean into the frame of the outgoing stroke. A
        // tilted brush unrolls from one side, retaining the other edge.
        // Use the *full* belly as the reference even at the final hair.
        val direction = sweep?.direction ?: ink.liftAxis
        val normal = Offset(-direction.y, direction.x)
        val seat = stroke.contacts[joint]
        val cross = normal.x * seat.lean.x + normal.y * seat.lean.y
        // As the shaft approaches the travel axis, the last sideways
        // impulse and the slower outer hairs decide which edge remains.
        val turn = sweep?.turn ?: 0f
        val axial = (1f - abs(cross) * 2.8f).coerceAtLeast(0f)
        val rolling = (turn * 3.2f + seat.outer * 0.45f).coerceIn(-0.78f, 0.78f)
        val fast = (((sweep?.speed ?: 0f) - 0.85f) * 2.6f).coerceIn(0f, 1f)
        val rake = direction.x * seat.lean.x + direction.y * seat.lean.y
        val pushing = (-rake * 3f).coerceIn(0f, 1f)
        val bias = (cross * (2.22f - 0.43f * fast * pushing) + seat.outer * 0.16f +
            rolling * axial * pushing + turn * (0.68f + 0.22f * pushing)).coerceIn(-0.97f, 0.97f)
        val side = abs(bias)
        val slow = if (sweep == null) 0f else ((1.10f - sweep.speed) / 0.56f).coerceIn(0f, 1f) *
            maxOf(side, (abs(turn) * 5.2f).coerceAtMost(0.92f)) *
            (1f - (abs(turn) - 0.12f).coerceIn(0f, 0.25f) * 0.8f)
        val hook = (abs(turn) * 7f).coerceAtMost(1f) * (1f - pushing) * (1f - side)
        val rollOff = ((abs(turn) - 0.035f) * 6f).coerceIn(0f, 1f) * pushing
        val slope = if (sweep == null) 1.42f else 0.98f - 0.50f * sweep.unload +
            0.42f * side + 0.76f * slow + 0.56f * fast + 0.87f * hook - 0.25f * rollOff
        val envelope = if (sweep == null) maxOf(0.52f * base, 2.04f * belly)
            else (sweep.length + belly * (0.62f + 0.54f * sweep.unload)) * (1f - 0.44f * slow)
        val extent = minOf(travel * 0.46f + (sweep?.length ?: 0f), envelope * (1f - 0.53f * loaded))
        if (extent <= 0f) return
        // Add contact samples only inside a sparse last chord. This keeps
        // the original release coordinate and avoids a triangular end.
        if (sweep == null && tailLength > extent * 0.42f && extent > 2f) {
            val front = stroke.contacts[last - 1]
            val back = stroke.contacts[last]
            val start = stroke.points[last - 1]
            val width = widths[last]
            val wet = stroke.wetness[last]
            for (j in 1..4) {
                val t = 1f - j * extent / (4f * tailLength)
                if (t <= 0.04f) break
                stroke._points.add(last, start + tail * t)
                stroke.contacts.add(last, front.toward(back, t))
                widths.add(last, widths[last - 1] + (width - widths[last - 1]) * t)
                stroke.wetness.add(last, stroke.wetness[last - 1] + (wet - stroke.wetness[last - 1]) * t)
            }
        }
        distance = 0f
        for (i in widths.lastIndex downTo planted + 1) {
            val t = distance / extent
            if (t >= 1f) break
            // A loaded tuft holds its belly longer while the loose edge
            // gathers. Leave both end slopes continuous.
            val u = if (sweep == null) t else t + (0.56f + 0.21f * loaded +
                0.26f * side - 0.62f * slow) * t * t * (1f - t)
            val taper = u * (slope + u * (3f - 2f * slope + (slope - 2f) * u))
            val lift = (1f - loaded * loaded) * (1f - taper)
            val sample = stroke.contacts[i]
            // A moving contact converges continuously to one hair. Adding
            // the minimum radius after scaling would flatten the last rows.
            val printed = widths[i]
            val shoulder = printed + (belly - printed).coerceAtLeast(0f) * 0.78f
            val tipWidth = if (sweep == null) minOf(printed, shoulder * taper)
                else 0.55f + (printed + (shoulder - printed) * side * 0.60f - 0.55f) * taper
            widths[i] = (tipWidth + (printed - tipWidth) * loaded * loaded).coerceAtLeast(0.55f)
            distance += (stroke.points[i] - stroke.points[i - 1]).getDistance()
            val shift = normal * (bias * belly * 0.47f * lift)
            // Do not shut off the paper texture when pressure starts
            // falling. Hairs peel away over the length of the release.
            val residual = sample.gather * (1f - 0.65f * side)
            stroke.contacts[i] = sample.copy(gather = residual + (1f - residual) * lift,
                edgeShift = shift)
            stroke._points[i] += shift
        }
    }
}
