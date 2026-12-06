package com.example.service

import android.graphics.Bitmap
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

    private val _overlayHiddenForCapture = MutableStateFlow(false)
    val overlayHiddenForCapture: StateFlow<Boolean> = _overlayHiddenForCapture.asStateFlow()

    private val _isEditingBox = MutableStateFlow(false)
    val isEditingBox: StateFlow<Boolean> = _isEditingBox.asStateFlow()

    private val _lastSolvePlan = MutableStateFlow<SolvePlan?>(null)
    val lastSolvePlan: StateFlow<SolvePlan?> = _lastSolvePlan.asStateFlow()

    private val _lastCapturedBitmap = MutableStateFlow<Bitmap?>(null)
    val lastCapturedBitmap: StateFlow<Bitmap?> = _lastCapturedBitmap.asStateFlow()

    private val _config = MutableStateFlow(SolverConfig())
    val config: StateFlow<SolverConfig> = _config.asStateFlow()

    private var accessibilityServiceRef: WeakReference<PuzzleSolverAccessibilityService>? = null
    private var persistConfigCallback: ((SolverConfig) -> Unit)? = null

    fun attachAccessibilityService(service: PuzzleSolverAccessibilityService) {
        accessibilityServiceRef = WeakReference(service)
        _accessibilityConnected.value = true
    }

    fun detachAccessibilityService() {
        accessibilityServiceRef = null
        _accessibilityConnected.value = false
        _solverState.value = SolverState.Idle
    }

    fun registerPersistCallback(callback: (SolverConfig) -> Unit) {
        persistConfigCallback = callback
    }

    fun setOverlayRunning(running: Boolean) {
        _overlayRunning.value = running
        if (!running) {
            _isEditingBox.value = false
        }
    }

    fun setOverlayHiddenForCapture(hidden: Boolean) {
        _overlayHiddenForCapture.value = hidden
    }

    fun openBoxEditor() {
        _isEditingBox.value = true
    }

    fun closeBoxEditor() {
        _isEditingBox.value = false
    }

    fun updateConfig(newConfig: SolverConfig) {
        _config.value = newConfig
    }

    fun updateConfigAndPersist(transform: (SolverConfig) -> SolverConfig) {
        val updated = transform(_config.value)
        _config.value = updated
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
        when (_solverState.value) {
            is SolverState.Paused -> service.resumeSolving()
            is SolverState.Executing -> service.pauseSolving()
            is SolverState.Capturing, is SolverState.Analyzing -> Unit
            else -> service.startSolving()
        }
    }

    fun scanBoardOnly() {
        val service = accessibilityServiceRef?.get()
        if (service == null) {
            _solverState.value = SolverState.Error("Enable Accessibility Service first")
            return
        }
        service.scanOnly()
    }

    fun pauseSolving() {
        accessibilityServiceRef?.get()?.pauseSolving()
    }

    fun stopSolving() {
        _isEditingBox.value = false
        accessibilityServiceRef?.get()?.stopSolving()
        _solverState.value = SolverState.Idle
    }
}
