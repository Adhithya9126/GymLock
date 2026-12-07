package com.gymlock.ui.lock

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.view.View

/**
 * HoldButtonView — Custom circular progress button for the 60-second hold mechanic.
 *
 * - Dark obsidian fill, red outline at rest
 * - Cyan arc sweeps clockwise as hold progresses
 * - Caller updates [progress] (0f–1f) and calls [invalidate()]
 */
class HoldButtonView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : View(context, attrs, defStyleAttr) {

    var progress: Float = 0f
        set(value) {
            field = value.coerceIn(0f, 1f)
            invalidate()
        }

    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF1A1A1F.toInt()
        style = Paint.Style.FILL
    }

    private val ringRestPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0x40FF1744.toInt()   // dim red at rest
        style = Paint.Style.STROKE
        strokeWidth = 6f
        strokeCap = Paint.Cap.ROUND
    }

    private val ringProgressPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF00E5FF.toInt()  // cyan progress arc
        style = Paint.Style.STROKE
        strokeWidth = 6f
        strokeCap = Paint.Cap.ROUND
    }

    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0x3300E5FF.toInt()  // translucent cyan glow
        style = Paint.Style.STROKE
        strokeWidth = 18f
        strokeCap = Paint.Cap.ROUND
    }

    private val oval = RectF()

    override fun onDraw(canvas: Canvas) {
        val cx = width / 2f
        val cy = height / 2f
        val r = (minOf(width, height) / 2f) - 16f

        oval.set(cx - r, cy - r, cx + r, cy + r)

        // Background circle
        canvas.drawCircle(cx, cy, r, bgPaint)

        // Rest ring (full circle, dim)
        canvas.drawArc(oval, -90f, 360f, false, ringRestPaint)

        // Progress arc (cyan, sweeps from top)
        if (progress > 0f) {
            if (progress > 0.1f) canvas.drawArc(oval, -90f, 360f * progress, false, glowPaint)
            canvas.drawArc(oval, -90f, 360f * progress, false, ringProgressPaint)
        }
    }
}
