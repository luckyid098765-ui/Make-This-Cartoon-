import { PROVIDERS } from "../config/config.js";

export const SUPPORTED_LONG_DURATIONS_SECONDS = new Set([600, 900, 1200, 1800]);

const CHAPTER_ARCS = [
  {
    title: "Opening Establishing Shot",
    direction: "slow sweeping wide-angle establishing shot, dramatic atmospheric lighting, deep depth of field",
  },
  {
    title: "World Immersion",
    direction: "smooth tracking camera gliding forward through rich environmental details, volumetric light shafts",
  },
  {
    title: "Dynamic Movement",
    direction: "fluid Steadicam motion following subtle kinetic energy in the scene, cinematic parallax",
  },
  {
    title: "Intimate Close-Up",
    direction: "shallow depth-of-field macro detail shot highlighting textures, reflections, and subtle motion",
  },
  {
    title: "Atmospheric Transition",
    direction: "slow aerial drift transitioning across shifting light and color palette, seamless motion",
  },
  {
    title: "Rising Momentum",
    direction: "elevated dynamic camera crane rise revealing grand scale and dramatic contrast",
  },
  {
    title: "Midpoint Spectacle",
    direction: "panoramic 180-degree orbital shot capturing sweeping horizon and luminous highlights",
  },
  {
    title: "Serene Interlude",
    direction: "calm locked-off meditative composition with gentle ambient movement and soft rim light",
  },
  {
    title: "Golden Climax",
    direction: "high-contrast cinematic crescendo with rich volumetric glow and expressive motion",
  },
  {
    title: "Reflective Pullback",
    direction: "slow backward dolly pullback revealing the full landscape in harmonious stillness",
  },
  {
    title: "Twilight Progression",
    direction: "time-lapse inspired lighting shift with crisp silhouettes and glowing accents",
  },
  {
    title: "Closing Finale",
    direction: "graceful ascending drone fade-out shot with balanced symmetry and lingering cinema tone",
  },
];

export function planScenes({
  prompt,
  providerId,
  targetDurationSeconds,
  maxUniqueScenes = 12,
}) {
  const meta = PROVIDERS[providerId] || PROVIDERS.gemini_veo;
  const clipDuration = meta.maxClipDurationSeconds || 5;
  const safeTargetSeconds = Math.max(clipDuration, Number(targetDurationSeconds) || 600);

  // Total clip slots needed to cover targetDurationSeconds if played end-to-end
  const rawClipSlots = Math.max(1, Math.ceil(safeTargetSeconds / clipDuration));

  // Scale unique AI-generated scenes proportionally to duration (10m -> more scenes, 30m -> up to maxUniqueScenes)
  let desiredUniqueCount;
  if (maxUniqueScenes <= 0) {
    desiredUniqueCount = rawClipSlots;
  } else {
    const minutes = safeTargetSeconds / 60;
    const scaledByDuration =
      minutes >= 30
        ? maxUniqueScenes
        : minutes >= 20
          ? Math.max(4, Math.round(maxUniqueScenes * 0.85))
          : minutes >= 15
            ? Math.max(4, Math.round(maxUniqueScenes * 0.7))
            : minutes >= 10
              ? Math.max(3, Math.round(maxUniqueScenes * 0.55))
              : Math.min(rawClipSlots, maxUniqueScenes);
    desiredUniqueCount = Math.min(rawClipSlots, maxUniqueScenes, Math.max(1, scaledByDuration));
  }

  const scenes = [];
  for (let i = 0; i < desiredUniqueCount; i++) {
    const arc = CHAPTER_ARCS[i % CHAPTER_ARCS.length];
    const sceneNumber = i + 1;
    const scenePrompt =
      desiredUniqueCount === 1
        ? prompt
        : `${prompt}. Scene ${sceneNumber} of ${desiredUniqueCount} (${arc.title}): ${arc.direction}, consistent visual style and color grading.`;

    scenes.push({
      index: i,
      sceneNumber,
      title: arc.title,
      prompt: scenePrompt,
      clipDurationSeconds: clipDuration,
      status: "PENDING", // PENDING | QUEUED | PROCESSING | DOWNLOADED | FAILED
      upstreamJobId: null,
      upstreamPollUrl: null,
      upstreamResultUrl: null,
      upstreamVideoUrl: null,
      localFilePath: null,
      actualDurationSeconds: null,
      hasAudio: false,
      attempts: 0,
      errorMessage: null,
    });
  }

  return {
    clipDurationSeconds: clipDuration,
    targetDurationSeconds: safeTargetSeconds,
    scenes,
  };
}
