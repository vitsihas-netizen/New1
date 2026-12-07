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
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.CropFree
import androidx.compose.material.icons.rounded.Remove
import androidx.compose.material.icons.rounded.RestartAlt
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
                        valueRange = 40f..350f,
                        testTag = "tap_delay_slider",
                        onValueChange = { v ->
                            onUpdateConfig { it.copy(tapDelayMs = v.roundToInt().toLong()) }
                        }
                    )
                    LabeledSlider(
                        label = "Tap Press Duration",
                        valueText = "${config.tapDurationMs} ms",
                        value = config.tapDurationMs.toFloat(),
                        valueRange = 15f..90f,
                        testTag = "tap_duration_slider",
                        onValueChange = { v ->
                            onUpdateConfig { it.copy(tapDurationMs = v.roundToInt().toLong()) }
                        }
                    )
                }
            }

            item {
                SettingsGroupCard(title = "Execution & Arrow Preview") {
                    Text(
                        text = "Execution Mode",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        listOf(0 to "All-at-Once", 20 to "Wave 20", 40 to "Wave 40").forEach { (valN, label) ->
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
                        title = "Always Show Arrow Overlay",
                        subtitle = "Tapping Analyze always shows arrows for review. Turn on to keep them visible during idle too.",
                        checked = config.showDebugOverlay,
                        testTag = "debug_overlay_switch",
                        onCheckedChange = { checked ->
                            onUpdateConfig { it.copy(showDebugOverlay = checked) }
                        }
                    )

                    SwitchRow(
                        title = "Final Verification Sweep",
                        subtitle = "After all arrows run, checks once to clear any leftover arrows.",
                        checked = config.autoContinueNextBatch,
                        testTag = "auto_continue_switch",
                        onCheckedChange = { checked ->
                            onUpdateConfig { it.copy(autoContinueNextBatch = checked) }
                        }
                    )

                    SwitchRow(
                        title = "Auto-Play Next Level",
                        subtitle = "Automatically detects when the next level starts (especially when minimized) and continues solving.",
                        checked = config.autoPlayNextLevel,
                        testTag = "auto_play_next_level_switch",
                        onCheckedChange = { checked ->
                            onUpdateConfig { it.copy(autoPlayNextLevel = checked) }
                        }
                    )

                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(14.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerHigh
                    ) {
                        Column(
                            modifier = Modifier.padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = "Next Level Wait Timing",
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.onSurface
                                    )
                                    Text(
                                        text = if (config.nextLevelWaitSec == 5) {
                                            "Wait before solving each new level (default 5s)."
                                        } else {
                                            "Saved as ${config.nextLevelWaitSec}s • auto-applied every level."
                                        },
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                TextButton(
                                    onClick = { onUpdateConfig { it.copy(nextLevelWaitSec = 5) } },
                                    enabled = config.nextLevelWaitSec != 5,
                                    modifier = Modifier.testTag("reset_next_level_wait_button")
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.RestartAlt,
                                        contentDescription = "Reset wait timing to 5 seconds",
                                        modifier = Modifier.size(16.dp)
                                    )
                                    Spacer(modifier = Modifier.width(4.dp))
                                    Text("Reset 5s")
                                }
                            }

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                                ) {
                                    FilledTonalIconButton(
                                        onClick = {
                                            onUpdateConfig {
                                                it.copy(nextLevelWaitSec = (it.nextLevelWaitSec - 1).coerceIn(1, 15))
                                            }
                                        },
                                        enabled = config.nextLevelWaitSec > 1,
                                        modifier = Modifier
                                            .size(48.dp)
                                            .testTag("next_level_wait_minus_button")
                                    ) {
                                        Icon(
                                            imageVector = Icons.Rounded.Remove,
                                            contentDescription = "Decrease wait time"
                                        )
                                    }

                                    Text(
                                        text = "${config.nextLevelWaitSec}s",
                                        style = MaterialTheme.typography.titleMedium,
                                        color = CyanPulse,
                                        modifier = Modifier.testTag("next_level_wait_value")
                                    )

                                    FilledTonalIconButton(
                                        onClick = {
                                            onUpdateConfig {
                                                it.copy(nextLevelWaitSec = (it.nextLevelWaitSec + 1).coerceIn(1, 15))
                                            }
                                        },
                                        enabled = config.nextLevelWaitSec < 15,
                                        modifier = Modifier
                                            .size(48.dp)
                                            .testTag("next_level_wait_plus_button")
                                    ) {
                                        Icon(
                                            imageVector = Icons.Rounded.Add,
                                            contentDescription = "Increase wait time"
                                        )
                                    }
                                }

                                Text(
                                    text = if (config.nextLevelWaitSec == 5) "Default" else "Custom",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = if (config.nextLevelWaitSec == 5) EmeraldReady else CyanPulse
                                )
                            }

                            Slider(
                                value = config.nextLevelWaitSec.toFloat(),
                                onValueChange = { v ->
                                    onUpdateConfig { it.copy(nextLevelWaitSec = v.roundToInt().coerceIn(1, 15)) }
                                },
                                valueRange = 1f..15f,
                                steps = 13,
                                modifier = Modifier.testTag("next_level_wait_slider")
                            )

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                listOf(3, 5, 6, 7).forEach { sec ->
                                    FilterChip(
                                        selected = config.nextLevelWaitSec == sec,
                                        onClick = { onUpdateConfig { it.copy(nextLevelWaitSec = sec) } },
                                        label = { Text(if (sec == 5) "5s (Default)" else "${sec}s") },
                                        modifier = Modifier.testTag("next_level_wait_chip_$sec")
                                    )
                                }
                            }
                        }
                    }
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
                    Icon(
                        imageVector = Icons.Rounded.RestartAlt,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("Reset Tuning Defaults (incl. 5s Wait)")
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
