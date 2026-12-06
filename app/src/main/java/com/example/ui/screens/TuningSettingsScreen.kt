package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.example.model.SolverConfig
import com.example.ui.theme.CyanPulse
import kotlin.math.roundToInt

@Composable
fun TuningSettingsScreen(
    config: SolverConfig,
    onUpdateConfig: ((SolverConfig) -> SolverConfig) -> Unit,
    onResetDefaults: () -> Unit,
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
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            item {
                SettingsGroupCard(title = "Gesture Execution Speed") {
                    LabeledSlider(
                        label = "Delay Between Taps",
                        valueText = "${config.tapDelayMs} ms",
                        value = config.tapDelayMs.toFloat(),
                        valueRange = 80f..500f,
                        testTag = "tap_delay_slider",
                        onValueChange = { v ->
                            onUpdateConfig { it.copy(tapDelayMs = v.roundToInt().toLong()) }
                        }
                    )
                    LabeledSlider(
                        label = "Tap Press Duration",
                        valueText = "${config.tapDurationMs} ms",
                        value = config.tapDurationMs.toFloat(),
                        valueRange = 20f..100f,
                        testTag = "tap_duration_slider",
                        onValueChange = { v ->
                            onUpdateConfig { it.copy(tapDurationMs = v.roundToInt().toLong()) }
                        }
                    )
                }
            }

            item {
                SettingsGroupCard(title = "Board Region of Interest (ROI)") {
                    LabeledSlider(
                        label = "Top Header Crop",
                        valueText = "${(config.topCropPercent * 100).roundToInt()}%",
                        value = config.topCropPercent,
                        valueRange = 0.05f..0.35f,
                        testTag = "top_crop_slider",
                        onValueChange = { v ->
                            onUpdateConfig { it.copy(topCropPercent = v) }
                        }
                    )
                    LabeledSlider(
                        label = "Bottom Footer Crop",
                        valueText = "${(config.bottomCropPercent * 100).roundToInt()}%",
                        value = config.bottomCropPercent,
                        valueRange = 0.65f..0.95f,
                        testTag = "bottom_crop_slider",
                        onValueChange = { v ->
                            onUpdateConfig { it.copy(bottomCropPercent = v) }
                        }
                    )
                    LabeledSlider(
                        label = "Side Margin Crop",
                        valueText = "${(config.sideCropPercent * 100).roundToInt()}%",
                        value = config.sideCropPercent,
                        valueRange = 0.0f..0.12f,
                        testTag = "side_crop_slider",
                        onValueChange = { v ->
                            onUpdateConfig { it.copy(sideCropPercent = v) }
                        }
                    )
                }
            }

            item {
                SettingsGroupCard(title = "Vision & Re-Verification") {
                    Text(
                        text = "Re-Capture & Verify Every N Taps",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        listOf(0 to "Off", 15 to "15", 20 to "20", 35 to "35").forEach { (valN, label) ->
                            FilterChip(
                                selected = config.reverifyEveryN == valN,
                                onClick = { onUpdateConfig { it.copy(reverifyEveryN = valN) } },
                                label = { Text(label) },
                                modifier = Modifier.testTag("reverify_chip_$valN")
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(6.dp))

                    SwitchRow(
                        title = "Show Detection Dots & Overlay",
                        subtitle = "Off by default for a clean screen. Turn on to show dashed crop box, dots, and step numbers.",
                        checked = config.showDebugOverlay,
                        testTag = "debug_overlay_switch",
                        onCheckedChange = { checked ->
                            onUpdateConfig { it.copy(showDebugOverlay = checked) }
                        }
                    )

                    SwitchRow(
                        title = "Auto-Continue Remaining Waves",
                        subtitle = "Automatically re-scans after each batch until board is clear.",
                        checked = config.autoContinueNextBatch,
                        testTag = "auto_continue_switch",
                        onCheckedChange = { checked ->
                            onUpdateConfig { it.copy(autoContinueNextBatch = checked) }
                        }
                    )
                }
            }

            item {
                OutlinedButton(
                    onClick = onResetDefaults,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp)
                        .testTag("reset_defaults_button"),
                    shape = RoundedCornerShape(14.dp)
                ) {
                    Text("Reset Tuning Defaults")
                }
            }
        }
    }
}

@Composable
private fun SettingsGroupCard(
    title: String,
    content: @Composable () -> Unit
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.medium,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
                color = CyanPulse
            )
            content()
        }
    }
}

@Composable
private fun LabeledSlider(
    label: String,
    valueText: String,
    value: Float,
    valueRange: ClosedFloatingPointRange<Float>,
    testTag: String,
    onValueChange: (Float) -> Unit
) {
    Column {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface
            )
            Text(
                text = valueText,
                style = MaterialTheme.typography.labelMedium,
                color = CyanPulse
            )
        }
        Slider(
            value = value,
            onValueChange = onValueChange,
            valueRange = valueRange,
            modifier = Modifier.testTag(testTag)
        )
    }
}

@Composable
private fun SwitchRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    testTag: String,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(end = 12.dp)
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            modifier = Modifier.testTag(testTag)
        )
    }
}
