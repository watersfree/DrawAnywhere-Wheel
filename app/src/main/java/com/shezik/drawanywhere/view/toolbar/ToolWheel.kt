package com.shezik.drawanywhere.view.toolbar

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.absoluteOffset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.shezik.drawanywhere.R
import com.shezik.drawanywhere.UiState
import com.shezik.drawanywhere.WheelMode
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

// Start at six o'clock. Keep an escape from passthrough even on the smaller wheel.
internal fun wheelSlots(expanded: Boolean, passthrough: Boolean): List<String> =
    if (expanded) listOf("expand", "clear", "redo", "undo", "settings",
        "tool_controls", "color_picker", "zoom_lock", "passthrough")
    else listOf("expand", "clear", "undo", "tool_controls", "color_picker",
        if (passthrough) "passthrough" else "zoom_lock")

@Composable
internal fun ToolWheel(
    state: UiState,
    buttons: Map<String, ToolbarButton>,
    mode: WheelMode,
    eyeOffset: () -> IntOffset,
    onPopupChanged: (Boolean) -> Unit,
    toggle: () -> Unit,
) {
    val expanded = state.secondDrawerOpen
    val stowed = mode == WheelMode.STOWED
    val reduced = mode == WheelMode.WRITING
    val visible = state.canvasVisible && !stowed
    val scheme = MaterialTheme.colorScheme
    val eye = buttons.getValue("visibility")
    val diameter = WheelLayout.diameter(expanded).dp
    val hub = if (expanded) 72.dp else WheelLayout.EYE.dp
    val scale by animateFloatAsState(
        targetValue = if (reduced) WheelLayout.WRITING_SCALE else 1f,
        animationSpec = tween(if (reduced) 200 else 150, delayMillis = if (reduced) 0 else 70),
        label = "writing wheel size",
    )
    // The ring always opens at its dock. Only the eye slides to and from the edge.
    Box(
        Modifier.size(diameter).graphicsLayer {
            scaleX = if (stowed) 1f else scale
            scaleY = scaleX
        },
        contentAlignment = Alignment.Center,
    ) {
        AnimatedVisibility(
            visible = visible,
            enter = fadeIn(tween(145)) + scaleIn(tween(155), initialScale = 0.82f),
            exit = fadeOut(tween(120)) + scaleOut(tween(135), targetScale = 0.82f),
        ) {
            WheelRing(state, buttons, diameter, hub, toggle, onPopupChanged)
        }
        Box(
            Modifier.absoluteOffset { eyeOffset() }.size(if (visible) hub - 8.dp else WheelLayout.EYE.dp)
                .then(if (visible) Modifier else Modifier.shadow(2.dp, CircleShape)
                    .border(1.dp, scheme.outlineVariant, CircleShape))
                .clip(CircleShape)
                .background(when {
                    stowed -> scheme.primaryContainer
                    visible -> scheme.inverseSurface
                    else -> scheme.surface
                })
                .testTag("wheel_visibility")
                .clickable(role = Role.Button) { eye.onClick?.invoke() },
            contentAlignment = Alignment.Center,
        ) {
            Icon(eye.icon, if (stowed) stringResource(R.string.expand_toolbar) else eye.contentDescription,
                Modifier.size(26.dp), tint = when {
                    stowed -> scheme.onPrimaryContainer
                    visible -> scheme.inverseOnSurface
                    else -> scheme.onSurface
                })
        }
    }
}

