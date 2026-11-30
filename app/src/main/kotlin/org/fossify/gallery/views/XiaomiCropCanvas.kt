package org.fossify.gallery.views

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

class XiaomiCropCanvas @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    var baseBitmap: Bitmap? = null
        set(value) {
            field = value
            resetCrop()
        }

    // Transformations
    var rotate90Steps: Int = 0 // 0=0, 1=90, 2=180, 3=270
        private set
    var fineAngle: Float = 0f
        set(value) {
            field = value
            updateImageBounds()
            constrainCropRect()
            invalidate()
        }
    var isFlippedHorizontal: Boolean = false
        private set
    var isFlippedVertical: Boolean = false
        private set

    // Aspect Ratio
    var targetAspectRatio: Float = 0f // 0 = Free
        set(value) {
            field = value
            applyAspectRatio()
            invalidate()
        }

    // Bounds and matrices
    val cropRect = RectF()
    private val imageBounds = RectF()
    private val drawMatrix = Matrix()

    // Paints
    private val scrimPaint = Paint().apply {
        color = 0xAA000000.toInt()
    }
    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        strokeWidth = 2.5f
        style = Paint.Style.STROKE
    }
    private val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0x66FFFFFF.toInt()
        strokeWidth = 1.5f
        style = Paint.Style.STROKE
    }
    private val cornerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        strokeWidth = 7f
        strokeCap = Paint.Cap.SQUARE
        style = Paint.Style.STROKE
    }

    // Touch interaction
    private enum class TouchMode { NONE, MOVE, TL, TR, BL, BR, L, T, R, B }
    private var touchMode = TouchMode.NONE
    private var lastTouchX = 0f
    private var lastTouchY = 0f
    private val touchSlop = 48f
    private val minCropSize = 100f
    private var isDragging = false

    fun rotate90() {
        rotate90Steps = (rotate90Steps + 1) % 4
        updateImageBounds()
        resetCropRect()
    }

    fun flipHorizontal() {
        isFlippedHorizontal = !isFlippedHorizontal
        updateImageBounds()
        invalidate()
    }

    fun flipVertical() {
        isFlippedVertical = !isFlippedVertical
        updateImageBounds()
        invalidate()
    }

    fun resetCropRect() {
        targetAspectRatio = 0f
        cropRect.set(imageBounds)
        invalidate()
    }

    fun resetCrop() {
        resetAll()
    }

    fun resetAll() {
        rotate90Steps = 0
        fineAngle = 0f
        isFlippedHorizontal = false
        isFlippedVertical = false
        targetAspectRatio = 0f
        updateImageBounds()
        cropRect.set(imageBounds)
        invalidate()
    }

    private fun getTotalRotation(): Float {
        return (rotate90Steps * 90f) + fineAngle
    }

    private fun updateImageBounds() {
        val bmp = baseBitmap ?: return
        val viewW = width.toFloat()
        val viewH = height.toFloat()
        if (viewW <= 0 || viewH <= 0) return

        val pad = 40f
        val availW = viewW - (pad * 2)
        val availH = viewH - (pad * 2)

        val totalRot = getTotalRotation()
        val tempMatrix = Matrix()
        if (totalRot != 0f) tempMatrix.postRotate(totalRot)
        val srcRect = RectF(0f, 0f, bmp.width.toFloat(), bmp.height.toFloat())
        tempMatrix.mapRect(srcRect)
        val bmpW = srcRect.width()
        val bmpH = srcRect.height()

        val scale = min(availW / bmpW, availH / bmpH)
        val scaledW = bmpW * scale
        val scaledH = bmpH * scale

        val left = (viewW - scaledW) / 2f
        val top = (viewH - scaledH) / 2f
        imageBounds.set(left, top, left + scaledW, top + scaledH)

        // Setup draw matrix
        drawMatrix.reset()
        drawMatrix.postTranslate(-bmp.width / 2f, -bmp.height / 2f)
        if (isFlippedHorizontal) drawMatrix.postScale(-1f, 1f)
        if (isFlippedVertical) drawMatrix.postScale(1f, -1f)
        drawMatrix.postRotate(totalRot)
        drawMatrix.postScale(scale, scale)
        drawMatrix.postTranslate(viewW / 2f, viewH / 2f)

        if (cropRect.isEmpty) {
            cropRect.set(imageBounds)
        }
    }

    private fun applyAspectRatio() {
        if (targetAspectRatio <= 0f || imageBounds.isEmpty) return

        val centerX = cropRect.centerX()
        val centerY = cropRect.centerY()
        var w = cropRect.width()
        var h = w / targetAspectRatio

        if (h > imageBounds.height() || w > imageBounds.width()) {
            h = min(cropRect.height(), imageBounds.height())
            w = h * targetAspectRatio
            if (w > imageBounds.width()) {
                w = imageBounds.width()
                h = w / targetAspectRatio
            }
        }

        cropRect.set(centerX - w / 2f, centerY - h / 2f, centerX + w / 2f, centerY + h / 2f)
        constrainCropRect()
    }

    private fun constrainCropRect() {
        if (cropRect.left < imageBounds.left) cropRect.offset(imageBounds.left - cropRect.left, 0f)
        if (cropRect.top < imageBounds.top) cropRect.offset(0f, imageBounds.top - cropRect.top)
        if (cropRect.right > imageBounds.right) cropRect.offset(imageBounds.right - cropRect.right, 0f)
        if (cropRect.bottom > imageBounds.bottom) cropRect.offset(0f, imageBounds.bottom - cropRect.bottom)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        updateImageBounds()
        cropRect.set(imageBounds)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val bmp = baseBitmap ?: return

        // 1. Draw transformed image
        canvas.drawBitmap(bmp, drawMatrix, null)

        // 2. Draw dark scrim outside crop rectangle
        val w = width.toFloat()
        val h = height.toFloat()
        canvas.drawRect(0f, 0f, w, cropRect.top, scrimPaint)
        canvas.drawRect(0f, cropRect.top, cropRect.left, cropRect.bottom, scrimPaint)
        canvas.drawRect(cropRect.right, cropRect.top, w, cropRect.bottom, scrimPaint)
        canvas.drawRect(0f, cropRect.bottom, w, h, scrimPaint)

        // 3. Draw crop border
        canvas.drawRect(cropRect, borderPaint)

        // 4. Draw rule of thirds grid when dragging
        if (isDragging) {
            val oneThirdW = cropRect.width() / 3f
            val oneThirdH = cropRect.height() / 3f
            canvas.drawLine(cropRect.left + oneThirdW, cropRect.top, cropRect.left + oneThirdW, cropRect.bottom, gridPaint)
            canvas.drawLine(cropRect.left + oneThirdW * 2f, cropRect.top, cropRect.left + oneThirdW * 2f, cropRect.bottom, gridPaint)
            canvas.drawLine(cropRect.left, cropRect.top + oneThirdH, cropRect.right, cropRect.top + oneThirdH, gridPaint)
            canvas.drawLine(cropRect.left, cropRect.top + oneThirdH * 2f, cropRect.right, cropRect.top + oneThirdH * 2f, gridPaint)
        }

        // 5. Draw prominent Xiaomi corner brackets
        val cornerLen = 28f
        // Top-Left
        canvas.drawLine(cropRect.left, cropRect.top, cropRect.left + cornerLen, cropRect.top, cornerPaint)
        canvas.drawLine(cropRect.left, cropRect.top, cropRect.left, cropRect.top + cornerLen, cornerPaint)
        // Top-Right
        canvas.drawLine(cropRect.right - cornerLen, cropRect.top, cropRect.right, cropRect.top, cornerPaint)
        canvas.drawLine(cropRect.right, cropRect.top, cropRect.right, cropRect.top + cornerLen, cornerPaint)
        // Bottom-Left
        canvas.drawLine(cropRect.left, cropRect.bottom, cropRect.left + cornerLen, cropRect.bottom, cornerPaint)
        canvas.drawLine(cropRect.left, cropRect.bottom - cornerLen, cropRect.left, cropRect.bottom, cornerPaint)
        // Bottom-Right
        canvas.drawLine(cropRect.right - cornerLen, cropRect.bottom, cropRect.right, cropRect.bottom, cornerPaint)
        canvas.drawLine(cropRect.right, cropRect.bottom - cornerLen, cropRect.right, cropRect.bottom, cornerPaint)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val x = event.x
        val y = event.y

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                touchMode = getTouchMode(x, y)
                if (touchMode != TouchMode.NONE) {
                    lastTouchX = x
                    lastTouchY = y
                    isDragging = true
                    invalidate()
                    parent?.requestDisallowInterceptTouchEvent(true)
                    return true
                }
            }
            MotionEvent.ACTION_MOVE -> {
                if (touchMode != TouchMode.NONE) {
                    val dx = x - lastTouchX
                    val dy = y - lastTouchY
                    lastTouchX = x
                    lastTouchY = y

                    updateCropRectOnDrag(dx, dy)
                    invalidate()
                    return true
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                touchMode = TouchMode.NONE
                isDragging = false
                invalidate()
                parent?.requestDisallowInterceptTouchEvent(false)
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    private fun getTouchMode(x: Float, y: Float): TouchMode {
        val l = cropRect.left
        val t = cropRect.top
        val r = cropRect.right
        val b = cropRect.bottom

        if (abs(x - l) < touchSlop && abs(y - t) < touchSlop) return TouchMode.TL
        if (abs(x - r) < touchSlop && abs(y - t) < touchSlop) return TouchMode.TR
        if (abs(x - l) < touchSlop && abs(y - b) < touchSlop) return TouchMode.BL
        if (abs(x - r) < touchSlop && abs(y - b) < touchSlop) return TouchMode.BR

        if (targetAspectRatio <= 0f) {
            if (abs(x - l) < touchSlop && y in t..b) return TouchMode.L
            if (abs(x - r) < touchSlop && y in t..b) return TouchMode.R
            if (abs(y - t) < touchSlop && x in l..r) return TouchMode.T
            if (abs(y - b) < touchSlop && x in l..r) return TouchMode.B
        }

        if (cropRect.contains(x, y)) return TouchMode.MOVE

        return TouchMode.NONE
    }

    private fun updateCropRectOnDrag(dx: Float, dy: Float) {
        when (touchMode) {
            TouchMode.MOVE -> {
                cropRect.offset(dx, dy)
                constrainCropRect()
            }
            TouchMode.TL -> {
                cropRect.left = min(cropRect.left + dx, cropRect.right - minCropSize).coerceAtLeast(imageBounds.left)
                cropRect.top = min(cropRect.top + dy, cropRect.bottom - minCropSize).coerceAtLeast(imageBounds.top)
                if (targetAspectRatio > 0f) cropRect.top = cropRect.bottom - (cropRect.width() / targetAspectRatio)
            }
            TouchMode.TR -> {
                cropRect.right = max(cropRect.right + dx, cropRect.left + minCropSize).coerceAtMost(imageBounds.right)
                cropRect.top = min(cropRect.top + dy, cropRect.bottom - minCropSize).coerceAtLeast(imageBounds.top)
                if (targetAspectRatio > 0f) cropRect.top = cropRect.bottom - (cropRect.width() / targetAspectRatio)
            }
            TouchMode.BL -> {
                cropRect.left = min(cropRect.left + dx, cropRect.right - minCropSize).coerceAtLeast(imageBounds.left)
                cropRect.bottom = max(cropRect.bottom + dy, cropRect.top + minCropSize).coerceAtMost(imageBounds.bottom)
                if (targetAspectRatio > 0f) cropRect.bottom = cropRect.top + (cropRect.width() / targetAspectRatio)
            }
            TouchMode.BR -> {
                cropRect.right = max(cropRect.right + dx, cropRect.left + minCropSize).coerceAtMost(imageBounds.right)
                cropRect.bottom = max(cropRect.bottom + dy, cropRect.top + minCropSize).coerceAtMost(imageBounds.bottom)
                if (targetAspectRatio > 0f) cropRect.bottom = cropRect.top + (cropRect.width() / targetAspectRatio)
            }
            TouchMode.L -> cropRect.left = min(cropRect.left + dx, cropRect.right - minCropSize).coerceAtLeast(imageBounds.left)
            TouchMode.R -> cropRect.right = max(cropRect.right + dx, cropRect.left + minCropSize).coerceAtMost(imageBounds.right)
            TouchMode.T -> cropRect.top = min(cropRect.top + dy, cropRect.bottom - minCropSize).coerceAtLeast(imageBounds.top)
            TouchMode.B -> cropRect.bottom = max(cropRect.bottom + dy, cropRect.top + minCropSize).coerceAtMost(imageBounds.bottom)
            TouchMode.NONE -> {}
        }
        constrainCropRect()
    }

    /**
     * Lossless High-Resolution Crop and Rotate Engine.
     */
    fun getCroppedBitmap(): Bitmap? {
        val src = baseBitmap ?: return null
        if (src.isRecycled) return null

        val totalRot = getTotalRotation()
        val hasTransform = isFlippedHorizontal || isFlippedVertical || totalRot != 0f
        val hasCrop = !cropRect.isEmpty && !imageBounds.isEmpty &&
            (kotlin.math.abs(cropRect.left - imageBounds.left) > 2f ||
             kotlin.math.abs(cropRect.top - imageBounds.top) > 2f ||
             kotlin.math.abs(cropRect.right - imageBounds.right) > 2f ||
             kotlin.math.abs(cropRect.bottom - imageBounds.bottom) > 2f)

        if (!hasTransform && !hasCrop) {
            return src
        }

        // 1. First, apply rotation and flipping to the full-resolution bitmap
        val transformedBitmap = if (hasTransform) {
            val matrix = Matrix()
            if (isFlippedHorizontal) matrix.postScale(-1f, 1f)
            if (isFlippedVertical) matrix.postScale(1f, -1f)
            if (totalRot != 0f) matrix.postRotate(totalRot)
            Bitmap.createBitmap(src, 0, 0, src.width, src.height, matrix, true)
        } else {
            src
        }

        if (!hasCrop) {
            return transformedBitmap
        }

        // 2. Map normalized crop coordinates relative to imageBounds
        val normLeft = ((cropRect.left - imageBounds.left) / imageBounds.width()).coerceIn(0f, 1f)
        val normTop = ((cropRect.top - imageBounds.top) / imageBounds.height()).coerceIn(0f, 1f)
        val normWidth = (cropRect.width() / imageBounds.width()).coerceIn(0f, 1f - normLeft)
        val normHeight = (cropRect.height() / imageBounds.height()).coerceIn(0f, 1f - normTop)

        val cropX = (normLeft * transformedBitmap.width).toInt().coerceIn(0, transformedBitmap.width - 1)
        val cropY = (normTop * transformedBitmap.height).toInt().coerceIn(0, transformedBitmap.height - 1)
        val cropW = (normWidth * transformedBitmap.width).toInt().coerceIn(1, transformedBitmap.width - cropX)
        val cropH = (normHeight * transformedBitmap.height).toInt().coerceIn(1, transformedBitmap.height - cropY)

        val cropped = Bitmap.createBitmap(transformedBitmap, cropX, cropY, cropW, cropH)
        if (transformedBitmap != src && transformedBitmap != cropped) {
            transformedBitmap.recycle()
        }
        return cropped
    }
}
