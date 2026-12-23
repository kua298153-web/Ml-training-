package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CloudDone
import androidx.compose.material.icons.rounded.Code
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Save
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.ui.ConnectionState
import com.example.ui.TrainingUiState
import com.example.ui.theme.LocalStatusColors

data class BundledScriptItem(
    val filename: String,
    val title: String,
    val description: String,
    val rawResId: Int
)

val bundledPythonScripts = listOf(
    BundledScriptItem(
        filename = "novartis_ml_engine.py",
        title = "ML Training Engine",
        description = "Dataset validation, leakage-free CV, XGBoost/RF/CoxPH/RSF, atomic checkpoints, crash recovery, and PDF/JSON reporting.",
        rawResId = R.raw.novartis_ml_engine
    ),
    BundledScriptItem(
        filename = "server.py",
        title = "FastAPI Control Server",
        description = "Token-authenticated REST API exposing dataset upload, Start/Pause/Resume/Stop, live logs, and artifact downloads.",
        rawResId = R.raw.server
    ),
    BundledScriptItem(
        filename = "colab_kaggle_launcher.py",
        title = "Colab / Kaggle Launcher",
        description = "Mounts Google Drive (or Kaggle working dir), starts FastAPI, and prints your HTTPS Cloudflare tunnel URL & token.",
        rawResId = R.raw.colab_kaggle_launcher
    )
)

@Composable
fun BackendScreen(
    uiState: TrainingUiState,
    onServerUrlChange: (String) -> Unit,
    onApiTokenChange: (String) -> Unit,
    onConnect: () -> Unit,
    onDisconnect: () -> Unit,
    onRefresh: () -> Unit,
    onLoadScript: (Int) -> String,
    onSaveScript: (String, String) -> Unit,
    onCopiedMessage: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    var showToken by remember { mutableStateOf(false) }
    val clipboard = LocalClipboardManager.current
    val statusColors = LocalStatusColors.current

    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        // Connection Form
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
                    Text("Compute Backend (Colab / Kaggle)", style = MaterialTheme.typography.titleMedium)
                    Text(
                        text = "Connect directly to your free Google Colab or Kaggle Python session using the HTTPS tunnel URL and Bearer token.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )

                    OutlinedTextField(
                        value = uiState.serverUrl,
                        onValueChange = onServerUrlChange,
                        label = { Text(stringResource(R.string.backend_url_label)) },
                        placeholder = { Text(stringResource(R.string.backend_url_hint)) },
                        leadingIcon = { Icon(Icons.Rounded.Link, contentDescription = null) },
                        isError = uiState.urlError != null,
                        supportingText = uiState.urlError?.let { { Text(it) } },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth().testTag("server_url_input")
                    )

                    OutlinedTextField(
                        value = uiState.apiToken,
                        onValueChange = onApiTokenChange,
                        label = { Text(stringResource(R.string.backend_token_label)) },
                        placeholder = { Text(stringResource(R.string.backend_token_hint)) },
                        leadingIcon = { Icon(Icons.Rounded.Lock, contentDescription = null) },
                        trailingIcon = {
                            IconButton(onClick = { showToken = !showToken }) {
                                Icon(
                                    imageVector = if (showToken) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
                                    contentDescription = stringResource(R.string.cd_toggle_token_visibility)
                                )
                            }
                        },
                        visualTransformation = if (showToken) VisualTransformation.None else PasswordVisualTransformation(),
                        isError = uiState.tokenError != null,
                        supportingText = uiState.tokenError?.let { { Text(it) } },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth().testTag("api_token_input")
                    )

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Button(
                            onClick = onConnect,
                            enabled = uiState.connectionState !is ConnectionState.Connecting,
                            modifier = Modifier.weight(1f).testTag("connect_button")
                        ) {
                            Text(stringResource(R.string.action_connect))
                        }
                        if (uiState.isConnected) {
                            FilledTonalButton(
                                onClick = onRefresh,
                                modifier = Modifier.testTag("refresh_backend_button")
                            ) {
                                Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                            }
                            OutlinedButton(
                                onClick = onDisconnect,
                                modifier = Modifier.testTag("disconnect_button")
                            ) {
                                Text(stringResource(R.string.action_disconnect))
                            }
                        }
                    }

                    (uiState.connectionState as? ConnectionState.Connected)?.let { conn ->
                        Surface(
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(12.dp),
                            color = statusColors.completedBg.copy(alpha = 0.65f)
                        ) {
                            Column(
                                modifier = Modifier.padding(12.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.CloudDone,
                                        contentDescription = null,
                                        tint = statusColors.completedFg,
                                        modifier = Modifier.size(18.dp)
                                    )
                                    Text(
                                        text = "Online: ${conn.status.project}",
                                        style = MaterialTheme.typography.titleSmall,
                                        color = statusColors.completedFg
                                    )
                                }
                                Text(
                                    text = "XGBoost: ${if (conn.status.hasXgboost) "Yes" else "Fallback HistGB"}  •  scikit-survival: ${if (conn.status.hasSksurv) "Yes" else "CoxPH Ridge"}  •  Max upload: ${conn.status.maxUploadMb} MB",
                                    style = MaterialTheme.typography.bodySmall
                                )
                                Text(
                                    text = "Token encrypted in Android Keystore (excluded from backups).",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                }
            }
        }

        // Bundled Python Backend Scripts
        item {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(
                    imageVector = Icons.Rounded.Code,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(20.dp)
                )
                Text("Bundled Python Backend Scripts", style = MaterialTheme.typography.titleMedium)
            }
            Text(
                text = "Copy or save these scripts directly to Google Colab or Kaggle to launch your private ML training engine.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        bundledPythonScripts.forEach { item ->
            item {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(16.dp),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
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
                                Text(item.title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                                Text(
                                    text = item.filename,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.primary
                                )
                            }
                        }
                        Text(
                            text = item.description,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            FilledTonalButton(
                                onClick = {
                                    val code = onLoadScript(item.rawResId)
                                    clipboard.setText(AnnotatedString(code))
                                    onCopiedMessage("Copied ${item.filename} to clipboard.")
                                },
                                modifier = Modifier.weight(1f)
                            ) {
                                Icon(Icons.Rounded.ContentCopy, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(6.dp))
                                Text(stringResource(R.string.action_copy_code))
                            }
                            OutlinedButton(
                                onClick = {
                                    val code = onLoadScript(item.rawResId)
                                    onSaveScript(item.filename, code)
                                },
                                modifier = Modifier.weight(1f)
                            ) {
                                Icon(Icons.Rounded.Save, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(6.dp))
                                Text(stringResource(R.string.action_export_file))
                            }
                        }
                    }
                }
            }
        }
    }
}
