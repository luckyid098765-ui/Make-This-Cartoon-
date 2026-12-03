import test from "node:test";
import assert from "node:assert/strict";
import http from "node:http";
import os from "node:os";
import path from "node:path";
import fs from "node:fs";
import { spawnSync } from "node:child_process";
import { createConfig } from "../src/config/config.js";
import { createAppServer } from "../src/server.js";
import { probeMediaFile } from "../src/services/videoAssembler.js";
import { planScenes } from "../src/services/scenePlanner.js";

function tempWorkDir(name) {
  const dir = path.join(os.tmpdir(), `ai_master_test_${name}_${Date.now()}_${Math.random().toString(16).slice(2, 6)}`);
  fs.mkdirSync(dir, { recursive: true });
  return dir;
}

function generateSampleMp4Clip(outputPath, { durationSec = 2, withAudio = false, color = "0x1E293B" } = {}) {
  const args = [
    "-y",
    "-f",
    "lavfi",
    "-i",
    `color=c=${color}:s=320x180:d=${durationSec}:r=24`,
  ];
  if (withAudio) {
    args.push("-f", "lavfi", "-i", `sine=frequency=440:duration=${durationSec}`);
  }
  args.push("-c:v", "libx264", "-pix_fmt", "yuv420p");
  if (withAudio) {
    args.push("-c:a", "aac", "-shortest");
  }
  args.push(outputPath);

  const res = spawnSync("ffmpeg", args, { stdio: "pipe" });
  if (res.status !== 0) {
    throw new Error(`ffmpeg sample generation failed: ${res.stderr.toString()}`);
  }
  return fs.readFileSync(outputPath);
}

function startMockUpstream({
  silentClipBytes,
  audioClipBytes,
  failOnSubmitIndices = new Set(),
  videoAvailable = true,
} = {}) {
  let submitCount = 0;
  let pollCount = 0;
  const clipByPred = new Map();

  const server = http.createServer((req, res) => {
    const url = new URL(req.url, "http://127.0.0.1");

    if (req.method === "POST" && url.pathname.startsWith("/v1/models/")) {
      submitCount++;
      const currentSubmit = submitCount;
      if (failOnSubmitIndices.has(currentSubmit)) {
        res.writeHead(500, { "Content-Type": "application/json" });
        res.end(JSON.stringify({ detail: "Simulated upstream GPU failure" }));
        return;
      }
      const predId = `pred_${currentSubmit}`;
      // Alternate silent and audio clips to verify FFmpeg audio-sync normalization
      clipByPred.set(predId, currentSubmit % 2 === 1 ? silentClipBytes : audioClipBytes);
      res.writeHead(201, { "Content-Type": "application/json" });
      res.end(
        JSON.stringify({
          id: predId,
          status: "starting",
          urls: { get: `${upstreamBase}/v1/predictions/${predId}` },
        })
      );
      return;
    }

    if (req.method === "GET" && url.pathname.startsWith("/v1/predictions/")) {
      pollCount++;
      const predId = url.pathname.split("/").pop();
      res.writeHead(200, { "Content-Type": "application/json" });
      res.end(
        JSON.stringify({
          id: predId,
          status: "succeeded",
          output: `${upstreamBase}/media/${predId}.mp4`,
        })
      );
      return;
    }

    if (url.pathname.startsWith("/media/")) {
      if (!videoAvailable) {
        res.writeHead(404);
        res.end("Not Found");
        return;
      }
      const predId = url.pathname.split("/").pop().replace(".mp4", "");
      const buf = clipByPred.get(predId) || silentClipBytes;
      res.writeHead(200, {
        "Content-Type": "video/mp4",
        "Content-Length": buf.length,
      });
      if (req.method === "HEAD") {
        res.end();
        return;
      }
      res.end(buf);
      return;
    }

    res.writeHead(404);
    res.end();
  });

  let upstreamBase = "";
  return new Promise((resolve) => {
    server.listen(0, "127.0.0.1", () => {
      const addr = server.address();
      upstreamBase = `http://127.0.0.1:${addr.port}`;
      resolve({
        baseUrl: upstreamBase,
        getStats: () => ({ submitCount, pollCount }),
        close: () => new Promise((r) => server.close(r)),
      });
    });
  });
}

function listenApp(appServer) {
  return new Promise((resolve) => {
    appServer.listen(0, "127.0.0.1", () => {
      const addr = appServer.address();
      resolve({
        baseUrl: `http://127.0.0.1:${addr.port}`,
        close: () => new Promise((r) => appServer.close(r)),
      });
    });
  });
}

