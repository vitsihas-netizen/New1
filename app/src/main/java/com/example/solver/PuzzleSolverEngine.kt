package com.example.solver

import com.example.model.DetectedArrow
import com.example.model.SolvePlan
import com.example.model.SolverStep
import com.example.vision.VisionAnalysisResult
import java.util.PriorityQueue
import kotlin.math.max
import kotlin.math.roundToInt

class PuzzleSolverEngine {

    fun buildSolvePlan(analysis: VisionAnalysisResult): SolvePlan {
        val startNs = System.nanoTime()
        val arrows = analysis.arrows
        if (arrows.isEmpty()) {
            return SolvePlan(
                arrows = emptyList(),
                orderedSteps = emptyList(),
                unresolvedCount = 0,
                totalComponents = analysis.totalComponents,
                estimatedStrokeWidth = analysis.estimatedStrokeWidth,
                processingTimeMs = analysis.visionTimeMs,
                roiLeft = analysis.roiLeft,
                roiTop = analysis.roiTop,
                roiWidth = analysis.roiWidth,
                roiHeight = analysis.roiHeight,
                boardBounds = analysis.boardBounds,
                popupReason = analysis.popupReason,
                redHeartPixels = analysis.redHeartPixels
            )
        }

        val compToIndex = HashMap<Int, Int>(arrows.size * 2)
        arrows.forEachIndexed { idx, arrow ->
            compToIndex[arrow.componentId] = idx
        }

        val n = arrows.size
        val blockers = Array<MutableSet<Int>>(n) { HashSet() }
        val dependents = Array<MutableList<Int>>(n) { ArrayList() }
        val exitDistance = IntArray(n)

        val roiW = analysis.roiWidth
        val roiH = analysis.roiHeight
        val grid = analysis.componentGrid
        val lateralHalf = max(1, (analysis.estimatedStrokeWidth * 0.35f).roundToInt())

        // Raycast from each arrow's tip in its exit direction to the board edge
        for (i in 0 until n) {
            val arrow = arrows[i]
            val startX = (arrow.headX - analysis.roiLeft).coerceIn(0, roiW - 1)
            val startY = (arrow.headY - analysis.roiTop).coerceIn(0, roiH - 1)
            val dx = arrow.direction.dx
            val dy = arrow.direction.dy
            val px = -dy
            val py = dx

            var x = startX + dx
            var y = startY + dy
            var dist = 0

            while (x in 0 until roiW && y in 0 until roiH) {
                dist++
                for (lat in -lateralHalf..lateralHalf) {
                    val rx = x + px * lat
                    val ry = y + py * lat
                    if (rx in 0 until roiW && ry in 0 until roiH) {
                        val hitCompId = grid[ry * roiW + rx]
                        if (hitCompId > 0 && hitCompId != arrow.componentId) {
                            val blockerIdx = compToIndex[hitCompId]
                            if (blockerIdx != null && blockers[i].add(blockerIdx)) {
                                dependents[blockerIdx].add(i)
                            }
                        }
                    }
                }
                x += dx
                y += dy
            }
            exitDistance[i] = dist
        }

        // Topological sort (peeling unblocked arrows iteratively by wave layer)
        val inDegree = IntArray(n) { blockers[it].size }
        val layerOf = IntArray(n) { 0 }
        val removed = BooleanArray(n)
        val readyQueue = PriorityQueue<Int>(
            compareBy<Int> { layerOf[it] }.thenBy { exitDistance[it] }.thenBy { it }
        )

        for (i in 0 until n) {
            if (inDegree[i] == 0) {
                readyQueue.add(i)
            }
        }

        val orderedSteps = ArrayList<SolverStep>(n)
        var unresolvedFallbackCount = 0

        while (orderedSteps.size < n) {
            if (readyQueue.isNotEmpty()) {
                val u = readyQueue.poll() ?: break
                if (removed[u]) continue
                removed[u] = true
                orderedSteps.add(
                    SolverStep(
                        stepIndex = orderedSteps.size + 1,
                        arrow = arrows[u],
                        blockerCountAtTime = 0,
                        isFallbackCycleBreak = false,
                        layer = layerOf[u]
                    )
                )
                for (v in dependents[u]) {
                    if (!removed[v]) {
                        if (layerOf[u] + 1 > layerOf[v]) {
                            layerOf[v] = layerOf[u] + 1
                        }
                        inDegree[v]--
                        if (inDegree[v] <= 0) {
                            readyQueue.add(v)
                        }
                    }
                }
            } else {
                // Circular dependency fallback: pick the unremoved arrow with fewest active blockers
                var bestIdx = -1
                var bestBlockers = Int.MAX_VALUE
                for (i in 0 until n) {
                    if (!removed[i] && inDegree[i] < bestBlockers) {
                        bestBlockers = inDegree[i]
                        bestIdx = i
                    }
                }
                if (bestIdx == -1) break
                removed[bestIdx] = true
                unresolvedFallbackCount++
                orderedSteps.add(
                    SolverStep(
                        stepIndex = orderedSteps.size + 1,
                        arrow = arrows[bestIdx],
                        blockerCountAtTime = bestBlockers,
                        isFallbackCycleBreak = true,
                        layer = layerOf[bestIdx] + 1
                    )
                )
                for (v in dependents[bestIdx]) {
                    if (!removed[v]) {
                        if (layerOf[bestIdx] + 1 > layerOf[v]) {
                            layerOf[v] = layerOf[bestIdx] + 1
                        }
                        inDegree[v]--
                        if (inDegree[v] <= 0) {
                            readyQueue.add(v)
                        }
                    }
                }
            }
        }

        val solveMs = (System.nanoTime() - startNs) / 1_000_000L
        return SolvePlan(
            arrows = arrows,
            orderedSteps = orderedSteps,
            unresolvedCount = unresolvedFallbackCount,
            totalComponents = analysis.totalComponents,
            estimatedStrokeWidth = analysis.estimatedStrokeWidth,
            processingTimeMs = analysis.visionTimeMs + solveMs,
            roiLeft = analysis.roiLeft,
            roiTop = analysis.roiTop,
            roiWidth = analysis.roiWidth,
            roiHeight = analysis.roiHeight,
            boardBounds = analysis.boardBounds,
            popupReason = analysis.popupReason,
            redHeartPixels = analysis.redHeartPixels
        )
    }
}
