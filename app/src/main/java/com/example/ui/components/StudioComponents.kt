package com.example.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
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
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.CloudOff
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.Verified
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.data.model.JobStatus
import com.example.data.model.VideoGenerationJob
import com.example.ui.theme.AmberPulse
import com.example.ui.theme.EmeraldReady
import com.example.ui.viewmodel.ConnectivityState
import com.example.ui.viewmodel.DownloadUiState

@Composable
fun StudioHeroHeader(
    connectivityState: ConnectivityState,
    onOpenConfig: () -> Unit,
    modifier: Modifier = Modifier
) {
    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(148.dp)
            .clip(RoundedCornerShape(22.dp))
    ) {
        Image(
            painter = painterResource(id = R.drawable.img_studio_hero),
            contentDescription = "AI Master video studio banner",
            contentScale = ContentScale.Crop,
            modifier = Modifier.fillMaxSize()
        )
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(
                    Brush.verticalGradient(
                        colors = listOf(
                            Color(0x660B0D14),
                            Color(0xEE0B0D14)
                        )
                    )
                )
        )

        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(16.dp),
            verticalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = Icons.Default.AutoAwesome,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(20.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = "AI MASTER STUDIO",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary
                    )
                }

                ConnectivityBadge(
                    connectivityState = connectivityState,
                    onClick = onOpenConfig
                )
            }

            Column {
                Text(
                    text = "Long-Form AI Video Studio",
                    style = MaterialTheme.typography.headlineMedium,
                    color = MaterialTheme.colorScheme.onBackground
                )
                Text(
                    text = "10–30 min multi-scene orchestration, audio sync & verified MP4 delivery",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

@Composable
fun ConnectivityBadge(
    connectivityState: ConnectivityState,
    onClick: () -> Unit
) {
    val (label, dotColor, icon) = when (connectivityState) {
        ConnectivityState.Checking -> Triple("Checking...", AmberPulse, Icons.Default.Schedule)
        is ConnectivityState.Connected -> Triple(
            connectivityState.health.activeProviderName,
            EmeraldReady,
            Icons.Default.Verified
        )
        is ConnectivityState.MissingApiKey -> Triple(
            "API Key Missing",
            AmberPulse,
            Icons.Default.Key
        )
        is ConnectivityState.Offline -> Triple(
            "Backend Offline",
            MaterialTheme.colorScheme.error,
            Icons.Default.CloudOff
        )
    }

    Surface(
        onClick = onClick,
        shape = CircleShape,
        color = MaterialTheme.colorScheme.surface.copy(alpha = 0.88f),
        border = BorderStroke(1.dp, dotColor.copy(alpha = 0.6f)),
        modifier = Modifier.testTag("connectivity_status_badge")
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = icon,
                contentDescription = label,
                tint = dotColor,
                modifier = Modifier.size(14.dp)
            )
            Spacer(modifier = Modifier.width(6.dp))
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
fun GenerationProgressCard(
    job: VideoGenerationJob,
    liveElapsedSeconds: Long,
    onPauseJob: (String) -> Unit,
    onCancelTracking: () -> Unit,
    modifier: Modifier = Modifier
) {
    val pulseTransition = rememberInfiniteTransition(label = "pulse")
    val pulseAlpha by pulseTransition.animateFloat(
        initialValue = 0.45f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(1100, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "pulseAlpha"
    )

    Card(
        modifier = modifier
            .fillMaxWidth()
            .testTag("generation_progress_card"),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant
        ),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = pulseAlpha * 0.7f))
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.weight(1f)
                ) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(20.dp),
                        strokeWidth = 2.5.dp,
                        color = MaterialTheme.colorScheme.primary
                    )
                    Spacer(modifier = Modifier.width(10.dp))
                    Text(
                        text = when (job.status) {
                            JobStatus.QUEUED -> "Queued (${job.durationSeconds / 60}m)"
                            JobStatus.PROCESSING -> "Generating Scenes"
                            JobStatus.ASSEMBLING -> "Assembling & Syncing Audio"
                            JobStatus.VERIFYING_FILE -> "Verifying Final MP4"
                            else -> job.status.name
                        },
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                Spacer(modifier = Modifier.width(8.dp))

                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = MaterialTheme.colorScheme.primaryContainer
                ) {
                    Text(
                        text = formatElapsed(liveElapsedSeconds),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                        modifier = Modifier
                            .padding(horizontal = 8.dp, vertical = 4.dp)
                            .testTag("generation_elapsed_timer")
                    )
                }
            }

            if (job.totalScenes > 0) {
                Spacer(modifier = Modifier.height(8.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Surface(
                        shape = RoundedCornerShape(6.dp),
                        color = MaterialTheme.colorScheme.primary.copy(alpha = 0.14f)
                    ) {
                        Text(
                            text = "Scenes: ${job.completedScenes}/${job.totalScenes} ready",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier
                                .padding(horizontal = 8.dp, vertical = 4.dp)
                                .testTag("scene_progress_badge")
                        )
                    }
                    Text(
                        text = "Target: ${job.durationSeconds / 60} min MP4",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            Spacer(modifier = Modifier.height(12.dp))

            val progressPct = job.progressPercent
            if (progressPct != null) {
                LinearProgressIndicator(
                    progress = { (progressPct / 100f).coerceIn(0f, 1f) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(8.dp)
                        .clip(CircleShape),
                    color = MaterialTheme.colorScheme.primary,
                    trackColor = MaterialTheme.colorScheme.surface
                )
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = "$progressPct% • ${job.stageMessage}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary
                )
            } else {
                LinearProgressIndicator(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(8.dp)
                        .clip(CircleShape),
                    color = MaterialTheme.colorScheme.primary,
                    trackColor = MaterialTheme.colorScheme.surface
                )
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = job.stageMessage,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            Spacer(modifier = Modifier.height(12.dp))

            Text(
                text = "${job.providerName} • ${job.model} • ${job.aspectRatio} • ${job.id.take(12)}",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            Spacer(modifier = Modifier.height(10.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedButton(
                    onClick = { onPauseJob(job.id) },
                    modifier = Modifier
                        .weight(1f)
                        .testTag("pause_generation_button")
                ) {
                    Icon(
                        imageVector = Icons.Default.Pause,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(stringResource(R.string.btn_pause_generation))
                }
                OutlinedButton(
                    onClick = onCancelTracking,
                    modifier = Modifier
                        .weight(1f)
                        .testTag("stop_tracking_button")
                ) {
                    Text("Background")
                }
            }
        }
    }
}

@Composable
fun VideoResultCard(
    job: VideoGenerationJob,
    downloadState: DownloadUiState,
    onDownloadClick: (VideoGenerationJob) -> Unit,
    onOpenLocalVideo: (String) -> Unit,
    onRetryClick: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val activeDownloadState = when (downloadState) {
        is DownloadUiState.Downloading -> if (downloadState.jobId == job.id) downloadState else null
        is DownloadUiState.Downloaded -> if (downloadState.jobId == job.id) downloadState else null
        is DownloadUiState.Expired -> if (downloadState.jobId == job.id) downloadState else null
        is DownloadUiState.Error -> if (downloadState.jobId == job.id) downloadState else null
        DownloadUiState.Idle -> null
    }

    val mediaSource = job.localFileUri ?: job.downloadUrl

    Card(
        modifier = modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = Icons.Default.CheckCircle,
                        contentDescription = "Ready",
                        tint = EmeraldReady,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = "Verified MP4 Ready",
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                }

                val sizeText = formatFileSize(job.contentLength)
                Text(
                    text = buildString {
                        append(job.aspectRatio)
                        append(" • ")
                        append(job.formattedDuration)
                        if (sizeText != null) {
                            append(" • ")
                            append(sizeText)
                        }
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary
                )
            }

            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = job.prompt,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )

            Spacer(modifier = Modifier.height(12.dp))

            if (job.isDownloadReady && !mediaSource.isNullOrBlank()) {
                VideoPreviewPlayer(
                    mediaUriString = mediaSource,
                    aspectRatioValue = job.aspectRatio
                )
            }

            Spacer(modifier = Modifier.height(14.dp))

            // STRICT RULE: Show Download Video button ONLY after successful verified generation
            AnimatedVisibility(visible = job.isDownloadReady) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    when (activeDownloadState) {
                        is DownloadUiState.Downloading -> {
                            Column(modifier = Modifier.fillMaxWidth()) {
                                val pct = activeDownloadState.progress
                                val downloadedLabel = formatFileSize(activeDownloadState.bytesDownloaded)
                                val totalLabel = formatFileSize(activeDownloadState.totalBytes)
                                if (pct != null) {
                                    LinearProgressIndicator(
                                        progress = { pct },
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .height(8.dp)
                                            .clip(CircleShape)
                                    )
                                    Spacer(modifier = Modifier.height(6.dp))
                                    Text(
                                        text = buildString {
                                            append("Downloading MP4... ${(pct * 100).toInt()}%")
                                            if (downloadedLabel != null && totalLabel != null) {
                                                append(" ($downloadedLabel / $totalLabel)")
                                            }
                                        },
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.primary
                                    )
                                } else {
                                    LinearProgressIndicator(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .height(8.dp)
                                            .clip(CircleShape)
                                    )
                                    Spacer(modifier = Modifier.height(6.dp))
                                    Text(
                                        text = "Downloading MP4...",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.primary
                                    )
                                }
                            }
                        }

                        is DownloadUiState.Downloaded -> {
                            Column(modifier = Modifier.fillMaxWidth()) {
                                Surface(
                                    color = EmeraldReady.copy(alpha = 0.14f),
                                    shape = RoundedCornerShape(12.dp),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Row(
                                        modifier = Modifier.padding(12.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.CheckCircle,
                                            contentDescription = null,
                                            tint = EmeraldReady
                                        )
                                        Spacer(modifier = Modifier.width(8.dp))
                                        val savedBytes = formatFileSize(activeDownloadState.bytesWritten)
                                        Text(
                                            text = buildString {
                                                append("Verified MP4 saved")
                                                if (savedBytes != null) append(" ($savedBytes)")
                                                append(" to ${activeDownloadState.displayName}")
                                            },
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurface
                                        )
                                    }
                                }
                                Spacer(modifier = Modifier.height(10.dp))
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                                ) {
                                    Button(
                                        onClick = { onOpenLocalVideo(activeDownloadState.contentUri) },
                                        modifier = Modifier
                                            .weight(1f)
                                            .testTag("open_video_button")
                                    ) {
                                        Icon(
                                            imageVector = Icons.AutoMirrored.Filled.OpenInNew,
                                            contentDescription = null,
                                            modifier = Modifier.size(18.dp)
                                        )
                                        Spacer(modifier = Modifier.width(8.dp))
                                        Text(stringResource(R.string.btn_open_video))
                                    }
                                    OutlinedButton(
                                        onClick = { onDownloadClick(job) },
                                        modifier = Modifier.testTag("download_video_button")
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.Download,
                                            contentDescription = "Download again",
                                            modifier = Modifier.size(18.dp)
                                        )
                                    }
                                }
                            }
                        }

                        is DownloadUiState.Expired -> {
                            ExpiredOrErrorBanner(
                                message = activeDownloadState.message,
                                onRetry = { onRetryClick(job.id) }
                            )
                        }

                        is DownloadUiState.Error -> {
                            Column {
                                Text(
                                    text = activeDownloadState.message,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.error
                                )
                                Spacer(modifier = Modifier.height(8.dp))
                                Button(
                                    onClick = { onDownloadClick(job) },
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .testTag("download_video_button")
                                ) {
                                    Icon(Icons.Default.Download, contentDescription = null)
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text("Retry MP4 Download")
                                }
                            }
                        }

                        DownloadUiState.Idle, null -> {
                            Button(
                                onClick = { onDownloadClick(job) },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(50.dp)
                                    .testTag("download_video_button"),
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = MaterialTheme.colorScheme.primary,
                                    contentColor = MaterialTheme.colorScheme.onPrimary
                                )
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Download,
                                    contentDescription = null,
                                    modifier = Modifier.size(20.dp)
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(
                                    text = stringResource(R.string.btn_download_video),
                                    fontWeight = FontWeight.SemiBold
                                )
                            }
                        }
                    }
                }
            }

            if (!job.isDownloadReady) {
                ExpiredOrErrorBanner(
                    message = job.errorMessage
                        ?: "Download link has expired or is no longer verified. Generate a fresh copy.",
                    onRetry = { onRetryClick(job.id) }
                )
            }
        }
    }
}

