package com.example.service

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Path
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.view.Display
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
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
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import kotlin.coroutines.resume

class PuzzleSolverAccessibilityService : AccessibilityService() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val visionProcessor = VisionProcessor()
    private val solverEngine = PuzzleSolverEngine()

    private val gestureThread = HandlerThread("GestureDispatchThread").apply { start() }
    private val gestureHandler = Handler(gestureThread.looper)
    private val screenshotExecutor = Executors.newSingleThreadExecutor()

    private var activeJob: Job? = null
    @Volatile
    private var paused = false
    @Volatile
    private var manualPauseRequested = false
    @Volatile
    private var livePopupDetected: PopupMatch? = null
    @Volatile
    private var lastScreenshotUptimeMs: Long = 0L
    @Volatile
    private var lastForegroundPackage: String? = null
    @Volatile
    private var leftOfficialGameDetected = false

    private val allowedPackageCache = ConcurrentHashMap<String, Boolean>()

    private sealed class PopupMatch {
        data class Danger(val reason: String) : PopupMatch()
        data class LevelComplete(val reason: String) : PopupMatch()
    }

    private sealed class LiveBoardHealth {
        data object Ok : LiveBoardHealth()
        data class RedFailureSpike(val redPixels: Int) : LiveBoardHealth()
        data class Popup(val reason: String, val isOutOfLives: Boolean) : LiveBoardHealth()
    }

    private sealed class NextLevelPeek {
        data object Waiting : NextLevelPeek()
        data object NewBoardReady : NextLevelPeek()
        data class OutOfLives(val reason: String) : NextLevelPeek()
    }

    private val dangerPopupKeywords = listOf(
        "out of lives",
        "get more lives",
        "restart game",
        "no thanks",
        "watch ad",
        "play again",
        "app blocked",
        "extra life",
        "revive",
        "level failed",
        "try again",
        "claim reward",
        "daily bonus"
    )

    private val levelCompleteKeywords = listOf(
        "level complete",
        "next level",
        "level cleared",
        "well done"
    )

    private val adClassMarkers = listOf(
        "adactivity",
        "applovin",
        "ironsource",
        "unity3d.services.ads",
        "vungle",
        "mbridge",
        "fyber",
        "google.android.gms.ads"
    )

    private val blockedSystemPrefixes = listOf(
        "com.android.systemui",
        "com.android.settings",
        "com.android.vending",
        "com.google.android.gms",
        "com.google.android.packageinstaller",
        "com.android.chrome"
    )

    override fun onServiceConnected() {
        super.onServiceConnected()
        prewarmArrowPuzzlePackages()
        SolverController.attachAccessibilityService(this)
    }

    private fun prewarmArrowPuzzlePackages() {
        runCatching {
            val launcherIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
            val resolved = packageManager.queryIntentActivities(launcherIntent, 0)
            for (info in resolved) {
                val pkg = info.activityInfo?.packageName ?: continue
                if (pkg == packageName) continue
                val label = info.loadLabel(packageManager).toString().lowercase()
                val pkgLower = pkg.lowercase()
                if ((label.contains("arrow") || pkgLower.contains("arrow")) && !label.contains("solver")) {
                    allowedPackageCache[pkg] = true
                }
            }
        }
    }

    private fun isOfficialArrowPuzzlePackage(pkg: String?): Boolean {
        if (pkg.isNullOrBlank() || pkg == packageName) return false
        allowedPackageCache[pkg]?.let { return it }

        val pkgLower = pkg.lowercase()
        if (blockedSystemPrefixes.any { pkgLower.startsWith(it) } ||
            pkgLower.contains("launcher") ||
            pkgLower.contains("trebuchet") ||
            pkgLower.contains("miui.home") ||
            pkgLower.contains("oneui") ||
            pkgLower.contains("inputmethod") ||
            pkgLower.contains("keyboard")
        ) {
            allowedPackageCache[pkg] = false
            return false
        }

        if (pkgLower.contains("arrow") && !pkgLower.contains("solver")) {
            allowedPackageCache[pkg] = true
            return true
        }

        val labelMatch = runCatching {
            val appInfo = packageManager.getApplicationInfo(pkg, 0)
            val label = packageManager.getApplicationLabel(appInfo).toString().lowercase()
            label.contains("arrow") && !label.contains("solver")
        }.getOrDefault(false)

        allowedPackageCache[pkg] = labelMatch
        return labelMatch
    }

    private fun resolveForegroundAppPackage(): String? {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
            val winList = runCatching { windows }.getOrNull()
            if (!winList.isNullOrEmpty()) {
                for (w in winList) {
                    if (w.type == AccessibilityWindowInfo.TYPE_APPLICATION && w.isFocused) {
                        val pkg = w.root?.packageName?.toString()
                        if (!pkg.isNullOrBlank() && pkg != packageName) {
                            return pkg
                        }
                    }
                }
                for (w in winList) {
                    if (w.type == AccessibilityWindowInfo.TYPE_APPLICATION) {
                        val pkg = w.root?.packageName?.toString()
                        if (!pkg.isNullOrBlank() && pkg != packageName) {
                            return pkg
                        }
                    }
                }
            }
        }
        val rootPkg = runCatching { rootInActiveWindow?.packageName?.toString() }.getOrNull()
        if (!rootPkg.isNullOrBlank() && rootPkg != packageName) {
            return rootPkg
        }
        return lastForegroundPackage
    }

    private fun isOfficialArrowPuzzleInForeground(): Boolean {
        val pkg = resolveForegroundAppPackage() ?: return true
        lastForegroundPackage = pkg
        return isOfficialArrowPuzzlePackage(pkg)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return
        val pkg = event.packageName?.toString().orEmpty()
        val eventType = event.eventType

        // Always keep foreground package fresh (even before Run is pressed)
        if (eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            if (pkg.isNotEmpty() && pkg != packageName) {
                lastForegroundPackage = pkg
                if (!isOfficialArrowPuzzlePackage(pkg)) {
                    leftOfficialGameDetected = true
                } else {
                    leftOfficialGameDetected = false
                }
            } else if (pkg == packageName) {
                lastForegroundPackage = pkg
                leftOfficialGameDetected = true
            }
        } else if (eventType == AccessibilityEvent.TYPE_WINDOWS_CHANGED) {
            val activePkg = resolveForegroundAppPackage()
            if (!activePkg.isNullOrBlank()) {
                lastForegroundPackage = activePkg
                leftOfficialGameDetected = !isOfficialArrowPuzzlePackage(activePkg)
            }
        }

        if (activeJob?.isActive != true || paused) return
        if (pkg == packageName) return

        val cls = event.className?.toString()?.lowercase().orEmpty()
        if (cls.isNotEmpty() && adClassMarkers.any { cls.contains(it) }) {
            livePopupDetected = PopupMatch.Danger("Ad overlay detected — paused safely")
            return
        }

        val eventText = buildString {
            event.text.forEach { append(it).append(' ') }
            event.contentDescription?.let { append(it) }
        }.lowercase()
        if (eventText.isNotEmpty()) {
            if (dangerPopupKeywords.any { eventText.contains(it) }) {
                livePopupDetected = PopupMatch.Danger("Popup dialog detected — paused safely")
                return
            }
            if (levelCompleteKeywords.any { eventText.contains(it) }) {
                livePopupDetected = PopupMatch.LevelComplete("Level complete detected")
                return
            }
        }

        if (eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED ||
            eventType == AccessibilityEvent.TYPE_WINDOWS_CHANGED
        ) {
            val detected = scanActiveWindowForPopupMatch()
            if (detected != null) {
                livePopupDetected = detected
            }
        }
    }

    override fun onInterrupt() {
        stopSolving()
    }

    override fun onUnbind(intent: Intent?): Boolean {
        stopSolving()
        SolverController.detachAccessibilityService()
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        stopSolving()
        SolverController.detachAccessibilityService()
        serviceScope.cancel()
        gestureThread.quitSafely()
        screenshotExecutor.shutdownNow()
        super.onDestroy()
    }

    private fun scanActiveWindowForPopupMatch(): PopupMatch? {
        val root = runCatching { rootInActiveWindow }.getOrNull() ?: return null
        if (root.packageName?.toString() == packageName) return null
        return findPopupKeywordInNode(root, depth = 0)
    }

    private fun findPopupKeywordInNode(node: AccessibilityNodeInfo?, depth: Int): PopupMatch? {
        if (node == null || depth > 8) return null
        val txt = node.text?.toString()?.lowercase().orEmpty()
        val desc = node.contentDescription?.toString()?.lowercase().orEmpty()
        for (kw in dangerPopupKeywords) {
            if (txt.contains(kw) || desc.contains(kw)) {
                return PopupMatch.Danger("Popup dialog detected — paused safely")
            }
        }
        for (kw in levelCompleteKeywords) {
            if (txt.contains(kw) || desc.contains(kw)) {
                return PopupMatch.LevelComplete("Level complete detected")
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
     * Scans the selected box area cleanly inside the official Arrow Puzzle app, builds the dependency graph,
     * draws detected directional arrows for review, and pauses safely on popups, menu screens, or outside the game.
     */
    fun analyzeSelectedBoxOnly() {
        activeJob?.cancel()
        paused = false
        manualPauseRequested = false
        leftOfficialGameDetected = false
        livePopupDetected = null
        activeJob = serviceScope.launch {
            try {
                if (!isOfficialArrowPuzzleInForeground()) {
                    SolverController.setPreviewPlanVisible(false)
                    SolverController.updateState(
                        SolverState.Paused(0, 0, "Open Arrow Puzzle game first", waitingForPopupClear = false)
                    )
                    return@launch
                }

                val textPopup = scanActiveWindowForPopupMatch()
                if (textPopup is PopupMatch.Danger) {
                    SolverController.setPreviewPlanVisible(false)
                    SolverController.updateState(SolverState.Paused(0, 0, textPopup.reason))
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
        manualPauseRequested = false
        leftOfficialGameDetected = false
        livePopupDetected = null
        activeJob = serviceScope.launch {
            var startTimeMs = System.currentTimeMillis()
            var totalSolved = 0
            var totalInitialDetected = initialPlan?.orderedSteps?.size ?: 0
            var levelsCleared = 0
            var stagnationCount = 0
            var previousArrowCount = Int.MAX_VALUE
            var syncedBoxForLevel = initialPlan != null
            var pendingPlan: SolvePlan? = initialPlan
            var justTransitionedFromNextLevel = false

            try {
                while (true) {
                    while (paused) {
                        delay(60L)
                    }

                    // Strict foreground gate: never run or tap outside the official Arrow Puzzle app
                    if (leftOfficialGameDetected || !isOfficialArrowPuzzleInForeground()) {
                        SolverController.setPreviewPlanVisible(false)
                        SolverController.updateState(
                            SolverState.Paused(
                                currentStep = totalSolved,
                                totalSteps = totalSolved,
                                reason = "Open Arrow Puzzle game — paused safely",
                                waitingForPopupClear = false
                            )
                        )
                        return@launch
                    }

                    val instantPopup = livePopupDetected ?: scanActiveWindowForPopupMatch()
                    if (instantPopup is PopupMatch.Danger) {
                        livePopupDetected = null
                        val shouldResume = handleDangerPopupAndMaybeWait(
                            totalSolved = totalSolved,
                            totalSteps = totalSolved,
                            reason = instantPopup.reason
                        )
                        if (!shouldResume) return@launch
                        totalSolved = 0
                        totalInitialDetected = 0
                        stagnationCount = 0
                        previousArrowCount = Int.MAX_VALUE
                        syncedBoxForLevel = false
                        pendingPlan = null
                        justTransitionedFromNextLevel = false
                        startTimeMs = System.currentTimeMillis()
                        continue
                    } else if (instantPopup is PopupMatch.LevelComplete && totalSolved > 0) {
                        livePopupDetected = null
                        val shouldContinue = handleLevelCompleteAndMaybeWait(
                            totalSolved = totalSolved,
                            totalInitialDetected = totalInitialDetected,
                            startTimeMs = startTimeMs,
                            levelsCleared = ++levelsCleared
                        )
                        if (!shouldContinue) return@launch
                        totalSolved = 0
                        totalInitialDetected = 0
                        stagnationCount = 0
                        previousArrowCount = Int.MAX_VALUE
                        syncedBoxForLevel = false
                        pendingPlan = null
                        justTransitionedFromNextLevel = true
                        startTimeMs = System.currentTimeMillis()
                        continue
                    }

                    var popupClearedDuringPreCheck = false
                    val plan: SolvePlan? = pendingPlan?.let { pre ->
                        pendingPlan = null
                        val visualHealth = checkLiveBoardHealth(pre.boardBounds, pre.redPixelCount)
                        if (visualHealth is LiveBoardHealth.Popup) {
                            SolverController.setPreviewPlanVisible(false)
                            if (!visualHealth.isOutOfLives && totalSolved > 0) {
                                val shouldContinue = handleLevelCompleteAndMaybeWait(
                                    totalSolved = totalSolved,
                                    totalInitialDetected = totalInitialDetected,
                                    startTimeMs = startTimeMs,
                                    levelsCleared = ++levelsCleared
                                )
                                if (!shouldContinue) return@launch
                                totalSolved = 0
                                totalInitialDetected = 0
                                stagnationCount = 0
                                previousArrowCount = Int.MAX_VALUE
                                syncedBoxForLevel = false
                                justTransitionedFromNextLevel = true
                                startTimeMs = System.currentTimeMillis()
                                null
                            } else {
                                val shouldResume = handleDangerPopupAndMaybeWait(
                                    totalSolved = totalSolved,
                                    totalSteps = totalSolved,
                                    reason = visualHealth.reason
                                )
                                if (!shouldResume) return@launch
                                totalSolved = 0
                                totalInitialDetected = 0
                                stagnationCount = 0
                                previousArrowCount = Int.MAX_VALUE
                                syncedBoxForLevel = false
                                justTransitionedFromNextLevel = false
                                popupClearedDuringPreCheck = true
                                startTimeMs = System.currentTimeMillis()
                                null
                            }
                        } else {
                            pre
                        }
                    } ?: run {
                        if (paused) {
                            null
                        } else {
                            SolverController.updateState(SolverState.Capturing)
                            val bitmap = captureCleanScreen()
                            if (bitmap == null) {
                                SolverController.updateState(
                                    SolverState.Error("Screen capture unavailable on this OS version")
                                )
                                return@launch
                            }
                            if (paused || leftOfficialGameDetected || !isOfficialArrowPuzzleInForeground()) {
                                bitmap.recycle()
                                null
                            } else {
                                SolverController.updateCapturedBitmap(bitmap)

                                SolverController.updateState(SolverState.Analyzing)
                                val config = SolverController.config.value
                                val excluded = SolverController.controlBarScreenRect
                                val computed = withContext(Dispatchers.Default) {
                                    val analysis = visionProcessor.analyzeBitmap(bitmap, config, excluded)
                                    solverEngine.buildSolvePlan(analysis)
                                }
                                if (paused) {
                                    null
                                } else {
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
                            }
                        }
                    }
                    if (popupClearedDuringPreCheck || paused || plan == null) continue

                    if (plan.popupReason != null) {
                        SolverController.setPreviewPlanVisible(false)
                        if (plan.popupReason.contains("Menu", ignoreCase = true) ||
                            plan.popupReason.contains("non-board", ignoreCase = true)
                        ) {
                            SolverController.updateState(
                                SolverState.Paused(
                                    currentStep = totalSolved,
                                    totalSteps = totalSolved,
                                    reason = "Menu screen — open a level to run",
                                    waitingForPopupClear = false
                                )
                            )
                            return@launch
                        }

                        val isOutOfLivesModal = checkCurrentModalIsOutOfLives()
                        if (!isOutOfLivesModal && (totalSolved > 0 || justTransitionedFromNextLevel) &&
                            (plan.popupReason.contains("Complete", ignoreCase = true) ||
                                plan.popupReason.contains("button", ignoreCase = true) ||
                                plan.popupReason.contains("dialog", ignoreCase = true))
                        ) {
                            val shouldContinue = handleLevelCompleteAndMaybeWait(
                                totalSolved = totalSolved,
                                totalInitialDetected = totalInitialDetected,
                                startTimeMs = startTimeMs,
                                levelsCleared = if (justTransitionedFromNextLevel) levelsCleared else ++levelsCleared
                            )
                            if (!shouldContinue) return@launch
                            totalSolved = 0
                            totalInitialDetected = 0
                            stagnationCount = 0
                            previousArrowCount = Int.MAX_VALUE
                            syncedBoxForLevel = false
                            justTransitionedFromNextLevel = true
                            startTimeMs = System.currentTimeMillis()
                            continue
                        }
                        val shouldResume = handleDangerPopupAndMaybeWait(
                            totalSolved = totalSolved,
                            totalSteps = totalSolved,
                            reason = plan.popupReason
                        )
                        if (!shouldResume) return@launch
                        totalSolved = 0
                        totalInitialDetected = 0
                        stagnationCount = 0
                        previousArrowCount = Int.MAX_VALUE
                        syncedBoxForLevel = false
                        justTransitionedFromNextLevel = false
                        startTimeMs = System.currentTimeMillis()
                        continue
                    }

                    val stepCount = plan.orderedSteps.size
                    if (totalInitialDetected == 0) {
                        totalInitialDetected = stepCount
                    }

                    if (stepCount == 0) {
                        SolverController.setPreviewPlanVisible(false)
                        val looksLikeNaturalLevelClear = (totalSolved > 0 && previousArrowCount <= 12) ||
                            justTransitionedFromNextLevel
                        if (looksLikeNaturalLevelClear) {
                            val shouldContinue = handleLevelCompleteAndMaybeWait(
                                totalSolved = totalSolved,
                                totalInitialDetected = totalInitialDetected,
                                startTimeMs = startTimeMs,
                                levelsCleared = if (justTransitionedFromNextLevel) levelsCleared else ++levelsCleared
                            )
                            if (!shouldContinue) return@launch
                            totalSolved = 0
                            totalInitialDetected = 0
                            stagnationCount = 0
                            previousArrowCount = Int.MAX_VALUE
                            syncedBoxForLevel = false
                            justTransitionedFromNextLevel = true
                            startTimeMs = System.currentTimeMillis()
                            continue
                        } else if (totalSolved > 0) {
                            // User backed out mid-level to menu or another screen
                            SolverController.updateState(
                                SolverState.Paused(
                                    currentStep = totalSolved,
                                    totalSteps = totalSolved,
                                    reason = "Board exited — open level to resume",
                                    waitingForPopupClear = false
                                )
                            )
                            return@launch
                        } else {
                            SolverController.updateState(
                                SolverState.Error("No arrows detected in board region")
                            )
                            return@launch
                        }
                    }
                    justTransitionedFromNextLevel = false

                    if (stepCount >= previousArrowCount) {
                        stagnationCount++
                        if (stagnationCount >= 3) {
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
                        delay(380L)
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
                    var recalculateNow = false
                    var levelCompleteDetectedMidBatch = false
                    val tapTimestampsMs = LongArray(batchLimit)
                    val baselineRedPixels = plan.redPixelCount

                    var popupInterruptedReason: String? = null
                    var popupInterruptedRemaining = 0

                    for (idx in 0 until batchLimit) {
                        if (paused) break

                        // Immediate foreground app check before each step (<0.05ms cached)
                        if (leftOfficialGameDetected || !isOfficialArrowPuzzleInForeground()) {
                            SolverController.setPreviewPlanVisible(false)
                            SolverController.updateState(
                                SolverState.Paused(
                                    currentStep = totalSolved,
                                    totalSteps = totalSolved + (stepCount - idx),
                                    reason = "Left Arrow Puzzle — paused safely",
                                    waitingForPopupClear = false
                                )
                            )
                            return@launch
                        }

                        // Instant Accessibility text popup guard
                        val midTextPopup = livePopupDetected ?: scanActiveWindowForPopupMatch()
                        if (midTextPopup is PopupMatch.Danger) {
                            livePopupDetected = null
                            popupInterruptedReason = midTextPopup.reason
                            popupInterruptedRemaining = stepCount - idx
                            break
                        } else if (midTextPopup is PopupMatch.LevelComplete && totalSolved > 0) {
                            livePopupDetected = null
                            levelCompleteDetectedMidBatch = true
                            break
                        }

                        // Fast visual guard matched to AOSP 333ms screenshot limit: checks every ~3 taps (>=360ms)
                        val nowUptime = SystemClock.uptimeMillis()
                        if (idx >= 2 &&
                            (idx % 3 == 0 || (nowUptime - lastScreenshotUptimeMs) >= 380L) &&
                            (nowUptime - lastScreenshotUptimeMs) >= 360L
                        ) {
                            when (val health = checkLiveBoardHealth(plan.boardBounds, baselineRedPixels)) {
                                is LiveBoardHealth.Popup -> {
                                    if (!health.isOutOfLives && totalSolved > 0 && idx >= stepCount - 2) {
                                        levelCompleteDetectedMidBatch = true
                                        break
                                    }
                                    popupInterruptedReason = health.reason
                                    popupInterruptedRemaining = stepCount - idx
                                    break
                                }
                                is LiveBoardHealth.RedFailureSpike -> {
                                    // An arrow just failed and turned red! Abort stale plan and recalculate cleanly.
                                    recalculateNow = true
                                    break
                                }
                                LiveBoardHealth.Ok -> Unit
                            }
                        }

                        if (paused || leftOfficialGameDetected) break
                        val step = plan.orderedSteps[idx]
                        if (step.isFallbackCycleBreak) {
                            hitCycleBreak = true
                            break
                        }

                        // Dependency-aware pacing: slice wait in 35ms steps so Pause reacts instantly
                        if (step.directBlockerStepIndices.isNotEmpty()) {
                            var earliestSafeMs = 0L
                            for (bIdx in step.directBlockerStepIndices) {
                                if (bIdx in 0 until idx) {
                                    val blockerStep = plan.orderedSteps[bIdx]
                                    val clearMs = (250L + (blockerStep.exitTravelPx * 0.40f).toLong())
                                        .coerceIn(320L, 760L)
                                    val safeAt = tapTimestampsMs[bIdx] + clearMs
                                    if (safeAt > earliestSafeMs) earliestSafeMs = safeAt
                                }
                            }
                            while (!paused && !leftOfficialGameDetected) {
                                val remainingMs = earliestSafeMs - System.currentTimeMillis()
                                if (remainingMs <= 0L) break
                                delay(minOf(remainingMs, 35L))
                            }
                        }

                        if (paused || leftOfficialGameDetected || !isOfficialArrowPuzzleInForeground()) break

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
                            if (!paused) {
                                paused = true
                                manualPauseRequested = true
                                SolverController.updateState(
                                    SolverState.Paused(
                                        currentStep = idx,
                                        totalSteps = stepCount,
                                        reason = "Interrupted by manual touch"
                                    )
                                )
                            }
                            break
                        }

                        totalSolved++
                        executedInBatch++

                        if (paused) break

                        if (step.arrow.isRed && idx < batchLimit - 1) {
                            var redWait = 240L
                            while (!paused && !leftOfficialGameDetected && redWait > 0L) {
                                val slice = minOf(redWait, 35L)
                                delay(slice)
                                redWait -= slice
                            }
                            recalculateNow = true
                            break
                        }

                        var tapWait = config.tapDelayMs
                        while (!paused && !leftOfficialGameDetected && tapWait > 0L) {
                            val slice = minOf(tapWait, 35L)
                            delay(slice)
                            tapWait -= slice
                        }
                    }

                    if (popupInterruptedReason != null) {
                        val shouldResume = handleDangerPopupAndMaybeWait(
                            totalSolved = totalSolved,
                            totalSteps = totalSolved + popupInterruptedRemaining,
                            reason = popupInterruptedReason
                        )
                        if (!shouldResume) return@launch
                        totalSolved = 0
                        totalInitialDetected = 0
                        stagnationCount = 0
                        previousArrowCount = Int.MAX_VALUE
                        syncedBoxForLevel = false
                        justTransitionedFromNextLevel = false
                        startTimeMs = System.currentTimeMillis()
                        continue
                    }

                    if (paused) {
                        while (paused) {
                            delay(60L)
                        }
                        continue
                    }

                    if (levelCompleteDetectedMidBatch) {
                        val shouldContinue = handleLevelCompleteAndMaybeWait(
                            totalSolved = totalSolved,
                            totalInitialDetected = totalInitialDetected,
                            startTimeMs = startTimeMs,
                            levelsCleared = ++levelsCleared
                        )
                        if (!shouldContinue) return@launch
                        totalSolved = 0
                        totalInitialDetected = 0
                        stagnationCount = 0
                        previousArrowCount = Int.MAX_VALUE
                        syncedBoxForLevel = false
                        justTransitionedFromNextLevel = true
                        startTimeMs = System.currentTimeMillis()
                        continue
                    }

                    if (recalculateNow) {
                        delay(250L)
                        continue
                    }

                    if (!config.autoContinueNextBatch &&
                        !config.autoPlayNextLevel &&
                        !SolverController.overlayMinimized.value &&
                        !hitCycleBreak &&
                        executedInBatch == stepCount
                    ) {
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
                    delay(350L)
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

    private suspend fun handleLevelCompleteAndMaybeWait(
        totalSolved: Int,
        totalInitialDetected: Int,
        startTimeMs: Long,
        levelsCleared: Int
    ): Boolean {
        SolverController.setPreviewPlanVisible(false)
        val config = SolverController.config.value
        val shouldAutoWait = config.autoPlayNextLevel || SolverController.overlayMinimized.value
        if (!shouldAutoWait) {
            val elapsed = System.currentTimeMillis() - startTimeMs
            SolverController.updateState(
                SolverState.Completed(
                    solvedCount = totalSolved,
                    totalDetected = totalInitialDetected,
                    durationMs = elapsed
                )
            )
            return false
        }

        SolverController.updateState(
            SolverState.WaitingForNextLevel(
                lastSolvedCount = totalSolved,
                levelsCleared = levelsCleared,
                countdownSec = 0
            )
        )

        var consecutiveBoardHits = 0
        while (true) {
            while (paused) {
                delay(80L)
            }
            if (leftOfficialGameDetected || !isOfficialArrowPuzzleInForeground()) {
                SolverController.updateState(
                    SolverState.Paused(totalSolved, totalSolved, "Left Arrow Puzzle — paused safely")
                )
                return false
            }

            delay(if (consecutiveBoardHits > 0) 420L else 750L)

            val textPopup = livePopupDetected ?: scanActiveWindowForPopupMatch()
            if (textPopup is PopupMatch.Danger) {
                livePopupDetected = null
                return handleDangerPopupAndMaybeWait(totalSolved, totalSolved, textPopup.reason)
            }

            val sinceLastShot = SystemClock.uptimeMillis() - lastScreenshotUptimeMs
            if (sinceLastShot < 380L) {
                delay(380L - sinceLastShot)
            }
            val bmp = takeScreenshotBitmap(timeoutMs = 1200L) ?: continue
            val excluded = SolverController.controlBarScreenRect
            val peek = try {
                withContext(Dispatchers.Default) {
                    val popup = visionProcessor.detectPopupInBitmap(bmp, excluded)
                    if (popup != null) {
                        val isOutOfLives = visionProcessor.hasCenterRedHeartInModal(bmp, excluded) ||
                            popup.contains("Lives", ignoreCase = true)
                        if (isOutOfLives) {
                            NextLevelPeek.OutOfLives("Out of Lives — paused safely")
                        } else {
                            NextLevelPeek.Waiting
                        }
                    } else {
                        val cfg = SolverController.config.value
                        val analysis = visionProcessor.analyzeBitmap(bmp, cfg, excluded)
                        val plan = solverEngine.buildSolvePlan(analysis)
                        val confidentArrows = plan.arrows.count { it.confidence >= 0.45f }
                        if (plan.popupReason == null &&
                            plan.arrows.size >= 3 &&
                            confidentArrows >= 3 &&
                            plan.unresolvedCount < plan.arrows.size
                        ) {
                            NextLevelPeek.NewBoardReady
                        } else {
                            NextLevelPeek.Waiting
                        }
                    }
                }
            } finally {
                bmp.recycle()
            }

            when (peek) {
                is NextLevelPeek.OutOfLives -> {
                    return handleDangerPopupAndMaybeWait(totalSolved, totalSolved, peek.reason)
                }
                NextLevelPeek.NewBoardReady -> {
                    consecutiveBoardHits++
                    if (consecutiveBoardHits >= 2) {
                        val waitSec = SolverController.config.value.nextLevelWaitSec.coerceIn(1, 15)
                        for (secLeft in waitSec downTo 1) {
                            SolverController.updateState(
                                SolverState.WaitingForNextLevel(
                                    lastSolvedCount = totalSolved,
                                    levelsCleared = levelsCleared,
                                    countdownSec = secLeft
                                )
                            )
                            var sliceMs = 1000L
                            while (sliceMs > 0L) {
                                if (paused || manualPauseRequested) {
                                    while (paused) delay(80L)
                                    if (manualPauseRequested) return false
                                }
                                if (leftOfficialGameDetected || !isOfficialArrowPuzzleInForeground()) {
                                    SolverController.updateState(
                                        SolverState.Paused(totalSolved, totalSolved, "Left Arrow Puzzle — paused safely")
                                    )
                                    return false
                                }
                                val popupDuringCountdown = livePopupDetected ?: scanActiveWindowForPopupMatch()
                                if (popupDuringCountdown is PopupMatch.Danger) {
                                    livePopupDetected = null
                                    return handleDangerPopupAndMaybeWait(totalSolved, totalSolved, popupDuringCountdown.reason)
                                }
                                val step = minOf(sliceMs, 100L)
                                delay(step)
                                sliceMs -= step
                            }
                        }
                        return true
                    }
                }
                NextLevelPeek.Waiting -> {
                    consecutiveBoardHits = 0
                }
            }
        }
    }

    /**
     * When a popup or ad interrupts solving, pauses safely without dispatching touches and
     * passively watches until the user dismisses it and the puzzle board returns (unless manually paused or left game).
     */
    private suspend fun handleDangerPopupAndMaybeWait(
        totalSolved: Int,
        totalSteps: Int,
        reason: String
    ): Boolean {
        SolverController.setPreviewPlanVisible(false)
        livePopupDetected = null
        val config = SolverController.config.value
        val shouldAutoWatch = !manualPauseRequested &&
            (config.autoPlayNextLevel || SolverController.overlayMinimized.value)
        if (!shouldAutoWatch) {
            SolverController.updateState(
                SolverState.Paused(
                    currentStep = totalSolved,
                    totalSteps = totalSteps,
                    reason = reason,
                    waitingForPopupClear = false
                )
            )
            return false
        }

        SolverController.updateState(
            SolverState.Paused(
                currentStep = totalSolved,
                totalSteps = totalSteps,
                reason = reason,
                waitingForPopupClear = true
            )
        )

        var consecutiveBoardHits = 0
        while (true) {
            var waitMs = if (consecutiveBoardHits > 0) 420L else 800L
            while (waitMs > 0L && !manualPauseRequested) {
                if (leftOfficialGameDetected || !isOfficialArrowPuzzleInForeground()) {
                    SolverController.updateState(
                        SolverState.Paused(
                            currentStep = totalSolved,
                            totalSteps = totalSteps,
                            reason = "Left Arrow Puzzle — paused safely",
                            waitingForPopupClear = false
                        )
                    )
                    return false
                }
                val slice = minOf(waitMs, 100L)
                delay(slice)
                waitMs -= slice
            }
            if (manualPauseRequested) {
                SolverController.updateState(
                    SolverState.Paused(
                        currentStep = totalSolved,
                        totalSteps = totalSteps,
                        reason = "Paused by user",
                        waitingForPopupClear = false
                    )
                )
                return false
            }

            val textPopup = livePopupDetected ?: scanActiveWindowForPopupMatch()
            if (textPopup is PopupMatch.Danger) {
                livePopupDetected = null
                consecutiveBoardHits = 0
                continue
            }

            val sinceLastShot = SystemClock.uptimeMillis() - lastScreenshotUptimeMs
            if (sinceLastShot < 380L) {
                delay(380L - sinceLastShot)
            }
            val bmp = takeScreenshotBitmap(timeoutMs = 1200L) ?: continue
            val excluded = SolverController.controlBarScreenRect
            val boardReady = try {
                withContext(Dispatchers.Default) {
                    val visualPopup = visionProcessor.detectPopupInBitmap(bmp, excluded)
                    if (visualPopup != null) {
                        false
                    } else {
                        val cfg = SolverController.config.value
                        val analysis = visionProcessor.analyzeBitmap(bmp, cfg, excluded)
                        val plan = solverEngine.buildSolvePlan(analysis)
                        val confidentArrows = plan.arrows.count { it.confidence >= 0.45f }
                        plan.popupReason == null &&
                            plan.arrows.size >= 3 &&
                            confidentArrows >= 3 &&
                            plan.unresolvedCount < plan.arrows.size
                    }
                }
            } finally {
                bmp.recycle()
            }

            if (boardReady) {
                consecutiveBoardHits++
                if (consecutiveBoardHits >= 2) {
                    livePopupDetected = null
                    return true
                }
            } else {
                consecutiveBoardHits = 0
            }
        }
    }

    fun pauseSolving() {
        paused = true
        manualPauseRequested = true
        when (val current = SolverController.solverState.value) {
            is SolverState.Executing -> {
                SolverController.updateState(
                    SolverState.Paused(
                        currentStep = current.currentStep,
                        totalSteps = current.totalSteps,
                        reason = "Paused by user",
                        waitingForPopupClear = false
                    )
                )
            }
            is SolverState.WaitingForNextLevel -> {
                SolverController.updateState(
                    SolverState.Paused(
                        currentStep = current.lastSolvedCount,
                        totalSteps = current.lastSolvedCount,
                        reason = "Paused before next level",
                        waitingForPopupClear = false
                    )
                )
            }
            is SolverState.Capturing, is SolverState.Analyzing -> {
                SolverController.updateState(
                    SolverState.Paused(
                        currentStep = 0,
                        totalSteps = 0,
                        reason = "Paused by user",
                        waitingForPopupClear = false
                    )
                )
            }
            is SolverState.Paused -> {
                if (current.waitingForPopupClear) {
                    SolverController.updateState(
                        SolverState.Paused(
                            currentStep = current.currentStep,
                            totalSteps = current.totalSteps,
                            reason = "Paused by user",
                            waitingForPopupClear = false
                        )
                    )
                }
            }
            else -> Unit
        }
    }

    fun resumeSolving() {
        livePopupDetected = null
        manualPauseRequested = false
        leftOfficialGameDetected = false
        if (activeJob?.isActive == true) {
            paused = false
        } else {
            startSolving()
        }
    }

    fun stopSolving() {
        paused = false
        manualPauseRequested = false
        leftOfficialGameDetected = false
        livePopupDetected = null
        activeJob?.cancel()
        activeJob = null
        SolverController.resetTransientOverlayFlags()
        SolverController.updateState(SolverState.Idle)
    }

    private suspend fun checkCurrentModalIsOutOfLives(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return false
        val bmp = takeScreenshotBitmap(timeoutMs = 950L) ?: return false
        val excluded = SolverController.controlBarScreenRect
        return try {
            withContext(Dispatchers.Default) {
                visionProcessor.hasCenterRedHeartInModal(bmp, excluded) ||
                    visionProcessor.hasHealthBarZeroHeartsModal(bmp, excluded)
            }
        } finally {
            bmp.recycle()
        }
    }

    private suspend fun checkLiveBoardHealth(
        boardBounds: com.example.model.BoardRect,
        baselineRedPixels: Int
    ): LiveBoardHealth {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return LiveBoardHealth.Ok
        val bmp = takeScreenshotBitmap(timeoutMs = 950L) ?: return LiveBoardHealth.Ok
        val excluded = SolverController.controlBarScreenRect
        return try {
            withContext(Dispatchers.Default) {
                val popup = visionProcessor.detectPopupInBitmap(bmp, excluded)
                if (popup != null) {
                    val isOutOfLives = visionProcessor.hasCenterRedHeartInModal(bmp, excluded) ||
                        popup.contains("Lives", ignoreCase = true)
                    LiveBoardHealth.Popup(popup, isOutOfLives)
                } else {
                    val redPixels = visionProcessor.countBoardRedPixels(bmp, boardBounds, excluded)
                    if (redPixels > baselineRedPixels + 220) {
                        LiveBoardHealth.RedFailureSpike(redPixels)
                    } else {
                        LiveBoardHealth.Ok
                    }
                }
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
        delay(105L)
        return try {
            takeScreenshotBitmap(timeoutMs = 1800L)
        } finally {
            SolverController.setOverlayHiddenForCapture(false)
        }
    }

    private suspend fun takeScreenshotBitmap(timeoutMs: Long = 1800L): Bitmap? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return null
        lastScreenshotUptimeMs = SystemClock.uptimeMillis()
        return withTimeoutOrNull(timeoutMs) {
            suspendCancellableCoroutine { cont ->
                takeScreenshot(
                    Display.DEFAULT_DISPLAY,
                    screenshotExecutor,
                    object : TakeScreenshotCallback {
                        override fun onSuccess(screenshot: ScreenshotResult) {
                            lastScreenshotUptimeMs = SystemClock.uptimeMillis()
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
                            lastScreenshotUptimeMs = SystemClock.uptimeMillis()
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
        SolverController.markTapDispatchActive(active = true, nearOverlay = nearOverlay)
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
            SolverController.markTapDispatchActive(active = false, nearOverlay = nearOverlay)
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
                gestureHandler
            )
            if (!dispatched && cont.isActive) {
                cont.resume(false)
            }
        }
    }
}
