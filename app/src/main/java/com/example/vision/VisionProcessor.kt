package com.example.vision

import android.graphics.Bitmap
import com.example.model.BoardRect
import com.example.model.DetectedArrow
import com.example.model.Direction
import com.example.model.SolverConfig
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

data class NormalizedBox(
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float
)

data class VisionAnalysisResult(
    val arrows: List<DetectedArrow>,
    val componentGrid: IntArray,
    val roiLeft: Int,
    val roiTop: Int,
    val roiWidth: Int,
    val roiHeight: Int,
    val totalComponents: Int,
    val estimatedStrokeWidth: Int,
    val boardBounds: BoardRect,
    val visionTimeMs: Long,
    val popupReason: String? = null
)

class VisionProcessor {

    fun analyzeBitmap(bitmap: Bitmap, config: SolverConfig): VisionAnalysisResult {
        val fullW = bitmap.width
        val fullH = bitmap.height
        val fullPixels = IntArray(fullW * fullH)
        bitmap.getPixels(fullPixels, 0, fullW, 0, 0, fullW, fullH)
        return analyzeFullImagePixels(fullPixels, fullW, fullH, config)
    }

    fun autoDetectBoardBoxFromBitmap(bitmap: Bitmap): NormalizedBox {
        val fullW = bitmap.width
        val fullH = bitmap.height
        val fullPixels = IntArray(fullW * fullH)
        bitmap.getPixels(fullPixels, 0, fullW, 0, 0, fullW, fullH)
        return autoDetectBoardBox(fullPixels, fullW, fullH)
    }

