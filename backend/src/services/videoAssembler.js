import { spawn } from "node:child_process";
import fs from "node:fs";
import path from "node:path";

const RESOLUTION_BY_ASPECT = {
  "16:9": { width: 1280, height: 720 },
  "9:16": { width: 720, height: 1280 },
  "1:1": { width: 720, height: 720 },
};

function runProcess(command, args, { onStdoutLine } = {}) {
  return new Promise((resolve, reject) => {
    const child = spawn(command, args, { stdio: ["ignore", "pipe", "pipe"] });
    let stdout = "";
    let stderr = "";
    let lineBuffer = "";

    child.stdout.on("data", (chunk) => {
      const text = chunk.toString("utf8");
      stdout += text;
      if (onStdoutLine) {
        lineBuffer += text;
        const lines = lineBuffer.split(/\r?\n/);
        lineBuffer = lines.pop() ?? "";
        for (const line of lines) {
          onStdoutLine(line);
        }
      }
    });

    child.stderr.on("data", (chunk) => {
      stderr += chunk.toString("utf8");
    });

    child.on("error", (err) => {
      reject(new Error(`Failed to execute ${command}: ${err.message}`));
    });

    child.on("close", (code) => {
      if (lineBuffer && onStdoutLine) {
        onStdoutLine(lineBuffer);
      }
      if (code === 0) {
        resolve({ stdout, stderr });
      } else {
        reject(new Error(`${command} exited with code ${code}: ${stderr.slice(-600)}`));
      }
    });
  });
}

export async function probeMediaFile(filePath, { ffprobeBin = "ffprobe" } = {}) {
  if (!filePath || !fs.existsSync(filePath)) {
    return { valid: false, reason: "File does not exist on disk." };
  }
  const stat = fs.statSync(filePath);
  if (stat.size <= 0) {
    return { valid: false, reason: "Media file is 0 bytes." };
  }

  const { stdout } = await runProcess(ffprobeBin, [
    "-v",
    "error",
    "-print_format",
    "json",
    "-show_format",
    "-show_streams",
    filePath,
  ]);

  const parsed = JSON.parse(stdout);
  const streams = Array.isArray(parsed.streams) ? parsed.streams : [];
  const videoStream = streams.find((s) => s.codec_type === "video");
  const audioStream = streams.find((s) => s.codec_type === "audio");
  const durationSeconds = Number(parsed?.format?.duration || videoStream?.duration || 0);

  if (!videoStream || !Number.isFinite(durationSeconds) || durationSeconds <= 0) {
    return {
      valid: false,
      reason: "File does not contain a valid playable video stream.",
    };
  }

  return {
    valid: true,
    sizeBytes: stat.size,
    durationSeconds,
    hasAudio: Boolean(audioStream),
    videoCodec: videoStream.codec_name,
    audioCodec: audioStream?.codec_name || null,
    width: Number(videoStream.width || 0),
    height: Number(videoStream.height || 0),
  };
}

/**
 * Normalizes a single downloaded scene clip into uniform H.264 CFR + 48kHz stereo AAC
 * (synthesizing silent stereo audio if the upstream clip has no audio track)
 * so concatenation never drops frames or drifts audio/video synchronization.
 */
