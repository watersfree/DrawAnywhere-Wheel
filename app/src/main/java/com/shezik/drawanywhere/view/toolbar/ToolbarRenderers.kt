package com.shezik.drawanywhere.view.toolbar

import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupProperties
import com.shezik.drawanywhere.R
import com.shezik.drawanywhere.ui.theme.Spacing

@Composable
internal fun RenderButton(button: ToolbarButton, modifier: Modifier = Modifier) {
    if (button.hasPopup) {
        PopupToolbarButton(modifier = modifier, button = button)
    } else {
        AnimatedToolbarButton(modifier = modifier, button = button)
    }
}

@Composable
internal fun ToolbarExpandButton(
    modifier: Modifier,
    isExpanded: Boolean,
    onClick: () -> Unit,
    orientation: ToolbarOrientation
) {
    val targetAngles = when (orientation) {
        ToolbarOrientation.HORIZONTAL -> 180f to 0f
        ToolbarOrientation.VERTICAL, ToolbarOrientation.WHEEL -> 270f to 90f
    }
    val rotationAngle by animateFloatAsState(
        targetValue = if (isExpanded) targetAngles.first else targetAngles.second,
        animationSpec = tween(300, easing = FastOutSlowInEasing),
        label = "toggle_rotation"
    )
    IconButton(
        onClick = onClick,
        modifier = modifier
            .background(
                color = if (isExpanded) MaterialTheme.colorScheme.primaryContainer
                else MaterialTheme.colorScheme.surface.copy(alpha = 0.7f),
                shape = CircleShape
            )
    ) {
        Icon(
            imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
            contentDescription = if (isExpanded) stringResource(R.string.collapse_toolbar) else stringResource(R.string.expand_toolbar),
            tint = if (isExpanded) MaterialTheme.colorScheme.onPrimaryContainer
            else MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.graphicsLayer { rotationZ = rotationAngle }
        )
    }
}

@Composable
internal fun AnimatedToolbarButton(modifier: Modifier, button: ToolbarButton) {
    val iconColor = button.color ?: MaterialTheme.colorScheme.onSurface
    val scale by animateFloatAsState(
        targetValue = if (button.isEnabled) 1f else 0.9f,
        animationSpec = tween(200),
        label = "button_scale"
    )
    IconButton(
        onClick = button.onClick ?: {},
        enabled = button.isEnabled,
        modifier = modifier
            .graphicsLayer { scaleX = scale; scaleY = scale }
            .background(color = MaterialTheme.colorScheme.surface.copy(alpha = 0.7f), shape = CircleShape)
    ) {
        button.iconContent?.invoke()
            ?: Icon(
                imageVector = button.icon,
                contentDescription = button.contentDescription,
                tint = if (button.isEnabled) iconColor else iconColor.copy(alpha = 0.4f)
            )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun PopupToolbarButton(
    modifier: Modifier,
    button: ToolbarButton,
) {
    var isPopupOpen by remember { mutableStateOf(false) }
    Box(modifier = modifier) {
        IconButton(
            onClick = { isPopupOpen = !isPopupOpen },
            enabled = button.isEnabled,
            modifier = Modifier.background(
                color = if (isPopupOpen) MaterialTheme.colorScheme.primaryContainer
                else MaterialTheme.colorScheme.surface.copy(alpha = 0.7f),
                shape = CircleShape
            )
        ) {
            button.iconContent?.invoke()
                ?: Icon(
                    imageVector = button.icon,
                    contentDescription = button.contentDescription,
                    tint = if (isPopupOpen) button.color ?: MaterialTheme.colorScheme.onPrimaryContainer
                    else if (button.isEnabled) button.color ?: MaterialTheme.colorScheme.onSurface
                    else (button.color ?: MaterialTheme.colorScheme.onSurface).copy(alpha = 0.4f)
                )
        }
        if (isPopupOpen && button.popupPages.isNotEmpty()) {
            ToolbarPopup(button) { isPopupOpen = false }
        }
    }
}

/** Position outside the entire wheel when space allows, including when docked at an edge. */
private class ToolPopupPosition(private val gap: Int) : PopupPositionProvider {
    override fun calculatePosition(
        anchorBounds: IntRect, windowSize: IntSize, layoutDirection: LayoutDirection,
        popupContentSize: IntSize
    ): IntOffset {
        val maxX = (windowSize.width - popupContentSize.width).coerceAtLeast(0)
        val maxY = (windowSize.height - popupContentSize.height).coerceAtLeast(0)
        val right = anchorBounds.right + gap
        val left = anchorBounds.left - gap - popupContentSize.width
        val middleY = (anchorBounds.center.y - popupContentSize.height / 2).coerceIn(0, maxY)
        if (right <= maxX) return IntOffset(right, middleY)
        if (left >= 0) return IntOffset(left, middleY)
        val x = (anchorBounds.center.x - popupContentSize.width / 2).coerceIn(0, maxX)
        val below = anchorBounds.bottom + gap
        val above = anchorBounds.top - gap - popupContentSize.height
        return IntOffset(x, if (below <= maxY) below else above.coerceIn(0, maxY))
    }
}

@Composable
internal fun ToolbarPopup(button: ToolbarButton, onDismiss: () -> Unit) {
    val pagerState = rememberPagerState { button.popupPages.size }
    val gap = with(LocalDensity.current) { 8.dp.roundToPx() }
    Popup(
        popupPositionProvider = remember(gap) { ToolPopupPosition(gap) },
        onDismissRequest = onDismiss,
        properties = PopupProperties(focusable = true)
    ) {
        Card(
            modifier = Modifier.width(if (button.id == "tool_controls") 272.dp else 224.dp)
                .verticalScroll(rememberScrollState()),
            elevation = CardDefaults.cardElevation(defaultElevation = 8.dp),
            shape = RoundedCornerShape(Spacing.lg),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer)
        ) {
            Column(
                modifier = Modifier.fillMaxWidth().padding(Spacing.lg),
                verticalArrangement = Arrangement.spacedBy(Spacing.sm)
            ) {
                HorizontalPager(
                    state = pagerState,
                    modifier = Modifier.animateContentSize(),
                    verticalAlignment = Alignment.Top
                ) { page -> button.popupPages[page].invoke() }
                if (button.popupPages.size > 1) {
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.Center,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        repeat(button.popupPages.size) { index ->
                            val selected = pagerState.currentPage == index
                            Box(
                                modifier = Modifier
                                    .size(if (selected) 10.dp else 6.dp)
                                    .padding(2.dp)
                                    .background(
                                        color = if (selected) MaterialTheme.colorScheme.onSurface
                                        else MaterialTheme.colorScheme.onSurfaceVariant,
                                        shape = CircleShape
                                    )
                            )
                        }
                    }
                }
            }
        }
    }
}