    /**
     * Dynamically finds the active puzzle board rectangle by scanning between header and footer
     * for contiguous bands containing thin arrow strokes or grid dots while rejecting UI pills/Ad buttons.
     */
    fun autoDetectBoardBox(fullPixels: IntArray, fullW: Int, fullH: Int): NormalizedBox {
        if (fullW < 40 || fullH < 80) {
            return NormalizedBox(0.02f, 0.16f, 0.98f, 0.83f)
        }

        val scanTop = (fullH * 0.125f).roundToInt().coerceIn(0, fullH - 2)
        val scanBottom = (fullH * 0.90f).roundToInt().coerceIn(scanTop + 1, fullH)
        val scanLeft = (fullW * 0.01f).roundToInt().coerceIn(0, fullW - 2)
        val scanRight = (fullW * 0.99f).roundToInt().coerceIn(scanLeft + 1, fullW)

        var lightSamples = 0
        var totalSamples = 0
        for (y in scanTop until scanBottom step 12) {
            val rowOff = y * fullW
            for (x in scanLeft until scanRight step 12) {
                val c = fullPixels[rowOff + x]
                val lum = (((c shr 16) and 0xFF) * 77 + ((c shr 8) and 0xFF) * 150 + (c and 0xFF) * 29) shr 8
                if (lum >= 160) lightSamples++
                totalSamples++
            }
        }
        val bgIsLight = lightSamples >= totalSamples / 2

        val yStep = 4
        val xStep = 2
        val rowHits = ArrayList<Triple<Int, Int, Int>>() // (y, rowMinX, rowMaxX)
        val rowCleanBg = BooleanArray((scanBottom - scanTop) / yStep + 2)

        for (y in scanTop until scanBottom step yStep) {
            val rowIdx = (y - scanTop) / yStep
            val rowOff = y * fullW
            var bgCount = 0
            var thinStrokeRuns = 0
            var dotCount = 0
            var thickSolidCount = 0
            var saturatedNonRed = 0
            var rowMinX = fullW
            var rowMaxX = 0

            var currentInkRun = 0
            var currentDotRun = 0
            var sampledCols = 0

            var x = scanLeft
            while (x < scanRight) {
                sampledCols++
                val c = fullPixels[rowOff + x]
                val r = (c shr 16) and 0xFF
                val g = (c shr 8) and 0xFF
                val b = c and 0xFF
                val maxC = max(r, max(g, b))
                val minC = min(r, min(g, b))
                val lum = (r * 77 + g * 150 + b * 29) shr 8

                val isRed = (r > 155 && g < 115 && b < 115)
                val isInk = if (bgIsLight) {
                    lum < 145 || isRed
                } else {
                    lum > 130
                }
                val isDot = bgIsLight && !isInk && lum in 192..238 && (maxC - minC) <= 28
                val isBg = if (bgIsLight) lum >= 235 else lum <= 45

                if (bgIsLight && !isRed && (maxC - minC) > 65 && maxC > 140) {
                    saturatedNonRed++
                }
                if (isBg) bgCount++

                if (isInk) {
                    currentInkRun++
                    if (x < rowMinX) rowMinX = x
                    if (x > rowMaxX) rowMaxX = x
                } else {
                    if (currentInkRun in 1..9) {
                        thinStrokeRuns++
                    } else if (currentInkRun > 16) {
                        thickSolidCount++
                    }
                    currentInkRun = 0
                }

                if (isDot) {
                    currentDotRun++
                    if (x < rowMinX) rowMinX = x
                    if (x > rowMaxX) rowMaxX = x
                } else {
                    if (currentDotRun in 1..4) {
                        dotCount++
                    }
                    currentDotRun = 0
                }
                x += xStep
            }
            if (currentInkRun in 1..9) thinStrokeRuns++
            if (currentDotRun in 1..4) dotCount++

            val bgRatio = bgCount.toFloat() / max(1, sampledCols)
            if (rowIdx in rowCleanBg.indices) {
                rowCleanBg[rowIdx] = bgRatio >= 0.94f && thinStrokeRuns == 0 && thickSolidCount == 0
            }
            val isBoardRow = bgRatio >= 0.55f &&
                thickSolidCount <= 1 &&
                saturatedNonRed < (sampledCols * 0.03f) &&
                (thinStrokeRuns >= 1 || dotCount >= 5)

            if (isBoardRow && rowMaxX > rowMinX) {
                rowHits.add(Triple(y, rowMinX, rowMaxX))
            }
        }

        if (rowHits.isEmpty()) {
            return NormalizedBox(0.02f, 0.16f, 0.98f, 0.83f)
        }

        val cleanGapThresholdPx = (fullH * 0.032f).roundToInt().coerceAtLeast(16)
        fun isCleanGapBetween(y1: Int, y2: Int): Boolean {
            if (y2 - y1 <= cleanGapThresholdPx) return false
            val r1 = ((y1 - scanTop) / yStep).coerceIn(0, rowCleanBg.lastIndex)
            val r2 = ((y2 - scanTop) / yStep).coerceIn(0, rowCleanBg.lastIndex)
            var cleanCount = 0
            var total = 0
            for (idx in r1..r2) {
                total++
                if (rowCleanBg[idx]) cleanCount++
            }
            return total > 0 && cleanCount >= total * 0.70f
        }

        var bestStartIdx = 0
        var bestEndIdx = 0
        var bestSpan = 0

        var curStartIdx = 0
        for (i in 1 until rowHits.size) {
            if (isCleanGapBetween(rowHits[i - 1].first, rowHits[i].first) ||
                rowHits[i].first - rowHits[i - 1].first > fullH * 0.09f
            ) {
                val span = rowHits[i - 1].first - rowHits[curStartIdx].first
                if (span > bestSpan) {
                    bestSpan = span
                    bestStartIdx = curStartIdx
                    bestEndIdx = i - 1
                }
                curStartIdx = i
            }
        }
        val lastSpan = rowHits.last().first - rowHits[curStartIdx].first
        if (lastSpan > bestSpan) {
            bestSpan = lastSpan
            bestStartIdx = curStartIdx
            bestEndIdx = rowHits.size - 1
        }

        val minBoardY = rowHits[bestStartIdx].first
        val maxBoardY = rowHits[bestEndIdx].first
        var minBoardX = fullW
        var maxBoardX = 0
        for (i in bestStartIdx..bestEndIdx) {
            if (rowHits[i].second < minBoardX) minBoardX = rowHits[i].second
            if (rowHits[i].third > maxBoardX) maxBoardX = rowHits[i].third
        }

        if (maxBoardY - minBoardY < fullH * 0.12f || maxBoardX <= minBoardX) {
            return NormalizedBox(0.02f, 0.16f, 0.98f, 0.83f)
        }

        val padX = (fullW * 0.015f).roundToInt()
        val padY = (fullH * 0.012f).roundToInt()
        val finalLeft = ((minBoardX - padX).toFloat() / fullW).coerceIn(0.01f, 0.25f)
        val finalRight = ((maxBoardX + padX).toFloat() / fullW).coerceIn(0.75f, 0.99f)
        val finalTop = ((minBoardY - padY).toFloat() / fullH).coerceIn(0.12f, 0.45f)
        val finalBottom = ((maxBoardY + padY).toFloat() / fullH).coerceIn(finalTop + 0.18f, 0.91f)

        return NormalizedBox(finalLeft, finalTop, finalRight, finalBottom)
    }

