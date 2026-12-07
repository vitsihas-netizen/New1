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
    val redPixelCount: Int = 0,
    val componentPixelCounts: Map<Int, Int> = emptyMap()
)

class VisionProcessor {

    fun analyzeBitmap(
        bitmap: Bitmap,
        config: SolverConfig,
        excludedOverlayRect: BoardRect? = null
    ): VisionAnalysisResult {
        val fullW = bitmap.width
        val fullH = bitmap.height
        val fullPixels = IntArray(fullW * fullH)
        bitmap.getPixels(fullPixels, 0, fullW, 0, 0, fullW, fullH)
        return analyzeFullImagePixels(fullPixels, fullW, fullH, config, excludedOverlayRect)
    }

    fun detectPopupInBitmap(bitmap: Bitmap, excludedOverlayRect: BoardRect? = null): String? {
        val fullW = bitmap.width
        val fullH = bitmap.height
        if (fullW < 40 || fullH < 80) return null
        val bandTop = (fullH * 0.28f).roundToInt().coerceIn(0, fullH - 1)
        val bandBottom = (fullH * 0.80f).roundToInt().coerceIn(bandTop + 1, fullH)
        val bandH = bandBottom - bandTop
        val bandPixels = IntArray(fullW * bandH)
        bitmap.getPixels(bandPixels, 0, fullW, 0, bandTop, fullW, bandH)
        return detectModalPopupOrOverlay(
            fullPixels = bandPixels,
            fullW = fullW,
            fullH = fullH,
            excludedOverlayRect = excludedOverlayRect,
            pixelYOffset = bandTop
        )
    }

    /**
     * Fast (<2ms) red-stroke counter inside the active puzzle board rectangle, ignoring our control bar.
     * Used during live execution to detect immediately when an arrow fails and turns red.
     */
    fun countBoardRedPixels(
        bitmap: Bitmap,
        boardBounds: BoardRect,
        excludedOverlayRect: BoardRect? = null
    ): Int {
        val w = bitmap.width
        val h = bitmap.height
        val left = boardBounds.left.coerceIn(0, max(0, w - 1))
        val top = boardBounds.top.coerceIn(0, max(0, h - 1))
        val right = boardBounds.right.coerceIn(left + 1, w)
        val bottom = boardBounds.bottom.coerceIn(top + 1, h)
        val rw = right - left
        val rh = bottom - top
        if (rw <= 0 || rh <= 0) return 0

        val pixels = IntArray(rw * rh)
        bitmap.getPixels(pixels, 0, rw, left, top, rw, rh)

        var redCount = 0
        for (y in 0 until rh step 2) {
            val screenY = top + y
            val rowOff = y * rw
            for (x in 0 until rw step 2) {
                val screenX = left + x
                if (excludedOverlayRect != null &&
                    screenX in (excludedOverlayRect.left - 6)..(excludedOverlayRect.right + 6) &&
                    screenY in (excludedOverlayRect.top - 6)..(excludedOverlayRect.bottom + 6)
                ) {
                    continue
                }
                val c = pixels[rowOff + x]
                val r = (c shr 16) and 0xFF
                val g = (c shr 8) and 0xFF
                val b = c and 0xFF
                if (r > 135 && max(g, b) < 155 && (r - max(g, b)) > 40) {
                    redCount += 4
                }
            }
        }
        return redCount
    }