export async function normalizeSceneClip({
  inputPath,
  outputPath,
  aspectRatio = "16:9",
  fps = 24,
  ffmpegBin = "ffmpeg",
  ffprobeBin = "ffprobe",
}) {
  const probe = await probeMediaFile(inputPath, { ffprobeBin });
  if (!probe.valid) {
    throw new Error(`Invalid scene clip (${inputPath}): ${probe.reason}`);
  }

  const { width, height } = RESOLUTION_BY_ASPECT[aspectRatio] || RESOLUTION_BY_ASPECT["16:9"];
  fs.mkdirSync(path.dirname(outputPath), { recursive: true });

  const vf = [
    `scale=${width}:${height}:force_original_aspect_ratio=decrease`,
    `pad=${width}:${height}:(ow-iw)/2:(oh-ih)/2:color=black`,
    "setsar=1",
    `fps=${fps}`,
    "format=yuv420p",
  ].join(",");

  const args = ["-y", "-i", inputPath];
  if (!probe.hasAudio) {
    args.push("-f", "lavfi", "-i", "anullsrc=channel_layout=stereo:sample_rate=48000");
  }

  args.push(
    "-map",
    "0:v:0",
    "-map",
    probe.hasAudio ? "0:a:0" : "1:a:0",
    "-vf",
    vf,
    "-c:v",
    "libx264",
    "-preset",
    "veryfast",
    "-threads",
    "0",
    "-crf",
    "21",
    "-g",
    String(fps),
    "-keyint_min",
    String(fps),
    "-sc_threshold",
    "0",
    "-c:a",
    "aac",
    "-b:a",
    "128k",
    "-ar",
    "48000",
    "-ac",
    "2",
    "-af",
    "aresample=async=1:first_pts=0",
    "-shortest",
    "-movflags",
    "+faststart",
    outputPath
  );

  await runProcess(ffmpegBin, args);
  return probeMediaFile(outputPath, { ffprobeBin });
}

/**
 * Combines normalized scene MP4s into a single synchronized MP4 of exact targetDurationSeconds
 * (e.g., 600s, 900s, 1200s, 1800s) using FFmpeg concat demuxer with real-time progress reporting.
 */
export async function assembleScenesToTargetDuration({
  normalizedScenes,
  targetDurationSeconds,
  outputPath,
  workDir,
  ffmpegBin = "ffmpeg",
  ffprobeBin = "ffprobe",
  onProgress,
}) {
  if (!normalizedScenes || normalizedScenes.length === 0) {
    throw new Error("No valid scenes available to assemble.");
  }

  fs.mkdirSync(path.dirname(outputPath), { recursive: true });
  fs.mkdirSync(workDir, { recursive: true });

  const concatListPath = path.join(workDir, "concat_list.txt");
  const entries = [];
  let accumulated = 0;
  let cursor = 0;

  while (accumulated < targetDurationSeconds - 0.05) {
    const scene = normalizedScenes[cursor % normalizedScenes.length];
    const safePath = path.resolve(scene.path).replace(/'/g, "'\\''");
    entries.push(`file '${safePath}'`);
    accumulated += Math.max(0.5, scene.durationSeconds || 5);
    cursor++;
    // Safety bound against pathological metadata
    if (cursor > 10_000) break;
  }

  fs.writeFileSync(concatListPath, entries.join("\n") + "\n", "utf8");

  const tempOutPath = `${outputPath}.tmp.mp4`;
  const targetUs = targetDurationSeconds * 1_000_000;

  const args = [
    "-y",
    "-f",
    "concat",
    "-safe",
    "0",
    "-i",
    concatListPath,
    "-t",
    String(targetDurationSeconds),
    "-c:v",
    "copy",
    "-c:a",
    "copy",
    "-avoid_negative_ts",
    "make_zero",
    "-movflags",
    "+faststart",
    "-progress",
    "pipe:1",
    tempOutPath,
  ];

  await runProcess(ffmpegBin, args, {
    onStdoutLine: (line) => {
      if (!onProgress) return;
      if (line.startsWith("out_time_us=")) {
        const outUs = Number(line.slice("out_time_us=".length));
        if (Number.isFinite(outUs) && targetUs > 0) {
          const pct = Math.min(99, Math.max(0, Math.round((outUs / targetUs) * 100)));
          onProgress(pct);
        }
      }
    },
  });

  fs.renameSync(tempOutPath, outputPath);
  if (onProgress) onProgress(100);

  const finalProbe = await probeMediaFile(outputPath, { ffprobeBin });
  if (!finalProbe.valid) {
    throw new Error(`Assembled output verification failed: ${finalProbe.reason}`);
  }
  return finalProbe;
}
