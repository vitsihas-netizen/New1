package com.example.service

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.RectF
import android.os.Build
import android.util.DisplayMetrics
import android.util.TypedValue
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.roundToInt

class BoxEditorOverlayView(
    context: Context,
    private val onBoxChanged: (left: Float, top: Float, right: Float, bottom: Float) -> Unit
) : View(context) {

    private var boxLeft = 0.02f
    private var boxTop = 0.16f
    private var boxRight = 0.98f
    private var boxBottom = 0.83f
    private var isAutoMode = true

    private val screenLoc = IntArray(2)
    private var fullW = 1080f
    private var fullH = 2400f

    private enum class DragMode {
        NONE, TOP_LEFT, TOP_RIGHT, BOTTOM_LEFT, BOTTOM_RIGHT,
        EDGE_LEFT, EDGE_TOP, EDGE_RIGHT, EDGE_BOTTOM, MOVE
    }

    private var dragMode = DragMode.NONE
    private var lastRawX = 0f
    private var lastRawY = 0f

    private val scrimPaint = Paint().apply {
        color = Color.argb(110, 12, 24, 56)
        style = Paint.Style.FILL
    }

    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(34, 123, 255)
        style = Paint.Style.STROKE
        strokeWidth = dp(2.5f)
    }

    private val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(90, 34, 123, 255)
        style = Paint.Style.STROKE
        strokeWidth = dp(1f)
        pathEffect = DashPathEffect(floatArrayOf(12f, 10f), 0f)
    }

    private val handlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(34, 123, 255)
        style = Paint.Style.FILL
    }

    private val handleStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        style = Paint.Style.STROKE
        strokeWidth = dp(2f)
    }

    private val labelBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(245, 255, 255, 255)
        style = Paint.Style.FILL
    }

    private val labelTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(12, 24, 56)
        textSize = sp(12f)
        textAlign = Paint.Align.CENTER
        isFakeBoldText = true
    }

    fun updateBox(left: Float, top: Float, right: Float, bottom: Float, autoResize: Boolean) {
        if (dragMode != DragMode.NONE) return
        boxLeft = left.coerceIn(0f, 0.85f)
        boxTop = top.coerceIn(0.04f, 0.85f)
        boxRight = right.coerceIn(boxLeft + 0.12f, 1f)
        boxBottom = bottom.coerceIn(boxTop + 0.12f, 0.96f)
        isAutoMode = autoResize
        invalidate()
    }

    private fun refreshScreenDimensions() {
        val wm = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val bounds = wm.maximumWindowMetrics.bounds
            fullW = bounds.width().toFloat().coerceAtLeast(100f)
            fullH = bounds.height().toFloat().coerceAtLeast(100f)
        } else {
            val dm = DisplayMetrics()
            @Suppress("DEPRECATION")
            wm.defaultDisplay.getRealMetrics(dm)
            fullW = dm.widthPixels.toFloat().coerceAtLeast(100f)
            fullH = dm.heightPixels.toFloat().coerceAtLeast(100f)
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        refreshScreenDimensions()
        getLocationOnScreen(screenLoc)

        canvas.save()
        canvas.translate(-screenLoc[0].toFloat(), -screenLoc[1].toFloat())

        val l = boxLeft * fullW
        val t = boxTop * fullH
        val r = boxRight * fullW
        val b = boxBottom * fullH

        // Scrim outside the active box
        canvas.drawRect(0f, 0f, fullW, t, scrimPaint)
        canvas.drawRect(0f, b, fullW, fullH, scrimPaint)
        canvas.drawRect(0f, t, l, b, scrimPaint)
        canvas.drawRect(r, t, fullW, b, scrimPaint)

        // Subtle crosshairs inside box
        val midX = (l + r) * 0.5f
        val midY = (t + b) * 0.5f
        canvas.drawLine(midX, t, midX, b, gridPaint)
        canvas.drawLine(l, midY, r, midY, gridPaint)

        // Main cyan border
        canvas.drawRect(l, t, r, b, borderPaint)

        // Corner circular handles
        val cornerRadius = dp(11f)
        val corners = listOf(l to t, r to t, l to b, r to b)
        for ((cx, cy) in corners) {
            canvas.drawCircle(cx, cy, cornerRadius, handlePaint)
            canvas.drawCircle(cx, cy, cornerRadius, handleStrokePaint)
        }

        // Edge midpoint pill handles
        val pillHalfW = dp(16f)
        val pillHalfH = dp(4f)
        canvas.drawRoundRect(RectF(midX - pillHalfW, t - pillHalfH, midX + pillHalfW, t + pillHalfH), pillHalfH, pillHalfH, handlePaint)
        canvas.drawRoundRect(RectF(midX - pillHalfW, b - pillHalfH, midX + pillHalfW, b + pillHalfH), pillHalfH, pillHalfH, handlePaint)
        canvas.drawRoundRect(RectF(l - pillHalfH, midY - pillHalfW, l + pillHalfH, midY + pillHalfW), pillHalfH, pillHalfH, handlePaint)
        canvas.drawRoundRect(RectF(r - pillHalfH, midY - pillHalfW, r + pillHalfH, midY + pillHalfW), pillHalfH, pillHalfH, handlePaint)

        // Info pill above or inside top of box
        val modeTag = if (isAutoMode) "AUTO" else "MANUAL"
        val label = "$modeTag BOX  •  ${(boxLeft * 100).roundToInt()}%, ${(boxTop * 100).roundToInt()}% → ${(boxRight * 100).roundToInt()}%, ${(boxBottom * 100).roundToInt()}%"
        val textW = labelTextPaint.measureText(label)
        val pillW = textW + dp(24f)
        val pillH = dp(28f)
        val labelCenterY = if (t > dp(70f)) t - dp(22f) else t + dp(24f)
        val pillRect = RectF(midX - pillW / 2f, labelCenterY - pillH / 2f, midX + pillW / 2f, labelCenterY + pillH / 2f)
        canvas.drawRoundRect(pillRect, pillH / 2f, pillH / 2f, labelBgPaint)
        canvas.drawRoundRect(pillRect, pillH / 2f, pillH / 2f, borderPaint.apply { strokeWidth = dp(1.2f) })
        borderPaint.strokeWidth = dp(2.5f)
        canvas.drawText(label, midX, labelCenterY + sp(4.2f), labelTextPaint)

        canvas.restore()
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        refreshScreenDimensions()
        val rx = event.rawX
        val ry = event.rawY

        val l = boxLeft * fullW
        val t = boxTop * fullH
        val r = boxRight * fullW
        val b = boxBottom * fullH
        val hitRadius = dp(34f)

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                lastRawX = rx
                lastRawY = ry
                dragMode = when {
                    hypot(rx - l, ry - t) <= hitRadius -> DragMode.TOP_LEFT
                    hypot(rx - r, ry - t) <= hitRadius -> DragMode.TOP_RIGHT
                    hypot(rx - l, ry - b) <= hitRadius -> DragMode.BOTTOM_LEFT
                    hypot(rx - r, ry - b) <= hitRadius -> DragMode.BOTTOM_RIGHT
                    abs(rx - l) <= hitRadius && ry in t..b -> DragMode.EDGE_LEFT
                    abs(rx - r) <= hitRadius && ry in t..b -> DragMode.EDGE_RIGHT
                    abs(ry - t) <= hitRadius && rx in l..r -> DragMode.EDGE_TOP
                    abs(ry - b) <= hitRadius && rx in l..r -> DragMode.EDGE_BOTTOM
                    rx in l..r && ry in t..b -> DragMode.MOVE
                    else -> DragMode.NONE
                }
                return dragMode != DragMode.NONE
            }

            MotionEvent.ACTION_MOVE -> {
                if (dragMode == DragMode.NONE) return false
                val dx = (rx - lastRawX) / fullW
                val dy = (ry - lastRawY) / fullH
                lastRawX = rx
                lastRawY = ry

                val minSpan = 0.14f
                when (dragMode) {
                    DragMode.TOP_LEFT -> {
                        boxLeft = (boxLeft + dx).coerceIn(0f, boxRight - minSpan)
                        boxTop = (boxTop + dy).coerceIn(0.04f, boxBottom - minSpan)
                    }
                    DragMode.TOP_RIGHT -> {
                        boxRight = (boxRight + dx).coerceIn(boxLeft + minSpan, 1f)
                        boxTop = (boxTop + dy).coerceIn(0.04f, boxBottom - minSpan)
                    }
                    DragMode.BOTTOM_LEFT -> {
                        boxLeft = (boxLeft + dx).coerceIn(0f, boxRight - minSpan)
                        boxBottom = (boxBottom + dy).coerceIn(boxTop + minSpan, 0.96f)
                    }
                    DragMode.BOTTOM_RIGHT -> {
                        boxRight = (boxRight + dx).coerceIn(boxLeft + minSpan, 1f)
                        boxBottom = (boxBottom + dy).coerceIn(boxTop + minSpan, 0.96f)
                    }
                    DragMode.EDGE_LEFT -> {
                        boxLeft = (boxLeft + dx).coerceIn(0f, boxRight - minSpan)
                    }
                    DragMode.EDGE_RIGHT -> {
                        boxRight = (boxRight + dx).coerceIn(boxLeft + minSpan, 1f)
                    }
                    DragMode.EDGE_TOP -> {
                        boxTop = (boxTop + dy).coerceIn(0.04f, boxBottom - minSpan)
                    }
                    DragMode.EDGE_BOTTOM -> {
                        boxBottom = (boxBottom + dy).coerceIn(boxTop + minSpan, 0.96f)
                    }
                    DragMode.MOVE -> {
                        val w = boxRight - boxLeft
                        val h = boxBottom - boxTop
                        val nl = (boxLeft + dx).coerceIn(0f, 1f - w)
                        val nt = (boxTop + dy).coerceIn(0.04f, 0.96f - h)
                        boxLeft = nl
                        boxTop = nt
                        boxRight = nl + w
                        boxBottom = nt + h
                    }
                    DragMode.NONE -> Unit
                }
                isAutoMode = false
                invalidate()
                return true
            }

            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (dragMode != DragMode.NONE) {
                    dragMode = DragMode.NONE
                    onBoxChanged(boxLeft, boxTop, boxRight, boxBottom)
                    invalidate()
                    return true
                }
            }
        }
        return false
    }

    private fun dp(value: Float): Float =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value, resources.displayMetrics)

    private fun sp(value: Float): Float =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, value, resources.displayMetrics)
}