    fun analyzeFullImagePixels(
        fullPixels: IntArray,
        fullW: Int,
        fullH: Int,
        config: SolverConfig
    ): VisionAnalysisResult {
        val popupReason = detectModalPopupOrOverlay(fullPixels, fullW, fullH)
        if (popupReason != null) {
            return VisionAnalysisResult(
                arrows = emptyList(),
                componentGrid = IntArray(0),
                roiLeft = 0,
                roiTop = 0,
                roiWidth = 0,
                roiHeight = 0,
                totalComponents = 0,
                estimatedStrokeWidth = 0,
                boardBounds = BoardRect(0, 0, fullW, fullH),
                visionTimeMs = 1L,
                popupReason = popupReason
            )
        }

        val box = if (config.autoResizeBox) {
            autoDetectBoardBox(fullPixels, fullW, fullH)
        } else {
            NormalizedBox(
                left = config.boxLeft.coerceIn(0f, 0.8f),
                top = config.boxTop.coerceIn(0f, 0.8f),
                right = config.boxRight.coerceIn(config.boxLeft + 0.15f, 1f),
                bottom = config.boxBottom.coerceIn(config.boxTop + 0.15f, 1f)
            )
        }

        val roiLeft = (fullW * box.left).roundToInt().coerceIn(0, max(0, fullW - 2))
        val roiRight = (fullW * box.right).roundToInt().coerceIn(roiLeft + 1, fullW)
        val roiTop = (fullH * box.top).roundToInt().coerceIn(0, max(0, fullH - 2))
        val roiBottom = (fullH * box.bottom).roundToInt().coerceIn(roiTop + 1, fullH)

        val roiW = roiRight - roiLeft
        val roiH = roiBottom - roiTop
        val roiPixels = IntArray(roiW * roiH)
        for (y in 0 until roiH) {
            System.arraycopy(fullPixels, (roiTop + y) * fullW + roiLeft, roiPixels, y * roiW, roiW)
        }
        return analyzeRoiPixels(
            pixels = roiPixels,
            roiW = roiW,
            roiH = roiH,
            roiLeft = roiLeft,
            roiTop = roiTop,
            config = config
        )
    }

    /**
     * Detects modal dialogs ("Out of Lives!", "Level Complete!", Ad prompts) without relying on
     * header hearts or red pixel counts (which can overlap with red arrows on the board).
     */
    fun detectModalPopupOrOverlay(fullPixels: IntArray, fullW: Int, fullH: Int): String? {
        if (fullW < 40 || fullH < 80) return null

        val yStart = (fullH * 0.30f).roundToInt()
        val yEnd = (fullH * 0.70f).roundToInt()
        var marginSamples = 0
        var dimmedGraySamples = 0
        var pureBrightSamples = 0

        for (y in yStart until yEnd step 6) {
            val rowOff = y * fullW
            for (x in (fullW * 0.01f).roundToInt()..(fullW * 0.035f).roundToInt() step 3) {
                val c = fullPixels[rowOff + x]
                val lum = (((c shr 16) and 0xFF) * 77 + ((c shr 8) and 0xFF) * 150 + (c and 0xFF) * 29) shr 8
                marginSamples++
                if (lum in 55..215) dimmedGraySamples++
                if (lum >= 235) pureBrightSamples++
            }
            for (x in (fullW * 0.965f).roundToInt()..(fullW * 0.99f).roundToInt() step 3) {
                val c = fullPixels[rowOff + x]
                val lum = (((c shr 16) and 0xFF) * 77 + ((c shr 8) and 0xFF) * 150 + (c and 0xFF) * 29) shr 8
                marginSamples++
                if (lum in 55..215) dimmedGraySamples++
                if (lum >= 235) pureBrightSamples++
            }
        }

        if (marginSamples > 20 && dimmedGraySamples > marginSamples * 0.65f && pureBrightSamples < marginSamples * 0.15f) {
            var centerBright = 0
            var centerSamples = 0
            for (y in (fullH * 0.35f).roundToInt() until (fullH * 0.65f).roundToInt() step 10) {
                val rowOff = y * fullW
                for (x in (fullW * 0.25f).roundToInt() until (fullW * 0.75f).roundToInt() step 10) {
                    val c = fullPixels[rowOff + x]
                    val lum = (((c shr 16) and 0xFF) * 77 + ((c shr 8) and 0xFF) * 150 + (c and 0xFF) * 29) shr 8
                    centerSamples++
                    if (lum >= 230) centerBright++
                }
            }
            if (centerSamples > 0 && centerBright > centerSamples * 0.30f) {
                return "Popup dialog detected — paused safely"
            }
        }

        // Check for large solid vivid UI pill buttons (e.g. blue "Get More Lives", green "Continue")
        var vividButtonRows = 0
        for (y in (fullH * 0.35f).roundToInt() until (fullH * 0.80f).roundToInt() step 4) {
            val rowOff = y * fullW
            var maxRun = 0
            var curRun = 0
            for (x in (fullW * 0.15f).roundToInt() until (fullW * 0.85f).roundToInt() step 2) {
                val c = fullPixels[rowOff + x]
                val r = (c shr 16) and 0xFF
                val g = (c shr 8) and 0xFF
                val b = c and 0xFF
                val isVividBlueOrGreen = (b > 190 && r < 95) || (g > 175 && r < 95 && b < 145)
                if (isVividBlueOrGreen) {
                    curRun += 2
                    if (curRun > maxRun) maxRun = curRun
                } else {
                    curRun = 0
                }
            }
            if (maxRun > fullW * 0.30f) {
                vividButtonRows++
            }
        }
        if (vividButtonRows >= 5) {
            return "Popup button detected — paused safely"
        }

        return null
    }

