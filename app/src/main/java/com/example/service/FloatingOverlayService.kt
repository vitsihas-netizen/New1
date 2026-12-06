package com.example.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.IBinder
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.app.NotificationCompat
import com.example.MainActivity
import com.example.R
import com.example.model.BoardRect
import com.example.model.SolverState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlin.math.abs

class FloatingOverlayService : Service() {

    companion object {
        const val ACTION_STOP = "com.example.action.STOP_OVERLAY"
        private const val CHANNEL_ID = "arrow_solver_overlay"
        private const val NOTIFICATION_ID = 4101
    }

    private lateinit var windowManager: WindowManager
    private var controlBarView: LinearLayout? = null
    private var controlBarParams: WindowManager.LayoutParams? = null
    private var expandedPanel: LinearLayout? = null
    private var minimizedChip: LinearLayout? = null
    private var minimizedStatusView: TextView? = null

    private var debugOverlayView: DebugBoardOverlayView? = null
    private var boxEditorView: BoxEditorOverlayView? = null
    private var boxActionBarView: LinearLayout? = null
    private var statusTextView: TextView? = null
    private var analyzeButton: TextView? = null
    private var runPauseButton: TextView? = null
    private var toggleArrowsButton: TextView? = null
    private var autoFitStatusView: TextView? = null

