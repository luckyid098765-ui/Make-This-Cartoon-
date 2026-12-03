import { PROVIDERS } from "../config/config.js";

export class ProviderApiError extends Error {
  constructor(message, { statusCode = 502, errorCode = "PROVIDER_ERROR", retryable = false } = {}) {
    super(message);
    this.name = "ProviderApiError";
    this.statusCode = statusCode;
    this.errorCode = errorCode;
    this.retryable = retryable;
  }
}

const TRANSIENT_STATUS_CODES = new Set([408, 425, 429, 500, 502, 503, 504]);

export async function fetchWithRetry(
  url,
  options = {},
  { maxAttempts = 3, baseDelayMs = 400, timeoutMs = 30_000, fetchImpl = fetch } = {}
) {
  let lastError;
  for (let attempt = 1; attempt <= maxAttempts; attempt++) {
    const controller = new AbortController();
    const timer = setTimeout(() => controller.abort(), timeoutMs);
    try {
      const response = await fetchImpl(url, {
        ...options,
        signal: controller.signal,
      });
      clearTimeout(timer);

      if (TRANSIENT_STATUS_CODES.has(response.status) && attempt < maxAttempts) {
        await sleep(baseDelayMs * Math.pow(2, attempt - 1));
        continue;
      }
      return response;
    } catch (err) {
      clearTimeout(timer);
      lastError = err;
      const isAbort = err?.name === "AbortError";
      if (attempt < maxAttempts) {
        await sleep(baseDelayMs * Math.pow(2, attempt - 1));
        continue;
      }
      throw new ProviderApiError(
        isAbort
          ? `Upstream API request timed out after ${timeoutMs}ms`
          : `Network error calling upstream API: ${err.message}`,
        {
          statusCode: isAbort ? 504 : 502,
          errorCode: isAbort ? "UPSTREAM_TIMEOUT" : "UPSTREAM_NETWORK_ERROR",
          retryable: true,
        }
      );
    }
  }
  throw lastError;
}

function sleep(ms) {
  return new Promise((resolve) => setTimeout(resolve, ms));
}

async function parseErrorBody(response) {
  try {
    const text = await response.text();
    if (!text) return `HTTP ${response.status}`;
    try {
      const json = JSON.parse(text);
      return (
        json?.error?.message ||
        json?.detail ||
        json?.message ||
        json?.error ||
        text.slice(0, 300)
      );
    } catch {
      return text.slice(0, 300);
    }
  } catch {
    return `HTTP ${response.status}`;
  }
}

export function getAuthHeadersForDownload(providerId, apiKey) {
  if (!apiKey) return {};
  if (providerId === "gemini_veo") {
    return { "x-goog-api-key": apiKey };
  }
  return {};
}

export async function verifyRemoteVideoExists(
  videoUrl,
  { providerId, apiKey, fetchImpl = fetch, retryAttempts = 2 } = {}
) {
  if (!videoUrl) {
    return { exists: false, reason: "Missing generated video URL", statusCode: 404 };
  }
  const authHeaders = getAuthHeadersForDownload(providerId, apiKey);

  try {
    let response = await fetchWithRetry(
      videoUrl,
      { method: "HEAD", headers: authHeaders, redirect: "follow" },
      { maxAttempts: retryAttempts, timeoutMs: 15_000, fetchImpl }
    );

    if (response.status === 405 || response.status === 501) {
      response = await fetchWithRetry(
        videoUrl,
        {
          method: "GET",
          headers: { ...authHeaders, Range: "bytes=0-1" },
          redirect: "follow",
        },
        { maxAttempts: retryAttempts, timeoutMs: 15_000, fetchImpl }
      );
    }

    if (response.status === 403 || response.status === 404 || response.status === 410) {
      return {
        exists: false,
        expired: true,
        statusCode: response.status,
        reason: `Remote video URL is unavailable or expired (HTTP ${response.status})`,
      };
    }

    if (!response.ok) {
      return {
        exists: false,
        expired: false,
        statusCode: response.status,
        reason: `Remote video verification failed (HTTP ${response.status})`,
      };
    }

    const contentType = (response.headers.get("content-type") || "").toLowerCase();
    const contentLengthHeader = response.headers.get("content-length");
    const contentLength = contentLengthHeader ? Number(contentLengthHeader) : null;

    if (contentLength !== null && contentLength === 0) {
      return {
        exists: false,
        expired: false,
        statusCode: 502,
        reason: "Remote video file is empty (0 bytes)",
      };
    }

    if (
      contentType &&
      !contentType.includes("video/") &&
      !contentType.includes("application/octet-stream") &&
      !contentType.includes("binary/octet-stream")
    ) {
      return {
        exists: false,
        expired: false,
        statusCode: 502,
        reason: `Unexpected content-type for video: ${contentType}`,
      };
    }

    return {
      exists: true,
      expired: false,
      statusCode: response.status,
      contentType: contentType || "video/mp4",
      contentLength,
    };
  } catch (err) {
    return {
      exists: false,
      expired: false,
      statusCode: err.statusCode || 502,
      reason: err.message,
    };
  }
}

