# AI Master Backend API

Dedicated backend orchestrator and FFmpeg multi-scene assembler for the **AI Master** Android video generator.
All third-party AI video provider API keys stay securely on this server via environment variables and are never shipped inside the Android APK.

## Long-Duration Multi-Scene Architecture (10, 15, 20, and 30 Minutes)

External AI video generation APIs impose per-clip duration limits (typically 5–10 seconds). To produce real **10-minute (600s)**, **15-minute (900s)**, **20-minute (1200s)**, and **30-minute (1800s)** MP4 videos reliably:

1. **Scene Planning (`scenePlanner.js`)**: Breaks the prompt into progressive cinematic chapters scaled to the selected target duration (`MAX_UNIQUE_SCENES`, default `12`, or `0` for full 1:1 scene-slot generation).
2. **Checkpointed Scene Generation (`jobManager.js`)**: Generates, polls, and downloads each scene clip individually with automatic retries and persistent progress saved to `data/jobs.json` and `data/scenes/<jobId>/`.
3. **FFmpeg Normalization & Audio Sync (`videoAssembler.js`)**: Normalizes each scene to uniform H.264 CFR (24fps, `yuv420p`, `setsar=1`) and `48kHz` stereo AAC (`aresample=async=1:first_pts=0`, synthesizing silent stereo audio if an upstream clip has no audio track).
4. **MP4 Assembly & Verification**: Concatenates normalized scenes to the exact requested duration (`600`, `900`, `1200`, or `1800` seconds) with `-movflags +faststart` and validates playability + audio streams via `ffprobe` before enabling downloads.

## Requirements

- **Node.js 20+**
- **FFmpeg & FFprobe** installed on `PATH` (included in `Dockerfile` via `apk add --no-cache ffmpeg`)

## Supported Video Generation Providers

| Provider ID | Service | Default Model | Required Env Variable |
|---|---|---|---|
| `gemini_veo` | Google Gemini API (Veo) | `veo-3.0-generate-001` | `GEMINI_API_KEY` |
| `replicate` | Replicate Predictions API | `wan-video/wan-2.1-t2v-480p` | `REPLICATE_API_TOKEN` |
| `fal` | fal.ai Queue API | `fal-ai/veo2` | `FAL_KEY` |
| `runway` | Runway API | `gen4_turbo` | `RUNWAYML_API_SECRET` |

## Setup & Run Locally

```bash
cd backend
cp .env.example .env
# Edit .env and add your API key (e.g. GEMINI_API_KEY=... or REPLICATE_API_TOKEN=...)
npm start
```

Verify configuration and connectivity:

```bash
curl http://localhost:8080/api/v1/health
```

Run automated tests:

```bash
npm test
```

## Connecting from the Android App

- **Android Emulator**: Use `http://10.0.2.2:8080` in the app's **API Config** tab (default).
- **Physical Device on LAN**: Use `http://<YOUR_COMPUTER_LAN_IP>:8080`.
- **Cloud Deployment (Cloud Run / Railway / Render)**: Deploy this `backend/` folder (`Dockerfile` includes `ffmpeg`) with your env vars set and enter the `https://...` URL in **API Config**.

## Endpoints

- `GET /api/v1/health` — Server status, active provider, supported durations (`[600, 900, 1200, 1800]`), and configuration diagnostics.
- `GET /api/v1/config/providers` — Lists supported providers, models, and whether their env key is present.
- `POST /api/v1/videos/generate` — Submits a text-to-video job (`600`, `900`, `1200`, or `1800` seconds) with idempotency (`clientRequestId`).
- `GET /api/v1/videos` — Lists persisted generation history.
- `GET /api/v1/videos/:jobId` — Returns real-time job & scene progress (`QUEUED`, `PROCESSING`, `ASSEMBLING`, `VERIFYING_FILE`, `PAUSED`, `SUCCEEDED`, `FAILED`, `EXPIRED`), verified download URL, and resume flags.
- `POST /api/v1/videos/:jobId/pause` — Pauses an active job while keeping completed scenes saved on disk.
- `POST /api/v1/videos/:jobId/resume` — Resumes a paused, failed, or expired job from the last completed scene.
- `POST /api/v1/videos/:jobId/retry` — Starts a fresh generation attempt for an existing prompt.
- `GET /api/v1/videos/:jobId/download` (and `HEAD`) — Verifies the assembled MP4 file on disk and streams it with HTTP `Range` (`206 Partial Content`) support for ExoPlayer seeking and resumable MP4 downloads.
