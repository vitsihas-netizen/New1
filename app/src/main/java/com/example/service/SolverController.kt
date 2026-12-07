package com.example.service

import android.graphics.Bitmap
import android.os.SystemClock
import com.example.model.BoardRect
import com.example.model.SolvePlan
import com.example.model.SolverConfig
import com.example.model.SolverState
import com.example.vision.NormalizedBox
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.lang.ref.WeakReference

object SolverController {

    private val _solverState = MutableStateFlow<SolverState>(SolverState.Idle)
    val solverState: StateFlow<SolverState> = _solverState.asStateFlow()

    private val _accessibilityConnected = MutableStateFlow(false)
    val accessibilityConnected: StateFlow<Boolean> = _accessibilityConnected.asStateFlow()

    private val _overlayRunning = MutableStateFlow(false)
    val overlayRunning: StateFlow<Boolean> = _overlayRunning.asStateFlow()

    private val _overlayMinimized = MutableStateFlow(false)
    val overlayMinimized: StateFlow<Boolean> = _overlayMinimized.asStateFlow()

    private val _overlayHiddenForCapture = MutableStateFlow(false)
    val overlayHiddenForCapture: StateFlow<Boolean> = _overlayHiddenForCapture.asStateFlow()

    private val _isEditingBox = MutableStateFlow(false)
    val isEditingBox: StateFlow<Boolean> = _isEditingBox.asStateFlow()

    private val _previewPlanVisible = MutableStateFlow(true)
    val previewPlanVisible: StateFlow<Boolean> = _previewPlanVisible.asStateFlow()

    private val _lastSolvePlan = MutableStateFlow<SolvePlan?>(null)
    val lastSolvePlan: StateFlow<SolvePlan?> = _lastSolvePlan.asStateFlow()

    private val _lastCapturedBitmap = MutableStateFlow<Bitmap?>(null)
    val lastCapturedBitmap: StateFlow<Bitmap?> = _lastCapturedBitmap.asStateFlow()

    private val _config = MutableStateFlow(SolverConfig())
    val config: StateFlow<SolverConfig> = _config.asStateFlow()

    @Volatile
    var controlBarScreenRect: BoardRect? = null
        private set

    @Volatile
    var isTapDispatchActive: Boolean = false
        private set

    @Volatile
    var isNearOverlayTapActive: Boolean = false
        private set

    @Volatile
    var hiddenForCaptureSinceUptimeMs: Long = 0L
        private set

    @Volatile
    private var lastNearOverlayTapEndUptimeMs: Long = 0L

    private var accessibilityServiceRef: WeakReference<PuzzleSolverAccessibilityService>? = null
    private var overlayServiceRef: WeakReference<FloatingOverlayService>? = null
    private var persistConfigCallback: ((SolverConfig) -> Unit)? = null
    private var controlBarPassThroughCallback: ((Boolean) -> Unit)? = null

    fun attachAccessibilityService(service: PuzzleSolverAccessibilityService) {
        accessibilityServiceRef = WeakReference(service)
        _accessibilityConnected.value = true
    }

    fun detachAccessibilityService() {
        accessibilityServiceRef = null
        _accessibilityConnected.value = false
        resetTransientOverlayFlags()
        _solverState.value = SolverState.Idle
    }

    fun attachOverlayService(service: FloatingOverlayService) {
        overlayServiceRef = WeakReference(service)
        _overlayRunning.value = true
    }

    fun detachOverlayService(service: FloatingOverlayService) {
        if (overlayServiceRef?.get() === service || overlayServiceRef?.get() == null) {
            overlayServiceRef = null
            setOverlayRunning(false)
        }
    }

    fun registerPersistCallback(callback: (SolverConfig) -> Unit) {
        persistConfigCallback = callback
    }

    fun registerControlBarPassThrough(callback: ((Boolean) -> Unit)?) {
        controlBarPassThroughCallback = callback
    }

    fun updateControlBarBounds(rect: BoardRect?) {
        controlBarScreenRect = rect
    }

    fun isPointNearControlBar(x: Float, y: Float, marginPx: Int = 28): Boolean {
        val r = controlBarScreenRect ?: return false
        return x >= (r.left - marginPx) && x <= (r.right + marginPx) &&
            y >= (r.top - marginPx) && y <= (r.bottom + marginPx)
    }

    fun setControlBarPassThrough(passThrough: Boolean) {
        controlBarPassThroughCallback?.invoke(passThrough)
    }

    fun markTapDispatchActive(active: Boolean, nearOverlay: Boolean = false) {
        isTapDispatchActive = active
        isNearOverlayTapActive = active && nearOverlay
        if (!active && nearOverlay) {
            lastNearOverlayTapEndUptimeMs = SystemClock.uptimeMillis()
        }
    }

    fun shouldIgnoreOverlayClick(): Boolean {
        if (isNearOverlayTapActive) return true
        return (SystemClock.uptimeMillis() - lastNearOverlayTapEndUptimeMs) < 35L
    }

    fun resetTransientOverlayFlags() {
        _overlayHiddenForCapture.value = false
        hiddenForCaptureSinceUptimeMs = 0L
        isTapDispatchActive = false
        isNearOverlayTapActive = false
        setControlBarPassThrough(false)
    }

    fun setOverlayRunning(running: Boolean) {
        _overlayRunning.value = running
        if (!running) {
            _isEditingBox.value = false
            _overlayMinimized.value = false
            resetTransientOverlayFlags()
            controlBarScreenRect = null
        }
    }

