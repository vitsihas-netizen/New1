package com.example.ui.screens

import android.graphics.Bitmap
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoFixHigh
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.ImageSearch
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.model.SolvePlan
import com.example.model.SolverConfig
import com.example.ui.PracticeArrow
import com.example.ui.PracticeBoardState
import com.example.ui.components.MetricBadge
import com.example.ui.theme.AmberWarn
import com.example.ui.theme.CobaltPrimary
import com.example.ui.theme.CoralError
import com.example.ui.theme.CyanPulse
import com.example.ui.theme.EmeraldReady
import kotlin.math.hypot
import kotlin.math.roundToInt

@Composable
fun CalibrationLabScreen(
    practiceBoard: PracticeBoardState,
    labBitmap: Bitmap?,
    labPlan: SolvePlan?,
    isAnalyzingLab: Boolean,
    labStepPreview: Int,
    labError: String?,
    config: SolverConfig,
    onTapPracticeArrow: (Int) -> Unit,
    onResetPracticeBoard: (Int) -> Unit,
    onNextPracticeBoard: () -> Unit,
    onPickScreenshot: () -> Unit,
    onGenerateSyntheticBoard: () -> Unit,
    onStepPreviewChange: (Int) -> Unit,
    modifier: Modifier = Modifier
) {
    var selectedMode by remember { mutableIntStateOf(0) } // 0 = Practice Board, 1 = Vision Analyzer

    Box(
        modifier = modifier.fillMaxSize(),
        contentAlignment = Alignment.TopCenter
    ) {
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 680.dp),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            item {
                SingleChoiceSegmentedButtonRow(
                    modifier = Modifier.fillMaxWidth()
                ) {
                    SegmentedButton(
                        selected = selectedMode == 0,
                        onClick = { selectedMode = 0 },
                        shape = SegmentedButtonDefaults.itemShape(index = 0, count = 2),
                        modifier = Modifier.testTag("lab_mode_practice_tab")
                    ) {
                        Text("Practice Board")
                    }
                    SegmentedButton(
                        selected = selectedMode == 1,
                        onClick = { selectedMode = 1 },
                        shape = SegmentedButtonDefaults.itemShape(index = 1, count = 2),
                        modifier = Modifier.testTag("lab_mode_analyzer_tab")
                    ) {
                        Text("Vision Analyzer")
                    }
                }
            }

            if (selectedMode == 0) {
                item {
                    PracticeBoardSection(
                        board = practiceBoard,
                        onTapArrow = onTapPracticeArrow,
                        onReset = onResetPracticeBoard,
                        onNext = onNextPracticeBoard
                    )
                }
            } else {
                item {
                    VisionAnalyzerSection(
                        bitmap = labBitmap,
                        plan = labPlan,
                        isAnalyzing = isAnalyzingLab,
                        stepPreview = labStepPreview,
                        error = labError,
                        config = config,
                        onPickScreenshot = onPickScreenshot,
                        onGenerateSynthetic = onGenerateSyntheticBoard,
                        onStepChange = onStepPreviewChange
                    )
                }
            }
        }
    }
}

