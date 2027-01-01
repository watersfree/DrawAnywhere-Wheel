package com.shezik.drawanywhere.view.toolbar

import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.hapticfeedback.HapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp

@Composable
fun DraggableToolbarCard(
    modifier: Modifier = Modifier,
    haptics: HapticFeedback,
    onPositionChange: (Offset) -> Unit,
    onPositionSaved: () -> Unit,
    onToolbarPressChanged: (Boolean) -> Unit,
    wheel: Boolean = false,
    onDragStart: (() -> Unit)? = null,
    onDragPosition: ((Offset) -> Unit)? = null,
    onDragEnd: (() -> Boolean)? = null,
    content: @Composable () -> Unit
) {
    val coordinates = remember { arrayOfNulls<LayoutCoordinates>(1) }
    val draggable = modifier
        .onGloballyPositioned { coordinates[0] = it }
        .testTag("toolbar_card")
        .pointerInput(Unit) {
            try {
                awaitPointerEventScope {
                    while (true) {
                        val event = awaitPointerEvent()
                        onToolbarPressChanged(event.changes.any { it.pressed })
                    }
                }
            } finally {
                onToolbarPressChanged(false)
            }
        }
        .pointerInput(Unit) {
            detectDragGesturesAfterLongPress(
                onDragStart = {
                    haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                    onDragStart?.invoke()
                },
                onDrag = { change, dragAmount ->
                    change.consume()
                    onPositionChange(dragAmount)
                    coordinates[0]?.takeIf { it.isAttached }?.let {
                        onDragPosition?.invoke(it.localToScreen(change.position))
                    }
                },
                onDragEnd = {
                    val shouldSave = onDragEnd?.invoke() ?: true
                    if (shouldSave) onPositionSaved()
                },
                onDragCancel = {
                    onDragEnd?.invoke()
                }
            )
        }
    if (wheel) {
        // The wheel provides its own moving surface. Never leave a card behind the eye.
        Box(draggable) { content() }
        return
    }
    Card(
        modifier = draggable,
        elevation = CardDefaults.cardElevation(defaultElevation = 2.dp),
        shape = CircleShape,
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainer.copy(alpha = 0.9f)
        )
    ) {
        content()
    }
}