    fun setOverlayMinimized(minimized: Boolean) {
        _overlayMinimized.value = minimized
    }

    fun ensureOverlayAliveOrClearFlag(): Boolean {
        val svc = overlayServiceRef?.get() ?: return false
        resetTransientOverlayFlags()
        svc.ensureOverlayVisible(recenter = false)
        return true
    }

    fun recenterOrRevealOverlay(): Boolean {
        val svc = overlayServiceRef?.get() ?: return false
        _isEditingBox.value = false
        resetTransientOverlayFlags()
        svc.ensureOverlayVisible(recenter = true)
        return true
    }

    fun setOverlayHiddenForCapture(hidden: Boolean) {
        hiddenForCaptureSinceUptimeMs = if (hidden) SystemClock.uptimeMillis() else 0L
        _overlayHiddenForCapture.value = hidden
    }

    fun setPreviewPlanVisible(visible: Boolean) {
        _previewPlanVisible.value = visible
        updateConfigAndPersist {
            it.copy(
                showArrowPreview = visible,
                showDebugOverlay = if (!visible) false else it.showDebugOverlay
            )
        }
    }

    fun togglePreviewPlanVisible() {
        val next = !_previewPlanVisible.value
        setPreviewPlanVisible(next)
    }

    fun openBoxEditor() {
        _isEditingBox.value = true
    }

    fun closeBoxEditor() {
        _isEditingBox.value = false
    }

    fun updateConfig(newConfig: SolverConfig) {
        _config.value = newConfig
        _previewPlanVisible.value = newConfig.showArrowPreview || newConfig.showDebugOverlay
    }

    fun updateConfigAndPersist(transform: (SolverConfig) -> SolverConfig) {
        val updated = transform(_config.value)
        _config.value = updated
        _previewPlanVisible.value = updated.showArrowPreview || updated.showDebugOverlay
        persistConfigCallback?.invoke(updated)
    }

    fun updateManualBox(left: Float, top: Float, right: Float, bottom: Float) {
        val clampedL = left.coerceIn(0f, 0.85f)
        val clampedT = top.coerceIn(0.04f, 0.85f)
        val clampedR = right.coerceIn(clampedL + 0.12f, 1f)
        val clampedB = bottom.coerceIn(clampedT + 0.12f, 0.96f)
        updateConfigAndPersist {
            it.copy(
                boxLeft = clampedL,
                boxTop = clampedT,
                boxRight = clampedR,
                boxBottom = clampedB,
                autoResizeBox = false
            )
        }
    }

    fun updateAutoFittedBox(box: NormalizedBox, persist: Boolean = true) {
        val updated = _config.value.copy(
            boxLeft = box.left.coerceIn(0f, 0.85f),
            boxTop = box.top.coerceIn(0.04f, 0.85f),
            boxRight = box.right.coerceIn(0.15f, 1f),
            boxBottom = box.bottom.coerceIn(0.15f, 0.96f)
        )
        _config.value = updated
        if (persist) {
            persistConfigCallback?.invoke(updated)
        }
    }

    fun requestAutoFitBox(onComplete: ((Boolean) -> Unit)? = null) {
        val service = accessibilityServiceRef?.get()
        if (service == null) {
            _solverState.value = SolverState.Error("Enable Accessibility Service first")
            onComplete?.invoke(false)
            return
        }
        service.autoFitBoxNow(onComplete)
    }

    fun updateState(state: SolverState) {
        _solverState.value = state
    }

    fun updateSolvePlan(plan: SolvePlan?) {
        _lastSolvePlan.value = plan
    }

    fun updateCapturedBitmap(bitmap: Bitmap?) {
        _lastCapturedBitmap.value = bitmap
    }

    fun analyzeSelectedBox() {
        _isEditingBox.value = false
        val service = accessibilityServiceRef?.get()
        if (service == null) {
            _solverState.value = SolverState.Error("Enable Accessibility Service first")
            return
        }
        service.analyzeSelectedBoxOnly()
    }

    fun solveFromBoxEditor() {
        _isEditingBox.value = false
        val service = accessibilityServiceRef?.get()
        if (service == null) {
            _solverState.value = SolverState.Error("Enable Accessibility Service first")
            return
        }
        service.startSolving()
    }

    fun startOrResumeSolving() {
        _isEditingBox.value = false
        val service = accessibilityServiceRef?.get()
        if (service == null) {
            _solverState.value = SolverState.Error("Enable Accessibility Service first")
            return
        }
        when (val state = _solverState.value) {
            is SolverState.Analyzed -> {
                val plan = _lastSolvePlan.value
                if (plan != null && plan.orderedSteps.isNotEmpty()) {
                    service.executePreAnalyzedPlan(plan)
                } else {
                    service.startSolving()
                }
            }
            is SolverState.Paused -> service.resumeSolving()
            is SolverState.Executing,
            is SolverState.Capturing,
            is SolverState.Analyzing -> service.pauseSolving()
            else -> service.startSolving()
        }
    }

    fun scanBoardOnly() {
        analyzeSelectedBox()
    }

    fun pauseSolving() {
        accessibilityServiceRef?.get()?.pauseSolving()
    }

    fun stopSolving() {
        _isEditingBox.value = false
        resetTransientOverlayFlags()
        accessibilityServiceRef?.get()?.stopSolving()
        _solverState.value = SolverState.Idle
    }
}