@Composable
private fun PracticeBoardSection(
    board: PracticeBoardState,
    onTapArrow: (Int) -> Unit,
    onReset: (Int) -> Unit,
    onNext: () -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = MaterialTheme.shapes.medium,
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column {
                    Text(
                        text = "Practice Level ${board.levelNumber}",
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        text = "${board.arrows.count { !it.cleared }} / ${board.arrows.size} arrows left",
                        style = MaterialTheme.typography.labelMedium,
                        color = CyanPulse
                    )
                }

                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    for (i in 1..3) {
                        Icon(
                            imageVector = if (i <= board.hearts) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
                            contentDescription = "Heart $i",
                            tint = if (i <= board.hearts) CoralError else MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(22.dp)
                        )
                    }
                }
            }
        }

        // White puzzle board canvas matching real game contrast so Accessibility VisionProcessor can solve it live!
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(1f)
                .testTag("practice_puzzle_canvas"),
            shape = RoundedCornerShape(20.dp),
            color = Color.White,
            border = BorderStroke(2.dp, CyanPulse.copy(alpha = 0.45f)),
            shadowElevation = 4.dp
        ) {
            PracticePuzzleCanvas(
                board = board,
                onTapArrow = onTapArrow
            )
        }

        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(12.dp),
            color = MaterialTheme.colorScheme.surfaceContainerHigh
        ) {
            Text(
                text = board.lastFeedback,
                style = MaterialTheme.typography.bodySmall,
                color = if (board.solved) EmeraldReady else MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)
            )
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            listOf(6, 8, 10).forEach { size ->
                FilterChip(
                    selected = board.gridSize == size,
                    onClick = { onReset(size) },
                    label = { Text("${size}×${size}") },
                    modifier = Modifier.testTag("grid_size_$size")
                )
            }
            Spacer(modifier = Modifier.weight(1f))
            OutlinedButton(
                onClick = { onReset(board.gridSize) },
                modifier = Modifier.testTag("reset_practice_button")
            ) {
                Icon(Icons.Rounded.Refresh, contentDescription = "Reset", modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(4.dp))
                Text("Reset")
            }
            Button(
                onClick = onNext,
                modifier = Modifier.testTag("next_practice_button")
            ) {
                Icon(Icons.Rounded.SkipNext, contentDescription = "Next Level", modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(4.dp))
                Text("Next")
            }
        }
    }
}

@Composable
private fun PracticePuzzleCanvas(
    board: PracticeBoardState,
    onTapArrow: (Int) -> Unit
) {
    Canvas(
        modifier = Modifier
            .fillMaxSize()
            .pointerInput(board) {
                detectTapGestures { tapOffset ->
                    val pad = size.width * 0.08f
                    val boardSpan = size.width - pad * 2f
                    val cellSize = boardSpan / board.gridSize
                    var bestArrow: PracticeArrow? = null
                    var bestDist = cellSize * 0.65f

                    for (arrow in board.arrows) {
                        if (arrow.cleared) continue
                        for ((cx, cy) in arrow.cells) {
                            val px = pad + (cx + 0.5f) * cellSize
                            val py = pad + (cy + 0.5f) * cellSize
                            val dist = hypot(tapOffset.x - px, tapOffset.y - py)
                            if (dist < bestDist) {
                                bestDist = dist
                                bestArrow = arrow
                            }
                        }
                    }
                    bestArrow?.let { onTapArrow(it.id) }
                }
            }
    ) {
        val pad = size.width * 0.08f
        val boardSpan = size.width - pad * 2f
        val cell = boardSpan / board.gridSize
        val strokePx = (cell * 0.14f).coerceIn(4f, 10f)

        // Subtle grid dots like the real Arrow Puzzle game
        val dotColor = Color(0xFFE2E8F0)
        for (r in 0 until board.gridSize) {
            for (c in 0 until board.gridSize) {
                drawCircle(
                    color = dotColor,
                    radius = strokePx * 0.35f,
                    center = Offset(pad + (c + 0.5f) * cell, pad + (r + 0.5f) * cell)
                )
            }
        }

        val arrowColor = Color(0xFF0C1838)
        for (arrow in board.arrows) {
            if (arrow.cleared || arrow.cells.size < 2) continue
            val path = Path()
            fun cx(c: Int) = pad + (c + 0.5f) * cell
            fun cy(r: Int) = pad + (r + 0.5f) * cell

            path.moveTo(cx(arrow.cells[0].first), cy(arrow.cells[0].second))
            for (i in 1 until arrow.cells.size) {
                path.lineTo(cx(arrow.cells[i].first), cy(arrow.cells[i].second))
            }
            val hx = cx(arrow.cells.last().first)
            val hy = cy(arrow.cells.last().second)
            val tipX = hx + arrow.direction.dx * (cell * 0.25f)
            val tipY = hy + arrow.direction.dy * (cell * 0.25f)
            path.lineTo(tipX, tipY)

            drawPath(
                path = path,
                color = arrowColor,
                style = Stroke(width = strokePx, cap = StrokeCap.Round, join = StrokeJoin.Round)
            )

            val barb = cell * 0.24f
            val dx = arrow.direction.dx.toFloat()
            val dy = arrow.direction.dy.toFloat()
            val px = -dy
            val py = dx
            val headPath = Path().apply {
                moveTo(tipX - dx * barb + px * barb * 0.8f, tipY - dy * barb + py * barb * 0.8f)
                lineTo(tipX, tipY)
                lineTo(tipX - dx * barb - px * barb * 0.8f, tipY - dy * barb - py * barb * 0.8f)
            }
            drawPath(
                path = headPath,
                color = arrowColor,
                style = Stroke(width = strokePx, cap = StrokeCap.Round, join = StrokeJoin.Round)
            )
        }
    }
}

