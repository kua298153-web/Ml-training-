package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.UploadFile
import androidx.compose.material.icons.rounded.Verified
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.data.DatasetManifest
import com.example.ui.TrainingUiState
import com.example.ui.theme.LocalStatusColors

@Composable
fun DatasetScreen(
    uiState: TrainingUiState,
    onPickDataset: () -> Unit,
    onCancelUpload: () -> Unit,
    onSelectDataset: (DatasetManifest) -> Unit,
    modifier: Modifier = Modifier
) {
    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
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
                    if (uiState.datasets.isEmpty()) {
                        Image(
                            painter = painterResource(id = R.drawable.img_empty_dataset_1798046225636),
                            contentDescription = stringResource(R.string.cd_empty_dataset),
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(155.dp)
                                .clip(RoundedCornerShape(14.dp)),
                            contentScale = ContentScale.Crop
                        )
                    }

                    Text("Dataset Ingestion & Leakage Guard", style = MaterialTheme.typography.titleMedium)
                    Text(
                        text = "Files stream directly from storage in bounded chunks (max 250 MB). Splits are grouped by USUBJID, and split/ID/outcome/future columns are automatically excluded.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )

                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        RequirementBadge("USUBJID (Group)")
                        RequirementBadge("PROGRESS")
                        RequirementBadge("PROGRESSDAY")
                    }

                    val upload = uiState.uploadProgress
                    if (upload != null) {
                        Surface(
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(12.dp),
                            color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f)
                        ) {
                            Column(
                                modifier = Modifier.padding(12.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Text(
                                    text = "Uploading ${upload.filename} (${(upload.fraction * 100).toInt()}%)",
                                    style = MaterialTheme.typography.labelLarge
                                )
                                LinearProgressIndicator(
                                    progress = { upload.fraction },
                                    modifier = Modifier.fillMaxWidth().testTag("upload_progress_bar")
                                )
                                OutlinedButton(
                                    onClick = onCancelUpload,
                                    modifier = Modifier.testTag("cancel_upload_button")
                                ) {
                                    Icon(Icons.Rounded.Close, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(Modifier.width(6.dp))
                                    Text("Cancel Upload")
                                }
                            }
                        }
                    } else {
                        Button(
                            onClick = onPickDataset,
                            enabled = !uiState.isBusy,
                            modifier = Modifier.fillMaxWidth().testTag("upload_dataset_button"),
                            contentPadding = PaddingValues(vertical = 12.dp)
                        ) {
                            Icon(Icons.Rounded.UploadFile, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(8.dp))
                            Text(stringResource(R.string.action_upload_dataset))
                        }
                    }
                }
            }
        }

        uiState.selectedDataset?.let { ds ->
            item { DatasetValidationCard(dataset = ds) }
        }

        if (uiState.datasets.isNotEmpty()) {
            item {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Icon(Icons.Rounded.Shield, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(16.dp))
                    Text("Immutable Dataset Registry (${uiState.datasets.size})", style = MaterialTheme.typography.titleSmall)
                }
            }

            items(uiState.datasets, key = { it.datasetId }) { ds ->
                val isSelected = ds.datasetId == uiState.selectedDataset?.datasetId
                OutlinedCard(
                    onClick = { onSelectDataset(ds) },
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(14.dp),
                    border = BorderStroke(
                        width = if (isSelected) 2.dp else 1.dp,
                        color = if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant
                    ),
                    colors = CardDefaults.outlinedCardColors(
                        containerColor = if (isSelected) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.25f)
                        else MaterialTheme.colorScheme.surface
                    )
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(ds.extractedCsvName, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(ds.datasetId, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                            Text(
                                text = "${ds.validation.nUniquePatients} patients • ${ds.validation.validRows} rows • ${ds.validation.nFeatures} features",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        if (isSelected) {
                            Icon(Icons.Rounded.CheckCircle, contentDescription = "Selected dataset", tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(22.dp))
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun RequirementBadge(text: String) {
    Surface(shape = RoundedCornerShape(8.dp), color = MaterialTheme.colorScheme.surfaceVariant) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
        )
    }
}

@Composable
private fun DatasetValidationCard(dataset: DatasetManifest) {
    val v = dataset.validation
    val statusColors = LocalStatusColors.current

    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
    ) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Icon(Icons.Rounded.Verified, contentDescription = null, tint = statusColors.completedFg, modifier = Modifier.size(20.dp))
                Column {
                    Text("Cohort & Target Validation", style = MaterialTheme.typography.titleMedium)
                    Text(dataset.datasetId, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                }
            }

            v.groupingWarning?.let { warn ->
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(10.dp),
                    color = statusColors.pausedBg
                ) {
                    Row(modifier = Modifier.padding(10.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Icon(Icons.Rounded.WarningAmber, contentDescription = null, tint = statusColors.pausedFg, modifier = Modifier.size(18.dp))
                        Text(warn, style = MaterialTheme.typography.bodySmall, color = statusColors.pausedFg)
                    }
                }
            }

            // Distinct Patients vs Observations KPI Grid
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                StatTile("Patients", "${if (v.nUniquePatients > 0) v.nUniquePatients else v.validRows}", Modifier.weight(1f))
                StatTile("Rows/Obs", "${v.validRows}", Modifier.weight(1f))
                StatTile("Landmarks", "${v.nLandmarks}", Modifier.weight(1f))
            }
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                StatTile("Events (1)", "${if (v.nEvents > 0) v.nEvents else v.progressPositiveCount}", Modifier.weight(1f))
                StatTile("Censored (0)", "${if (v.nCensored > 0) v.nCensored else v.progressNegativeCount}", Modifier.weight(1f))
                StatTile("Dup Dropped", "${v.nDuplicateRowsRemoved}", Modifier.weight(1f))
            }

            // Observation-level PROGRESS balance bar
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                val progFrac = v.progressRate.toFloat().coerceIn(0.01f, 0.99f)
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text(
                        text = "Patient Events: ${v.nPatientEvents} (${(v.patientProgressRate * 100).toInt()}%)",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.secondary,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        text = "Obs Events: ${(v.progressRate * 100).toInt()}%",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
                Row(modifier = Modifier.fillMaxWidth().height(10.dp).clip(RoundedCornerShape(6.dp))) {
                    Box(modifier = Modifier.weight(progFrac).height(10.dp).background(MaterialTheme.colorScheme.secondary))
                    Box(modifier = Modifier.weight((1f - progFrac).coerceAtLeast(0.01f)).height(10.dp).background(MaterialTheme.colorScheme.primary))
                }
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

            Text(
                text = "Predictors: ${v.nFeatures} (${v.nNumericFeatures} num, ${v.nCategoricalFeatures} cat) • Patient ID: ${v.patientIdCol ?: "Row Fallback"} • Split Col: ${v.splitCol ?: "Auto 80/20"}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Text(
                text = "PROGRESSDAY: min ${v.progressdayMin.toInt()}d • median ${v.progressdayMedian.toInt()}d • max ${v.progressdayMax.toInt()}d",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            if (v.excludedColumns.isNotEmpty()) {
                val preview = v.excludedColumns.take(8).joinToString(", ") { "${it.column} (${it.reason})" }
                Text(
                    text = "Leakage-excluded columns: $preview" +
                        if (v.excludedColumns.size > 8) " +${v.excludedColumns.size - 8} more" else "",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary
                )
            }
            if (dataset.sha256.isNotEmpty()) {
                Text("SHA-256: ${dataset.sha256.take(16)}…", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
private fun StatTile(label: String, value: String, modifier: Modifier = Modifier) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(10.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.65f)
    ) {
        Column(modifier = Modifier.padding(10.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Text(text = value, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            Text(text = label, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}
