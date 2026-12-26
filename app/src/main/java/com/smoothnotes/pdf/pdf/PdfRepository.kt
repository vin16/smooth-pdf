package com.smoothnotes.pdf.pdf

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BlendMode
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.pdf.PdfDocument
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.Build
import android.os.ParcelFileDescriptor
import android.util.LruCache
import com.smoothnotes.pdf.model.DrawingTool
import com.smoothnotes.pdf.model.InkStroke
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Manages asynchronous PDF page rasterization with an LRU bitmap cache so the
 * 120Hz UI thread never stalls during writing or page switching, plus full
 * annotated PDF export via Android's native PdfDocument API.
 */
class PdfRepository(private val context: Context) {

    private var fileDescriptor: ParcelFileDescriptor? = null
    private var pdfRenderer: PdfRenderer? = null
    private val rendererMutex = Mutex()

    // Cache rendered high-DPI pages (up to 1/6th of app heap)
    private val maxCacheKb = (Runtime.getRuntime().maxMemory() / 1024L / 6L).toInt()
    private val pageCache = object : LruCache<Int, Bitmap>(maxCacheKb) {
        override fun sizeOf(key: Int, bitmap: Bitmap): Int = bitmap.byteCount / 1024
    }

    val pageCount: Int
        get() = pdfRenderer?.pageCount ?: 0

    suspend fun openPdf(uri: Uri): Int = withContext(Dispatchers.IO) {
        rendererMutex.withLock {
            closeInternal()
            val pfd = context.contentResolver.openFileDescriptor(uri, "r")
                ?: error("Unable to open PDF descriptor for $uri")
            fileDescriptor = pfd
            pdfRenderer = PdfRenderer(pfd)
            pdfRenderer?.pageCount ?: 0
        }
    }

    /**
     * Renders a PDF page at crisp tablet resolution (supersampled ~2x) off the main thread.
     */
    suspend fun renderPage(pageIndex: Int, targetWidthPx: Int = 1800): Bitmap? =
        withContext(Dispatchers.IO) {
            pageCache.get(pageIndex)?.let { return@withContext it }

            rendererMutex.withLock {
                val renderer = pdfRenderer ?: return@withContext null
                if (pageIndex !in 0 until renderer.pageCount) return@withContext null

                renderer.openPage(pageIndex).use { page ->
                    val aspect = page.height.toFloat() / page.width.toFloat().coerceAtLeast(1f)
                    val renderW = targetWidthPx.coerceIn(1000, 2400)
                    val renderH = (renderW * aspect).toInt().coerceAtLeast(1)

                    val bitmap = Bitmap.createBitmap(renderW, renderH, Bitmap.Config.ARGB_8888)
                    val canvas = Canvas(bitmap)
                    canvas.drawColor(Color.WHITE)
                    page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                    pageCache.put(pageIndex, bitmap)
                    bitmap
                }
            }
        }

    /**
     * Exports every PDF page combined with its handwritten strokes and highlights
     * to a new PDF file selected by the user.
     */
    suspend fun exportAnnotatedPdf(
        outputUri: Uri,
        annotationsByPage: Map<Int, List<InkStroke>>
    ): Boolean = withContext(Dispatchers.IO) {
        rendererMutex.withLock {
            val renderer = pdfRenderer ?: return@withContext false
            val outDoc = PdfDocument()

            try {
                for (index in 0 until renderer.pageCount) {
                    renderer.openPage(index).use { srcPage ->
                        val scale = 2 // 144 DPI crisp export
                        val outW = srcPage.width * scale
                        val outH = srcPage.height * scale

                        val pageBitmap = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888)
                        Canvas(pageBitmap).drawColor(Color.WHITE)
                        srcPage.render(
                            pageBitmap,
                            null,
                            null,
                            PdfRenderer.Page.RENDER_MODE_FOR_PRINT
                        )

                        val pageInfo = PdfDocument.PageInfo.Builder(srcPage.width, srcPage.height, index + 1).create()
                        val outPage = outDoc.startPage(pageInfo)
                        val canvas = outPage.canvas

                        // Draw original PDF page raster
                        canvas.save()
                        canvas.scale(1f / scale, 1f / scale)
                        canvas.drawBitmap(pageBitmap, 0f, 0f, null)
                        canvas.restore()
                        pageBitmap.recycle()

                        // Draw vector strokes cleanly on top in PDF point space
                        val strokes = annotationsByPage[index].orEmpty()
                        drawStrokesForPdfExport(
                            canvas,
                            strokes,
                            srcPage.width.toFloat(),
                            srcPage.height.toFloat()
                        )

                        outDoc.finishPage(outPage)
                    }
                }

                context.contentResolver.openOutputStream(outputUri)?.use { stream ->
                    outDoc.writeTo(stream)
                } ?: return@withContext false

                true
            } finally {
                outDoc.close()
            }
        }
    }

    private fun drawStrokesForPdfExport(
        canvas: Canvas,
        strokes: List<InkStroke>,
        pageW: Float,
        pageH: Float
    ) {
        val highlighterPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.SQUARE
            strokeJoin = Paint.Join.ROUND
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                blendMode = BlendMode.MULTIPLY
            }
        }
        val penPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }

        // Highlighters first, then ink
        val ordered = strokes.filter { it.tool == DrawingTool.HIGHLIGHTER } +
            strokes.filter { it.tool == DrawingTool.PEN }

        for (stroke in ordered) {
            val pts = stroke.points
            if (pts.isEmpty()) continue

            if (stroke.tool == DrawingTool.HIGHLIGHTER) {
                highlighterPaint.color = stroke.colorInt
                highlighterPaint.alpha = 115
                highlighterPaint.strokeWidth = (stroke.baseWidthRatio * pageW).coerceAtLeast(4f)
                val path = Path().apply {
                    moveTo(pts[0].x * pageW, pts[0].y * pageH)
                    for (i in 1 until pts.size) {
                        val prev = pts[i - 1]
                        val curr = pts[i]
                        quadTo(
                            prev.x * pageW, prev.y * pageH,
                            ((prev.x + curr.x) * 0.5f) * pageW,
                            ((prev.y + curr.y) * 0.5f) * pageH
                        )
                    }
                    lineTo(pts.last().x * pageW, pts.last().y * pageH)
                }
                canvas.drawPath(path, highlighterPaint)
            } else {
                penPaint.color = stroke.colorInt
                penPaint.alpha = 255
                val baseW = (stroke.baseWidthRatio * pageW).coerceAtLeast(1f)
                for (i in 1 until pts.size) {
                    val p0 = pts[i - 1]
                    val p1 = pts[i]
                    val factor = (0.55f + 0.9f * ((p0.pressure + p1.pressure) * 0.5f))
                        .coerceIn(0.45f, 1.55f)
                    penPaint.strokeWidth = baseW * factor
                    canvas.drawLine(
                        p0.x * pageW, p0.y * pageH,
                        p1.x * pageW, p1.y * pageH,
                        penPaint
                    )
                }
            }
        }
    }

    fun close() {
        closeInternal()
    }

    private fun closeInternal() {
        pageCache.evictAll()
        runCatching { pdfRenderer?.close() }
        runCatching { fileDescriptor?.close() }
        pdfRenderer = null
        fileDescriptor = null
    }
}