@Composable
private fun VisionAnalyzerSection(
    bitmap: Bitmap?,
    plan: SolvePlan?,
    isAnalyzing: Boolean,
    stepPreview: Int,
    error: String?,
    config: SolverConfig,
    onPickScreenshot: () -> Unit,
    onGenerateSynthetic: () -> Unit,
    onStepChange: (Int) -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Button(
                onClick = onPickScreenshot,
                modifier = Modifier
                    .weight(1f)
                    .height(48.dp)
                    .testTag("pick_screenshot_button"),
                shape = RoundedCornerShape(12.dp)
            ) {
                Icon(Icons.Rounded.ImageSearch, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text("Pick Screenshot")
            }

            OutlinedButton(
                onClick = onGenerateSynthetic,
                modifier = Modifier
                    .weight(1f)
                    .height(48.dp)
                    .testTag("analyze_sample_button"),
                shape = RoundedCornerShape(12.dp),
                colors = ButtonDefaults.outlinedButtonColors(contentColor = CyanPulse),
                border = BorderStroke(1.dp, CyanPulse.copy(alpha = 0.5f))
            ) {
                Icon(Icons.Rounded.AutoFixHigh, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text("Test Sample")
            }
        }

        if (isAnalyzing) {
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
            ) {
                Row(
                    modifier = Modifier.padding(16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    CircularProgressIndicator(modifier = Modifier.size(22.dp), strokeWidth = 2.5.dp)
                    Text("Running connected-component vision & raycast solver…")
                }
            }
        }

        error?.let { msg ->
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(12.dp),
                color = MaterialTheme.colorScheme.errorContainer
            ) {
                Text(
                    text = msg,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onErrorContainer,
                    modifier = Modifier.padding(12.dp)
                )
            }
        }

        if (plan != null) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                MetricBadge("Detected", plan.arrows.size.toString(), CyanPulse, Modifier.weight(1f))
                MetricBadge("Time", "${plan.processingTimeMs}ms", EmeraldReady, Modifier.weight(1f))
                MetricBadge(
                    "Cycles",
                    plan.unresolvedCount.toString(),
                    if (plan.unresolvedCount == 0) CobaltPrimary else AmberWarn,
                    Modifier.weight(1f)
                )
            }

            if (plan.orderedSteps.isNotEmpty()) {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
                ) {
                    Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                text = if (stepPreview == 0) "Showing All Steps" else "Step #$stepPreview of ${plan.orderedSteps.size}",
                                style = MaterialTheme.typography.titleSmall
                            )
                            Text(
                                text = "Scrub Order",
                                style = MaterialTheme.typography.labelSmall,
                                color = CyanPulse
                            )
                        }
                        Slider(
                            value = stepPreview.toFloat(),
                            onValueChange = { onStepChange(it.roundToInt()) },
                            valueRange = 0f..plan.orderedSteps.size.toFloat(),
                            modifier = Modifier.testTag("lab_step_slider")
                        )
                    }
                }
            }
        }

        if (bitmap != null) {
            val textMeasurer = rememberTextMeasurer()
            val aspect = bitmap.width.toFloat() / bitmap.height.coerceAtLeast(1).toFloat()
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(aspect.coerceIn(0.45f, 1.5f))
                    .clip(RoundedCornerShape(16.dp))
                    .background(Color.Black)
            ) {
                Image(
                    bitmap = bitmap.asImageBitmap(),
                    contentDescription = "Analyzed puzzle screenshot",
                    modifier = Modifier.fillMaxSize(),
                    contentScale = ContentScale.FillBounds
                )
                AnnotatedPlanOverlay(
                    bitmapWidth = bitmap.width,
                    bitmapHeight = bitmap.height,
                    config = config,
                    plan = plan,
                    highlightedStep = stepPreview,
                    textMeasurer = textMeasurer
                )
            }
        } else {
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.ImageSearch,
                        contentDescription = null,
                        tint = CyanPulse,
                        modifier = Modifier.size(36.dp)
                    )
                    Text(
                        text = "No Screenshot Loaded",
                        style = MaterialTheme.typography.titleMedium
                    )
                    Text(
                        text = "Pick a puzzle screenshot from Photos or tap Test Sample to inspect ROI crop bounds, arrowhead vectors, and tap ordering.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }
}

