import fs from "node:fs";
import http from "node:http";
import { createConfig, loadDotEnv, PROVIDERS } from "./config/config.js";
import {
  createVideoProviderAdapter,
  ProviderApiError,
} from "./providers/videoProviders.js";
import { JobManager } from "./services/jobManager.js";

export function createAppServer({
  config = createConfig(),
  fetchImpl = fetch,
} = {}) {
  const providerAdapter = createVideoProviderAdapter(config, fetchImpl);
  const jobManager = new JobManager(config, providerAdapter, { fetchImpl });

  const server = http.createServer(async (req, res) => {
    setCorsHeaders(res);
    if (req.method === "OPTIONS") {
      res.writeHead(204);
      res.end();
      return;
    }

    const requestUrl = new URL(
      req.url || "/",
      `http://${req.headers.host || "localhost"}`
    );
    const baseUrl =
      config.publicBaseUrl ||
      `${req.headers["x-forwarded-proto"] || "http"}://${req.headers.host || `localhost:${config.port}`}`;

    try {
      // GET /api/v1/health
      if (req.method === "GET" && requestUrl.pathname === "/api/v1/health") {
        const configured = config.isProviderConfigured(config.activeProviderId);
        const activeMeta = PROVIDERS[config.activeProviderId];
        return sendJson(res, 200, {
          status: "ok",
          configured,
          activeProvider: config.activeProviderId,
          activeProviderName: activeMeta.displayName,
          activeModel: config.defaultModelOverride || activeMeta.defaultModel,
          requiredEnvVar: activeMeta.envVar,
          supportedDurationsSeconds: [600, 900, 1200, 1800],
          setupInstructions: configured
            ? null
            : config.getMissingConfigInstructions(config.activeProviderId),
          timestampMs: Date.now(),
        });
      }

      // GET /api/v1/config/providers
      if (
        req.method === "GET" &&
        requestUrl.pathname === "/api/v1/config/providers"
      ) {
        const providers = Object.values(PROVIDERS).map((p) => ({
          id: p.id,
          displayName: p.displayName,
          envVar: p.envVar,
          configured: config.isProviderConfigured(p.id),
          defaultModel:
            p.id === config.activeProviderId && config.defaultModelOverride
              ? config.defaultModelOverride
              : p.defaultModel,
          supportedModels: p.supportedModels,
          supportsProgressPercent: p.supportsProgressPercent,
          docsUrl: p.docsUrl,
        }));
        return sendJson(res, 200, {
          activeProvider: config.activeProviderId,
          providers,
        });
      }

      // POST /api/v1/videos/generate
      if (
        req.method === "POST" &&
        requestUrl.pathname === "/api/v1/videos/generate"
      ) {
        const body = await readJsonBody(req);
        const clientRequestId =
          body.clientRequestId || req.headers["idempotency-key"] || null;
        const result = await jobManager.submitGeneration({
          prompt: body.prompt,
          provider: body.provider,
          model: body.model,
          aspectRatio: body.aspectRatio,
          durationSeconds: body.durationSeconds,
          clientRequestId,
        });
        return sendJson(res, result.deduplicated ? 200 : 202, {
          job: result.job,
          deduplicated: result.deduplicated,
        });
      }

      // GET /api/v1/videos
      if (req.method === "GET" && requestUrl.pathname === "/api/v1/videos") {
        const jobs = jobManager.listJobs(baseUrl);
        return sendJson(res, 200, { jobs });
      }

      // Match /api/v1/videos/:jobId[/retry|/resume|/pause|/download]
      const match = requestUrl.pathname.match(
        /^\/api\/v1\/videos\/([^/]+?)(?:\/(retry|resume|pause|download))?$/
      );
      if (match) {
        const jobId = decodeURIComponent(match[1]);
        const action = match[2] || null;

        if (req.method === "GET" && !action) {
          const job = await jobManager.getJob(jobId, baseUrl);
          if (!job) {
            return sendJson(res, 404, {
              errorCode: "JOB_NOT_FOUND",
              message: `Video job ${jobId} was not found.`,
            });
          }
          return sendJson(res, 200, { job });
        }

        if (req.method === "POST" && action === "retry") {
          const result = await jobManager.resumeOrRetryJob(jobId, baseUrl, {
            forceFresh: true,
          });
          return sendJson(res, 202, {
            job: result.job,
            deduplicated: result.deduplicated,
          });
        }

        if (req.method === "POST" && action === "resume") {
          const result = await jobManager.resumeOrRetryJob(jobId, baseUrl, {
            forceFresh: false,
          });
          return sendJson(res, 202, {
            job: result.job,
            deduplicated: result.deduplicated,
          });
        }

        if (req.method === "POST" && action === "pause") {
          const result = await jobManager.pauseJob(jobId, baseUrl);
          return sendJson(res, 200, { job: result.job });
        }

        if (
          (req.method === "GET" || req.method === "HEAD") &&
          action === "download"
        ) {
          const check = await jobManager.verifyJobDownloadReady(jobId);
          if (!check.ok) {
            return sendJson(res, check.statusCode, {
              errorCode: check.errorCode,
              message: check.message,
              retryable: true,
            });
          }

          const { job, fileSize } = check;
          const filePath = job.localOutputPath;
          const rangeHeader = req.headers.range;

          if (rangeHeader) {
            const rangeMatch = rangeHeader.match(/bytes=(\d*)-(\d*)/);
            if (!rangeMatch) {
              res.writeHead(416, { "Content-Range": `bytes */${fileSize}` });
              res.end();
              return;
            }
            const start = rangeMatch[1] ? Number(rangeMatch[1]) : 0;
            const end = rangeMatch[2]
              ? Math.min(fileSize - 1, Number(rangeMatch[2]))
              : fileSize - 1;

            if (start >= fileSize || start > end || Number.isNaN(start) || Number.isNaN(end)) {
              res.writeHead(416, { "Content-Range": `bytes */${fileSize}` });
              res.end();
              return;
            }

            const chunkSize = end - start + 1;
            res.writeHead(206, {
              "Content-Type": "video/mp4",
              "Content-Length": chunkSize,
              "Content-Range": `bytes ${start}-${end}/${fileSize}`,
              "Accept-Ranges": "bytes",
              "Content-Disposition": `attachment; filename="ai_master_${job.id}.mp4"`,
              "Cache-Control": "no-store",
            });
            if (req.method === "HEAD") {
              res.end();
              return;
            }
            fs.createReadStream(filePath, { start, end }).pipe(res);
            return;
          }

          res.writeHead(200, {
            "Content-Type": "video/mp4",
            "Content-Length": fileSize,
            "Accept-Ranges": "bytes",
            "Content-Disposition": `attachment; filename="ai_master_${job.id}.mp4"`,
            "Cache-Control": "no-store",
          });
          if (req.method === "HEAD") {
            res.end();
            return;
          }
          fs.createReadStream(filePath).pipe(res);
          return;
        }
      }

      sendJson(res, 404, {
        errorCode: "NOT_FOUND",
        message: `Route ${req.method} ${requestUrl.pathname} not found.`,
      });
    } catch (err) {
      if (err instanceof ProviderApiError) {
        return sendJson(res, err.statusCode, {
          errorCode: err.errorCode,
          message: err.message,
          retryable: err.retryable,
        });
      }
      return sendJson(res, 500, {
        errorCode: "INTERNAL_SERVER_ERROR",
        message: err?.message || "Unexpected backend server error.",
        retryable: true,
      });
    }
  });

  return { server, jobManager, config };
}

