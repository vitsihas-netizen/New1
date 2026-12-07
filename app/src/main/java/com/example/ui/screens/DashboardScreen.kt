package com.example.ui.screens

import android.os.Build
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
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
import androidx.compose.material.icons.rounded.AccessibilityNew
import androidx.compose.material.icons.rounded.CenterFocusStrong
import androidx.compose.material.icons.rounded.Layers
import androidx.compose.material.icons.rounded.NotificationsActive
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Science
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.TouchApp
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.example.model.SolvePlan
import com.example.model.SolverConfig
import com.example.model.SolverState
import com.example.ui.PermissionStatus
import com.example.ui.components.CyberActionButton
import com.example.ui.components.MetricBadge
import com.example.ui.components.PermissionStepCard
import com.example.ui.components.StatusDot
import com.example.ui.components.cyberHeroGradient
import com.example.ui.theme.AmberWarn
import com.example.ui.theme.CobaltPrimary
import com.example.ui.theme.CoralError
import com.example.ui.theme.CyanPulse
import com.example.ui.theme.EmeraldReady

@Composable
fun DashboardScreen(
    permissions: PermissionStatus,
    overlayRunning: Boolean,
    solverState: SolverState,
    lastLivePlan: SolvePlan?,
    config: SolverConfig,
    onRequestOverlayPermission: () -> Unit,
    onRequestAccessibilityPermission: () -> Unit,
    onRequestNotificationPermission: () -> Unit,
    onToggleOverlay: () -> Unit,
    onRecenterOverlay: () -> Unit,
    onOpenPracticeLab: () -> Unit,
    modifier: Modifier = Modifier
) {
    Box(
        modifier = modifier.fillMaxSize(),
        contentAlignment = Alignment.TopCenter
    ) {
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 680.dp),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            item {
                HeroEngineCard(
                    permissions = permissions,
                    overlayRunning = overlayRunning,
                    solverState = solverState,
                    config = config,
                    onToggleOverlay = onToggleOverlay,
                    onRecenterOverlay = onRecenterOverlay,
                    onOpenPracticeLab = onOpenPracticeLab
                )
            }

            item {
                Text(
                    text = "System Permissions",
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onBackground,
                    modifier = Modifier.padding(top = 4.dp)
                )
            }

            item {
                PermissionStepCard(
                    title = "Display Over Other Apps",
                    subtitle = "Draws the floating Play/Pause pill and vector path overlay above games.",
                    icon = Icons.Rounded.Layers,
                    granted = permissions.overlayGranted,
                    actionLabel = "Allow",
                    testTag = "grant_overlay_button",
                    onActionClick = onRequestOverlayPermission
                )
            }

            item {
                PermissionStepCard(
                    title = "Accessibility Gesture Engine",
                    subtitle = "Captures board frames (Android 11+) and dispatches automated taps.",
                    icon = Icons.Rounded.AccessibilityNew,
                    granted = permissions.accessibilityEnabled,
                    actionLabel = "Enable",
                    testTag = "grant_accessibility_button",
                    onActionClick = onRequestAccessibilityPermission
                )
            }

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                item {
                    PermissionStepCard(
                        title = "Control Bar Notification",
                        subtitle = "Keeps the foreground solver widget alive while switching apps.",
                        icon = Icons.Rounded.NotificationsActive,
                        granted = permissions.notificationsGranted,
                        actionLabel = "Permit",
                        testTag = "grant_notification_button",
                        onActionClick = onRequestNotificationPermission
                    )
                }
            }

            item {
                AnimatedVisibility(visible = lastLivePlan != null) {
                    lastLivePlan?.let { plan ->
                        LiveTelemetryCard(plan = plan)
                    }
                }
            }

            item {
                WorkflowGuideCard()
            }

            item {
                Spacer(modifier = Modifier.height(12.dp))
            }
        }
    }
}

