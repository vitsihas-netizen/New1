package com.example.service

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Bitmap
import android.graphics.Path
import android.os.Build
import android.view.Display
import android.view.accessibility.AccessibilityEvent
import com.example.model.SolverState
import com.example.solver.PuzzleSolverEngine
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

    override fun onServiceConnected() {
        super.onServiceConnected()
        SolverController.attachAccessibilityService(this)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // Passive; solving is explicitly triggered by the user via overlay or UI.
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

    fun scanOnly() {
        activeJob?.cancel()
        paused = false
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
                if (plan.orderedSteps.isEmpty()) {
                    SolverController.updateState(
                        SolverState.Error("No arrows detected inside crop region")
                    )
                } else {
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
        activeJob = serviceScope.launch {
            val startTimeMs = System.currentTimeMillis()
            var totalSolved = 0
            var totalInitialDetected = 0
            var stagnationCount = 0
            var previousArrowCount = Int.MAX_VALUE

            try {
                while (true) {
                    while (paused) {
                        delay(80L)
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

                    // Never blindly tap a blocked arrow; if even step 0 is blocked, re-verify once or pause safely.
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
                        delay(420L)
                        continue
                    }

                    var executedInBatch = 0
                    var hitCycleBreak = false
                    var lastLayer = 0

                    for (idx in 0 until batchLimit) {
                        while (paused) {
                            delay(80L)
                        }
                        val step = plan.orderedSteps[idx]
                        if (step.isFallbackCycleBreak) {
                            hitCycleBreak = true
                            break
                        }

                        // Wait for sliding arrows from the previous wave layer to clear the board
                        if (step.layer > lastLayer) {
                            delay(maxOf(320L, config.tapDelayMs))
                            lastLayer = step.layer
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
                    // Wait for slide-out animations to complete before next screen capture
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
        if (activeJob?.isActive == true) {
            paused = false
        } else {
            startSolving()
        }
    }

    fun stopSolving() {
        paused = false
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