test("missing API key returns clear 503 setup diagnostics", async () => {
  const dir = tempWorkDir("missing_key");
  const config = createConfig({
    VIDEO_API_PROVIDER: "gemini_veo",
    GEMINI_API_KEY: "",
    DATA_DIR: dir,
    JOB_STORE_PATH: path.join(dir, "jobs.json"),
  });
  const { server } = createAppServer({ config });
  const app = await listenApp(server);

  try {
    const healthRes = await fetch(`${app.baseUrl}/api/v1/health`);
    assert.equal(healthRes.status, 200);
    const health = await healthRes.json();
    assert.equal(health.configured, false);
    assert.deepEqual(health.supportedDurationsSeconds, [600, 900, 1200, 1800]);

    const genRes = await fetch(`${app.baseUrl}/api/v1/videos/generate`, {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({ prompt: "A glowing neon city in rain", durationSeconds: 600 }),
    });
    assert.equal(genRes.status, 503);
    const genErr = await genRes.json();
    assert.equal(genErr.errorCode, "API_KEY_MISSING");
  } finally {
    await app.close();
    fs.rmSync(dir, { recursive: true, force: true });
  }
});

test("scenePlanner produces progressive multi-scene storyboards for 10, 15, 20, and 30 minutes", () => {
  for (const seconds of [600, 900, 1200, 1800]) {
    const plan = planScenes({
      prompt: "Cosmic nebula journey",
      providerId: "gemini_veo",
      targetDurationSeconds: seconds,
      maxUniqueScenes: 12,
    });
    assert.equal(plan.targetDurationSeconds, seconds);
    assert.ok(plan.scenes.length >= 6);
    assert.ok(plan.scenes[0].prompt.includes("Cosmic nebula journey"));
  }
});

async function waitForJobStatuses(baseUrl, jobId, targetStatuses, timeoutMs = 45000) {
  const start = Date.now();
  let lastJob = null;
  while (Date.now() - start < timeoutMs) {
    const r = await fetch(`${baseUrl}/api/v1/videos/${jobId}`);
    if (r.ok) {
      const d = await r.json();
      lastJob = d.job;
      if (targetStatuses.includes(lastJob.status)) {
        return lastJob;
      }
    }
    await new Promise((resolve) => setTimeout(resolve, 100));
  }
  throw new Error(
    `Timed out after ${timeoutMs}ms waiting for ${targetStatuses.join("/")}; last status=${lastJob?.status}, stage=${lastJob?.stageMessage}, err=${lastJob?.errorMessage}`
  );
}

test("assembles real 10m, 15m, 20m, and 30m synchronized MP4 videos with FFmpeg and serves valid Range downloads", async () => {
  const dir = tempWorkDir("long_assembly");
  const silentClipBytes = generateSampleMp4Clip(path.join(dir, "silent.mp4"), {
    durationSec: 10,
    withAudio: false,
  });
  const audioClipBytes = generateSampleMp4Clip(path.join(dir, "audio.mp4"), {
    durationSec: 10,
    withAudio: true,
    color: "0x0F172A",
  });
  const upstream = await startMockUpstream({ silentClipBytes, audioClipBytes });

  const config = createConfig({
    VIDEO_API_PROVIDER: "replicate",
    REPLICATE_API_TOKEN: "test-secret-token",
    REPLICATE_API_BASE_URL: upstream.baseUrl,
    DATA_DIR: dir,
    JOB_STORE_PATH: path.join(dir, "jobs.json"),
    JOB_POLL_INTERVAL_MS: "20",
    MAX_UNIQUE_SCENES: "2",
    UPSTREAM_RETRY_ATTEMPTS: "2",
    SCENE_RETRY_ATTEMPTS: "2",
  });
  const { server } = createAppServer({ config });
  const app = await listenApp(server);

  try {
    // Verify nonexistent job returns clean 404 JSON
    const missingDownload = await fetch(`${app.baseUrl}/api/v1/videos/nonexistent_id/download`);
    assert.equal(missingDownload.status, 404);
    const missingJson = await missingDownload.json();
    assert.equal(missingJson.errorCode, "JOB_NOT_FOUND");

    // Test all four durations: 10m (600s), 15m (900s), 20m (1200s), 30m (1800s)
    for (const targetSeconds of [600, 900, 1200, 1800]) {
      const res = await fetch(`${app.baseUrl}/api/v1/videos/generate`, {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({
          prompt: `Epic mountain timelapse ${targetSeconds}`,
          aspectRatio: "16:9",
          durationSeconds: targetSeconds,
          clientRequestId: `req_${targetSeconds}`,
        }),
      });
      assert.equal(res.status, 202);
      const { job } = await res.json();
      assert.equal(job.durationSeconds, targetSeconds);

      const latest = await waitForJobStatuses(app.baseUrl, job.id, ["SUCCEEDED", "FAILED"], 60000);

      assert.equal(latest.status, "SUCCEEDED", `Expected SUCCEEDED, got ${latest.status}: ${latest.errorMessage}`);
      assert.equal(latest.fileVerified, true);
      assert.equal(latest.progressPercent, 100);
      assert.ok(latest.actualVideoDurationSeconds >= targetSeconds - 2);
      assert.ok(latest.downloadUrl.endsWith(`/api/v1/videos/${job.id}/download`));

      // Verify full download and partial Range request (no 404s)
      const headRes = await fetch(latest.downloadUrl, { method: "HEAD" });
      assert.equal(headRes.status, 200);
      assert.equal(headRes.headers.get("content-type"), "video/mp4");

      const rangeRes = await fetch(latest.downloadUrl, {
        headers: { Range: "bytes=0-1023" },
      });
      assert.equal(rangeRes.status, 206);
      const rangeBytes = Buffer.from(await rangeRes.arrayBuffer());
      assert.equal(rangeBytes.length, 1024);
      assert.ok(rangeBytes.includes("ftyp"));

      // Verify assembled file on disk with ffprobe directly
      const diskPath = path.join(dir, "videos", `${job.id}.mp4`);
      const probe = await probeMediaFile(diskPath);
      assert.equal(probe.valid, true);
      assert.equal(probe.hasAudio, true);
      assert.ok(probe.durationSeconds >= targetSeconds - 2);
    }
  } finally {
    await app.close();
    await upstream.close();
    fs.rmSync(dir, { recursive: true, force: true });
  }
});