    /**
     * Checks if a detected modal dialog contains the large centered red heart characteristic
     * of the "Out of Lives!" modal so we always pause safely instead of waiting for next level.
     */
    fun hasCenterRedHeartInModal(
        bitmap: Bitmap,
        excludedOverlayRect: BoardRect? = null
    ): Boolean {
        val w = bitmap.width
        val h = bitmap.height
        if (w < 60 || h < 100) return false
        val xStart = (w * 0.36f).roundToInt()
        val xEnd = (w * 0.64f).roundToInt()
        val yStart = (h * 0.42f).roundToInt()
        val yEnd = (h * 0.62f).roundToInt()
        val rw = xEnd - xStart
        val rh = yEnd - yStart
        if (rw <= 0 || rh <= 0) return false

        val pixels = IntArray(rw * rh)
        bitmap.getPixels(pixels, 0, rw, xStart, yStart, rw, rh)
        var heartRedSamples = 0
        var totalSamples = 0
        for (y in 0 until rh step 3) {
            val sy = yStart + y
            val rowOff = y * rw
            for (x in 0 until rw step 3) {
                val sx = xStart + x
                if (excludedOverlayRect != null &&
                    sx in (excludedOverlayRect.left - 6)..(excludedOverlayRect.right + 6) &&
                    sy in (excludedOverlayRect.top - 6)..(excludedOverlayRect.bottom + 6)
                ) {
                    continue
                }
                totalSamples++
                val c = pixels[rowOff + x]
                val r = (c shr 16) and 0xFF
                val g = (c shr 8) and 0xFF
                val b = c and 0xFF
                if (r > 185 && g < 110 && b < 120 && (r - max(g, b)) > 75) {
                    heartRedSamples++
                }
            }
        }
        return totalSamples > 0 && heartRedSamples > (totalSamples * 0.10f)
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
     * for contiguous bands containing thin arrow strokes or grid dots while rejecting thick UI pills.
     */
    fun autoDetectBoardBox(fullPixels: IntArray, fullW: Int, fullH: Int): NormalizedBox {
        if (fullW < 40 || fullH < 80) {
            return NormalizedBox(0.02f, 0.16f, 0.98f, 0.83f)
        }

        val scanTop = (fullH * 0.115f).roundToInt().coerceIn(0, fullH - 2)
        val scanBottom = (fullH * 0.91f).roundToInt().coerceIn(scanTop + 1, fullH)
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

        val yStep = 3
        val xStep = 2
        val rowHits = ArrayList<Triple<Int, Int, Int>>() // (y, rowMinX, rowMaxX)
        val rowCleanBg = BooleanArray((scanBottom - scanTop) / yStep + 2)
        val thickCheckOffset = max(8, (fullH * 0.005f).roundToInt())

        fun isInkAt(x: Int, y: Int): Boolean {
            if (x !in 0 until fullW || y !in 0 until fullH) return false
            val c = fullPixels[y * fullW + x]
            val r = (c shr 16) and 0xFF
            val g = (c shr 8) and 0xFF
            val b = c and 0xFF
            val lum = (r * 77 + g * 150 + b * 29) shr 8
            val isRed = (r > 140 && max(g, b) < 145 && (r - max(g, b)) > 45)
            return if (bgIsLight) lum < 145 || isRed else lum > 130
        }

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

                val isRed = (r > 140 && max(g, b) < 145 && (r - max(g, b)) > 45)
                val isInk = if (bgIsLight) lum < 145 || isRed else lum > 130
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
                    if (currentInkRun in 1..12) {
                        thinStrokeRuns++
                    } else if (currentInkRun > 12) {
                        // A horizontal arrow shaft is wide horizontally but only ~4-8px tall,
                        // whereas a solid UI button/banner is tall vertically as well.
                        val midRunX = x - (currentInkRun * xStep) / 2
                        val isVerticallyThick = isInkAt(midRunX, y - thickCheckOffset) &&
                            isInkAt(midRunX, y + thickCheckOffset)
                        if (isVerticallyThick) {
                            thickSolidCount++
                        } else {
                            thinStrokeRuns++
                        }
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
            if (currentInkRun in 1..12) {
                thinStrokeRuns++
            } else if (currentInkRun > 12) {
                val midRunX = scanRight - (currentInkRun * xStep) / 2
                if (isInkAt(midRunX, y - thickCheckOffset) && isInkAt(midRunX, y + thickCheckOffset)) {
                    thickSolidCount++
                } else {
                    thinStrokeRuns++
                }
            }
            if (currentDotRun in 1..4) dotCount++

            val bgRatio = bgCount.toFloat() / max(1, sampledCols)
            if (rowIdx in rowCleanBg.indices) {
                rowCleanBg[rowIdx] = bgRatio >= 0.94f && thinStrokeRuns == 0 && thickSolidCount == 0
            }
            val isBoardRow = bgRatio >= 0.45f &&
                thickSolidCount == 0 &&
                saturatedNonRed < (sampledCols * 0.04f) &&
                (thinStrokeRuns >= 1 || dotCount >= 4)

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

        val padX = max(16, (fullW * 0.024f).roundToInt())
        val padY = max(18, (fullH * 0.022f).roundToInt())
        val finalLeft = ((minBoardX - padX).toFloat() / fullW).coerceIn(0.005f, 0.25f)
        val finalRight = ((maxBoardX + padX).toFloat() / fullW).coerceIn(0.75f, 0.995f)
        val finalTop = ((minBoardY - padY).toFloat() / fullH).coerceIn(0.11f, 0.45f)
        val finalBottom = ((maxBoardY + padY).toFloat() / fullH).coerceIn(finalTop + 0.18f, 0.92f)

        return NormalizedBox(finalLeft, finalTop, finalRight, finalBottom)
    }

    fun analyzeFullImagePixels(
        fullPixels: IntArray,
        fullW: Int,
        fullH: Int,
        config: SolverConfig,
        excludedOverlayRect: BoardRect? = null
    ): VisionAnalysisResult {
        val popupReason = detectModalPopupOrOverlay(fullPixels, fullW, fullH, excludedOverlayRect)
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
                left = config.boxLeft.coerceIn(0f, 0.85f),
                top = config.boxTop.coerceIn(0.04f, 0.85f),
                right = config.boxRight.coerceIn(config.boxLeft + 0.12f, 1f),
                bottom = config.boxBottom.coerceIn(config.boxTop + 0.12f, 0.98f)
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
     * Detects modal dialogs ("Out of Lives!", "Level Complete!", Ad prompts, system popups)
     * using screen-dimming, modal card contrast, and wide action button bands while optionally
     * skipping our own small floating overlay pill bounds.
     */
    fun detectModalPopupOrOverlay(
        fullPixels: IntArray,
        fullW: Int,
        fullH: Int,
        excludedOverlayRect: BoardRect? = null,
        pixelYOffset: Int = 0
    ): String? {
        if (fullW < 40 || fullH < 80) return null

        fun isExcluded(x: Int, y: Int): Boolean {
            val r = excludedOverlayRect ?: return false
            return x in (r.left - 6)..(r.right + 6) && y in (r.top - 6)..(r.bottom + 6)
        }

        fun rowOffsetForScreenY(y: Int): Int = (y - pixelYOffset) * fullW

        val yStart = (fullH * 0.30f).roundToInt()
        val yEnd = (fullH * 0.70f).roundToInt()
        var marginSamples = 0
        var dimmedGraySamples = 0
        var veryDarkMarginSamples = 0
        var pureBrightSamples = 0

        for (y in yStart until yEnd step 6) {
            val rowOff = rowOffsetForScreenY(y)
            if (rowOff < 0 || rowOff + fullW > fullPixels.size) continue
            for (x in (fullW * 0.01f).roundToInt()..(fullW * 0.035f).roundToInt() step 3) {
                if (isExcluded(x, y)) continue
                val c = fullPixels[rowOff + x]
                val lum = (((c shr 16) and 0xFF) * 77 + ((c shr 8) and 0xFF) * 150 + (c and 0xFF) * 29) shr 8
                marginSamples++
                if (lum in 45..215) dimmedGraySamples++
                if (lum < 35) veryDarkMarginSamples++
                if (lum >= 235) pureBrightSamples++
            }
            for (x in (fullW * 0.965f).roundToInt()..(fullW * 0.99f).roundToInt() step 3) {
                if (isExcluded(x, y)) continue
                val c = fullPixels[rowOff + x]
                val lum = (((c shr 16) and 0xFF) * 77 + ((c shr 8) and 0xFF) * 150 + (c and 0xFF) * 29) shr 8
                marginSamples++
                if (lum in 45..215) dimmedGraySamples++
                if (lum < 35) veryDarkMarginSamples++
                if (lum >= 235) pureBrightSamples++
            }
        }

        // Light modal dialog over dimmed game board (e.g., "Out of Lives!", "Level Complete!")
        if (marginSamples > 16 && dimmedGraySamples > marginSamples * 0.60f && pureBrightSamples < marginSamples * 0.18f) {
            var centerBright = 0
            var centerSamples = 0
            for (y in (fullH * 0.35f).roundToInt() until (fullH * 0.65f).roundToInt() step 10) {
                val rowOff = rowOffsetForScreenY(y)
                if (rowOff < 0 || rowOff + fullW > fullPixels.size) continue
                for (x in (fullW * 0.25f).roundToInt() until (fullW * 0.75f).roundToInt() step 10) {
                    if (isExcluded(x, y)) continue
                    val c = fullPixels[rowOff + x]
                    val lum = (((c shr 16) and 0xFF) * 77 + ((c shr 8) and 0xFF) * 150 + (c and 0xFF) * 29) shr 8
                    centerSamples++
                    if (lum >= 225) centerBright++
                }
            }
            if (centerSamples > 0 && centerBright > centerSamples * 0.28f) {
                return "Popup dialog detected — paused safely"
            }
        }

        // Wide vivid modal action buttons (blue "Get More Lives", green "Continue", orange "Retry")
        // Restricted to y in 35%..80% so bottom Ad tool icons (~83%..91%) never trigger false positives.
        var vividButtonRows = 0
        val btnScanXStart = (fullW * 0.15f).roundToInt()
        val btnScanXEnd = (fullW * 0.85f).roundToInt()
        for (y in (fullH * 0.35f).roundToInt() until (fullH * 0.80f).roundToInt() step 4) {
            val rowOff = rowOffsetForScreenY(y)
            if (rowOff < 0 || rowOff + fullW > fullPixels.size) continue
            var vividRowPx = 0
            var maxRun = 0
            var curRun = 0
            var gapBudget = 0
            var x = btnScanXStart
            while (x < btnScanXEnd) {
                if (isExcluded(x, y)) {
                    x += 2
                    continue
                }
                val c = fullPixels[rowOff + x]
                val r = (c shr 16) and 0xFF
                val g = (c shr 8) and 0xFF
                val b = c and 0xFF
                val isVividBtnColor = (b > 180 && r < 105) ||
                    (g > 170 && r < 100 && b < 150) ||
                    (r > 205 && g in 90..185 && b < 75)
                if (isVividBtnColor) {
                    vividRowPx += 2
                    curRun += 2
                    gapBudget = 4 // tolerate minor overlay text/dot occlusion inside the pill button
                    if (curRun > maxRun) maxRun = curRun
                } else if (gapBudget > 0) {
                    gapBudget -= 2
                    curRun += 2
                } else {
                    curRun = 0
                }
                x += 2
            }
            if (maxRun > fullW * 0.28f && vividRowPx > fullW * 0.24f) {
                vividButtonRows++
            }
        }
        if (vividButtonRows >= 4) {
            return "Popup button detected — paused safely"
        }

        // Dark modal dialog (e.g. Play Protect / dark ad modal with dark margins and elevated dark/pastel card)
        if (marginSamples > 16 && veryDarkMarginSamples > marginSamples * 0.70f) {
            var centerCardDark = 0
            var centerButtonLight = 0
            var centerSamples = 0
            for (y in (fullH * 0.28f).roundToInt() until (fullH * 0.72f).roundToInt() step 10) {
                val rowOff = rowOffsetForScreenY(y)
                if (rowOff < 0 || rowOff + fullW > fullPixels.size) continue
                for (x in (fullW * 0.20f).roundToInt() until (fullW * 0.80f).roundToInt() step 10) {
                    if (isExcluded(x, y)) continue
                    val c = fullPixels[rowOff + x]
                    val lum = (((c shr 16) and 0xFF) * 77 + ((c shr 8) and 0xFF) * 150 + (c and 0xFF) * 29) shr 8
                    centerSamples++
                    if (lum in 22..75) centerCardDark++
                    if (lum >= 175) centerButtonLight++
                }
            }
            if (centerSamples > 0 && centerCardDark > centerSamples * 0.35f && centerButtonLight > 3) {
                return "Popup overlay detected — paused safely"
            }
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
        var redPixelCount = 0
        for (i in 0 until totalPixels) {
            val c = pixels[i]
            val r = (c shr 16) and 0xFF
            val g = (c shr 8) and 0xFF
            val b = c and 0xFF
            val lum = (r * 77 + g * 150 + b * 29) shr 8
            luminances[i] = lum
            val redHit = (r > 135 && max(g, b) < 155 && (r - max(g, b)) > 40)
            isRedStroke[i] = redHit
            if (redHit) redPixelCount++
            histogram[lum]++
        }

        val bgIsLight = isLightBackground(histogram)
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

        val distMap = computeDistanceMap(binary, roiW, roiH)
        val strokeWidth = estimateStrokeWidthFromDistance(distMap, binary, roiW, roiH)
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

        val componentPixelCounts = HashMap<Int, Int>(validComponents.size * 2)
        for (comp in validComponents) {
            componentPixelCounts[comp.id] = comp.pixelIndices.size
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
                distMap = distMap,
                isRedStroke = isRedStroke,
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
            redPixelCount = redPixelCount,
            componentPixelCounts = componentPixelCounts
        )
    }

    private fun isLightBackground(histogram: IntArray): Boolean {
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
            otsu.coerceIn(75, 155)
        } else {
            otsu.coerceIn(90, 185)
        }
    }

    /**
     * Exact 2-pass Manhattan distance transform on foreground binary mask.
     * Gives distance (in px) from each foreground pixel to the nearest background pixel.
     */
    private fun computeDistanceMap(binary: BooleanArray, w: Int, h: Int): IntArray {
        val size = w * h
        val dist = IntArray(size)
        val inf = w + h + 1

        for (i in 0 until size) {
            dist[i] = if (binary[i]) inf else 0
        }

        // Forward pass
        for (y in 0 until h) {
            val rowOff = y * w
            for (x in 0 until w) {
                val idx = rowOff + x
                if (dist[idx] == 0) continue
                var d = dist[idx]
                if (x > 0 && dist[idx - 1] + 1 < d) d = dist[idx - 1] + 1
                if (y > 0 && dist[idx - w] + 1 < d) d = dist[idx - w] + 1
                dist[idx] = d
            }
        }

        // Backward pass
        for (y in h - 1 downTo 0) {
            val rowOff = y * w
            for (x in w - 1 downTo 0) {
                val idx = rowOff + x
                if (dist[idx] == 0) continue
                var d = dist[idx]
                if (x + 1 < w && dist[idx + 1] + 1 < d) d = dist[idx + 1] + 1
                if (y + 1 < h && dist[idx + w] + 1 < d) d = dist[idx + w] + 1
                dist[idx] = d
            }
        }

        return dist
    }

    private fun estimateStrokeWidthFromDistance(
        distMap: IntArray,
        binary: BooleanArray,
        w: Int,
        h: Int
    ): Int {
        // Sample shaft run-lengths AND distance ridge peaks for rock-solid stroke width
        val runCounts = IntArray(25)
        val stepY = max(1, h / 64)
        for (y in 0 until h step stepY) {
            var run = 0
            val rowOffset = y * w
            for (x in 0 until w) {
                if (binary[rowOffset + x]) {
                    run++
                } else {
                    if (run in 2..20) runCounts[run]++
                    run = 0
                }
            }
            if (run in 2..20) runCounts[run]++
        }

        val stepX = max(1, w / 64)
        for (x in 0 until w step stepX) {
            var run = 0
            for (y in 0 until h) {
                if (binary[y * w + x]) {
                    run++
                } else {
                    if (run in 2..20) runCounts[run]++
                    run = 0
                }
            }
            if (run in 2..20) runCounts[run]++
        }

        var bestRunLen = 4
        var bestRunCount = -1
        for (len in 2..18) {
            if (runCounts[len] > bestRunCount) {
                bestRunCount = runCounts[len]
                bestRunLen = len
            }
        }
        return bestRunLen.coerceIn(2, 16)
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
     * Strict geometric chevron arrowhead detector over the component's foreground pixels:
     * enforces Clear Ahead, Pointed Tip (never flat bar/corner), Continuous Center Shaft,
     * Symmetric Flaring Chevron Wings, and Behind-Wing Clearance (handles tight U-turns cleanly).
     */
    private fun detectArrowForComponent(
        comp: RawComponent,
        componentGrid: IntArray,
        distMap: IntArray,
        isRedStroke: BooleanArray,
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
        val barbMaxDist = max(4, (t * 3.1f).roundToInt())
        val wingInner = max(1, (t * 0.75f).roundToInt())
        val wingOuter = max(3, (t * 2.45f).roundToInt())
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

        // Relaxed fallback pass for tight-turning or short 1-cell arrowheads (still enforces pointed tip & symmetric wings)
        if (bestScore == Float.NEGATIVE_INFINITY) {
            val relaxedOuterHalfW = max(3, (t * 1.35f).roundToInt())
            val bendDist = max(2, (t * 2.2f).roundToInt())
            val shortShaftDist = max(4, (t * 2.2f).roundToInt())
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

                    // Local flat-bar rejection at tip level (within ~1.6*t, safely inside grid cell spacing)
                    var localFlatBar = false
                    for (lat in shoulderOffset..max(shoulderOffset + 1, (t * 1.65f).roundToInt())) {
                        if (hasInk(x + px * lat, y + py * lat) || hasInk(x - px * lat, y - py * lat)) {
                            localFlatBar = true
                            break
                        }
                    }
                    if (localFlatBar) continue

                    var aheadInk = false
                    for (a in 1..aheadCheck) {
                        if (hasInk(x + dx * a, y + dy * a)) {
                            aheadInk = true
                            break
                        }
                    }
                    if (aheadInk) continue

                    var innerHits = 0
                    for (d in 1..shortShaftDist) {
                        if (hasInk(x - dx * d, y - dy * d)) innerHits++
                    }
                    if (innerHits < (shortShaftDist * 0.68f)) continue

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
                    var leftNear = 0
                    var rightNear = 0
                    for (d in barbMinDist..barbMaxDist) {
                        for (lat in wingInner..wingOuter) {
                            if (hasInk(x - dx * d - px * lat, y - dy * d - py * lat)) {
                                leftW++
                                if (d <= nearMaxDist) leftNear++
                            }
                            if (hasInk(x - dx * d + px * lat, y - dy * d + py * lat)) {
                                rightW++
                                if (d <= nearMaxDist) rightNear++
                            }
                        }
                    }
                    if (leftNear == 0 || rightNear == 0 || leftW < 2 || rightW < 2) continue
                    val sym = min(leftW, rightW).toFloat() / max(leftW, rightW).toFloat()
                    if (sym < 0.44f) continue

                    val score = min(leftW, rightW) * 1.6f + sym * 18f + innerHits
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
            distMap = distMap,
            compId = compId,
            pixels = pixels
        )

        var compRedPixels = 0
        for (idx in pixels) {
            if (isRedStroke[idx]) compRedPixels++
        }
        val arrowIsRed = compRedPixels >= max(6, (count * 0.25f).roundToInt())

        val confidence = (bestScore / 55f).coerceIn(0.30f, 1.0f)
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
            confidence = confidence,
            isRed = arrowIsRed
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
        distMap: IntArray,
        compId: Int,
        pixels: IntArray
    ): Pair<Int, Int> {
        val px = -dir.dy
        val py = dir.dx
        val backDist = max(3, (strokeWidth * 2.1f).roundToInt())
        val maxLat = max(2, strokeWidth)

        var bestX = -1
        var bestY = -1
        var bestDist = -1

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
                val idx = tapY * roiW + tapX
                if (componentGrid[idx] == compId) {
                    val dm = distMap[idx]
                    if (dm > bestDist) {
                        bestDist = dm
                        bestX = tapX
                        bestY = tapY
                    }
                    if (d >= strokeWidth && dm >= max(1, strokeWidth / 2)) {
                        return tapX to tapY
                    }
                }
            }
        }

        if (bestX >= 0) return bestX to bestY

        // Fallback to component pixel with highest distance-to-background (dead-center on stroke)
        var maxDm = -1
        var fallbackIdx = pixels[pixels.size / 2]
        for (idx in pixels) {
            if (distMap[idx] > maxDm) {
                maxDm = distMap[idx]
                fallbackIdx = idx
            }
        }
        val my = fallbackIdx / roiW
        val mx = fallbackIdx - my * roiW
        return mx to my
    }
}