@Composable
private fun HeroEngineCard(
    permissions: PermissionStatus,
    overlayRunning: Boolean,
    solverState: SolverState,
    config: SolverConfig,
    onToggleOverlay: () -> Unit,
    onRecenterOverlay: () -> Unit,
    onOpenPracticeLab: () -> Unit
) {
    val (statusColor, statusLabel) = when (solverState) {
        is SolverState.Executing -> CyanPulse to "Solving ${solverState.currentStep}/${solverState.totalSteps}"
        is SolverState.Capturing -> CyanPulse to "Capturing Screen…"
        is SolverState.Analyzing -> CobaltPrimary to "Running Vision…"
        is SolverState.Analyzed -> EmeraldReady to "Analyzed ${solverState.arrowCount} arrows"
        is SolverState.Paused -> AmberWarn to solverState.reason
        is SolverState.WaitingForNextLevel -> CyanPulse to if (solverState.countdownSec > 0) {
            "Cleared ${solverState.levelsCleared} • Next level in ${solverState.countdownSec}s…"
        } else {
            "Cleared ${solverState.levelsCleared} • Watching Next Level…"
        }
        is SolverState.Completed -> EmeraldReady to "Cleared ${solverState.solvedCount} arrows"
        is SolverState.Error -> CoralError to solverState.message
        is SolverState.Idle -> when {
            overlayRunning && permissions.accessibilityEnabled -> EmeraldReady to "Overlay Armed"
            permissions.allCoreReady -> EmeraldReady to "Engine Ready"
            else -> AmberWarn to "Permissions Required"
        }
    }

    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        border = BorderStroke(1.dp, CyanPulse.copy(alpha = 0.28f)),
        colors = CardDefaults.cardColors(containerColor = Color.Transparent)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(cyberHeroGradient())
                .drawBehind {
                    val step = 34.dp.toPx()
                    val gridColor = Color(0xFF22D3EE).copy(alpha = 0.06f)
                    var x = 0f
                    while (x < size.width) {
                        drawLine(gridColor, Offset(x, 0f), Offset(x, size.height), strokeWidth = 1f)
                        x += step
                    }
                    var y = 0f
                    while (y < size.height) {
                        drawLine(gridColor, Offset(0f, y), Offset(size.width, y), strokeWidth = 1f)
                        y += step
                    }
                }
                .padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                StatusDot(color = statusColor, label = statusLabel)
                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = Color.White.copy(alpha = 0.07f)
                ) {
                    Text(
                        text = "${config.tapDelayMs}ms delay",
                        style = MaterialTheme.typography.labelSmall,
                        color = CyanPulse,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                    )
                }
            }

            Text(
                text = "Automated Arrow Puzzle Solver",
                style = MaterialTheme.typography.headlineMedium,
                color = MaterialTheme.colorScheme.onBackground
            )

            Text(
                text = "Isolates winding arrow paths via connected-component vision, builds a raycast dependency graph, and clears unblocked moves automatically.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            CyberActionButton(
                text = if (overlayRunning) "Stop Floating Overlay" else "Launch Floating Overlay",
                icon = if (overlayRunning) Icons.Rounded.Stop else Icons.Rounded.PlayArrow,
                enabled = permissions.overlayGranted,
                isActive = overlayRunning,
                testTag = "launch_overlay_button",
                onClick = onToggleOverlay
            )

            AnimatedVisibility(visible = overlayRunning) {
                OutlinedButton(
                    onClick = onRecenterOverlay,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp)
                        .testTag("recenter_overlay_button"),
                    shape = RoundedCornerShape(14.dp),
                    border = BorderStroke(1.dp, CyanPulse.copy(alpha = 0.55f))
                ) {
                    Icon(
                        imageVector = Icons.Rounded.CenterFocusStrong,
                        contentDescription = null,
                        tint = CyanPulse,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = "Bring Floating Bar to Front",
                        style = MaterialTheme.typography.labelLarge,
                        color = CyanPulse
                    )
                }
            }

            OutlinedButton(
                onClick = onOpenPracticeLab,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(48.dp)
                    .testTag("open_lab_shortcut_button"),
                shape = RoundedCornerShape(14.dp),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
            ) {
                Icon(
                    imageVector = Icons.Rounded.Science,
                    contentDescription = null,
                    tint = CyanPulse,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = "Open Practice Board & Vision Lab",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurface
                )
            }
        }
    }
}

@Composable
private fun LiveTelemetryCard(plan: SolvePlan) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.medium,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(
                text = "Last Live Scan Telemetry",
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurface
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                MetricBadge(
                    label = "Arrows",
                    value = plan.arrows.size.toString(),
                    accent = CyanPulse,
                    modifier = Modifier.weight(1f)
                )
                MetricBadge(
                    label = "Solve Time",
                    value = "${plan.processingTimeMs}ms",
                    accent = EmeraldReady,
                    modifier = Modifier.weight(1f)
                )
                MetricBadge(
                    label = "Stroke",
                    value = "${plan.estimatedStrokeWidth}px",
                    accent = CobaltPrimary,
                    modifier = Modifier.weight(1f)
                )
            }
        }
    }
}

@Composable
private fun WorkflowGuideCard() {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.medium,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(
                    imageVector = Icons.Rounded.TouchApp,
                    contentDescription = null,
                    tint = CyanPulse,
                    modifier = Modifier.size(20.dp)
                )
                Text(
                    text = "Quick Start Workflow",
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface
                )
            }
            GuideStepRow("1", "Grant Overlay & Accessibility permissions above.")
            GuideStepRow("2", "Launch the Floating Overlay and use Box to frame your puzzle.")
            GuideStepRow("3", "Tap Analyze to preview all arrows, verify them visually, then tap Run All.")
        }
    }
}

@Composable
private fun GuideStepRow(step: String, text: String) {
    Row(
        verticalAlignment = Alignment.Top,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Box(
            modifier = Modifier
                .size(22.dp)
                .clip(RoundedCornerShape(6.dp))
                .background(CyanPulse.copy(alpha = 0.16f)),
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = step,
                style = MaterialTheme.typography.labelMedium,
                color = CyanPulse
            )
        }
        Text(
            text = text,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 2.dp)
        )
    }
}
