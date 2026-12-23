package com.example.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.CloudDone
import androidx.compose.material.icons.rounded.CloudOff
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.PauseCircle
import androidx.compose.material.icons.rounded.PlayCircle
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.StopCircle
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.ui.ConnectionState
import com.example.ui.FeedbackBanner
import com.example.ui.theme.ClinicalBlueDark
import com.example.ui.theme.LocalStatusColors

@Composable
fun ClinicalHeroBanner(
    connectionState: ConnectionState,
    onConfigureClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        onClick = onConfigureClick,
        modifier = modifier
            .fillMaxWidth()
            .height(142.dp)
            .testTag("hero_connection_banner"),
        shape = RoundedCornerShape(20.dp),
        color = ClinicalBlueDark,
        shadowElevation = 2.dp
    ) {
        Box(modifier = Modifier.fillMaxSize()) {
            Image(
                painter = painterResource(id = R.drawable.img_clinical_header_1798046212433),
                contentDescription = stringResource(R.string.cd_clinical_banner),
                modifier = Modifier.fillMaxSize(),
                contentScale = ContentScale.Crop
            )
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(
                        Brush.horizontalGradient(
                            0f to ClinicalBlueDark.copy(alpha = 0.94f),
                            0.55f to ClinicalBlueDark.copy(alpha = 0.78f),
                            1f to ClinicalBlueDark.copy(alpha = 0.18f)
                        )
                    )
            )
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(18.dp),
                verticalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    val isConnected = connectionState is ConnectionState.Connected
                    val dotColor = when (connectionState) {
                        is ConnectionState.Connected -> Color(0xFF4ADE80)
                        is ConnectionState.Connecting -> Color(0xFFFACC15)
                        is ConnectionState.Error -> Color(0xFFFF897D)
                        ConnectionState.Disconnected -> Color(0xFF94A3B8)
                    }
                    Box(
                        modifier = Modifier
                            .size(8.dp)
                            .clip(CircleShape)
                            .background(dotColor)
                    )
                    Icon(
                        imageVector = if (isConnected) Icons.Rounded.CloudDone else Icons.Rounded.CloudOff,
                        contentDescription = null,
                        tint = Color.White.copy(alpha = 0.9f),
                        modifier = Modifier.size(16.dp)
                    )
                    val label = when (connectionState) {
                        is ConnectionState.Connected -> "BACKEND ONLINE"
                        is ConnectionState.Connecting -> "CONNECTING…"
                        is ConnectionState.Error -> "CONNECTION ERROR"
                        ConnectionState.Disconnected -> "SETUP REQUIRED"
                    }
                    Text(
                        text = label,
                        style = MaterialTheme.typography.labelMedium,
                        color = Color.White.copy(alpha = 0.9f),
                        fontWeight = FontWeight.SemiBold
                    )
                }

                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = "Breast Cancer Progression",
                        style = MaterialTheme.typography.titleLarge,
                        color = Color.White
                    )
                    Text(
                        text = "PROGRESS • PROGRESSDAY • Survival Risk",
                        style = MaterialTheme.typography.bodySmall,
                        color = Color.White.copy(alpha = 0.8f)
                    )
                }

                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    when (connectionState) {
                        is ConnectionState.Connected -> {
                            CapabilityPill(
                                text = if (connectionState.status.hasXgboost) "XGBoost Ready" else "HistGB Fallback",
                                active = connectionState.status.hasXgboost
                            )
                            CapabilityPill(
                                text = if (connectionState.status.hasSksurv) "RSF Ready" else "CoxPH Ridge",
                                active = connectionState.status.hasSksurv
                            )
                        }
                        else -> {
                            CapabilityPill(text = "Tap to connect Colab / Kaggle", active = false)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun CapabilityPill(text: String, active: Boolean) {
    Surface(
        shape = RoundedCornerShape(8.dp),
        color = if (active) Color.White.copy(alpha = 0.2f) else Color.Black.copy(alpha = 0.28f),
        border = BorderStroke(0.5.dp, Color.White.copy(alpha = 0.28f))
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall,
            color = Color.White,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
        )
    }
}

@Composable
fun RunStatusBadge(status: String, modifier: Modifier = Modifier) {
    val colors = LocalStatusColors.current
    val (fg, bg, icon) = when (status.uppercase()) {
        "COMPLETED" -> Triple(colors.completedFg, colors.completedBg, Icons.Rounded.CheckCircle)
        "RUNNING" -> Triple(colors.runningFg, colors.runningBg, Icons.Rounded.PlayCircle)
        "PAUSED" -> Triple(colors.pausedFg, colors.pausedBg, Icons.Rounded.PauseCircle)
        "STOPPED" -> Triple(colors.failedFg, colors.failedBg, Icons.Rounded.StopCircle)
        "FAILED" -> Triple(colors.failedFg, colors.failedBg, Icons.Rounded.ErrorOutline)
        else -> Triple(MaterialTheme.colorScheme.onSurfaceVariant, MaterialTheme.colorScheme.surfaceVariant, Icons.Rounded.Schedule)
    }

    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(100.dp),
        color = bg
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = fg,
                modifier = Modifier.size(14.dp)
            )
            Text(
                text = status.uppercase(),
                style = MaterialTheme.typography.labelMedium,
                color = fg,
                fontWeight = FontWeight.Bold
            )
        }
    }
}

