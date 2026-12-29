package com.android.launcher9

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.util.AttributeSet
import android.view.View
import kotlin.math.hypot

/**
 * Статичное затемнение с круглым вырезом и акцентным кольцом вокруг целевой кнопки.
 * Без непрерывных анимаций, чтобы не нагружать GPU-композитор (`46 Hz CLIENT`).
 */
class SpotlightScrimView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : View(context, attrs) {

    private val scrimPath = Path().apply { fillType = Path.FillType.EVEN_ODD }
    private val scrimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xBF000000.toInt()
        style = Paint.Style.FILL
    }
    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF8AB4F8.toInt()
        style = Paint.Style.STROKE
        strokeWidth = UiScale.pxF(context, 4f)
    }

    private var cx = 0f
    private var cy = 0f
    private var radius = 0f

    fun setTarget(centerX: Float, centerY: Float, radiusPx: Float, ringColor: Int) {
        cx = centerX
        cy = centerY
        radius = radiusPx
        ringPaint.color = ringColor
        ringPaint.strokeWidth = UiScale.pxF(context, 4f)
        invalidate()
    }

    fun isInsideTarget(x: Float, y: Float): Boolean =
        radius > 0f && hypot(x - cx, y - cy) <= radius

    override fun onDraw(canvas: Canvas) {
        scrimPath.reset()
        scrimPath.addRect(0f, 0f, width.toFloat(), height.toFloat(), Path.Direction.CW)
        if (radius > 0f) {
            scrimPath.addCircle(cx, cy, radius, Path.Direction.CCW)
        }
        canvas.drawPath(scrimPath, scrimPaint)
        if (radius > 0f) {
            canvas.drawCircle(cx, cy, radius, ringPaint)
        }
    }
}