    fun analyzeRoiPixels(
        pixels: IntArray,
        roiW: Int,
        roiH: Int,
        roiLeft: Int,
        roiTop: Int,
        config: SolverConfig
    ): VisionAnalysisResult {
        val startNs = System.nanoTime()
        val roiRight = roiLeft + roiW
        val roiBottom = roiTop + roiH
        val totalPixels = roiW * roiH

        val luminances = IntArray(totalPixels)
        val isRedStroke = BooleanArray(totalPixels)
        val histogram = IntArray(256)
        for (i in 0 until totalPixels) {
            val c = pixels[i]
            val r = (c shr 16) and 0xFF
            val g = (c shr 8) and 0xFF
            val b = c and 0xFF
            val lum = (r * 77 + g * 150 + b * 29) shr 8
            luminances[i] = lum
            isRedStroke[i] = (r > 155 && g < 115 && b < 115)
            histogram[lum]++
        }

        val bgIsLight = isLightBackground(histogram, totalPixels)
        val threshold = if (config.darkThreshold > 0) {
            config.darkThreshold.coerceIn(20, 235)
        } else {
            computeAdaptiveThreshold(histogram, totalPixels, bgIsLight)
        }

        val binary = BooleanArray(totalPixels)
        if (bgIsLight) {
            for (i in 0 until totalPixels) {
                binary[i] = luminances[i] < threshold || isRedStroke[i]
            }
        } else {
            for (i in 0 until totalPixels) {
                binary[i] = luminances[i] > threshold
            }
        }

        val strokeWidth = estimateStrokeWidth(binary, roiW, roiH)
        val minComponentPixels = max(18, strokeWidth * strokeWidth * 2)

        val componentGrid = IntArray(totalPixels)
        val rawComponents = extractConnectedComponents(
            binary = binary,
            w = roiW,
            h = roiH,
            componentGrid = componentGrid,
            minPixels = minComponentPixels
        )

        var bMinX = roiW
        var bMinY = roiH
        var bMaxX = 0
        var bMaxY = 0
        val validComponents = rawComponents.filter { comp ->
            val cw = comp.maxX - comp.minX + 1
            val ch = comp.maxY - comp.minY + 1
            !(cw > roiW * 0.96f && ch > roiH * 0.96f)
        }

        for (comp in validComponents) {
            if (comp.minX < bMinX) bMinX = comp.minX
            if (comp.minY < bMinY) bMinY = comp.minY
            if (comp.maxX > bMaxX) bMaxX = comp.maxX
            if (comp.maxY > bMaxY) bMaxY = comp.maxY
        }

        val boardBounds = if (validComponents.isEmpty()) {
            BoardRect(roiLeft, roiTop, roiRight, roiBottom)
        } else {
            BoardRect(
                roiLeft + bMinX,
                roiTop + bMinY,
                roiLeft + bMaxX + 1,
                roiTop + bMaxY + 1
            )
        }

        val detectedArrows = ArrayList<DetectedArrow>(validComponents.size)
        var arrowId = 1
        for (comp in validComponents) {
            val detected = detectArrowForComponent(
                comp = comp,
                componentGrid = componentGrid,
                roiW = roiW,
                roiH = roiH,
                roiLeft = roiLeft,
                roiTop = roiTop,
                strokeWidth = strokeWidth,
                arrowId = arrowId
            )
            if (detected != null) {
                detectedArrows.add(detected)
                arrowId++
            }
        }

        val elapsedMs = (System.nanoTime() - startNs) / 1_000_000L
        return VisionAnalysisResult(
            arrows = detectedArrows,
            componentGrid = componentGrid,
            roiLeft = roiLeft,
            roiTop = roiTop,
            roiWidth = roiW,
            roiHeight = roiH,
            totalComponents = validComponents.size,
            estimatedStrokeWidth = strokeWidth,
            boardBounds = boardBounds,
            visionTimeMs = elapsedMs,
            popupReason = null
        )
    }

