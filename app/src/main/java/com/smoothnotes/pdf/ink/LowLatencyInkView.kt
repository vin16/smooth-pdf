package com.smoothnotes.pdf.ink

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.BlendMode
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.os.Build
import android.view.MotionEvent
import android.view.SurfaceHolder
import android.view.SurfaceView
import androidx.graphics.lowlatency.CanvasFrontBufferedRenderer
import androidx.input.motionprediction.MotionEventPredictor
import com.smoothnotes.pdf.display.RefreshRateManager
import com.smoothnotes.pdf.model.DrawingTool
import com.smoothnotes.pdf.model.InkStroke
import com.smoothnotes.pdf.model.LiveSegment
import com.smoothnotes.pdf.model.StrokePoint
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.math.abs

/**
 * Hardware-tuned low-latency drawing SurfaceView designed to eliminate the "sluggish 60Hz feel"
 * on 120Hz Android tablets:
 *
 * 1. Uses CanvasFrontBufferedRenderer to draw active ink directly to the front display buffer,
 *    bypassing Android's multi-frame SurfaceFlinger latency.
 * 2. Calls requestUnbufferedDispatch() to pull raw high-rate stylus samples without VSync batching.
 * 3. Consumes all MotionEvent historical samples (historySize) for butter-smooth curves.
 * 4. Uses Jetpack MotionEventPredictor to project the stroke 1-2 frames ahead of the pen tip.
 * 5. Explicitly sets Surface.setFrameRate() to the tablet's max Hz.
 * 6. Supports stylus-only palm rejection, stylus eraser button/tail, and MULTIPLY highlighters.
 */
class LowLatencyInkView(context: Context) : SurfaceView(context) {

    var activeTool: DrawingTool = DrawingTool.PEN
    var activeColor: Int = Color.parseColor("#111827")
    var activePenWidthRatio: Float = 0.0032f
    var activeHighlighterWidthRatio: Float = 0.022f
    var stylusOnlyPalmRejection: Boolean = false
    var targetRefreshRateHz: Float = 120f

    var onStrokeCommitted: ((InkStroke) -> Unit)? = null
    var onStrokeErased: ((Long) -> Unit)? = null

    // Committed dry strokes for the current PDF page (thread-safe for front/multi-buffer render thread)
    private val committedStrokes = CopyOnWriteArrayList<InkStroke>()
    private var lastSyncedStrokes: List<InkStroke> = emptyList()

    // Active wet stroke points in normalized page coordinates
    private val activePoints = mutableListOf<StrokePoint>()
    private var lastX = 0f
    private var lastY = 0f
    private var isActivelyDrawing = false
    private var activePointerId = MotionEvent.INVALID_POINTER_ID

    private var frontBufferedRenderer: CanvasFrontBufferedRenderer<LiveSegment>? = null
    private var motionPredictor: MotionEventPredictor? = null

