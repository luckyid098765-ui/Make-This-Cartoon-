package com.example.data.remote

import okhttp3.Interceptor
import okhttp3.Response
import java.io.IOException

class RetryInterceptor(
    private val maxRetries: Int = 2,
    private val initialBackoffMs: Long = 350L
) : Interceptor {

    private val retryableCodes = setOf(408, 429, 502, 503, 504)

    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        val isIdempotent = request.method.equals("GET", ignoreCase = true) ||
            request.method.equals("HEAD", ignoreCase = true) ||
            !request.header("Idempotency-Key").isNullOrBlank()

        var attempt = 0
        var lastException: IOException? = null

        while (attempt <= maxRetries) {
            try {
                val response = chain.proceed(request)
                if (!isIdempotent || response.code !in retryableCodes || attempt == maxRetries) {
                    return response
                }

                // Do not retry deterministic configuration errors like API_KEY_MISSING
                if (response.code == 503) {
                    val peek = runCatching { response.peekBody(1024).string() }.getOrDefault("")
                    if (peek.contains("API_KEY_MISSING")) {
                        return response
                    }
                }

                response.close()
            } catch (e: IOException) {
                lastException = e
                if (!isIdempotent || attempt == maxRetries) {
                    throw e
                }
            }

            attempt++
            try {
                Thread.sleep(initialBackoffMs * attempt)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                throw lastException ?: IOException("Retry interrupted")
            }
        }

        throw lastException ?: IOException("Request failed after retries")
    }
}
