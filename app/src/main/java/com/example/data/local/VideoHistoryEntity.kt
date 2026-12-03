package com.example.data.local

import androidx.room.Entity
import androidx.room.PrimaryKey
import com.example.data.model.JobStatus
import com.example.data.model.VideoGenerationJob

@Entity(tableName = "video_history")
data class VideoHistoryEntity(
    @PrimaryKey val id: String,
    val prompt: String,
    val provider: String,
    val providerName: String,
    val model: String,
    val aspectRatio: String,
    val durationSeconds: Int,
    val actualVideoDurationSeconds: Double?,
    val status: String,
    val progressPercent: Int?,
    val stageMessage: String,
    val totalScenes: Int,
    val completedScenes: Int,
    val currentSceneIndex: Int,
    val canResume: Boolean,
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
    val localFileUri: String?,
    val localDisplayName: String?
) {
    fun toDomain(): VideoGenerationJob = VideoGenerationJob(
        id = id,
        prompt = prompt,
        provider = provider,
        providerName = providerName,
        model = model,
        aspectRatio = aspectRatio,
        durationSeconds = durationSeconds,
        actualVideoDurationSeconds = actualVideoDurationSeconds,
        status = JobStatus.fromWire(status),
        progressPercent = progressPercent,
        stageMessage = stageMessage,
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

    companion object {
        fun fromDomain(job: VideoGenerationJob): VideoHistoryEntity = VideoHistoryEntity(
            id = job.id,
            prompt = job.prompt,
            provider = job.provider,
            providerName = job.providerName,
            model = job.model,
            aspectRatio = job.aspectRatio,
            durationSeconds = job.durationSeconds,
            actualVideoDurationSeconds = job.actualVideoDurationSeconds,
            status = job.status.name,
            progressPercent = job.progressPercent,
            stageMessage = job.stageMessage,
            totalScenes = job.totalScenes,
            completedScenes = job.completedScenes,
            currentSceneIndex = job.currentSceneIndex,
            canResume = job.canResume,
            elapsedSeconds = job.elapsedSeconds,
            downloadUrl = job.downloadUrl,
            fileVerified = job.fileVerified,
            contentType = job.contentType,
            contentLength = job.contentLength,
            expiresAtMs = job.expiresAtMs,
            errorMessage = job.errorMessage,
            errorCode = job.errorCode,
            retryable = job.retryable,
            createdAtMs = job.createdAtMs,
            updatedAtMs = job.updatedAtMs,
            localFileUri = job.localFileUri,
            localDisplayName = job.localDisplayName
        )
    }
}
