package com.example.service

import android.graphics.Bitmap
import com.example.model.SolvePlan
import com.example.model.SolverConfig
import com.example.model.SolverState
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

    private val _lastSolvePlan = MutableStateFlow<SolvePlan?>(null)
    val lastSolvePlan: StateFlow<SolvePlan?> = _lastSolvePlan.asStateFlow()

    private val _lastCapturedBitmap = MutableStateFlow<Bitmap?>(null)
    val lastCapturedBitmap: StateFlow<Bitmap?> = _lastCapturedBitmap.asStateFlow()

    private val _config = MutableStateFlow(SolverConfig())
    val config: StateFlow<SolverConfig> = _config.asStateFlow()

    private var accessibilityServiceRef: WeakReference<PuzzleSolverAccessibilityService>? = null

    fun attachAccessibilityService(service: PuzzleSolverAccessibilityService) {
        accessibilityServiceRef = WeakReference(service)
        _accessibilityConnected.value = true
    }

    fun detachAccessibilityService() {
        accessibilityServiceRef = null
        _accessibilityConnected.value = false
        _solverState.value = SolverState.Idle
    }

    fun setOverlayRunning(running: Boolean) {
        _overlayRunning.value = running
    }

    fun setOverlayHiddenForCapture(hidden: Boolean) {
        _overlayHiddenForCapture.value = hidden
    }

    fun updateConfig(newConfig: SolverConfig) {
        _config.value = newConfig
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

    fun startOrResumeSolving() {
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
        accessibilityServiceRef?.get()?.stopSolving()
        _solverState.value = SolverState.Idle
    }
}