test("resumes interrupted multi-scene job without losing completed scenes", async () => {
  const dir = tempWorkDir("resume_job");
  const silentClipBytes = generateSampleMp4Clip(path.join(dir, "silent.mp4"), {
    durationSec: 10,
    withAudio: false,
  });
  const audioClipBytes = generateSampleMp4Clip(path.join(dir, "audio.mp4"), {
    durationSec: 10,
    withAudio: true,
  });

  // Fail submissions 2 & 3 so Scene 1 succeeds and Scene 2 fails, then succeed on resume (submission 4)
  const upstream = await startMockUpstream({
    silentClipBytes,
    audioClipBytes,
    failOnSubmitIndices: new Set([2, 3]),
  });

  const config = createConfig({
    VIDEO_API_PROVIDER: "replicate",
    REPLICATE_API_TOKEN: "test-secret-token",
    REPLICATE_API_BASE_URL: upstream.baseUrl,
    DATA_DIR: dir,
    JOB_STORE_PATH: path.join(dir, "jobs.json"),
    JOB_POLL_INTERVAL_MS: "20",
    MAX_UNIQUE_SCENES: "2",
    UPSTREAM_RETRY_ATTEMPTS: "1",
    SCENE_RETRY_ATTEMPTS: "2",
  });
  const { server } = createAppServer({ config });
  const app = await listenApp(server);

  try {
    const res = await fetch(`${app.baseUrl}/api/v1/videos/generate`, {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({
        prompt: "Deep ocean bioluminescence",
        durationSeconds: 900,
        clientRequestId: "req_resume_01",
      }),
    });
    const { job } = await res.json();

    const failedState = await waitForJobStatuses(app.baseUrl, job.id, ["FAILED"], 45000);

    assert.equal(failedState.status, "FAILED");
    assert.equal(failedState.completedScenes, 1);
    assert.equal(failedState.canResume, true);
    const submitsBeforeResume = upstream.getStats().submitCount;

    // Resume from scene 2
    const resumeRes = await fetch(`${app.baseUrl}/api/v1/videos/${job.id}/resume`, {
      method: "POST",
    });
    assert.equal(resumeRes.status, 202);

    const resumedFinal = await waitForJobStatuses(app.baseUrl, job.id, ["SUCCEEDED", "FAILED"], 45000);

    assert.equal(resumedFinal.status, "SUCCEEDED");
    assert.equal(resumedFinal.completedScenes, 2);
    // Only 1 new submission happened for scene 2 (scene 1 was preserved!)
    assert.equal(upstream.getStats().submitCount, submitsBeforeResume + 1);
  } finally {
    await app.close();
    await upstream.close();
    fs.rmSync(dir, { recursive: true, force: true });
  }
});