    private val penPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }

    private val highlighterPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.SQUARE
        strokeJoin = Paint.Join.ROUND
        alpha = 115
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            blendMode = BlendMode.MULTIPLY
        }
    }

    private val reusablePath = Path()

    private val rendererCallback = object : CanvasFrontBufferedRenderer.Callback<LiveSegment> {

        override fun onDrawFrontBufferedLayer(
            canvas: Canvas,
            bufferWidth: Int,
            bufferHeight: Int,
            param: LiveSegment
        ) {
            val paint = if (param.isHighlighter) {
                highlighterPaint.apply {
                    color = param.colorInt
                    alpha = 115
                    strokeWidth = param.strokeWidthPx
                }
            } else {
                penPaint.apply {
                    color = param.colorInt
                    alpha = if (param.isPredicted) 220 else 255
                    strokeWidth = param.strokeWidthPx
                }
            }
            canvas.drawLine(param.x0, param.y0, param.x1, param.y1, paint)
        }

        override fun onDrawMultiBufferedLayer(
            canvas: Canvas,
            bufferWidth: Int,
            bufferHeight: Int,
            params: Collection<LiveSegment>
        ) {
            // Clear transparent overlay and redraw all finalized dry strokes cleanly
            canvas.drawColor(Color.TRANSPARENT, BlendMode.CLEAR)
            val w = bufferWidth.toFloat()
            val h = bufferHeight.toFloat()

            // Pass 1: Draw highlighters underneath pen ink so text & notes stay crisp
            for (stroke in committedStrokes) {
                if (stroke.tool == DrawingTool.HIGHLIGHTER) {
                    drawDryStroke(canvas, stroke, w, h)
                }
            }
            // Pass 2: Draw crisp pen ink on top
            for (stroke in committedStrokes) {
                if (stroke.tool == DrawingTool.PEN) {
                    drawDryStroke(canvas, stroke, w, h)
                }
            }
        }
    }

    init {
        setZOrderMediaOverlay(true)
        holder.setFormat(PixelFormat.TRANSLUCENT)
        holder.addCallback(object : SurfaceHolder.Callback {
            override fun surfaceCreated(holder: SurfaceHolder) {
                RefreshRateManager.applySurfaceFrameRate(holder.surface, targetRefreshRateHz)
            }

            override fun surfaceChanged(
                holder: SurfaceHolder,
                format: Int,
                width: Int,
                height: Int
            ) {
                RefreshRateManager.applySurfaceFrameRate(holder.surface, targetRefreshRateHz)
                redrawCommittedLayer()
            }

            override fun surfaceDestroyed(holder: SurfaceHolder) = Unit
        })
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        motionPredictor = MotionEventPredictor.newInstance(this)
        frontBufferedRenderer = CanvasFrontBufferedRenderer(this, rendererCallback)
        redrawCommittedLayer()
    }

    override fun onDetachedFromWindow() {
        frontBufferedRenderer?.release(true)
        frontBufferedRenderer = null
        motionPredictor = null
        super.onDetachedFromWindow()
    }

    /** Replaces current page strokes only when the list actually changed (avoids interrupting active strokes on HUD ticks) */
    fun setPageStrokes(strokes: List<InkStroke>) {
        if (strokes === lastSyncedStrokes || strokes == lastSyncedStrokes) return
        lastSyncedStrokes = strokes
        committedStrokes.clear()
        committedStrokes.addAll(strokes)
        if (!isActivelyDrawing) {
            redrawCommittedLayer()
        }
    }

    fun redrawCommittedLayer() {
        val renderer = frontBufferedRenderer ?: return
        if (renderer.isValid()) {
            // Force a clean multi-buffered redraw (e.g. on page change, undo/redo, or erase)
            renderer.renderMultiBufferedLayer(emptyList())
        }
    }

    private fun drawDryStroke(canvas: Canvas, stroke: InkStroke, width: Float, height: Float) {
        val pts = stroke.points
        if (pts.isEmpty()) return

        val paint = if (stroke.tool == DrawingTool.HIGHLIGHTER) {
            highlighterPaint.apply {
                color = stroke.colorInt
                alpha = 115
                strokeWidth = (stroke.baseWidthRatio * width).coerceAtLeast(8f)
            }
        } else {
            penPaint.apply {
                color = stroke.colorInt
                alpha = 255
                strokeWidth = (stroke.baseWidthRatio * width).coerceAtLeast(1.5f)
            }
        }

        if (pts.size == 1) {
            canvas.drawPoint(pts[0].x * width, pts[0].y * height, paint)
            return
        }

        if (stroke.tool == DrawingTool.HIGHLIGHTER) {
            reusablePath.reset()
            reusablePath.moveTo(pts[0].x * width, pts[0].y * height)
            for (i in 1 until pts.size) {
                val prev = pts[i - 1]
                val curr = pts[i]
                val midX = ((prev.x + curr.x) * 0.5f) * width
                val midY = ((prev.y + curr.y) * 0.5f) * height
                reusablePath.quadTo(prev.x * width, prev.y * height, midX, midY)
            }
            val last = pts.last()
            reusablePath.lineTo(last.x * width, last.y * height)
            canvas.drawPath(reusablePath, paint)
        } else {
            // Smooth variable-width pressure-sensitive ink using midpoint quadratic segments
            val basePx = (stroke.baseWidthRatio * width).coerceAtLeast(1.5f)
            for (i in 1 until pts.size) {
                val p0 = pts[i - 1]
                val p1 = pts[i]
                val pressureFactor = (0.55f + 0.9f * ((p0.pressure + p1.pressure) * 0.5f))
                    .coerceIn(0.45f, 1.55f)
                paint.strokeWidth = basePx * pressureFactor
                canvas.drawLine(
                    p0.x * width, p0.y * height,
                    p1.x * width, p1.y * height,
                    paint
                )
            }
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (width == 0 || height == 0) return false
        if (activeTool == DrawingTool.PAN_ZOOM) return false

        val actionIndex = event.actionIndex
        val toolType = event.getToolType(actionIndex)

        // Stylus-only palm rejection: ignore fingers so 2-finger pinch/zoom passes to parent
        if (stylusOnlyPalmRejection &&
            toolType != MotionEvent.TOOL_TYPE_STYLUS &&
            toolType != MotionEvent.TOOL_TYPE_ERASER
        ) {
            return false
        }

        // Support stylus tail eraser or side-button eraser seamlessly
        val effectiveTool = when {
            toolType == MotionEvent.TOOL_TYPE_ERASER -> DrawingTool.STROKE_ERASER
            (event.buttonState and MotionEvent.BUTTON_STYLUS_PRIMARY) != 0 -> DrawingTool.STROKE_ERASER
            else -> activeTool
        }

        motionPredictor?.record(event)

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                // Critical for 120Hz feel: bypass Android's VSync input batching
                requestUnbufferedDispatch(event)
                parent?.requestDisallowInterceptTouchEvent(true)

                activePointerId = event.getPointerId(0)
                val x = event.x
                val y = event.y

                if (effectiveTool == DrawingTool.STROKE_ERASER) {
                    eraseAt(x, y)
                    return true
                }

                isActivelyDrawing = true
                activePoints.clear()
                lastX = x
                lastY = y
                activePoints.add(
                    StrokePoint(
                        x = x / width,
                        y = y / height,
                        pressure = normalizePressure(event.pressure, toolType),
                        timestampMs = event.eventTime
                    )
                )
                renderFrontSegment(x, y, x + 0.1f, y + 0.1f, event.pressure, toolType, effectiveTool)
                return true
            }

            MotionEvent.ACTION_MOVE -> {
                val pointerIdx = event.findPointerIndex(activePointerId)
                if (pointerIdx == -1) return false

                if (effectiveTool == DrawingTool.STROKE_ERASER) {
                    for (h in 0 until event.historySize) {
                        eraseAt(event.getHistoricalX(pointerIdx, h), event.getHistoricalY(pointerIdx, h))
                    }
                    eraseAt(event.getX(pointerIdx), event.getY(pointerIdx))
                    return true
                }

                if (!isActivelyDrawing) return false

                // 1. Drain all high-frequency historical stylus samples captured between frames
                for (h in 0 until event.historySize) {
                    val hx = event.getHistoricalX(pointerIdx, h)
                    val hy = event.getHistoricalY(pointerIdx, h)
                    val hp = event.getHistoricalPressure(pointerIdx, h)
                    val ht = event.getHistoricalEventTime(h)
                    appendAndDrawSegment(hx, hy, hp, ht, toolType, effectiveTool)
                }

                // 2. Process the current real sample
                val cx = event.getX(pointerIdx)
                val cy = event.getY(pointerIdx)
                val cp = event.getPressure(pointerIdx)
                appendAndDrawSegment(cx, cy, cp, event.eventTime, toolType, effectiveTool)

                // 3. Draw predicted point 1 frame ahead for Pen to cancel display scanout lag
                // (Skip prediction for translucent highlighter to prevent alpha overdraw blotches)
                val predicted = if (effectiveTool == DrawingTool.PEN) motionPredictor?.predict() else null
                if (predicted != null) {
                    try {
                        val px = predicted.x
                        val py = predicted.y
                        // Clamp wild jumps on sharp corners
                        if (abs(px - lastX) < 48f && abs(py - lastY) < 48f) {
                            renderFrontSegment(
                                lastX, lastY, px, py,
                                cp, toolType, effectiveTool,
                                isPredicted = true
                            )
                        }
                    } finally {
                        predicted.recycle()
                    }
                }
                return true
            }

            MotionEvent.ACTION_UP -> {
                parent?.requestDisallowInterceptTouchEvent(false)
                val isHardwarePalmCancel =
                    Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                        (event.flags and MotionEvent.FLAG_CANCELED) != 0

                if (isHardwarePalmCancel) {
                    cancelActiveStroke()
                    return true
                }

                if (isActivelyDrawing && activePoints.isNotEmpty()) {
                    val widthRatio = if (effectiveTool == DrawingTool.HIGHLIGHTER) {
                        activeHighlighterWidthRatio
                    } else {
                        activePenWidthRatio
                    }
                    val stroke = InkStroke(
                        id = System.nanoTime(),
                        tool = effectiveTool,
                        colorInt = activeColor,
                        baseWidthRatio = widthRatio,
                        points = activePoints.toList()
                    )
                    committedStrokes.add(stroke)
                    onStrokeCommitted?.invoke(stroke)
                    frontBufferedRenderer?.commit()
                }
                isActivelyDrawing = false
                activePoints.clear()
                activePointerId = MotionEvent.INVALID_POINTER_ID
                return true
            }

            MotionEvent.ACTION_CANCEL -> {
                parent?.requestDisallowInterceptTouchEvent(false)
                cancelActiveStroke()
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    private fun cancelActiveStroke() {
        isActivelyDrawing = false
        activePoints.clear()
        activePointerId = MotionEvent.INVALID_POINTER_ID
        frontBufferedRenderer?.cancel()
    }

    private fun appendAndDrawSegment(
        x: Float,
        y: Float,
        rawPressure: Float,
        timestampMs: Long,
        toolType: Int,
        tool: DrawingTool
    ) {
        if (abs(x - lastX) < 0.75f && abs(y - lastY) < 0.75f) return
        val normPressure = normalizePressure(rawPressure, toolType)
        activePoints.add(
            StrokePoint(
                x = x / width,
                y = y / height,
                pressure = normPressure,
                timestampMs = timestampMs
            )
        )
        renderFrontSegment(lastX, lastY, x, y, rawPressure, toolType, tool, isPredicted = false)
        lastX = x
        lastY = y
    }

    private fun renderFrontSegment(
        x0: Float,
        y0: Float,
        x1: Float,
        y1: Float,
        rawPressure: Float,
        toolType: Int,
        tool: DrawingTool,
        isPredicted: Boolean = false
    ) {
        val renderer = frontBufferedRenderer ?: return
        if (!renderer.isValid()) return

        val isHighlighter = tool == DrawingTool.HIGHLIGHTER
        val basePx = if (isHighlighter) {
            (activeHighlighterWidthRatio * width).coerceAtLeast(8f)
        } else {
            val p = normalizePressure(rawPressure, toolType)
            val factor = (0.55f + 0.9f * p).coerceIn(0.45f, 1.55f)
            (activePenWidthRatio * width * factor).coerceAtLeast(1.5f)
        }

        renderer.renderFrontBufferedLayer(
            LiveSegment(
                x0 = x0,
                y0 = y0,
                x1 = x1,
                y1 = y1,
                strokeWidthPx = basePx,
                colorInt = activeColor,
                isHighlighter = isHighlighter,
                isPredicted = isPredicted
            )
        )
    }

    private fun eraseAt(px: Float, py: Float) {
        val nx = px / width
        val ny = py / height
        val hitRadius = 0.018f

        val hitStroke = committedStrokes.lastOrNull { it.hitsNormalizedPoint(nx, ny, hitRadius) }
        if (hitStroke != null) {
            committedStrokes.remove(hitStroke)
            onStrokeErased?.invoke(hitStroke.id)
            redrawCommittedLayer()
        }
    }

    private fun normalizePressure(pressure: Float, toolType: Int): Float {
        // Finger touch often reports constant 1.0 or 0.0; stylus reports calibrated [0..1]
        return if (toolType == MotionEvent.TOOL_TYPE_STYLUS) {
            pressure.coerceIn(0.1f, 1.0f)
        } else {
            0.55f
        }
    }
}
