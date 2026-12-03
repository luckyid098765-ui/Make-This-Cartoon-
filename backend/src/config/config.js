import fs from "node:fs";
import path from "node:path";
import { fileURLToPath } from "node:url";

const __dirname = path.dirname(fileURLToPath(import.meta.url));
const BACKEND_ROOT = path.resolve(__dirname, "../..");

export function loadDotEnv(envPath = path.join(BACKEND_ROOT, ".env")) {
  if (!fs.existsSync(envPath)) return;
  const lines = fs.readFileSync(envPath, "utf8").split(/\r?\n/);
  for (const rawLine of lines) {
    const line = rawLine.trim();
    if (!line || line.startsWith("#")) continue;
    const eqIndex = line.indexOf("=");
    if (eqIndex <= 0) continue;
    const key = line.slice(0, eqIndex).trim();
    let value = line.slice(eqIndex + 1).trim();
    if (
      (value.startsWith('"') && value.endsWith('"')) ||
      (value.startsWith("'") && value.endsWith("'"))
    ) {
      value = value.slice(1, -1);
    }
    if (!(key in process.env)) {
      process.env[key] = value;
    }
  }
}

export const PROVIDERS = {
  gemini_veo: {
    id: "gemini_veo",
    displayName: "Google Gemini Veo",
    envVar: "GEMINI_API_KEY",
    defaultModel: "veo-3.0-generate-001",
    supportedModels: ["veo-3.0-generate-001", "veo-2.0-generate-001"],
    maxClipDurationSeconds: 8,
    supportsProgressPercent: false,
    docsUrl: "https://ai.google.dev/gemini-api/docs/video",
  },
  replicate: {
    id: "replicate",
    displayName: "Replicate Video API",
    envVar: "REPLICATE_API_TOKEN",
    defaultModel: "wan-video/wan-2.1-t2v-480p",
    supportedModels: [
      "wan-video/wan-2.1-t2v-480p",
      "minimax/video-01",
      "luma/ray",
    ],
    maxClipDurationSeconds: 5,
    supportsProgressPercent: true,
    docsUrl: "https://replicate.com/docs/reference/http",
  },
  fal: {
    id: "fal",
    displayName: "fal.ai Video Queue",
    envVar: "FAL_KEY",
    defaultModel: "fal-ai/veo2",
    supportedModels: [
      "fal-ai/veo2",
      "fal-ai/kling-video/v1.6/standard/text-to-video",
      "fal-ai/minimax/video-01",
    ],
    maxClipDurationSeconds: 5,
    supportsProgressPercent: false,
    docsUrl: "https://fal.ai/docs/model-endpoints/queue",
  },
  runway: {
    id: "runway",
    displayName: "Runway Gen API",
    envVar: "RUNWAYML_API_SECRET",
    defaultModel: "gen4_turbo",
    supportedModels: ["gen4_turbo", "veo3"],
    maxClipDurationSeconds: 10,
    supportsProgressPercent: true,
    docsUrl: "https://docs.dev.runwayml.com/",
  },
};

export function createConfig(env = process.env) {
  const activeProviderId = PROVIDERS[env.VIDEO_API_PROVIDER]
    ? env.VIDEO_API_PROVIDER
    : "gemini_veo";

  return {
    port: Number(env.PORT || 8080),
    publicBaseUrl: (env.PUBLIC_BASE_URL || "").replace(/\/+$/, ""),
    activeProviderId,
    defaultModelOverride: (env.VIDEO_API_MODEL || "").trim(),
    dataDir: env.DATA_DIR || path.join(BACKEND_ROOT, "data"),
    jobStorePath:
      env.JOB_STORE_PATH || path.join(BACKEND_ROOT, "data", "jobs.json"),
    pollIntervalMs: Number(env.JOB_POLL_INTERVAL_MS || 3000),
    sceneTimeoutMs: Number(env.SCENE_TIMEOUT_MS || 900_000),
    pollTimeoutMs: Number(env.JOB_POLL_TIMEOUT_MS || 7_200_000),
    upstreamRetryAttempts: Number(env.UPSTREAM_RETRY_ATTEMPTS || 3),
    sceneRetryAttempts: Number(env.SCENE_RETRY_ATTEMPTS || 3),
    maxUniqueScenes:
      env.MAX_UNIQUE_SCENES !== undefined && env.MAX_UNIQUE_SCENES !== ""
        ? Number(env.MAX_UNIQUE_SCENES)
        : 12,
    videoExpiryMs: Number(env.VIDEO_EXPIRY_MS || 7 * 86_400_000),
    ffmpegBin: env.FFMPEG_BIN || "ffmpeg",
    ffprobeBin: env.FFPROBE_BIN || "ffprobe",
    baseUrls: {
      gemini_veo: (
        env.GEMINI_API_BASE_URL || "https://generativelanguage.googleapis.com"
      ).replace(/\/+$/, ""),
      replicate: (
        env.REPLICATE_API_BASE_URL || "https://api.replicate.com"
      ).replace(/\/+$/, ""),
      fal: (env.FAL_API_BASE_URL || "https://queue.fal.run").replace(
        /\/+$/,
        ""
      ),
      runway: (
        env.RUNWAY_API_BASE_URL || "https://api.dev.runwayml.com"
      ).replace(/\/+$/, ""),
    },
    getApiKey(providerId) {
      const meta = PROVIDERS[providerId];
      if (!meta) return "";
      return (env[meta.envVar] || "").trim();
    },
    isProviderConfigured(providerId) {
      return this.getApiKey(providerId).length > 0;
    },
    getMissingConfigInstructions(providerId) {
      const meta = PROVIDERS[providerId] || PROVIDERS.gemini_veo;
      return (
        `Backend API key missing for ${meta.displayName}. ` +
        `Set ${meta.envVar} in backend/.env (or your server environment variables) ` +
        `and restart the AI Master backend server. Never put secret keys in the Android APK.`
      );
    },
  };
}
