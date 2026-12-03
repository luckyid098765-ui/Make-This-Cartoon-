package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AspectRatio
import androidx.compose.material.icons.filled.MovieCreation
import androidx.compose.material.icons.filled.Timer
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.SuggestionChip
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.data.model.AspectRatioOption
import com.example.data.model.DurationOption
import com.example.data.model.JobStatus
import com.example.data.model.VideoGenerationJob
import com.example.ui.components.ErrorDiagnosticCard
import com.example.ui.components.GenerationProgressCard
import com.example.ui.components.StudioHeroHeader
import com.example.ui.components.VideoResultCard
import com.example.ui.viewmodel.ConnectivityState
import com.example.ui.viewmodel.StudioUiState

private val SamplePromptIdeas = listOf(
    "Cyberpunk Tokyo skyline in rain, neon reflections, anamorphic lens",
    "Aerial drone glide over emerald glacial waterfall at sunrise",
    "Macro slow-motion golden ink swirling in crystal water, studio light"
)

@Composable
fun StudioScreen(
    state: StudioUiState,
    onPromptChange: (String) -> Unit,
    onAspectRatioSelected: (AspectRatioOption) -> Unit,
    onDurationSelected: (DurationOption) -> Unit,
    onGenerateClick: () -> Unit,
    onResumeClick: (String) -> Unit,
    onPauseTracking: (String) -> Unit,
    onRetryClick: (String?) -> Unit,
    onStopTracking: () -> Unit,
    onDownloadClick: (VideoGenerationJob) -> Unit,
    onOpenLocalVideo: (String) -> Unit,
    onOpenConfig: () -> Unit,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 12.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .widthIn(max = 720.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            StudioHeroHeader(
                connectivityState = state.connectivityState,
                onOpenConfig = onOpenConfig
            )

            // Missing API Key / Offline advisory banner before generation
            when (val conn = state.connectivityState) {
                is ConnectivityState.MissingApiKey -> {
                    ErrorDiagnosticCard(
                        message = conn.health.setupInstructions
                            ?: "Set ${conn.health.requiredEnvVar} on your backend server to enable video generation.",
                        errorCode = "API_KEY_MISSING",
                        onRetry = onOpenConfig,
                        onOpenConfig = onOpenConfig
                    )
                }
                is ConnectivityState.Offline -> {
                    ErrorDiagnosticCard(
                        message = conn.message,
                        errorCode = "BACKEND_UNREACHABLE",
                        onRetry = { onRetryClick(null) },
                        onOpenConfig = onOpenConfig
                    )
                }
                else -> Unit
            }

            // Prompt Composer Card
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Text(
                        text = stringResource(R.string.prompt_label),
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface
                    )

                    Spacer(modifier = Modifier.height(10.dp))

                    OutlinedTextField(
                        value = state.prompt,
                        onValueChange = onPromptChange,
                        placeholder = {
                            Text(
                                text = stringResource(R.string.prompt_hint),
                                style = MaterialTheme.typography.bodyMedium
                            )
                        },
                        minLines = 3,
                        maxLines = 6,
                        enabled = !state.isGenerating,
                        shape = RoundedCornerShape(14.dp),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = MaterialTheme.colorScheme.primary,
                            unfocusedBorderColor = MaterialTheme.colorScheme.outline
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("prompt_input")
                    )

                    Spacer(modifier = Modifier.height(10.dp))

                    // Inspiration Chips
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        SamplePromptIdeas.forEachIndexed { idx, idea ->
                            SuggestionChip(
                                onClick = { if (!state.isGenerating) onPromptChange(idea) },
                                label = {
                                    Text(
                                        text = idea.take(32) + "...",
                                        style = MaterialTheme.typography.labelSmall
                                    )
                                },
                                modifier = Modifier.testTag("prompt_idea_chip_$idx")
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(12.dp))

                    // Aspect Ratio Selector
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.horizontalScroll(rememberScrollState())
                    ) {
                        Icon(
                            imageVector = Icons.Default.AspectRatio,
                            contentDescription = "Aspect ratio",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(18.dp)
                        )
                        AspectRatioOption.entries.forEach { option ->
                            FilterChip(
                                selected = state.aspectRatio == option,
                                onClick = { if (!state.isGenerating) onAspectRatioSelected(option) },
                                label = { Text(option.label) },
                                modifier = Modifier.testTag("aspect_chip_${option.wireValue}")
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(8.dp))

                    // Long Duration Selector (10, 15, 20, 30 Minutes)
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.horizontalScroll(rememberScrollState())
                    ) {
                        Icon(
                            imageVector = Icons.Default.Timer,
                            contentDescription = "Video duration",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(18.dp)
                        )
                        DurationOption.entries.forEach { option ->
                            FilterChip(
                                selected = state.duration == option,
                                onClick = { if (!state.isGenerating) onDurationSelected(option) },
                                label = { Text(option.label) },
                                modifier = Modifier.testTag("duration_chip_${option.seconds}")
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = "Multi-scene AI orchestration + FFmpeg MP4 assembly (${state.duration.label})",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )

                    Spacer(modifier = Modifier.height(14.dp))

                    // Single-flight Generate Video Button
                    Button(
                        onClick = onGenerateClick,
                        enabled = !state.isGenerating && state.prompt.trim().length >= 3,
                        shape = RoundedCornerShape(14.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.primary,
                            contentColor = MaterialTheme.colorScheme.onPrimary
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(54.dp)
                            .testTag("generate_video_button")
                    ) {
                        if (state.isGenerating) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(20.dp),
                                strokeWidth = 2.5.dp,
                                color = MaterialTheme.colorScheme.onPrimary
                            )
                            Spacer(modifier = Modifier.width(10.dp))
                            Text(
                                text = stringResource(R.string.btn_generating_video),
                                fontWeight = FontWeight.SemiBold
                            )
                        } else {
                            Icon(
                                imageVector = Icons.Default.MovieCreation,
                                contentDescription = null,
                                modifier = Modifier.size(20.dp)
                            )
                            Spacer(modifier = Modifier.width(10.dp))
                            Text(
                                text = "${stringResource(R.string.btn_generate_video)} (${state.duration.label})",
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }
                }
            }

            // Active Generation Progress Screen / Card
            val activeJob = state.activeJob
            if (activeJob != null && activeJob.status.isActive) {
                GenerationProgressCard(
                    job = activeJob,
                    liveElapsedSeconds = state.liveElapsedSeconds,
                    onPauseJob = onPauseTracking,
                    onCancelTracking = onStopTracking
                )
            }

            // Explicit Error / Pause Diagnostic Card with Resume Job + Retry Generation
            if (!state.submissionError.isNullOrBlank()) {
                val canResumeActive = activeJob?.canResume == true || activeJob?.status == JobStatus.PAUSED
                ErrorDiagnosticCard(
                    message = state.submissionError,
                    errorCode = state.submissionErrorCode,
                    canResume = canResumeActive,
                    onResume = activeJob?.let { job -> { onResumeClick(job.id) } },
                    onRetry = { onRetryClick(activeJob?.id ?: state.previewJob?.id) },
                    onOpenConfig = onOpenConfig
                )
            }

            // Verified Video Preview + Download Card (only shown for SUCCEEDED or EXPIRED preview)
            val previewJob = state.previewJob
            if (previewJob != null &&
                (previewJob.status == JobStatus.SUCCEEDED || previewJob.status == JobStatus.EXPIRED)
            ) {
                VideoResultCard(
                    job = previewJob,
                    downloadState = state.downloadState,
                    onDownloadClick = onDownloadClick,
                    onOpenLocalVideo = onOpenLocalVideo,
                    onRetryClick = { id -> onRetryClick(id) }
                )
            }

            Spacer(modifier = Modifier.height(16.dp))
        }
    }
}
