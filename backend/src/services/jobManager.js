import crypto from "node:crypto";
import fs from "node:fs";
import path from "node:path";
import { Readable } from "node:stream";
import { finished } from "node:stream/promises";
import { PROVIDERS } from "../config/config.js";
import {
  getAuthHeadersForDownload,
  ProviderApiError,
} from "../providers/videoProviders.js";
import { planScenes } from "./scenePlanner.js";
import {
  assembleScenesToTargetDuration,
  normalizeSceneClip,
  probeMediaFile,
} from "./videoAssembler.js";

export class JobManager {
  constructor(config, providerAdapter, { fetchImpl = fetch } = {}) {
    this.config = config;
    this.providerAdapter = providerAdapter;
    this.fetchImpl = fetchImpl;
    this.jobs = new Map();
    this.idempotencyIndex = new Map();
    this.activeWorkers = new Map();
    this.loadPersistedJobs();
  }

  get scenesRootDir() {
    return path.join(this.config.dataDir, "scenes");
  }

  get videosRootDir() {
    return path.join(this.config.dataDir, "videos");
  }

  loadPersistedJobs() {
    try {
      if (!fs.existsSync(this.config.jobStorePath)) return;
      const raw = fs.readFileSync(this.config.jobStorePath, "utf8");
      const parsed = JSON.parse(raw);
      if (!Array.isArray(parsed)) return;
      for (const job of parsed) {
        this.jobs.set(job.id, job);
        if (job.clientRequestId) {
          this.idempotencyIndex.set(job.clientRequestId, job.id);
        }
      }
      // Automatically resume unfinished jobs after server restart without losing scene progress
      for (const job of this.jobs.values()) {
        if (
          job.status === "QUEUED" ||
          job.status === "PROCESSING" ||
          job.status === "ASSEMBLING" ||
          job.status === "VERIFYING_FILE"
        ) {
          this.startOrchestration(job.id);
        }
      }
    } catch {
      // Ignore corrupt initial store
    }
  }

  persistJobs() {
    try {
      const dir = path.dirname(this.config.jobStorePath);
      fs.mkdirSync(dir, { recursive: true });
      const ordered = [...this.jobs.values()].sort(
        (a, b) => b.createdAtMs - a.createdAtMs
      );
      fs.writeFileSync(
        this.config.jobStorePath,
        JSON.stringify(ordered.slice(0, 200), null, 2),
        "utf8"
      );
    } catch {
      // Best-effort persistence
    }
  }

  async submitGeneration({
    prompt,
    provider,
    model,
    aspectRatio = "16:9",
    durationSeconds = 600,
    clientRequestId,
  }) {
    const cleanPrompt = (prompt || "").trim();
    if (cleanPrompt.length < 3) {
      throw new ProviderApiError("Please enter a prompt of at least 3 characters.", {
        statusCode: 400,
        errorCode: "INVALID_PROMPT",
      });
    }

    if (clientRequestId && this.idempotencyIndex.has(clientRequestId)) {
      const existingId = this.idempotencyIndex.get(clientRequestId);
      const existingJob = this.jobs.get(existingId);
      if (existingJob) {
        return { job: this.toPublicJob(existingJob), deduplicated: true };
      }
    }

    const providerId =
      provider && PROVIDERS[provider] ? provider : this.config.activeProviderId;

    if (!this.config.isProviderConfigured(providerId)) {
      throw new ProviderApiError(
        this.config.getMissingConfigInstructions(providerId),
        {
          statusCode: 503,
          errorCode: "API_KEY_MISSING",
          retryable: false,
        }
      );
    }

    const meta = PROVIDERS[providerId];
    const selectedModel =
      model || this.config.defaultModelOverride || meta.defaultModel;

    const plan = planScenes({
      prompt: cleanPrompt,
      providerId,
      targetDurationSeconds: durationSeconds,
      maxUniqueScenes: this.config.maxUniqueScenes,
    });

    const now = Date.now();
    const jobId = `vid_${crypto.randomUUID().replace(/-/g, "").slice(0, 14)}`;
    const job = {
      id: jobId,
      clientRequestId: clientRequestId || null,
      prompt: cleanPrompt,
      provider: providerId,
      providerName: meta.displayName,
      model: selectedModel,
      aspectRatio,
      durationSeconds: plan.targetDurationSeconds,
      actualVideoDurationSeconds: null,
      status: "QUEUED",
      progressPercent: 0,
      stageMessage: `Planned ${plan.scenes.length} AI scenes for ${Math.round(plan.targetDurationSeconds / 60)} min production`,
      scenes: plan.scenes,
      currentSceneIndex: 0,
      localOutputPath: null,
      fileVerified: false,
      contentType: null,
      contentLength: null,
      errorMessage: null,
      errorCode: null,
      retryable: false,
      createdAtMs: now,
      updatedAtMs: now,
      expiresAtMs: null,
    };

    this.jobs.set(jobId, job);
    if (clientRequestId) {
      this.idempotencyIndex.set(clientRequestId, jobId);
    }
    this.persistJobs();
    this.startOrchestration(jobId);

    return { job: this.toPublicJob(job), deduplicated: false };
  }

