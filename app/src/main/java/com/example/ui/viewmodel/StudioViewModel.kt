package com.example.ui.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.example.BuildConfig
import com.example.data.download.VideoDownloadResult
import com.example.data.model.AspectRatioOption
import com.example.data.model.BackendHealth
import com.example.data.model.DurationOption
import com.example.data.model.JobStatus
import com.example.data.model.ProviderInfo
import com.example.data.model.VideoGenerationJob
import com.example.data.repository.RepoResult
import com.example.data.repository.VideoRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.UUID

sealed interface DownloadUiState {
    data object Idle : DownloadUiState
    data class Downloading(
        val jobId: String,
        val progress: Float?,
        val bytesDownloaded: Long = 0L,
        val totalBytes: Long = -1L
    ) : DownloadUiState

    data class Downloaded(
        val jobId: String,
        val contentUri: String,
        val displayName: String,
        val bytesWritten: Long = 0L
    ) : DownloadUiState

    data class Expired(val jobId: String, val message: String) : DownloadUiState
    data class Error(val jobId: String, val message: String) : DownloadUiState
}

sealed interface ConnectivityState {
    data object Checking : ConnectivityState
    data class Connected(val health: BackendHealth) : ConnectivityState
    data class MissingApiKey(val health: BackendHealth) : ConnectivityState
    data class Offline(val message: String) : ConnectivityState
}

data class StudioUiState(
    val prompt: String = "",
    val aspectRatio: AspectRatioOption = AspectRatioOption.LANDSCAPE,
    val duration: DurationOption = DurationOption.MIN_10,
    val isSubmitting: Boolean = false,
    val activeJob: VideoGenerationJob? = null,
    val liveElapsedSeconds: Long = 0L,
    val previewJob: VideoGenerationJob? = null,
    val submissionError: String? = null,
    val submissionErrorCode: String? = null,
    val downloadState: DownloadUiState = DownloadUiState.Idle,
    val backendBaseUrl: String = BuildConfig.DEFAULT_BACKEND_URL,
    val selectedProviderId: String = "",
    val selectedModelId: String = "",
    val connectivityState: ConnectivityState = ConnectivityState.Checking,
    val providers: List<ProviderInfo> = emptyList(),
    val configSavedMessage: String? = null,
    val configErrorMessage: String? = null,
    val history: List<VideoGenerationJob> = emptyList()
) {
    val isGenerating: Boolean
        get() = isSubmitting || (activeJob?.status?.isActive == true)
}

