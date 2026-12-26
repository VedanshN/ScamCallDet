# ScamCallDet Live Server (`faster-whisper` + GPT-2 Classifier + ScamGuard Agent)

Local FastAPI backend combining:
- **`WS /stt`** — live in-memory `faster-whisper` (CTranslate2) speech-to-text streaming (`whisper_stt.py`)
- **`GET /decoder_classifier`** — local GPT-2 scam classifier (`model.py` + `scam_detection.pth`)
- **`POST /agent_response`** — local ScamGuard fraud-investigation assistant powered by Ollama `gemma3:1b` (`agent.py`)
- **`GET /endcall`** — clears per-call agent conversation history
- **`GET /tts`** — unimplemented stub

## Quickstart (local development)

Run from inside `server/` so sibling imports and `scam_detection.pth` resolve cleanly:

```bash
cd server
pip install -r requirements.txt
# Also required by model.py and agent.py (not yet pinned in requirements.txt):
pip install torch transformers pandas ollama
ollama pull gemma3:1b

export WHISPER_MODEL="base.en"
export WHISPER_DEVICE="auto"       # "cuda", "cpu", or "auto"
export WHISPER_COMPUTE_TYPE="int8" # "float16" or "int8_float16" on GPU
export WHISPER_LANGUAGE="en"
export WHISPER_BEAM_SIZE="1"

uvicorn main:app --host 0.0.0.0 --port 8000
```

Verify liveness and run unit tests (from the repo root):

```bash
curl http://localhost:8000/
python -m unittest discover -s server/tests -v
```

## Module Layout

| File | Role |
| --- | --- |
| `main.py` | Active FastAPI app exposing `/`, `/stt`, `/decoder_classifier`, `/agent_response`, `/endcall`, and stub `/tts`. |
| `whisper_stt.py` | Lazy thread-safe `faster-whisper` model loader, `transcribe_pcm16(...)`, word-overlap deduplication, and `StreamingWhisperSession` (4 s window, 1 s overlap, Silero VAD). |
| `model.py` | Loads `GPT2Tokenizer` (`gpt2-medium`), `GPT2ForSequenceClassification` (`openai-community/gpt2`), and local `scam_detection.pth` weights. |
| `agent.py` | ScamGuard system prompt and `agent_response(text)` using Ollama (`gemma3:1b`). |
| `config.py`, `asr.py`, `pipeline.py` | Reference/unwired streaming pipeline modules (`ServerConfig`, `FasterWhisperEngine`, `TranscriptAggregator`, `ScamDetector`, `AlertHysteresis`). |

> **Docker note:** `docker-compose.yml` and `Dockerfile*` were written for the earlier `server.main:app` `/v1/stream` layout (`config.py`, `asr.py`, `pipeline.py`) and have not yet been updated for `model.py` / `agent.py` dependencies or running `main:app` from `server/`.
> **Production note:** Always run behind a TLS-terminating reverse proxy so the Android client connects over `wss://`.

## Documentation Index

- **[Architecture](docs/ARCHITECTURE.md)** — active backend flow, `StreamingWhisperSession`, GPT-2 classifier, ScamGuard agent, and reference pipeline modules.
- **[API & WebSocket Protocol](docs/API_PROTOCOL.md)** — active HTTP/`WS /stt` endpoints plus the reference `WSS /v1/stream` protocol spec.
- **[Configuration Reference](docs/CONFIGURATION.md)** — `WHISPER_*` environment variables used by `whisper_stt.py`, `ServerConfig` reference variables, and model prerequisites.
- **[Custom Scam Model Guide](docs/CUSTOM_MODEL.md)** — integrated `model.py` + `agent.py` overview and the `ScamDetector` ABC guide for `pipeline.py`.
- **[Deployment & Operations](docs/DEPLOYMENT.md)** — Docker setup, nginx/Caddy WSS proxy config, scaling, and monitoring.
- **[Security & Privacy](docs/SECURITY_PRIVACY.md)** — auth, TLS, zero-disk-retention design, input limits, PII handling, and consent compliance.
