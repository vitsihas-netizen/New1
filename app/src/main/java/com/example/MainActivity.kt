package com.example

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Dashboard
import androidx.compose.material.icons.outlined.Science
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material.icons.rounded.Dashboard
import androidx.compose.material.icons.rounded.Science
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.CenterAlignedTopAppBar
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.ui.SolverViewModel
import com.example.ui.screens.CalibrationLabScreen
import com.example.ui.screens.DashboardScreen
import com.example.ui.screens.TuningSettingsScreen
import com.example.ui.theme.ArrowSolverTheme

class MainActivity : ComponentActivity() {

    private val viewModel: SolverViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.light(
                android.graphics.Color.TRANSPARENT,
                android.graphics.Color.TRANSPARENT
            ),
            navigationBarStyle = SystemBarStyle.light(
                android.graphics.Color.TRANSPARENT,
                android.graphics.Color.TRANSPARENT
            )
        )
        setContent {
            ArrowSolverTheme {
                ArrowSolverApp(
                    viewModel = viewModel,
                    onRequestOverlay = {
                        val intent = Intent(
                            Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                            Uri.parse("package:$packageName")
                        )
                        startActivity(intent)
                    },
                    onRequestAccessibility = {
                        startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                    }
                )
            }
        }
    }

    override fun onResume() {
        super.onResume()
        viewModel.syncOverlayStateOnResume()
    }
}

private enum class SolverTab(
    val title: String,
    val selectedIcon: ImageVector,
    val unselectedIcon: ImageVector,
    val testTag: String
) {
    Engine("Engine", Icons.Rounded.Dashboard, Icons.Outlined.Dashboard, "nav_tab_engine"),
    Lab("Lab", Icons.Rounded.Science, Icons.Outlined.Science, "nav_tab_lab"),
    Tuning("Tuning", Icons.Rounded.Tune, Icons.Outlined.Tune, "nav_tab_tuning")
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ArrowSolverApp(
    viewModel: SolverViewModel,
    onRequestOverlay: () -> Unit,
    onRequestAccessibility: () -> Unit
) {
    var selectedTabIndex by rememberSaveable { mutableIntStateOf(0) }

    if (selectedTabIndex != 0) {
        BackHandler { selectedTabIndex = 0 }
    }

    val permissions by viewModel.permissions.collectAsStateWithLifecycle()
    val config by viewModel.config.collectAsStateWithLifecycle()
    val solverState by viewModel.solverState.collectAsStateWithLifecycle()
    val overlayRunning by viewModel.overlayRunning.collectAsStateWithLifecycle()
    val lastLivePlan by viewModel.lastLivePlan.collectAsStateWithLifecycle()
    val practiceBoard by viewModel.practiceBoard.collectAsStateWithLifecycle()
    val labBitmap by viewModel.labBitmap.collectAsStateWithLifecycle()
    val labPlan by viewModel.labPlan.collectAsStateWithLifecycle()
    val isAnalyzingLab by viewModel.isAnalyzingLab.collectAsStateWithLifecycle()
    val labStepPreview by viewModel.labStepPreview.collectAsStateWithLifecycle()
    val labError by viewModel.labError.collectAsStateWithLifecycle()

    val notificationLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) {
        viewModel.refreshPermissions()
    }

    val photoPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia()
    ) { uri ->
        uri?.let { viewModel.analyzePhotoUri(it) }
    }

    val tabs = SolverTab.entries

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val useNavigationRail = maxWidth >= 600.dp

        Scaffold(
            contentWindowInsets = WindowInsets.safeDrawing,
            topBar = {
                CenterAlignedTopAppBar(
                    title = {
                        Text(
                            text = when (tabs[selectedTabIndex]) {
                                SolverTab.Engine -> "Arrow Solver"
                                SolverTab.Lab -> "Calibration Lab"
                                SolverTab.Tuning -> "Solver Tuning"
                            },
                            style = MaterialTheme.typography.titleLarge
                        )
                    },
                    colors = TopAppBarDefaults.centerAlignedTopAppBarColors(
                        containerColor = MaterialTheme.colorScheme.background,
                        titleContentColor = MaterialTheme.colorScheme.onBackground
                    )
                )
            },
            bottomBar = {
                if (!useNavigationRail) {
                    NavigationBar {
                        tabs.forEachIndexed { index, tab ->
                            val selected = selectedTabIndex == index
                            NavigationBarItem(
                                selected = selected,
                                onClick = { selectedTabIndex = index },
                                icon = {
                                    Icon(
                                        imageVector = if (selected) tab.selectedIcon else tab.unselectedIcon,
                                        contentDescription = tab.title
                                    )
                                },
                                label = { Text(tab.title) },
                                modifier = Modifier.testTag(tab.testTag)
                            )
                        }
                    }
                }
            }
        ) { innerPadding ->
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
            ) {
                if (useNavigationRail) {
                    NavigationRail {
                        tabs.forEachIndexed { index, tab ->
                            val selected = selectedTabIndex == index
                            NavigationRailItem(
                                selected = selected,
                                onClick = { selectedTabIndex = index },
                                icon = {
                                    Icon(
                                        imageVector = if (selected) tab.selectedIcon else tab.unselectedIcon,
                                        contentDescription = tab.title
                                    )
                                },
                                label = { Text(tab.title) },
                                modifier = Modifier.testTag(tab.testTag)
                            )
                        }
                    }
                }

                when (tabs[selectedTabIndex]) {
                    SolverTab.Engine -> DashboardScreen(
                        permissions = permissions,
                        overlayRunning = overlayRunning,
                        solverState = solverState,
                        lastLivePlan = lastLivePlan,
                        config = config,
                        onRequestOverlayPermission = onRequestOverlay,
                        onRequestAccessibilityPermission = onRequestAccessibility,
                        onRequestNotificationPermission = {
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                                notificationLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                            }
                        },
                        onToggleOverlay = { viewModel.toggleOverlayService() },
                        onRecenterOverlay = { viewModel.recenterOverlay() },
                        onOpenPracticeLab = { selectedTabIndex = 1 }
                    )

                    SolverTab.Lab -> CalibrationLabScreen(
                        practiceBoard = practiceBoard,
                        labBitmap = labBitmap,
                        labPlan = labPlan,
                        isAnalyzingLab = isAnalyzingLab,
                        labStepPreview = labStepPreview,
                        labError = labError,
                        config = config,
                        onTapPracticeArrow = { viewModel.tapPracticeArrow(it) },
                        onResetPracticeBoard = { viewModel.resetPracticeBoard(it) },
                        onNextPracticeBoard = { viewModel.nextPracticeBoard() },
                        onPickScreenshot = {
                            photoPickerLauncher.launch(
                                PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                            )
                        },
                        onGenerateSyntheticBoard = { viewModel.generateAndAnalyzeSyntheticScreenshot() },
                        onStepPreviewChange = { viewModel.setLabStepPreview(it) }
                    )

                    SolverTab.Tuning -> TuningSettingsScreen(
                        config = config,
                        onUpdateConfig = { transform -> viewModel.updateConfig(transform) },
                        onOpenBoxEditor = {
                            if (!viewModel.openBoxEditorOverlay()) {
                                onRequestOverlay()
                            }
                        },
                        onResetDefaults = { viewModel.resetConfigDefaults() }
                    )
                }
            }
        }
    }
}
