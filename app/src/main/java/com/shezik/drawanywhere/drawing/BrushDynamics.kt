package com.shezik.drawanywhere.drawing

import androidx.compose.ui.geometry.Offset
import com.shezik.drawanywhere.model.BrushStyle
import com.shezik.drawanywhere.model.InkSample
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.sqrt

/** Null pressure for fingers. Speed is measured in screen dp/ms, independent of zoom. */
data class PointerDynamics(
    val timeMs: Long = 0,
    val pressure: Float? = null,
    val dpPerWorldPixel: Float = 1f,
    val tilt: Offset = Offset.Zero,
    val lifting: Boolean = false,
)

internal class BrushDynamics(private val style: BrushStyle, private val width: Float) {
    private var previousTime: Long? = null
    private var speed = if (style == BrushStyle.Brush) 0.12f else 0.55f
    private var filteredWidth = 0f
    private var lastPressure: Float? = null
    val ink = if (style == BrushStyle.Ink) InkContact(width) else null

    fun sample(delta: Offset, input: PointerDynamics): Float {
        val distance = delta.getDistance()
        val last = previousTime
        val dt = (input.timeMs - (last ?: input.timeMs)).coerceIn(1, 80).toFloat()
        previousTime = input.timeMs
        // UP usually carries a synthetic zero even when the last MOVE was firm.
        val pressure = if (input.lifting) lastPressure
            else input.pressure?.takeIf { it.isFinite() }?.coerceIn(0f, 1f)
        lastPressure = pressure
        ink?.let { return it.advance(delta, input, pressure, if (last == null) 0f else dt) }
        if (last != null) {
            val velocity = (distance * input.dpPerWorldPixel / dt).coerceIn(0f, 5f)
            val velocityMs = when {
                style == BrushStyle.Dynamic -> 22f
                velocity > speed -> 7f
                else -> 12f
            }
            speed += (velocity - speed) * (1f - exp(-dt / velocityMs))
        }
        val target = width * if (style == BrushStyle.Dynamic) {
            if (pressure == null) 0.18f + 1.32f * sqrt(1f / (1f + 1.4f * speed))
            else {
                val t = ((pressure - 0.14f) / 0.76f).coerceIn(0f, 1f)
                0.19f + (style.peakSpread - 0.19f) * t * t * (3f - 2f * t)
            }
        } else {
            val load = pressure?.let { 0.22f + 0.78f * it * (2f - it) } ?: 0.86f
            val flow = 1f / (1f + 1.7f * speed * speed * sqrt(speed))
            val fine = 0.23f + 0.17f * load
            fine + (style.peakSpread - fine) * load * flow
        }
        val responseMs = when {
            style == BrushStyle.Dynamic -> if (target < filteredWidth && pressure != null) 6.5f else 10f
            target > filteredWidth -> 6f
            else -> 6.5f
        }
        filteredWidth = if (last == null) target
            else filteredWidth + (target - filteredWidth) * (1f - exp(-dt / responseMs))
        return filteredWidth.coerceAtLeast(0.35f)
    }
}

/** A damped spring for each part of the tuft. Rate is in inverse milliseconds.
 * Velocities survive a change of direction, so the long hairs can overshoot
 * the core slightly and then gather. The caller limits the integration step. */
private class BristleSpring(private val rate: Float, private val damping: Float) {
    private var velocity = 0f
    var position = 0f
        private set

    fun advance(target: Float, ms: Float) {
        val acceleration = (target - position) * rate * rate - 2f * damping * rate * velocity
        velocity += acceleration * ms
        position += velocity * ms
    }
}

/** The last hairs decelerate while the pressure on the paper disappears.
 * Forward travel is in world pixels, duration in milliseconds. */
internal class InkSweep(
    val direction: Offset,
    val length: Float,
    val duration: Int,
    val drag: Float,
    val turn: Float,
    val unload: Float,
    val speed: Float,
    val brake: Float,
) {
    fun progress(t: Float) = t * (1f + drag * (1f - t))
}

