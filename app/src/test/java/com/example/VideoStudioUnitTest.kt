package com.example

import com.example.data.model.DurationOption
import com.example.data.model.GenerateVideoRequest
import com.example.data.model.JobStatus
import com.example.data.remote.BackendClientFactory
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.test.runTest
import okhttp3.Request
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.net.InetSocketAddress
import java.util.concurrent.atomic.AtomicInteger

class VideoStudioUnitTest {

    private lateinit var server: HttpServer
    private lateinit var baseUrl: String

    @Before
    fun setUp() {
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        baseUrl = "http://127.0.0.1:${server.address.port}"
    }

    @After
    fun tearDown() {
        if (this::server.isInitialized) {
            server.stop(0)
        }
    }

    @Test
    fun `duration options cover 10 15 20 and 30 minutes`() {
        val seconds = DurationOption.entries.map { it.seconds }
        assertEquals(listOf(600, 900, 1200, 1800), seconds)
        assertEquals(listOf("10 Min", "15 Min", "20 Min", "30 Min"), DurationOption.entries.map { it.label })
    }

    @Test
    fun `job status and download readiness rules prevent broken links`() {
        assertTrue(JobStatus.QUEUED.isActive)
        assertTrue(JobStatus.PROCESSING.isActive)
        assertTrue(JobStatus.ASSEMBLING.isActive)
        assertTrue(JobStatus.VERIFYING_FILE.isActive)
        assertFalse(JobStatus.PAUSED.isActive)
        assertTrue(JobStatus.PAUSED.isTerminal)
        assertTrue(JobStatus.SUCCEEDED.isTerminal)
        assertTrue(JobStatus.FAILED.isTerminal)
        assertTrue(JobStatus.EXPIRED.isTerminal)
    }

