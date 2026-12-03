package com.example

import android.content.Context
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.download.VideoDownloadResult
import com.example.data.download.VideoDownloader
import com.example.data.local.AppDatabase
import com.example.data.local.AppSettingsDataStore
import com.example.data.model.DurationOption
import com.example.data.model.JobStatus
import com.example.data.model.VideoGenerationJob
import com.example.data.remote.BackendClientFactory
import com.example.data.repository.RepoResult
import com.example.data.repository.VideoRepository
import com.example.ui.components.VideoResultCard
import com.example.ui.screens.StudioScreen
import com.example.ui.theme.AiMasterTheme
import com.example.ui.viewmodel.DownloadUiState
import com.example.ui.viewmodel.StudioUiState
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.net.InetSocketAddress
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class VideoStudioRobolectricTest {

    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var context: Context
    private lateinit var database: AppDatabase
    private lateinit var server: HttpServer
    private lateinit var baseUrl: String

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        database = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
    }

    @After
    fun tearDown() {
        if (this::server.isInitialized) {
            server.stop(0)
        }
        database.close()
    }

    @Test
    fun `end to end multi-scene polling pause resume and verified MP4 download work against HTTP backend`() = runTest {
        val pollAttempts = AtomicInteger(0)
        val submitAttempts = AtomicInteger(0)
        val fakeMp4 = byteArrayOf(
            0x00, 0x00, 0x00, 0x18, 0x66, 0x74, 0x79, 0x70, 0x6D, 0x70, 0x34, 0x32,
            0x00, 0x00, 0x00, 0x00, 0x6D, 0x70, 0x34, 0x32, 0x69, 0x73, 0x6F, 0x6D
        )

        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        baseUrl = "http://127.0.0.1:${server.address.port}"

        server.createContext("/api/v1/health") { ex ->
            val body = """
                {"status":"ok","configured":true,"activeProvider":"gemini_veo","activeProviderName":"Google Gemini Veo","activeModel":"veo-3.0-generate-001","requiredEnvVar":"GEMINI_API_KEY","supportedDurationsSeconds":[600,900,1200,1800]}
            """.trimIndent().toByteArray()
            ex.responseHeaders.add("Content-Type", "application/json")
            ex.sendResponseHeaders(200, body.size.toLong())
            ex.responseBody.use { it.write(body) }
        }

        server.createContext("/api/v1/videos/generate") { ex ->
            val attempt = submitAttempts.incrementAndGet()
            if (attempt == 1) {
                val err = """{"errorCode":"TEMPORARY_OVERLOAD","message":"Busy"}""".toByteArray()
                ex.responseHeaders.add("Content-Type", "application/json")
                ex.sendResponseHeaders(503, err.size.toLong())
                ex.responseBody.use { it.write(err) }
                return@createContext
            }
            val body = """
                {"job":{"id":"vid_long_30m","prompt":"Neon rainforest","provider":"gemini_veo","providerName":"Google Gemini Veo","model":"veo-3.0-generate-001","aspectRatio":"16:9","durationSeconds":1800,"status":"QUEUED","progressPercent":0,"stageMessage":"Planned 12 scenes","totalScenes":12,"completedScenes":0,"currentSceneIndex":0,"canResume":false,"elapsedSeconds":1,"downloadUrl":null,"fileVerified":false,"retryable":false,"createdAtMs":1000,"updatedAtMs":1000},"deduplicated":false}
            """.trimIndent().toByteArray()
            ex.responseHeaders.add("Content-Type", "application/json")
            ex.sendResponseHeaders(202, body.size.toLong())
            ex.responseBody.use { it.write(body) }
        }

        server.createContext("/api/v1/videos/vid_long_30m/pause") { ex ->
            val body = """
                {"job":{"id":"vid_long_30m","prompt":"Neon rainforest","provider":"gemini_veo","providerName":"Google Gemini Veo","model":"veo-3.0-generate-001","aspectRatio":"16:9","durationSeconds":1800,"status":"PAUSED","progressPercent":42,"stageMessage":"Paused — scene progress saved","totalScenes":12,"completedScenes":6,"currentSceneIndex":6,"canResume":true,"elapsedSeconds":240,"downloadUrl":null,"fileVerified":false,"retryable":true,"createdAtMs":1000,"updatedAtMs":240000}}
            """.trimIndent().toByteArray()
            ex.responseHeaders.add("Content-Type", "application/json")
            ex.sendResponseHeaders(200, body.size.toLong())
            ex.responseBody.use { it.write(body) }
        }

        server.createContext("/api/v1/videos/vid_long_30m/resume") { ex ->
            val body = """
                {"job":{"id":"vid_long_30m","prompt":"Neon rainforest","provider":"gemini_veo","providerName":"Google Gemini Veo","model":"veo-3.0-generate-001","aspectRatio":"16:9","durationSeconds":1800,"status":"QUEUED","progressPercent":42,"stageMessage":"Resuming from scene 7/12...","totalScenes":12,"completedScenes":6,"currentSceneIndex":6,"canResume":false,"elapsedSeconds":240,"downloadUrl":null,"fileVerified":false,"retryable":false,"createdAtMs":1000,"updatedAtMs":241000},"deduplicated":false}
            """.trimIndent().toByteArray()
            ex.responseHeaders.add("Content-Type", "application/json")
            ex.sendResponseHeaders(202, body.size.toLong())
            ex.responseBody.use { it.write(body) }
        }

        server.createContext("/api/v1/videos/vid_long_30m/download") { ex ->
            ex.responseHeaders.add("Content-Type", "video/mp4")
            ex.sendResponseHeaders(200, fakeMp4.size.toLong())
            ex.responseBody.use { it.write(fakeMp4) }
        }

        server.createContext("/api/v1/videos/missing_404/download") { ex ->
            val err = """{"errorCode":"JOB_NOT_FOUND","message":"Not found"}""".toByteArray()
            ex.responseHeaders.add("Content-Type", "application/json")
            ex.sendResponseHeaders(404, err.size.toLong())
            ex.responseBody.use { it.write(err) }
        }

        server.createContext("/api/v1/videos/bad_payload/download") { ex ->
            val html = "<html><body>Broken</body></html>".toByteArray()
            ex.responseHeaders.add("Content-Type", "text/html")
            ex.sendResponseHeaders(200, html.size.toLong())
            ex.responseBody.use { it.write(html) }
        }

        server.createContext("/api/v1/videos/vid_long_30m") { ex ->
            val n = pollAttempts.incrementAndGet()
            val payload = when {
                n == 1 -> """
                {"job":{"id":"vid_long_30m","prompt":"Neon rainforest","provider":"gemini_veo","providerName":"Google Gemini Veo","model":"veo-3.0-generate-001","aspectRatio":"16:9","durationSeconds":1800,"status":"PROCESSING","progressPercent":50,"stageMessage":"Scene 7/12 rendering","totalScenes":12,"completedScenes":6,"currentSceneIndex":6,"canResume":false,"elapsedSeconds":250,"downloadUrl":null,"fileVerified":false,"retryable":false,"createdAtMs":1000,"updatedAtMs":250000}}
                """.trimIndent()
                n == 2 -> """
                {"job":{"id":"vid_long_30m","prompt":"Neon rainforest","provider":"gemini_veo","providerName":"Google Gemini Veo","model":"veo-3.0-generate-001","aspectRatio":"16:9","durationSeconds":1800,"status":"ASSEMBLING","progressPercent":92,"stageMessage":"Combining 12 scenes & syncing audio...","totalScenes":12,"completedScenes":12,"currentSceneIndex":11,"canResume":false,"elapsedSeconds":380,"downloadUrl":null,"fileVerified":false,"retryable":false,"createdAtMs":1000,"updatedAtMs":380000}}
                """.trimIndent()
                else -> """
                {"job":{"id":"vid_long_30m","prompt":"Neon rainforest","provider":"gemini_veo","providerName":"Google Gemini Veo","model":"veo-3.0-generate-001","aspectRatio":"16:9","durationSeconds":1800,"actualVideoDurationSeconds":1800.0,"status":"SUCCEEDED","progressPercent":100,"stageMessage":"MP4 ready (30m, audio synced)","totalScenes":12,"completedScenes":12,"currentSceneIndex":11,"canResume":false,"elapsedSeconds":410,"downloadUrl":"$baseUrl/api/v1/videos/vid_long_30m/download","fileVerified":true,"contentType":"video/mp4","contentLength":${fakeMp4.size},"retryable":false,"createdAtMs":1000,"updatedAtMs":410000}}
                """.trimIndent()
            }
            val bytes = payload.toByteArray()
            ex.responseHeaders.add("Content-Type", "application/json")
            ex.sendResponseHeaders(200, bytes.size.toLong())
            ex.responseBody.use { it.write(bytes) }
        }

        server.start()

        val clientFactory = BackendClientFactory()
        val settingsStore = AppSettingsDataStore(context)
        val downloader = VideoDownloader(context, clientFactory.downloadHttpClient)
        val repo = VideoRepository(
            clientFactory = clientFactory,
            historyDao = database.videoHistoryDao(),
            settingsStore = settingsStore,
            downloader = downloader
        )

        assertTrue(repo.saveBackendSettings(baseUrl, "gemini_veo", "veo-3.0-generate-001") is RepoResult.Success)
        val health = repo.checkHealth()
        assertTrue(health is RepoResult.Success && health.data.configured)

        // Submit 30-minute (1800s) job; triggers 503 retry -> 202
        val submitted = repo.submitGeneration(
            prompt = "Neon rainforest",
            aspectRatio = "16:9",
            durationSeconds = 1800,
            clientRequestId = "req-1800"
        )
        assertTrue(submitted is RepoResult.Success)
        assertEquals(2, submitAttempts.get())

        // Verify pause & startup recovery persistence
        val pausedRes = repo.pauseJob("vid_long_30m")
        assertTrue(pausedRes is RepoResult.Success)
        assertEquals(JobStatus.PAUSED, (pausedRes as RepoResult.Success).data.status)

        val recovered = repo.findResumableOrActiveJob()
        assertNotNull(recovered)
        assertEquals("vid_long_30m", recovered?.id)

        // Resume job and poll through PROCESSING -> ASSEMBLING -> SUCCEEDED
        val resumed = repo.resumeJob("vid_long_30m")
        assertTrue(resumed is RepoResult.Success)

        val updates = mutableListOf<VideoGenerationJob>()
        val finalResult = repo.pollJobUntilTerminal(
            jobId = "vid_long_30m",
            pollIntervalMs = 15L
        ) { updates.add(it) }

        assertTrue(finalResult is RepoResult.Success)
        val finalJob = (finalResult as RepoResult.Success).data
        assertEquals(JobStatus.SUCCEEDED, finalJob.status)
        assertEquals(1800, finalJob.durationSeconds)
        assertTrue(finalJob.isDownloadReady)
        assertTrue(updates.any { it.status == JobStatus.ASSEMBLING })

        // Valid MP4 download succeeds
        val downloadResult = repo.downloadVideo(finalJob) {}
        assertTrue(downloadResult is VideoDownloadResult.Success)
        assertEquals(fakeMp4.size.toLong(), (downloadResult as VideoDownloadResult.Success).bytesWritten)

        // 404 link never fakes success
        val missingJob = finalJob.copy(id = "missing_404", downloadUrl = "$baseUrl/api/v1/videos/missing_404/download")
        val missingRes = repo.downloadVideo(missingJob) {}
        assertTrue(missingRes is VideoDownloadResult.Expired)

        // Non-MP4 HTML response never fakes success
        val badJob = finalJob.copy(id = "bad_payload", downloadUrl = "$baseUrl/api/v1/videos/bad_payload/download")
        val badRes = repo.downloadVideo(badJob) {}
        assertTrue(badRes is VideoDownloadResult.Error)
    }

    @Test
    fun `studio screen exposes 10 15 20 and 30 minute duration chips and hides download while active`() {
        var selectedDuration: DurationOption? = null
        val assemblingJob = sampleJob(
            status = JobStatus.ASSEMBLING,
            fileVerified = false,
            downloadUrl = null
        )
        composeRule.setContent {
            AiMasterTheme {
                StudioScreen(
                    state = StudioUiState(
                        prompt = "Ocean waves",
                        activeJob = assemblingJob
                    ),
                    onPromptChange = {},
                    onAspectRatioSelected = {},
                    onDurationSelected = { selectedDuration = it },
                    onGenerateClick = {},
                    onResumeClick = {},
                    onPauseTracking = {},
                    onRetryClick = {},
                    onStopTracking = {},
                    onDownloadClick = {},
                    onOpenLocalVideo = {},
                    onOpenConfig = {}
                )
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("duration_chip_600").assertIsDisplayed()
        composeRule.onNodeWithTag("duration_chip_900").assertIsDisplayed()
        composeRule.onNodeWithTag("duration_chip_1200").assertIsDisplayed()
        composeRule.onNodeWithTag("duration_chip_1800").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("generation_progress_card")
            .performScrollTo()
            .assertIsDisplayed()
        composeRule.onNodeWithTag("scene_progress_badge").assertIsDisplayed()
        composeRule.onNodeWithTag("pause_generation_button").assertIsDisplayed()
        composeRule.onNodeWithTag("download_video_button").assertDoesNotExist()
    }

    @Test
    fun `paused or resumable job displays resume button on studio screen`() {
        var resumedId: String? = null
        val pausedJob = sampleJob(
            status = JobStatus.PAUSED,
            fileVerified = false,
            downloadUrl = null,
            canResume = true,
            errorMessage = "Job paused with 6/12 scenes saved."
        )
        composeRule.setContent {
            AiMasterTheme {
                StudioScreen(
                    state = StudioUiState(
                        prompt = "Ocean waves",
                        activeJob = pausedJob,
                        submissionError = pausedJob.errorMessage,
                        submissionErrorCode = "JOB_PAUSED"
                    ),
                    onPromptChange = {},
                    onAspectRatioSelected = {},
                    onDurationSelected = {},
                    onGenerateClick = {},
                    onResumeClick = { resumedId = it },
                    onPauseTracking = {},
                    onRetryClick = {},
                    onStopTracking = {},
                    onDownloadClick = {},
                    onOpenLocalVideo = {},
                    onOpenConfig = {}
                )
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("resume_generation_button")
            .performScrollTo()
            .assertIsDisplayed()
            .performClick()
        assertEquals("vid_test_01", resumedId)
    }

    @Test
    fun `download button appears only for verified succeeded long MP4 job`() {
        val succeededJob = sampleJob(
            status = JobStatus.SUCCEEDED,
            fileVerified = true,
            downloadUrl = "https://example.com/video.mp4"
        )

        composeRule.setContent {
            AiMasterTheme {
                VideoResultCard(
                    job = succeededJob,
                    downloadState = DownloadUiState.Idle,
                    onDownloadClick = {},
                    onOpenLocalVideo = {},
                    onRetryClick = {}
                )
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("download_video_button").assertIsDisplayed()
        composeRule.onNodeWithTag("video_preview_player").assertIsDisplayed()
    }

    @Test
    fun `expired job hides download button and shows retry button`() {
        val expiredJob = sampleJob(
            status = JobStatus.EXPIRED,
            fileVerified = false,
            downloadUrl = null,
            errorMessage = "Download URL expired."
        )

        composeRule.setContent {
            AiMasterTheme {
                VideoResultCard(
                    job = expiredJob,
                    downloadState = DownloadUiState.Idle,
                    onDownloadClick = {},
                    onOpenLocalVideo = {},
                    onRetryClick = {}
                )
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("download_video_button").assertDoesNotExist()
        composeRule.onNodeWithTag("retry_generation_button").assertIsDisplayed()
    }

    private fun sampleJob(
        status: JobStatus,
        fileVerified: Boolean,
        downloadUrl: String?,
        canResume: Boolean = false,
        errorMessage: String? = null
    ) = VideoGenerationJob(
        id = "vid_test_01",
        prompt = "Cinematic neon forest",
        provider = "gemini_veo",
        providerName = "Google Gemini Veo",
        model = "veo-3.0-generate-001",
        aspectRatio = "16:9",
        durationSeconds = 1800,
        actualVideoDurationSeconds = if (status == JobStatus.SUCCEEDED) 1800.0 else null,
        status = status,
        progressPercent = if (status == JobStatus.SUCCEEDED) 100 else 50,
        stageMessage = "Rendering",
        totalScenes = 12,
        completedScenes = if (status == JobStatus.SUCCEEDED) 12 else 6,
        currentSceneIndex = 6,
        canResume = canResume,
        elapsedSeconds = 120L,
        downloadUrl = downloadUrl,
        fileVerified = fileVerified,
        contentType = "video/mp4",
        contentLength = 25_000_000L,
        expiresAtMs = System.currentTimeMillis() + 60_000L,
        errorMessage = errorMessage,
        errorCode = null,
        retryable = true,
        createdAtMs = 1000L,
        updatedAtMs = 2000L
    )
}