internal class InkContact(size: Float) {
    private val peak = size * BrushStyle.Ink.peakSpread
    private var axis = Offset.Zero
    private var tilt = Offset.Zero
    private val core = BristleSpring(0.116f, 0.68f)
    private val outer = BristleSpring(0.060f, 0.54f)
    private val compression = BristleSpring(0.078f, 0.52f)
    private var speed = 0f
    private var sweepMs = 0f
    private var separation = 0f
    private var elapsed = 0f
    private var spread = 0f
    private var load = 0f
    private var force = 0f
    private var pressure = 0f
    private var tipVelocity = Offset.Zero
    private var previousVelocity = Offset.Zero
    private var lastContactVelocity = Offset.Zero
    private var acceleration = Offset.Zero
    private var dpPerPixel = 1f
    private var unloadingRate = 0f
    private var stylus = false
    private var lifted = false
    private var twist = 0f
    var wetness = 0f
        private set
    var bend = Offset.Zero
        private set

    fun contact(time: Long): InkSample {
        // The pressure sensor begins unloading before Android sends UP.
        // Gather loose hairs while the point is still moving on screen.
        val release = ((load - pressure) * 1.12f + (pressure - force) * 0.46f)
            .coerceIn(0f, 0.78f) * (speed * 3f).coerceAtMost(1f)
        return InkSample(time, core.position, outer.position, compression.position, separation, release, tilt)
    }

    val dabWidth get() = maxOf(0.55f, peak * force * (1.29f - 0.29f * force))
    val dabWetness get() = 0.27f + 0.73f * force
    // A short release may have too little forward motion for a sweep,
    // but it still has a meaningful bearing edge. Ignore a final reversal.
    val liftAxis: Offset get() {
        val v = tipVelocity.getDistance()
        if (!stylus || !lifted || v < 0.12f || force >= load || unloadingRate <= 0f) return Offset.Zero
        val axis = tipVelocity / v
        return if (axis.x * previousVelocity.x + axis.y * previousVelocity.y > 0.08f) axis else Offset.Zero
    }
    private fun brake(prior: Float, recent: Float) =
        ((0.24f - recent) / 0.13f).coerceIn(0f, 1f) * ((prior - recent) / 0.42f).coerceIn(0f, 1f)
    private val stop: Float get() {
        if (!stylus || !lifted) return 0f
        // A decelerating flick can have the same mean speed as a stop.
        // Look for continued forward travel at the last real contact.
        val forward = (lastContactVelocity.x * tipVelocity.x + lastContactVelocity.y * tipVelocity.y) /
            tipVelocity.getDistance().coerceAtLeast(0.2f)
        val flick = ((forward - 0.15f) / 0.18f).coerceIn(0f, 1f) *
            ((previousVelocity.getDistance() - 0.24f) / 0.22f).coerceIn(0f, 1f) *
            ((load - force) * 5f).coerceIn(0f, 1f)
        val prior = (previousVelocity.x * tipVelocity.x + previousVelocity.y * tipVelocity.y) /
            tipVelocity.getDistance().coerceAtLeast(0.2f)
        val settled = ((0.57f - tipVelocity.getDistance()) / 0.23f).coerceIn(0f, 1f) *
            ((load - 0.08f) / 0.23f).coerceIn(0f, 1f) * (1f - flick)
        return maxOf(settled, brake(prior, forward) * ((spread - 0.08f) * 3f).coerceIn(0f, 1f))
    }
    val heel get() = maxOf(stop, ((force - 0.12f) / 0.49f).coerceIn(0f, 1f) *
        (1f - ((speed - 1.15f) / 1.48f).coerceIn(0f, 1f)) *
        (1f - (pressure - force).coerceIn(0f, 0.5f) * 2f))

