package com.example.data.model

import com.squareup.moshi.JsonClass

enum class JobStatus {
    QUEUED,
    PROCESSING,
    ASSEMBLING,
    VERIFYING_FILE,
    PAUSED,
    SUCCEEDED,
    FAILED,
    EXPIRED;

    val isActive: Boolean
        get() = this == QUEUED || this == PROCESSING || this == ASSEMBLING || this == VERIFYING_FILE

    val isTerminal: Boolean
        get() = this == SUCCEEDED || this == FAILED || this == EXPIRED || this == PAUSED

    companion object {
        fun fromWire(value: String?): JobStatus {
            return entries.firstOrNull { it.name.equals(value, ignoreCase = true) } ?: FAILED
        }
    }
}

enum class AspectRatioOption(val wireValue: String, val label: String) {
    LANDSCAPE("16:9", "16:9 Cinema"),
    PORTRAIT("9:16", "9:16 Vertical"),
    SQUARE("1:1", "1:1 Square")
}

enum class DurationOption(val seconds: Int, val label: String) {
    MIN_10(600, "10 Min"),
    MIN_15(900, "15 Min"),
    MIN_20(1200, "20 Min"),
    MIN_30(1800, "30 Min")
}

data class VideoGenerationJob(
    val id: String,
    val prompt: String,
    val provider: String,
    val providerName: String,
    val model: String,
    val aspectRatio: String,
    val durationSeconds: Int,
    val actualVideoDurationSeconds: Double? = null,
    val status: JobStatus,
    val progressPercent: Int?,
    val stageMessage: String,
    val totalScenes: Int = 0,
    val completedScenes: Int = 0,
    val currentSceneIndex: Int = 0,
    val canResume: Boolean = false,
    val elapsedSeconds: Long,
    val downloadUrl: String?,
    val fileVerified: Boolean,
    val contentType: String?,
    val contentLength: Long?,
    val expiresAtMs: Long?,
    val errorMessage: String?,
    val errorCode: String?,
    val retryable: Boolean,
    val createdAtMs: Long,
    val updatedAtMs: Long,
    val localFileUri: String? = null,
    val localDisplayName: String? = null
) {
    val isExpiredNow: Boolean
        get() = status == JobStatus.EXPIRED || (expiresAtMs != null && System.currentTimeMillis() > expiresAtMs)

    val isDownloadReady: Boolean
        get() = status == JobStatus.SUCCEEDED && fileVerified && !downloadUrl.isNullOrBlank() && !isExpiredNow

    val effectiveDurationSeconds: Int
        get() = actualVideoDurationSeconds?.toInt()?.takeIf { it > 0 } ?: durationSeconds

    val formattedDuration: String
        get() {
            val total = effectiveDurationSeconds
            val mins = total / 60
            val secs = total % 60
            return "%02d:%02d".format(mins, secs)
        }
}

data class BackendHealth(
    val configured: Boolean,
    val activeProvider: String,
    val activeProviderName: String,
    val activeModel: String,
    val requiredEnvVar: String,
    val supportedDurationsSeconds: List<Int> = listOf(600, 900, 1200, 1800),
    val setupInstructions: String?
)

data class ProviderInfo(
    val id: String,
    val displayName: String,
    val envVar: String,
    val configured: Boolean,
    val defaultModel: String,
    val supportedModels: List<String>,
    val supportsProgressPercent: Boolean,
    val docsUrl: String
)

@JsonClass(generateAdapter = true)
data class GenerateVideoRequest(
    val prompt: String,
    val provider: String? = null,
    val model: String? = null,
    val aspectRatio: String = "16:9",
    val durationSeconds: Int = 600,
    val clientRequestId: String
)

