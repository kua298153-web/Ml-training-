package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Assessment
import androidx.compose.material.icons.rounded.EmojiEvents
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.MonitorHeart
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.data.ClassificationMetric
import com.example.data.ReportFormat
import com.example.data.SurvivalMetric
import com.example.data.TrainingRunState
import com.example.ui.TrainingUiState
import com.example.ui.components.HorizontalMetricBar
import com.example.ui.components.RunStatusBadge
import java.util.Locale

@Composable
fun ResultsScreen(
    uiState: TrainingUiState,
    onSelectRun: (TrainingRunState) -> Unit,
    onDownloadModel: (String) -> Unit,
    onDownloadReport: (String, ReportFormat) -> Unit,
    modifier: Modifier = Modifier
) {
    val activeRun = uiState.activeRun

    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        if (activeRun == null) {
            item {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(18.dp),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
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
                            imageVector = Icons.Rounded.Assessment,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(40.dp)
                        )
                        Text("No Training Results Yet", style = MaterialTheme.typography.titleMedium)
                        Text(
                            text = "Start a training run to compare XGBoost, Random Forest, Logistic Regression, CoxPH, and Random Survival Forest models.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        } else {
            // Winner summary cards
            activeRun.bestModels?.let { best ->
                item {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        best.bestClassifier?.let { clf ->
                            WinnerCard(
                                title = "Best Classifier",
                                subtitle = "PROGRESS",
                                modelName = clf.model,
                                primaryMetric = "ROC-AUC ${fmt4(clf.rocAuc)}",
                                accent = MaterialTheme.colorScheme.primary,
                                container = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f),
                                modifier = Modifier.weight(1f)
                            )
                        }
                        best.bestSurvival?.let { surv ->
                            WinnerCard(
                                title = "Best Survival",
                                subtitle = "PROGRESSDAY",
                                modelName = surv.model,
                                primaryMetric = "C-index ${fmt4(surv.cIndex)}",
                                accent = MaterialTheme.colorScheme.secondary,
                                container = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.45f),
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }
                }
            }

            if (activeRun.isCompleted) {
                item {
                    CompletedDownloadsCard(
                        run = activeRun,
                        enabled = !uiState.isBusy && uiState.isConnected,
                        onDownloadModel = { onDownloadModel(activeRun.runId) },
                        onDownloadReport = { fmt -> onDownloadReport(activeRun.runId, fmt) }
                    )
                }
            }

            // Classification Leaderboard
            if (activeRun.classificationResults.isNotEmpty()) {
                item {
                    val sorted = activeRun.classificationResults.values
                        .sortedWith(compareByDescending<ClassificationMetric> { it.rocAuc }.thenBy { it.brierScore })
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
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Assessment,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(20.dp)
                                )
                                Text("Progression Classifiers (PROGRESS)", style = MaterialTheme.typography.titleMedium)
                            }
                            sorted.forEachIndexed { idx, m ->
                                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Text(
                                            text = "${idx + 1}. ${m.model}",
                                            style = MaterialTheme.typography.titleSmall,
                                            fontWeight = if (idx == 0) FontWeight.Bold else FontWeight.Medium
                                        )
                                        if (idx == 0) {
                                            Surface(
                                                shape = RoundedCornerShape(6.dp),
                                                color = MaterialTheme.colorScheme.primaryContainer
                                            ) {
                                                Text(
                                                    text = "BEST",
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                                                    fontWeight = FontWeight.Bold,
                                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                                )
                                            }
                                        }
                                    }
                                    HorizontalMetricBar(
                                        label = "ROC-AUC",
                                        valueText = fmt4(m.rocAuc),
                                        fraction = m.rocAuc.toFloat(),
                                        color = MaterialTheme.colorScheme.primary
                                    )
                                    Text(
                                        text = "PR-AUC ${fmt4(m.prAuc)}  •  F1 ${fmt4(m.f1)}  •  BalAcc ${fmt4(m.balancedAccuracy)}  •  Brier ${fmt4(m.brierScore)}",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                if (idx < sorted.lastIndex) {
                                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                                }
                            }
                        }
                    }
                }
            }

            // Survival Leaderboard & Risk Stratification
            if (activeRun.survivalResults.isNotEmpty()) {
                item {
                    val sorted = activeRun.survivalResults.values
                        .sortedWith(compareByDescending<SurvivalMetric> { it.cIndex }.thenBy { it.eventDayMae })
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
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.MonitorHeart,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.secondary,
                                    modifier = Modifier.size(20.dp)
                                )
                                Text("Survival & Risk Models (PROGRESSDAY)", style = MaterialTheme.typography.titleMedium)
                            }
                            sorted.forEachIndexed { idx, s ->
                                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Text(
                                            text = "${idx + 1}. ${s.model}",
                                            style = MaterialTheme.typography.titleSmall,
                                            fontWeight = if (idx == 0) FontWeight.Bold else FontWeight.Medium
                                        )
                                        Text(
                                            text = "MAE ${String.format(Locale.US, "%.1f", s.eventDayMae)}d",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                    HorizontalMetricBar(
                                        label = "Harrell C-index",
                                        valueText = fmt4(s.cIndex),
                                        fraction = s.cIndex.toFloat(),
                                        color = MaterialTheme.colorScheme.secondary
                                    )
                                    HorizontalMetricBar(
                                        label = "High-Risk Tertile Prog Rate",
                                        valueText = "${(s.highRiskTertileProgRate * 100).toInt()}%",
                                        fraction = s.highRiskTertileProgRate.toFloat(),
                                        color = MaterialTheme.colorScheme.secondary.copy(alpha = 0.78f)
                                    )
                                    HorizontalMetricBar(
                                        label = "Low-Risk Tertile Prog Rate",
                                        valueText = "${(s.lowRiskTertileProgRate * 100).toInt()}%",
                                        fraction = s.lowRiskTertileProgRate.toFloat(),
                                        color = MaterialTheme.colorScheme.tertiary
                                    )
                                }
                                if (idx < sorted.lastIndex) {
                                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                                }
                            }
                        }
                    }
                }
            }
        }

        // Experiment History
        if (uiState.runs.isNotEmpty()) {
            item {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.History,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(18.dp)
                    )
                    Text("Experiment History (${uiState.runs.size})", style = MaterialTheme.typography.titleSmall)
                }
            }

            items(uiState.runs, key = { it.runId }) { run ->
                val isSelected = run.runId == activeRun?.runId
                OutlinedCard(
                    onClick = { onSelectRun(run) },
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(14.dp),
                    border = BorderStroke(
                        width = if (isSelected) 2.dp else 1.dp,
                        color = if (isSelected) MaterialTheme.colorScheme.primary
                        else MaterialTheme.colorScheme.outlineVariant
                    )
                ) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = run.runId,
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.primary
                            )
                            RunStatusBadge(status = run.status)
                        }
                        Text(
                            text = "Dataset: ${run.datasetId}  •  ${run.progressPct.toInt()}%  •  ${run.checkpoints.size} ckpts",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Text(
                            text = "Updated: ${run.updatedAt}",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun WinnerCard(
    title: String,
    subtitle: String,
    modelName: String,
    primaryMetric: String,
    accent: Color,
    container: Color,
    modifier: Modifier = Modifier
) {
    Card(
        modifier = modifier,
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = container),
        border = BorderStroke(1.dp, accent.copy(alpha = 0.35f))
    ) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                Icon(Icons.Rounded.EmojiEvents, contentDescription = null, tint = accent, modifier = Modifier.size(16.dp))
                Text(title, style = MaterialTheme.typography.labelMedium, color = accent, fontWeight = FontWeight.Bold)
            }
            Text(subtitle, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.height(2.dp))
            Text(modelName, style = MaterialTheme.typography.titleSmall, maxLines = 2)
            Text(primaryMetric, style = MaterialTheme.typography.labelLarge, color = accent, fontWeight = FontWeight.Bold)
        }
    }
}

private fun fmt4(v: Double): String = String.format(Locale.US, "%.4f", v)