@Composable
private fun WheelRing(
    state: UiState,
    buttons: Map<String, ToolbarButton>,
    diameter: Dp,
    hub: Dp,
    toggle: () -> Unit,
    onPopupChanged: (Boolean) -> Unit,
) {
    val expanded = state.secondDrawerOpen
    val ids = remember(expanded, state.canvasPassthrough) { wheelSlots(expanded, state.canvasPassthrough) }
    var popup by remember(state.canvasVisible, expanded) { mutableStateOf<String?>(null) }
    val expand = ToolbarButton(
        id = "expand",
        icon = if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
        contentDescription = stringResource(if (expanded) R.string.collapse_toolbar else R.string.expand_toolbar),
        onClick = toggle,
    )
    val radius = (diameter + hub) / 4
    val step = 360f / ids.size
    val scheme = MaterialTheme.colorScheme
    val appear = remember(state.secondDrawerOpen) { Animatable(0f) }
    LaunchedEffect(appear) { appear.animateTo(1f, tween(170)) }
    Box(
        Modifier.size(diameter).shadow(2.dp, CircleShape).background(scheme.surface, CircleShape)
            .border(1.dp, scheme.outlineVariant, CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        val active = popup ?: if (state.canvasPassthrough) "passthrough" else "tool_controls"
        val ink = if (state.currentPenType.isEraser) scheme.primary else state.currentPenConfig.color
        val select by rememberUpdatedState<(String) -> Unit> { id ->
            val action = if (id == "expand") expand else buttons.getValue(id)
            if (action.isEnabled) {
                if (action.hasPopup) popup = id else action.onClick?.invoke()
            }
        }
        // Icon buttons own the accessible targets. Also accept taps in the outer
        // corners of each sector, beyond the circular button's hit area.
        Canvas(Modifier.matchParentSize().pointerInput(ids) {
            detectTapGestures { point ->
                val delta = point - Offset(size.width / 2f, size.height / 2f)
                if (delta.getDistance() in hub.toPx() / 2f..diameter.toPx() / 2f) {
                    val degrees = Math.toDegrees(atan2(delta.y, delta.x).toDouble())
                    val slot = ((degrees + 270.0) / step).roundToInt() % ids.size
                    select(ids[slot])
                }
            }
        }) {
            val inner = hub.toPx() / 2
            val outer = size.minDimension / 2
            val selectedAngle = 90f + ids.indexOf(active) * step
            drawArc(scheme.primaryContainer, selectedAngle - step / 2, step, useCenter = true)
            for (i in ids.indices) {
                val theta = Math.toRadians((90f + (i - 0.5f) * step).toDouble())
                val ray = Offset(cos(theta).toFloat(), sin(theta).toFloat())
                drawLine(scheme.outlineVariant, center + ray * inner, center + ray * outer, 1.dp.toPx())
            }
            // A short swatch on the rim identifies the writing tool, even with its popup closed.
            val inset = 2.dp.toPx()
            drawArc(ink, 90f + ids.indexOf("tool_controls") * step - step / 2 + 3f, step - 6f,
                false, Offset(inset, inset), size * ((outer - inset) / outer),
                style = Stroke(3.dp.toPx()))
            drawCircle(scheme.surface, inner)
            drawCircle(scheme.outlineVariant, inner, style = Stroke(1.dp.toPx()))
        }
        ids.forEachIndexed { index, id ->
            val button = if (id == "expand") expand else buttons.getValue(id)
            val angle = Math.toRadians((90f + index * step).toDouble())
            val dx = radius * cos(angle).toFloat()
            val dy = radius * sin(angle).toFloat()
            key(id) {
                val tint = when {
                    !button.isEnabled -> scheme.onSurface.copy(alpha = 0.34f)
                    id == active -> scheme.onPrimaryContainer
                    id == "expand" -> scheme.primary
                    else -> scheme.onSurface
                }
                Box(
                    Modifier.absoluteOffset(dx, dy).size(50.dp)
                        .graphicsLayer {
                            val t = appear.value
                            alpha = 0.45f + 0.55f * t
                            translationX = dx.toPx() * (t - 1f) * 0.23f
                            translationY = dy.toPx() * (t - 1f) * 0.23f
                        }
                        .clip(CircleShape)
                        .testTag("wheel_$id")
                        .semantics { contentDescription = button.contentDescription }
                        .clickable(enabled = button.isEnabled, role = Role.Button) {
                            select(id)
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    if (id == "color_picker" && button.isEnabled) {
                        Box(Modifier.size(26.dp).background(ink, CircleShape)
                            .border(1.dp, scheme.outline, CircleShape))
                    } else if (button.iconContent != null) {
                        Box(Modifier.size(24.dp)) { button.iconContent.invoke() }
                    } else {
                        Icon(button.icon, null, tint = tint, modifier = Modifier.size(24.dp))
                    }
                }
            }
        }
        popup?.let { id ->
            DisposableEffect(id) {
                onPopupChanged(true)
                onDispose { onPopupChanged(false) }
            }
            ToolbarPopup(buttons.getValue(id)) { popup = null }
        }
    }
}