@JsonClass(generateAdapter = true)
data class JobDto(
    val id: String,
    val prompt: String,
    val provider: String,
    val providerName: String? = null,
    val model: String,
    val aspectRatio: String = "16:9",
    val durationSeconds: Int = 600,
    val actualVideoDurationSeconds: Double? = null,
    val status: String,
    val progressPercent: Int? = null,
    val stageMessage: String? = null,
    val totalScenes: Int = 0,
    val completedScenes: Int = 0,
    val currentSceneIndex: Int = 0,
    val canResume: Boolean = false,
    val elapsedSeconds: Long = 0L,
    val downloadUrl: String? = null,
    val fileVerified: Boolean = false,
    val contentType: String? = null,
    val contentLength: Long? = null,
    val expiresAtMs: Long? = null,
    val errorMessage: String? = null,
    val errorCode: String? = null,
    val retryable: Boolean = false,
    val createdAtMs: Long = 0L,
    val updatedAtMs: Long = 0L
) {
    fun toDomain(
        localFileUri: String? = null,
        localDisplayName: String? = null
    ): VideoGenerationJob {
        return VideoGenerationJob(
            id = id,
            prompt = prompt,
            provider = provider,
            providerName = providerName ?: provider,
            model = model,
            aspectRatio = aspectRatio,
            durationSeconds = durationSeconds,
            actualVideoDurationSeconds = actualVideoDurationSeconds,
            status = JobStatus.fromWire(status),
            progressPercent = progressPercent,
            stageMessage = stageMessage ?: status,
            totalScenes = totalScenes,
            completedScenes = completedScenes,
            currentSceneIndex = currentSceneIndex,
            canResume = canResume,
            elapsedSeconds = elapsedSeconds,
            downloadUrl = downloadUrl,
            fileVerified = fileVerified,
            contentType = contentType,
            contentLength = contentLength,
            expiresAtMs = expiresAtMs,
            errorMessage = errorMessage,
            errorCode = errorCode,
            retryable = retryable,
            createdAtMs = createdAtMs,
            updatedAtMs = updatedAtMs,
            localFileUri = localFileUri,
            localDisplayName = localDisplayName
        )
    }
}

@JsonClass(generateAdapter = true)
data class JobEnvelopeDto(
    val job: JobDto,
    val deduplicated: Boolean = false
)

@JsonClass(generateAdapter = true)
data class JobsListDto(
    val jobs: List<JobDto>
)

@JsonClass(generateAdapter = true)
data class HealthDto(
    val status: String,
    val configured: Boolean,
    val activeProvider: String,
    val activeProviderName: String,
    val activeModel: String,
    val requiredEnvVar: String,
    val supportedDurationsSeconds: List<Int> = listOf(600, 900, 1200, 1800),
    val setupInstructions: String? = null
) {
    fun toDomain() = BackendHealth(
        configured = configured,
        activeProvider = activeProvider,
        activeProviderName = activeProviderName,
        activeModel = activeModel,
        requiredEnvVar = requiredEnvVar,
        supportedDurationsSeconds = supportedDurationsSeconds,
        setupInstructions = setupInstructions
    )
}

@JsonClass(generateAdapter = true)
data class ProviderDto(
    val id: String,
    val displayName: String,
    val envVar: String,
    val configured: Boolean,
    val defaultModel: String,
    val supportedModels: List<String>,
    val supportsProgressPercent: Boolean,
    val docsUrl: String
) {
    fun toDomain() = ProviderInfo(
        id = id,
        displayName = displayName,
        envVar = envVar,
        configured = configured,
        defaultModel = defaultModel,
        supportedModels = supportedModels,
        supportsProgressPercent = supportsProgressPercent,
        docsUrl = docsUrl
    )
}

@JsonClass(generateAdapter = true)
data class ProvidersEnvelopeDto(
    val activeProvider: String,
    val providers: List<ProviderDto>
)

@JsonClass(generateAdapter = true)
data class ApiErrorDto(
    val errorCode: String? = null,
    val message: String? = null,
    val retryable: Boolean? = null
)
