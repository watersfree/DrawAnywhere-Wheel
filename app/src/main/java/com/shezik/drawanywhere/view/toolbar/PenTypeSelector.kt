package com.shezik.drawanywhere.view.toolbar

import android.graphics.Paint
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.shezik.drawanywhere.DrawController
import com.shezik.drawanywhere.R
import com.shezik.drawanywhere.drawing.PointerDynamics
import com.shezik.drawanywhere.model.BrushStyle
import com.shezik.drawanywhere.model.PenConfig
import com.shezik.drawanywhere.model.PenType
import com.shezik.drawanywhere.ui.theme.Spacing
import kotlin.math.sin

@Composable
fun PenTypeSelector(
    config: PenConfig,
    onPenTypeSwitch: (PenType) -> Unit,
    onBrushChange: (BrushStyle) -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    Column(verticalArrangement = Arrangement.spacedBy(Spacing.xs)) {
        Text(stringResource(R.string.tools), style = MaterialTheme.typography.labelMedium)
        PenType.entries.chunked(2).forEach { pair ->
            Row(horizontalArrangement = Arrangement.spacedBy(Spacing.xs)) {
                pair.forEach { type ->
                    val selected = type == config.penType
                    Row(
                        Modifier.weight(1f).heightIn(min = 44.dp).clip(RoundedCornerShape(Spacing.sm))
                            .background(if (selected) scheme.primaryContainer else scheme.surface)
                            .selectable(selected, role = Role.RadioButton) { onPenTypeSwitch(type) }
                            .padding(horizontal = Spacing.sm),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(Spacing.xs)
                    ) {
                        val tint = if (selected) scheme.onPrimaryContainer else scheme.onSurface
                        Icon(type.icon, null, Modifier.size(18.dp), tint = tint)
                        Text(stringResource(type.labelResId), color = tint, style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }
        if (config.penType.supportsBrush) {
            Spacer(Modifier.height(Spacing.xs))
            Text(stringResource(R.string.brush_style), style = MaterialTheme.typography.labelMedium)
            Row(horizontalArrangement = Arrangement.spacedBy(Spacing.xs)) {
                BrushStyle.entries.forEach { style ->
                    val selected = style == config.brush
                    val tint = if (selected) scheme.onPrimaryContainer else scheme.onSurface
                    Column(
                        Modifier.weight(1f).clip(RoundedCornerShape(Spacing.sm))
                            .background(if (selected) scheme.primaryContainer else scheme.surface)
                            .selectable(selected, role = Role.RadioButton) { onBrushChange(style) }
                            .padding(vertical = Spacing.sm),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        // Render real samples so the icon reflects the same nib and taper as the canvas.
                        Spacer(Modifier.size(56.dp, 24.dp).drawWithCache {
                            val sampleWidth = if (style == BrushStyle.Ink) 7.dp else 3.2.dp
                            val controller = DrawController(
                                PenConfig(color = tint, width = sampleWidth.toPx(), brush = style)
                            )
                            for (i in 0..40) {
                                val t = i / 40f
                                val p = Offset(size.width * (0.08f + 0.84f * t),
                                    size.height * (0.5f - 0.21f * sin(t * 6.28f)))
                                val sample = PointerDynamics(6L * i, 0.04f + 0.88f * sin(t * 3.14f), 1f / density)
                                if (i == 0) controller.createStroke(p, sample)
                                else controller.updateLatestStroke(p, sample)
                            }
                            controller.finishStroke()
                            val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                                this.style = Paint.Style.STROKE
                                strokeCap = Paint.Cap.ROUND
                                strokeJoin = Paint.Join.ROUND
                            }
                            onDrawBehind { controller.strokeList.first().render(drawContext.canvas.nativeCanvas, paint) }
                        })
                        Text(stringResource(style.labelResId), color = tint, style = MaterialTheme.typography.labelSmall)
                    }
                }
            }
        }
        Spacer(Modifier.height(Spacing.sm))
    }
}
