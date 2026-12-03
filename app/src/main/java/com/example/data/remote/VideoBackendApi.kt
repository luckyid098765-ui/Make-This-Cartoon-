package com.example.data.remote

import com.example.data.model.GenerateVideoRequest
import com.example.data.model.HealthDto
import com.example.data.model.JobEnvelopeDto
import com.example.data.model.JobsListDto
import com.example.data.model.ProvidersEnvelopeDto
import retrofit2.Response
import retrofit2.http.Body
import retrofit2.http.GET
import retrofit2.http.Header
import retrofit2.http.POST
import retrofit2.http.Path

interface VideoBackendApi {
    @GET("api/v1/health")
    suspend fun getHealth(): Response<HealthDto>

    @GET("api/v1/config/providers")
    suspend fun getProviders(): Response<ProvidersEnvelopeDto>

    @POST("api/v1/videos/generate")
    suspend fun generateVideo(
        @Header("Idempotency-Key") idempotencyKey: String,
        @Body request: GenerateVideoRequest
    ): Response<JobEnvelopeDto>

    @GET("api/v1/videos")
    suspend fun listJobs(): Response<JobsListDto>

    @GET("api/v1/videos/{jobId}")
    suspend fun getJobStatus(
        @Path("jobId") jobId: String
    ): Response<JobEnvelopeDto>

    @POST("api/v1/videos/{jobId}/resume")
    suspend fun resumeJob(
        @Path("jobId") jobId: String
    ): Response<JobEnvelopeDto>

    @POST("api/v1/videos/{jobId}/pause")
    suspend fun pauseJob(
        @Path("jobId") jobId: String
    ): Response<JobEnvelopeDto>

    @POST("api/v1/videos/{jobId}/retry")
    suspend fun retryJob(
        @Path("jobId") jobId: String
    ): Response<JobEnvelopeDto>
}
