package org.fossify.gallery.views

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PathMeasure
import android.graphics.PointF
import android.graphics.RectF
import android.graphics.Shader
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

class XiaomiMarkupCanvas @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    enum class Mode {
        DOODLE,
        MOSAIC,
        ERASER,
        SHAPE_LINE,
        SHAPE_ARROW,
        SHAPE_RECT,
        SHAPE_CIRCLE,
        TEXT
    }

    enum class MosaicStyle {
        PIXEL_LARGE,
        PIXEL_FINE,
        BLUR
    }

    var currentMode: Mode = Mode.DOODLE
        set(value) {
            field = value
            if (value == Mode.DOODLE || value == Mode.MOSAIC || value == Mode.ERASER) {
                selectedElement = null
            }
            invalidate()
        }

    var currentMosaicStyle: MosaicStyle = MosaicStyle.PIXEL_LARGE
        set(value) {
            field = value
            updatePixelatedBitmap()
            invalidate()
        }

    var currentColor: Int = 0xFFFFCE16.toInt()
        set(value) {
            field = value
            // Live-update selected element's color if one is selected
            when (val sel = selectedElement) {
                is MarkupElement.Arrow -> sel.color = value
                is MarkupElement.Line -> sel.color = value
                is MarkupElement.Rect -> sel.color = value
                is MarkupElement.Circle -> sel.color = value
                is MarkupElement.TextItem -> sel.color = value
                else -> {}
            }
            invalidate()
        }

    var strokeWidthPx: Float = 14f
        set(value) {
            field = value.coerceIn(4f, 60f)
            // Live-update selected shape's stroke width if one is selected
            when (val sel = selectedElement) {
                is MarkupElement.Arrow -> sel.width = field
                is MarkupElement.Line -> sel.width = field
                is MarkupElement.Rect -> sel.width = field
                is MarkupElement.Circle -> sel.width = field
                else -> {}
            }
            invalidate()
        }

    var currentText: String = "Enter text"

    var baseBitmap: Bitmap? = null
        set(value) {
            field = value
            updatePixelatedBitmap()
            invalidate()
        }

    var onHistoryChanged: ((canUndo: Boolean, canRedo: Boolean) -> Unit)? = null
    var onInteractionStarted: (() -> Unit)? = null
    var onEditTextRequested: ((MarkupElement.TextItem) -> Unit)? = null
    var onSelectionChanged: ((MarkupElement?) -> Unit)? = null

    sealed class MarkupElement {
        data class Doodle(val path: Path, val color: Int, val width: Float) : MarkupElement()
        data class Mosaic(val path: Path, val width: Float) : MarkupElement()
        data class Line(val start: PointF, val end: PointF, var color: Int, var width: Float) : MarkupElement()
        data class Arrow(val start: PointF, val end: PointF, var color: Int, var width: Float) : MarkupElement()
        data class Rect(val rect: RectF, var color: Int, var width: Float) : MarkupElement()
        data class Circle(val rect: RectF, var color: Int, var width: Float) : MarkupElement()
        data class TextItem(var text: String, var x: Float, var y: Float, var color: Int, var size: Float) : MarkupElement()
    }

    private sealed class HistoryAction {
        data class Added(val element: MarkupElement) : HistoryAction()
        data class Deleted(val element: MarkupElement, val index: Int) : HistoryAction()
    }

    private val elements = mutableListOf<MarkupElement>()
    private val undoActions = mutableListOf<HistoryAction>()
    private val redoActions = mutableListOf<HistoryAction>()

    var selectedElement: MarkupElement? = null
        private set(value) {
            if (field !== value) {
                field = value
                onSelectionChanged?.invoke(value)
            }
        }

    // Paints
    private val drawPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }

    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        textAlign = Paint.Align.CENTER
        isFakeBoldText = true
    }

    private val mosaicPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }

    private val selectionBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        style = Paint.Style.STROKE
        strokeWidth = 3f
        pathEffect = DashPathEffect(floatArrayOf(12f, 8f), 0f)
    }

    private val handleBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        style = Paint.Style.FILL
        setShadowLayer(6f, 0f, 2f, 0x66000000)
    }

    private val deleteBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFE53935.toInt()
        style = Paint.Style.FILL
        setShadowLayer(6f, 0f, 2f, 0x66000000)
    }

    private val handleIconPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.BLACK
        style = Paint.Style.STROKE
        strokeWidth = 3.5f
        strokeCap = Paint.Cap.ROUND
    }

    private val deleteIconPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        style = Paint.Style.STROKE
        strokeWidth = 3.8f
        strokeCap = Paint.Cap.ROUND
    }

    private var pixelatedBitmap: Bitmap? = null
    private var mosaicShader: BitmapShader? = null
    private val shaderMatrix = Matrix()

    // Touch / Manipulation state
    private enum class DragMode {
        NONE,
        DRAWING,
        MOVE_OBJECT,
        RESIZE_BOTTOM_RIGHT,
        MOVE_START_ENDPOINT,
        MOVE_END_ENDPOINT,
        PAN_ZOOM
    }

    private var dragMode = DragMode.NONE
    private var currentPath = Path()
    private var startPoint = PointF()
    private var lastTouch = PointF()
    private var currentPoint = PointF()
    private var hasDraggedEnough = false
    private val density = resources.displayMetrics.density
    private val handleRadius = 14f * density
    private val hitPadding = 20f * density

    // Pinch-to-Zoom & 2-Finger Pan state
    private var zoomScale = 1f
    private var panX = 0f
    private var panY = 0f
    private var prevMidX = 0f
    private var prevMidY = 0f

    private val scaleDetector = ScaleGestureDetector(context, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScale(detector: ScaleGestureDetector): Boolean {
            val oldScale = zoomScale
            val newScale = (zoomScale * detector.scaleFactor).coerceIn(1f, 6f)
            val factor = newScale / oldScale
            val fx = detector.focusX
            val fy = detector.focusY
            panX = fx - (fx - panX) * factor
            panY = fy - (fy - panY) * factor
            zoomScale = newScale
            clampPan()
            invalidate()
            return true
        }
    })

    private fun clampPan() {
        if (zoomScale <= 1.01f) {
            zoomScale = 1f
            panX = 0f
            panY = 0f
            return
        }
        val maxPanX = 0f
        val minPanX = width * (1f - zoomScale)
        val maxPanY = 0f
        val minPanY = height * (1f - zoomScale)
        panX = panX.coerceIn(minPanX, maxPanX)
        panY = panY.coerceIn(minPanY, maxPanY)
    }

    private fun toCanvasX(screenX: Float): Float = (screenX - panX) / zoomScale
    private fun toCanvasY(screenY: Float): Float = (screenY - panY) / zoomScale

    fun resetZoom() {
        zoomScale = 1f
        panX = 0f
        panY = 0f
        invalidate()
    }

    private fun updatePixelatedBitmap() {
        val src = baseBitmap ?: return
        if (src.isRecycled) return

        val scaleFactor = when (currentMosaicStyle) {
            MosaicStyle.PIXEL_LARGE -> 28
            MosaicStyle.PIXEL_FINE -> 12
            MosaicStyle.BLUR -> 18
        }
        val filter = currentMosaicStyle == MosaicStyle.BLUR
        val smallW = (src.width / scaleFactor).coerceAtLeast(1)
        val smallH = (src.height / scaleFactor).coerceAtLeast(1)

        val smallBmp = Bitmap.createScaledBitmap(src, smallW, smallH, filter)
        val pixelated = Bitmap.createScaledBitmap(smallBmp, src.width, src.height, filter)
        smallBmp.recycle()

        pixelatedBitmap?.recycle()
        pixelatedBitmap = pixelated

        mosaicShader = BitmapShader(pixelated, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
        mosaicPaint.shader = mosaicShader
    }

    fun canUndo(): Boolean = undoActions.isNotEmpty()
    fun canRedo(): Boolean = redoActions.isNotEmpty()

    fun undo() {
        if (undoActions.isEmpty()) return
        val action = undoActions.removeAt(undoActions.size - 1)
        when (action) {
            is HistoryAction.Added -> {
                elements.remove(action.element)
                if (selectedElement === action.element) selectedElement = null
            }
            is HistoryAction.Deleted -> {
                val idx = action.index.coerceIn(0, elements.size)
                elements.add(idx, action.element)
                selectedElement = action.element
            }
        }
        redoActions.add(action)
        notifyHistory()
        invalidate()
    }

    fun redo() {
        if (redoActions.isEmpty()) return
        val action = redoActions.removeAt(redoActions.size - 1)
        when (action) {
            is HistoryAction.Added -> {
                elements.add(action.element)
                selectedElement = if (isSelectable(action.element)) action.element else null
            }
            is HistoryAction.Deleted -> {
                elements.remove(action.element)
                if (selectedElement === action.element) selectedElement = null
            }
        }
        undoActions.add(action)
        notifyHistory()
        invalidate()
    }

    fun addText(text: String, x: Float, y: Float) {
        if (text.isBlank()) return
        val item = MarkupElement.TextItem(text, x, y, currentColor, 26f * density)
        addElement(item, selectAfter = true)
    }

    fun addTextCenter(text: String) {
        if (text.isBlank()) return
        val bounds = calculateBitmapBounds()
        val cx = if (bounds.width() > 0f) bounds.centerX() else width / 2f
        val cy = if (bounds.height() > 0f) bounds.centerY() else height / 2f
        addText(text, cx, cy)
    }

    fun updateTextElement(item: MarkupElement.TextItem, newText: String) {
        if (newText.isBlank()) {
            deleteElement(item)
            return
        }
        item.text = newText
        invalidate()
    }

    fun unselectAll() {
        if (selectedElement != null) {
            selectedElement = null
            postInvalidate()
        }
    }

    private fun isSelectable(elem: MarkupElement): Boolean {
        return elem is MarkupElement.Rect ||
            elem is MarkupElement.Circle ||
            elem is MarkupElement.Arrow ||
            elem is MarkupElement.Line ||
            elem is MarkupElement.TextItem
    }

    private fun addElement(elem: MarkupElement, selectAfter: Boolean) {
        elements.add(elem)
        undoActions.add(HistoryAction.Added(elem))
        redoActions.clear()
        if (selectAfter) {
            selectedElement = elem
        }
        notifyHistory()
        invalidate()
    }

    private fun deleteElement(elem: MarkupElement) {
        val idx = elements.indexOf(elem)
        if (idx >= 0) {
            elements.removeAt(idx)
            undoActions.add(HistoryAction.Deleted(elem, idx))
            redoActions.clear()
            if (selectedElement === elem) selectedElement = null
            notifyHistory()
            invalidate()
        }
    }

    private fun notifyHistory() {
        onHistoryChanged?.invoke(canUndo(), canRedo())
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val bmp = baseBitmap ?: return
        if (bmp.isRecycled) return

        canvas.save()
        canvas.translate(panX, panY)
        canvas.scale(zoomScale, zoomScale)

        val destRect = calculateBitmapBounds()
        canvas.drawBitmap(bmp, null, destRect, null)

        // Align mosaic shader to destRect
        mosaicShader?.let { shader ->
            shaderMatrix.reset()
            shaderMatrix.setScale(destRect.width() / bmp.width.toFloat(), destRect.height() / bmp.height.toFloat())
            shaderMatrix.postTranslate(destRect.left, destRect.top)
            shader.setLocalMatrix(shaderMatrix)
        }

        // Draw existing elements
        for (elem in elements) {
            renderElement(canvas, elem)
        }

        // Draw in-progress element
        if (dragMode == DragMode.DRAWING && hasDraggedEnough) {
            val activeStroke = strokeWidthPx / zoomScale
            when (currentMode) {
                Mode.DOODLE -> {
                    drawPaint.color = currentColor
                    drawPaint.strokeWidth = activeStroke
                    canvas.drawPath(currentPath, drawPaint)
                }
                Mode.MOSAIC -> {
                    mosaicPaint.strokeWidth = activeStroke * 1.8f
                    canvas.drawPath(currentPath, mosaicPaint)
                }
                Mode.SHAPE_LINE -> {
                    drawPaint.color = currentColor
                    drawPaint.strokeWidth = activeStroke
                    canvas.drawLine(startPoint.x, startPoint.y, currentPoint.x, currentPoint.y, drawPaint)
                }
                Mode.SHAPE_ARROW -> {
                    drawArrow(canvas, startPoint.x, startPoint.y, currentPoint.x, currentPoint.y, currentColor, activeStroke)
                }
                Mode.SHAPE_RECT -> {
                    drawPaint.color = currentColor
                    drawPaint.strokeWidth = activeStroke
                    canvas.drawRoundRect(orderedRect(startPoint, currentPoint), 8f, 8f, drawPaint)
                }
                Mode.SHAPE_CIRCLE -> {
                    drawPaint.color = currentColor
                    drawPaint.strokeWidth = activeStroke
                    canvas.drawOval(orderedRect(startPoint, currentPoint), drawPaint)
                }
                else -> {}
            }
        }

        // Draw selection box & handles on top
        selectedElement?.let { drawSelectionHandles(canvas, it) }

        canvas.restore()
    }

    private fun orderedRect(p1: PointF, p2: PointF): RectF {
        return RectF(min(p1.x, p2.x), min(p1.y, p2.y), max(p1.x, p2.x), max(p1.y, p2.y))
    }

    private fun renderElement(canvas: Canvas, elem: MarkupElement) {
        when (elem) {
            is MarkupElement.Doodle -> {
                drawPaint.color = elem.color
                drawPaint.strokeWidth = elem.width
                canvas.drawPath(elem.path, drawPaint)
            }
            is MarkupElement.Mosaic -> {
                mosaicPaint.strokeWidth = elem.width
                canvas.drawPath(elem.path, mosaicPaint)
            }
            is MarkupElement.Line -> {
                drawPaint.color = elem.color
                drawPaint.strokeWidth = elem.width
                canvas.drawLine(elem.start.x, elem.start.y, elem.end.x, elem.end.y, drawPaint)
            }
            is MarkupElement.Arrow -> {
                drawArrow(canvas, elem.start.x, elem.start.y, elem.end.x, elem.end.y, elem.color, elem.width)
            }
            is MarkupElement.Rect -> {
                drawPaint.color = elem.color
                drawPaint.strokeWidth = elem.width
                canvas.drawRoundRect(elem.rect, 8f, 8f, drawPaint)
            }
            is MarkupElement.Circle -> {
                drawPaint.color = elem.color
                drawPaint.strokeWidth = elem.width
                canvas.drawOval(elem.rect, drawPaint)
            }
            is MarkupElement.TextItem -> {
                textPaint.color = elem.color
                textPaint.textSize = elem.size
                canvas.drawText(elem.text, elem.x, elem.y, textPaint)
            }
        }
    }

    private fun getSelectionBox(elem: MarkupElement): RectF? {
        val pad = 12f * density
        return when (elem) {
            is MarkupElement.Rect -> RectF(elem.rect.left - pad, elem.rect.top - pad, elem.rect.right + pad, elem.rect.bottom + pad)
            is MarkupElement.Circle -> RectF(elem.rect.left - pad, elem.rect.top - pad, elem.rect.right + pad, elem.rect.bottom + pad)
            is MarkupElement.TextItem -> {
                textPaint.textSize = elem.size
                val w = textPaint.measureText(elem.text).coerceAtLeast(48f)
                val fm = textPaint.fontMetrics
                RectF(
                    elem.x - w / 2f - pad,
                    elem.y + fm.ascent - pad,
                    elem.x + w / 2f + pad,
                    elem.y + fm.descent + pad
                )
            }
            else -> null
        }
    }

    private fun drawSelectionHandles(canvas: Canvas, elem: MarkupElement) {
        if (elem is MarkupElement.Arrow || elem is MarkupElement.Line) {
            val s = if (elem is MarkupElement.Arrow) elem.start else (elem as MarkupElement.Line).start
            val e = if (elem is MarkupElement.Arrow) elem.end else (elem as MarkupElement.Line).end

            // Endpoint handles
            canvas.drawCircle(s.x, s.y, handleRadius * 0.7f, handleBgPaint)
            canvas.drawCircle(e.x, e.y, handleRadius * 0.7f, handleBgPaint)

            // Delete badge offset above midpoint
            val mx = (s.x + e.x) / 2f
            val my = min(s.y, e.y) - handleRadius * 1.6f
            drawDeleteBadge(canvas, mx, my.coerceAtLeast(handleRadius + 8f))
            return
        }

        val box = getSelectionBox(elem) ?: return
        canvas.drawRoundRect(box, 10f, 10f, selectionBorderPaint)

        // Top-right: Delete (X)
        drawDeleteBadge(canvas, box.right, box.top)

        // Bottom-right: Resize (<->)
        canvas.drawCircle(box.right, box.bottom, handleRadius * 0.85f, handleBgPaint)
        val r = 4.5f * density
        canvas.drawLine(box.right - r, box.bottom - r, box.right + r, box.bottom + r, handleIconPaint)
        canvas.drawLine(box.right + r * 0.2f, box.bottom + r, box.right + r, box.bottom + r, handleIconPaint)
        canvas.drawLine(box.right + r, box.bottom + r * 0.2f, box.right + r, box.bottom + r, handleIconPaint)

        // Top-left for TextItem: Edit (pencil)
        if (elem is MarkupElement.TextItem) {
            canvas.drawCircle(box.left, box.top, handleRadius * 0.85f, handleBgPaint)
            val er = 4.5f * density
            canvas.drawLine(box.left - er, box.top + er, box.left + er, box.top - er, handleIconPaint)
        }
    }

    private fun drawDeleteBadge(canvas: Canvas, cx: Float, cy: Float) {
        canvas.drawCircle(cx, cy, handleRadius * 0.85f, deleteBgPaint)
        val cr = 4.5f * density
        canvas.drawLine(cx - cr, cy - cr, cx + cr, cy + cr, deleteIconPaint)
        canvas.drawLine(cx + cr, cy - cr, cx - cr, cy + cr, deleteIconPaint)
    }

    private fun drawArrow(canvas: Canvas, x1: Float, y1: Float, x2: Float, y2: Float, color: Int, width: Float) {
        drawPaint.color = color
        drawPaint.strokeWidth = width
        canvas.drawLine(x1, y1, x2, y2, drawPaint)

        val angle = atan2((y2 - y1).toDouble(), (x2 - x1).toDouble())
        val arrowHeadLen = (width * 3.2f).coerceAtLeast(22f)
        val arrowAngle = Math.toRadians(30.0)

        val x3 = (x2 - arrowHeadLen * cos(angle - arrowAngle)).toFloat()
        val y3 = (y2 - arrowHeadLen * sin(angle - arrowAngle)).toFloat()
        val x4 = (x2 - arrowHeadLen * cos(angle + arrowAngle)).toFloat()
        val y4 = (y2 - arrowHeadLen * sin(angle + arrowAngle)).toFloat()

        canvas.drawLine(x2, y2, x3, y3, drawPaint)
        canvas.drawLine(x2, y2, x4, y4, drawPaint)
    }

    private fun calculateBitmapBounds(): RectF {
        val bmp = baseBitmap ?: return RectF(0f, 0f, width.toFloat(), height.toFloat())
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0 || h <= 0) return RectF()

        val scale = min(w / bmp.width, h / bmp.height)
        val bw = bmp.width * scale
        val bh = bmp.height * scale
        val l = (w - bw) / 2f
        val t = (h - bh) / 2f
        return RectF(l, t, l + bw, t + bh)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        scaleDetector.onTouchEvent(event)

        if (event.pointerCount >= 2) {
            val midX = (event.getX(0) + event.getX(1)) / 2f
            val midY = (event.getY(0) + event.getY(1)) / 2f

            if (event.actionMasked == MotionEvent.ACTION_POINTER_DOWN || dragMode != DragMode.PAN_ZOOM) {
                dragMode = DragMode.PAN_ZOOM
                hasDraggedEnough = false
                currentPath.reset()
                prevMidX = midX
                prevMidY = midY
            } else if (event.actionMasked == MotionEvent.ACTION_MOVE && !scaleDetector.isInProgress) {
                panX += midX - prevMidX
                panY += midY - prevMidY
                prevMidX = midX
                prevMidY = midY
                clampPan()
            } else {
                prevMidX = midX
                prevMidY = midY
            }
            invalidate()
            return true
        }

        val x = toCanvasX(event.x)
        val y = toCanvasY(event.y)
        val scaledHit = hitPadding / zoomScale

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                onInteractionStarted?.invoke()
                parent?.requestDisallowInterceptTouchEvent(true)
                startPoint.set(x, y)
                lastTouch.set(x, y)
                currentPoint.set(x, y)
                hasDraggedEnough = false

                // 1. Check handles of currently selected element first
                selectedElement?.let { sel ->
                    if (sel is MarkupElement.Arrow || sel is MarkupElement.Line) {
                        val s = if (sel is MarkupElement.Arrow) sel.start else (sel as MarkupElement.Line).start
                        val e = if (sel is MarkupElement.Arrow) sel.end else (sel as MarkupElement.Line).end
                        val mx = (s.x + e.x) / 2f
                        val my = (min(s.y, e.y) - handleRadius * 1.6f).coerceAtLeast(handleRadius + 8f)

                        if (hypot(x - mx, y - my) <= scaledHit) {
                            deleteElement(sel)
                            dragMode = DragMode.NONE
                            return true
                        }
                        if (hypot(x - s.x, y - s.y) <= scaledHit) {
                            dragMode = DragMode.MOVE_START_ENDPOINT
                            return true
                        }
                        if (hypot(x - e.x, y - e.y) <= scaledHit) {
                            dragMode = DragMode.MOVE_END_ENDPOINT
                            return true
                        }
                        if (PointF(x, y).distToSegment(s, e) <= scaledHit) {
                            dragMode = DragMode.MOVE_OBJECT
                            return true
                        }
                    } else {
                        val box = getSelectionBox(sel)
                        if (box != null) {
                            // Top-right Delete
                            if (hypot(x - box.right, y - box.top) <= scaledHit) {
                                deleteElement(sel)
                                dragMode = DragMode.NONE
                                return true
                            }
                            // Bottom-right Resize
                            if (hypot(x - box.right, y - box.bottom) <= scaledHit) {
                                dragMode = DragMode.RESIZE_BOTTOM_RIGHT
                                return true
                            }
                            // Top-left Edit for TextItem
                            if (sel is MarkupElement.TextItem && hypot(x - box.left, y - box.top) <= scaledHit) {
                                onEditTextRequested?.invoke(sel)
                                dragMode = DragMode.NONE
                                return true
                            }
                            // Inside Box -> Move
                            if (box.contains(x, y)) {
                                dragMode = DragMode.MOVE_OBJECT
                                return true
                            }
                        }
                    }
                }

                // 2. If in Eraser mode, erase directly
                if (currentMode == Mode.ERASER) {
                    dragMode = DragMode.DRAWING
                    eraseNearPoint(x, y)
                    invalidate()
                    return true
                }

                // 3. Check if tapping on any existing selectable object (when not in Doodle/Mosaic)
                if (currentMode != Mode.DOODLE && currentMode != Mode.MOSAIC) {
                    val hit = findHitObject(x, y)
                    if (hit != null) {
                        selectedElement = hit
                        dragMode = DragMode.MOVE_OBJECT
                        invalidate()
                        return true
                    } else if (selectedElement != null) {
                        // Tapped outside -> Unselect!
                        selectedElement = null
                        dragMode = DragMode.NONE
                        invalidate()
                        return true
                    }
                }

                // 4. In Text mode, tapping empty canvas opens/places text
                if (currentMode == Mode.TEXT) {
                    onEditTextRequested?.invoke(
                        MarkupElement.TextItem("", x, y, currentColor, 26f * density)
                    )
                    dragMode = DragMode.NONE
                    return true
                }

                // 5. Start drawing new Doodle / Mosaic / Shape
                dragMode = DragMode.DRAWING
                currentPath.reset()
                currentPath.moveTo(x, y)
                invalidate()
                return true
            }

            MotionEvent.ACTION_MOVE -> {
                if (dragMode == DragMode.PAN_ZOOM) return true

                val dx = x - lastTouch.x
                val dy = y - lastTouch.y
                lastTouch.set(x, y)
                currentPoint.set(x, y)

                if (hypot(x - startPoint.x, y - startPoint.y) > 8f / zoomScale) {
                    hasDraggedEnough = true
                }

                when (dragMode) {
                    DragMode.MOVE_OBJECT -> {
                        when (val sel = selectedElement) {
                            is MarkupElement.Rect -> sel.rect.offset(dx, dy)
                            is MarkupElement.Circle -> sel.rect.offset(dx, dy)
                            is MarkupElement.TextItem -> {
                                sel.x += dx
                                sel.y += dy
                            }
                            is MarkupElement.Arrow -> {
                                sel.start.offset(dx, dy)
                                sel.end.offset(dx, dy)
                            }
                            is MarkupElement.Line -> {
                                sel.start.offset(dx, dy)
                                sel.end.offset(dx, dy)
                            }
                            else -> {}
                        }
                        invalidate()
                        return true
                    }

                    DragMode.RESIZE_BOTTOM_RIGHT -> {
                        when (val sel = selectedElement) {
                            is MarkupElement.Rect -> {
                                sel.rect.right = max(sel.rect.left + 32f, sel.rect.right + dx)
                                sel.rect.bottom = max(sel.rect.top + 32f, sel.rect.bottom + dy)
                            }
                            is MarkupElement.Circle -> {
                                sel.rect.right = max(sel.rect.left + 32f, sel.rect.right + dx)
                                sel.rect.bottom = max(sel.rect.top + 32f, sel.rect.bottom + dy)
                            }
                            is MarkupElement.TextItem -> {
                                sel.size = (sel.size + dy * 0.6f).coerceIn(14f * density, 90f * density)
                            }
                            else -> {}
                        }
                        invalidate()
                        return true
                    }

                    DragMode.MOVE_START_ENDPOINT -> {
                        when (val sel = selectedElement) {
                            is MarkupElement.Arrow -> sel.start.set(x, y)
                            is MarkupElement.Line -> sel.start.set(x, y)
                            else -> {}
                        }
                        invalidate()
                        return true
                    }

                    DragMode.MOVE_END_ENDPOINT -> {
                        when (val sel = selectedElement) {
                            is MarkupElement.Arrow -> sel.end.set(x, y)
                            is MarkupElement.Line -> sel.end.set(x, y)
                            else -> {}
                        }
                        invalidate()
                        return true
                    }

                    DragMode.DRAWING -> {
                        when (currentMode) {
                            Mode.DOODLE, Mode.MOSAIC -> currentPath.lineTo(x, y)
                            Mode.ERASER -> eraseNearPoint(x, y)
                            else -> {}
                        }
                        invalidate()
                        return true
                    }

                    else -> return true
                }
            }

            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                parent?.requestDisallowInterceptTouchEvent(false)
                if (dragMode == DragMode.DRAWING && hasDraggedEnough) {
                    val activeStroke = strokeWidthPx / zoomScale
                    when (currentMode) {
                        Mode.DOODLE -> {
                            addElement(MarkupElement.Doodle(Path(currentPath), currentColor, activeStroke), selectAfter = false)
                        }
                        Mode.MOSAIC -> {
                            addElement(MarkupElement.Mosaic(Path(currentPath), activeStroke * 1.8f), selectAfter = false)
                        }
                        Mode.SHAPE_LINE -> {
                            addElement(
                                MarkupElement.Line(PointF(startPoint.x, startPoint.y), PointF(x, y), currentColor, activeStroke),
                                selectAfter = true
                            )
                        }
                        Mode.SHAPE_ARROW -> {
                            addElement(
                                MarkupElement.Arrow(PointF(startPoint.x, startPoint.y), PointF(x, y), currentColor, activeStroke),
                                selectAfter = true
                            )
                        }
                        Mode.SHAPE_RECT -> {
                            addElement(
                                MarkupElement.Rect(orderedRect(startPoint, PointF(x, y)), currentColor, activeStroke),
                                selectAfter = true
                            )
                        }
                        Mode.SHAPE_CIRCLE -> {
                            addElement(
                                MarkupElement.Circle(orderedRect(startPoint, PointF(x, y)), currentColor, activeStroke),
                                selectAfter = true
                            )
                        }
                        else -> {}
                    }
                }
                currentPath.reset()
                dragMode = DragMode.NONE
                hasDraggedEnough = false
                invalidate()
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    private fun findHitObject(x: Float, y: Float): MarkupElement? {
        for (i in elements.indices.reversed()) {
            val elem = elements[i]
            if (!isSelectable(elem)) continue
            when (elem) {
                is MarkupElement.Arrow -> {
                    if (PointF(x, y).distToSegment(elem.start, elem.end) <= hitPadding) return elem
                }
                is MarkupElement.Line -> {
                    if (PointF(x, y).distToSegment(elem.start, elem.end) <= hitPadding) return elem
                }
                else -> {
                    val box = getSelectionBox(elem)
                    if (box != null && box.contains(x, y)) return elem
                }
            }
        }
        return null
    }

    private fun eraseNearPoint(x: Float, y: Float) {
        if (elements.isEmpty()) return
        val eraseRadius = strokeWidthPx * 2.2f

        for (i in elements.indices.reversed()) {
            val elem = elements[i]
            val matches = when (elem) {
                is MarkupElement.Arrow -> PointF(x, y).distToSegment(elem.start, elem.end) < eraseRadius
                is MarkupElement.Line -> PointF(x, y).distToSegment(elem.start, elem.end) < eraseRadius
                is MarkupElement.Rect -> elem.rect.contains(x, y)
                is MarkupElement.Circle -> elem.rect.contains(x, y)
                is MarkupElement.TextItem -> getSelectionBox(elem)?.contains(x, y) == true
                is MarkupElement.Doodle -> pathNearPoint(elem.path, x, y, eraseRadius)
                is MarkupElement.Mosaic -> pathNearPoint(elem.path, x, y, eraseRadius)
            }
            if (matches) {
                deleteElement(elem)
                break
            }
        }
    }

    private fun pathNearPoint(path: Path, x: Float, y: Float, radius: Float): Boolean {
        val pm = PathMeasure(path, false)
        val pos = FloatArray(2)
        val step = 12f
        var dist = 0f
        while (dist <= pm.length) {
            pm.getPosTan(dist, pos, null)
            if (hypot(x - pos[0], y - pos[1]) <= radius) return true
            dist += step
        }
        return false
    }

    private fun PointF.distToSegment(v: PointF, w: PointF): Float {
        val l2 = (v.x - w.x) * (v.x - w.x) + (v.y - w.y) * (v.y - w.y)
        if (l2 == 0f) return hypot(x - v.x, y - v.y)
        val t = (((x - v.x) * (w.x - v.x) + (y - v.y) * (w.y - v.y)) / l2).coerceIn(0f, 1f)
        val proj = PointF(v.x + t * (w.x - v.x), v.y + t * (w.y - v.y))
        return hypot(x - proj.x, y - proj.y)
    }

    fun applyMarkup(targetBitmap: Bitmap): Bitmap {
        unselectAll()
        if (elements.isEmpty()) return targetBitmap

        val outBmp = targetBitmap.copy(Bitmap.Config.ARGB_8888, true)
        val canvas = Canvas(outBmp)

        val viewBounds = calculateBitmapBounds()
        if (viewBounds.width() <= 0f || viewBounds.height() <= 0f) return outBmp

        val scaleX = outBmp.width / viewBounds.width()
        val scaleY = outBmp.height / viewBounds.height()

        // Ensure mosaic shader aligns to output bitmap coordinates
        pixelatedBitmap?.let { pix ->
            mosaicShader?.let { shader ->
                shaderMatrix.reset()
                shaderMatrix.setScale(outBmp.width.toFloat() / pix.width, outBmp.height.toFloat() / pix.height)
                shader.setLocalMatrix(shaderMatrix)
            }
        }

        canvas.save()
        canvas.translate(-viewBounds.left * scaleX, -viewBounds.top * scaleY)
        canvas.scale(scaleX, scaleY)

        for (elem in elements) {
            renderElement(canvas, elem)
        }
        canvas.restore()

        return outBmp
    }
}
