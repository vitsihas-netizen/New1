package com.example.vision

import android.graphics.Bitmap
import com.example.model.BoardRect
import com.example.model.DetectedArrow
import com.example.model.Direction
import com.example.model.SolverConfig
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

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
    val visionTimeMs: Long
)

class VisionProcessor {

    fun analyzeBitmap(bitmap: Bitmap, config: SolverConfig): VisionAnalysisResult {
        val fullW = bitmap.width
        val fullH = bitmap.height

        val roiLeft = (fullW * config.sideCropPercent).roundToInt().coerceIn(0, max(0, fullW - 2))
        val roiRight = (fullW * (1f - config.sideCropPercent)).roundToInt().coerceIn(roiLeft + 1, fullW)
        val roiTop = (fullH * config.topCropPercent).roundToInt().coerceIn(0, max(0, fullH - 2))
        val roiBottom = (fullH * config.bottomCropPercent).roundToInt().coerceIn(roiTop + 1, fullH)

        val roiW = roiRight - roiLeft
        val roiH = roiBottom - roiTop
        val pixels = IntArray(roiW * roiH)
        bitmap.getPixels(pixels, 0, roiW, roiLeft, roiTop, roiW, roiH)

        return analyzeRoiPixels(
            pixels = pixels,
            roiW = roiW,
            roiH = roiH,
            roiLeft = roiLeft,
            roiTop = roiTop,
            config = config
        )
    }

    fun analyzeFullImagePixels(
        fullPixels: IntArray,
        fullW: Int,
        fullH: Int,
        config: SolverConfig
    ): VisionAnalysisResult {
        val roiLeft = (fullW * config.sideCropPercent).roundToInt().coerceIn(0, max(0, fullW - 2))
        val roiRight = (fullW * (1f - config.sideCropPercent)).roundToInt().coerceIn(roiLeft + 1, fullW)
        val roiTop = (fullH * config.topCropPercent).roundToInt().coerceIn(0, max(0, fullH - 2))
        val roiBottom = (fullH * config.bottomCropPercent).roundToInt().coerceIn(roiTop + 1, fullH)

        val roiW = roiRight - roiLeft
        val roiH = roiBottom - roiTop
        val roiPixels = IntArray(roiW * roiH)
        for (y in 0 until roiH) {
            System.arraycopy(fullPixels, (roiTop + y) * fullW + roiLeft, roiPixels, y * roiW, roiW)
        }
        return analyzeRoiPixels(roiPixels, roiW, roiH, roiLeft, roiTop, config)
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
        val minChannels = IntArray(totalPixels)
        val histogram = IntArray(256)
        for (i in 0 until totalPixels) {
            val c = pixels[i]
            val r = (c shr 16) and 0xFF
            val g = (c shr 8) and 0xFF
            val b = c and 0xFF
            val lum = (r * 77 + g * 150 + b * 29) shr 8
            luminances[i] = lum
            minChannels[i] = min(r, min(g, b))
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
            // min(R,G,B) keeps colored/red arrows solid while ignoring light gray grid dots (~220+)
            val minChannelThresh = max(threshold, 155)
            for (i in 0 until totalPixels) {
                binary[i] = minChannels[i] < minChannelThresh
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
            // Filter out border frames spanning nearly the entire ROI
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
            visionTimeMs = elapsedMs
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
            // Bias slightly below light gray dots (~220+) so grid dots stay background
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

                    // Check ahead clearance in front of tip
                    var aheadInk = 0
                    for (a in 1..aheadCheck) {
                        for (lat in -1..1) {
                            val ax = x + dx * a + px * lat
                            val ay = y + dy * a + py * lat
                            if (patch[ay * pw + ax]) aheadInk++
                        }
                    }
                    if (aheadInk > 0) continue

                    // Inner centerline inside arrowhead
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

                    // Outer shaft continuation past the arrowhead base (rejects triangle side vertices!)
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

                    // Evaluate left & right barbs behind the tip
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

        // Relaxed fallback pass for short or tight-turning arrows right behind the arrowhead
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
                        if (outerHits.toFloat() / max(1, outerTotal) < 0.35f) continue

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

        // Convert patch coordinates back to full-screen coordinates
        val roiHeadX = (bestPatchX - pad + comp.minX).coerceIn(0, roiW - 1)
        val roiHeadY = (bestPatchY - pad + comp.minY).coerceIn(0, roiH - 1)

        // Find a safe tap pixel directly on the arrow shaft behind the arrowhead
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

        val confidence = if (bestScore > 0f) {
            (bestScore / 50f).coerceIn(0.25f, 1.0f)
        } else {
            0.1f
        }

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
        // Fallback: closest pixel to centroid belonging to compId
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
