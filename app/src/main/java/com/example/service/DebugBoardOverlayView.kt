package com.example.service

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.view.View
import com.example.model.SolvePlan

class DebugBoardOverlayView(context: Context) : View(context) {

    private var plan: SolvePlan? = null
    private var activeStepIndex: Int = -1

    private val roiPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(140, 34, 211, 238)
        style = Paint.Style.STROKE
        strokeWidth = 3f
        pathEffect = DashPathEffect(floatArrayOf(16f, 10f), 0f)
    }

    private val rayPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(115, 59, 130, 246)
        style = Paint.Style.STROKE
        strokeWidth = 3f
    }

    private val tapDotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(230, 16, 185, 129)
        style = Paint.Style.FILL
    }

    private val activeDotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(255, 34, 211, 238)
        style = Paint.Style.FILL
    }

    private val badgeBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(200, 15, 23, 42)
        style = Paint.Style.FILL
    }

    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textSize = 24f
        textAlign = Paint.Align.CENTER
        isFakeBoldText = true
    }

    fun updatePlan(newPlan: SolvePlan?, currentStep: Int) {
        plan = newPlan
        activeStepIndex = currentStep
        invalidate()
    }

    private val screenLoc = IntArray(2)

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

            // Exit vector indicator
            val rayLen = 42f
            canvas.drawLine(
                hx,
                hy,
                hx + arrow.direction.dx * rayLen,
                hy + arrow.direction.dy * rayLen,
                rayPaint
            )

            val isCurrent = step.stepIndex == activeStepIndex
            canvas.drawCircle(tx, ty, if (isCurrent) 14f else 8f, if (isCurrent) activeDotPaint else tapDotPaint)

            if (steps.size <= 60 || step.stepIndex <= 15 || isCurrent) {
                canvas.drawRoundRect(tx - 20f, ty - 34f, tx + 20f, ty - 10f, 8f, 8f, badgeBgPaint)
                canvas.drawText(step.stepIndex.toString(), tx, ty - 15f, textPaint)
            }
        }

        canvas.restore()
    }
}
