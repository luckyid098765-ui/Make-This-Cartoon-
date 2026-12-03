package com.example.data.repository

import android.util.Log
import com.example.data.download.DownloadProgressUpdate
import com.example.data.download.VideoDownloadResult
import com.example.data.download.VideoDownloader
import com.example.data.local.AppSettingsDataStore
import com.example.data.local.BackendSettings
import com.example.data.local.VideoHistoryDao
import com.example.data.local.VideoHistoryEntity
import com.example.data.model.ApiErrorDto
import com.example.data.model.BackendHealth
import com.example.data.model.GenerateVideoRequest
import com.example.data.model.JobStatus
import com.example.data.model.ProviderInfo
import com.example.data.model.VideoGenerationJob
import com.example.data.remote.BackendClientFactory
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import retrofit2.Response
import java.io.IOException
import java.util.UUID

sealed interface RepoResult<out T> {
    data class Success<T>(val data: T) : RepoResult<T>
    data class Failure(
        val message: String,
        val errorCode: String? = null,
        val retryable: Boolean = true
    ) : RepoResult<Nothing>
}

class VideoRepository(
    private val clientFactory: BackendClientFactory,
    private val historyDao: VideoHistoryDao,
    private val settingsStore: AppSettingsDataStore,
    private val downloader: VideoDownloader
) {
    private val submitMutex = Mutex()
    private val errorAdapter = clientFactory.moshi.adapter(ApiErrorDto::class.java)

    val settingsFlow: Flow<BackendSettings> = settingsStore.settingsFlow

    val historyFlow: Flow<List<VideoGenerationJob>> = historyDao.observeAll().map { entities ->
        entities.map { it.toDomain() }
    }

    suspend fun saveBackendSettings(
        backendBaseUrl: String,
        selectedProviderId: String,
        selectedModelId: String
    ): RepoResult<Unit> {
        return try {
            clientFactory.normalizeBaseUrl(backendBaseUrl)
            settingsStore.saveSettings(backendBaseUrl, selectedProviderId, selectedModelId)
            RepoResult.Success(Unit)
        } catch (e: IllegalArgumentException) {
            RepoResult.Failure(
                message = e.message ?: "Invalid backend URL.",
                errorCode = "INVALID_URL",
                retryable = false
            )
        }
    }

    suspend fun saveActiveJobId(jobId: String?) {
        settingsStore.saveActiveJobId(jobId)
    }

    suspend fun findResumableOrActiveJob(): VideoGenerationJob? {
        val persistedId = settingsStore.settingsFlow.first().activeJobId
        if (persistedId.isNotBlank()) {
            val local = historyDao.getById(persistedId)?.toDomain()
            if (local != null && (local.status.isActive || local.canResume || local.status == JobStatus.PAUSED)) {
                return local
            }
        }
        val all = historyDao.getAllOnce().map { it.toDomain() }
        return all.firstOrNull { it.status.isActive }
            ?: all.firstOrNull { it.status == JobStatus.PAUSED }
    }

    suspend fun checkHealth(baseUrlOverride: String? = null): RepoResult<BackendHealth> {
        return try {
            val baseUrl = baseUrlOverride ?: settingsStore.settingsFlow.first().backendBaseUrl
            val api = clientFactory.getApi(baseUrl)
            val response = api.getHealth()
            if (response.isSuccessful && response.body() != null) {
                RepoResult.Success(response.body()!!.toDomain())
            } else {
                parseFailure(response, "Backend health check failed (HTTP ${response.code()}).")
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Health check failed", e)
            RepoResult.Failure(
                message = formatNetworkError(e),
                errorCode = "BACKEND_UNREACHABLE",
                retryable = true
            )
        }
    }

    suspend fun fetchProviders(baseUrlOverride: String? = null): RepoResult<List<ProviderInfo>> {
        return try {
            val baseUrl = baseUrlOverride ?: settingsStore.settingsFlow.first().backendBaseUrl
            val api = clientFactory.getApi(baseUrl)
            val response = api.getProviders()
            if (response.isSuccessful && response.body() != null) {
                RepoResult.Success(response.body()!!.providers.map { it.toDomain() })
            } else {
                parseFailure(response, "Unable to fetch backend provider config.")
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Provider list failed", e)
            RepoResult.Failure(
                message = formatNetworkError(e),
                errorCode = "BACKEND_UNREACHABLE",
                retryable = true
            )
        }
    }

    suspend fun syncHistoryFromBackend(): List<VideoGenerationJob> {
        return try {
            val settings = settingsStore.settingsFlow.first()
            val api = clientFactory.getApi(settings.backendBaseUrl)
            val response = api.listJobs()
            if (response.isSuccessful && response.body() != null) {
                val merged = response.body()!!.jobs.map { dto ->
                    val existing = historyDao.getById(dto.id)
                    VideoHistoryEntity.fromDomain(
                        dto.toDomain(
                            localFileUri = existing?.localFileUri,
                            localDisplayName = existing?.localDisplayName
                        )
                    )
                }
                historyDao.upsertAll(merged)
                merged.map { it.toDomain() }
            } else {
                emptyList()
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Background history sync skipped: ${e.message}")
            emptyList()
        }
    }

    suspend fun submitGeneration(
        prompt: String,
        aspectRatio: String,
        durationSeconds: Int,
        clientRequestId: String = UUID.randomUUID().toString()
    ): RepoResult<VideoGenerationJob> = submitMutex.withLock {
        val cleanPrompt = prompt.trim()
        if (cleanPrompt.length < 3) {
            return RepoResult.Failure(
                message = "Please enter a descriptive prompt (at least 3 characters).",
                errorCode = "INVALID_PROMPT",
                retryable = false
            )
        }

        return try {
            val settings = settingsStore.settingsFlow.first()
            val api = clientFactory.getApi(settings.backendBaseUrl)
            val response = api.generateVideo(
                idempotencyKey = clientRequestId,
                request = GenerateVideoRequest(
                    prompt = cleanPrompt,
                    provider = settings.selectedProviderId.takeIf { it.isNotBlank() },
                    model = settings.selectedModelId.takeIf { it.isNotBlank() },
                    aspectRatio = aspectRatio,
                    durationSeconds = durationSeconds,
                    clientRequestId = clientRequestId
                )
            )

            if (response.isSuccessful && response.body() != null) {
                val job = response.body()!!.job.toDomain()
                historyDao.upsert(VideoHistoryEntity.fromDomain(job))
                settingsStore.saveActiveJobId(job.id)
                RepoResult.Success(job)
            } else {
                parseFailure(response, "Video generation request failed.")
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Submit generation error", e)
            RepoResult.Failure(
                message = formatNetworkError(e),
                errorCode = "NETWORK_ERROR",
                retryable = true
            )
        }
    }

    suspend fun resumeJob(jobId: String): RepoResult<VideoGenerationJob> = submitMutex.withLock {
        return try {
            val settings = settingsStore.settingsFlow.first()
            val api = clientFactory.getApi(settings.backendBaseUrl)
            val response = api.resumeJob(jobId)
            if (response.isSuccessful && response.body() != null) {
                val existing = historyDao.getById(jobId)
                val job = response.body()!!.job.toDomain(
                    localFileUri = existing?.localFileUri,
                    localDisplayName = existing?.localDisplayName
                )
                historyDao.upsert(VideoHistoryEntity.fromDomain(job))
                settingsStore.saveActiveJobId(job.id)
                RepoResult.Success(job)
            } else {
                parseFailure(response, "Unable to resume interrupted video job.")
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Resume job error", e)
            RepoResult.Failure(
                message = formatNetworkError(e),
                errorCode = "NETWORK_ERROR",
                retryable = true
            )
        }
    }

    suspend fun pauseJob(jobId: String): RepoResult<VideoGenerationJob> = submitMutex.withLock {
        return try {
            val settings = settingsStore.settingsFlow.first()
            val api = clientFactory.getApi(settings.backendBaseUrl)
            val response = api.pauseJob(jobId)
            if (response.isSuccessful && response.body() != null) {
                val existing = historyDao.getById(jobId)
                val job = response.body()!!.job.toDomain(
                    localFileUri = existing?.localFileUri,
                    localDisplayName = existing?.localDisplayName
                )
                historyDao.upsert(VideoHistoryEntity.fromDomain(job))
                RepoResult.Success(job)
            } else {
                parseFailure(response, "Unable to pause video job.")
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Pause job error", e)
            RepoResult.Failure(
                message = formatNetworkError(e),
                errorCode = "NETWORK_ERROR",
                retryable = true
            )
        }
    }

    suspend fun retryGeneration(jobId: String): RepoResult<VideoGenerationJob> = submitMutex.withLock {
        return try {
            val settings = settingsStore.settingsFlow.first()
            val api = clientFactory.getApi(settings.backendBaseUrl)
            val response = api.retryJob(jobId)
            if (response.isSuccessful && response.body() != null) {
                val newJob = response.body()!!.job.toDomain()
                historyDao.upsert(VideoHistoryEntity.fromDomain(newJob))
                settingsStore.saveActiveJobId(newJob.id)
                RepoResult.Success(newJob)
            } else {
                parseFailure(response, "Unable to retry video generation.")
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Retry generation error", e)
            RepoResult.Failure(
                message = formatNetworkError(e),
                errorCode = "NETWORK_ERROR",
                retryable = true
            )
        }
    }

    /**
     * Continuously polls backend job status until terminal SUCCEEDED, PAUSED, FAILED, or EXPIRED.
     * Supports long 10-30 minute multi-scene generation pipelines without premature timeout.
     */
    suspend fun pollJobUntilTerminal(
        jobId: String,
        pollIntervalMs: Long = 2_500L,
        maxPollDurationMs: Long = 10_800_000L, // 3 hours max for long multi-scene jobs
        onUpdate: (VideoGenerationJob) -> Unit
    ): RepoResult<VideoGenerationJob> {
        val startedAt = System.currentTimeMillis()
        var transientErrors = 0

        while (true) {
            val elapsed = System.currentTimeMillis() - startedAt
            if (elapsed > maxPollDurationMs) {
                return RepoResult.Failure(
                    message = "Tracking window timed out; open History to resume watching this job.",
                    errorCode = "POLL_TIMEOUT",
                    retryable = true
                )
            }

            try {
                val settings = settingsStore.settingsFlow.first()
                val api = clientFactory.getApi(settings.backendBaseUrl)
                val response = api.getJobStatus(jobId)

                if (response.isSuccessful && response.body() != null) {
                    transientErrors = 0
                    val existing = historyDao.getById(jobId)
                    val job = response.body()!!.job.toDomain(
                        localFileUri = existing?.localFileUri,
                        localDisplayName = existing?.localDisplayName
                    )
                    historyDao.upsert(VideoHistoryEntity.fromDomain(job))
                    onUpdate(job)

                    if (job.status.isTerminal) {
                        if (job.status == JobStatus.SUCCEEDED) {
                            settingsStore.saveActiveJobId(null)
                        }
                        return RepoResult.Success(job)
                    }
                } else {
                    val failure = parseFailure(response, "Failed to check generation status.")
                    if (!failure.retryable || transientErrors >= 8) {
                        return failure
                    }
                    transientErrors++
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                transientErrors++
                Log.w(TAG, "Transient polling error ($transientErrors): ${e.message}")
                if (transientErrors >= 12) {
                    return RepoResult.Failure(
                        message = formatNetworkError(e),
                        errorCode = "POLL_NETWORK_FAILURE",
                        retryable = true
                    )
                }
            }

            delay(pollIntervalMs)
        }
    }

    suspend fun downloadVideo(
        job: VideoGenerationJob,
        onProgress: (DownloadProgressUpdate) -> Unit
    ): VideoDownloadResult {
        val url = job.downloadUrl
        if (!job.isDownloadReady || url.isNullOrBlank()) {
            return VideoDownloadResult.Expired(
                "Video download URL is unavailable or expired. Resume or retry generation to obtain a valid MP4."
            )
        }

        val result = downloader.downloadVideo(job.id, url, onProgress)
        when (result) {
            is VideoDownloadResult.Success -> {
                historyDao.updateLocalDownload(
                    jobId = job.id,
                    localUri = result.contentUri.toString(),
                    displayName = result.displayName
                )
            }
            is VideoDownloadResult.Expired -> {
                historyDao.markExpired(
                    jobId = job.id,
                    status = JobStatus.EXPIRED.name,
                    errorCode = "URL_EXPIRED",
                    errorMessage = result.message
                )
            }
            is VideoDownloadResult.Error -> Unit
        }
        return result
    }

    suspend fun deleteHistoryItem(jobId: String) {
        val persisted = settingsStore.settingsFlow.first().activeJobId
        if (persisted == jobId) {
            settingsStore.saveActiveJobId(null)
        }
        historyDao.deleteById(jobId)
    }

    private fun parseFailure(response: Response<*>, fallback: String): RepoResult.Failure {
        val rawBody = runCatching { response.errorBody()?.string() }.getOrNull()
        val parsed = rawBody?.let { runCatching { errorAdapter.fromJson(it) }.getOrNull() }
        val message = parsed?.message?.takeIf { it.isNotBlank() } ?: "$fallback (HTTP ${response.code()})"
        val errorCode = parsed?.errorCode
        val retryable = parsed?.retryable ?: (response.code() >= 500 || response.code() == 429)
        return RepoResult.Failure(
            message = message,
            errorCode = errorCode,
            retryable = retryable && errorCode != "API_KEY_MISSING"
        )
    }

    private fun formatNetworkError(e: Exception): String {
        return when (e) {
            is IllegalArgumentException -> e.message ?: "Invalid backend URL."
            is IOException ->
                "Cannot reach AI Master backend (${e.localizedMessage ?: "connection error"}). " +
                    "Verify the backend server is running and check the URL in API Config."
            else -> e.localizedMessage ?: "Unexpected network error."
        }
    }

    companion object {
        private const val TAG = "VideoRepository"
    }
}
