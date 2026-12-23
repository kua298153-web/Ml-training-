package com.example

import android.app.Application
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Assessment
import androidx.compose.material.icons.outlined.CloudQueue
import androidx.compose.material.icons.outlined.Dataset
import androidx.compose.material.icons.outlined.PlayCircle
import androidx.compose.material.icons.rounded.Assessment
import androidx.compose.material.icons.rounded.CloudQueue
import androidx.compose.material.icons.rounded.Dataset
import androidx.compose.material.icons.rounded.PlayCircle
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.data.ReportFormat
import com.example.ui.AppDestination
import com.example.ui.TrainingViewModel
import com.example.ui.components.FeedbackBannerCard
import com.example.ui.screens.BackendScreen
import com.example.ui.screens.DatasetScreen
import com.example.ui.screens.ResultsScreen
import com.example.ui.screens.TrainScreen
import com.example.ui.theme.NovartisMLTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            NovartisMLTheme {
                NovartisMLManagerApp()
            }
        }
    }
}

private data class NavItem(
    val destination: AppDestination,
    val labelRes: Int,
    val selectedIcon: ImageVector,
    val unselectedIcon: ImageVector,
    val testTag: String
)

private val navItems = listOf(
    NavItem(
        destination = AppDestination.TRAIN,
        labelRes = R.string.nav_train,
        selectedIcon = Icons.Rounded.PlayCircle,
        unselectedIcon = Icons.Outlined.PlayCircle,
        testTag = "nav_train"
    ),
    NavItem(
        destination = AppDestination.DATASET,
        labelRes = R.string.nav_dataset,
        selectedIcon = Icons.Rounded.Dataset,
        unselectedIcon = Icons.Outlined.Dataset,
        testTag = "nav_dataset"
    ),
    NavItem(
        destination = AppDestination.RESULTS,
        labelRes = R.string.nav_results,
        selectedIcon = Icons.Rounded.Assessment,
        unselectedIcon = Icons.Outlined.Assessment,
        testTag = "nav_results"
    ),
    NavItem(
        destination = AppDestination.BACKEND,
        labelRes = R.string.nav_backend,
        selectedIcon = Icons.Rounded.CloudQueue,
        unselectedIcon = Icons.Outlined.CloudQueue,
        testTag = "nav_backend"
    )
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NovartisMLManagerApp(
    viewModel: TrainingViewModel = viewModel(
        factory = TrainingViewModel.Factory(
            LocalContext.current.applicationContext as Application
        )
    )
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current

    var pendingReportFormat by remember { mutableStateOf(ReportFormat.PDF) }
    var pendingScriptLabel by remember { mutableStateOf("script.py") }
    var pendingScriptContent by remember { mutableStateOf("") }

    val datasetPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) viewModel.uploadDataset(uri)
    }
    val saveModelLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/octet-stream")
    ) { uri ->
        if (uri != null) viewModel.saveModelTo(uri)
    }
    val saveReportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("*/*")
    ) { uri ->
        if (uri != null) viewModel.saveReportTo(uri, pendingReportFormat)
    }
    val saveScriptLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("text/x-python")
    ) { uri ->
        if (uri != null && pendingScriptContent.isNotEmpty()) {
            viewModel.saveRawScriptTo(uri, pendingScriptContent, pendingScriptLabel)
        }
    }

    // Back from secondary tabs returns to Train
    BackHandler(enabled = uiState.selectedTab != AppDestination.TRAIN) {
        viewModel.selectTab(AppDestination.TRAIN)
    }

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val useRail = maxWidth >= 600.dp

        Scaffold(
            contentWindowInsets = WindowInsets.safeDrawing,
            containerColor = MaterialTheme.colorScheme.background,
            topBar = {
                TopAppBar(
                    title = {
                        Column {
                            Text(
                                text = stringResource(R.string.top_bar_title),
                                style = MaterialTheme.typography.titleLarge
                            )
                            Text(
                                text = stringResource(R.string.project_subtitle),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    },
                    actions = {
                        if (uiState.isConnected) {
                            IconButton(
                                onClick = { viewModel.refreshLists() },
                                enabled = !uiState.isBusy,
                                modifier = Modifier.testTag("top_refresh_button")
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Refresh,
                                    contentDescription = stringResource(R.string.cd_refresh_runs)
                                )
                            }
                        }
                    },
                    colors = TopAppBarDefaults.topAppBarColors(
                        containerColor = MaterialTheme.colorScheme.background,
                        titleContentColor = MaterialTheme.colorScheme.onBackground
                    )
                )
            },
            bottomBar = {
                if (!useRail) {
                    NavigationBar(containerColor = MaterialTheme.colorScheme.surface) {
                        navItems.forEach { item ->
                            val selected = uiState.selectedTab == item.destination
                            NavigationBarItem(
                                selected = selected,
                                onClick = { viewModel.selectTab(item.destination) },
                                icon = {
                                    Icon(
                                        imageVector = if (selected) item.selectedIcon else item.unselectedIcon,
                                        contentDescription = stringResource(item.labelRes),
                                        modifier = Modifier.size(22.dp)
                                    )
                                },
                                label = { Text(stringResource(item.labelRes)) },
                                modifier = Modifier.testTag(item.testTag)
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
                if (useRail) {
                    NavigationRail(containerColor = MaterialTheme.colorScheme.surface) {
                        navItems.forEach { item ->
                            val selected = uiState.selectedTab == item.destination
                            NavigationRailItem(
                                selected = selected,
                                onClick = { viewModel.selectTab(item.destination) },
                                icon = {
                                    Icon(
                                        imageVector = if (selected) item.selectedIcon else item.unselectedIcon,
                                        contentDescription = stringResource(item.labelRes)
                                    )
                                },
                                label = { Text(stringResource(item.labelRes)) },
                                modifier = Modifier.testTag(item.testTag)
                            )
                        }
                    }
                }

                Box(
                    modifier = Modifier.weight(1f).fillMaxSize(),
                    contentAlignment = Alignment.TopCenter
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .widthIn(max = 760.dp)
                    ) {
                        if (uiState.isBusy) {
                            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                        }
                        FeedbackBannerCard(
                            banner = uiState.feedbackBanner,
                            onDismiss = { viewModel.dismissBanner() },
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp)
                        )

                        when (uiState.selectedTab) {
                            AppDestination.TRAIN -> TrainScreen(
                                uiState = uiState,
                                onOpenBackend = { viewModel.selectTab(AppDestination.BACKEND) },
                                onOpenDataset = { viewModel.selectTab(AppDestination.DATASET) },
                                onChangeFolds = viewModel::updateCvFolds,
                                onStartTraining = viewModel::startNewTraining,
                                onPauseTraining = viewModel::pauseActiveRun,
                                onResumeTraining = viewModel::resumeActiveRun,
                                onStopTraining = viewModel::stopActiveRun,
                                onDownloadModel = { runId ->
                                    saveModelLauncher.launch("novartis_best_$runId.joblib")
                                },
                                onDownloadReport = { runId, fmt ->
                                    pendingReportFormat = fmt
                                    saveReportLauncher.launch("novartis_report_$runId.${fmt.extension}")
                                },
                                onLogsCopied = { viewModel.showInfo("Training logs copied to clipboard.") }
                            )

                            AppDestination.DATASET -> DatasetScreen(
                                uiState = uiState,
                                onPickDataset = {
                                    datasetPicker.launch(
                                        arrayOf(
                                            "text/csv",
                                            "text/comma-separated-values",
                                            "application/zip",
                                            "application/x-zip-compressed",
                                            "*/*"
                                        )
                                    )
                                },
                                onCancelUpload = viewModel::cancelUpload,
                                onSelectDataset = { ds ->
                                    viewModel.selectDataset(ds)
                                    viewModel.showInfo("Selected ${ds.datasetId}.")
                                }
                            )

                            AppDestination.RESULTS -> ResultsScreen(
                                uiState = uiState,
                                onSelectRun = { run -> viewModel.selectRun(run, jumpToTrain = false) },
                                onDownloadModel = { runId ->
                                    saveModelLauncher.launch("novartis_best_$runId.joblib")
                                },
                                onDownloadReport = { runId, fmt ->
                                    pendingReportFormat = fmt
                                    saveReportLauncher.launch("novartis_report_$runId.${fmt.extension}")
                                }
                            )

                            AppDestination.BACKEND -> BackendScreen(
                                uiState = uiState,
                                onServerUrlChange = viewModel::updateServerUrl,
                                onApiTokenChange = viewModel::updateApiToken,
                                onConnect = { viewModel.connect() },
                                onDisconnect = { viewModel.disconnect() },
                                onRefresh = { viewModel.refreshLists() },
                                onLoadScript = { resId ->
                                    context.resources.openRawResource(resId).bufferedReader().use { it.readText() }
                                },
                                onSaveScript = { filename, code ->
                                    pendingScriptLabel = filename
                                    pendingScriptContent = code
                                    saveScriptLauncher.launch(filename)
                                },
                                onCopiedMessage = { msg -> viewModel.showInfo(msg) }
                            )
                        }
                    }
                }
            }
        }
    }
}