    private var isMinimized = false
    private var isPassThroughActive = false
    private val locBuffer = IntArray(2)

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
        createNotificationChannel()
        startForeground(NOTIFICATION_ID, buildNotification())
        setupOverlays()
        SolverController.registerControlBarPassThrough { passThrough ->
            setControlBarTouchable(!passThrough)
        }
        observeControllerState()
        SolverController.setOverlayRunning(true)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            SolverController.stopSolving()
            stopSelf()
            return START_NOT_STICKY
        }
        return START_STICKY
    }

    override fun onDestroy() {
        SolverController.registerControlBarPassThrough(null)
        SolverController.setOverlayRunning(false)
        serviceScope.cancel()
        controlBarView?.let { runCatching { windowManager.removeView(it) } }
        debugOverlayView?.let { runCatching { windowManager.removeView(it) } }
        boxEditorView?.let { runCatching { windowManager.removeView(it) } }
        boxActionBarView?.let { runCatching { windowManager.removeView(it) } }
        super.onDestroy()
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
        windowManager.addView(debugView, debugParams)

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
        windowManager.addView(boxView, boxParams)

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
        windowManager.addView(boxBar, boxBarParams)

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
            x = dp(16)
            y = dp(48)
        }
        controlBarParams = pillParams
        attachDragListener(rootHub, pillParams)
        rootHub.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            publishControlBarBounds()
        }
        controlBarView = rootHub
        windowManager.addView(rootHub, pillParams)
    }

    private fun buildBoxActionBar(): LinearLayout {
        val bg = GradientDrawable().apply {
            setColor(Color.argb(242, 11, 19, 43))
            cornerRadius = dp(26).toFloat()
            setStroke(dp(1), Color.argb(200, 34, 211, 238))
        }

        val container = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = bg
            setPadding(dp(12), dp(8), dp(12), dp(8))
            elevation = dp(10).toFloat()
        }

        val autoFitBtn = createPillTextButton(
            label = "Auto-Fit",
            bgColor = Color.argb(45, 34, 211, 238),
            textColor = Color.rgb(34, 211, 238)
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
            bgColor = Color.argb(40, 148, 163, 184),
            textColor = Color.WHITE
        ) {
            if (SolverController.shouldIgnoreOverlayClick()) return@createPillTextButton
            SolverController.closeBoxEditor()
        }
        container.addView(doneBtn)

        val analyzeBoxBtn = createPillTextButton(
            label = "Analyze",
            bgColor = Color.rgb(34, 211, 238),
            textColor = Color.rgb(6, 11, 24)
        ) {
            if (SolverController.shouldIgnoreOverlayClick()) return@createPillTextButton
            SolverController.analyzeSelectedBox()
        }
        container.addView(analyzeBoxBtn)

        return container
    }

    private fun buildControlHub(): LinearLayout {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }

        // Expanded compact 2-row floating pod
        val bg = GradientDrawable().apply {
            setColor(Color.argb(238, 11, 19, 43))
            cornerRadius = dp(20).toFloat()
            setStroke(dp(1), Color.argb(190, 34, 211, 238))
        }

        val expanded = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = bg
            setPadding(dp(10), dp(6), dp(8), dp(8))
            elevation = dp(10).toFloat()
        }

        // Top row: drag handle + status + Analyze button + Minimize + Close
        val topRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        val dragIcon = ImageView(this).apply {
            setImageResource(android.R.drawable.ic_menu_sort_by_size)
            setColorFilter(Color.rgb(34, 211, 238))
            contentDescription = "Drag floating controls"
            layoutParams = LinearLayout.LayoutParams(dp(18), dp(18)).apply {
                marginEnd = dp(6)
            }
        }
        topRow.addView(dragIcon)

        val statusTv = TextView(this).apply {
            text = "Ready"
            setTextColor(Color.WHITE)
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
            bgColor = Color.rgb(34, 211, 238),
            textColor = Color.rgb(6, 11, 24),
            minHeightDp = 34,
            padH = 11,
            padV = 5
        ) {
            if (SolverController.shouldIgnoreOverlayClick()) return@createPillTextButton
            SolverController.analyzeSelectedBox()
        }
        analyzeButton = analyzeBtn
        topRow.addView(analyzeBtn)

        val minBtn = createCompactTextAction(
            label = "—",
            textColor = Color.rgb(148, 163, 184),
            contentDesc = "Minimize floating controls"
        ) {
            if (SolverController.shouldIgnoreOverlayClick()) return@createCompactTextAction
            setMinimized(true)
        }
        topRow.addView(minBtn)

        val closeBtn = createActionButton(
            iconRes = android.R.drawable.ic_menu_close_clear_cancel,
            tintColor = Color.rgb(244, 63, 94),
            contentDesc = "Close overlay",
            sizeDp = 36
        ) {
            if (SolverController.shouldIgnoreOverlayClick()) return@createActionButton
            SolverController.stopSolving()
            stopSelf()
        }
        topRow.addView(closeBtn)
        expanded.addView(topRow)

        // Second row: Select Box + Run All / Pause + Stop + Arrows preview toggle
        val actionRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = dp(6)
            }
        }

        val boxBtn = createPillTextButton(
            label = "Box",
            bgColor = Color.argb(40, 34, 211, 238),
            textColor = Color.rgb(34, 211, 238),
            minHeightDp = 34,
            padH = 10,
            padV = 5
        ) {
            if (SolverController.shouldIgnoreOverlayClick()) return@createPillTextButton
            SolverController.openBoxEditor()
        }
        actionRow.addView(boxBtn)

        val runBtn = createPillTextButton(
            label = "▶ Run",
            bgColor = Color.rgb(16, 185, 129),
            textColor = Color.rgb(6, 11, 24),
            minHeightDp = 34,
            padH = 12,
            padV = 5
        ) {
            if (SolverController.shouldIgnoreOverlayClick()) return@createPillTextButton
            SolverController.startOrResumeSolving()
        }
        runPauseButton = runBtn
        actionRow.addView(runBtn)

        val stopBtn = createPillTextButton(
            label = "Stop",
            bgColor = Color.argb(42, 245, 158, 11),
            textColor = Color.rgb(245, 158, 11),
            minHeightDp = 34,
            padH = 10,
            padV = 5
        ) {
            if (SolverController.shouldIgnoreOverlayClick()) return@createPillTextButton
            SolverController.stopSolving()
        }
        actionRow.addView(stopBtn)

        val arrowsBtn = createPillTextButton(
            label = "Arrows",
            bgColor = Color.argb(38, 148, 163, 184),
            textColor = Color.rgb(226, 232, 240),
            minHeightDp = 34,
            padH = 10,
            padV = 5
        ) {
            if (SolverController.shouldIgnoreOverlayClick()) return@createPillTextButton
            SolverController.togglePreviewPlanVisible()
        }
        toggleArrowsButton = arrowsBtn
        actionRow.addView(arrowsBtn)

        expanded.addView(actionRow)
        expandedPanel = expanded
        root.addView(expanded)

        // Minimized floating bubble (compact draggable chip)
        val minBg = GradientDrawable().apply {
            setColor(Color.argb(240, 11, 19, 43))
            cornerRadius = dp(24f)
            setStroke(dp(1.5f).toInt(), Color.rgb(34, 211, 238))
        }
        val chip = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = minBg
            setPadding(dp(10), dp(6), dp(12), dp(6))
            elevation = dp(10).toFloat()
            visibility = View.GONE
            setOnClickListener {
                if (SolverController.shouldIgnoreOverlayClick()) return@setOnClickListener
                setMinimized(false)
            }
        }
        val chipIcon = ImageView(this).apply {
            setImageResource(com.example.R.drawable.ic_overlay_box)
            setColorFilter(Color.rgb(34, 211, 238))
            contentDescription = "Expand solver controls"
            layoutParams = LinearLayout.LayoutParams(dp(18), dp(18)).apply {
                marginEnd = dp(6)
            }
        }
        chip.addView(chipIcon)

        val minStatus = TextView(this).apply {
            text = "Solver"
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setTypeface(typeface, android.graphics.Typeface.BOLD)
        }
        minimizedStatusView = minStatus
        chip.addView(minStatus)

        minimizedChip = chip
        root.addView(chip)

        return root
    }

    private fun setMinimized(minimized: Boolean) {
        isMinimized = minimized
        expandedPanel?.visibility = if (minimized) View.GONE else View.VISIBLE
        minimizedChip?.visibility = if (minimized) View.VISIBLE else View.GONE
        controlBarView?.post { publishControlBarBounds() }
    }

    private fun createPillTextButton(
        label: String,
        bgColor: Int,
        textColor: Int,
        minHeightDp: Int = 40,
        padH: Int = 14,
        padV: Int = 8,
        onClick: () -> Unit
    ): TextView {
        val bg = GradientDrawable().apply {
            setColor(bgColor)
            cornerRadius = dp(18).toFloat()
        }
        return TextView(this).apply {
            text = label
            setTextColor(textColor)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            background = bg
            gravity = Gravity.CENTER
            minHeight = dp(minHeightDp)
            setPadding(dp(padH), dp(padV), dp(padH), dp(padV))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                marginStart = dp(3)
                marginEnd = dp(3)
            }
            setOnClickListener { onClick() }
        }
    }

    private fun createCompactTextAction(
        label: String,
        textColor: Int,
        contentDesc: String,
        onClick: () -> Unit
    ): TextView {
        return TextView(this).apply {
            text = label
            setTextColor(textColor)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            gravity = Gravity.CENTER
            contentDescription = contentDesc
            layoutParams = LinearLayout.LayoutParams(dp(34), dp(34)).apply {
                marginStart = dp(2)
            }
            setOnClickListener { onClick() }
        }
    }

    private fun createActionButton(
        iconRes: Int,
        tintColor: Int,
        contentDesc: String,
        sizeDp: Int = 42,
        onClick: () -> Unit
    ): ImageButton {
        val touchSize = dp(sizeDp)
        return ImageButton(this).apply {
            setImageResource(iconRes)
            setColorFilter(tintColor)
            setBackgroundColor(Color.TRANSPARENT)
            contentDescription = contentDesc
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            setPadding(dp(7), dp(7), dp(7), dp(7))
            layoutParams = LinearLayout.LayoutParams(touchSize, touchSize)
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
            if (SolverController.isTapDispatchActive) return@setOnTouchListener false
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
                        runCatching { windowManager.updateViewLayout(view, params) }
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
                    publishControlBarBounds()
                    true
                }
                else -> false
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
                    boxEditorView?.visibility = View.GONE
                    boxActionBarView?.visibility = View.GONE
                    val showArrows = (previewVisible || config.showDebugOverlay) && plan != null
                    debugOverlayView?.visibility = if (showArrows) View.VISIBLE else View.GONE
                    controlBarView?.post { publishControlBarBounds() }
                }

                val currentStep = (state as? SolverState.Executing)?.currentStep ?: -1
                debugOverlayView?.updatePlan(plan, currentStep)

                toggleArrowsButton?.alpha = if (plan != null) 1f else 0.45f
                toggleArrowsButton?.text = if (previewVisible || config.showDebugOverlay) "Hide" else "Arrows"

                when (state) {
                    is SolverState.Idle -> {
                        statusTextView?.text = "Ready"
                        minimizedStatusView?.text = "Ready"
                        runPauseButton?.text = "▶ Run"
                        analyzeButton?.isEnabled = true
                    }
                    is SolverState.Capturing -> {
                        statusTextView?.text = "Capture…"
                        minimizedStatusView?.text = "Scan…"
                        analyzeButton?.isEnabled = false
                    }
                    is SolverState.Analyzing -> {
                        statusTextView?.text = "Scanning…"
                        minimizedStatusView?.text = "Scan…"
                        analyzeButton?.isEnabled = false
                    }
                    is SolverState.Analyzed -> {
                        val badge = if (state.unresolvedCount == 0) {
                            "${state.arrowCount} OK"
                        } else {
                            "${state.arrowCount} (${state.unresolvedCount}?)"
                        }
                        statusTextView?.text = badge
                        minimizedStatusView?.text = badge
                        runPauseButton?.text = "▶ Run All"
                        analyzeButton?.isEnabled = true
                    }
                    is SolverState.Executing -> {
                        val prog = "${state.currentStep}/${state.totalSteps}"
                        statusTextView?.text = prog
                        minimizedStatusView?.text = prog
                        runPauseButton?.text = "❚❚ Pause"
                        analyzeButton?.isEnabled = false
                    }
                    is SolverState.Paused -> {
                        val isPopup = state.reason.contains("Popup", ignoreCase = true) ||
                            state.reason.contains("Dialog", ignoreCase = true) ||
                            state.reason.contains("Lives", ignoreCase = true)
                        val pausedText = if (isPopup) "Popup Stop" else "Paused (${state.totalSteps})"
                        statusTextView?.text = pausedText
                        minimizedStatusView?.text = if (isPopup) "Popup!" else "Paused"
                        runPauseButton?.text = "▶ Resume"
                        analyzeButton?.isEnabled = true
                    }
                    is SolverState.Completed -> {
                        val doneText = "Done ${state.solvedCount}"
                        statusTextView?.text = doneText
                        minimizedStatusView?.text = doneText
                        runPauseButton?.text = "▶ Run"
                        analyzeButton?.isEnabled = true
                    }
                    is SolverState.Error -> {
                        statusTextView?.text = "Retry"
                        minimizedStatusView?.text = "Error"
                        runPauseButton?.text = "▶ Run"
                        analyzeButton?.isEnabled = true
                    }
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