    @Test
    fun `retrofit client handles 503 retry pause resume and verified MP4 Range download`() = runTest {
        val submitAttempts = AtomicInteger(0)
        val fakeMp4 = byteArrayOf(
            0x00, 0x00, 0x00, 0x18, 0x66, 0x74, 0x79, 0x70, 0x6D, 0x70, 0x34, 0x32,
            0x00, 0x00, 0x00, 0x00, 0x6D, 0x70, 0x34, 0x32, 0x69, 0x73, 0x6F, 0x6D
        )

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
                {"job":{"id":"vid_long_01","prompt":"Ocean storm","provider":"gemini_veo","providerName":"Google Gemini Veo","model":"veo-3.0-generate-001","aspectRatio":"16:9","durationSeconds":1800,"status":"QUEUED","progressPercent":0,"stageMessage":"Planned 12 scenes","totalScenes":12,"completedScenes":0,"currentSceneIndex":0,"canResume":false,"elapsedSeconds":0,"downloadUrl":null,"fileVerified":false,"retryable":false,"createdAtMs":1000,"updatedAtMs":1000},"deduplicated":false}
            """.trimIndent().toByteArray()
            ex.responseHeaders.add("Content-Type", "application/json")
            ex.sendResponseHeaders(202, body.size.toLong())
            ex.responseBody.use { it.write(body) }
        }

        server.createContext("/api/v1/videos/vid_long_01/pause") { ex ->
            val body = """
                {"job":{"id":"vid_long_01","prompt":"Ocean storm","provider":"gemini_veo","providerName":"Google Gemini Veo","model":"veo-3.0-generate-001","aspectRatio":"16:9","durationSeconds":1800,"status":"PAUSED","progressPercent":45,"stageMessage":"Paused","totalScenes":12,"completedScenes":6,"currentSceneIndex":6,"canResume":true,"elapsedSeconds":200,"downloadUrl":null,"fileVerified":false,"retryable":true,"createdAtMs":1000,"updatedAtMs":200000}}
            """.trimIndent().toByteArray()
            ex.responseHeaders.add("Content-Type", "application/json")
            ex.sendResponseHeaders(200, body.size.toLong())
            ex.responseBody.use { it.write(body) }
        }

        server.createContext("/api/v1/videos/vid_long_01/resume") { ex ->
            val body = """
                {"job":{"id":"vid_long_01","prompt":"Ocean storm","provider":"gemini_veo","providerName":"Google Gemini Veo","model":"veo-3.0-generate-001","aspectRatio":"16:9","durationSeconds":1800,"actualVideoDurationSeconds":1800.0,"status":"SUCCEEDED","progressPercent":100,"stageMessage":"Ready","totalScenes":12,"completedScenes":12,"currentSceneIndex":11,"canResume":false,"elapsedSeconds":420,"downloadUrl":"$baseUrl/api/v1/videos/vid_long_01/download","fileVerified":true,"contentType":"video/mp4","contentLength":${fakeMp4.size},"retryable":false,"createdAtMs":1000,"updatedAtMs":420000}}
            """.trimIndent().toByteArray()
            ex.responseHeaders.add("Content-Type", "application/json")
            ex.sendResponseHeaders(202, body.size.toLong())
            ex.responseBody.use { it.write(body) }
        }

        server.createContext("/api/v1/videos/vid_long_01/download") { ex ->
            val range = ex.requestHeaders.getFirst("Range")
            if (range != null && range.startsWith("bytes=12-")) {
                val slice = fakeMp4.copyOfRange(12, fakeMp4.size)
                ex.responseHeaders.add("Content-Type", "video/mp4")
                ex.responseHeaders.add("Content-Range", "bytes 12-${fakeMp4.size - 1}/${fakeMp4.size}")
                ex.sendResponseHeaders(206, slice.size.toLong())
                ex.responseBody.use { it.write(slice) }
            } else {
                ex.responseHeaders.add("Content-Type", "video/mp4")
                ex.sendResponseHeaders(200, fakeMp4.size.toLong())
                ex.responseBody.use { it.write(fakeMp4) }
            }
        }

        server.createContext("/api/v1/videos/missing/download") { ex ->
            val err = """{"errorCode":"JOB_NOT_FOUND","message":"Not found"}""".toByteArray()
            ex.responseHeaders.add("Content-Type", "application/json")
            ex.sendResponseHeaders(404, err.size.toLong())
            ex.responseBody.use { it.write(err) }
        }

        server.start()

        val factory = BackendClientFactory()
        val api = factory.getApi(baseUrl)

        val healthRes = api.getHealth()
        assertTrue(healthRes.isSuccessful)
        assertEquals(listOf(600, 900, 1200, 1800), healthRes.body()?.supportedDurationsSeconds)

        val genRes = api.generateVideo(
            idempotencyKey = "req-1",
            request = GenerateVideoRequest(
                prompt = "Ocean storm",
                durationSeconds = 1800,
                clientRequestId = "req-1"
            )
        )
        assertTrue(genRes.isSuccessful)
        assertEquals(2, submitAttempts.get())

        val pausedRes = api.pauseJob("vid_long_01")
        assertTrue(pausedRes.isSuccessful)
        val pausedJob = pausedRes.body()!!.job.toDomain()
        assertEquals(JobStatus.PAUSED, pausedJob.status)
        assertTrue(pausedJob.canResume)
        assertFalse(pausedJob.isDownloadReady)

        val resumedRes = api.resumeJob("vid_long_01")
        assertTrue(resumedRes.isSuccessful)
        val readyJob = resumedRes.body()!!.job.toDomain()
        assertEquals(JobStatus.SUCCEEDED, readyJob.status)
        assertEquals("30:00", readyJob.formattedDuration)
        assertTrue(readyJob.isDownloadReady)

        // Verify Range 206 download contains valid MP4 tail and full 200 contains ftyp header
        factory.downloadHttpClient.newCall(
            Request.Builder().url(readyJob.downloadUrl!!).build()
        ).execute().use { resp ->
            assertEquals(200, resp.code)
            val bytes = resp.body!!.bytes()
            assertTrue(String(bytes, Charsets.ISO_8859_1).contains("ftyp"))
        }

        factory.downloadHttpClient.newCall(
            Request.Builder().url(readyJob.downloadUrl!!).header("Range", "bytes=12-").build()
        ).execute().use { resp ->
            assertEquals(206, resp.code)
            assertEquals(fakeMp4.size - 12, resp.body!!.bytes().size)
        }

        factory.downloadHttpClient.newCall(
            Request.Builder().url("$baseUrl/api/v1/videos/missing/download").build()
        ).execute().use { resp ->
            assertEquals(404, resp.code)
        }
    }
}