function setCorsHeaders(res) {
  res.setHeader("Access-Control-Allow-Origin", "*");
  res.setHeader("Access-Control-Allow-Methods", "GET, POST, HEAD, OPTIONS");
  res.setHeader("Access-Control-Allow-Headers", "Content-Type, Idempotency-Key, Range");
}

function sendJson(res, statusCode, payload) {
  const body = JSON.stringify(payload);
  res.writeHead(statusCode, {
    "Content-Type": "application/json; charset=utf-8",
    "Content-Length": Buffer.byteLength(body),
  });
  res.end(body);
}

async function readJsonBody(req) {
  const chunks = [];
  for await (const chunk of req) {
    chunks.push(chunk);
  }
  const text = Buffer.concat(chunks).toString("utf8").trim();
  if (!text) return {};
  try {
    return JSON.parse(text);
  } catch {
    throw new ProviderApiError("Invalid JSON request body.", {
      statusCode: 400,
      errorCode: "INVALID_JSON",
    });
  }
}

const isEntrypoint =
  process.argv[1] &&
  import.meta.url === new URL(`file://${process.argv[1]}`).href;

if (isEntrypoint) {
  loadDotEnv();
  const config = createConfig();
  const { server } = createAppServer({ config });
  server.listen(config.port, () => {
    const active = PROVIDERS[config.activeProviderId];
    const configured = config.isProviderConfigured(config.activeProviderId);
    console.log(
      `[AI Master Backend] Listening on http://0.0.0.0:${config.port} | Provider: ${active.displayName} | API Key Configured: ${configured}`
    );
    if (!configured) {
      console.warn(
        `[AI Master Backend] ${config.getMissingConfigInstructions(config.activeProviderId)}`
      );
    }
  });
}
