package com.example.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.util.DisplayMetrics
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowInsets
import android.view.WindowManager
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import com.example.MainActivity
import com.example.R
import com.example.model.BoardRect
import com.example.model.SolverState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.math.abs

class FloatingOverlayService : Service() {

    companion object {
        const val ACTION_STOP = "com.example.action.STOP_OVERLAY"
        const val ACTION_ENSURE_VISIBLE = "com.example.action.ENSURE_VISIBLE"
        const val ACTION_RECENTER = "com.example.action.RECENTER"
        private const val CHANNEL_ID = "arrow_solver_overlay"
        private const val NOTIFICATION_ID = 4101
        private const val WATCHDOG_INTERVAL_MS = 2000L
        private const val MAX_HIDDEN_FOR_CAPTURE_MS = 2500L
    }

    private lateinit var windowManager: WindowManager
    private var displayManager: DisplayManager? = null
    private var controlBarView: LinearLayout? = null
    private var controlBarParams: WindowManager.LayoutParams? = null
    private var expandedPanel: LinearLayout? = null
    private var expandedBg: GradientDrawable? = null
    private var minimizedChip: LinearLayout? = null
    private var minimizedBg: GradientDrawable? = null
    private var minimizedIconView: ImageView? = null
    private var minimizedStatusView: TextView? = null

    private var debugOverlayView: DebugBoardOverlayView? = null
    private var debugOverlayParams: WindowManager.LayoutParams? = null
    private var boxEditorView: BoxEditorOverlayView? = null
    private var boxEditorParams: WindowManager.LayoutParams? = null
    private var boxActionBarView: LinearLayout? = null
    private var boxActionBarParams: WindowManager.LayoutParams? = null
    private var statusTextView: TextView? = null
    private var analyzeButton: TextView? = null
    private var runPauseButton: TextView? = null
    private var toggleArrowsButton: TextView? = null
    private var autoFitStatusView: TextView? = null

