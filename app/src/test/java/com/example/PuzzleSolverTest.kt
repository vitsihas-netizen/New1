package com.example

import com.example.model.Direction
import com.example.model.SolverConfig
import com.example.solver.PuzzleSolverEngine
import com.example.vision.VisionProcessor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.awt.BasicStroke
import java.awt.Color
import java.awt.Graphics2D
import java.awt.RenderingHints
import java.awt.geom.Path2D
import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO

class PuzzleSolverTest {

    private val visionProcessor = VisionProcessor()
    private val solverEngine = PuzzleSolverEngine()

    @Test
    fun `detects all directions and solves blocked dependency chain cleanly`() {
        val img = BufferedImage(1080, 1920, BufferedImage.TYPE_INT_ARGB)
        val g = img.createGraphics()
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
        g.color = Color.WHITE
        g.fillRect(0, 0, 1080, 1920)
        g.color = Color(12, 24, 56)
        g.stroke = BasicStroke(6f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)

        // Arrow 1 (TOP-RIGHT): points RIGHT (unblocked)
        drawArrow(g, listOf(680f to 600f, 860f to 600f), Direction.RIGHT, 22f)
        // Arrow 2 (LEFT-TOP): points RIGHT directly into Arrow 1 -> blocked by Arrow 1
        drawArrow(g, listOf(280f to 740f, 280f to 600f, 460f to 600f), Direction.RIGHT, 22f)
        // Arrow 3 (BOTTOM-LEFT): points UP directly into Arrow 2 -> blocked by Arrow 2
        drawArrow(g, listOf(280f to 1080f, 280f to 860f), Direction.UP, 22f)
        // Arrow 4 (BOTTOM-RIGHT): points LEFT directly into Arrow 3 -> blocked by Arrow 3
        drawArrow(g, listOf(640f to 1040f, 420f to 1040f), Direction.LEFT, 22f)
        g.dispose()

        val pixels = img.getRGB(0, 0, img.width, img.height, null, 0, img.width)
        val config = SolverConfig(boxTop = 0.15f, boxBottom = 0.85f, autoResizeBox = false)
        val analysis = visionProcessor.analyzeFullImagePixels(pixels, img.width, img.height, config)
        val plan = solverEngine.buildSolvePlan(analysis)

        assertEquals(4, plan.arrows.size)
        assertEquals(0, plan.unresolvedCount)
        assertEquals(4, plan.orderedSteps.size)
        assertTrue(plan.orderedSteps[0].arrow.headX > 800)
        assertEquals(Direction.RIGHT, plan.orderedSteps[0].arrow.direction)
        assertEquals(Direction.LEFT, plan.orderedSteps[3].arrow.direction)
    }

    @Test
    fun `analyzes and solves real Level 69 screenshot with auto-resize and zero cycle breaks`() {
        val candidates = listOf(
            File("public/assets/aistudio/Screenshot_20261206-190635_045916e3.png"),
            File("../public/assets/aistudio/Screenshot_20261206-190635_045916e3.png")
        )
        val file = candidates.firstOrNull { it.exists() } ?: return
        val img = ImageIO.read(file)
        requireNotNull(img) { "Failed to decode Level 69 screenshot" }

        val pixels = img.getRGB(0, 0, img.width, img.height, null, 0, img.width)
        val config = SolverConfig(autoResizeBox = true)
        val analysis = visionProcessor.analyzeFullImagePixels(pixels, img.width, img.height, config)
        val plan = solverEngine.buildSolvePlan(analysis)

        assertEquals(null, plan.popupReason)
        assertEquals(179, plan.arrows.size)
        assertEquals(0, plan.unresolvedCount)
        assertEquals(179, plan.orderedSteps.size)
        assertTrue("Processing exceeded 1200ms: ${plan.processingTimeMs}ms", plan.processingTimeMs <= 1200L)
    }

