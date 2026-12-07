package com.example.service

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.view.View
import com.example.model.SolvePlan

class DebugBoardOverlayView(context: Context) : View(context) {

    private var plan: SolvePlan? = null
    private var activeStepIndex: Int = -1

    private val roiPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(170, 34, 123, 255)
        style = Paint.Style.STROKE
        strokeWidth = 3.5f
        pathEffect = DashPathEffect(floatArrayOf(16f, 10f), 0f)
    }

    private val arrowVectorPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(190, 16, 185, 129) // emerald green
        style = Paint.Style.STROKE
        strokeWidth = 4.5f
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }

    private val cycleVectorPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(195, 245, 158, 11) // amber warning for blocked/cycle
        style = Paint.Style.STROKE
        strokeWidth = 4.5f
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }

    private val activeVectorPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(220, 34, 123, 255) // OG royal blue highlight
        style = Paint.Style.STROKE
        strokeWidth = 5.5f
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }

    private val tapDotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(190, 16, 185, 129)
        style = Paint.Style.FILL
    }

    private val cycleDotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(195, 245, 158, 11)
        style = Paint.Style.FILL
    }

    private val activeDotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(220, 34, 123, 255)
        style = Paint.Style.FILL
    }

    private val badgeBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(210, 12, 24, 56)
        style = Paint.Style.FILL
    }

    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(195, 255, 255, 255)
        textSize = 21f
        textAlign = Paint.Align.CENTER
        isFakeBoldText = true
    }

    private val arrowPath = Path()
    private val screenLoc = IntArray(2)

    fun updatePlan(newPlan: SolvePlan?, currentStep: Int) {
        plan = newPlan
        activeStepIndex = currentStep
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val currentPlan = plan ?: return

        getLocationOnScreen(screenLoc)
        canvas.save()
        canvas.translate(-screenLoc[0].toFloat(), -screenLoc[1].toFloat())

        // Draw ROI rectangle
        canvas.drawRect(
            currentPlan.roiLeft.toFloat(),
            currentPlan.roiTop.toFloat(),
            (currentPlan.roiLeft + currentPlan.roiWidth).toFloat(),
            (currentPlan.roiTop + currentPlan.roiHeight).toFloat(),
            roiPaint
        )

        val steps = currentPlan.orderedSteps
        for (step in steps) {
            if (activeStepIndex > 0 && step.stepIndex < activeStepIndex) continue
            val arrow = step.arrow
            val hx = arrow.headX.toFloat()
            val hy = arrow.headY.toFloat()
            val tx = arrow.tapX.toFloat()
            val ty = arrow.tapY.toFloat()

            val dx = arrow.direction.dx.toFloat()
            val dy = arrow.direction.dy.toFloat()
            val px = -dy
            val py = dx

            val isCurrent = step.stepIndex == activeStepIndex
            val vecPaint = when {
                isCurrent -> activeVectorPaint
                step.isFallbackCycleBreak -> cycleVectorPaint
                else -> arrowVectorPaint
            }

            // Draw clear directional arrow overlay at the detected head so user can visually verify every arrow
            val tailStartX = hx - dx * 12f
            val tailStartY = hy - dy * 12f
            val tipEndX = hx + dx * 28f
            val tipEndY = hy + dy * 28f
            val barb = if (isCurrent) 13f else 10f

            arrowPath.reset()
            arrowPath.moveTo(tailStartX, tailStartY)
            arrowPath.lineTo(tipEndX, tipEndY)
            arrowPath.moveTo(tipEndX - dx * barb + px * barb * 0.75f, tipEndY - dy * barb + py * barb * 0.75f)
            arrowPath.lineTo(tipEndX, tipEndY)
            arrowPath.lineTo(tipEndX - dx * barb - px * barb * 0.75f, tipEndY - dy * barb - py * barb * 0.75f)
            canvas.drawPath(arrowPath, vecPaint)

            val dotPaint = when {
                isCurrent -> activeDotPaint
                step.isFallbackCycleBreak -> cycleDotPaint
                else -> tapDotPaint
            }
            canvas.drawCircle(tx, ty, if (isCurrent) 10f else 6f, dotPaint)

            if (isCurrent || step.isFallbackCycleBreak || steps.size <= 50 || step.stepIndex <= 25) {
                val label = step.stepIndex.toString()
                val halfW = if (label.length >= 3) 22f else 17f
                canvas.drawRoundRect(tx - halfW, ty - 30f, tx + halfW, ty - 8f, 7f, 7f, badgeBgPaint)
                canvas.drawText(label, tx, ty - 12f, textPaint)
            }
        }

        canvas.restore()
    }
}