  startOrchestration(jobId) {
    if (this.activeWorkers.has(jobId)) return;
    const worker = this.runJobPipeline(jobId).finally(() => {
      this.activeWorkers.delete(jobId);
    });
    this.activeWorkers.set(jobId, worker);
  }

  async runJobPipeline(jobId) {
    const job = this.jobs.get(jobId);
    if (!job) return;
    if (job.status === "SUCCEEDED") return;

    const scenesDir = path.join(this.scenesRootDir, job.id);
    const normalizedDir = path.join(scenesDir, "normalized");
    const finalOutputPath = path.join(this.videosRootDir, `${job.id}.mp4`);
    fs.mkdirSync(normalizedDir, { recursive: true });
    fs.mkdirSync(this.videosRootDir, { recursive: true });

    const totalScenes = job.scenes.length;

    try {
      // Phase 1: Generate, poll, download & normalize each scene (skipping already completed scenes on resume)
      for (let i = 0; i < totalScenes; i++) {
        const currentJob = this.jobs.get(jobId);
        if (!currentJob || currentJob.status === "PAUSED") return;

        const scene = currentJob.scenes[i];
        currentJob.currentSceneIndex = i;

        if (
          scene.status === "DOWNLOADED" &&
          scene.normalizedFilePath &&
          fs.existsSync(scene.normalizedFilePath)
        ) {
          this.updateSceneProgress(currentJob, i, 100, `Scene ${i + 1}/${totalScenes} ready (cached)`);
          continue;
        }

        currentJob.status = "PROCESSING";
        this.updateSceneProgress(
          currentJob,
          i,
          0,
          `Generating scene ${i + 1}/${totalScenes}: ${scene.title}...`
        );

        await this.processSingleSceneWithRetries(currentJob, scene, i, scenesDir, normalizedDir);
      }

      // Phase 2: Assemble all normalized scenes into exact targetDurationSeconds MP4 with synchronized audio
      const jobBeforeAssembly = this.jobs.get(jobId);
      if (!jobBeforeAssembly || jobBeforeAssembly.status === "PAUSED") return;

      jobBeforeAssembly.status = "ASSEMBLING";
      jobBeforeAssembly.progressPercent = 85;
      jobBeforeAssembly.stageMessage = `Combining ${totalScenes} scenes and synchronizing audio (${Math.round(jobBeforeAssembly.durationSeconds / 60)}m MP4)...`;
      jobBeforeAssembly.updatedAtMs = Date.now();
      this.persistJobs();

      const normalizedList = jobBeforeAssembly.scenes.map((s) => ({
        path: s.normalizedFilePath,
        durationSeconds: s.actualDurationSeconds || s.clipDurationSeconds,
      }));

      const finalProbe = await assembleScenesToTargetDuration({
        normalizedScenes: normalizedList,
        targetDurationSeconds: jobBeforeAssembly.durationSeconds,
        outputPath: finalOutputPath,
        workDir: scenesDir,
        ffmpegBin: this.config.ffmpegBin,
        ffprobeBin: this.config.ffprobeBin,
        onProgress: (asmPct) => {
          const scaled = 85 + Math.round((asmPct / 100) * 13); // 85..98%
          jobBeforeAssembly.progressPercent = Math.min(98, scaled);
          jobBeforeAssembly.stageMessage = `Assembling final MP4 & syncing audio (${asmPct}%)...`;
          jobBeforeAssembly.updatedAtMs = Date.now();
        },
      });

      // Phase 3: Final verification on assembled MP4 before enabling Download button
      jobBeforeAssembly.status = "VERIFYING_FILE";
      jobBeforeAssembly.progressPercent = 99;
      jobBeforeAssembly.stageMessage = "Verifying assembled MP4 playability & audio track...";
      jobBeforeAssembly.updatedAtMs = Date.now();
      this.persistJobs();

      if (!finalProbe.valid || !finalProbe.hasAudio) {
        throw new ProviderApiError(
          finalProbe.reason || "Assembled MP4 failed audio/video verification.",
          { statusCode: 500, errorCode: "FILE_VERIFICATION_FAILED", retryable: true }
        );
      }

      jobBeforeAssembly.status = "SUCCEEDED";
      jobBeforeAssembly.progressPercent = 100;
      jobBeforeAssembly.localOutputPath = finalOutputPath;
      jobBeforeAssembly.fileVerified = true;
      jobBeforeAssembly.contentType = "video/mp4";
      jobBeforeAssembly.contentLength = finalProbe.sizeBytes;
      jobBeforeAssembly.actualVideoDurationSeconds = Number(
        finalProbe.durationSeconds.toFixed(2)
      );
      jobBeforeAssembly.stageMessage = `MP4 ready (${Math.round(finalProbe.durationSeconds / 60)}m, audio synced)`;
      jobBeforeAssembly.errorMessage = null;
      jobBeforeAssembly.errorCode = null;
      jobBeforeAssembly.retryable = false;
      jobBeforeAssembly.expiresAtMs = Date.now() + this.config.videoExpiryMs;
      jobBeforeAssembly.updatedAtMs = Date.now();
      this.persistJobs();
    } catch (err) {
      const failedJob = this.jobs.get(jobId);
      if (!failedJob) return;
      if (failedJob.status === "PAUSED") return;

      failedJob.status = "FAILED";
      failedJob.fileVerified = false;
      failedJob.errorCode = err.errorCode || "PIPELINE_FAILED";
      failedJob.errorMessage =
        err.message || "Video generation failed. You can resume from the last completed scene.";
      failedJob.retryable = err.retryable !== false;
      failedJob.updatedAtMs = Date.now();
      this.persistJobs();
    }
  }