@Composable
fun ProgressRing(
    progressPct: Double,
    status: String,
    size: Dp = 84.dp,
    modifier: Modifier = Modifier
) {
    val statusColors = LocalStatusColors.current
    val activeColor = when (status.uppercase()) {
        "COMPLETED" -> statusColors.completedFg
        "PAUSED" -> statusColors.pausedFg
        "FAILED", "STOPPED" -> statusColors.failedFg
        else -> MaterialTheme.colorScheme.primary
    }
    val trackColor = MaterialTheme.colorScheme.surfaceVariant
    val clamped = (progressPct / 100.0).toFloat().coerceIn(0f, 1f)

    Box(
        modifier = modifier.size(size),
        contentAlignment = Alignment.Center
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val strokeWidth = 8.dp.toPx()
            val inset = strokeWidth / 2f
            val arcSize = Size(this.size.width - strokeWidth, this.size.height - strokeWidth)
            val topLeft = Offset(inset, inset)
            drawArc(
                color = trackColor,
                startAngle = -90f,
                sweepAngle = 360f,
                useCenter = false,
                topLeft = topLeft,
                size = arcSize,
                style = Stroke(width = strokeWidth, cap = StrokeCap.Round)
            )
            drawArc(
                color = activeColor,
                startAngle = -90f,
                sweepAngle = clamped * 360f,
                useCenter = false,
                topLeft = topLeft,
                size = arcSize,
                style = Stroke(width = strokeWidth, cap = StrokeCap.Round)
            )
        }
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(
                text = "${progressPct.toInt()}%",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurface
            )
        }
    }
}

@Composable
fun FeedbackBannerCard(
    banner: FeedbackBanner?,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier
) {
    AnimatedVisibility(
        visible = banner != null,
        enter = fadeIn(),
        exit = fadeOut(),
        modifier = modifier
    ) {
        banner?.let { item ->
            val bg = if (item.isError) MaterialTheme.colorScheme.errorContainer
            else MaterialTheme.colorScheme.primaryContainer
            val fg = if (item.isError) MaterialTheme.colorScheme.error
            else MaterialTheme.colorScheme.onPrimaryContainer

            Card(
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("feedback_banner"),
                shape = RoundedCornerShape(14.dp),
                colors = CardDefaults.cardColors(containerColor = bg)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 12.dp, top = 6.dp, bottom = 6.dp, end = 4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = if (item.isError) Icons.Rounded.ErrorOutline else Icons.Rounded.Info,
                        contentDescription = null,
                        tint = fg,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(Modifier.width(10.dp))
                    Text(
                        text = item.message,
                        style = MaterialTheme.typography.bodySmall,
                        color = fg,
                        modifier = Modifier.weight(1f)
                    )
                    IconButton(onClick = onDismiss) {
                        Icon(
                            imageVector = Icons.Rounded.Close,
                            contentDescription = "Dismiss message",
                            tint = fg,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }
            }
        }
    }
}

@Composable
fun HorizontalMetricBar(
    label: String,
    valueText: String,
    fraction: Float,
    color: Color,
    modifier: Modifier = Modifier
) {
    Column(modifier = modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Text(
                text = valueText,
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurface
            )
        }
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(7.dp)
                .clip(RoundedCornerShape(4.dp))
                .background(MaterialTheme.colorScheme.surfaceVariant)
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth(fraction.coerceIn(0f, 1f))
                    .height(7.dp)
                    .clip(RoundedCornerShape(4.dp))
                    .background(color)
            )
        }
    }
}
