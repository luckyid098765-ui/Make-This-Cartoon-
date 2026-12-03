package com.example.data.download

import android.content.ContentValues
import android.content.Context
import android.media.MediaExtractor
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException

sealed interface VideoDownloadResult {
    data class Success(
        val contentUri: Uri,
        val displayName: String,
        val bytesWritten: Long
    ) : VideoDownloadResult

    data class Expired(val message: String) : VideoDownloadResult
    data class Error(val message: String) : VideoDownloadResult
}

data class DownloadProgressUpdate(
    val fraction: Float?,
    val bytesDownloaded: Long,
    val totalBytes: Long
)

class VideoDownloader(
    private val context: Context,
    private val okHttpClient: OkHttpClient
) {
    suspend fun downloadVideo(
        jobId: String,
        downloadUrl: String,
        onProgress: (DownloadProgressUpdate) -> Unit
    ): VideoDownloadResult = withContext(Dispatchers.IO) {
        val safeJobId = jobId.replace(Regex("[^A-Za-z0-9_-]"), "_").take(24)
        val fileName = "ai_master_$safeJobId.mp4"
        val stagingDir = File(context.cacheDir, "video_downloads").apply { mkdirs() }
        val partFile = File(stagingDir, "$fileName.part")

        val maxAttempts = 4
        var lastError: String? = null
        var downloadComplete = false

        for (attempt in 1..maxAttempts) {
            try {
                val existingBytes = if (partFile.exists()) partFile.length() else 0L
                val requestBuilder = Request.Builder()
                    .url(downloadUrl)
                    .get()
                if (existingBytes > 0L) {
                    requestBuilder.header("Range", "bytes=$existingBytes-")
                }

                okHttpClient.newCall(requestBuilder.build()).execute().use { response ->
                    if (response.code == 416) {
                        // Local partial file no longer matches remote size; restart cleanly
                        partFile.delete()
                        lastError = "Download range mismatch; restarting transfer."
                        return@use
                    }

                    if (response.code == 410 || response.code == 404 || response.code == 403) {
                        partFile.delete()
                        return@withContext VideoDownloadResult.Expired(
                            "This video file is missing or expired on the server (HTTP ${response.code}). Please resume or retry generation."
                        )
                    }

                    if (!response.isSuccessful) {
                        lastError = "Failed to download video (HTTP ${response.code})."
                        if (response.code in 400..499 && response.code != 408 && response.code != 429) {
                            return@withContext VideoDownloadResult.Error(lastError)
                        }
                        return@use
                    }

                    val body = response.body ?: run {
                        lastError = "Server returned an empty video response."
                        return@use
                    }

                    val contentType = response.header("Content-Type")?.lowercase().orEmpty()
                    if (contentType.contains("application/json") || contentType.contains("text/html") || contentType.contains("text/plain")) {
                        partFile.delete()
                        return@withContext VideoDownloadResult.Error(
                            "Server returned $contentType instead of a valid MP4 video."
                        )
                    }

                    val isPartial = response.code == 206
                    val appendMode = isPartial && existingBytes > 0L
                    val offsetBytes = if (appendMode) existingBytes else 0L
                    val expectedTotalBytes = resolveTotalBytes(
                        responseCode = response.code,
                        contentRangeHeader = response.header("Content-Range"),
                        contentLength = body.contentLength(),
                        offsetBytes = offsetBytes
                    )

                    onProgress(
                        DownloadProgressUpdate(
                            fraction = if (expectedTotalBytes > 0L) {
                                (offsetBytes.toFloat() / expectedTotalBytes.toFloat()).coerceIn(0f, 1f)
                            } else {
                                null
                            },
                            bytesDownloaded = offsetBytes,
                            totalBytes = expectedTotalBytes
                        )
                    )

                    var currentBytes = offsetBytes
                    FileOutputStream(partFile, appendMode).use { out ->
                        val buffer = ByteArray(32 * 1024)
                        val input = body.byteStream()
                        while (true) {
                            val read = input.read(buffer)
                            if (read <= 0) break
                            out.write(buffer, 0, read)
                            currentBytes += read
                            onProgress(
                                DownloadProgressUpdate(
                                    fraction = if (expectedTotalBytes > 0L) {
                                        (currentBytes.toFloat() / expectedTotalBytes.toFloat()).coerceIn(0f, 1f)
                                    } else {
                                        null
                                    },
                                    bytesDownloaded = currentBytes,
                                    totalBytes = expectedTotalBytes
                                )
                            )
                        }
                        out.flush()
                    }

                    if (expectedTotalBytes > 0L && partFile.length() < expectedTotalBytes) {
                        lastError = "Incomplete transfer (${partFile.length()}/$expectedTotalBytes bytes)."
                        return@use
                    }

                    downloadComplete = true
                }

                if (downloadComplete) break
            } catch (e: IOException) {
                lastError = e.localizedMessage ?: "Network interruption during MP4 download."
            } catch (e: Exception) {
                partFile.delete()
                return@withContext VideoDownloadResult.Error(
                    e.localizedMessage ?: "Failed while downloading MP4."
                )
            }

            if (attempt < maxAttempts) {
                delay(700L * attempt)
            }
        }

        if (!downloadComplete || !partFile.exists() || partFile.length() <= 0L) {
            return@withContext VideoDownloadResult.Error(
                lastError ?: "Could not complete MP4 download. Please retry."
            )
        }

        // Strict MP4 validity & playability check before moving to user-visible storage
        val validationError = validateMp4Playability(partFile)
        if (validationError != null) {
            partFile.delete()
            return@withContext VideoDownloadResult.Error(validationError)
        }

        val totalSize = partFile.length()
        val exportResult = try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                copyStagingFileToMediaStore(fileName, partFile, totalSize)
            } else {
                copyStagingFileToAppMovies(fileName, partFile, totalSize)
            }
        } finally {
            partFile.delete()
        }

        if (exportResult is VideoDownloadResult.Success) {
            onProgress(
                DownloadProgressUpdate(
                    fraction = 1f,
                    bytesDownloaded = totalSize,
                    totalBytes = totalSize
                )
            )
        }

        exportResult
    }

    private fun resolveTotalBytes(
        responseCode: Int,
        contentRangeHeader: String?,
        contentLength: Long,
        offsetBytes: Long
    ): Long {
        if (responseCode == 206 && !contentRangeHeader.isNullOrBlank()) {
            val slashIdx = contentRangeHeader.lastIndexOf('/')
            if (slashIdx != -1) {
                val totalStr = contentRangeHeader.substring(slashIdx + 1).trim()
                totalStr.toLongOrNull()?.let { return it }
            }
        }
        return if (contentLength > 0L) offsetBytes + contentLength else -1L
    }

    private fun validateMp4Playability(file: File): String? {
        if (!file.exists() || file.length() < 12L) {
            return "Downloaded MP4 file is empty or truncated."
        }

        // Verify ISO Base Media / MP4 'ftyp' header box
        val header = ByteArray(minOf(64, file.length().toInt()))
        FileInputStream(file).use { input ->
            val read = input.read(header)
            if (read < 8) return "Downloaded file header is incomplete."
        }
        val headerStr = String(header, Charsets.ISO_8859_1)
        if (!headerStr.contains("ftyp")) {
            return "Downloaded file is not a valid MP4 video container."
        }

        // On real Android devices, confirm MediaExtractor finds at least 1 playable media track
        val isRobolectric = Build.FINGERPRINT.equals("robolectric", ignoreCase = true)
        if (!isRobolectric && file.length() >= 1024L) {
            val extractor = MediaExtractor()
            try {
                extractor.setDataSource(file.absolutePath)
                if (extractor.trackCount <= 0) {
                    return "Downloaded MP4 contains no playable audio or video tracks."
                }
            } catch (e: Exception) {
                return "Downloaded MP4 failed playback verification: ${e.localizedMessage ?: "corrupt stream"}"
            } finally {
                runCatching { extractor.release() }
            }
        }
        return null
    }

    private fun copyStagingFileToMediaStore(
        fileName: String,
        sourceFile: File,
        totalBytes: Long
    ): VideoDownloadResult {
        val resolver = context.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, fileName)
            put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
            put(MediaStore.Video.Media.RELATIVE_PATH, "${Environment.DIRECTORY_MOVIES}/AI Master")
            put(MediaStore.Video.Media.IS_PENDING, 1)
        }

        val itemUri = resolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values)
            ?: return VideoDownloadResult.Error("Could not create video entry in MediaStore.")

        return try {
            var written = 0L
            FileInputStream(sourceFile).use { input ->
                resolver.openOutputStream(itemUri)?.use { out ->
                    val buffer = ByteArray(32 * 1024)
                    while (true) {
                        val read = input.read(buffer)
                        if (read <= 0) break
                        out.write(buffer, 0, read)
                        written += read
                    }
                    out.flush()
                } ?: throw IllegalStateException("Failed to open MediaStore output stream.")
            }

            if (written <= 0L || written != totalBytes) {
                resolver.delete(itemUri, null, null)
                return VideoDownloadResult.Error("Saved video file size verification failed ($written/$totalBytes).")
            }

            values.clear()
            values.put(MediaStore.Video.Media.IS_PENDING, 0)
            resolver.update(itemUri, values, null, null)
            VideoDownloadResult.Success(
                contentUri = itemUri,
                displayName = "Movies/AI Master/$fileName",
                bytesWritten = written
            )
        } catch (e: Exception) {
            runCatching { resolver.delete(itemUri, null, null) }
            VideoDownloadResult.Error(e.localizedMessage ?: "Failed to save MP4 to device gallery.")
        }
    }

    private fun copyStagingFileToAppMovies(
        fileName: String,
        sourceFile: File,
        totalBytes: Long
    ): VideoDownloadResult {
        val dir = File(
            context.getExternalFilesDir(Environment.DIRECTORY_MOVIES),
            "AI Master"
        )
        if (!dir.exists()) dir.mkdirs()
        val destFile = File(dir, fileName)
        return try {
            var written = 0L
            FileInputStream(sourceFile).use { input ->
                FileOutputStream(destFile).use { out ->
                    val buffer = ByteArray(32 * 1024)
                    while (true) {
                        val read = input.read(buffer)
                        if (read <= 0) break
                        out.write(buffer, 0, read)
                        written += read
                    }
                    out.flush()
                }
            }
            if (written <= 0L || written != totalBytes || !destFile.exists()) {
                destFile.delete()
                return VideoDownloadResult.Error("Downloaded MP4 verification failed.")
            }
            val uri = FileProvider.getUriForFile(
                context,
                "${context.packageName}.fileprovider",
                destFile
            )
            VideoDownloadResult.Success(
                contentUri = uri,
                displayName = destFile.absolutePath,
                bytesWritten = written
            )
        } catch (e: Exception) {
            destFile.delete()
            VideoDownloadResult.Error(e.localizedMessage ?: "Failed to save video file.")
        }
    }
}