    private var isMinimized = false
    private var isPassThroughActive = false
    private val locBuffer = IntArray(2)

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private val displayListener = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(displayId: Int) = Unit
        override fun onDisplayRemoved(displayId: Int) = Unit
        override fun onDisplayChanged(displayId: Int) {
            serviceScope.launch {
                ensureOverlayVisible(recenter = false)
            }
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
        displayManager = getSystemService(DISPLAY_SERVICE) as? DisplayManager
        createNotificationChannel()
        startForegroundCompat()
        setupOverlays()
        runCatching { displayManager?.registerDisplayListener(displayListener, null) }
        SolverController.registerControlBarPassThrough { passThrough ->
            setControlBarTouchable(!passThrough)
        }
        observeControllerState()
        startWatchdogLoop()
        SolverController.attachOverlayService(this)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            SolverController.stopSolving()
            stopSelf()
            return START_NOT_STICKY
        }
        startForegroundCompat()
        val recenter = intent?.action == ACTION_RECENTER
        ensureOverlayVisible(recenter = recenter)
        return START_STICKY
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        ensureOverlayVisible(recenter = false)
    }

    override fun onDestroy() {
        runCatching { displayManager?.unregisterDisplayListener(displayListener) }
        SolverController.registerControlBarPassThrough(null)
        SolverController.detachOverlayService(this)
        serviceScope.cancel()
        controlBarView?.let { runCatching { windowManager.removeViewImmediate(it) } }
        debugOverlayView?.let { runCatching { windowManager.removeViewImmediate(it) } }
        boxEditorView?.let { runCatching { windowManager.removeViewImmediate(it) } }
        boxActionBarView?.let { runCatching { windowManager.removeViewImmediate(it) } }
        controlBarView = null
        debugOverlayView = null
        boxEditorView = null
        boxActionBarView = null
        super.onDestroy()
    }

    private fun startForegroundCompat() {
        val notification = buildNotification()
        val fgsType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
        } else {
            0
        }
        ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, fgsType)
    }

    private fun setControlBarTouchable(touchable: Boolean) {
        val view = controlBarView ?: return
        val params = controlBarParams ?: return
        val wantPassThrough = !touchable
        if (isPassThroughActive == wantPassThrough) return
        isPassThroughActive = wantPassThrough
        params.flags = if (wantPassThrough) {
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        } else {
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
        }
        runCatching { windowManager.updateViewLayout(view, params) }
    }

    private fun publishControlBarBounds() {
        val view = controlBarView
        if (view == null || view.visibility != View.VISIBLE || view.width <= 0 || view.height <= 0) {
            SolverController.updateControlBarBounds(null)
            return
        }
        view.getLocationOnScreen(locBuffer)
        SolverController.updateControlBarBounds(
            BoardRect(
                left = locBuffer[0],
                top = locBuffer[1],
                right = locBuffer[0] + view.width,
                bottom = locBuffer[1] + view.height
            )
        )
    }

    private fun setupOverlays() {
        val overlayType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }

        // 1. Non-touchable directional arrow verification overlay
        val debugView = DebugBoardOverlayView(this).apply {
            visibility = View.GONE
        }
        val debugParams = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            overlayType,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                fitInsetsTypes = 0
            }
        }
        debugOverlayView = debugView
        debugOverlayParams = debugParams
        runCatching { windowManager.addView(debugView, debugParams) }

        // 2. Interactive Box Editor overlay (GONE unless user opens Box mode)
        val boxView = BoxEditorOverlayView(this) { left, top, right, bottom ->
            SolverController.updateManualBox(left, top, right, bottom)
        }.apply {
            visibility = View.GONE
        }
        val boxParams = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            overlayType,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                fitInsetsTypes = 0
            }
        }
        boxEditorView = boxView
        boxEditorParams = boxParams
        runCatching { windowManager.addView(boxView, boxParams) }

        // 3. Box Editor floating bottom action bar (Auto-Fit / Done / Analyze)
        val boxBar = buildBoxActionBar().apply {
            visibility = View.GONE
        }
        val boxBarParams = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            overlayType,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            y = dp(24)
        }
        boxActionBarView = boxBar
        boxActionBarParams = boxBarParams
        runCatching { windowManager.addView(boxBar, boxBarParams) }

        // 4. Draggable floating control hub (supports Expanded + Minimized states)
        val rootHub = buildControlHub()
        val pillParams = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            overlayType,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = dp(90)
            y = dp(44)
        }
        controlBarParams = pillParams
        attachDragListener(rootHub, pillParams)
        rootHub.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            clampControlBarPosition(recenter = false)
            publishControlBarBounds()
        }
        controlBarView = rootHub
        runCatching { windowManager.addView(rootHub, pillParams) }
    }

    private fun buildBoxActionBar(): LinearLayout {
        val ogNavy = Color.rgb(12, 24, 56)
        val ogBlue = Color.rgb(34, 123, 255)
        val ogSoftBlueBg = Color.rgb(235, 243, 255)
        val ogSoftPillBg = Color.rgb(238, 242, 248)

        val bg = GradientDrawable().apply {
            setColor(Color.argb(248, 255, 255, 255))
            cornerRadius = dp(24).toFloat()
            setStroke(dp(1.25f).toInt(), Color.rgb(203, 213, 225))
        }

        val container = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = bg
            setPadding(dp(10), dp(7), dp(10), dp(7))
            elevation = dp(8).toFloat()
        }

        val autoFitBtn = createPillTextButton(
            label = "Auto-Fit",
            bgColor = ogSoftBlueBg,
            textColor = ogBlue,
            minHeightDp = 40
        ) {
            if (SolverController.shouldIgnoreOverlayClick()) return@createPillTextButton
            autoFitStatusView?.text = "Fitting…"
            SolverController.updateConfigAndPersist { it.copy(autoResizeBox = true) }
            SolverController.requestAutoFitBox {
                autoFitStatusView?.text = "Auto-Fit"
            }
        }
        autoFitStatusView = autoFitBtn
        container.addView(autoFitBtn)

        val doneBtn = createPillTextButton(
            label = "Done",
            bgColor = ogSoftPillBg,
            textColor = ogNavy,
            minHeightDp = 40
        ) {
            if (SolverController.shouldIgnoreOverlayClick()) return@createPillTextButton
            SolverController.closeBoxEditor()
        }
        container.addView(doneBtn)

        val analyzeBoxBtn = createPillTextButton(
            label = "Analyze",
            bgColor = ogBlue,
            textColor = Color.WHITE,
            minHeightDp = 40
        ) {
            if (SolverController.shouldIgnoreOverlayClick()) return@createPillTextButton
            SolverController.analyzeSelectedBox()
        }
        container.addView(analyzeBoxBtn)

        return container
    }

    private fun buildControlHub(): LinearLayout {
        val ogNavy = Color.rgb(12, 24, 56)
        val ogSlate = Color.rgb(71, 85, 105)
        val ogBlue = Color.rgb(34, 123, 255)
        val ogSoftBlueBg = Color.rgb(235, 243, 255)
        val ogSoftPillBg = Color.rgb(238, 242, 248)
        val ogBorder = Color.rgb(209, 219, 232)
        val ogEmerald = Color.rgb(16, 185, 129)
        val ogCoral = Color.rgb(239, 68, 68)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }

        // Expanded compact 2-row floating pod styled like the OG white & navy game UI
        val bg = GradientDrawable().apply {
            setColor(Color.argb(248, 255, 255, 255))
            cornerRadius = dp(18).toFloat()
            setStroke(dp(1.25f).toInt(), ogBorder)
        }
        expandedBg = bg

        val expanded = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = bg
            setPadding(dp(9), dp(6), dp(7), dp(7))
            elevation = dp(8).toFloat()
        }

        // Top row: drag handle + status + Analyze button + Minimize + Close
        val topRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        val dragIcon = ImageView(this).apply {
            setImageResource(android.R.drawable.ic_menu_sort_by_size)
            setColorFilter(ogNavy)
            contentDescription = "Drag floating controls"
            layoutParams = LinearLayout.LayoutParams(dp(16), dp(16)).apply {
                marginEnd = dp(5)
            }
        }
        topRow.addView(dragIcon)

        val statusTv = TextView(this).apply {
            text = "Ready"
            setTextColor(ogNavy)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                marginEnd = dp(8)
            }
        }
        statusTextView = statusTv
        topRow.addView(statusTv)

        val analyzeBtn = createPillTextButton(
            label = "Analyze",
            bgColor = ogBlue,
            textColor = Color.WHITE,
            minHeightDp = 38,
            padH = 11,
            padV = 6
        ) {
            if (SolverController.shouldIgnoreOverlayClick()) return@createPillTextButton
            SolverController.analyzeSelectedBox()
        }
        analyzeButton = analyzeBtn
        topRow.addView(analyzeBtn)

        val minBtn = createCompactTextAction(
            label = "—",
            textColor = ogSlate,
            bgColor = ogSoftPillBg,
            contentDesc = "Minimize floating controls",
            sizeDp = 38
        ) {
            if (SolverController.shouldIgnoreOverlayClick()) return@createCompactTextAction
            setMinimized(true)
        }
        topRow.addView(minBtn)

        val closeBtn = createActionButton(
            iconRes = android.R.drawable.ic_menu_close_clear_cancel,
            tintColor = ogCoral,
            bgColor = Color.rgb(254, 226, 226),
            contentDesc = "Close overlay",
            sizeDp = 38
        ) {
            if (SolverController.shouldIgnoreOverlayClick()) return@createActionButton
            SolverController.stopSolving()
            stopSelf()
        }
        topRow.addView(closeBtn)
        expanded.addView(topRow)

        // Second row: Box + Run/Pause + Stop + Arrows/Hide toggle
        val actionRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = dp(5)
            }
        }

        val boxBtn = createPillTextButton(
            label = "Box",
            bgColor = ogSoftBlueBg,
            textColor = ogBlue,
            minHeightDp = 38,
            padH = 11,
            padV = 6
        ) {
            if (SolverController.shouldIgnoreOverlayClick()) return@createPillTextButton
            SolverController.openBoxEditor()
        }
        actionRow.addView(boxBtn)

        val runBtn = createPillTextButton(
            label = "▶ Run",
            bgColor = ogEmerald,
            textColor = Color.WHITE,
            minHeightDp = 38,
            padH = 12,
            padV = 6
        ) {
            if (SolverController.shouldIgnoreOverlayClick()) return@createPillTextButton
            SolverController.startOrResumeSolving()
        }
        runPauseButton = runBtn
        actionRow.addView(runBtn)

        val stopBtn = createPillTextButton(
            label = "Stop",
            bgColor = ogSoftPillBg,
            textColor = ogNavy,
            minHeightDp = 38,
            padH = 11,
            padV = 6
        ) {
            if (SolverController.shouldIgnoreOverlayClick()) return@createPillTextButton
            SolverController.stopSolving()
        }
        actionRow.addView(stopBtn)

        val arrowsBtn = createPillTextButton(
            label = "Hide",
            bgColor = ogSoftPillBg,
            textColor = ogNavy,
            minHeightDp = 38,
            padH = 11,
            padV = 6
        ) {
            if (SolverController.shouldIgnoreOverlayClick()) return@createPillTextButton
            SolverController.togglePreviewPlanVisible()
        }
        toggleArrowsButton = arrowsBtn
        actionRow.addView(arrowsBtn)

        expanded.addView(actionRow)
        expandedPanel = expanded
        root.addView(expanded)

        // Tiny OG-aesthetic minimized pill (no pause button; tap opens expanded menu)
        val minBg = GradientDrawable().apply {
            setColor(Color.argb(246, 241, 245, 249))
            cornerRadius = dp(15f)
            setStroke(dp(1.1f).toInt(), ogBorder)
        }
        minimizedBg = minBg
        val chip = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = minBg
            setPadding(dp(9), dp(4), dp(10), dp(4))
            elevation = dp(4).toFloat()
            visibility = View.GONE
            isClickable = false
            isFocusable = false
        }
        val chipIcon = ImageView(this).apply {
            setImageResource(com.example.R.drawable.ic_overlay_box)
            setColorFilter(ogNavy)
            contentDescription = "Expand solver controls"
            layoutParams = LinearLayout.LayoutParams(dp(13), dp(13)).apply {
                marginEnd = dp(5)
            }
        }
        minimizedIconView = chipIcon
        chip.addView(chipIcon)

        val minStatus = TextView(this).apply {
            text = "Ready"
            setTextColor(ogNavy)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }
        minimizedStatusView = minStatus
        chip.addView(minStatus)

        minimizedChip = chip
        root.addView(chip)

        return root
    }

    private fun setMinimized(minimized: Boolean) {
        isMinimized = minimized
        SolverController.setOverlayMinimized(minimized)
        expandedPanel?.visibility = if (minimized) View.GONE else View.VISIBLE
        minimizedChip?.visibility = if (minimized) View.VISIBLE else View.GONE
        controlBarView?.post {
            clampControlBarPosition(recenter = false)
            publishControlBarBounds()
        }
    }

    private fun buildRipplePillDrawable(bgColor: Int, radiusDp: Float = 15f): RippleDrawable {
        val content = GradientDrawable().apply {
            setColor(bgColor)
            cornerRadius = dp(radiusDp)
        }
        val mask = GradientDrawable().apply {
            setColor(Color.WHITE)
            cornerRadius = dp(radiusDp)
        }
        return RippleDrawable(
            ColorStateList.valueOf(Color.argb(60, 12, 24, 56)),
            content,
            mask
        )
    }

    private fun createPillTextButton(
        label: String,
        bgColor: Int,
        textColor: Int,
        minHeightDp: Int = 38,
        padH: Int = 11,
        padV: Int = 6,
        onClick: () -> Unit
    ): TextView {
        return TextView(this).apply {
            text = label
            setTextColor(textColor)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            background = buildRipplePillDrawable(bgColor, 15f)
            gravity = Gravity.CENTER
            minHeight = dp(minHeightDp)
            setPadding(dp(padH), dp(padV), dp(padH), dp(padV))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                marginStart = dp(2.5f).toInt()
                marginEnd = dp(2.5f).toInt()
            }
            setOnClickListener { onClick() }
        }
    }

    private fun createCompactTextAction(
        label: String,
        textColor: Int,
        bgColor: Int,
        contentDesc: String,
        sizeDp: Int = 38,
        onClick: () -> Unit
    ): TextView {
        val touchSize = dp(sizeDp)
        return TextView(this).apply {
            text = label
            setTextColor(textColor)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            background = buildRipplePillDrawable(bgColor, 19f)
            gravity = Gravity.CENTER
            contentDescription = contentDesc
            layoutParams = LinearLayout.LayoutParams(touchSize, touchSize).apply {
                marginStart = dp(3)
            }
            setOnClickListener { onClick() }
        }
    }

    private fun createActionButton(
        iconRes: Int,
        tintColor: Int,
        bgColor: Int,
        contentDesc: String,
        sizeDp: Int = 38,
        onClick: () -> Unit
    ): ImageButton {
        val touchSize = dp(sizeDp)
        return ImageButton(this).apply {
            setImageResource(iconRes)
            setColorFilter(tintColor)
            background = buildRipplePillDrawable(bgColor, 19f)
            contentDescription = contentDesc
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            setPadding(dp(9), dp(9), dp(9), dp(9))
            layoutParams = LinearLayout.LayoutParams(touchSize, touchSize).apply {
                marginStart = dp(3)
            }
            setOnClickListener { onClick() }
        }
    }

    private fun attachDragListener(view: View, params: WindowManager.LayoutParams) {
        var initialX = 0
        var initialY = 0
        var initialTouchX = 0f
        var initialTouchY = 0f
        var moved = false
        val touchSlop = ViewConfiguration.get(this).scaledTouchSlop

        view.setOnTouchListener { _, event ->
            if (isPassThroughActive) return@setOnTouchListener false
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    initialX = params.x
                    initialY = params.y
                    initialTouchX = event.rawX
                    initialTouchY = event.rawY
                    moved = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - initialTouchX
                    val dy = event.rawY - initialTouchY
                    if (abs(dx) > touchSlop || abs(dy) > touchSlop) {
                        moved = true
                    }
                    if (moved) {
                        params.x = initialX + dx.toInt()
                        params.y = initialY + dy.toInt()
                        clampControlBarPosition(recenter = false, forceUpdate = true)
                        publishControlBarBounds()
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (!moved && isMinimized) {
                        if (!SolverController.shouldIgnoreOverlayClick()) {
                            setMinimized(false)
                        }
                    }
                    clampControlBarPosition(recenter = false)
                    publishControlBarBounds()
                    true
                }
                else -> false
            }
        }
    }

    fun ensureOverlayVisible(recenter: Boolean) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            serviceScope.launch { ensureOverlayVisible(recenter) }
            return
        }
        ensureOverlaysAttached()
        if (recenter) {
            setMinimized(false)
            SolverController.resetTransientOverlayFlags()
        } else {
            val hiddenSince = SolverController.hiddenForCaptureSinceUptimeMs
            if (SolverController.overlayHiddenForCapture.value &&
                hiddenSince > 0L &&
                (SystemClock.uptimeMillis() - hiddenSince) > MAX_HIDDEN_FOR_CAPTURE_MS
            ) {
                SolverController.setOverlayHiddenForCapture(false)
            }
        }
        if (!SolverController.isNearOverlayTapActive && isPassThroughActive) {
            setControlBarTouchable(true)
        }
        if (!SolverController.overlayHiddenForCapture.value && !SolverController.isEditingBox.value) {
            controlBarView?.visibility = View.VISIBLE
            controlBarView?.alpha = 1f
            clampControlBarPosition(recenter = recenter, forceUpdate = recenter)
            controlBarView?.post { publishControlBarBounds() }
        }
    }

    private fun ensureOverlaysAttached() {
        val dv = debugOverlayView
        val dpParams = debugOverlayParams
        val bv = boxEditorView
        val bpParams = boxEditorParams
        val bab = boxActionBarView
        val babParams = boxActionBarParams
        val cb = controlBarView
        val cbParams = controlBarParams
        if (dv == null || dpParams == null || bv == null || bpParams == null ||
            bab == null || babParams == null || cb == null || cbParams == null
        ) {
            setupOverlays()
            return
        }
        if (!dv.isAttachedToWindow) runCatching { windowManager.addView(dv, dpParams) }
        if (!bv.isAttachedToWindow) runCatching { windowManager.addView(bv, bpParams) }
        if (!bab.isAttachedToWindow) runCatching { windowManager.addView(bab, babParams) }
        if (!cb.isAttachedToWindow) runCatching { windowManager.addView(cb, cbParams) }
    }

    private fun currentDisplayBounds(): Pair<Int, Int> {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val metrics = windowManager.currentWindowMetrics
            val insets = metrics.windowInsets.getInsetsIgnoringVisibility(
                WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout()
            )
            val w = (metrics.bounds.width() - insets.left - insets.right).coerceAtLeast(320)
            val h = (metrics.bounds.height() - insets.top - insets.bottom).coerceAtLeast(320)
            w to h
        } else {
            val dm = DisplayMetrics()
            @Suppress("DEPRECATION")
            windowManager.defaultDisplay.getMetrics(dm)
            dm.widthPixels.coerceAtLeast(320) to dm.heightPixels.coerceAtLeast(320)
        }
    }

    private fun clampControlBarPosition(recenter: Boolean, forceUpdate: Boolean = false) {
        val view = controlBarView ?: return
        val params = controlBarParams ?: return
        val (availW, availH) = currentDisplayBounds()
        val viewW = (if (view.width > 0) view.width else view.measuredWidth).takeIf { it > 0 } ?: dp(180)
        val viewH = (if (view.height > 0) view.height else view.measuredHeight).takeIf { it > 0 } ?: dp(64)
        val pad = dp(8)
        val maxX = (availW - viewW - pad).coerceAtLeast(pad)
        val maxY = (availH - viewH - pad).coerceAtLeast(pad)
        val targetX = if (recenter) dp(90).coerceIn(pad, maxX) else params.x.coerceIn(pad, maxX)
        val targetY = if (recenter) dp(44).coerceIn(pad, maxY) else params.y.coerceIn(pad, maxY)
        val changed = params.x != targetX || params.y != targetY
        params.x = targetX
        params.y = targetY
        if ((changed || forceUpdate) && view.isAttachedToWindow) {
            runCatching { windowManager.updateViewLayout(view, params) }
        }
    }

    private fun startWatchdogLoop() {
        serviceScope.launch {
            while (isActive) {
                delay(WATCHDOG_INTERVAL_MS)
                runCatching {
                    val hiddenSince = SolverController.hiddenForCaptureSinceUptimeMs
                    if (SolverController.overlayHiddenForCapture.value &&
                        hiddenSince > 0L &&
                        (SystemClock.uptimeMillis() - hiddenSince) > MAX_HIDDEN_FOR_CAPTURE_MS
                    ) {
                        SolverController.setOverlayHiddenForCapture(false)
                    }
                    if (!SolverController.isNearOverlayTapActive && isPassThroughActive) {
                        setControlBarTouchable(true)
                    }
                    ensureOverlaysAttached()
                    if (!SolverController.overlayHiddenForCapture.value && !SolverController.isEditingBox.value) {
                        if (controlBarView?.visibility != View.VISIBLE) {
                            controlBarView?.visibility = View.VISIBLE
                        }
                        if (controlBarView?.alpha != 1f) {
                            controlBarView?.alpha = 1f
                        }
                        clampControlBarPosition(recenter = false)
                        publishControlBarBounds()
                    }
                }
            }
        }
    }

    private fun observeControllerState() {
        serviceScope.launch {
            combine(
                SolverController.solverState,
                SolverController.overlayHiddenForCapture,
                SolverController.lastSolvePlan,
                SolverController.config,
                SolverController.isEditingBox,
                SolverController.previewPlanVisible
            ) { values ->
                @Suppress("UNCHECKED_CAST")
                OverlayUiSnapshot(
                    state = values[0] as SolverState,
                    hidden = values[1] as Boolean,
                    plan = values[2] as com.example.model.SolvePlan?,
                    config = values[3] as com.example.model.SolverConfig,
                    editingBox = values[4] as Boolean,
                    previewVisible = values[5] as Boolean
                )
            }.collect { (state, hidden, plan, config, editingBox, previewVisible) ->
                try {
                    ensureOverlaysAttached()
                    if (hidden) {
                        controlBarView?.visibility = View.INVISIBLE
                        debugOverlayView?.visibility = View.INVISIBLE
                        boxEditorView?.visibility = View.INVISIBLE
                        boxActionBarView?.visibility = View.INVISIBLE
                        SolverController.updateControlBarBounds(null)
                    } else if (editingBox) {
                        controlBarView?.visibility = View.GONE
                        debugOverlayView?.visibility = View.GONE
                        boxEditorView?.visibility = View.VISIBLE
                        boxActionBarView?.visibility = View.VISIBLE
                        SolverController.updateControlBarBounds(null)
                    boxEditorView?.updateBox(
                        left = config.boxLeft,
                        top = config.boxTop,
                        right = config.boxRight,
                        bottom = config.boxBottom,
                        autoResize = config.autoResizeBox
                    )
                } else {
                    controlBarView?.visibility = View.VISIBLE
                    controlBarView?.alpha = 1f
                    boxEditorView?.visibility = View.GONE
                    boxActionBarView?.visibility = View.GONE
                    val allowDebugForState = state is SolverState.Analyzed ||
                        state is SolverState.Executing ||
                        (config.showDebugOverlay && state is SolverState.Idle)
                    val showArrows = allowDebugForState && previewVisible && plan != null
                    debugOverlayView?.visibility = if (showArrows) View.VISIBLE else View.GONE
                    controlBarView?.post {
                        clampControlBarPosition(recenter = false)
                        publishControlBarBounds()
                    }
                }

                val currentStep = (state as? SolverState.Executing)?.currentStep ?: -1
                debugOverlayView?.updatePlan(plan, currentStep)

                val ogNavy = Color.rgb(12, 24, 56)
                val ogBlue = Color.rgb(34, 123, 255)
                val ogSoftBlueBg = Color.rgb(235, 243, 255)
                val ogSoftPillBg = Color.rgb(238, 242, 248)
                val ogBorder = Color.rgb(209, 219, 232)
                val emeraldAccent = Color.rgb(16, 185, 129)
                val amberAccent = Color.rgb(245, 158, 11)
                val coralAccent = Color.rgb(239, 68, 68)

                toggleArrowsButton?.apply {
                    alpha = if (plan != null) 1f else 0.55f
                    text = if (previewVisible) "Hide" else "Arrows"
                    background = buildRipplePillDrawable(
                        if (previewVisible) ogSoftBlueBg else ogSoftPillBg,
                        15f
                    )
                    setTextColor(if (previewVisible) ogBlue else ogNavy)
                }

                fun applyAccentTheme(borderColor: Int, iconTint: Int = ogNavy) {
                    expandedBg?.setStroke(dp(1.25f).toInt(), borderColor)
                    minimizedBg?.setStroke(dp(1.15f).toInt(), borderColor)
                    minimizedIconView?.setColorFilter(iconTint)
                }

                when (state) {
                    is SolverState.Idle -> {
                        statusTextView?.text = "Ready"
                        minimizedStatusView?.text = "Ready"
                        runPauseButton?.text = "▶ Run"
                        runPauseButton?.background = buildRipplePillDrawable(emeraldAccent, 15f)
                        runPauseButton?.setTextColor(Color.WHITE)
                        analyzeButton?.isEnabled = true
                        applyAccentTheme(ogBorder, ogNavy)
                    }
                    is SolverState.Capturing -> {
                        statusTextView?.text = "Capture…"
                        minimizedStatusView?.text = "Scan…"
                        runPauseButton?.text = "❚❚ Pause"
                        runPauseButton?.background = buildRipplePillDrawable(amberAccent, 15f)
                        runPauseButton?.setTextColor(Color.WHITE)
                        analyzeButton?.isEnabled = false
                        applyAccentTheme(ogBlue, ogBlue)
                    }
                    is SolverState.Analyzing -> {
                        statusTextView?.text = "Scanning…"
                        minimizedStatusView?.text = "Scan…"
                        runPauseButton?.text = "❚❚ Pause"
                        runPauseButton?.background = buildRipplePillDrawable(amberAccent, 15f)
                        runPauseButton?.setTextColor(Color.WHITE)
                        analyzeButton?.isEnabled = false
                        applyAccentTheme(ogBlue, ogBlue)
                    }
                    is SolverState.Analyzed -> {
                        val badge = if (state.unresolvedCount == 0) {
                            "${state.arrowCount} OK"
                        } else {
                            "${state.arrowCount} (${state.unresolvedCount}?)"
                        }
                        statusTextView?.text = badge
                        minimizedStatusView?.text = "${state.arrowCount}"
                        runPauseButton?.text = "▶ Run All"
                        runPauseButton?.background = buildRipplePillDrawable(emeraldAccent, 15f)
                        runPauseButton?.setTextColor(Color.WHITE)
                        analyzeButton?.isEnabled = true
                        applyAccentTheme(emeraldAccent, emeraldAccent)
                    }
                    is SolverState.Executing -> {
                        val prog = "${state.currentStep}/${state.totalSteps}"
                        statusTextView?.text = prog
                        minimizedStatusView?.text = prog
                        runPauseButton?.text = "❚❚ Pause"
                        runPauseButton?.background = buildRipplePillDrawable(amberAccent, 15f)
                        runPauseButton?.setTextColor(Color.WHITE)
                        analyzeButton?.isEnabled = false
                        applyAccentTheme(ogBlue, ogBlue)
                    }
                    is SolverState.Paused -> {
                        val isGameNeeded = state.reason.contains("Arrow Puzzle", ignoreCase = true)
                        val isMenuStop = state.reason.contains("Menu", ignoreCase = true) ||
                            state.reason.contains("exited", ignoreCase = true)
                        val isPopup = state.reason.contains("Popup", ignoreCase = true) ||
                            state.reason.contains("Dialog", ignoreCase = true) ||
                            state.reason.contains("Lives", ignoreCase = true) ||
                            state.reason.contains("Ad ", ignoreCase = true)
                        val (statusLabel, chipLabel) = when {
                            isGameNeeded -> "Open Game" to "Game?"
                            isMenuStop -> "Menu Stop" to "Menu"
                            isPopup -> "Popup Stop" to "Popup"
                            else -> "Paused (${state.totalSteps})" to "Paused"
                        }
                        statusTextView?.text = statusLabel
                        minimizedStatusView?.text = chipLabel
                        runPauseButton?.text = "▶ Resume"
                        runPauseButton?.background = buildRipplePillDrawable(emeraldAccent, 15f)
                        runPauseButton?.setTextColor(Color.WHITE)
                        applyAccentTheme(amberAccent, amberAccent)
                        analyzeButton?.isEnabled = true
                    }
                    is SolverState.Completed -> {
                        statusTextView?.text = "Done"
                        minimizedStatusView?.text = "Done"
                        runPauseButton?.text = "▶ Run"
                        runPauseButton?.background = buildRipplePillDrawable(emeraldAccent, 15f)
                        runPauseButton?.setTextColor(Color.WHITE)
                        analyzeButton?.isEnabled = true
                        applyAccentTheme(emeraldAccent, emeraldAccent)
                    }
                    is SolverState.Error -> {
                        statusTextView?.text = "Retry"
                        minimizedStatusView?.text = "Retry"
                        runPauseButton?.text = "▶ Run"
                        runPauseButton?.background = buildRipplePillDrawable(emeraldAccent, 15f)
                        runPauseButton?.setTextColor(Color.WHITE)
                        analyzeButton?.isEnabled = true
                        applyAccentTheme(coralAccent, coralAccent)
                    }
                }
                } catch (ce: CancellationException) {
                    throw ce
                } catch (_: Throwable) {
                    // Keep state collector alive across transient WindowManager transitions
                }
            }
        }
    }

    private data class OverlayUiSnapshot(
        val state: SolverState,
        val hidden: Boolean,
        val plan: com.example.model.SolvePlan?,
        val config: com.example.model.SolverConfig,
        val editingBox: Boolean,
        val previewVisible: Boolean
    )

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                getString(R.string.overlay_channel_name),
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = getString(R.string.overlay_channel_description)
            }
            val nm = getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(channel)
        }
    }

    private fun buildNotification(): Notification {
        val openAppIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE
        )
        val stopIntent = PendingIntent.getService(
            this,
            1,
            Intent(this, FloatingOverlayService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle(getString(R.string.overlay_notification_title))
            .setContentText(getString(R.string.overlay_notification_text))
            .setContentIntent(openAppIntent)
            .setOngoing(true)
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, "Stop", stopIntent)
            .build()
    }

    private fun dp(value: Int): Int {
        return TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            value.toFloat(),
            resources.displayMetrics
        ).toInt()
    }

    private fun dp(value: Float): Float {
        return TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            value,
            resources.displayMetrics
        )
    }
}
