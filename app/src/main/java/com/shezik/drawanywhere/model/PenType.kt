package com.shezik.drawanywhere.model

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.BlurOn
import androidx.compose.material.icons.filled.CropSquare
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.FlashOn
import androidx.compose.material.icons.filled.RadioButtonUnchecked
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import com.shezik.drawanywhere.R
import com.shezik.drawanywhere.drawing.EdgeHitTester
import com.shezik.drawanywhere.drawing.FreehandTool
import com.shezik.drawanywhere.drawing.HitTester
import com.shezik.drawanywhere.drawing.LaserRenderer
import com.shezik.drawanywhere.drawing.OvalRenderer
import com.shezik.drawanywhere.drawing.PenRenderer
import com.shezik.drawanywhere.drawing.PixelEraserTool
import com.shezik.drawanywhere.drawing.RectRenderer
import com.shezik.drawanywhere.drawing.Renderer
import com.shezik.drawanywhere.drawing.SegmentHitTester
import com.shezik.drawanywhere.drawing.ShapeTool
import com.shezik.drawanywhere.drawing.StrokeEraserTool
import com.shezik.drawanywhere.drawing.StrokeTool
import com.shezik.drawanywhere.drawing.ToolContext
import com.shezik.drawanywhere.view.toolbar.InkEraser24Px

enum class PenType(
    val labelResId: Int,
    val icon: ImageVector,
    val renderer: Renderer,
    val hitTester: HitTester,
    val ttlMs: Long? = null,
    val isEraser: Boolean = false,
) {
    Pen(R.string.pen, Icons.Default.Edit, PenRenderer, SegmentHitTester),
    Laser(R.string.laser, Icons.Default.FlashOn, LaserRenderer, SegmentHitTester, ttlMs = 3_000L),
    Rectangle(R.string.rectangle, Icons.Default.CropSquare, RectRenderer, EdgeHitTester),
    Ellipse(R.string.ellipse, Icons.Default.RadioButtonUnchecked, OvalRenderer, EdgeHitTester),
    StrokeEraser(R.string.stroke_eraser, InkEraser24Px, PenRenderer, SegmentHitTester, isEraser = true),
    PixelEraser(R.string.pixel_eraser, Icons.Default.BlurOn, PenRenderer, SegmentHitTester, isEraser = true);

    val supportsBrush: Boolean get() = this == Pen || this == Laser
    val isEphemeral: Boolean get() = ttlMs != null

    fun createTool(ctx: ToolContext): StrokeTool = when (this) {
        Pen, Laser -> FreehandTool(ctx)
        Rectangle, Ellipse -> ShapeTool(ctx)
        StrokeEraser -> StrokeEraserTool(ctx)
        PixelEraser -> PixelEraserTool(ctx)
    }
}

data class BrushSettings(val width: Float = 5f, val alpha: Float = 1f)

/** Color belongs to the tool. The selected brush determines both slider values. */
data class PenConfig(
    val penType: PenType,
    val color: Color,
    val brush: BrushStyle,
    val brushSettings: Map<BrushStyle, BrushSettings>,
) {
    constructor(
        penType: PenType = PenType.Pen,
        color: Color = Color.Red,
        width: Float = 5f,
        alpha: Float = 1f,
        brush: BrushStyle = BrushStyle.Dynamic,
    ) : this(penType, color, brush,
        if (penType.supportsBrush) BrushStyle.entries.associateWith {
            if (it == brush) BrushSettings(width, alpha) else BrushSettings()
        } else mapOf(brush to BrushSettings(width, alpha))
    )

    val maxWidth get() = if (penType.supportsBrush) brush.maxWidth else 50f
    val width: Float get() = brushSettings.getValue(brush).width
    val alpha: Float get() = brushSettings.getValue(brush).alpha

    fun withSettings(width: Float = this.width, alpha: Float = this.alpha): PenConfig =
        copy(brushSettings = brushSettings + (brush to BrushSettings(width.coerceIn(1f, maxWidth), alpha)))
}