  async processSingleSceneWithRetries(job, scene, sceneIndex, scenesDir, normalizedDir) {
    const maxAttempts = Math.max(1, this.config.sceneRetryAttempts || 3);
    let lastError = null;

    for (let attempt = 1; attempt <= maxAttempts; attempt++) {
      if (job.status === "PAUSED") return;
      scene.attempts = attempt;
      try {
        // 1. Submit scene if not already submitted (supports resuming mid-poll!)
        if (!scene.upstreamJobId || scene.status === "FAILED") {
          scene.status = "QUEUED";
          scene.errorMessage = null;
          const submission = await this.providerAdapter.submitJob({
            providerId: job.provider,
            model: job.model,
            prompt: scene.prompt,
            aspectRatio: job.aspectRatio,
            durationSeconds: scene.clipDurationSeconds,
          });
          scene.upstreamJobId = submission.upstreamJobId;
          scene.upstreamPollUrl = submission.pollUrl || null;
          scene.upstreamResultUrl = submission.resultUrl || null;
          this.persistJobs();
        }

        // 2. Poll scene until upstream returns video URL
        if (!scene.upstreamVideoUrl) {
          const videoUrl = await this.pollSceneUntilReady(job, scene, sceneIndex);
          scene.upstreamVideoUrl = videoUrl;
          this.persistJobs();
        }

        // 3. Download raw scene MP4 to disk
        const rawScenePath = path.join(
          scenesDir,
          `scene_${String(sceneIndex + 1).padStart(3, "0")}.mp4`
        );
        if (!fs.existsSync(rawScenePath) || fs.statSync(rawScenePath).size === 0) {
          this.updateSceneProgress(
            job,
            sceneIndex,
            90,
            `Downloading scene ${sceneIndex + 1}/${job.scenes.length}...`
          );
          await this.downloadUpstreamClip(
            scene.upstreamVideoUrl,
            rawScenePath,
            job.provider
          );
        }

        // 4. Normalize scene to uniform H.264 + 48kHz stereo AAC
        const normalizedPath = path.join(
          normalizedDir,
          `scene_${String(sceneIndex + 1).padStart(3, "0")}.mp4`
        );
        this.updateSceneProgress(
          job,
          sceneIndex,
          95,
          `Normalizing scene ${sceneIndex + 1}/${job.scenes.length} video & audio...`
        );
        const normProbe = await normalizeSceneClip({
          inputPath: rawScenePath,
          outputPath: normalizedPath,
          aspectRatio: job.aspectRatio,
          ffmpegBin: this.config.ffmpegBin,
          ffprobeBin: this.config.ffprobeBin,
        });

        scene.localFilePath = rawScenePath;
        scene.normalizedFilePath = normalizedPath;
        scene.actualDurationSeconds = normProbe.durationSeconds;
        scene.hasAudio = normProbe.hasAudio;
        scene.status = "DOWNLOADED";
        scene.errorMessage = null;
        this.updateSceneProgress(
          job,
          sceneIndex,
          100,
          `Completed scene ${sceneIndex + 1}/${job.scenes.length}`
        );
        this.persistJobs();
        return;
      } catch (err) {
        lastError = err;
        scene.errorMessage = err.message;
        const isRetryable = err instanceof ProviderApiError ? err.retryable : true;
        if (!isRetryable) {
          scene.status = "FAILED";
          this.persistJobs();
          throw err;
        }
        // Reset upstream ID if upstream task itself failed so retry gets a fresh task
        scene.upstreamJobId = null;
        scene.upstreamVideoUrl = null;
        scene.status = "FAILED";
        this.persistJobs();

        if (attempt < maxAttempts) {
          this.updateSceneProgress(
            job,
            sceneIndex,
            0,
            `Scene ${sceneIndex + 1} encountered a temporary error; retrying (${attempt}/${maxAttempts})...`
          );
          await new Promise((r) => setTimeout(r, Math.min(2000, this.config.pollIntervalMs * attempt)));
        }
      }
    }

    throw lastError || new ProviderApiError(`Scene ${sceneIndex + 1} failed after ${maxAttempts} attempts.`);
  }