@Composable
private fun AnnotatedPlanOverlay(
    bitmapWidth: Int,
    bitmapHeight: Int,
    config: SolverConfig,
    plan: SolvePlan?,
    highlightedStep: Int,
    textMeasurer: TextMeasurer
) {
    Canvas(modifier = Modifier.fillMaxSize()) {
        val sx = size.width / bitmapWidth.toFloat()
        val sy = size.height / bitmapHeight.toFloat()

        // Draw active ROI box (auto-fitted from plan if available, else configured box)
        val rLeft = if (plan != null && plan.roiWidth > 0) plan.roiLeft * sx else size.width * config.boxLeft
        val rRight = if (plan != null && plan.roiWidth > 0) (plan.roiLeft + plan.roiWidth) * sx else size.width * config.boxRight
        val rTop = if (plan != null && plan.roiHeight > 0) plan.roiTop * sy else size.height * config.boxTop
        val rBottom = if (plan != null && plan.roiHeight > 0) (plan.roiTop + plan.roiHeight) * sy else size.height * config.boxBottom

        drawRect(
            color = CyanPulse.copy(alpha = 0.85f),
            topLeft = Offset(rLeft, rTop),
            size = Size(rRight - rLeft, rBottom - rTop),
            style = Stroke(
                width = 2.dp.toPx(),
                pathEffect = PathEffect.dashPathEffect(floatArrayOf(14f, 10f), 0f)
            )
        )

        val currentPlan = plan ?: return@Canvas
        for (step in currentPlan.orderedSteps) {
            if (highlightedStep > 0 && step.stepIndex < highlightedStep) continue
            val isFocus = step.stepIndex == highlightedStep
            val arrow = step.arrow
            val hx = arrow.headX * sx
            val hy = arrow.headY * sy
            val tx = arrow.tapX * sx
            val ty = arrow.tapY * sy

            // Direction ray
            val rayLen = if (isFocus) 44f else 22f
            drawLine(
                color = if (step.isFallbackCycleBreak) AmberWarn else CobaltPrimary,
                start = Offset(hx, hy),
                end = Offset(hx + arrow.direction.dx * rayLen, hy + arrow.direction.dy * rayLen),
                strokeWidth = if (isFocus) 4f else 2f
            )

            drawCircle(
                color = if (isFocus) CyanPulse else EmeraldReady,
                radius = if (isFocus) 9f else 5f,
                center = Offset(tx, ty)
            )

            if (isFocus || currentPlan.orderedSteps.size <= 35 || step.stepIndex <= 10) {
                val measured = textMeasurer.measure(
                    text = step.stepIndex.toString(),
                    style = TextStyle(
                        color = Color.White,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold
                    )
                )
                drawRect(
                    color = Color(0xCC0F172A),
                    topLeft = Offset(tx - measured.size.width / 2f - 4f, ty - measured.size.height - 8f),
                    size = Size(measured.size.width + 8f, measured.size.height + 4f)
                )
                drawText(
                    textLayoutResult = measured,
                    topLeft = Offset(tx - measured.size.width / 2f, ty - measured.size.height - 6f)
                )
            }
        }
    }
}
