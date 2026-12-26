# ScamCallDet — Live Scam Call Detection

A live scam call detection application built as a derivative work of **SW Call Recorder** (2020, Android Java).

Instead of running heavy speech-to-text on the phone or waiting for call recordings to finish saving, the Android client **tees raw PCM audio before encoding/saving** and streams it over `wss://` to a **local server running `faster-whisper` (CTranslate2)** and a **pluggable custom scam detection model**. No OpenAI API or external transcription service is used.

## Architecture Overview

```text
Android Client (Java)
  AudioRecord (44.1 kHz, 16-bit PCM)
    ├─► [Optional] AAC / WAV local recording (existing path)
    └─► Non-blocking PcmRingBuffer ─► Resampler (16 kHz mono PCM) ─► WebSocket (WS/WSS)
                                                                          │
Local Backend Server (Python / FastAPI — server/main.py)                  ▼
  ├─► WS /stt                ─► StreamingWhisperSession (server/whisper_stt.py)
  │                             In-memory 4 s window / 1 s overlap + Silero VAD
  │                             + faster-whisper (local CTranslate2)
  │                             ─► JSON { type: "transcript", text, full_text }
  ├─► GET /decoder_classifier ─► GPT-2 classifier (server/model.py + scam_detection.pth)
  │                             ─► { class: "scam" | "normal" }
  ├─► POST /agent_response   ─► ScamGuard agent (server/agent.py via Ollama gemma3:1b)
  │                             ─► structured risk analysis & safety guidance
  └─► GET /endcall           ─► clears per-call agent history
```

- **Low latency & non-blocking:** `AudioRecord` never stalls on network I/O or inference.
- **Privacy-first:** Call audio is processed strictly in memory on your server and wiped on disconnect (zero disk retention by default).
- **No external ASR or LLM APIs:** `faster-whisper` runs locally on CPU or NVIDIA GPU, the GPT-2 classifier loads `scam_detection.pth` locally, and the ScamGuard agent runs locally via Ollama (`gemma3:1b`).

## Quickstart: Local Server

Start the FastAPI server from `server/` (because `server/main.py` uses sibling imports and `server/model.py` loads `scam_detection.pth` relative to the working directory):

```bash
cd server
pip install -r requirements.txt
# Additional packages required by model.py and agent.py (not yet pinned in requirements.txt):
# pip install torch transformers pandas ollama
# Ensure Ollama is running with `ollama pull gemma3:1b`

uvicorn main:app --host 0.0.0.0 --port 8000
```

Run server unit tests:

```bash
python -m unittest discover -s server/tests -v
```

> **Note:** `server/docker-compose.yml` and `server/Dockerfile*` target the earlier `server.main:app` `/v1/stream` layout (`config.py`, `asr.py`, `pipeline.py`). See [server/docs/DEPLOYMENT.md](server/docs/DEPLOYMENT.md) before using Docker Compose.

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

- **Implemented:**
  - Android `stream/` client (`PcmRingBuffer`, `Resampler`, `ScamEvent`, `AlertPolicy`, `ScamStreamClient`), non-blocking PCM tee in `RecordingThreadAac` / `RecordingThreadWav`, recorder bug fixes, `RecorderService` high-priority alert channel + `PendingIntent.FLAG_IMMUTABLE`, and `AndroidManifest.xml` transport/foreground-service hardening.
  - FastAPI backend (`server/main.py`) with local `faster-whisper` live streaming on `WS /stt` (`server/whisper_stt.py`), GPT-2 scam classification on `GET /decoder_classifier` (`server/model.py` + `server/scam_detection.pth`), and the Ollama `gemma3:1b` ScamGuard investigation agent on `POST /agent_response` (`server/agent.py`).
  - Reference/unwired streaming pipeline modules (`server/config.py`, `server/asr.py`, `server/pipeline.py`) and unit tests in `server/tests/` (`test_whisper_stt.py`, `test_pipeline.py`).
- **Remaining:** Align the Android `ScamStreamClient` endpoint (`WSS /v1/stream`) with `WS /stt` (or merge `/stt`, `/decoder_classifier`, and `/agent_response` into a single hardened streaming route with auth and limits), implement `GET /tts`, pin `torch`/`transformers`/`pandas`/`ollama` in `server/requirements.txt`, update Dockerfiles for the current `server/` entry point, add UI toggles + user consent disclosure in `preferences.xml`, and complete the Gradle 8 / AGP 8 / SDK 35+ / JDK 17 upgrade.
- **Android call-audio limitation:** `CAPTURE_AUDIO_OUTPUT` is privileged; on Android 10+ unrooted devices, validate microphone/speakerphone capture paths on target hardware.
- **Consent & compliance:** Always obtain required user consent before recording or streaming call audio to a server.

## Attribution & License

This repository is based on modifications of **SW Call Recorder** (original copyright © 2019 Eugen Rădulescu, `<synapticwebb@gmail.com>`). See [LICENSE.md](LICENSE.md) for full derivative-work requirements, including free source availability, per-file attribution notices, written notification to the Licensor, and distinct product naming.

*(Legacy note: the upstream codebase uses the `gpcompliant` branch without `READ_CALL_LOG` / `PROCESS_OUTGOING_CALLS`, so phone numbers may be unavailable on Android 9+.)*
