package com.example.solver

import com.example.model.SolvePlan
import com.example.model.SolverStep
import com.example.vision.VisionAnalysisResult
import kotlin.math.max
import kotlin.math.roundToInt

class PuzzleSolverEngine {

    /**
     * Primitive zero-boxing binary min-heap ordered by (layer, exitDistance, index).
     */
    private class PrimitiveReadyMinHeap(
        capacity: Int,
        private val layerOf: IntArray,
        private val exitDistance: IntArray
    ) {
        private val heap = IntArray(max(4, capacity))
        var size: Int = 0
            private set

        fun isNotEmpty(): Boolean = size > 0

        fun push(node: Int) {
            var idx = size++
            heap[idx] = node
            while (idx > 0) {
                val parent = (idx - 1) ushr 1
                val pNode = heap[parent]
                if (isLess(node, pNode)) {
                    heap[idx] = pNode
                    idx = parent
                } else {
                    break
                }
            }
            heap[idx] = node
        }

        fun poll(): Int {
            val top = heap[0]
            val last = heap[--size]
            if (size > 0) {
                var idx = 0
                val half = size ushr 1
                while (idx < half) {
                    var child = (idx shl 1) + 1
                    var cNode = heap[child]
                    val right = child + 1
                    if (right < size && isLess(heap[right], cNode)) {
                        child = right
                        cNode = heap[right]
                    }
                    if (!isLess(cNode, last)) break
                    heap[idx] = cNode
                    idx = child
                }
                heap[idx] = last
            }
            return top
        }

        private fun isLess(a: Int, b: Int): Boolean {
            val la = layerOf[a]
            val lb = layerOf[b]
            if (la != lb) return la < lb
            val da = exitDistance[a]
            val db = exitDistance[b]
            if (da != db) return da < db
            return a < b
        }
    }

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
                redPixelCount = analysis.redPixelCount
            )
        }

        val n = arrows.size
        // Direct O(1) lookup table when component IDs are dense, avoiding HashMap boxing
        var maxCompId = 0
        for (i in 0 until n) {
            if (arrows[i].componentId > maxCompId) maxCompId = arrows[i].componentId
        }
        val compToIndex = IntArray(maxCompId + 1) { -1 }
        for (i in 0 until n) {
            val cid = arrows[i].componentId
            if (cid in 0..maxCompId) compToIndex[cid] = i
        }

        // Flat primitive adjacency structures with timestamp deduplication (zero HashSet allocations)
        val blockers = Array(n) { IntArray(4) }
        val blockerCount = IntArray(n)
        val dependents = Array(n) { IntArray(4) }
        val dependentCount = IntArray(n)
        val seenBlockerStamp = IntArray(n) { -1 }

        val exitDistance = IntArray(n)
        val exitTravelPx = IntArray(n)
        val blockedByUnknown = BooleanArray(n)

        val roiW = analysis.roiWidth
        val roiH = analysis.roiHeight
        val grid = analysis.componentGrid
        val lateralHalf = max(2, (analysis.estimatedStrokeWidth * 0.45f).roundToInt())
        val lateralStride = max(1, lateralHalf)
        val minUnknownArrowPx = max(60, analysis.estimatedStrokeWidth * analysis.estimatedStrokeWidth * 4)

        // Raycast from each arrow's tip in its exit direction to the board edge
        for (i in 0 until n) {
            val arrow = arrows[i]
            val startX = (arrow.headX - analysis.roiLeft).coerceIn(0, roiW - 1)
            val startY = (arrow.headY - analysis.roiTop).coerceIn(0, roiH - 1)
            val dx = arrow.direction.dx
            val dy = arrow.direction.dy
            val px = -dy
            val py = dx

            exitTravelPx[i] = when (arrow.direction) {
                com.example.model.Direction.UP -> (arrow.boundingBox.bottom - analysis.roiTop).coerceAtLeast(0)
                com.example.model.Direction.DOWN -> ((analysis.roiTop + roiH) - arrow.boundingBox.top).coerceAtLeast(0)
                com.example.model.Direction.LEFT -> (arrow.boundingBox.right - analysis.roiLeft).coerceAtLeast(0)
                com.example.model.Direction.RIGHT -> ((analysis.roiLeft + roiW) - arrow.boundingBox.left).coerceAtLeast(0)
            }

            var x = startX + dx
            var y = startY + dy
            var dist = 0

            while (x in 0 until roiW && y in 0 until roiH) {
                dist++
                // Probe center, then symmetric lateral offsets with stride (always checking outer bounds)
                var lat = -lateralHalf
                while (true) {
                    val rx = x + px * lat
                    val ry = y + py * lat
                    if (rx in 0 until roiW && ry in 0 until roiH) {
                        val hitCompId = grid[ry * roiW + rx]
                        if (hitCompId > 0 && hitCompId != arrow.componentId) {
                            val blockerIdx = if (hitCompId <= maxCompId) compToIndex[hitCompId] else -1
                            if (blockerIdx >= 0) {
                                if (seenBlockerStamp[blockerIdx] != i) {
                                    seenBlockerStamp[blockerIdx] = i
                                    val bLen = blockerCount[i]
                                    if (bLen == blockers[i].size) {
                                        blockers[i] = blockers[i].copyOf(bLen * 2)
                                    }
                                    blockers[i][bLen] = blockerIdx
                                    blockerCount[i] = bLen + 1

                                    val dLen = dependentCount[blockerIdx]
                                    if (dLen == dependents[blockerIdx].size) {
                                        dependents[blockerIdx] = dependents[blockerIdx].copyOf(dLen * 2)
                                    }
                                    dependents[blockerIdx][dLen] = i
                                    dependentCount[blockerIdx] = dLen + 1
                                }
                            } else {
                                val unknownPx = analysis.componentPixelCounts[hitCompId] ?: Int.MAX_VALUE
                                if (unknownPx >= minUnknownArrowPx) {
                                    blockedByUnknown[i] = true
                                }
                            }
                        }
                    }
                    if (lat == lateralHalf) break
                    val nextLat = lat + lateralStride
                    lat = if (nextLat > lateralHalf) lateralHalf else nextLat
                }
                x += dx
                y += dy
            }
            exitDistance[i] = dist
        }

        // Kahn's topological wave-peeling with primitive Min-Heap
        val inDegree = IntArray(n) { blockerCount[it] }
        val layerOf = IntArray(n)
        val removed = BooleanArray(n)
        val stepPositionOfArrow = IntArray(n) { -1 }
        val readyQueue = PrimitiveReadyMinHeap(n, layerOf, exitDistance)

        for (i in 0 until n) {
            if (inDegree[i] == 0 && !blockedByUnknown[i]) {
                readyQueue.push(i)
            }
        }

        val orderedSteps = ArrayList<SolverStep>(n)
        var unresolvedFallbackCount = 0

        while (orderedSteps.size < n) {
            if (readyQueue.isNotEmpty()) {
                val u = readyQueue.poll()
                if (removed[u]) continue
                removed[u] = true
                val bCount = blockerCount[u]
                val blockerStepList = if (bCount == 0) {
                    emptyList()
                } else {
                    val list = ArrayList<Int>(bCount)
                    val arr = blockers[u]
                    for (bi in 0 until bCount) {
                        val sp = stepPositionOfArrow[arr[bi]]
                        if (sp >= 0) list.add(sp)
                    }
                    list
                }
                stepPositionOfArrow[u] = orderedSteps.size
                orderedSteps.add(
                    SolverStep(
                        stepIndex = orderedSteps.size + 1,
                        arrow = arrows[u],
                        blockerCountAtTime = 0,
                        isFallbackCycleBreak = false,
                        layer = layerOf[u],
                        directBlockerStepIndices = blockerStepList,
                        exitTravelPx = exitTravelPx[u]
                    )
                )
                val deps = dependents[u]
                val dCount = dependentCount[u]
                val nextLayer = layerOf[u] + 1
                for (di in 0 until dCount) {
                    val v = deps[di]
                    if (!removed[v]) {
                        if (nextLayer > layerOf[v]) layerOf[v] = nextLayer
                        inDegree[v]--
                        if (inDegree[v] <= 0 && !blockedByUnknown[v]) {
                            readyQueue.push(v)
                        }
                    }
                }
            } else {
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
                        blockerCountAtTime = bestBlockers + if (blockedByUnknown[bestIdx]) 1 else 0,
                        isFallbackCycleBreak = true,
                        layer = layerOf[bestIdx] + 1,
                        exitTravelPx = exitTravelPx[bestIdx]
                    )
                )
                val deps = dependents[bestIdx]
                val dCount = dependentCount[bestIdx]
                val nextLayer = layerOf[bestIdx] + 1
                for (di in 0 until dCount) {
                    val v = deps[di]
                    if (!removed[v]) {
                        if (nextLayer > layerOf[v]) layerOf[v] = nextLayer
                        inDegree[v]--
                        if (inDegree[v] <= 0 && !blockedByUnknown[v]) {
                            readyQueue.push(v)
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
            redPixelCount = analysis.redPixelCount
        )
    }
}