  async pollSceneUntilReady(job, scene, sceneIndex) {
    const startTime = Date.now();
    let consecutivePollErrors = 0;
    const maxConsecutiveErrors = 8;

    while (true) {
      if (job.status === "PAUSED") {
        throw new ProviderApiError("Job paused by user.", {
          statusCode: 409,
          errorCode: "JOB_PAUSED",
          retryable: true,
        });
      }

      if (Date.now() - startTime > this.config.sceneTimeoutMs) {
        throw new ProviderApiError(
          `Scene ${sceneIndex + 1} timed out waiting for upstream provider.`,
          { statusCode: 504, errorCode: "SCENE_TIMEOUT", retryable: true }
        );
      }

      await new Promise((resolve) => setTimeout(resolve, this.config.pollIntervalMs));

      try {
        const result = await this.providerAdapter.pollJob({
          provider: job.provider,
          upstreamJobId: scene.upstreamJobId,
          upstreamPollUrl: scene.upstreamPollUrl,
          upstreamResultUrl: scene.upstreamResultUrl,
        });
        consecutivePollErrors = 0;

        if (result.status === "SUCCEEDED" && result.upstreamVideoUrl) {
          return result.upstreamVideoUrl;
        }

        if (result.status === "FAILED") {
          throw new ProviderApiError(
            result.errorMessage || `Scene ${sceneIndex + 1} failed on provider.`,
            {
              statusCode: 502,
              errorCode: result.errorCode || "PROVIDER_GENERATION_FAILED",
              retryable: result.retryable !== false,
            }
          );
        }

        scene.status = result.status === "QUEUED" ? "QUEUED" : "PROCESSING";
        const scenePct = typeof result.progressPercent === "number" ? result.progressPercent : 35;
        this.updateSceneProgress(
          job,
          sceneIndex,
          Math.min(88, scenePct),
          `Scene ${sceneIndex + 1}/${job.scenes.length}: ${result.stageMessage || "Rendering..."}`
        );
        this.persistJobs();
      } catch (err) {
        if (err instanceof ProviderApiError && !err.retryable) {
          throw err;
        }
        consecutivePollErrors++;
        if (consecutivePollErrors >= maxConsecutiveErrors) {
          throw err;
        }
        this.updateSceneProgress(
          job,
          sceneIndex,
          20,
          `Scene ${sceneIndex + 1}/${job.scenes.length}: temporary network retry (${consecutivePollErrors}/${maxConsecutiveErrors})...`
        );
      }
    }
  }