    private fun isLightBackground(histogram: IntArray, totalPixels: Int): Boolean {
        var darkCount = 0
        var lightCount = 0
        for (i in 0 until 128) darkCount += histogram[i]
        for (i in 128 until 256) lightCount += histogram[i]
        return lightCount >= darkCount
    }

    private fun computeAdaptiveThreshold(
        histogram: IntArray,
        totalPixels: Int,
        bgIsLight: Boolean
    ): Int {
        var sum = 0L
        for (i in 0 until 256) sum += i.toLong() * histogram[i]

        var sumB = 0L
        var wB = 0L
        var maxVar = -1.0
        var otsu = 128

        for (t in 0 until 256) {
            wB += histogram[t]
            if (wB == 0L) continue
            val wF = totalPixels - wB
            if (wF == 0L) break
            sumB += t.toLong() * histogram[t]
            val mB = sumB.toDouble() / wB
            val mF = (sum - sumB).toDouble() / wF
            val diff = mB - mF
            val betweenVar = wB.toDouble() * wF.toDouble() * diff * diff
            if (betweenVar > maxVar) {
                maxVar = betweenVar
                otsu = t
            }
        }

        return if (bgIsLight) {
            otsu.coerceIn(70, 175)
        } else {
            otsu.coerceIn(80, 185)
        }
    }

    private fun estimateStrokeWidth(binary: BooleanArray, w: Int, h: Int): Int {
        val runCounts = IntArray(25)
        val stepY = max(1, h / 48)
        for (y in 0 until h step stepY) {
            var run = 0
            val rowOffset = y * w
            for (x in 0 until w) {
                if (binary[rowOffset + x]) {
                    run++
                } else {
                    if (run in 2..24) runCounts[run]++
                    run = 0
                }
            }
            if (run in 2..24) runCounts[run]++
        }

        val stepX = max(1, w / 48)
        for (x in 0 until w step stepX) {
            var run = 0
            for (y in 0 until h) {
                if (binary[y * w + x]) {
                    run++
                } else {
                    if (run in 2..24) runCounts[run]++
                    run = 0
                }
            }
            if (run in 2..24) runCounts[run]++
        }

        var bestLen = 4
        var bestCount = -1
        for (len in 2..18) {
            if (runCounts[len] > bestCount) {
                bestCount = runCounts[len]
                bestLen = len
            }
        }
        return bestLen.coerceIn(2, 16)
    }

    private class RawComponent(
        val id: Int,
        val minX: Int,
        val minY: Int,
        val maxX: Int,
        val maxY: Int,
        val pixelIndices: IntArray
    )

    private fun extractConnectedComponents(
        binary: BooleanArray,
        w: Int,
        h: Int,
        componentGrid: IntArray,
        minPixels: Int
    ): List<RawComponent> {
        val visited = BooleanArray(binary.size)
        val result = ArrayList<RawComponent>(256)
        var queue = IntArray(8192)
        var nextId = 1

        val dxs = intArrayOf(-1, 0, 1, -1, 1, -1, 0, 1)
        val dys = intArrayOf(-1, -1, -1, 0, 0, 1, 1, 1)

        for (y in 0 until h) {
            val rowOffset = y * w
            for (x in 0 until w) {
                val startIdx = rowOffset + x
                if (!binary[startIdx] || visited[startIdx]) continue

                var head = 0
                var tail = 0
                queue[tail++] = startIdx
                visited[startIdx] = true

                var minX = x
                var maxX = x
                var minY = y
                var maxY = y

                while (head < tail) {
                    val idx = queue[head++]
                    val cy = idx / w
                    val cx = idx - cy * w

                    if (cx < minX) minX = cx
                    if (cx > maxX) maxX = cx
                    if (cy < minY) minY = cy
                    if (cy > maxY) maxY = cy

                    for (k in 0 until 8) {
                        val nx = cx + dxs[k]
                        val ny = cy + dys[k]
                        if (nx in 0 until w && ny in 0 until h) {
                            val nIdx = ny * w + nx
                            if (binary[nIdx] && !visited[nIdx]) {
                                visited[nIdx] = true
                                if (tail >= queue.size) {
                                    queue = queue.copyOf(queue.size * 2)
                                }
                                queue[tail++] = nIdx
                            }
                        }
                    }
                }

                if (tail >= minPixels) {
                    val compId = nextId++
                    for (i in 0 until tail) {
                        componentGrid[queue[i]] = compId
                    }
                    result.add(
                        RawComponent(
                            id = compId,
                            minX = minX,
                            minY = minY,
                            maxX = maxX,
                            maxY = maxY,
                            pixelIndices = queue.copyOf(tail)
                        )
                    )
                }
            }
        }
        return result
    }

