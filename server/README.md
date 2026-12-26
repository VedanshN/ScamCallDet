# ScamCallDet Live Server (`faster-whisper` + Custom Scam Model)

In-memory FastAPI WebSocket backend for live call audio transcription (via `faster-whisper` / CTranslate2) and real-time scam detection.

## Quickstart (local development)

```bash
pip install -r server/requirements.txt

export SCAM_API_TOKEN="replace-with-short-lived-token"
export WHISPER_MODEL="base.en"
export WHISPER_DEVICE="auto"       # "cuda", "cpu", or "auto"
export WHISPER_COMPUTE_TYPE="int8" # "float16" or "int8_float16" on GPU

uvicorn server.main:app --host 0.0.0.0 --port 8000
```

## Quickstart (Docker Compose)

Copy the env template first:

```bash
cp server/.env.example server/.env
```

- **CPU:** `docker compose -f server/docker-compose.yml --profile cpu up --build`
- **NVIDIA GPU:** `docker compose -f server/docker-compose.yml --profile gpu up --build`

Model weights are cached locally in the `whisper-models` Docker volume (`/models`).

Verify liveness and run unit tests:

```bash
curl http://localhost:8000/healthz
python -m unittest discover -s server/tests -v
```

> **Production note:** Always run behind a TLS-terminating reverse proxy so the Android client connects over `wss://`.

## Documentation Index

- **[Architecture](docs/ARCHITECTURE.md)** — data flow, in-memory session lifecycle, sliding window + Silero VAD, and concurrency notes.
- **[API & WebSocket Protocol](docs/API_PROTOCOL.md)** — exact HTTP and `WSS /v1/stream` message schemas, frame formats, close codes, and examples.
- **[Configuration Reference](docs/CONFIGURATION.md)** — all environment variables from `config.py`, defaults, and GPU/CPU tuning guidance.
- **[Custom Scam Model Guide](docs/CUSTOM_MODEL.md)** — how to implement `ScamDetector`, wire it into `create_app(...)`, version models, and test inference.
- **[Deployment & Operations](docs/DEPLOYMENT.md)** — Docker setup, nginx/Caddy WSS proxy config, scaling, and monitoring.
- **[Security & Privacy](docs/SECURITY_PRIVACY.md)** — auth, TLS, zero-disk-retention design, input limits, PII handling, and consent compliance.
