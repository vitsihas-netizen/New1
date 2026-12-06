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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CropFree
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.example.model.SolverConfig
import com.example.ui.theme.CyanPulse
import com.example.ui.theme.EmeraldReady
import kotlin.math.roundToInt

@Composable
fun TuningSettingsScreen(
    config: SolverConfig,
    onUpdateConfig: ((SolverConfig) -> SolverConfig) -> Unit,
    onOpenBoxEditor: () -> Unit,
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
                SettingsGroupCard(title = "Board Area & Box") {
                    SwitchRow(
                        title = "Auto-Resize Area at Level Start",
                        subtitle = "Automatically fits the scan box to each level's puzzle dots and arrows.",
                        checked = config.autoResizeBox,
                        testTag = "auto_resize_box_switch",
                        onCheckedChange = { checked ->
                            onUpdateConfig { it.copy(autoResizeBox = checked) }
                        }
                    )

                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(12.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerHigh
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 14.dp, vertical = 10.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column {
                                Text(
                                    text = "Current Box Bounds",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                Text(
                                    text = "L ${(config.boxLeft * 100).roundToInt()}%  •  T ${(config.boxTop * 100).roundToInt()}%  •  R ${(config.boxRight * 100).roundToInt()}%  •  B ${(config.boxBottom * 100).roundToInt()}%",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                            }
                            Text(
                                text = if (config.autoResizeBox) "AUTO" else "MANUAL",
                                style = MaterialTheme.typography.labelMedium,
                                color = if (config.autoResizeBox) EmeraldReady else CyanPulse
                            )
                        }
                    }

                    Button(
                        onClick = onOpenBoxEditor,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(48.dp)
                            .testTag("edit_box_button"),
                        shape = RoundedCornerShape(14.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.CropFree,
                            contentDescription = "Set box on screen",
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text("Set Box on Screen")
                    }
                }
            }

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
                        listOf(0 to "Smooth", 15 to "15", 20 to "20", 35 to "35").forEach { (valN, label) ->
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