    fun releaseSweep(travel: Float): InkSweep? {
        if (!stylus || !lifted || elapsed < 40f || force >= load || unloadingRate <= 0f) return null
        val v = tipVelocity.getDistance()
        if (v < 0.08f) return null
        val unit = tipVelocity / v
        fun forward(d: Offset) = d.x * unit.x + d.y * unit.y
        val prior = forward(previousVelocity)
        val recent = forward(lastContactVelocity)
        if (recent <= 0.025f) return null
        // In the moving frame only tangential acceleration adds reach.
        // A lateral impulse curves the tuft instead of making it longer.
        val along = (forward(acceleration) * 24f / (v + 0.15f)).coerceIn(-0.38f, 0.55f)
        val across = (unit.x * acceleration.y - unit.y * acceleration.x) * 20f / (v + 0.2f)
        val aligned = (prior / previousVelocity.getDistance().coerceAtLeast(0.001f)).coerceIn(0f, 1f)
        // At a hook the old velocity points across the new tangent. A
        // continuous turn with a fresh impulse can still flick the tuft.
        // A straight retrace or a slip after a pause has no such support.
        val hook = ((abs(across) - 0.12f) * 7f).coerceIn(0f, 1f) *
            ((recent - 0.40f) * 3f).coerceIn(0f, 1f) *
            ((previousVelocity.getDistance() - 0.14f) * 7f).coerceIn(0f, 1f) *
            ((prior + 0.03f) * 13f).coerceIn(0f, 1f) * (along * 3f).coerceIn(0f, 1f)
        val carry = maxOf(hook * 0.33f, ((prior - 0.08f) / 0.20f).coerceIn(0f, 1f) * aligned) *
            ((recent - 0.025f) / 0.095f).coerceIn(0f, 1f)
        val drop = ((load - force) / (0.078f + load * 0.14f)).coerceIn(0f, 1f)
        val rate = (unloadingRate * 42f).coerceIn(0f, 1f)
        val release = drop * (1f + 0.6f * load * (1f - drop)) * (0.78f + 0.22f * rate)
        // A fuller belly stores more bend, rapid unloading releases it
        // sooner. Integrate the initial velocity against a linear drag.
        val drag = (0.47f - 0.44f * along + 0.12f * rate).coerceIn(0.18f, 0.90f)
        val duration = (26f + 27f * spread + 12f * load - 6f * rate).coerceIn(22f, 58f)
        // Compensate the velocity filter's lag, then follow the motion
        // for a short prediction window. The bent belly still straightens
        // even when the shaft is slowing noticeably during the lift.
        val inertia = v * (1f + 1.36f * along) * duration / ((1f + drag) * dpPerPixel)
        val recoil = peak * spread * (0.48f + 0.28f * rate - 0.68f * minOf(0f, along)) *
            (v / 0.32f).coerceAtMost(1f)
        // When the stroke runs towards the shaft, the bent hairs can
        // spring forward through part of the existing footprint.
        val rake = (forward(tilt) * 2.4f).coerceIn(0f, 1f)
        val recovery = peak * spread * rake * load * aligned
        val brake = brake(prior, recent)
        val curl = (abs(across) * 2.5f).coerceAtMost(1f)
        // Part of the stored motion straightens the hairs sideways.
        // Keep the axial spring on a straight pulling stroke.
        val bending = ((abs(across) - 0.04f) / 0.14f).coerceIn(0f, 1f) *
            ((1.08f - v) / 0.48f).coerceIn(0f, 1f) * ((v - 0.36f) / 0.16f).coerceIn(0f, 1f)
        val distance = (inertia + recoil * (1f - 0.48f * curl) +
            recovery * (1f + 1.6f * rake * (1f - curl) * aligned)) * (1f - 0.39f * bending)
        val limit = minOf(peak * (0.66f + 1.14f * spread), travel * 0.38f)
        val length = minOf(distance * carry * release * (1f - 0.88f * brake), limit)
        if (length < maxOf(1f, peak * spread * 0.14f)) return null
        val time = (duration * sqrt(length / distance)).toInt().coerceIn(12, 56)
        return InkSweep(unit, length, time, drag, across.coerceIn(-0.42f, 0.42f), release, v, brake)
    }