    /**
     * O(inkPixels) arrowhead detector operating directly over the component's foreground pixel
     * list and componentGrid — zero bounding-box patch allocation and ~20x faster on dense grids.
     */
    private fun detectArrowForComponent(
        comp: RawComponent,
        componentGrid: IntArray,
        roiW: Int,
        roiH: Int,
        roiLeft: Int,
        roiTop: Int,
        strokeWidth: Int,
        arrowId: Int
    ): DetectedArrow? {
        val pixels = comp.pixelIndices
        val count = pixels.size
        if (count == 0) return null

        val compId = comp.id
        fun hasInk(x: Int, y: Int): Boolean {
            return x in 0 until roiW && y in 0 until roiH && componentGrid[y * roiW + x] == compId
        }

        val t = strokeWidth.toFloat()
        val shoulderOffset = max(2, (t * 1.35f).roundToInt())
        val aheadCheck = max(2, (t * 1.2f).roundToInt())
        val barbMinDist = max(1, (t * 0.6f).roundToInt())
        val barbMaxDist = max(4, (t * 2.8f).roundToInt())
        val wingInner = max(1, (t * 0.75f).roundToInt())
        val wingOuter = max(3, (t * 2.4f).roundToInt())
        val innerShaftDist = max(4, (t * 3.0f).roundToInt())
        val outerShaftStart = max(innerShaftDist + 1, (t * 3.6f).roundToInt())
        val outerShaftEnd = max(outerShaftStart + 2, (t * 4.6f).roundToInt())
        val outerShaftHalfW = max(2, (t * 0.85f).roundToInt())
        val shaftHalfW = 1
        val nearMaxDist = max(3, (t * 2.0f).roundToInt())
        val outerClearStart = wingOuter + 1
        val outerClearEnd = wingOuter + max(2, t.roundToInt())
        val shoulderNoiseStart = max(2, (t * 0.7f).roundToInt())

        var bestScore = Float.NEGATIVE_INFINITY
        var bestDir = Direction.UP
        var bestHeadX = (comp.minX + comp.maxX) / 2
        var bestHeadY = (comp.minY + comp.maxY) / 2

        val dirs = Direction.entries
        for (i in 0 until count) {
            val pIdx = pixels[i]
            val y = pIdx / roiW
            val x = pIdx - y * roiW

            for (dIdx in 0 until dirs.size) {
                val dir = dirs[dIdx]
                val dx = dir.dx
                val dy = dir.dy
                val px = -dy
                val py = dx

                // Fast-reject ~95% of pixels in 3 lookups
                if (hasInk(x + dx, y + dy)) continue
                if (hasInk(x + px * shoulderOffset, y + py * shoulderOffset)) continue
                if (hasInk(x - px * shoulderOffset, y - py * shoulderOffset)) continue

                var aheadInk = false
                for (a in 1..aheadCheck) {
                    for (lat in -1..1) {
                        if (hasInk(x + dx * a + px * lat, y + dy * a + py * lat)) {
                            aheadInk = true
                            break
                        }
                    }
                    if (aheadInk) break
                }
                if (aheadInk) continue

                var shaftHits = 0
                var exactCenterHits = 0
                for (d in 1..innerShaftDist) {
                    if (hasInk(x - dx * d, y - dy * d)) exactCenterHits++
                    var rowHit = false
                    for (lat in -shaftHalfW..shaftHalfW) {
                        if (hasInk(x - dx * d + px * lat, y - dy * d + py * lat)) {
                            rowHit = true
                            break
                        }
                    }
                    if (rowHit) shaftHits++
                }
                val shaftRatio = shaftHits.toFloat() / innerShaftDist
                val centerRatio = exactCenterHits.toFloat() / innerShaftDist
                if (shaftRatio < 0.82f || centerRatio < 0.65f) continue

                var outerHits = 0
                var outerTotal = 0
                for (d in outerShaftStart..outerShaftEnd) {
                    var rowHit = false
                    for (lat in -outerShaftHalfW..outerShaftHalfW) {
                        if (hasInk(x - dx * d + px * lat, y - dy * d + py * lat)) {
                            rowHit = true
                            break
                        }
                    }
                    outerTotal++
                    if (rowHit) outerHits++
                }
                val outerShaftRatio = outerHits.toFloat() / max(1, outerTotal)
                if (outerShaftRatio < 0.60f) continue

                var leftWing = 0
                var rightWing = 0
                var leftNear = 0
                var rightNear = 0
                var outerNoise = 0

                for (d in barbMinDist..barbMaxDist) {
                    for (lat in wingInner..wingOuter) {
                        if (hasInk(x - dx * d - px * lat, y - dy * d - py * lat)) {
                            leftWing++
                            if (d <= nearMaxDist) leftNear++
                        }
                        if (hasInk(x - dx * d + px * lat, y - dy * d + py * lat)) {
                            rightWing++
                            if (d <= nearMaxDist) rightNear++
                        }
                    }
                    for (lat in outerClearStart..outerClearEnd) {
                        if (hasInk(x - dx * d - px * lat, y - dy * d - py * lat)) outerNoise++
                        if (hasInk(x - dx * d + px * lat, y - dy * d + py * lat)) outerNoise++
                    }
                }

                if (leftNear == 0 || rightNear == 0) continue
                val minWing = min(leftWing, rightWing).toFloat()
                val maxWing = max(leftWing, rightWing).toFloat()
                val symmetry = minWing / maxWing
                if (symmetry < 0.45f) continue

                var shoulderNoise = 0
                for (lat in shoulderNoiseStart..wingOuter) {
                    if (hasInk(x + px * lat, y + py * lat)) shoulderNoise++
                    if (hasInk(x - px * lat, y - py * lat)) shoulderNoise++
                }

                val tipBonus = if (!hasInk(x + dx * 2, y + dy * 2)) 3.0f else 0f
                val score = (minWing * 1.8f) +
                    (symmetry * 22.0f) +
                    (centerRatio * 20.0f) +
                    (outerShaftRatio * 24.0f) +
                    tipBonus -
                    (shoulderNoise * 3.5f) -
                    (outerNoise * 0.8f)

                if (score > bestScore) {
                    bestScore = score
                    bestDir = dir
                    bestHeadX = x
                    bestHeadY = y
                }
            }
        }

        // Relaxed fallback pass for tight-turning or short arrowheads
        if (bestScore == Float.NEGATIVE_INFINITY) {
            val relaxedOuterHalfW = max(3, (t * 1.35f).roundToInt())
            val bendDist = max(2, (t * 2.2f).roundToInt())
            for (i in 0 until count) {
                val pIdx = pixels[i]
                val y = pIdx / roiW
                val x = pIdx - y * roiW

                for (dIdx in 0 until dirs.size) {
                    val dir = dirs[dIdx]
                    val dx = dir.dx
                    val dy = dir.dy
                    val px = -dy
                    val py = dx

                    if (hasInk(x + dx, y + dy)) continue
                    if (hasInk(x + px * shoulderOffset, y + py * shoulderOffset)) continue
                    if (hasInk(x - px * shoulderOffset, y - py * shoulderOffset)) continue

                    var aheadInk = false
                    for (a in 1..aheadCheck) {
                        if (hasInk(x + dx * a, y + dy * a)) {
                            aheadInk = true
                            break
                        }
                    }
                    if (aheadInk) continue

                    var innerHits = 0
                    for (d in 1..innerShaftDist) {
                        if (hasInk(x - dx * d, y - dy * d)) innerHits++
                    }
                    if (innerHits < (innerShaftDist * 0.65f)) continue

                    var outerHits = 0
                    var outerTotal = 0
                    for (d in outerShaftStart..outerShaftEnd) {
                        var hit = false
                        for (lat in -relaxedOuterHalfW..relaxedOuterHalfW) {
                            if (hasInk(x - dx * d + px * lat, y - dy * d + py * lat)) {
                                hit = true
                                break
                            }
                        }
                        outerTotal++
                        if (hit) outerHits++
                    }

                    var bentShaftHits = 0
                    for (latSign in intArrayOf(-1, 1)) {
                        var sideHits = 0
                        for (side in 2..outerShaftEnd) {
                            if (hasInk(x - dx * bendDist + px * side * latSign, y - dy * bendDist + py * side * latSign) ||
                                hasInk(x - dx * (bendDist + 2) + px * side * latSign, y - dy * (bendDist + 2) + py * side * latSign)
                            ) {
                                sideHits++
                            }
                        }
                        if (sideHits > bentShaftHits) bentShaftHits = sideHits
                    }

                    val hasShaftSupport = outerHits.toFloat() / max(1, outerTotal) >= 0.35f ||
                        bentShaftHits >= max(3, t.roundToInt())
                    if (!hasShaftSupport) continue

                    var leftW = 0
                    var rightW = 0
                    for (d in barbMinDist..barbMaxDist) {
                        for (lat in wingInner..wingOuter) {
                            if (hasInk(x - dx * d - px * lat, y - dy * d - py * lat)) leftW++
                            if (hasInk(x - dx * d + px * lat, y - dy * d + py * lat)) rightW++
                        }
                    }
                    if (leftW == 0 || rightW == 0) continue
                    val sym = min(leftW, rightW).toFloat() / max(leftW, rightW).toFloat()
                    if (sym < 0.32f) continue

                    val score = min(leftW, rightW) * 1.5f + sym * 15f + innerHits
                    if (score > bestScore) {
                        bestScore = score
                        bestDir = dir
                        bestHeadX = x
                        bestHeadY = y
                    }
                }
            }
        }

        if (bestScore == Float.NEGATIVE_INFINITY) {
            return null
        }

        val (roiTapX, roiTapY) = findCenteredTapPoint(
            headX = bestHeadX,
            headY = bestHeadY,
            dir = bestDir,
            roiW = roiW,
            roiH = roiH,
            strokeWidth = strokeWidth,
            componentGrid = componentGrid,
            compId = compId,
            pixels = pixels
        )

        val confidence = (bestScore / 50f).coerceIn(0.25f, 1.0f)
        return DetectedArrow(
            id = arrowId,
            direction = bestDir,
            headX = roiLeft + bestHeadX,
            headY = roiTop + bestHeadY,
            tapX = roiLeft + roiTapX,
            tapY = roiTop + roiTapY,
            boundingBox = BoardRect(
                roiLeft + comp.minX,
                roiTop + comp.minY,
                roiLeft + comp.maxX + 1,
                roiTop + comp.maxY + 1
            ),
            pixelCount = count,
            componentId = compId,
            confidence = confidence
        )
    }

