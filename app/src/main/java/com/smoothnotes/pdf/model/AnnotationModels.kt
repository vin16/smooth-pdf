package com.smoothnotes.pdf.model

import android.graphics.Color
import kotlin.math.hypot

enum class DrawingTool {
    PEN,
    HIGHLIGHTER,
    STROKE_ERASER,
    PAN_ZOOM
}

/**
 * Normalized coordinates [0f..1f] relative to the PDF page width & height.
 * Storing normalized points ensures strokes remain razor-sharp at any zoom level
 * and export cleanly to PDF page coordinates.
 */
data class StrokePoint(
    val x: Float,
    val y: Float,
    val pressure: Float = 0.5f,
    val timestampMs: Long = 0L
)

data class InkStroke(
    val id: Long,
    val tool: DrawingTool,
    val colorInt: Int,
    /** Normalized width relative to page width (e.g., 0.003f for pen, 0.022f for highlighter) */
    val baseWidthRatio: Float,
    val points: List<StrokePoint>
) {
    /** Fast bounding-box hit test followed by point-to-segment proximity test for Stroke Eraser */
    fun hitsNormalizedPoint(nx: Float, ny: Float, radiusNormalized: Float): Boolean {
        if (points.isEmpty()) return false
        var minX = Float.MAX_VALUE
        var maxX = -Float.MAX_VALUE
        var minY = Float.MAX_VALUE
        var maxY = -Float.MAX_VALUE
        for (p in points) {
            if (p.x < minX) minX = p.x
            if (p.x > maxX) maxX = p.x
            if (p.y < minY) minY = p.y
            if (p.y > maxY) maxY = p.y
        }
        val pad = radiusNormalized + baseWidthRatio
        if (nx < minX - pad || nx > maxX + pad || ny < minY - pad || ny > maxY + pad) {
            return false
        }
        for (i in points.indices) {
            val p = points[i]
            if (hypot((nx - p.x).toDouble(), (ny - p.y).toDouble()) <= pad) {
                return true
            }
            if (i > 0) {
                val prev = points[i - 1]
                if (distancePointToSegment(nx, ny, prev.x, prev.y, p.x, p.y) <= pad) {
                    return true
                }
            }
        }
        return false
    }

    private fun distancePointToSegment(
        px: Float, py: Float,
        x1: Float, y1: Float,
        x2: Float, y2: Float
    ): Float {
        val dx = x2 - x1
        val dy = y2 - y1
        if (dx == 0f && dy == 0f) return hypot((px - x1).toDouble(), (py - y1).toDouble()).toFloat()
        val t = (((px - x1) * dx + (py - y1) * dy) / (dx * dx + dy * dy)).coerceIn(0f, 1f)
        val projX = x1 + t * dx
        val projY = y1 + t * dy
        return hypot((px - projX).toDouble(), (py - projY).toDouble()).toFloat()
    }
}

/**
 * Segment pushed to the front buffer during active stylus movement.
 */
data class LiveSegment(
    val x0: Float,
    val y0: Float,
    val x1: Float,
    val y1: Float,
    val strokeWidthPx: Float,
    val colorInt: Int,
    val isHighlighter: Boolean,
    val isPredicted: Boolean = false
)

object PalettePresets {
    val penColors = listOf(
        Color.parseColor("#111827"), // Charcoal Ink
        Color.parseColor("#1D4ED8"), // Royal Blue
        Color.parseColor("#DC2626"), // Crimson Red
        Color.parseColor("#059669"), // Emerald Green
        Color.parseColor("#7C3AED")  // Violet
    )

    val highlighterColors = listOf(
        Color.parseColor("#FDE047"), // Classic Yellow
        Color.parseColor("#86EFAC"), // Mint Green
        Color.parseColor("#93C5FD"), // Sky Blue
        Color.parseColor("#F9A8D4"), // Soft Pink
        Color.parseColor("#FDBA74")  // Warm Orange
    )
}
