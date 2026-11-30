package org.fossify.gallery.views

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PointF
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RectF
import android.graphics.Shader
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import kotlin.math.atan2
import kotlin.math.cos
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
        SHAPE_ARROW,
        SHAPE_RECT,
        SHAPE_CIRCLE,
        TEXT
    }

    var currentMode: Mode = Mode.DOODLE
        set(value) {
            field = value
            invalidate()
        }

    var currentColor: Int = 0xFFFFCE16.toInt() // Default Xiaomi Golden Yellow
        set(value) {
            field = value
            invalidate()
        }

    var strokeWidthPx: Float = 14f
        set(value) {
            field = value.coerceIn(4f, 60f)
            invalidate()
        }

    var currentText: String = "Hello"

    var baseBitmap: Bitmap? = null
        set(value) {
            field = value
            updatePixelatedBitmap()
            invalidate()
        }

    var onHistoryChanged: ((canUndo: Boolean, canRedo: Boolean) -> Unit)? = null

    // History stacks
    sealed class MarkupElement {
        data class Doodle(val path: Path, val color: Int, val width: Float) : MarkupElement()
        data class Mosaic(val path: Path, val width: Float) : MarkupElement()
        data class Arrow(val start: PointF, val end: PointF, val color: Int, val width: Float) : MarkupElement()
        data class Rect(val rect: RectF, val color: Int, val width: Float) : MarkupElement()
        data class Circle(val rect: RectF, val color: Int, val width: Float) : MarkupElement()
        data class TextItem(var text: String, var x: Float, var y: Float, val color: Int, val size: Float) : MarkupElement()
    }

    private val elements = mutableListOf<MarkupElement>()
    private val redoStack = mutableListOf<MarkupElement>()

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

    private var pixelatedBitmap: Bitmap? = null
    private var mosaicShader: BitmapShader? = null

    // Touch tracking
    private var currentPath = Path()
    private var startPoint = PointF()
    private var currentPoint = PointF()
    private var isDrawing = false

    private fun updatePixelatedBitmap() {
        val src = baseBitmap ?: return
        if (src.isRecycled) return

        val scaleFactor = 24
        val smallW = (src.width / scaleFactor).coerceAtLeast(1)
        val smallH = (src.height / scaleFactor).coerceAtLeast(1)

        val smallBmp = Bitmap.createScaledBitmap(src, smallW, smallH, false)
        val pixelated = Bitmap.createScaledBitmap(smallBmp, src.width, src.height, false)
        smallBmp.recycle()

        pixelatedBitmap?.recycle()
        pixelatedBitmap = pixelated

        mosaicShader = BitmapShader(pixelated, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
        mosaicPaint.shader = mosaicShader
    }

    fun canUndo(): Boolean = elements.isNotEmpty()
    fun canRedo(): Boolean = redoStack.isNotEmpty()

    fun undo() {
        if (elements.isNotEmpty()) {
            val removed = elements.removeAt(elements.size - 1)
            redoStack.add(removed)
            notifyHistory()
            invalidate()
        }
    }

    fun redo() {
        if (redoStack.isNotEmpty()) {
            val restored = redoStack.removeAt(redoStack.size - 1)
            elements.add(restored)
            notifyHistory()
            invalidate()
        }
    }

    fun clearAll() {
        elements.clear()
        redoStack.clear()
        notifyHistory()
        invalidate()
    }

    private fun notifyHistory() {
        onHistoryChanged?.invoke(canUndo(), canRedo())
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val bmp = baseBitmap ?: return
        if (bmp.isRecycled) return

        // 1. Draw base bitmap centered
        val destRect = calculateBitmapBounds()
        canvas.drawBitmap(bmp, null, destRect, null)

        // 2. Draw existing markup elements
        for (elem in elements) {
            renderElement(canvas, elem, destRect)
        }

        // 3. Draw in-progress element
        if (isDrawing) {
            when (currentMode) {
                Mode.DOODLE -> {
                    drawPaint.color = currentColor
                    drawPaint.strokeWidth = strokeWidthPx
                    drawPaint.xfermode = null
                    canvas.drawPath(currentPath, drawPaint)
                }
                Mode.MOSAIC -> {
                    mosaicPaint.strokeWidth = strokeWidthPx * 1.5f
                    canvas.drawPath(currentPath, mosaicPaint)
                }
                Mode.SHAPE_ARROW -> {
                    drawArrow(canvas, startPoint.x, startPoint.y, currentPoint.x, currentPoint.y, currentColor, strokeWidthPx)
                }
                Mode.SHAPE_RECT -> {
                    drawPaint.color = currentColor
                    drawPaint.strokeWidth = strokeWidthPx
                    drawPaint.xfermode = null
                    val r = RectF(
                        minOf(startPoint.x, currentPoint.x),
                        minOf(startPoint.y, currentPoint.y),
                        maxOf(startPoint.x, currentPoint.x),
                        maxOf(startPoint.y, currentPoint.y)
                    )
                    canvas.drawRoundRect(r, 8f, 8f, drawPaint)
                }
                Mode.SHAPE_CIRCLE -> {
                    drawPaint.color = currentColor
                    drawPaint.strokeWidth = strokeWidthPx
                    drawPaint.xfermode = null
                    val r = RectF(
                        minOf(startPoint.x, currentPoint.x),
                        minOf(startPoint.y, currentPoint.y),
                        maxOf(startPoint.x, currentPoint.x),
                        maxOf(startPoint.y, currentPoint.y)
                    )
                    canvas.drawOval(r, drawPaint)
                }
                Mode.TEXT, Mode.ERASER -> {}
            }
        }
    }

    private fun renderElement(canvas: Canvas, elem: MarkupElement, destRect: RectF) {
        when (elem) {
            is MarkupElement.Doodle -> {
                drawPaint.color = elem.color
                drawPaint.strokeWidth = elem.width
                drawPaint.xfermode = null
                canvas.drawPath(elem.path, drawPaint)
            }
            is MarkupElement.Mosaic -> {
                mosaicPaint.strokeWidth = elem.width
                canvas.drawPath(elem.path, mosaicPaint)
            }
            is MarkupElement.Arrow -> {
                drawArrow(canvas, elem.start.x, elem.start.y, elem.end.x, elem.end.y, elem.color, elem.width)
            }
            is MarkupElement.Rect -> {
                drawPaint.color = elem.color
                drawPaint.strokeWidth = elem.width
                drawPaint.xfermode = null
                canvas.drawRoundRect(elem.rect, 8f, 8f, drawPaint)
            }
            is MarkupElement.Circle -> {
                drawPaint.color = elem.color
                drawPaint.strokeWidth = elem.width
                drawPaint.xfermode = null
                canvas.drawOval(elem.rect, drawPaint)
            }
            is MarkupElement.TextItem -> {
                textPaint.color = elem.color
                textPaint.textSize = elem.size
                canvas.drawText(elem.text, elem.x, elem.y, textPaint)
            }
        }
    }

    private fun drawArrow(canvas: Canvas, x1: Float, y1: Float, x2: Float, y2: Float, color: Int, width: Float) {
        drawPaint.color = color
        drawPaint.strokeWidth = width
        drawPaint.xfermode = null

        canvas.drawLine(x1, y1, x2, y2, drawPaint)

        val angle = atan2((y2 - y1).toDouble(), (x2 - x1).toDouble())
        val arrowHeadLen = width * 3.5f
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

        val scale = minOf(w / bmp.width, h / bmp.height)
        val bw = bmp.width * scale
        val bh = bmp.height * scale
        val l = (w - bw) / 2f
        val t = (h - bh) / 2f
        return RectF(l, t, l + bw, t + bh)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val x = event.x
        val y = event.y

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                isDrawing = true
                startPoint.set(x, y)
                currentPoint.set(x, y)
                currentPath.reset()
                currentPath.moveTo(x, y)
                parent?.requestDisallowInterceptTouchEvent(true)

                if (currentMode == Mode.TEXT) {
                    elements.add(MarkupElement.TextItem(currentText, x, y, currentColor, strokeWidthPx * 3.5f))
                    redoStack.clear()
                    notifyHistory()
                    isDrawing = false
                } else if (currentMode == Mode.ERASER) {
                    eraseNearPoint(x, y)
                }

                invalidate()
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                if (!isDrawing) return false
                currentPoint.set(x, y)

                when (currentMode) {
                    Mode.DOODLE, Mode.MOSAIC -> {
                        currentPath.lineTo(x, y)
                    }
                    Mode.ERASER -> {
                        eraseNearPoint(x, y)
                    }
                    else -> {}
                }
                invalidate()
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (isDrawing) {
                    isDrawing = false
                    when (currentMode) {
                        Mode.DOODLE -> {
                            val savedPath = Path(currentPath)
                            elements.add(MarkupElement.Doodle(savedPath, currentColor, strokeWidthPx))
                            redoStack.clear()
                            notifyHistory()
                        }
                        Mode.MOSAIC -> {
                            val savedPath = Path(currentPath)
                            elements.add(MarkupElement.Mosaic(savedPath, strokeWidthPx * 1.5f))
                            redoStack.clear()
                            notifyHistory()
                        }
                        Mode.SHAPE_ARROW -> {
                            elements.add(MarkupElement.Arrow(PointF(startPoint.x, startPoint.y), PointF(x, y), currentColor, strokeWidthPx))
                            redoStack.clear()
                            notifyHistory()
                        }
                        Mode.SHAPE_RECT -> {
                            val r = RectF(
                                minOf(startPoint.x, x),
                                minOf(startPoint.y, y),
                                maxOf(startPoint.x, x),
                                maxOf(startPoint.y, y)
                            )
                            elements.add(MarkupElement.Rect(r, currentColor, strokeWidthPx))
                            redoStack.clear()
                            notifyHistory()
                        }
                        Mode.SHAPE_CIRCLE -> {
                            val r = RectF(
                                minOf(startPoint.x, x),
                                minOf(startPoint.y, y),
                                maxOf(startPoint.x, x),
                                maxOf(startPoint.y, y)
                            )
                            elements.add(MarkupElement.Circle(r, currentColor, strokeWidthPx))
                            redoStack.clear()
                            notifyHistory()
                        }
                        else -> {}
                    }
                    currentPath.reset()
                    invalidate()
                    parent?.requestDisallowInterceptTouchEvent(false)
                }
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    private fun eraseNearPoint(x: Float, y: Float) {
        if (elements.isEmpty()) return
        val eraseRadius = strokeWidthPx * 2.5f

        // Remove element closest to tap
        val iterator = elements.iterator()
        while (iterator.hasNext()) {
            val elem = iterator.next()
            var matches = false
            when (elem) {
                is MarkupElement.Arrow -> {
                    if (PointF(x, y).distToSegment(elem.start, elem.end) < eraseRadius) matches = true
                }
                is MarkupElement.Rect -> {
                    if (elem.rect.contains(x, y)) matches = true
                }
                is MarkupElement.Circle -> {
                    if (elem.rect.contains(x, y)) matches = true
                }
                is MarkupElement.TextItem -> {
                    if (kotlin.math.hypot(x - elem.x, y - elem.y) < eraseRadius * 2f) matches = true
                }
                else -> {}
            }
            if (matches) {
                iterator.remove()
                redoStack.clear()
                notifyHistory()
                invalidate()
                break
            }
        }
    }

    private fun PointF.distToSegment(v: PointF, w: PointF): Float {
        val l2 = (v.x - w.x) * (v.x - w.x) + (v.y - w.y) * (v.y - w.y)
        if (l2 == 0f) return kotlin.math.hypot(x - v.x, y - v.y)
        val t = (((x - v.x) * (w.x - v.x) + (y - v.y) * (w.y - v.y)) / l2).coerceIn(0f, 1f)
        val proj = PointF(v.x + t * (w.x - v.x), v.y + t * (w.y - v.y))
        return kotlin.math.hypot(x - proj.x, y - proj.y)
    }

    /**
     * Render all markup layers directly onto the high-resolution output bitmap.
     */
    fun applyMarkup(targetBitmap: Bitmap): Bitmap {
        if (elements.isEmpty()) return targetBitmap

        val outBmp = targetBitmap.copy(Bitmap.Config.ARGB_8888, true)
        val canvas = Canvas(outBmp)

        val viewBounds = calculateBitmapBounds()
        if (viewBounds.width() <= 0f || viewBounds.height() <= 0f) return outBmp

        val scaleX = outBmp.width / viewBounds.width()
        val scaleY = outBmp.height / viewBounds.height()

        canvas.save()
        canvas.translate(-viewBounds.left * scaleX, -viewBounds.top * scaleY)
        canvas.scale(scaleX, scaleY)

        for (elem in elements) {
            renderElement(canvas, elem, viewBounds)
        }
        canvas.restore()

        return outBmp
    }
}