  async downloadUpstreamClip(videoUrl, destPath, providerId) {
    const apiKey = this.config.getApiKey(providerId);
    const headers = getAuthHeadersForDownload(providerId, apiKey);
    const response = await this.fetchImpl(videoUrl, {
      method: "GET",
      headers,
      redirect: "follow",
    });
    if (!response.ok || !response.body) {
      throw new ProviderApiError(
        `Failed to download generated scene clip (HTTP ${response.status}).`,
        {
          statusCode: response.status === 404 || response.status === 410 ? 410 : 502,
          errorCode: "SCENE_DOWNLOAD_FAILED",
          retryable: true,
        }
      );
    }

    const tmpPath = `${destPath}.part`;
    const fileStream = fs.createWriteStream(tmpPath);
    await finished(Readable.fromWeb(response.body).pipe(fileStream));
    const stat = fs.statSync(tmpPath);
    if (stat.size <= 0) {
      fs.rmSync(tmpPath, { force: true });
      throw new ProviderApiError("Downloaded scene clip was empty (0 bytes).", {
        statusCode: 502,
        errorCode: "EMPTY_SCENE_FILE",
        retryable: true,
      });
    }
    fs.renameSync(tmpPath, destPath);
  }

  updateSceneProgress(job, sceneIndex, sceneLocalPct, message) {
    const total = Math.max(1, job.scenes.length);
    const completed = job.scenes.filter((s) => s.status === "DOWNLOADED").length;
    // Scene generation spans 0..85% of overall pipeline progress
    const fraction = (completed + (sceneLocalPct / 100) * (job.scenes[sceneIndex]?.status === "DOWNLOADED" ? 0 : 1)) / total;
    job.progressPercent = Math.min(84, Math.max(0, Math.round(fraction * 85)));
    job.stageMessage = message;
    job.updatedAtMs = Date.now();
  }

  async getJob(jobId, baseUrl) {
    const job = this.jobs.get(jobId);
    if (!job) return null;

    if (
      job.status === "SUCCEEDED" &&
      job.expiresAtMs &&
      Date.now() > job.expiresAtMs
    ) {
      job.status = "EXPIRED";
      job.fileVerified = false;
      job.errorCode = "URL_EXPIRED";
      job.errorMessage =
        "The temporary video download window expired. Resume or retry to regenerate.";
      job.retryable = true;
      job.updatedAtMs = Date.now();
      this.persistJobs();
    }

    return this.toPublicJob(job, baseUrl);
  }

  async verifyJobDownloadReady(jobId) {
    const job = this.jobs.get(jobId);
    if (!job) {
      return {
        ok: false,
        statusCode: 404,
        errorCode: "JOB_NOT_FOUND",
        message: "Video job not found.",
      };
    }

    if (job.status === "EXPIRED" || (job.expiresAtMs && Date.now() > job.expiresAtMs)) {
      job.status = "EXPIRED";
      job.fileVerified = false;
      job.errorCode = "URL_EXPIRED";
      job.errorMessage = "The generated video download link has expired. Resume or retry generation.";
      job.retryable = true;
      job.updatedAtMs = Date.now();
      this.persistJobs();
      return {
        ok: false,
        statusCode: 410,
        errorCode: "URL_EXPIRED",
        message: job.errorMessage,
      };
    }

    if (
      job.status !== "SUCCEEDED" ||
      !job.fileVerified ||
      !job.localOutputPath ||
      !fs.existsSync(job.localOutputPath)
    ) {
      return {
        ok: false,
        statusCode: 409,
        errorCode: "VIDEO_NOT_READY",
        message: "Assembled MP4 file is not ready or missing on server.",
      };
    }

    const stat = fs.statSync(job.localOutputPath);
    if (stat.size <= 0) {
      return {
        ok: false,
        statusCode: 500,
        errorCode: "INVALID_VIDEO_FILE",
        message: "Video file on server is empty.",
      };
    }

    return { ok: true, job, fileSize: stat.size };
  }

  async pauseJob(jobId, baseUrl) {
    const job = this.jobs.get(jobId);
    if (!job) {
      throw new ProviderApiError("Video job not found.", {
        statusCode: 404,
        errorCode: "JOB_NOT_FOUND",
      });
    }
    if (
      job.status === "QUEUED" ||
      job.status === "PROCESSING" ||
      job.status === "ASSEMBLING"
    ) {
      job.status = "PAUSED";
      job.stageMessage = "Paused — scene progress saved and ready to resume";
      job.retryable = true;
      job.updatedAtMs = Date.now();
      this.persistJobs();
    }
    return { job: this.toPublicJob(job, baseUrl) };
  }

