package com.example.model

data class BoardRect(
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int
)

enum class Direction(val dx: Int, val dy: Int, val symbol: String) {
    UP(0, -1, "↑"),
    DOWN(0, 1, "↓"),
    LEFT(-1, 0, "←"),
    RIGHT(1, 0, "→");

    fun opposite(): Direction = when (this) {
        UP -> DOWN
        DOWN -> UP
        LEFT -> RIGHT
        RIGHT -> LEFT
    }
}

data class DetectedArrow(
    val id: Int,
    val direction: Direction,
    val headX: Int,
    val headY: Int,
    val tapX: Int,
    val tapY: Int,
    val boundingBox: BoardRect,
    val pixelCount: Int,
    val componentId: Int,
    val confidence: Float,
    val isRed: Boolean = false
)

data class SolverStep(
    val stepIndex: Int,
    val arrow: DetectedArrow,
    val blockerCountAtTime: Int,
    val isFallbackCycleBreak: Boolean = false,
    val layer: Int = 0,
    val directBlockerStepIndices: List<Int> = emptyList(),
    val exitTravelPx: Int = 0
)

data class SolvePlan(
    val arrows: List<DetectedArrow>,
    val orderedSteps: List<SolverStep>,
    val unresolvedCount: Int,
    val totalComponents: Int,
    val estimatedStrokeWidth: Int,
    val processingTimeMs: Long,
    val roiLeft: Int,
    val roiTop: Int,
    val roiWidth: Int,
    val roiHeight: Int,
    val boardBounds: BoardRect,
    val popupReason: String? = null,
    val redPixelCount: Int = 0
)

data class SolverConfig(
    val tapDelayMs: Long = 85L,
    val tapDurationMs: Long = 28L,
    val boxLeft: Float = 0.02f,
    val boxTop: Float = 0.16f,
    val boxRight: Float = 0.98f,
    val boxBottom: Float = 0.83f,
    val autoResizeBox: Boolean = true,
    val darkThreshold: Int = 0, // 0 = auto adaptive
    val reverifyEveryN: Int = 0, // 0 = seamless all-at-once pass
    val showDebugOverlay: Boolean = false,
    val autoContinueNextBatch: Boolean = true,
    val autoPlayNextLevel: Boolean = true,
    val nextLevelWaitSec: Int = 5
)

sealed class SolverState {
    data object Idle : SolverState()
    data object Capturing : SolverState()
    data object Analyzing : SolverState()
    data class Analyzed(
        val arrowCount: Int,
        val unresolvedCount: Int,
        val processingTimeMs: Long
    ) : SolverState()
    data class Executing(
        val currentStep: Int,
        val totalSteps: Int,
        val currentArrow: DetectedArrow? = null
    ) : SolverState()
    data class Paused(
        val currentStep: Int,
        val totalSteps: Int,
        val reason: String = "Paused by user",
        val waitingForPopupClear: Boolean = false
    ) : SolverState()
    data class WaitingForNextLevel(
        val lastSolvedCount: Int,
        val levelsCleared: Int = 1,
        val countdownSec: Int = 0
    ) : SolverState()
    data class Completed(
        val solvedCount: Int,
        val totalDetected: Int,
        val durationMs: Long
    ) : SolverState()
    data class Error(val message: String) : SolverState()
}