    fun advance(delta: Offset, input: PointerDynamics, sensed: Float?, dt: Float): Float {
        val distance = delta.getDistance()
        val direction = if (distance > 0.001f) delta / distance else Offset.Zero
        val velocity = (distance * input.dpPerWorldPixel / dt.coerceAtLeast(1f)).coerceAtMost(5f)
        if (!input.lifting) stylus = sensed != null
        lifted = input.lifting && dt <= 24f
        if (dt > 0f && !input.lifting) {
            // UP commonly duplicates the last point with synthetic zero
            // pressure. Neither is a measurement of the outgoing motion.
            dpPerPixel = input.dpPerWorldPixel.coerceAtLeast(0.001f)
            lastContactVelocity += (direction * velocity - lastContactVelocity) * (1f - exp(-dt / 5f))
            previousVelocity += (tipVelocity - previousVelocity) * (1f - exp(-dt / 34f))
            val before = tipVelocity
            tipVelocity += (direction * velocity - tipVelocity) * (1f - exp(-dt / 21f))
            val derivative = (tipVelocity - before) / dt
            acceleration += (derivative - acceleration) * (1f - exp(-dt / 15f))
        }
        if (elapsed == 0f) speed = velocity
        val oldForce = force
        if (!input.lifting) {
            val value = sensed ?: (0.27f + 0.64f / (1f + 1.4f * speed))
            val linear = ((value - 0.085f) / 0.915f).coerceIn(0f, 1f)
            // The fine tip touches first. Most of the belly opens across
            // the middle of the stylus range, leaving headroom for a press.
            val t = ((linear - 0.10f) / 0.26f).coerceIn(0f, 1f)
            force = if (sensed == null) linear else
                linear + 0.43f * t * t * (3f - 2f * t) * (1f - linear)
            if (dt > 0f) unloadingRate += ((oldForce - force) / dt - unloadingRate) * (1f - exp(-dt / 18f))
        }
        if (dt == 0f) {
            tilt = input.tilt
            pressure = force
            wetness = 0.23f + 0.22f * force
            return 0.55f
        }
        // Tablet sampling rates vary and Android batches events. Reconstruct
        // the pressure ramp in time, not with a fixed weight per point.
        val steps = kotlin.math.ceil(dt / 3f).toInt()
        val h = dt / steps
        val axisMix = 1f - exp(-h / 30f)
        val speedMix = 1f - exp(-h / if (velocity > speed) 29f else 42f)
        val forceMix = 1f - exp(-h / 9f)
        for (step in 1..steps) {
            elapsed += h
            speed += (velocity - speed) * speedMix
            val fast = ((speed - 0.55f) / 2.18f).coerceIn(0f, 1f)
            val target = oldForce + (force - oldForce) * step / steps
            pressure += (target - pressure) * forceMix
            // Fast travel parts the hairs before the ink reservoir runs low.
            // Pressing down gathers them faster than simply slowing down.
            val open = ((speed - 0.67f) / 1.48f).coerceIn(0f, 1f) * (1f - 0.48f * pressure)
            val tau = if (open > separation) 17f else 52f - 30f * pressure
            separation += (open - separation) * (1f - exp(-h / tau))
            loadTuft(h, fast)
            // Cross product describes a sideways turn. The negative dot
            // product detects buckling in an exact 180-degree retrace too.
            val cross = axis.x * direction.y - axis.y * direction.x
            val dot = (axis.x * direction.x + axis.y * direction.y).coerceIn(-1f, 1f)
            val motion = (speed * 1.8f).coerceAtMost(1f)
            val pull = (cross * (1f + 0.85f * (1f - dot)) * motion).coerceIn(-1f, 1f)
            val buckle = maxOf(0f, -dot) * motion * (0.45f + 0.55f * pressure)
            core.advance(pull, h)
            outer.advance(0.72f * pull + 0.28f * core.position, h)
            compression.advance(buckle, h)
            val rotation = abs(core.position) * (0.8f + 0.2f * fast)
            twist += (rotation - twist) * (1f - exp(-h / if (rotation > twist) 20f else 74f))
            axis += (direction - axis) * axisMix
        }
        if (!input.lifting) tilt += (input.tilt - tilt) * (1f - exp(-dt / 19f))
        val lateral = axis - direction * (axis.x * direction.x + axis.y * direction.y)
        val diameter = maxOf(0.55f, peak * spread * (1f - twist * 0.18f))
        // The nib stays under the pointer while the belly trails away
        // from the shaft. Limit the offset on very low pen angles.
        val lean = tilt / maxOf(1f, tilt.getDistance() / 0.64f)
        if (!input.lifting && distance > 0.001f) {
            // In a fast broadside sweep, drag pulls the belly back in
            // line. Preserve the full displacement on axial strokes.
            val across = abs(lean.x * direction.y - lean.y * direction.x)
            val drag = ((speed - 0.62f) / 0.48f).coerceIn(0f, 1f) *
                ((across - 0.31f) / 0.18f).coerceIn(0f, 1f)
            val target = (lean * (-0.88f + 0.14f * drag) - lateral * 0.12f -
                direction * (compression.position * 0.14f)) * diameter
            val unloading = ((load - force) * 5f).coerceIn(0f, 1f) * (1f - drag)
            // Pressure may still change at rest. Keep the belly anchored
            // while the sensor dithers within a very small part of it.
            val rest = ((0.22f - velocity) / 0.18f).coerceIn(0f, 1f) *
                (diameter * dpPerPixel / 9f).coerceAtMost(1f)
            bend += (target - bend) * (1f - maxOf(unloading * exp(-dt / 22f), rest * exp(-dt / 62f)))
        }
        return diameter
    }

