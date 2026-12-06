package com.example.service

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Bitmap
import android.graphics.Path
import android.os.Build
import android.view.Display
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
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
        "no thanks"
    )

    override fun onServiceConnected() {
        super.onServiceConnected()
        SolverController.attachAccessibilityService(this)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null || activeJob?.isActive != true || paused) return
        val pkg = event.packageName?.toString().orEmpty()
        if (pkg == packageName) return

        // Quick event text check (<0.2ms) for modal dialogs / ad prompts
        val eventText = buildString {
            event.text?.forEach { append(it).append(' ') }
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

    fun scanOnly() {
        activeJob?.cancel()
        paused = false
        livePopupDetectedReason = null
        activeJob = serviceScope.launch {
            try {
                SolverController.updateState(SolverState.Capturing)
                val bitmap = captureCleanScreen()
                if (bitmap == null) {
                    SolverController.updateState(
                        SolverState.Error("Screen capture requires Android 11+ (API 30) or use Lab Photo Analyzer")
                    )
                    return@launch
                }
                SolverController.updateCapturedBitmap(bitmap)
                SolverController.updateState(SolverState.Analyzing)
                val config = SolverController.config.value
                val plan = withContext(Dispatchers.Default) {
                    val analysis = visionProcessor.analyzeBitmap(bitmap, config)
                    solverEngine.buildSolvePlan(analysis)
                }
                SolverController.updateSolvePlan(plan)
                if (plan.popupReason != null) {
                    SolverController.updateState(
                        SolverState.Paused(
                            currentStep = 0,
                            totalSteps = 0,
                            reason = plan.popupReason
                        )
                    )
                } else if (plan.orderedSteps.isEmpty()) {
                    SolverController.updateState(
                        SolverState.Error("No arrows detected inside box")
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
                    SolverController.updateState(
                        SolverState.Paused(
                            currentStep = 0,
                            totalSteps = plan.orderedSteps.size,
                            reason = "Scan ready: ${plan.orderedSteps.size} arrows (${plan.processingTimeMs}ms)"
                        )
                    )
                }
            } catch (_: CancellationException) {
                SolverController.updateState(SolverState.Idle)
            } catch (t: Throwable) {
                SolverController.updateState(
                    SolverState.Error(t.message ?: "Scan failed")
                )
            }
        }
    }

    fun startSolving() {
        activeJob?.cancel()
        paused = false
        livePopupDetectedReason = null
        activeJob = serviceScope.launch {
            val startTimeMs = System.currentTimeMillis()
            var totalSolved = 0
            var totalInitialDetected = 0
            var stagnationCount = 0
            var previousArrowCount = Int.MAX_VALUE
            var syncedBoxForLevel = false

            try {
                while (true) {
                    while (paused) {
                        delay(80L)
                    }

                    // Instant check before even capturing screen
                    val instantPopup = livePopupDetectedReason ?: scanActiveWindowForPopupText()
                    if (instantPopup != null) {
                        livePopupDetectedReason = null
                        SolverController.updateState(
                            SolverState.Paused(
                                currentStep = totalSolved,
                                totalSteps = totalSolved,
                                reason = instantPopup
                            )
                        )
                        return@launch
                    }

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
                    val plan = withContext(Dispatchers.Default) {
                        val analysis = visionProcessor.analyzeBitmap(bitmap, config)
                        solverEngine.buildSolvePlan(analysis)
                    }
                    SolverController.updateSolvePlan(plan)

                    // Stop immediately if a modal popup ("Out of Lives!", "Level Complete!", Ad) is visible
                    if (plan.popupReason != null) {
                        SolverController.updateState(
                            SolverState.Paused(
                                currentStep = totalSolved,
                                totalSteps = totalSolved,
                                reason = plan.popupReason
                            )
                        )
                        return@launch
                    }

                    if (!syncedBoxForLevel && config.autoResizeBox && plan.roiWidth > 0 && bitmap.width > 0 && bitmap.height > 0) {
                        syncedBoxForLevel = true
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

                    val stepCount = plan.orderedSteps.size
                    if (totalInitialDetected == 0) {
                        totalInitialDetected = stepCount
                    }

                    if (stepCount == 0) {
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
                        if (stagnationCount >= 3) {
                            SolverController.updateState(
                                SolverState.Paused(
                                    currentStep = totalSolved,
                                    totalSteps = totalSolved + stepCount,
                                    reason = "Board unchanged after 3 scans — paused safely"
                                )
                            )
                            return@launch
                        }
                    } else {
                        stagnationCount = 0
                    }
                    previousArrowCount = stepCount

                    val batchLimit = if (config.reverifyEveryN > 0) {
                        minOf(config.reverifyEveryN, stepCount)
                    } else {
                        stepCount
                    }

                    if (plan.orderedSteps[0].isFallbackCycleBreak) {
                        stagnationCount++
                        if (stagnationCount >= 2) {
                            SolverController.updateState(
                                SolverState.Paused(
                                    currentStep = totalSolved,
                                    totalSteps = totalSolved + stepCount,
                                    reason = "Paused safely ($stepCount left) — no clear arrow found"
                                )
                            )
                            return@launch
                        }
                        delay(360L)
                        continue
                    }

                    var executedInBatch = 0
                    var hitCycleBreak = false
                    val tapTimestampsMs = LongArray(batchLimit)

                    for (idx in 0 until batchLimit) {
                        while (paused) {
                            delay(80L)
                        }

                        // Sub-millisecond guard against mid-batch popup dialogs
                        val midPopup = livePopupDetectedReason ?: scanActiveWindowForPopupText()
                        if (midPopup != null) {
                            livePopupDetectedReason = null
                            SolverController.updateState(
                                SolverState.Paused(
                                    currentStep = totalSolved,
                                    totalSteps = totalSolved + (stepCount - idx),
                                    reason = midPopup
                                )
                            )
                            return@launch
                        }

                        val step = plan.orderedSteps[idx]
                        if (step.isFallbackCycleBreak) {
                            hitCycleBreak = true
                            break
                        }

                        // Per-dependency clear timing: unrelated arrows flow continuously with zero wave pause,
                        // while dependent arrows wait only if their direct blocker hasn't finished sliding off.
                        if (step.directBlockerStepIndices.isNotEmpty()) {
                            var earliestSafeMs = 0L
                            for (bIdx in step.directBlockerStepIndices) {
                                if (bIdx in 0 until idx) {
                                    val blockerStep = plan.orderedSteps[bIdx]
                                    val clearMs = (160L + (blockerStep.exitTravelPx * 0.24f).toLong())
                                        .coerceIn(220L, 460L)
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

                        val tapOk = dispatchTap(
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
                    // Wait for final arrows to finish sliding before confirming board is clear
                    delay(340L)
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
        SolverController.updateState(SolverState.Idle)
    }

    private suspend fun captureCleanScreen(): Bitmap? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            return null
        }
        SolverController.setOverlayHiddenForCapture(true)
        delay(135L)
        return try {
            takeScreenshotBitmap()
        } finally {
            SolverController.setOverlayHiddenForCapture(false)
        }
    }

    private suspend fun takeScreenshotBitmap(): Bitmap? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return null
        return suspendCancellableCoroutine { cont ->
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
                            if (cont.isActive) cont.resume(softBitmap)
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
