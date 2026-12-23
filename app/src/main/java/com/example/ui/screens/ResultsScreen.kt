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
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.MonitorHeart
import androidx.compose.material.icons.rounded.VerifiedUser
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
import com.example.ui.theme.LocalStatusColors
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
    val statusColors = LocalStatusColors.current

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
                        modifier = Modifier.fillMaxWidth().padding(24.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(Icons.Rounded.Assessment, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(40.dp))
                        Text("No Training Results Yet", style = MaterialTheme.typography.titleMedium)
                        Text(
                            text = "Run patient-grouped validation to evaluate classifiers and survival models on genuinely unseen patients.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        } else {
            // Split Isolation Verification Pill Card
            activeRun.splitSummary?.let { sp ->
                item {
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(14.dp),
                        colors = CardDefaults.cardColors(containerColor = statusColors.completedBg.copy(alpha = 0.45f)),
                        border = BorderStroke(1.dp, statusColors.completedFg.copy(alpha = 0.35f))
                    ) {
                        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                Icon(Icons.Rounded.VerifiedUser, contentDescription = null, tint = statusColors.completedFg, modifier = Modifier.size(18.dp))
                                Text(
                                    text = "Patient Isolation Verified (Overlap: ${sp.patientOverlapCount})",
                                    style = MaterialTheme.typography.titleSmall,
                                    color = statusColors.completedFg
                                )
                            }
                            Text(
                                text = "Train: ${sp.trainPatients} pts (${sp.trainRows} rows) • Unseen Test: ${sp.testPatients} pts (${sp.testRows} rows) • ${sp.nCvFolds}-fold grouped CV",
                                style = MaterialTheme.typography.bodySmall
                            )
                            if (sp.standardHorizonsDays.isNotEmpty()) {
                                Text(
                                    text = "Standardized horizons: ${sp.standardHorizonsDays.joinToString("d, ") { it.toInt().toString() }}d (τ=${sp.tauDays.toInt()}d)",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                }
            }

            // Winner summary cards (distinguishing CV vs Unseen Test)
            activeRun.bestModels?.let { best ->
                item {
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        best.bestClassifier?.let { clf ->
                            val primary = if (clf.testRocAuc != null) "Test AUC ${fmt4(clf.testRocAuc)}" else "CV AUC ${fmt4(clf.rocAuc)}"
                            WinnerCard(
                                title = "Best Classifier",
                                subtitle = "PROGRESS (${clf.testPatientCount ?: 0} test pts)",
                                modelName = clf.model,
                                primaryMetric = primary,
                                accent = MaterialTheme.colorScheme.primary,
                                container = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f),
                                modifier = Modifier.weight(1f)
                            )
                        }
                        best.bestSurvival?.let { surv ->
                            val te = best.testSurvivalMetrics
                            val primary = if (te?.ipcwCIndex != null) "Test IPCW-C ${fmt4(te.ipcwCIndex)}"
                            else "CV IPCW-C ${fmt4(surv.ipcwCIndex ?: surv.cIndex)}"
                            WinnerCard(
                                title = "Best Survival",
                                subtitle = "PROGRESSDAY",
                                modelName = surv.model,
                                primaryMetric = primary,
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
                        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Icon(Icons.Rounded.Assessment, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(20.dp))
                                Text("Progression Classifiers (Grouped CV)", style = MaterialTheme.typography.titleMedium)
                            }
                            sorted.forEachIndexed { idx, m ->
                                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                    Text(
                                        text = "${idx + 1}. ${m.model}" + if (idx == 0) "  ★" else "",
                                        style = MaterialTheme.typography.titleSmall,
                                        fontWeight = if (idx == 0) FontWeight.Bold else FontWeight.Medium
                                    )
                                    HorizontalMetricBar(
                                        label = "OOF ROC-AUC" + (m.foldRocAucMean?.let { " (fold ${fmt4(it)}±${fmt4(m.foldRocAucStd ?: 0.0)})" } ?: ""),
                                        valueText = fmt4(m.rocAuc),
                                        fraction = m.rocAuc.toFloat(),
                                        color = MaterialTheme.colorScheme.primary
                                    )
                                    Text(
                                        text = "PR-AUC ${fmt4(m.prAuc)} • F1 ${fmt4(m.f1)} • BalAcc ${fmt4(m.balancedAccuracy)} • Brier ${fmt4(m.brierScore)}",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                if (idx < sorted.lastIndex) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                            }
                        }
                    }
                }
            }

            // Survival Leaderboard (Standardized IPCW C, Harrell C, Patient C, IBS, t-AUC, KM Calibration)
            if (activeRun.survivalResults.isNotEmpty()) {
                item {
                    val sorted = activeRun.survivalResults.values
                        .sortedByDescending { it.ipcwCIndex ?: it.harrellCIndex ?: it.cIndex }
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(18.dp),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
                    ) {
                        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Icon(Icons.Rounded.MonitorHeart, contentDescription = null, tint = MaterialTheme.colorScheme.secondary, modifier = Modifier.size(20.dp))
                                Text("Survival Models (Standardized S(t|x))", style = MaterialTheme.typography.titleMedium)
                            }
                            sorted.forEachIndexed { idx, s ->
                                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                    Text(
                                        text = "${idx + 1}. ${s.model}",
                                        style = MaterialTheme.typography.titleSmall,
                                        fontWeight = if (idx == 0) FontWeight.Bold else FontWeight.Medium
                                    )
                                    s.estimand?.let {
                                        Text(it, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                                    }
                                    HorizontalMetricBar(
                                        label = "IPCW (Uno) C-index / Harrell ${fmt4(s.harrellCIndex ?: s.cIndex)}",
                                        valueText = fmt4(s.ipcwCIndex ?: s.cIndex),
                                        fraction = (s.ipcwCIndex ?: s.cIndex).toFloat(),
                                        color = MaterialTheme.colorScheme.secondary
                                    )
                                    Text(
                                        text = "Pat-C ${s.patientLevelCIndex?.let(::fmt4) ?: "—"} • IBS ${s.integratedBrierScore?.let(::fmt4) ?: "—"} • RMST-MAE ${String.format(Locale.US, "%.1f", s.eventDayMae)}d",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                    if (s.timeDependentAucs.isNotEmpty()) {
                                        val taucs = s.timeDependentAucs.entries.joinToString(" • ") { (h, v) ->
                                            "${h}d:${v?.let(::fmt4) ?: "—"}"
                                        }
                                        Text("t-AUC: $taucs", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    }
                                    HorizontalMetricBar(
                                        label = "High-Risk KM Obs (${s.primaryHorizonDays?.toInt() ?: 0}d)",
                                        valueText = "${(s.highRiskTertileProgRate * 100).toInt()}%",
                                        fraction = s.highRiskTertileProgRate.toFloat(),
                                        color = MaterialTheme.colorScheme.secondary.copy(alpha = 0.78f)
                                    )
                                    HorizontalMetricBar(
                                        label = "Low-Risk KM Obs (${s.primaryHorizonDays?.toInt() ?: 0}d)",
                                        valueText = "${(s.lowRiskTertileProgRate * 100).toInt()}%",
                                        fraction = s.lowRiskTertileProgRate.toFloat(),
                                        color = MaterialTheme.colorScheme.tertiary
                                    )
                                }
                                if (idx < sorted.lastIndex) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                            }
                        }
                    }
                }
            }

            // Clinical validity disclaimer
            item {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f)
                ) {
                    Row(modifier = Modifier.padding(12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Icon(Icons.Rounded.Info, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(16.dp))
                        Text(
                            text = "Research evaluation only: predictive metrics on historical or synthetic cohorts do not establish clinical validity. Prospective external validation is required.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }

        if (uiState.runs.isNotEmpty()) {
            item {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Icon(Icons.Rounded.History, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(18.dp))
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
                        color = if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant
                    )
                ) {
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                            Text(run.runId, style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
                            RunStatusBadge(status = run.status)
                        }
                        Text(
                            text = "Dataset: ${run.datasetId} • ${run.progressPct.toInt()}% • ${run.checkpoints.size} ckpts",
                            style = MaterialTheme.typography.bodySmall,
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
