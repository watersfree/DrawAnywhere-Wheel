package com.shezik.drawanywhere.model

import com.shezik.drawanywhere.R

// Retain saved nib sizes. All sliders span the same full-pressure footprint.
enum class BrushStyle(val labelResId: Int, internal val peakSpread: Float) {
    Dynamic(R.string.dynamic_pen, 1.68f),
    Brush(R.string.brush, 2.18f),
    Ink(R.string.ink_brush, 0.792f);

    val maxWidth get() = REFERENCE_SIZE * (Brush.peakSpread / peakSpread)
    fun sizeAt(fraction: Float) = 1f + (maxWidth - 1f) * fraction.coerceIn(0f, 1f)
    fun fractionAt(size: Float) = ((size - 1f) / (maxWidth - 1f)).coerceIn(0f, 1f)

    private companion object {
        const val REFERENCE_SIZE = 50f
    }

    // Reuse the third slot so wheel.4/.5 selections and both slider values survive.
    val storageName get() = if (this == Ink) "Fixed" else name
}