    @Test
    fun `detects red damaged arrows and dark arrows while ignoring light grid dots`() {
        val img = BufferedImage(1080, 1920, BufferedImage.TYPE_INT_ARGB)
        val g = img.createGraphics()
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
        g.color = Color.WHITE
        g.fillRect(0, 0, 1080, 1920)

        // Draw faint grid dots (~220) across the board
        g.color = Color(220, 226, 236)
        for (y in 450..1400 step 40) {
            for (x in 100..980 step 40) {
                g.fillOval(x - 2, y - 2, 4, 4)
            }
        }

        g.stroke = BasicStroke(6f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
        // Red damaged arrow pointing RIGHT (unblocked)
        g.color = Color(239, 68, 68)
        drawArrow(g, listOf(640f to 680f, 840f to 680f), Direction.RIGHT, 22f)

        // Dark navy arrow pointing RIGHT (blocked by the red arrow)
        g.color = Color(12, 24, 56)
        drawArrow(g, listOf(300f to 800f, 300f to 680f, 480f to 680f), Direction.RIGHT, 22f)
        g.dispose()

        val pixels = img.getRGB(0, 0, img.width, img.height, null, 0, img.width)
        val config = SolverConfig(autoResizeBox = true)
        val analysis = visionProcessor.analyzeFullImagePixels(pixels, img.width, img.height, config)
        val plan = solverEngine.buildSolvePlan(analysis)

        assertEquals(2, plan.arrows.size)
        assertEquals(0, plan.unresolvedCount)
        assertEquals(0, plan.orderedSteps[0].layer)
        assertEquals(1, plan.orderedSteps[1].layer)
        assertTrue(plan.orderedSteps[0].arrow.headX > 780)
    }

    @Test
    fun `auto-resizes Level 70 tall Expert board cleanly without false popup`() {
        val l70 = File("../public/assets/aistudio/Screenshot_20261207-013655_5eb3deee.png")
            .takeIf { it.exists() } ?: File("public/assets/aistudio/Screenshot_20261207-013655_5eb3deee.png")
        if (!l70.exists()) return
        val img = ImageIO.read(l70)
        val pixels = img.getRGB(0, 0, img.width, img.height, null, 0, img.width)
        val config = SolverConfig(autoResizeBox = true)
        val analysis = visionProcessor.analyzeFullImagePixels(pixels, img.width, img.height, config)
        val plan = solverEngine.buildSolvePlan(analysis)

        println("L70_AUTO: roi=(${plan.roiLeft},${plan.roiTop},${plan.roiWidth}x${plan.roiHeight}) arrows=${plan.arrows.size} unresolved=${plan.unresolvedCount} time=${plan.processingTimeMs}ms")
        plan.orderedSteps.filter { it.isFallbackCycleBreak }.forEach {
            println("L70_UNRESOLVED: step=${it.stepIndex} dir=${it.arrow.direction} head=(${it.arrow.headX},${it.arrow.headY}) blockers=${it.blockerCountAtTime}")
        }
        assertEquals(null, plan.popupReason)
        assertTrue("Expected >= 110 arrows on Level 70, got ${plan.arrows.size}", plan.arrows.size >= 110)
        assertTrue("Expected <= 2 safely paused unresolved arrows (pill-occluded screenshot), got ${plan.unresolvedCount}", plan.unresolvedCount <= 2)
    }

    @Test
    fun `stops immediately on all Out of Lives popup screenshots including overlay dots`() {
        val popupPaths = listOf(
            "public/assets/aistudio/Screenshot_20261207-013924_ad7766b5.png",
            "public/assets/aistudio/Screenshot_20261207-021628_08a53ba7.png",
            "public/assets/aistudio/Screenshot_20261207-023931_9ec28060.png"
        )
        for (relPath in popupPaths) {
            val popupFile = File("../$relPath").takeIf { it.exists() } ?: File(relPath)
            if (!popupFile.exists()) continue
            val img = ImageIO.read(popupFile)
            val pixels = img.getRGB(0, 0, img.width, img.height, null, 0, img.width)
            val config = SolverConfig(autoResizeBox = true)
            val analysis = visionProcessor.analyzeFullImagePixels(pixels, img.width, img.height, config)
            val plan = solverEngine.buildSolvePlan(analysis)

            println("POPUP_DIAG($relPath): reason=${plan.popupReason}, steps=${plan.orderedSteps.size}")
            assertTrue("Expected popupReason to trigger on $relPath", plan.popupReason != null)
            assertEquals(0, plan.orderedSteps.size)
        }
    }

    @Test
    fun `detects tight U-turns and short arrows near bottom edge without false corners`() {
        val img = BufferedImage(1080, 1920, BufferedImage.TYPE_INT_ARGB)
        val g = img.createGraphics()
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
        g.color = Color.WHITE
        g.fillRect(0, 0, 1080, 1920)
        g.color = Color(12, 24, 56)
        g.stroke = BasicStroke(6f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)

        // Tight U-turn pointing DOWN near bottom
        drawArrow(g, listOf(220f to 1460f, 220f to 1320f, 300f to 1320f, 300f to 1460f), Direction.DOWN, 18f)
        // Very short 1-cell arrow pointing RIGHT near bottom
        drawArrow(g, listOf(640f to 1500f, 700f to 1500f), Direction.RIGHT, 18f)
        // Arrow pointing LEFT with U-hook
        drawArrow(g, listOf(560f to 620f, 560f to 520f, 440f to 520f), Direction.LEFT, 18f)
        g.dispose()

        val pixels = img.getRGB(0, 0, img.width, img.height, null, 0, img.width)
        val config = SolverConfig(autoResizeBox = true)
        val analysis = visionProcessor.analyzeFullImagePixels(pixels, img.width, img.height, config)
        val plan = solverEngine.buildSolvePlan(analysis)

        assertEquals(null, plan.popupReason)
        assertEquals(3, plan.arrows.size)
        assertEquals(0, plan.unresolvedCount)
    }

    private fun drawArrow(
        g: Graphics2D,
        pts: List<Pair<Float, Float>>,
        dir: Direction,
        barb: Float
    ) {
        val path = Path2D.Float()
        path.moveTo(pts[0].first.toDouble(), pts[0].second.toDouble())
        for (i in 1 until pts.size) {
            path.lineTo(pts[i].first.toDouble(), pts[i].second.toDouble())
        }
        g.draw(path)

        val tipX = pts.last().first
        val tipY = pts.last().second
        val dx = dir.dx.toFloat()
        val dy = dir.dy.toFloat()
        val px = -dy
        val py = dx
        val head = Path2D.Float().apply {
            moveTo((tipX - dx * barb + px * barb * 0.8f).toDouble(), (tipY - dy * barb + py * barb * 0.8f).toDouble())
            lineTo(tipX.toDouble(), tipY.toDouble())
            lineTo((tipX - dx * barb - px * barb * 0.8f).toDouble(), (tipY - dy * barb - py * barb * 0.8f).toDouble())
        }
        g.draw(head)
    }

    @Test
    fun `detects coral red failed arrows, tags isRed, and solves mixed red and black board`() {
        val img = BufferedImage(1080, 1920, BufferedImage.TYPE_INT_ARGB)
        val g = img.createGraphics()
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
        g.color = Color.WHITE
        g.fillRect(0, 0, 1080, 1920)

        g.stroke = BasicStroke(8f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
        // Coral-red failed arrow pointing RIGHT (unblocked)
        g.color = Color(245, 78, 62)
        drawArrow(g, listOf(580f to 680f, 800f to 680f), Direction.RIGHT, 22f)

        // Dark arrow pointing RIGHT blocked by the red arrow
        g.color = Color(12, 24, 56)
        drawArrow(g, listOf(280f to 820f, 280f to 680f, 440f to 680f), Direction.RIGHT, 22f)

        // Tiny stray speck (smaller than an arrow) in front of a third arrow -> must not cause deadlock
        g.fillRect(720, 1056, 7, 7)
        drawArrow(g, listOf(380f to 1060f, 560f to 1060f), Direction.RIGHT, 22f)
        g.dispose()

        val pixels = img.getRGB(0, 0, img.width, img.height, null, 0, img.width)
        val config = SolverConfig(autoResizeBox = true)
        val analysis = visionProcessor.analyzeFullImagePixels(pixels, img.width, img.height, config)
        val plan = solverEngine.buildSolvePlan(analysis)

        assertEquals(null, plan.popupReason)
        assertEquals(3, plan.arrows.size)
        assertEquals(0, plan.unresolvedCount)
        assertTrue("Expected redPixelCount > 0", plan.redPixelCount > 200)
        assertEquals(1, plan.arrows.count { it.isRed })
        assertEquals(2, plan.arrows.count { !it.isRed })
    }

    @Test
    fun `arrow preview defaults to enabled and stays hidden once toggled off`() {
        val defaultCfg = SolverConfig()
        assertTrue(defaultCfg.showArrowPreview)
        assertFalse(defaultCfg.showDebugOverlay)

        com.example.service.SolverController.updateConfig(defaultCfg)
        assertTrue(com.example.service.SolverController.previewPlanVisible.value)

        com.example.service.SolverController.togglePreviewPlanVisible()
        assertFalse(com.example.service.SolverController.previewPlanVisible.value)
        assertFalse(com.example.service.SolverController.config.value.showArrowPreview)

        // Simulating stopSolving or re-updating box bounds must keep arrows hidden
        com.example.service.SolverController.updateManualBox(0.05f, 0.18f, 0.95f, 0.80f)
        com.example.service.SolverController.stopSolving()
        assertFalse(com.example.service.SolverController.previewPlanVisible.value)

        // Restore default for other tests
        com.example.service.SolverController.setPreviewPlanVisible(true)
    }

    @Test
    fun `health bar detector distinguishes active hearts from dimmed Out of Lives modal`() {
        val activeFile = File("../public/assets/aistudio/Screenshot_20261206-190635_045916e3.png")
            .takeIf { it.exists() } ?: File("public/assets/aistudio/Screenshot_20261206-190635_045916e3.png")
        if (activeFile.exists()) {
            val img = ImageIO.read(activeFile)
            val pixels = img.getRGB(0, 0, img.width, img.height, null, 0, img.width)
            val redCount = visionProcessor.countHealthBarRedHeartsInPixels(pixels, img.width, img.height)
            assertTrue("Expected active hearts > 100, got $redCount", redCount > 100)
            assertFalse(visionProcessor.hasHealthBarZeroHeartsModalInPixels(pixels, img.width, img.height))
        }

        val modalFile = File("../public/assets/aistudio/Screenshot_20261207-021628_08a53ba7.png")
            .takeIf { it.exists() } ?: File("public/assets/aistudio/Screenshot_20261207-021628_08a53ba7.png")
        if (modalFile.exists()) {
            val img = ImageIO.read(modalFile)
            val pixels = img.getRGB(0, 0, img.width, img.height, null, 0, img.width)
            val redCount = visionProcessor.countHealthBarRedHeartsInPixels(pixels, img.width, img.height)
            assertTrue("Expected empty hearts < 24 on modal, got $redCount", redCount in 0..23)
            assertTrue(visionProcessor.hasHealthBarZeroHeartsModalInPixels(pixels, img.width, img.height))
        }
    }

    @Test
    fun `cropped popup band and dark mode modals are detected reliably`() {
        val popupPaths = listOf(
            "public/assets/aistudio/Screenshot_20261207-013924_ad7766b5.png",
            "public/assets/aistudio/Screenshot_20261207-021628_08a53ba7.png",
            "public/assets/aistudio/Screenshot_20261207-023931_9ec28060.png"
        )
        for (relPath in popupPaths) {
            val popupFile = File("../$relPath").takeIf { it.exists() } ?: File(relPath)
            if (!popupFile.exists()) continue
            val img = ImageIO.read(popupFile)
            val w = img.width
            val h = img.height
            val bandTop = (h * 0.24f).toInt().coerceIn(0, h - 1)
            val bandBottom = (h * 0.86f).toInt().coerceIn(bandTop + 1, h)
            val bandH = bandBottom - bandTop
            val bandPixels = img.getRGB(0, bandTop, w, bandH, null, 0, w)
            val bandReason = visionProcessor.detectModalPopupOrOverlay(
                fullPixels = bandPixels,
                fullW = w,
                fullH = h,
                excludedOverlayRect = null,
                pixelYOffset = bandTop,
                bufferLength = w * bandH
            )
            assertNotNull("Expected cropped popup band to detect modal on $relPath", bandReason)
        }

        // Synthetic Dark Mode modal (very dark backdrop + bright center dialog + blue button)
        val darkImg = BufferedImage(1080, 1920, BufferedImage.TYPE_INT_ARGB)
        val dg = darkImg.createGraphics()
        dg.color = Color(14, 16, 22)
        dg.fillRect(0, 0, 1080, 1920)
        dg.color = Color(245, 247, 250)
        dg.fillRoundRect(180, 620, 720, 620, 48, 48)
        dg.color = Color(28, 132, 246)
        dg.fillRoundRect(250, 1020, 580, 110, 44, 44)
        dg.dispose()

        val darkPixels = darkImg.getRGB(0, 0, darkImg.width, darkImg.height, null, 0, darkImg.width)
        assertNotNull(visionProcessor.detectModalPopupOrOverlay(darkPixels, darkImg.width, darkImg.height))
    }

    @Test
    fun `rejects colorful menu or non-board screen safely`() {
        val img = BufferedImage(1080, 1920, BufferedImage.TYPE_INT_ARGB)
        val g = img.createGraphics()
        g.color = Color(246, 248, 252)
        g.fillRect(0, 0, 1080, 1920)
        // Colorful menu banner + green Play card + purple shop button inside center zone
        g.color = Color(34, 197, 94)
        g.fillRoundRect(160, 600, 760, 220, 40, 40)
        g.color = Color(59, 130, 246)
        g.fillRoundRect(160, 900, 760, 200, 40, 40)
        g.dispose()

        val pixels = img.getRGB(0, 0, img.width, img.height, null, 0, img.width)
        val analysis = visionProcessor.analyzeFullImagePixels(pixels, img.width, img.height, SolverConfig())
        assertNotNull("Expected menu/non-board screen to trigger pause guard", analysis.popupReason)
        assertEquals(0, analysis.arrows.size)
    }
}