export function createVideoProviderAdapter(config, fetchImpl = fetch) {
  return {
    async submitJob({ providerId, model, prompt, aspectRatio, durationSeconds }) {
      const meta = PROVIDERS[providerId];
      if (!meta) {
        throw new ProviderApiError(`Unsupported video provider: ${providerId}`, {
          statusCode: 400,
          errorCode: "UNSUPPORTED_PROVIDER",
        });
      }
      const apiKey = config.getApiKey(providerId);
      if (!apiKey) {
        throw new ProviderApiError(config.getMissingConfigInstructions(providerId), {
          statusCode: 503,
          errorCode: "API_KEY_MISSING",
          retryable: false,
        });
      }
      const selectedModel = model || config.defaultModelOverride || meta.defaultModel;
      const baseUrl = config.baseUrls[providerId];

      if (providerId === "gemini_veo") {
        const endpoint = `${baseUrl}/v1beta/models/${encodeURIComponent(selectedModel)}:predictLongRunning`;
        const response = await fetchWithRetry(
          endpoint,
          {
            method: "POST",
            headers: {
              "Content-Type": "application/json",
              "x-goog-api-key": apiKey,
            },
            body: JSON.stringify({
              instances: [{ prompt }],
              parameters: {
                aspectRatio: aspectRatio || "16:9",
                durationSeconds: Number(durationSeconds || 5),
              },
            }),
          },
          { maxAttempts: config.upstreamRetryAttempts, fetchImpl }
        );
        if (!response.ok) {
          const detail = await parseErrorBody(response);
          throw new ProviderApiError(`Gemini Veo API error (${response.status}): ${detail}`, {
            statusCode: response.status,
            errorCode: response.status === 401 || response.status === 403 ? "INVALID_API_KEY" : "PROVIDER_SUBMIT_FAILED",
            retryable: TRANSIENT_STATUS_CODES.has(response.status),
          });
        }
        const data = await response.json();
        if (!data?.name) {
          throw new ProviderApiError("Gemini Veo did not return an operation name", {
            statusCode: 502,
            errorCode: "INVALID_PROVIDER_RESPONSE",
          });
        }
        return {
          upstreamJobId: data.name,
          model: selectedModel,
          stageMessage: "Submitted to Google Gemini Veo render queue",
        };
      }

      if (providerId === "replicate") {
        const endpoint = `${baseUrl}/v1/models/${selectedModel}/predictions`;
        const response = await fetchWithRetry(
          endpoint,
          {
            method: "POST",
            headers: {
              "Content-Type": "application/json",
              Authorization: `Bearer ${apiKey}`,
            },
            body: JSON.stringify({
              input: {
                prompt,
                aspect_ratio: aspectRatio || "16:9",
              },
            }),
          },
          { maxAttempts: config.upstreamRetryAttempts, fetchImpl }
        );
        if (!response.ok) {
          const detail = await parseErrorBody(response);
          throw new ProviderApiError(`Replicate API error (${response.status}): ${detail}`, {
            statusCode: response.status,
            errorCode: response.status === 401 ? "INVALID_API_KEY" : "PROVIDER_SUBMIT_FAILED",
            retryable: TRANSIENT_STATUS_CODES.has(response.status),
          });
        }
        const data = await response.json();
        return {
          upstreamJobId: data.id,
          pollUrl: data?.urls?.get || `${baseUrl}/v1/predictions/${data.id}`,
          model: selectedModel,
          stageMessage: "Queued on Replicate GPU cluster",
        };
      }

      if (providerId === "fal") {
        const endpoint = `${baseUrl}/${selectedModel}`;
        const response = await fetchWithRetry(
          endpoint,
          {
            method: "POST",
            headers: {
              "Content-Type": "application/json",
              Authorization: `Key ${apiKey}`,
            },
            body: JSON.stringify({
              prompt,
              aspect_ratio: aspectRatio || "16:9",
              duration: `${durationSeconds || 5}s`,
            }),
          },
          { maxAttempts: config.upstreamRetryAttempts, fetchImpl }
        );
        if (!response.ok) {
          const detail = await parseErrorBody(response);
          throw new ProviderApiError(`fal.ai API error (${response.status}): ${detail}`, {
            statusCode: response.status,
            errorCode: response.status === 401 || response.status === 403 ? "INVALID_API_KEY" : "PROVIDER_SUBMIT_FAILED",
            retryable: TRANSIENT_STATUS_CODES.has(response.status),
          });
        }
        const data = await response.json();
        return {
          upstreamJobId: data.request_id,
          pollUrl: data.status_url || `${baseUrl}/${selectedModel}/requests/${data.request_id}/status`,
          resultUrl: data.response_url || `${baseUrl}/${selectedModel}/requests/${data.request_id}`,
          model: selectedModel,
          stageMessage: "Queued on fal.ai inference queue",
        };
      }

      if (providerId === "runway") {
        const endpoint = `${baseUrl}/v1/text_to_video`;
        const ratioMap = {
          "16:9": "1280:720",
          "9:16": "720:1280",
          "1:1": "960:960",
        };
        const response = await fetchWithRetry(
          endpoint,
          {
            method: "POST",
            headers: {
              "Content-Type": "application/json",
              Authorization: `Bearer ${apiKey}`,
              "X-Runway-Version": "2024-11-06",
            },
            body: JSON.stringify({
              model: selectedModel,
              promptText: prompt,
              ratio: ratioMap[aspectRatio] || "1280:720",
              duration: Number(durationSeconds || 5),
            }),
          },
          { maxAttempts: config.upstreamRetryAttempts, fetchImpl }
        );
        if (!response.ok) {
          const detail = await parseErrorBody(response);
          throw new ProviderApiError(`Runway API error (${response.status}): ${detail}`, {
            statusCode: response.status,
            errorCode: response.status === 401 ? "INVALID_API_KEY" : "PROVIDER_SUBMIT_FAILED",
            retryable: TRANSIENT_STATUS_CODES.has(response.status),
          });
        }
        const data = await response.json();
        return {
          upstreamJobId: data.id,
          pollUrl: `${baseUrl}/v1/tasks/${data.id}`,
          model: selectedModel,
          stageMessage: "Queued on Runway render pipeline",
        };
      }

      throw new ProviderApiError(`Unhandled provider ${providerId}`);
    },

    async pollJob(job) {
      const providerId = job.provider;
      const apiKey = config.getApiKey(providerId);
      if (!apiKey) {
        throw new ProviderApiError(config.getMissingConfigInstructions(providerId), {
          statusCode: 503,
          errorCode: "API_KEY_MISSING",
          retryable: false,
        });
      }
      const baseUrl = config.baseUrls[providerId];

      if (providerId === "gemini_veo") {
        const opPath = job.upstreamJobId.replace(/^\/+/, "");
        const endpoint = `${baseUrl}/v1beta/${opPath}`;
        const response = await fetchWithRetry(
          endpoint,
          {
            method: "GET",
            headers: { "x-goog-api-key": apiKey },
          },
          { maxAttempts: config.upstreamRetryAttempts, fetchImpl }
        );
        if (!response.ok) {
          const detail = await parseErrorBody(response);
          throw new ProviderApiError(`Gemini status check failed (${response.status}): ${detail}`, {
            statusCode: response.status,
            errorCode: "PROVIDER_POLL_FAILED",
            retryable: TRANSIENT_STATUS_CODES.has(response.status),
          });
        }
        const data = await response.json();
        if (!data.done) {
          const progress = typeof data?.metadata?.progressPercent === "number"
            ? data.metadata.progressPercent
            : null;
          return {
            status: "PROCESSING",
            progressPercent: progress,
            stageMessage: data?.metadata?.state || "Rendering video frames with Gemini Veo...",
          };
        }
        if (data.error) {
          return {
            status: "FAILED",
            errorCode: "PROVIDER_GENERATION_FAILED",
            errorMessage: data.error.message || "Gemini Veo failed to generate video",
            retryable: true,
          };
        }
        const generatedSamples =
          data?.response?.generateVideoResponse?.generatedSamples ||
          data?.response?.generatedVideos ||
          [];
        const videoUri =
          generatedSamples[0]?.video?.uri ||
          generatedSamples[0]?.videoUri ||
          null;
        if (!videoUri) {
          return {
            status: "FAILED",
            errorCode: "MISSING_VIDEO_OUTPUT",
            errorMessage: "Gemini Veo completed without returning a video URI",
            retryable: true,
          };
        }
        return {
          status: "SUCCEEDED",
          progressPercent: 100,
          upstreamVideoUrl: videoUri,
          stageMessage: "Video generated; verifying media file...",
        };
      }

      if (providerId === "replicate") {
        const endpoint = job.upstreamPollUrl || `${baseUrl}/v1/predictions/${job.upstreamJobId}`;
        const response = await fetchWithRetry(
          endpoint,
          {
            method: "GET",
            headers: { Authorization: `Bearer ${apiKey}` },
          },
          { maxAttempts: config.upstreamRetryAttempts, fetchImpl }
        );
        if (!response.ok) {
          const detail = await parseErrorBody(response);
          throw new ProviderApiError(`Replicate status check failed (${response.status}): ${detail}`, {
            statusCode: response.status,
            errorCode: "PROVIDER_POLL_FAILED",
            retryable: TRANSIENT_STATUS_CODES.has(response.status),
          });
        }
        const data = await response.json();
        if (data.status === "starting" || data.status === "processing") {
          let progressPercent = null;
          if (typeof data.logs === "string") {
            const matches = [...data.logs.matchAll(/(\d{1,3})%/g)];
            if (matches.length > 0) {
              progressPercent = Math.min(99, Math.max(1, Number(matches[matches.length - 1][1])));
            }
          }
          return {
            status: data.status === "starting" ? "QUEUED" : "PROCESSING",
            progressPercent,
            stageMessage:
              data.status === "starting"
                ? "Warming up Replicate GPU worker..."
                : "Synthesizing video frames on Replicate...",
          };
        }
        if (data.status === "failed" || data.status === "canceled") {
          return {
            status: "FAILED",
            errorCode: "PROVIDER_GENERATION_FAILED",
            errorMessage: data.error || `Replicate prediction ${data.status}`,
            retryable: true,
          };
        }
        if (data.status === "succeeded") {
          const outputUrl = Array.isArray(data.output) ? data.output[0] : data.output;
          if (!outputUrl || typeof outputUrl !== "string") {
            return {
              status: "FAILED",
              errorCode: "MISSING_VIDEO_OUTPUT",
              errorMessage: "Replicate succeeded without returning a video URL",
              retryable: true,
            };
          }
          return {
            status: "SUCCEEDED",
            progressPercent: 100,
            upstreamVideoUrl: outputUrl,
            stageMessage: "Render complete; verifying file availability...",
          };
        }
        return {
          status: "PROCESSING",
          progressPercent: null,
          stageMessage: `Replicate state: ${data.status}`,
        };
      }

      if (providerId === "fal") {
        const statusEndpoint = job.upstreamPollUrl;
        const response = await fetchWithRetry(
          statusEndpoint,
          {
            method: "GET",
            headers: { Authorization: `Key ${apiKey}` },
          },
          { maxAttempts: config.upstreamRetryAttempts, fetchImpl }
        );
        if (!response.ok) {
          const detail = await parseErrorBody(response);
          throw new ProviderApiError(`fal.ai status check failed (${response.status}): ${detail}`, {
            statusCode: response.status,
            errorCode: "PROVIDER_POLL_FAILED",
            retryable: TRANSIENT_STATUS_CODES.has(response.status),
          });
        }
        const statusData = await response.json();
        if (statusData.status === "IN_QUEUE") {
          return {
            status: "QUEUED",
            progressPercent: null,
            stageMessage:
              typeof statusData.queue_position === "number"
                ? `In fal.ai queue (position ${statusData.queue_position})`
                : "Waiting in fal.ai render queue...",
          };
        }
        if (statusData.status === "IN_PROGRESS") {
          return {
            status: "PROCESSING",
            progressPercent: null,
            stageMessage: "Generating video on fal.ai...",
          };
        }
        if (statusData.status === "FAILED") {
          return {
            status: "FAILED",
            errorCode: "PROVIDER_GENERATION_FAILED",
            errorMessage: statusData.error || "fal.ai video generation failed",
            retryable: true,
          };
        }
        if (statusData.status === "COMPLETED") {
          const resultResponse = await fetchWithRetry(
            job.upstreamResultUrl,
            {
              method: "GET",
              headers: { Authorization: `Key ${apiKey}` },
            },
            { maxAttempts: config.upstreamRetryAttempts, fetchImpl }
          );
          if (!resultResponse.ok) {
            const detail = await parseErrorBody(resultResponse);
            throw new ProviderApiError(`fal.ai result fetch failed (${resultResponse.status}): ${detail}`, {
              statusCode: resultResponse.status,
              errorCode: "PROVIDER_RESULT_FAILED",
              retryable: true,
            });
          }
          const resultData = await resultResponse.json();
          const videoUrl = resultData?.video?.url || resultData?.data?.video?.url;
          if (!videoUrl) {
            return {
              status: "FAILED",
              errorCode: "MISSING_VIDEO_OUTPUT",
              errorMessage: "fal.ai completed without returning a video URL",
              retryable: true,
            };
          }
          return {
            status: "SUCCEEDED",
            progressPercent: 100,
            upstreamVideoUrl: videoUrl,
            stageMessage: "Render complete; verifying file availability...",
          };
        }
        return {
          status: "PROCESSING",
          progressPercent: null,
          stageMessage: `fal.ai status: ${statusData.status}`,
        };
      }

      if (providerId === "runway") {
        const endpoint = job.upstreamPollUrl || `${baseUrl}/v1/tasks/${job.upstreamJobId}`;
        const response = await fetchWithRetry(
          endpoint,
          {
            method: "GET",
            headers: {
              Authorization: `Bearer ${apiKey}`,
              "X-Runway-Version": "2024-11-06",
            },
          },
          { maxAttempts: config.upstreamRetryAttempts, fetchImpl }
        );
        if (!response.ok) {
          const detail = await parseErrorBody(response);
          throw new ProviderApiError(`Runway status check failed (${response.status}): ${detail}`, {
            statusCode: response.status,
            errorCode: "PROVIDER_POLL_FAILED",
            retryable: TRANSIENT_STATUS_CODES.has(response.status),
          });
        }
        const data = await response.json();
        const progressPercent =
          typeof data.progress === "number"
            ? Math.round(Math.min(1, Math.max(0, data.progress)) * 100)
            : null;
        if (data.status === "PENDING" || data.status === "THROTTLED") {
          return {
            status: "QUEUED",
            progressPercent,
            stageMessage: `Runway task ${data.status.toLowerCase()}...`,
          };
        }
        if (data.status === "RUNNING") {
          return {
            status: "PROCESSING",
            progressPercent,
            stageMessage: "Generating video with Runway...",
          };
        }
        if (data.status === "FAILED" || data.status === "CANCELLED") {
          return {
            status: "FAILED",
            errorCode: "PROVIDER_GENERATION_FAILED",
            errorMessage: data.failure || data.failureCode || `Runway task ${data.status}`,
            retryable: true,
          };
        }
        if (data.status === "SUCCEEDED") {
          const outputUrl = Array.isArray(data.output) ? data.output[0] : null;
          if (!outputUrl) {
            return {
              status: "FAILED",
              errorCode: "MISSING_VIDEO_OUTPUT",
              errorMessage: "Runway task succeeded without output video URL",
              retryable: true,
            };
          }
          return {
            status: "SUCCEEDED",
            progressPercent: 100,
            upstreamVideoUrl: outputUrl,
            stageMessage: "Render complete; verifying file availability...",
          };
        }
        return {
          status: "PROCESSING",
          progressPercent,
          stageMessage: `Runway status: ${data.status}`,
        };
      }

      throw new ProviderApiError(`Unhandled provider ${providerId}`);
    },
  };
}
