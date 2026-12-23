package com.example.ui.screens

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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.DataObject
import androidx.compose.material.icons.rounded.Dataset
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PictureAsPdf
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Remove
import androidx.compose.material.icons.rounded.Restore
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.Terminal
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.data.ReportFormat
import com.example.data.TrainingRunState
import com.example.ui.TrainingUiState
import com.example.ui.components.ClinicalHeroBanner
import com.example.ui.components.ProgressRing
import com.example.ui.components.RunStatusBadge
import com.example.ui.theme.ConsoleAccent
import com.example.ui.theme.ConsoleBackground
import com.example.ui.theme.ConsoleText
import com.example.ui.theme.JetBrainsMonoFamily
import com.example.ui.theme.LocalStatusColors

@Composable
fun TrainScreen(
    uiState: TrainingUiState,
    onOpenBackend: () -> Unit,
    onOpenDataset: () -> Unit,
    onChangeFolds: (Int) -> Unit,
    onStartTraining: () -> Unit,
    onPauseTraining: () -> Unit,
    onResumeTraining: () -> Unit,
    onStopTraining: () -> Unit,
    onDownloadModel: (String) -> Unit,
    onDownloadReport: (String, ReportFormat) -> Unit,
    onLogsCopied: () -> Unit,
    modifier: Modifier = Modifier
) {
    val activeRun = uiState.activeRun
    val status = activeRun?.status ?: "IDLE"
    val clipboard = LocalClipboardManager.current

    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        item {
            ClinicalHeroBanner(
                connectionState = uiState.connectionState,
                onConfigureClick = onOpenBackend
            )
        }

        // Active dataset & CV fold configuration
        item {
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(18.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Dataset,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(20.dp)
                            )
                            Text("Active Cohort", style = MaterialTheme.typography.titleMedium)
                        }
                        FilledTonalButton(
                            onClick = onOpenDataset,
                            modifier = Modifier.testTag("change_dataset_button"),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                        ) {
                            Text(
                                text = if (uiState.selectedDataset == null) "Select" else "Change",
                                style = MaterialTheme.typography.labelLarge
                            )
                        }
                    }

                    val ds = uiState.selectedDataset
                    if (ds == null) {
                        Text(
                            text = "No validated dataset selected. Upload a CSV or ZIP containing PROGRESS and PROGRESSDAY.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    } else {
                        Surface(
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(12.dp),
                            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f)
                        ) {
                            Column(
                                modifier = Modifier.padding(12.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                Text(
                                    text = ds.extractedCsvName,
                                    style = MaterialTheme.typography.titleSmall,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = "${if (ds.validation.nUniquePatients > 0) ds.validation.nUniquePatients else ds.validation.validRows} patients • ${ds.validation.validRows} rows • ${ds.validation.nFeatures} features • median ${ds.validation.progressdayMedian.toInt()}d",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }

                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column {
                            Text("Stratified CV Folds", style = MaterialTheme.typography.titleSmall)
                            Text(
                                "Checkpoint saved after every fold & RF chunk",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            IconButton(
                                onClick = { onChangeFolds(uiState.cvFolds - 1) },
                                enabled = uiState.cvFolds > 2 && !(activeRun?.isActive ?: false),
                                modifier = Modifier.testTag("cv_folds_decrement")
                            ) {
                                Icon(Icons.Rounded.Remove, contentDescription = "Decrease CV folds")
                            }
                            Text(
                                text = "${uiState.cvFolds}",
                                style = MaterialTheme.typography.titleMedium,
                                modifier = Modifier.padding(horizontal = 4.dp).testTag("cv_folds_value")
                            )
                            IconButton(
                                onClick = { onChangeFolds(uiState.cvFolds + 1) },
                                enabled = uiState.cvFolds < 10 && !(activeRun?.isActive ?: false),
                                modifier = Modifier.testTag("cv_folds_increment")
                            ) {
                                Icon(Icons.Rounded.Add, contentDescription = "Increase CV folds")
                            }
                        }
                    }
                }
            }
        }

        // Training Control & Live Progress Card
        item {
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(18.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("Training Execution", style = MaterialTheme.typography.titleMedium)
                        RunStatusBadge(status = status)
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(16.dp)
                    ) {
                        ProgressRing(
                            progressPct = activeRun?.progressPct ?: 0.0,
                            status = status
                        )
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Text(
                                text = activeRun?.currentStage?.ifBlank { "Ready to start" } ?: "No active training run",
                                style = MaterialTheme.typography.titleSmall,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = "Model: ${activeRun?.currentModel ?: "—"}",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Text(
                                text = "Fold: ${activeRun?.currentFold ?: "—"}  •  Checkpoints: ${activeRun?.checkpoints?.size ?: 0}",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            if (activeRun != null) {
                                Text(
                                    text = activeRun.runId,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.primary
                                )
                            }
                        }
                    }

                    // Primary Start / Pause / Resume / Stop Row
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Button(
                            onClick = onStartTraining,
                            enabled = !uiState.isBusy && uiState.isConnected && uiState.selectedDataset != null && !(activeRun?.isActive ?: false),
                            modifier = Modifier.weight(1f).testTag("start_training_button"),
                            contentPadding = PaddingValues(vertical = 12.dp)
                        ) {
                            Icon(Icons.Rounded.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(4.dp))
                            Text(stringResource(R.string.action_start))
                        }

                        OutlinedButton(
                            onClick = onPauseTraining,
                            enabled = !uiState.isBusy && (activeRun?.canPause == true),
                            modifier = Modifier.weight(1f).testTag("pause_training_button"),
                            contentPadding = PaddingValues(vertical = 12.dp)
                        ) {
                            Icon(Icons.Rounded.Pause, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(4.dp))
                            Text(stringResource(R.string.action_pause))
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        FilledTonalButton(
                            onClick = onResumeTraining,
                            enabled = !uiState.isBusy && (activeRun?.canResume == true),
                            modifier = Modifier.weight(1f).testTag("resume_training_button"),
                            contentPadding = PaddingValues(vertical = 12.dp)
                        ) {
                            Icon(Icons.Rounded.Restore, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(4.dp))
                            Text(stringResource(R.string.action_resume))
                        }

                        OutlinedButton(
                            onClick = onStopTraining,
                            enabled = !uiState.isBusy && (activeRun?.canStop == true),
                            modifier = Modifier.weight(1f).testTag("stop_training_button"),
                            colors = ButtonDefaults.outlinedButtonColors(
                                contentColor = MaterialTheme.colorScheme.error
                            ),
                            border = BorderStroke(
                                1.dp,
                                if (activeRun?.canStop == true) MaterialTheme.colorScheme.error.copy(alpha = 0.6f)
                                else MaterialTheme.colorScheme.outlineVariant
                            ),
                            contentPadding = PaddingValues(vertical = 12.dp)
                        ) {
                            Icon(Icons.Rounded.Stop, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(4.dp))
                            Text(stringResource(R.string.action_stop))
                        }
                    }

                    activeRun?.error?.let { err ->
                        Surface(
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(10.dp),
                            color = MaterialTheme.colorScheme.errorContainer
                        ) {
                            Text(
                                text = err,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.error,
                                modifier = Modifier.padding(10.dp)
                            )
                        }
                    }
                }
            }
        }

        // Download best model & report card when completed
        if (activeRun != null && activeRun.isCompleted) {
            item {
                CompletedDownloadsCard(
                    run = activeRun,
                    enabled = !uiState.isBusy && uiState.isConnected,
                    onDownloadModel = { onDownloadModel(activeRun.runId) },
                    onDownloadReport = { fmt -> onDownloadReport(activeRun.runId, fmt) }
                )
            }
        }

        // Live Console Card
        item {
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(18.dp),
                colors = CardDefaults.cardColors(containerColor = ConsoleBackground)
            ) {
                Column(modifier = Modifier.padding(14.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Terminal,
                                contentDescription = null,
                                tint = ConsoleAccent,
                                modifier = Modifier.size(18.dp)
                            )
                            Text(
                                text = "Live Training Logs",
                                style = MaterialTheme.typography.titleSmall,
                                color = ConsoleText
                            )
                        }
                        IconButton(
                            onClick = {
                                val text = activeRun?.logs?.joinToString("\n").orEmpty()
                                if (text.isNotEmpty()) {
                                    clipboard.setText(AnnotatedString(text))
                                    onLogsCopied()
                                }
                            },
                            enabled = !activeRun?.logs.isNullOrEmpty()
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.ContentCopy,
                                contentDescription = stringResource(R.string.cd_copy_logs),
                                tint = ConsoleText.copy(alpha = 0.8f),
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }

                    Spacer(Modifier.height(6.dp))
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(ConsoleBackground)
                            .padding(vertical = 4.dp)
                    ) {
                        val logs = activeRun?.logs.orEmpty()
                        if (logs.isEmpty()) {
                            Text(
                                text = "Waiting for training run output…\nCheckpoints and cross-validation metrics will stream here every 2s.",
                                fontFamily = JetBrainsMonoFamily,
                                style = MaterialTheme.typography.labelSmall,
                                color = ConsoleText.copy(alpha = 0.55f)
                            )
                        } else {
                            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                logs.takeLast(14).forEach { line ->
                                    Text(
                                        text = line,
                                        fontFamily = JetBrainsMonoFamily,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = if (line.contains("ERROR")) MaterialTheme.colorScheme.error
                                        else if (line.contains("Completed!")) ConsoleAccent
                                        else ConsoleText
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun CompletedDownloadsCard(
    run: TrainingRunState,
    enabled: Boolean,
    onDownloadModel: () -> Unit,
    onDownloadReport: (ReportFormat) -> Unit,
    modifier: Modifier = Modifier
) {
    val statusColors = LocalStatusColors.current
    Card(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(containerColor = statusColors.completedBg.copy(alpha = 0.5f)),
        border = BorderStroke(1.dp, statusColors.completedFg.copy(alpha = 0.35f))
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
                    imageVector = Icons.Rounded.CheckCircle,
                    contentDescription = null,
                    tint = statusColors.completedFg,
                    modifier = Modifier.size(20.dp)
                )
                Text(
                    text = "Best Artifacts Ready",
                    style = MaterialTheme.typography.titleMedium,
                    color = statusColors.completedFg
                )
            }

            run.bestModels?.let { best ->
                best.bestClassifier?.let {
                    Text(
                        text = "Classifier: ${it.model} (ROC-AUC ${it.rocAuc})",
                        style = MaterialTheme.typography.bodySmall
                    )
                }
                best.bestSurvival?.let {
                    Text(
                        text = "Survival: ${it.model} (C-index ${it.cIndex})",
                        style = MaterialTheme.typography.bodySmall
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Button(
                    onClick = onDownloadModel,
                    enabled = enabled,
                    modifier = Modifier.weight(1f).testTag("download_model_button"),
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 10.dp)
                ) {
                    Icon(Icons.Rounded.Download, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Model", maxLines = 1)
                }
                FilledTonalButton(
                    onClick = { onDownloadReport(ReportFormat.PDF) },
                    enabled = enabled,
                    modifier = Modifier.weight(1f).testTag("download_pdf_button"),
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 10.dp)
                ) {
                    Icon(Icons.Rounded.PictureAsPdf, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("PDF", maxLines = 1)
                }
                OutlinedButton(
                    onClick = { onDownloadReport(ReportFormat.JSON) },
                    enabled = enabled,
                    modifier = Modifier.weight(1f).testTag("download_json_button"),
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 10.dp)
                ) {
                    Icon(Icons.Rounded.DataObject, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("JSON", maxLines = 1)
                }
            }
        }
    }
}
