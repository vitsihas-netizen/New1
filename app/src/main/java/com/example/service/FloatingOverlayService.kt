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
import android.view.WindowManager
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.app.NotificationCompat
import com.example.MainActivity
import com.example.R
import com.example.model.SolverState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

class FloatingOverlayService : Service() {

    companion object {
        const val ACTION_STOP = "com.example.action.STOP_OVERLAY"
        private const val CHANNEL_ID = "arrow_solver_overlay"
        private const val NOTIFICATION_ID = 4101
    }

    private lateinit var windowManager: WindowManager
    private var controlBarView: LinearLayout? = null
    private var debugOverlayView: DebugBoardOverlayView? = null
    private var boxEditorView: BoxEditorOverlayView? = null
    private var boxActionBarView: LinearLayout? = null
    private var statusTextView: TextView? = null
    private var playPauseButton: ImageButton? = null
    private var autoFitStatusView: TextView? = null

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
        createNotificationChannel()
        startForeground(NOTIFICATION_ID, buildNotification())
        setupOverlays()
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
        SolverController.setOverlayRunning(false)
        serviceScope.cancel()
        controlBarView?.let { runCatching { windowManager.removeView(it) } }
        debugOverlayView?.let { runCatching { windowManager.removeView(it) } }
        boxEditorView?.let { runCatching { windowManager.removeView(it) } }
        boxActionBarView?.let { runCatching { windowManager.removeView(it) } }
        super.onDestroy()
    }

    private fun setupOverlays() {
        val overlayType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }

        // 1. Non-touchable debug visualization layer (hidden unless showDebugOverlay == true)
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

        // 2. Interactive Box Editor overlay (GONE unless user opens Set Box mode)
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

        // 3. Box Editor floating bottom action bar (Auto-Fit / Done / Solve)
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

        // 4. Draggable floating control pill
        val pill = buildControlPill()
        val pillParams = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            overlayType,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = dp(20)
            y = dp(120)
        }
        attachDragListener(pill, pillParams)
        controlBarView = pill
        windowManager.addView(pill, pillParams)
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
            autoFitStatusView?.text = "Fitting…"
            SolverController.updateConfigAndPersist { it.copy(autoResizeBox = true) }
            SolverController.requestAutoFitBox { ok ->
                autoFitStatusView?.text = if (ok) "Auto-Fit" else "Auto-Fit"
            }
        }
        autoFitStatusView = autoFitBtn
        container.addView(autoFitBtn)

        val doneBtn = createPillTextButton(
            label = "Done",
            bgColor = Color.argb(40, 148, 163, 184),
            textColor = Color.WHITE
        ) {
            SolverController.closeBoxEditor()
        }
        container.addView(doneBtn)

        val solveBtn = createPillTextButton(
            label = "Solve",
            bgColor = Color.rgb(16, 185, 129),
            textColor = Color.rgb(6, 11, 24)
        ) {
            SolverController.solveFromBoxEditor()
        }
        container.addView(solveBtn)

        return container
    }

    private fun createPillTextButton(
        label: String,
        bgColor: Int,
        textColor: Int,
        onClick: () -> Unit
    ): TextView {
        val bg = GradientDrawable().apply {
            setColor(bgColor)
            cornerRadius = dp(18).toFloat()
        }
        return TextView(this).apply {
            text = label
            setTextColor(textColor)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            background = bg
            gravity = Gravity.CENTER
            minHeight = dp(40)
            setPadding(dp(14), dp(8), dp(14), dp(8))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                marginStart = dp(4)
                marginEnd = dp(4)
            }
            setOnClickListener { onClick() }
        }
    }

    private fun buildControlPill(): LinearLayout {
        val bg = GradientDrawable().apply {
            setColor(Color.argb(235, 11, 19, 43))
            cornerRadius = dp(28).toFloat()
            setStroke(dp(1), Color.argb(180, 34, 211, 238))
        }

        val container = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = bg
            setPadding(dp(12), dp(6), dp(8), dp(6))
            elevation = dp(8).toFloat()
        }

        val dragIcon = ImageView(this).apply {
            setImageResource(android.R.drawable.ic_menu_sort_by_size)
            setColorFilter(Color.rgb(34, 211, 238))
            contentDescription = "Drag floating controls"
            layoutParams = LinearLayout.LayoutParams(dp(20), dp(20)).apply {
                marginEnd = dp(8)
            }
        }
        container.addView(dragIcon)

        val statusTv = TextView(this).apply {
            text = "Ready"
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                marginEnd = dp(6)
            }
        }
        statusTextView = statusTv
        container.addView(statusTv)

        val boxBtn = createActionButton(
            iconRes = com.example.R.drawable.ic_overlay_box,
            tintColor = Color.rgb(34, 211, 238),
            contentDesc = "Set board box"
        ) {
            SolverController.openBoxEditor()
        }
        container.addView(boxBtn)

        val playBtn = createActionButton(
            iconRes = android.R.drawable.ic_media_play,
            tintColor = Color.rgb(16, 185, 129),
            contentDesc = "Start or pause solving"
        ) {
            SolverController.startOrResumeSolving()
        }
        playPauseButton = playBtn
        container.addView(playBtn)

        val stopBtn = createActionButton(
            iconRes = com.example.R.drawable.ic_overlay_stop,
            tintColor = Color.rgb(245, 158, 11),
            contentDesc = "Stop solving"
        ) {
            SolverController.stopSolving()
        }
        container.addView(stopBtn)

        val closeBtn = createActionButton(
            iconRes = android.R.drawable.ic_menu_close_clear_cancel,
            tintColor = Color.rgb(244, 63, 94),
            contentDesc = "Close overlay"
        ) {
            SolverController.stopSolving()
            stopSelf()
        }
        container.addView(closeBtn)

        return container
    }

    private fun createActionButton(
        iconRes: Int,
        tintColor: Int,
        contentDesc: String,
        onClick: () -> Unit
    ): ImageButton {
        val touchSize = dp(44)
        return ImageButton(this).apply {
            setImageResource(iconRes)
            setColorFilter(tintColor)
            setBackgroundColor(Color.TRANSPARENT)
            contentDescription = contentDesc
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            setPadding(dp(8), dp(8), dp(8), dp(8))
            layoutParams = LinearLayout.LayoutParams(touchSize, touchSize)
            setOnClickListener { onClick() }
        }
    }

    private fun attachDragListener(view: View, params: WindowManager.LayoutParams) {
        var initialX = 0
        var initialY = 0
        var initialTouchX = 0f
        var initialTouchY = 0f

        view.setOnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    initialX = params.x
                    initialY = params.y
                    initialTouchX = event.rawX
                    initialTouchY = event.rawY
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    params.x = initialX + (event.rawX - initialTouchX).toInt()
                    params.y = initialY + (event.rawY - initialTouchY).toInt()
                    runCatching { windowManager.updateViewLayout(view, params) }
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
                SolverController.isEditingBox
            ) { state, hiddenForCapture, plan, config, editingBox ->
                OverlayUiSnapshot(state, hiddenForCapture, plan, config, editingBox)
            }.collect { (state, hidden, plan, config, editingBox) ->
                if (hidden) {
                    controlBarView?.visibility = View.INVISIBLE
                    debugOverlayView?.visibility = View.INVISIBLE
                    boxEditorView?.visibility = View.INVISIBLE
                    boxActionBarView?.visibility = View.INVISIBLE
                } else if (editingBox) {
                    controlBarView?.visibility = View.GONE
                    debugOverlayView?.visibility = View.GONE
                    boxEditorView?.visibility = View.VISIBLE
                    boxActionBarView?.visibility = View.VISIBLE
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
                    debugOverlayView?.visibility = if (config.showDebugOverlay) View.VISIBLE else View.GONE
                }

                val currentStep = (state as? SolverState.Executing)?.currentStep ?: -1
                debugOverlayView?.updatePlan(plan, currentStep)

                when (state) {
                    is SolverState.Idle -> {
                        statusTextView?.text = "Ready"
                        playPauseButton?.setImageResource(android.R.drawable.ic_media_play)
                    }
                    is SolverState.Capturing -> {
                        statusTextView?.text = "Capture…"
                    }
                    is SolverState.Analyzing -> {
                        statusTextView?.text = "Vision…"
                    }
                    is SolverState.Executing -> {
                        statusTextView?.text = "${state.currentStep}/${state.totalSteps}"
                        playPauseButton?.setImageResource(android.R.drawable.ic_media_pause)
                    }
                    is SolverState.Paused -> {
                        val pausedText = if (state.reason.contains("Popup", ignoreCase = true) ||
                            state.reason.contains("Dialog", ignoreCase = true) ||
                            state.reason.contains("Lives", ignoreCase = true)
                        ) {
                            "Popup Stop"
                        } else {
                            "Paused (${state.totalSteps})"
                        }
                        statusTextView?.text = pausedText
                        playPauseButton?.setImageResource(android.R.drawable.ic_media_play)
                    }
                    is SolverState.Completed -> {
                        statusTextView?.text = "Done ${state.solvedCount}"
                        playPauseButton?.setImageResource(android.R.drawable.ic_media_play)
                    }
                    is SolverState.Error -> {
                        statusTextView?.text = "Check setup"
                        playPauseButton?.setImageResource(android.R.drawable.ic_media_play)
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
        val editingBox: Boolean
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
}
