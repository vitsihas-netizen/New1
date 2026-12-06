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
    private var statusTextView: TextView? = null
    private var playPauseButton: ImageButton? = null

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
        super.onDestroy()
    }

    private fun setupOverlays() {
        val overlayType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }

        // 1. Non-touchable debug visualization layer
        val debugView = DebugBoardOverlayView(this)
        val debugParams = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            overlayType,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        )
        debugOverlayView = debugView
        windowManager.addView(debugView, debugParams)

        // 2. Draggable floating control pill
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

        val scanBtn = createActionButton(
            iconRes = android.R.drawable.ic_menu_search,
            tintColor = Color.rgb(148, 163, 184),
            contentDesc = "Scan board"
        ) {
            SolverController.scanBoardOnly()
        }
        container.addView(scanBtn)

        val playBtn = createActionButton(
            iconRes = android.R.drawable.ic_media_play,
            tintColor = Color.rgb(34, 211, 238),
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
                SolverController.config
            ) { state, hiddenForCapture, plan, config ->
                QuadState(state, hiddenForCapture, plan, config.showDebugOverlay)
            }.collect { (state, hidden, plan, showDebug) ->
                controlBarView?.visibility = if (hidden) View.INVISIBLE else View.VISIBLE
                debugOverlayView?.visibility = if (hidden || !showDebug) View.INVISIBLE else View.VISIBLE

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
                        statusTextView?.text = "Paused (${state.totalSteps})"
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

    private data class QuadState(
        val state: SolverState,
        val hidden: Boolean,
        val plan: com.example.model.SolvePlan?,
        val showDebug: Boolean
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
