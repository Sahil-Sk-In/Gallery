package org.fossify.gallery.views

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import kotlin.math.abs
import kotlin.math.roundToInt

class XiaomiRulerView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private val yellowIndicatorColor = 0xFFFFCE16.toInt()
    private val tickMajorColor = 0xFFCCCCCC.toInt()
    private val tickMinorColor = 0x55AAAAAA.toInt()

    private val tickPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        strokeCap = Paint.Cap.ROUND
    }

    private val indicatorPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = yellowIndicatorColor
        strokeCap = Paint.Cap.ROUND
    }

    var currentAngle: Float = 0f
        set(value) {
            val clamped = value.coerceIn(-45f, 45f)
            if (field != clamped) {
                field = clamped
                invalidate()
                onAngleChanged?.invoke(field)
            }
        }

    var onAngleChanged: ((Float) -> Unit)? = null

    private var lastTouchX = 0f
    private val tickSpacingPx = 18f // Distance between 1 degree ticks
    private val snapThresholdDegrees = 1.2f

    fun resetAngle() {
        currentAngle = 0f
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0 || h <= 0) return

        val centerX = w / 2f
        val centerY = h / 2f

        // Draw ruler tick marks
        val minVisibleAngle = (currentAngle - (centerX / tickSpacingPx) - 2).toInt().coerceAtLeast(-45)
        val maxVisibleAngle = (currentAngle + (centerX / tickSpacingPx) + 2).toInt().coerceAtMost(45)

        for (deg in minVisibleAngle..maxVisibleAngle) {
            val tickX = centerX + (deg - currentAngle) * tickSpacingPx
            if (tickX < 0 || tickX > w) continue

            val isDecade = deg % 10 == 0
            val isSemi = deg % 5 == 0

            val tickHalfHeight = when {
                isDecade -> h * 0.32f
                isSemi -> h * 0.22f
                else -> h * 0.14f
            }

            tickPaint.color = when {
                isDecade -> tickMajorColor
                isSemi -> 0x88DDDDDD.toInt()
                else -> tickMinorColor
            }
            tickPaint.strokeWidth = if (isDecade) 3f else 2f

            canvas.drawLine(tickX, centerY - tickHalfHeight, tickX, centerY + tickHalfHeight, tickPaint)
        }

        // Draw central golden-yellow cursor line
        indicatorPaint.strokeWidth = 5f
        val indicatorHalfHeight = h * 0.38f
        canvas.drawLine(centerX, centerY - indicatorHalfHeight, centerX, centerY + indicatorHalfHeight, indicatorPaint)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                lastTouchX = event.x
                parent?.requestDisallowInterceptTouchEvent(true)
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                val dx = event.x - lastTouchX
                lastTouchX = event.x

                // Dragging right moves towards negative angles, dragging left towards positive
                var newAngle = currentAngle - (dx / tickSpacingPx)

                // Magnetic zero snapping
                if (abs(newAngle) < snapThresholdDegrees) {
                    newAngle = 0f
                }

                currentAngle = newAngle
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                parent?.requestDisallowInterceptTouchEvent(false)
                return true
            }
        }
        return super.onTouchEvent(event)
    }
}
