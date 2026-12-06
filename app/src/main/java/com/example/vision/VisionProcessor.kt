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
    val popupReason: String? = null,
    val redHeartPixels: Int = 0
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
     * for rows containing thin dark/colored arrow strokes or grid dots on a light/dark board.
     */
    fun autoDetectBoardBox(fullPixels: IntArray, fullW: Int, fullH: Int): NormalizedBox {
        if (fullW < 40 || fullH < 80) {
            return NormalizedBox(0.02f, 0.16f, 0.98f, 0.83f)
        }

        // Safe outer window excluding top status bar (<12.5%) and bottom navigation (<90%)
        val scanTop = (fullH * 0.125f).roundToInt().coerceIn(0, fullH - 2)
        val scanBottom = (fullH * 0.90f).roundToInt().coerceIn(scanTop + 1, fullH)
        val scanLeft = (fullW * 0.01f).roundToInt().coerceIn(0, fullW - 2)
        val scanRight = (fullW * 0.99f).roundToInt().coerceIn(scanLeft + 1, fullW)

        // Determine board polarity using center band luminance
        var lightSamples = 0
        var totalSamples = 0
        for (y in scanTop until scanBottom step 8) {
            val rowOff = y * fullW
            for (x in scanLeft until scanRight step 8) {
                val c = fullPixels[rowOff + x]
                val lum = (((c shr 16) and 0xFF) * 77 + ((c shr 8) and 0xFF) * 150 + (c and 0xFF) * 29) shr 8
                if (lum >= 160) lightSamples++
                totalSamples++
            }
        }
        val bgIsLight = lightSamples >= totalSamples / 2

        val rowHits = ArrayList<Triple<Int, Int, Int>>() // (y, rowMinX, rowMaxX)
        val yStep = 4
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
            var rowWidth = 0

            for (x in scanLeft until scanRight) {
                rowWidth++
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
                    if (currentInkRun in 2..16) {
                        thinStrokeRuns++
                    } else if (currentInkRun > 30) {
                        thickSolidCount++
                    }
                    currentInkRun = 0
                }

                if (isDot) {
                    currentDotRun++
                    if (x < rowMinX) rowMinX = x
                    if (x > rowMaxX) rowMaxX = x
                } else {
                    if (currentDotRun in 1..6) {
                        dotCount++
                    }
                    currentDotRun = 0
                }
            }
            if (currentInkRun in 2..16) thinStrokeRuns++
            if (currentDotRun in 1..6) dotCount++

            val bgRatio = bgCount.toFloat() / max(1, rowWidth)
            if (rowIdx in rowCleanBg.indices) {
                rowCleanBg[rowIdx] = bgRatio >= 0.94f && thinStrokeRuns == 0 && thickSolidCount == 0
            }
            val isBoardRow = bgRatio >= 0.55f &&
                thickSolidCount <= 1 &&
                saturatedNonRed < (rowWidth * 0.03f) &&
                (thinStrokeRuns >= 1 || dotCount >= 5)

            if (isBoardRow && rowMaxX > rowMinX) {
                rowHits.add(Triple(y, rowMinX, rowMaxX))
            }
        }

        if (rowHits.isEmpty()) {
            return NormalizedBox(0.02f, 0.16f, 0.98f, 0.83f)
        }

        // Split bands only across clean blank background gaps >= 3.2% screen height (header/footer whitespace).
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
        val redHearts = countHeaderRedHeartPixels(fullPixels, fullW, fullH)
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
                popupReason = popupReason,
                redHeartPixels = redHearts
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
            config = config,
            redHeartPixels = redHearts
        )
    }

    /**
     * Detects modal dialogs ("Out of Lives!", "Level Complete!", Ad prompts) by checking:
     * 1) Dimmed outer backdrop margins around the center card (typical Android AlertDialog / overlay dim)
     * 2) Large solid colored pill/button blocks inside the play area (e.g. "Get More Lives")
     */
    private fun detectModalPopupOrOverlay(fullPixels: IntArray, fullW: Int, fullH: Int): String? {
        if (fullW < 40 || fullH < 80) return null

        // 1. Check outer margins (left 1%..3.5% and right 96.5%..99%) across middle 30%..70% of screen.
        // On a normal board (light OR dark), outer margins match the clean background (~250 light or ~20 dark).
        // When Android shows a modal popup, white background gets dimmed to mid-gray (~135..195).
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
                if (lum in 80..205) dimmedGraySamples++
                if (lum >= 235) pureBrightSamples++
            }
            for (x in (fullW * 0.965f).roundToInt()..(fullW * 0.99f).roundToInt() step 3) {
                val c = fullPixels[rowOff + x]
                val lum = (((c shr 16) and 0xFF) * 77 + ((c shr 8) and 0xFF) * 150 + (c and 0xFF) * 29) shr 8
                marginSamples++
                if (lum in 80..205) dimmedGraySamples++
                if (lum >= 235) pureBrightSamples++
            }
        }

        if (marginSamples > 20 && dimmedGraySamples > marginSamples * 0.70f && pureBrightSamples < marginSamples * 0.15f) {
            // Confirm there is a bright white card or large button in the center (distinguishes modal dialog from a gray-theme puzzle)
            var centerBright = 0
            var centerSamples = 0
            for (y in (fullH * 0.35f).roundToInt() until (fullH * 0.65f).roundToInt() step 10) {
                val rowOff = y * fullW
                for (x in (fullW * 0.25f).roundToInt() until (fullW * 0.75f).roundToInt() step 10) {
                    val c = fullPixels[rowOff + x]
                    val lum = (((c shr 16) and 0xFF) * 77 + ((c shr 8) and 0xFF) * 150 + (c and 0xFF) * 29) shr 8
                    centerSamples++
                    if (lum >= 235) centerBright++
                }
            }
            if (centerSamples > 0 && centerBright > centerSamples * 0.35f) {
                return "Popup dialog detected — paused safely"
            }
        }

        // 2. Check for large solid vivid UI buttons (e.g. blue "Get More Lives" / green "Continue") inside play area
        var vividButtonRows = 0
        for (y in (fullH * 0.35f).roundToInt() until (fullH * 0.80f).roundToInt() step 4) {
            val rowOff = y * fullW
            var maxRun = 0
            var curRun = 0
            for (x in (fullW * 0.15f).roundToInt() until (fullW * 0.85f).roundToInt()) {
                val c = fullPixels[rowOff + x]
                val r = (c shr 16) and 0xFF
                val g = (c shr 8) and 0xFF
                val b = c and 0xFF
                val isVividBlueOrGreen = (b > 200 && r < 90) || (g > 185 && r < 90 && b < 140)
                if (isVividBlueOrGreen) {
                    curRun++
                    if (curRun > maxRun) maxRun = curRun
                } else {
                    curRun = 0
                }
            }
            if (maxRun > fullW * 0.35f) {
                vividButtonRows++
            }
        }
        if (vividButtonRows >= 6) {
            return "Dialog button detected — paused safely"
        }

        return null
    }

    private fun countHeaderRedHeartPixels(fullPixels: IntArray, fullW: Int, fullH: Int): Int {
        if (fullW < 40 || fullH < 80) return 0
        val yStart = (fullH * 0.08f).roundToInt()
        val yEnd = (fullH * 0.155f).roundToInt()
        val xStart = (fullW * 0.32f).roundToInt()
        val xEnd = (fullW * 0.68f).roundToInt()
        var redCount = 0
        for (y in yStart until yEnd step 2) {
            val rowOff = y * fullW
            for (x in xStart until xEnd step 2) {
                val c = fullPixels[rowOff + x]
                val r = (c shr 16) and 0xFF
                val g = (c shr 8) and 0xFF
                val b = c and 0xFF
                if (r > 195 && g < 95 && b < 95) {
                    redCount++
                }
            }
        }
        return redCount
    }

    fun analyzeRoiPixels(
        pixels: IntArray,
        roiW: Int,
        roiH: Int,
        roiLeft: Int,
        roiTop: Int,
        config: SolverConfig,
        redHeartPixels: Int = 0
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

        // Compute overall board bounds from valid components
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
            popupReason = null,
            redHeartPixels = redHeartPixels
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

    private data class RawComponent(
        val id: Int,
        val minX: Int,
        val minY: Int,
        val maxX: Int,
        val maxY: Int,
        val pixelCount: Int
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
                            pixelCount = tail
                        )
                    )
                }
            }
        }
        return result
    }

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
        val pad = max(8, strokeWidth * 4)
        val cw = comp.maxX - comp.minX + 1
        val ch = comp.maxY - comp.minY + 1
        val pw = cw + pad * 2
        val ph = ch + pad * 2
        val patch = BooleanArray(pw * ph)

        var sumX = 0L
        var sumY = 0L
        var count = 0

        for (y in comp.minY..comp.maxY) {
            val srcRow = y * roiW
            val dstRow = (y - comp.minY + pad) * pw
            for (x in comp.minX..comp.maxX) {
                if (componentGrid[srcRow + x] == comp.id) {
                    patch[dstRow + (x - comp.minX + pad)] = true
                    sumX += x
                    sumY += y
                    count++
                }
            }
        }

        if (count == 0) return null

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

        var bestScore = Float.NEGATIVE_INFINITY
        var bestDir = Direction.UP
        var bestPatchX = pad + cw / 2
        var bestPatchY = pad + ch / 2

        for (dir in Direction.entries) {
            val dx = dir.dx
            val dy = dir.dy
            val px = -dy
            val py = dx

            for (y in pad until pad + ch) {
                val rowOff = y * pw
                for (x in pad until pad + cw) {
                    if (!patch[rowOff + x]) continue
                    if (patch[(y + dy) * pw + (x + dx)]) continue
                    if (patch[(y + py * shoulderOffset) * pw + (x + px * shoulderOffset)]) continue
                    if (patch[(y - py * shoulderOffset) * pw + (x - px * shoulderOffset)]) continue

                    var aheadInk = 0
                    for (a in 1..aheadCheck) {
                        for (lat in -1..1) {
                            val ax = x + dx * a + px * lat
                            val ay = y + dy * a + py * lat
                            if (patch[ay * pw + ax]) aheadInk++
                        }
                    }
                    if (aheadInk > 0) continue

                    var shaftHits = 0
                    var exactCenterHits = 0
                    for (d in 1..innerShaftDist) {
                        if (patch[(y - dy * d) * pw + (x - dx * d)]) exactCenterHits++
                        var rowHit = false
                        for (lat in -shaftHalfW..shaftHalfW) {
                            val sx = x - dx * d + px * lat
                            val sy = y - dy * d + py * lat
                            if (patch[sy * pw + sx]) {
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
                            val sx = x - dx * d + px * lat
                            val sy = y - dy * d + py * lat
                            if (patch[sy * pw + sx]) {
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
                    val nearMaxDist = max(3, (t * 2.0f).roundToInt())
                    val outerClearStart = wingOuter + 1
                    val outerClearEnd = wingOuter + max(2, t.roundToInt())

                    for (d in barbMinDist..barbMaxDist) {
                        for (lat in wingInner..wingOuter) {
                            val lx = x - dx * d - px * lat
                            val ly = y - dy * d - py * lat
                            if (patch[ly * pw + lx]) {
                                leftWing++
                                if (d <= nearMaxDist) leftNear++
                            }

                            val rx = x - dx * d + px * lat
                            val ry = y - dy * d + py * lat
                            if (patch[ry * pw + rx]) {
                                rightWing++
                                if (d <= nearMaxDist) rightNear++
                            }
                        }
                        for (lat in outerClearStart..outerClearEnd) {
                            val lx = x - dx * d - px * lat
                            val ly = y - dy * d - py * lat
                            if (patch[ly * pw + lx]) outerNoise++

                            val rx = x - dx * d + px * lat
                            val ry = y - dy * d + py * lat
                            if (patch[ry * pw + rx]) outerNoise++
                        }
                    }

                    if (leftNear == 0 || rightNear == 0) continue
                    val minWing = min(leftWing, rightWing).toFloat()
                    val maxWing = max(leftWing, rightWing).toFloat()
                    val symmetry = minWing / maxWing
                    if (symmetry < 0.45f) continue

                    var shoulderNoise = 0
                    for (lat in max(2, (t * 0.7f).roundToInt())..wingOuter) {
                        if (patch[(y + py * lat) * pw + (x + px * lat)]) shoulderNoise++
                        if (patch[(y - py * lat) * pw + (x - px * lat)]) shoulderNoise++
                    }

                    val tipAhead2Empty = !patch[(y + dy * 2) * pw + (x + dx * 2)]
                    val tipBonus = if (tipAhead2Empty) 3.0f else 0f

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
                        bestPatchX = x
                        bestPatchY = y
                    }
                }
            }
        }

        if (bestScore == Float.NEGATIVE_INFINITY) {
            val relaxedOuterHalfW = max(3, (t * 1.35f).roundToInt())
            for (dir in Direction.entries) {
                val dx = dir.dx
                val dy = dir.dy
                val px = -dy
                val py = dx
                for (y in pad until pad + ch) {
                    val rowOff = y * pw
                    for (x in pad until pad + cw) {
                        if (!patch[rowOff + x]) continue
                        if (patch[(y + dy) * pw + (x + dx)]) continue
                        if (patch[(y + py * shoulderOffset) * pw + (x + px * shoulderOffset)]) continue
                        if (patch[(y - py * shoulderOffset) * pw + (x - px * shoulderOffset)]) continue

                        var aheadInk = 0
                        for (a in 1..aheadCheck) {
                            if (patch[(y + dy * a) * pw + (x + dx * a)]) aheadInk++
                        }
                        if (aheadInk > 0) continue

                        var innerHits = 0
                        for (d in 1..innerShaftDist) {
                            if (patch[(y - dy * d) * pw + (x - dx * d)]) innerHits++
                        }
                        if (innerHits < (innerShaftDist * 0.65f)) continue

                        var outerHits = 0
                        var outerTotal = 0
                        for (d in outerShaftStart..outerShaftEnd) {
                            var hit = false
                            for (lat in -relaxedOuterHalfW..relaxedOuterHalfW) {
                                if (patch[(y - dy * d + py * lat) * pw + (x - dx * d + px * lat)]) {
                                    hit = true
                                    break
                                }
                            }
                            outerTotal++
                            if (hit) outerHits++
                        }
                        // Also allow a 90-degree bend immediately behind a short arrowhead tip
                        var bentShaftHits = 0
                        val bendDist = max(2, (t * 2.2f).roundToInt())
                        for (latSign in intArrayOf(-1, 1)) {
                            var sideHits = 0
                            for (side in 2..outerShaftEnd) {
                                if (patch[(y - dy * bendDist + py * side * latSign) * pw + (x - dx * bendDist + px * side * latSign)] ||
                                    patch[(y - dy * (bendDist + 2) + py * side * latSign) * pw + (x - dx * (bendDist + 2) + px * side * latSign)]
                                ) {
                                    sideHits++
                                }
                            }
                            if (sideHits > bentShaftHits) bentShaftHits = sideHits
                        }
                        val hasShaftSupport = outerHits.toFloat() / max(1, outerTotal) >= 0.35f || bentShaftHits >= max(3, t.roundToInt())
                        if (!hasShaftSupport) continue

                        var leftW = 0
                        var rightW = 0
                        for (d in barbMinDist..barbMaxDist) {
                            for (lat in wingInner..wingOuter) {
                                if (patch[(y - dy * d - py * lat) * pw + (x - dx * d - px * lat)]) leftW++
                                if (patch[(y - dy * d + py * lat) * pw + (x - dx * d + px * lat)]) rightW++
                            }
                        }
                        if (leftW == 0 || rightW == 0) continue
                        val sym = min(leftW, rightW).toFloat() / max(leftW, rightW).toFloat()
                        if (sym < 0.32f) continue

                        val score = min(leftW, rightW) * 1.5f + sym * 15f + innerHits
                        if (score > bestScore) {
                            bestScore = score
                            bestDir = dir
                            bestPatchX = x
                            bestPatchY = y
                        }
                    }
                }
            }
        }

        if (bestScore == Float.NEGATIVE_INFINITY) {
            return null
        }

        val roiHeadX = (bestPatchX - pad + comp.minX).coerceIn(0, roiW - 1)
        val roiHeadY = (bestPatchY - pad + comp.minY).coerceIn(0, roiH - 1)

        val (roiTapX, roiTapY) = findTapPointOnComponent(
            patch = patch,
            pw = pw,
            ph = ph,
            headPatchX = bestPatchX,
            headPatchY = bestPatchY,
            dir = bestDir,
            pad = pad,
            minX = comp.minX,
            minY = comp.minY,
            roiW = roiW,
            roiH = roiH,
            strokeWidth = strokeWidth,
            fallbackX = (sumX / count).toInt(),
            fallbackY = (sumY / count).toInt(),
            componentGrid = componentGrid,
            compId = comp.id
        )

        val confidence = (bestScore / 50f).coerceIn(0.25f, 1.0f)

        return DetectedArrow(
            id = arrowId,
            direction = bestDir,
            headX = roiLeft + roiHeadX,
            headY = roiTop + roiHeadY,
            tapX = roiLeft + roiTapX,
            tapY = roiTop + roiTapY,
            boundingBox = BoardRect(
                roiLeft + comp.minX,
                roiTop + comp.minY,
                roiLeft + comp.maxX + 1,
                roiTop + comp.maxY + 1
            ),
            pixelCount = count,
            componentId = comp.id,
            confidence = confidence
        )
    }

    private fun findTapPointOnComponent(
        patch: BooleanArray,
        pw: Int,
        ph: Int,
        headPatchX: Int,
        headPatchY: Int,
        dir: Direction,
        pad: Int,
        minX: Int,
        minY: Int,
        roiW: Int,
        roiH: Int,
        strokeWidth: Int,
        fallbackX: Int,
        fallbackY: Int,
        componentGrid: IntArray,
        compId: Int
    ): Pair<Int, Int> {
        val backDist = max(2, (strokeWidth * 1.8f).roundToInt())
        for (d in backDist downTo 1) {
            val px = headPatchX - dir.dx * d
            val py = headPatchY - dir.dy * d
            if (px in 0 until pw && py in 0 until ph && patch[py * pw + px]) {
                val rx = (px - pad + minX).coerceIn(0, roiW - 1)
                val ry = (py - pad + minY).coerceIn(0, roiH - 1)
                if (componentGrid[ry * roiW + rx] == compId) {
                    return rx to ry
                }
            }
        }
        if (fallbackX in 0 until roiW && fallbackY in 0 until roiH &&
            componentGrid[fallbackY * roiW + fallbackX] == compId
        ) {
            return fallbackX to fallbackY
        }
        val hx = (headPatchX - pad + minX).coerceIn(0, roiW - 1)
        val hy = (headPatchY - pad + minY).coerceIn(0, roiH - 1)
        return hx to hy
    }
}