class StudioViewModel(
    private val repository: VideoRepository
) : ViewModel() {

    private val _state = MutableStateFlow(StudioUiState())
    val uiState: StateFlow<StudioUiState> = combine(
        _state,
        repository.historyFlow,
        repository.settingsFlow
    ) { internal, history, settings ->
        val updatedPreview = internal.previewJob?.let { current ->
            history.firstOrNull { it.id == current.id } ?: current
        }
        val updatedActive = internal.activeJob?.let { current ->
            history.firstOrNull { it.id == current.id } ?: current
        }
        internal.copy(
            history = history,
            previewJob = updatedPreview,
            activeJob = updatedActive,
            backendBaseUrl = settings.backendBaseUrl,
            selectedProviderId = settings.selectedProviderId,
            selectedModelId = settings.selectedModelId
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000L),
        initialValue = StudioUiState()
    )

    private var pollingJob: Job? = null
    private var tickerJob: Job? = null
    private var lastClientRequestId: String? = null

    init {
        refreshBackendStatus()
        viewModelScope.launch {
            val synced = repository.syncHistoryFromBackend()
            val candidate = repository.findResumableOrActiveJob()
                ?: synced.firstOrNull { it.status.isActive || it.status == JobStatus.PAUSED }
            if (candidate != null) {
                if (candidate.status.isActive) {
                    _state.update {
                        it.copy(
                            activeJob = candidate,
                            liveElapsedSeconds = candidate.elapsedSeconds,
                            prompt = if (it.prompt.isBlank()) candidate.prompt else it.prompt
                        )
                    }
                    startTrackingJob(candidate)
                } else if (candidate.status == JobStatus.PAUSED) {
                    _state.update {
                        it.copy(
                            activeJob = candidate,
                            prompt = if (it.prompt.isBlank()) candidate.prompt else it.prompt,
                            submissionError = "Paused job saved (${candidate.completedScenes}/${candidate.totalScenes} scenes). Tap Resume Job to continue.",
                            submissionErrorCode = "JOB_PAUSED"
                        )
                    }
                }
            }
        }
    }

    fun updatePrompt(newPrompt: String) {
        _state.update { it.copy(prompt = newPrompt, submissionError = null, submissionErrorCode = null) }
    }

    fun selectAspectRatio(option: AspectRatioOption) {
        _state.update { it.copy(aspectRatio = option) }
    }

    fun selectDuration(option: DurationOption) {
        _state.update { it.copy(duration = option) }
    }

    fun refreshBackendStatus(urlOverride: String? = null) {
        viewModelScope.launch {
            _state.update { it.copy(connectivityState = ConnectivityState.Checking, configErrorMessage = null) }
            when (val healthResult = repository.checkHealth(urlOverride)) {
                is RepoResult.Success -> {
                    val health = healthResult.data
                    val conn = if (health.configured) {
                        ConnectivityState.Connected(health)
                    } else {
                        ConnectivityState.MissingApiKey(health)
                    }
                    _state.update { it.copy(connectivityState = conn) }
                    when (val providersResult = repository.fetchProviders(urlOverride)) {
                        is RepoResult.Success -> {
                            _state.update { it.copy(providers = providersResult.data) }
                        }
                        is RepoResult.Failure -> Unit
                    }
                }
                is RepoResult.Failure -> {
                    _state.update {
                        it.copy(
                            connectivityState = ConnectivityState.Offline(healthResult.message),
                            providers = emptyList()
                        )
                    }
                }
            }
        }
    }

    fun saveBackendConfiguration(
        backendBaseUrl: String,
        providerId: String,
        modelId: String
    ) {
        viewModelScope.launch {
            _state.update { it.copy(configSavedMessage = null, configErrorMessage = null) }
            when (val res = repository.saveBackendSettings(backendBaseUrl, providerId, modelId)) {
                is RepoResult.Success -> {
                    _state.update { it.copy(configSavedMessage = "Configuration saved. Testing backend connectivity...") }
                    refreshBackendStatus(backendBaseUrl.trim().trimEnd('/'))
                }
                is RepoResult.Failure -> {
                    _state.update { it.copy(configErrorMessage = res.message) }
                }
            }
        }
    }

    fun generateVideo() {
        val current = uiState.value
        if (current.isGenerating) return

        val prompt = current.prompt.trim()
        if (prompt.length < 3) {
            _state.update {
                it.copy(
                    submissionError = "Please enter a video prompt of at least 3 characters.",
                    submissionErrorCode = "INVALID_PROMPT"
                )
            }
            return
        }

        val requestId = UUID.randomUUID().toString()
        lastClientRequestId = requestId

        viewModelScope.launch {
            _state.update {
                it.copy(
                    isSubmitting = true,
                    submissionError = null,
                    submissionErrorCode = null,
                    previewJob = null,
                    downloadState = DownloadUiState.Idle,
                    liveElapsedSeconds = 0L
                )
            }

            when (
                val result = repository.submitGeneration(
                    prompt = prompt,
                    aspectRatio = current.aspectRatio.wireValue,
                    durationSeconds = current.duration.seconds,
                    clientRequestId = requestId
                )
            ) {
                is RepoResult.Success -> {
                    val job = result.data
                    _state.update {
                        it.copy(
                            isSubmitting = false,
                            activeJob = job,
                            liveElapsedSeconds = job.elapsedSeconds
                        )
                    }
                    startTrackingJob(job)
                }
                is RepoResult.Failure -> {
                    _state.update {
                        it.copy(
                            isSubmitting = false,
                            submissionError = result.message,
                            submissionErrorCode = result.errorCode
                        )
                    }
                }
            }
        }
    }

    fun resumeJob(jobId: String? = null) {
        val current = uiState.value
        if (current.isGenerating) return

        val targetId = jobId ?: current.activeJob?.id ?: current.previewJob?.id ?: return

        viewModelScope.launch {
            _state.update {
                it.copy(
                    isSubmitting = true,
                    submissionError = null,
                    submissionErrorCode = null,
                    downloadState = DownloadUiState.Idle
                )
            }

            when (val result = repository.resumeJob(targetId)) {
                is RepoResult.Success -> {
                    val job = result.data
                    _state.update {
                        it.copy(
                            isSubmitting = false,
                            activeJob = job,
                            previewJob = null,
                            liveElapsedSeconds = job.elapsedSeconds
                        )
                    }
                    startTrackingJob(job)
                }
                is RepoResult.Failure -> {
                    _state.update {
                        it.copy(
                            isSubmitting = false,
                            submissionError = result.message,
                            submissionErrorCode = result.errorCode
                        )
                    }
                }
            }
        }
    }

    fun pauseJob(jobId: String? = null) {
        val targetId = jobId ?: uiState.value.activeJob?.id ?: return
        pollingJob?.cancel()
        tickerJob?.cancel()

        viewModelScope.launch {
            when (val result = repository.pauseJob(targetId)) {
                is RepoResult.Success -> {
                    val paused = result.data
                    _state.update {
                        it.copy(
                            isSubmitting = false,
                            activeJob = paused,
                            submissionError = "Generation paused (${paused.completedScenes}/${paused.totalScenes} scenes saved). Tap Resume Job anytime.",
                            submissionErrorCode = "JOB_PAUSED"
                        )
                    }
                }
                is RepoResult.Failure -> {
                    _state.update {
                        it.copy(
                            isSubmitting = false,
                            submissionError = result.message,
                            submissionErrorCode = result.errorCode
                        )
                    }
                }
            }
        }
    }

    fun retryGeneration(jobId: String? = null) {
        val current = uiState.value
        if (current.isGenerating) return

        val targetId = jobId ?: current.activeJob?.id ?: current.previewJob?.id
        if (targetId == null) {
            generateVideo()
            return
        }

        viewModelScope.launch {
            _state.update {
                it.copy(
                    isSubmitting = true,
                    submissionError = null,
                    submissionErrorCode = null,
                    downloadState = DownloadUiState.Idle,
                    liveElapsedSeconds = 0L
                )
            }

            when (val result = repository.retryGeneration(targetId)) {
                is RepoResult.Success -> {
                    val job = result.data
                    _state.update {
                        it.copy(
                            isSubmitting = false,
                            activeJob = job,
                            previewJob = null,
                            liveElapsedSeconds = 0L
                        )
                    }
                    startTrackingJob(job)
                }
                is RepoResult.Failure -> {
                    _state.update {
                        it.copy(
                            isSubmitting = false,
                            submissionError = result.message,
                            submissionErrorCode = result.errorCode
                        )
                    }
                }
            }
        }
    }

    fun stopTrackingCurrentJob() {
        pollingJob?.cancel()
        tickerJob?.cancel()
        _state.update { it.copy(activeJob = null, isSubmitting = false) }
    }

    fun selectJobForPreview(job: VideoGenerationJob) {
        _state.update {
            it.copy(
                previewJob = job,
                submissionError = null,
                submissionErrorCode = null,
                downloadState = if (!job.localFileUri.isNullOrBlank() && !job.localDisplayName.isNullOrBlank()) {
                    DownloadUiState.Downloaded(
                        jobId = job.id,
                        contentUri = job.localFileUri,
                        displayName = job.localDisplayName,
                        bytesWritten = job.contentLength ?: 0L
                    )
                } else {
                    DownloadUiState.Idle
                }
            )
        }
        if (job.status.isActive) {
            _state.update { it.copy(activeJob = job, liveElapsedSeconds = job.elapsedSeconds) }
            startTrackingJob(job)
        }
    }

    fun downloadVideo(job: VideoGenerationJob) {
        val currentDownload = _state.value.downloadState
        if (currentDownload is DownloadUiState.Downloading && currentDownload.jobId == job.id) {
            return
        }

        viewModelScope.launch {
            _state.update {
                it.copy(downloadState = DownloadUiState.Downloading(job.id, 0f, 0L, job.contentLength ?: -1L))
            }
            when (
                val res = repository.downloadVideo(job) { progress ->
                    _state.update {
                        it.copy(
                            downloadState = DownloadUiState.Downloading(
                                jobId = job.id,
                                progress = progress.fraction,
                                bytesDownloaded = progress.bytesDownloaded,
                                totalBytes = progress.totalBytes
                            )
                        )
                    }
                }
            ) {
                is VideoDownloadResult.Success -> {
                    _state.update {
                        it.copy(
                            downloadState = DownloadUiState.Downloaded(
                                jobId = job.id,
                                contentUri = res.contentUri.toString(),
                                displayName = res.displayName,
                                bytesWritten = res.bytesWritten
                            )
                        )
                    }
                }
                is VideoDownloadResult.Expired -> {
                    _state.update {
                        it.copy(
                            downloadState = DownloadUiState.Expired(job.id, res.message)
                        )
                    }
                }
                is VideoDownloadResult.Error -> {
                    _state.update {
                        it.copy(
                            downloadState = DownloadUiState.Error(job.id, res.message)
                        )
                    }
                }
            }
        }
    }

    fun deleteHistoryItem(jobId: String) {
        viewModelScope.launch {
            repository.deleteHistoryItem(jobId)
            _state.update { current ->
                current.copy(
                    previewJob = if (current.previewJob?.id == jobId) null else current.previewJob,
                    activeJob = if (current.activeJob?.id == jobId) null else current.activeJob
                )
            }
        }
    }

    fun clearTransientMessages() {
        _state.update {
            it.copy(
                submissionError = null,
                submissionErrorCode = null,
                configSavedMessage = null,
                configErrorMessage = null
            )
        }
    }

    private fun startTrackingJob(initialJob: VideoGenerationJob) {
        pollingJob?.cancel()
        tickerJob?.cancel()

        if (initialJob.status.isTerminal) {
            handleTerminalJob(initialJob)
            return
        }

        tickerJob = viewModelScope.launch {
            while (true) {
                delay(1_000L)
                _state.update { state ->
                    if (state.activeJob?.status?.isActive == true) {
                        state.copy(liveElapsedSeconds = state.liveElapsedSeconds + 1L)
                    } else {
                        state
                    }
                }
            }
        }

        pollingJob = viewModelScope.launch {
            try {
                val result = repository.pollJobUntilTerminal(initialJob.id) { updated ->
                    _state.update { state ->
                        state.copy(
                            activeJob = updated,
                            liveElapsedSeconds = maxOf(state.liveElapsedSeconds, updated.elapsedSeconds)
                        )
                    }
                }

                tickerJob?.cancel()
                when (result) {
                    is RepoResult.Success -> handleTerminalJob(result.data)
                    is RepoResult.Failure -> {
                        _state.update {
                            it.copy(
                                submissionError = result.message,
                                submissionErrorCode = result.errorCode
                            )
                        }
                    }
                }
            } catch (e: CancellationException) {
                tickerJob?.cancel()
                throw e
            }
        }
    }

    private fun handleTerminalJob(job: VideoGenerationJob) {
        tickerJob?.cancel()
        when (job.status) {
            JobStatus.SUCCEEDED -> {
                _state.update {
                    it.copy(
                        activeJob = job,
                        previewJob = job,
                        submissionError = null,
                        submissionErrorCode = null
                    )
                }
            }
            JobStatus.PAUSED -> {
                _state.update {
                    it.copy(
                        activeJob = job,
                        submissionError = "Job paused (${job.completedScenes}/${job.totalScenes} scenes saved). Tap Resume Job to continue.",
                        submissionErrorCode = "JOB_PAUSED"
                    )
                }
            }
            JobStatus.FAILED, JobStatus.EXPIRED -> {
                _state.update {
                    it.copy(
                        activeJob = job,
                        submissionError = job.errorMessage ?: "Video generation did not complete.",
                        submissionErrorCode = job.errorCode
                    )
                }
            }
            else -> Unit
        }
    }

    override fun onCleared() {
        pollingJob?.cancel()
        tickerJob?.cancel()
        super.onCleared()
    }

    class Factory(private val repository: VideoRepository) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T {
            return StudioViewModel(repository) as T
        }
    }
}