    private fun findCenteredTapPoint(
        headX: Int,
        headY: Int,
        dir: Direction,
        roiW: Int,
        roiH: Int,
        strokeWidth: Int,
        componentGrid: IntArray,
        compId: Int,
        pixels: IntArray
    ): Pair<Int, Int> {
        val px = -dir.dy
        val py = dir.dx
        val backDist = max(2, (strokeWidth * 1.8f).roundToInt())
        val maxLat = max(2, strokeWidth)

        for (d in backDist downTo 1) {
            val cx = (headX - dir.dx * d).coerceIn(0, roiW - 1)
            val cy = (headY - dir.dy * d).coerceIn(0, roiH - 1)
            if (componentGrid[cy * roiW + cx] == compId) {
                var neg = 0
                while (neg < maxLat) {
                    val nx = cx - px * (neg + 1)
                    val ny = cy - py * (neg + 1)
                    if (nx in 0 until roiW && ny in 0 until roiH && componentGrid[ny * roiW + nx] == compId) {
                        neg++
                    } else break
                }
                var pos = 0
                while (pos < maxLat) {
                    val nx = cx + px * (pos + 1)
                    val ny = cy + py * (pos + 1)
                    if (nx in 0 until roiW && ny in 0 until roiH && componentGrid[ny * roiW + nx] == compId) {
                        pos++
                    } else break
                }
                val shift = (pos - neg) / 2
                val tapX = (cx + px * shift).coerceIn(0, roiW - 1)
                val tapY = (cy + py * shift).coerceIn(0, roiH - 1)
                if (componentGrid[tapY * roiW + tapX] == compId) {
                    return tapX to tapY
                }
                return cx to cy
            }
        }

        // Fallback to median foreground pixel of component
        val midPixel = pixels[pixels.size / 2]
        val my = midPixel / roiW
        val mx = midPixel - my * roiW
        return mx to my
    }
}