  async resumeOrRetryJob(jobId, baseUrl, { forceFresh = false } = {}) {
    const existing = this.jobs.get(jobId);
    if (!existing) {
      throw new ProviderApiError("Video job not found.", {
        statusCode: 404,
        errorCode: "JOB_NOT_FOUND",
      });
    }

    if (
      existing.status === "QUEUED" ||
      existing.status === "PROCESSING" ||
      existing.status === "ASSEMBLING" ||
      existing.status === "VERIFYING_FILE"
    ) {
      return { job: this.toPublicJob(existing, baseUrl), deduplicated: true };
    }

    if (!forceFresh && existing.scenes && existing.scenes.length > 0 && existing.status !== "SUCCEEDED") {
      // Resume interrupted/failed/expired job from last completed scene!
      existing.status = "QUEUED";
      existing.errorMessage = null;
      existing.errorCode = null;
      existing.fileVerified = false;
      existing.expiresAtMs = null;
      for (const s of existing.scenes) {
        if (s.status === "FAILED") {
          s.status = "PENDING";
          s.errorMessage = null;
        }
      }
      const completed = existing.scenes.filter((s) => s.status === "DOWNLOADED").length;
      existing.stageMessage = `Resuming from scene ${Math.min(existing.scenes.length, completed + 1)}/${existing.scenes.length}...`;
      existing.updatedAtMs = Date.now();
      this.persistJobs();
      this.startOrchestration(existing.id);
      return { job: this.toPublicJob(existing, baseUrl), deduplicated: false };
    }

    return this.submitGeneration({
      prompt: existing.prompt,
      provider: existing.provider,
      model: existing.model,
      aspectRatio: existing.aspectRatio,
      durationSeconds: existing.durationSeconds,
      clientRequestId: `retry_${jobId}_${crypto.randomUUID().slice(0, 8)}`,
    });
  }

  listJobs(baseUrl) {
    const now = Date.now();
    let changed = false;
    for (const job of this.jobs.values()) {
      if (job.status === "SUCCEEDED" && job.expiresAtMs && now > job.expiresAtMs) {
        job.status = "EXPIRED";
        job.fileVerified = false;
        job.errorCode = "URL_EXPIRED";
        job.errorMessage = "Download link expired. Resume or retry to regenerate.";
        job.retryable = true;
        job.updatedAtMs = now;
        changed = true;
      }
    }
    if (changed) this.persistJobs();

    return [...this.jobs.values()]
      .sort((a, b) => b.createdAtMs - a.createdAtMs)
      .map((job) => this.toPublicJob(job, baseUrl));
  }

  toPublicJob(job, baseUrl = "") {
    const effectiveBase = this.config.publicBaseUrl || baseUrl;
    const isReady =
      job.status === "SUCCEEDED" &&
      job.fileVerified &&
      job.localOutputPath &&
      fs.existsSync(job.localOutputPath);
    const downloadPath = `/api/v1/videos/${job.id}/download`;
    const downloadUrl = isReady
      ? effectiveBase
        ? `${effectiveBase}${downloadPath}`
        : downloadPath
      : null;

    const scenes = Array.isArray(job.scenes) ? job.scenes : [];
    const totalScenes = scenes.length;
    const completedScenes = scenes.filter((s) => s.status === "DOWNLOADED").length;
    const canResume =
      (job.status === "FAILED" || job.status === "PAUSED" || job.status === "EXPIRED") &&
      totalScenes > 0;

    return {
      id: job.id,
      prompt: job.prompt,
      provider: job.provider,
      providerName: job.providerName,
      model: job.model,
      aspectRatio: job.aspectRatio,
      durationSeconds: job.durationSeconds,
      actualVideoDurationSeconds: job.actualVideoDurationSeconds ?? null,
      status: job.status,
      progressPercent: job.progressPercent,
      stageMessage: job.stageMessage,
      totalScenes,
      completedScenes,
      currentSceneIndex: job.currentSceneIndex ?? 0,
      canResume,
      elapsedSeconds: Math.max(
        0,
        Math.floor(
          ((isReady || job.status === "FAILED" || job.status === "EXPIRED" || job.status === "PAUSED"
            ? job.updatedAtMs
            : Date.now()) -
            job.createdAtMs) /
            1000
        )
      ),
      downloadUrl,
      fileVerified: Boolean(isReady),
      contentType: job.contentType,
      contentLength: job.contentLength,
      expiresAtMs: job.expiresAtMs,
      errorMessage: job.errorMessage,
      errorCode: job.errorCode,
      retryable: job.retryable,
      createdAtMs: job.createdAtMs,
      updatedAtMs: job.updatedAtMs,
    };
  }
}