    private fun loadTuft(h: Float, fast: Float) {
        sweepMs = (sweepMs + h * (3f * fast - 2f)).coerceIn(0f, 260f)
        val sustained = ((sweepMs - 90f) / 155f).coerceIn(0f, 1f)
        // First the flexible tip meets the surface, then the belly opens.
        // Smooth contact is important when the pressure crosses a hairline.
        val light = (1f - pressure)
        val expansion = pressure * (1.29f - 0.29f * pressure) +
            0.14f * (1f - exp(-6f * pressure)) * light * light
        val drag = 0.052f + 0.069f * fast - 0.098f * sustained
        val firm = ((pressure - 0.80f) / 0.20f).coerceIn(0f, 1f)
        val settled = ((elapsed - 95f) / 150f).coerceIn(0f, 1f)
        val cushion = 0.46f * pressure * light * (1f - fast) * settled
        val area = (expansion + cushion) / (1f + drag * speed * speed * (1f - 0.59f * firm * fast))
        val entry = (elapsed / minOf(78f + fast * 32f, peak * 1.5f).coerceAtLeast(1f)).coerceAtMost(1f)
        val downMs = minOf(78f, 17f + peak * 0.69f)
        val response = if (area > spread) downMs * (1f - 0.24f * load) + fast * 51f
            else 29f + 14f * pressure
        spread += (area * (0.32f + 0.68f * entry) - spread) * (1f - exp(-h / response))

        // Pigment carried by the tuft survives a brief lift. Only a small
        // fraction of the printed tone responds to the current pressure.
        load += (pressure - load) * (1f - exp(-h / if (pressure > load) 42f else 49f))
        val pigment = load - 0.09f * ((load - 0.66f) / 0.14f).coerceIn(0f, 1f) *
            ((1f - load) / 0.20f).coerceIn(0f, 1f)
        wetness = (0.23f + 0.77f * pigment + 0.19f * (pressure - load) * (1f - fast) -
            fast * (0.59f - 0.18f * load - sustained * 0.05f)).coerceIn(0f, 1f)
    }
}
