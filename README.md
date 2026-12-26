# ScamCallDet — Live Scam Call Detection

A live scam call detection application built as a derivative work of **SW Call Recorder** (2020, Android Java).

Instead of running heavy speech-to-text on the phone or waiting for call recordings to finish saving, the Android client **tees raw PCM audio before encoding/saving** and streams it over `wss://` to a **local server running `faster-whisper` (CTranslate2)** and a **pluggable custom scam detection model**. No OpenAI API or external transcription service is used.

## Architecture Overview

```text
Android Client (Java)
  AudioRecord (44.1 kHz, 16-bit PCM)
    ├─► [Optional] AAC / WAV local recording (existing path)
    └─► Non-blocking PcmRingBuffer ─► Resampler (16 kHz mono PCM) ─► WSS /v1/stream
                                                                          │
Local Backend Server (Python / FastAPI)                                   ▼
  In-memory per-call buffer ─► Silero VAD + sliding window ─► faster-whisper (local)
                                                                          │
  JSON score / alert events ◄─ AlertHysteresis ◄─ ScamDetector ◄─ TranscriptAggregator
```

- **Low latency & non-blocking:** `AudioRecord` never stalls on network I/O or inference.
- **Privacy-first:** Call audio is processed strictly in memory on your server and wiped on disconnect (zero disk retention by default).
- **No external ASR APIs:** `faster-whisper` runs locally on CPU or NVIDIA GPU via Docker or Python.

## Quickstart: Local Server

```bash
cp server/.env.example server/.env

# Run on CPU
docker compose -f server/docker-compose.yml --profile cpu up --build

# Or run on NVIDIA GPU
docker compose -f server/docker-compose.yml --profile gpu up --build
```

Run server unit tests without Docker:

```bash
python -m unittest discover -s server/tests -v
```

For full local setup, API schemas, configuration, and custom model integration, see **[server/README.md](server/README.md)**.

## Documentation

- **[AGENTS.md](AGENTS.md)** — integration plan, Android changes, and 2020 → modern Android maintenance checklist.
- **[server/README.md](server/README.md)** — server quickstart and documentation index:
  - [Architecture](server/docs/ARCHITECTURE.md)
  - [API & WebSocket Protocol](server/docs/API_PROTOCOL.md)
  - [Configuration Reference](server/docs/CONFIGURATION.md)
  - [Custom Scam Model Guide](server/docs/CUSTOM_MODEL.md)
  - [Deployment & Operations](server/docs/DEPLOYMENT.md)
  - [Security & Privacy](server/docs/SECURITY_PRIVACY.md)

## Status & Known Notes

- **Implemented:** Android `stream/` client (`PcmRingBuffer`, `Resampler`, `ScamEvent`, `AlertPolicy`, `ScamStreamClient`), non-blocking PCM tee in `RecordingThreadAac` / `RecordingThreadWav`, recorder bug fixes, `RecorderService` high-priority alert channel + `PendingIntent.FLAG_IMMUTABLE`, `AndroidManifest.xml` transport/foreground-service hardening, and the FastAPI + local `faster-whisper` Dockerized backend (`5/5` server unit tests passing).
- **Remaining:** Plug in your trained `ScamDetector` model in `server/pipeline.py`, add UI toggles + user consent disclosure in `preferences.xml`, and complete the Gradle 8 / AGP 8 / SDK 35+ / JDK 17 upgrade (removing deprecated `jcenter()` and Fabric dependencies).
- **Android call-audio limitation:** `CAPTURE_AUDIO_OUTPUT` is privileged; on Android 10+ unrooted devices, validate microphone/speakerphone capture paths on target hardware.
- **Consent & compliance:** Always obtain required user consent before recording or streaming call audio to a server.

## Attribution & License

This repository is based on modifications of **SW Call Recorder** (original copyright © 2019 Eugen Rădulescu, `<synapticwebb@gmail.com>`). See [LICENSE.md](LICENSE.md) for full derivative-work requirements, including free source availability, per-file attribution notices, written notification to the Licensor, and distinct product naming.

*(Legacy note: the upstream codebase uses the `gpcompliant` branch without `READ_CALL_LOG` / `PROCESS_OUTGOING_CALLS`, so phone numbers may be unavailable on Android 9+.)*