@Composable
fun ErrorDiagnosticCard(
    message: String,
    errorCode: String?,
    onRetry: () -> Unit,
    onOpenConfig: () -> Unit,
    modifier: Modifier = Modifier,
    canResume: Boolean = false,
    onResume: (() -> Unit)? = null
) {
    val isPaused = errorCode == "JOB_PAUSED"
    val containerColor = if (isPaused) {
        MaterialTheme.colorScheme.surfaceVariant
    } else {
        MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.65f)
    }
    val borderColor = if (isPaused) AmberPulse else MaterialTheme.colorScheme.error.copy(alpha = 0.6f)
    val textColor = if (isPaused) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onErrorContainer

    Card(
        modifier = modifier
            .fillMaxWidth()
            .testTag("error_diagnostic_card"),
        colors = CardDefaults.cardColors(containerColor = containerColor),
        border = BorderStroke(1.dp, borderColor)
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = if (isPaused) Icons.Default.Pause else Icons.Default.ErrorOutline,
                    contentDescription = if (isPaused) "Paused" else "Error",
                    tint = if (isPaused) AmberPulse else MaterialTheme.colorScheme.error
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = when (errorCode) {
                        "API_KEY_MISSING" -> "Backend API Key Required"
                        "URL_EXPIRED" -> "Download Link Expired"
                        "BACKEND_UNREACHABLE" -> "Backend Server Unreachable"
                        "JOB_PAUSED" -> "Generation Paused (Progress Saved)"
                        else -> "Generation Error"
                    },
                    style = MaterialTheme.typography.titleMedium,
                    color = textColor
                )
            }

            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = message,
                style = MaterialTheme.typography.bodyMedium,
                color = textColor
            )

            Spacer(modifier = Modifier.height(12.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                if (canResume && onResume != null) {
                    Button(
                        onClick = onResume,
                        modifier = Modifier
                            .weight(1f)
                            .testTag("resume_generation_button")
                    ) {
                        Icon(
                            imageVector = Icons.Default.PlayArrow,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(stringResource(R.string.btn_resume_generation))
                    }
                }

                if (!isPaused || !canResume || onResume == null) {
                    Button(
                        onClick = onRetry,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.error,
                            contentColor = Color.White
                        ),
                        modifier = Modifier
                            .weight(1f)
                            .testTag("retry_generation_button")
                    ) {
                        Icon(
                            imageVector = Icons.Default.Refresh,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(stringResource(R.string.btn_retry_generation))
                    }
                } else {
                    OutlinedButton(
                        onClick = onRetry,
                        modifier = Modifier.testTag("retry_generation_button")
                    ) {
                        Text("Restart")
                    }
                }

                if (errorCode == "API_KEY_MISSING" || errorCode == "BACKEND_UNREACHABLE") {
                    OutlinedButton(
                        onClick = onOpenConfig,
                        modifier = Modifier.testTag("open_config_from_error_button")
                    ) {
                        Text("API Config")
                    }
                }
            }
        }
    }
}

@Composable
private fun ExpiredOrErrorBanner(
    message: String,
    onRetry: () -> Unit
) {
    Column(modifier = Modifier.fillMaxWidth()) {
        Text(
            text = message,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.error
        )
        Spacer(modifier = Modifier.height(10.dp))
        Button(
            onClick = onRetry,
            modifier = Modifier
                .fillMaxWidth()
                .testTag("retry_generation_button")
        ) {
            Icon(Icons.Default.Refresh, contentDescription = null)
            Spacer(modifier = Modifier.width(8.dp))
            Text(stringResource(R.string.btn_retry_generation))
        }
    }
}

fun formatElapsed(seconds: Long): String {
    val safe = seconds.coerceAtLeast(0L)
    val mins = safe / 60
    val secs = safe % 60
    return "%02d:%02d".format(mins, secs)
}

fun formatFileSize(bytes: Long?): String? {
    if (bytes == null || bytes <= 0L) return null
    val kb = bytes / 1024.0
    val mb = kb / 1024.0
    return when {
        mb >= 1.0 -> "%.1f MB".format(mb)
        kb >= 1.0 -> "%.0f KB".format(kb)
        else -> "$bytes B"
    }
}
