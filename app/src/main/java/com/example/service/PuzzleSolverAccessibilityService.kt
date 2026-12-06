package com.example.service

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Bitmap
import android.graphics.Path
import android.os.Build
import android.view.Display
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import com.example.model.SolvePlan
import com.example.model.SolverState
import com.example.solver.PuzzleSolverEngine
import com.example.vision.NormalizedBox
import com.example.vision.VisionProcessor
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume

class PuzzleSolverAccessibilityService : AccessibilityService() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val visionProcessor = VisionProcessor()
    private val solverEngine = PuzzleSolverEngine()

    private var activeJob: Job? = null
    @Volatile
    private var paused = false
    @Volatile
    private var livePopupDetectedReason: String? = null

    private val popupKeywords = listOf(
        "out of lives",
        "get more lives",
        "restart game",
        "level complete",
        "next level",
        "no thanks",
        "watch ad",
        "play again"
    )

    override fun onServiceConnected() {
        super.onServiceConnected()
        SolverController.attachAccessibilityService(this)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null || activeJob?.isActive != true || paused) return
        val pkg = event.packageName?.toString().orEmpty()
        if (pkg == packageName) return

        val eventText = buildString {
            event.text.forEach { append(it).append(' ') }
            event.contentDescription?.let { append(it) }
        }.lowercase()
        if (eventText.isNotEmpty() && popupKeywords.any { eventText.contains(it) }) {
            livePopupDetectedReason = "Popup dialog detected — paused safely"
            return
        }

        if (event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            val detected = scanActiveWindowForPopupText()
            if (detected != null) {
                livePopupDetectedReason = detected
            }
        }
    }

    override fun onInterrupt() {
        stopSolving()
    }

    override fun onUnbind(intent: android.content.Intent?): Boolean {
        stopSolving()
        SolverController.detachAccessibilityService()
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        stopSolving()
        SolverController.detachAccessibilityService()
        serviceScope.cancel()
        super.onDestroy()
    }

    private fun scanActiveWindowForPopupText(): String? {
        val root = runCatching { rootInActiveWindow }.getOrNull() ?: return null
        if (root.packageName?.toString() == packageName) return null
        return findPopupKeywordInNode(root, depth = 0)
    }

    private fun findPopupKeywordInNode(node: AccessibilityNodeInfo?, depth: Int): String? {
        if (node == null || depth > 8) return null
        val txt = node.text?.toString()?.lowercase().orEmpty()
        val desc = node.contentDescription?.toString()?.lowercase().orEmpty()
        for (kw in popupKeywords) {
            if (txt.contains(kw) || desc.contains(kw)) {
                return "Popup dialog detected — paused safely"
            }
        }
        val count = minOf(node.childCount, 24)
        for (i in 0 until count) {
            val hit = findPopupKeywordInNode(node.getChild(i), depth + 1)
            if (hit != null) return hit
        }
        return null
    }

    fun autoFitBoxNow(onComplete: ((Boolean) -> Unit)? = null) {
        serviceScope.launch {
            try {
                val bitmap = captureCleanScreen()
                if (bitmap == null) {
                    onComplete?.invoke(false)
                    return@launch
                }
                val detected = withContext(Dispatchers.Default) {
                    visionProcessor.autoDetectBoardBoxFromBitmap(bitmap)
                }
                SolverController.updateAutoFittedBox(detected, persist = true)
                onComplete?.invoke(true)
            } catch (_: Throwable) {
                onComplete?.invoke(false)
            }
        }
    }

    /**
     * Scans the selected box area cleanly, builds the complete dependency graph,
     * draws the detected directional arrows on screen for manual verification,
     * and waits without auto-tapping until the user clicks Run/Play or Analyze again.
     */
    fun analyzeSelectedBoxOnly() {
        activeJob?.cancel()
        paused = false
        livePopupDetectedReason = null
        activeJob = serviceScope.launch {
            try {
                val textPopup = scanActiveWindowForPopupText()
                if (textPopup != null) {
                    SolverController.setPreviewPlanVisible(false)
                    SolverController.updateState(SolverState.Paused(0, 0, textPopup))
                    return@launch
                }

                SolverController.updateState(SolverState.Capturing)
                val bitmap = captureCleanScreen()
                if (bitmap == null) {
                    SolverController.updateState(
                        SolverState.Error("Screen capture requires Android 11+ (API 30) or use Lab")
                    )
                    return@launch
                }
                SolverController.updateCapturedBitmap(bitmap)
                SolverController.updateState(SolverState.Analyzing)
                val config = SolverController.config.value
                val excluded = SolverController.controlBarScreenRect
                val plan = withContext(Dispatchers.Default) {
                    val analysis = visionProcessor.analyzeBitmap(bitmap, config, excluded)
                    solverEngine.buildSolvePlan(analysis)
                }
                SolverController.updateSolvePlan(plan)

                if (plan.popupReason != null) {
                    SolverController.setPreviewPlanVisible(false)
                    SolverController.updateState(
                        SolverState.Paused(
                            currentStep = 0,
                            totalSteps = 0,
                            reason = plan.popupReason
                        )
                    )
                } else if (plan.orderedSteps.isEmpty()) {
                    SolverController.setPreviewPlanVisible(false)
                    SolverController.updateState(
                        SolverState.Error("No arrows found in selected box")
                    )
                } else {
                    if (config.autoResizeBox && plan.roiWidth > 0 && bitmap.width > 0 && bitmap.height > 0) {
                        SolverController.updateAutoFittedBox(
                            NormalizedBox(
                                left = plan.roiLeft.toFloat() / bitmap.width,
                                top = plan.roiTop.toFloat() / bitmap.height,
                                right = (plan.roiLeft + plan.roiWidth).toFloat() / bitmap.width,
                                bottom = (plan.roiTop + plan.roiHeight).toFloat() / bitmap.height
                            ),
                            persist = false
                        )
                    }
                    SolverController.setPreviewPlanVisible(true)
                    SolverController.updateState(
                        SolverState.Analyzed(
                            arrowCount = plan.orderedSteps.size,
                            unresolvedCount = plan.unresolvedCount,
                            processingTimeMs = plan.processingTimeMs
                        )
                    )
                }
            } catch (_: CancellationException) {
                SolverController.updateState(SolverState.Idle)
            } catch (t: Throwable) {
                SolverController.updateState(
                    SolverState.Error(t.message ?: "Analysis failed")
                )
            }
        }
    }

    fun executePreAnalyzedPlan(plan: SolvePlan) {
        runSolveLoop(initialPlan = plan)
    }

    fun startSolving() {
        runSolveLoop(initialPlan = null)
    }

    private fun runSolveLoop(initialPlan: SolvePlan?) {
        activeJob?.cancel()
        paused = false
        livePopupDetectedReason = null
        activeJob = serviceScope.launch {
            val startTimeMs = System.currentTimeMillis()
            var totalSolved = 0
            var totalInitialDetected = initialPlan?.orderedSteps?.size ?: 0
            var stagnationCount = 0
            var previousArrowCount = Int.MAX_VALUE
            var syncedBoxForLevel = initialPlan != null
            var pendingPlan: SolvePlan? = initialPlan

            try {
                while (true) {
                    while (paused) {
                        delay(80L)
                    }

                    val instantPopup = livePopupDetectedReason ?: scanActiveWindowForPopupText()
                    if (instantPopup != null) {
                        livePopupDetectedReason = null
                        SolverController.setPreviewPlanVisible(false)
                        SolverController.updateState(
                            SolverState.Paused(totalSolved, totalSolved, instantPopup)
                        )
                        return@launch
                    }

                    val plan: SolvePlan = pendingPlan?.let { pre ->
                        pendingPlan = null
                        // Quick visual popup guard before running the pre-analyzed plan
                        val visualPopup = checkVisualPopupFast()
                        if (visualPopup != null) {
                            SolverController.setPreviewPlanVisible(false)
                            SolverController.updateState(
                                SolverState.Paused(totalSolved, totalSolved, visualPopup)
                            )
                            return@launch
                        }
                        pre
                    } ?: run {
                        SolverController.updateState(SolverState.Capturing)
                        val bitmap = captureCleanScreen()
                        if (bitmap == null) {
                            SolverController.updateState(
                                SolverState.Error("Screen capture unavailable on this OS version")
                            )
                            return@launch
                        }
                        SolverController.updateCapturedBitmap(bitmap)

                        SolverController.updateState(SolverState.Analyzing)
                        val config = SolverController.config.value
                        val excluded = SolverController.controlBarScreenRect
                        val computed = withContext(Dispatchers.Default) {
                            val analysis = visionProcessor.analyzeBitmap(bitmap, config, excluded)
                            solverEngine.buildSolvePlan(analysis)
                        }
                        SolverController.updateSolvePlan(computed)

                        if (!syncedBoxForLevel && config.autoResizeBox && computed.roiWidth > 0 && bitmap.width > 0 && bitmap.height > 0) {
                            syncedBoxForLevel = true
                            SolverController.updateAutoFittedBox(
                                NormalizedBox(
                                    left = computed.roiLeft.toFloat() / bitmap.width,
                                    top = computed.roiTop.toFloat() / bitmap.height,
                                    right = (computed.roiLeft + computed.roiWidth).toFloat() / bitmap.width,
                                    bottom = (computed.roiTop + computed.roiHeight).toFloat() / bitmap.height
                                ),
                                persist = false
                            )
                        }
                        computed
                    }

                    if (plan.popupReason != null) {
                        SolverController.setPreviewPlanVisible(false)
                        val isLevelCompletePopup = totalSolved > 0 &&
                            plan.popupReason.contains("Complete", ignoreCase = true)
                        if (isLevelCompletePopup) {
                            val elapsed = System.currentTimeMillis() - startTimeMs
                            SolverController.updateState(
                                SolverState.Completed(totalSolved, totalInitialDetected, elapsed)
                            )
                        } else {
                            SolverController.updateState(
                                SolverState.Paused(totalSolved, totalSolved, plan.popupReason)
                            )
                        }
                        return@launch
                    }

                    val stepCount = plan.orderedSteps.size
                    if (totalInitialDetected == 0) {
                        totalInitialDetected = stepCount
                    }

                    if (stepCount == 0) {
                        SolverController.setPreviewPlanVisible(false)
                        val elapsed = System.currentTimeMillis() - startTimeMs
                        if (totalSolved > 0) {
                            SolverController.updateState(
                                SolverState.Completed(
                                    solvedCount = totalSolved,
                                    totalDetected = totalInitialDetected,
                                    durationMs = elapsed
                                )
                            )
                        } else {
                            SolverController.updateState(
                                SolverState.Error("No arrows detected in board region")
                            )
                        }
                        return@launch
                    }

                    if (stepCount >= previousArrowCount) {
                        stagnationCount++
                        if (stagnationCount >= 2) {
                            SolverController.updateState(
                                SolverState.Paused(
                                    currentStep = totalSolved,
                                    totalSteps = totalSolved + stepCount,
                                    reason = "Board unchanged — paused safely"
                                )
                            )
                            return@launch
                        }
                    } else {
                        stagnationCount = 0
                    }
                    previousArrowCount = stepCount

                    if (plan.orderedSteps[0].isFallbackCycleBreak) {
                        stagnationCount++
                        if (stagnationCount >= 2) {
                            SolverController.updateState(
                                SolverState.Paused(
                                    currentStep = totalSolved,
                                    totalSteps = totalSolved + stepCount,
                                    reason = "Paused safely ($stepCount left) — blocked cycle"
                                )
                            )
                            return@launch
                        }
                        delay(300L)
                        continue
                    }

                    val config = SolverController.config.value
                    val batchLimit = if (config.reverifyEveryN > 0) {
                        minOf(config.reverifyEveryN, stepCount)
                    } else {
                        stepCount
                    }

                    var executedInBatch = 0
                    var hitCycleBreak = false
                    val tapTimestampsMs = LongArray(batchLimit)

                    for (idx in 0 until batchLimit) {
                        while (paused) {
                            delay(80L)
                        }

                        // Instant Accessibility text popup guard
                        val midTextPopup = livePopupDetectedReason ?: scanActiveWindowForPopupText()
                        if (midTextPopup != null) {
                            livePopupDetectedReason = null
                            SolverController.setPreviewPlanVisible(false)
                            SolverController.updateState(
                                SolverState.Paused(
                                    currentStep = totalSolved,
                                    totalSteps = totalSolved + (stepCount - idx),
                                    reason = midTextPopup
                                )
                            )
                            return@launch
                        }

                        // Fast visual pixel-based popup guard every 5 taps (catches Unity/Canvas modals like "Out of Lives!")
                        if (idx > 0 && idx % 5 == 0) {
                            val midVisualPopup = checkVisualPopupFast()
                            if (midVisualPopup != null) {
                                SolverController.setPreviewPlanVisible(false)
                                SolverController.updateState(
                                    SolverState.Paused(
                                        currentStep = totalSolved,
                                        totalSteps = totalSolved + (stepCount - idx),
                                        reason = midVisualPopup
                                    )
                                )
                                return@launch
                            }
                        }

                        val step = plan.orderedSteps[idx]
                        if (step.isFallbackCycleBreak) {
                            hitCycleBreak = true
                            break
                        }

                        // Seamless dependency-aware pacing: only wait if direct blocker was just tapped
                        if (step.directBlockerStepIndices.isNotEmpty()) {
                            var earliestSafeMs = 0L
                            for (bIdx in step.directBlockerStepIndices) {
                                if (bIdx in 0 until idx) {
                                    val blockerStep = plan.orderedSteps[bIdx]
                                    val clearMs = (190L + (blockerStep.exitTravelPx * 0.28f).toLong())
                                        .coerceIn(250L, 540L)
                                    val safeAt = tapTimestampsMs[bIdx] + clearMs
                                    if (safeAt > earliestSafeMs) earliestSafeMs = safeAt
                                }
                            }
                            val nowMs = System.currentTimeMillis()
                            if (earliestSafeMs > nowMs) {
                                delay(earliestSafeMs - nowMs)
                            }
                        }

                        SolverController.updateState(
                            SolverState.Executing(
                                currentStep = idx + 1,
                                totalSteps = stepCount,
                                currentArrow = step.arrow
                            )
                        )

                        val tapOk = dispatchTapSafe(
                            x = step.arrow.tapX.toFloat(),
                            y = step.arrow.tapY.toFloat(),
                            durationMs = config.tapDurationMs
                        )
                        tapTimestampsMs[idx] = System.currentTimeMillis()

                        if (!tapOk) {
                            paused = true
                            SolverController.updateState(
                                SolverState.Paused(
                                    currentStep = idx,
                                    totalSteps = stepCount,
                                    reason = "Interrupted by manual touch"
                                )
                            )
                            break
                        }

                        totalSolved++
                        executedInBatch++
                        delay(config.tapDelayMs)
                    }

                    if (paused) continue

                    if (!config.autoContinueNextBatch && !hitCycleBreak && executedInBatch == stepCount) {
                        SolverController.setPreviewPlanVisible(false)
                        val elapsed = System.currentTimeMillis() - startTimeMs
                        SolverController.updateState(
                            SolverState.Completed(
                                solvedCount = totalSolved,
                                totalDetected = totalInitialDetected,
                                durationMs = elapsed
                            )
                        )
                        return@launch
                    }
                    // Wait briefly for final arrows to slide off before confirming board is clear
                    delay(380L)
                }
            } catch (_: CancellationException) {
                SolverController.updateState(SolverState.Idle)
            } catch (t: Throwable) {
                SolverController.updateState(
                    SolverState.Error(t.message ?: "Solver failed unexpectedly")
                )
            }
        }
    }

    fun pauseSolving() {
        paused = true
        val current = SolverController.solverState.value
        if (current is SolverState.Executing) {
            SolverController.updateState(
                SolverState.Paused(
                    currentStep = current.currentStep,
                    totalSteps = current.totalSteps,
                    reason = "Paused by user"
                )
            )
        }
    }

    fun resumeSolving() {
        livePopupDetectedReason = null
        if (activeJob?.isActive == true) {
            paused = false
        } else {
            startSolving()
        }
    }

    fun stopSolving() {
        paused = false
        livePopupDetectedReason = null
        activeJob?.cancel()
        activeJob = null
        SolverController.resetTransientOverlayFlags()
        SolverController.updateState(SolverState.Idle)
    }

    private suspend fun checkVisualPopupFast(): String? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return null
        val bmp = takeScreenshotBitmap(timeoutMs = 1100L) ?: return null
        val excluded = SolverController.controlBarScreenRect
        return try {
            withContext(Dispatchers.Default) {
                visionProcessor.detectPopupInBitmap(bmp, excluded)
            }
        } finally {
            bmp.recycle()
        }
    }

    private suspend fun captureCleanScreen(): Bitmap? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            return null
        }
        SolverController.setOverlayHiddenForCapture(true)
        delay(135L)
        return try {
            takeScreenshotBitmap(timeoutMs = 1800L)
        } finally {
            SolverController.setOverlayHiddenForCapture(false)
        }
    }

    private suspend fun takeScreenshotBitmap(timeoutMs: Long = 1800L): Bitmap? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return null
        return withTimeoutOrNull(timeoutMs) {
            suspendCancellableCoroutine { cont ->
                takeScreenshot(
                    Display.DEFAULT_DISPLAY,
                    mainExecutor,
                    object : TakeScreenshotCallback {
                        override fun onSuccess(screenshot: ScreenshotResult) {
                            val buffer = screenshot.hardwareBuffer
                            try {
                                val hwBitmap = Bitmap.wrapHardwareBuffer(buffer, screenshot.colorSpace)
                                val softBitmap = hwBitmap?.copy(Bitmap.Config.ARGB_8888, false)
                                hwBitmap?.recycle()
                                if (cont.isActive) cont.resume(softBitmap) else softBitmap?.recycle()
                            } catch (_: Throwable) {
                                if (cont.isActive) cont.resume(null)
                            } finally {
                                buffer.close()
                            }
                        }

                        override fun onFailure(errorCode: Int) {
                            if (cont.isActive) cont.resume(null)
                        }
                    }
                )
            }
        }
    }

    /**
     * Dispatches a tap while guaranteeing our floating overlay never intercepts its own gesture.
     */
    private suspend fun dispatchTapSafe(x: Float, y: Float, durationMs: Long): Boolean {
        val nearOverlay = SolverController.isPointNearControlBar(x, y)
        SolverController.markTapDispatchActive(true)
        if (nearOverlay) {
            SolverController.setControlBarPassThrough(true)
            delay(28L)
        }
        return try {
            dispatchTap(x, y, durationMs)
        } finally {
            if (nearOverlay) {
                SolverController.setControlBarPassThrough(false)
            }
            SolverController.markTapDispatchActive(false)
        }
    }

    private suspend fun dispatchTap(x: Float, y: Float, durationMs: Long): Boolean {
        val path = Path().apply { moveTo(x, y) }
        val stroke = GestureDescription.StrokeDescription(path, 0L, durationMs.coerceIn(15L, 120L))
        val gesture = GestureDescription.Builder().addStroke(stroke).build()

        return suspendCancellableCoroutine { cont ->
            val dispatched = dispatchGesture(
                gesture,
                object : GestureResultCallback() {
                    override fun onCompleted(gestureDescription: GestureDescription?) {
                        if (cont.isActive) cont.resume(true)
                    }

                    override fun onCancelled(gestureDescription: GestureDescription?) {
                        if (cont.isActive) cont.resume(false)
                    }
                },
                null
            )
            if (!dispatched && cont.isActive) {
                cont.resume(false)
            }
        }
    }
}
