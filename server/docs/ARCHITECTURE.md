# Server Architecture

The backend is a single-service, low-latency Python/FastAPI app designed to process live call audio streams **entirely in memory** with zero disk retention by default.

## End-to-End Pipeline

```mermaid
flowchart LR
    A["Android Client<br/>(ScamStreamClient)"] -->|"WSS /v1/stream<br/>16 kHz mono pcm_s16le"| B["FastAPI WebSocket<br/>(server/main.py)"]
    B --> C["In-Memory Session<br/>bytearray Buffer"]
    C -->|"Sliding window<br/>(window_s, overlap_s)"| D["FasterWhisperEngine<br/>(CTranslate2 + Silero VAD)"]
    D -->|"Chunk text"| E["TranscriptAggregator<br/>(overlap dedup + rolling cap)"]
    E -->|"New delta text?"| F["ScamDetector<br/>(custom model / baseline)"]
    F -->|"risk_score, label, indicators"| G["AlertHysteresis<br/>(consecutive streak check)"]
    G -->|"JSON score / alert"| A
```

## Module Responsibilities

| File | Responsibility |
| --- | --- |
| `server/main.py` | FastAPI app factory `create_app(...)`, HTTP endpoints (`/healthz`, `/metrics`), WebSocket session loop (`/v1/stream`), bearer token validation, frame/duration enforcement, and buffer cleanup. |
| `server/config.py` | Immutable `ServerConfig` dataclass loaded from environment variables. |
| `server/asr.py` | `FasterWhisperEngine` lazily loads one shared `WhisperModel` instance per worker process and transcribes 16-bit LE mono PCM chunks with `vad_filter=True`. |
| `server/pipeline.py` | `TranscriptAggregator` (tail-to-head word overlap deduplication), `ScamDetector` ABC + `KeywordBaselineDetector` placeholder, and `AlertHysteresis`. |

## Session Lifecycle

1. **Handshake & Auth**: If `SCAM_API_TOKEN` is set, the server verifies `Authorization: Bearer <token>` before accepting the WebSocket; otherwise it closes with code `1008`.
2. **Start**: Client sends `{ "type": "start", "call_id": "...", ... }`. Server records `call_id` and initializes a fresh `TranscriptAggregator`, `AlertHysteresis`, and empty in-memory `bytearray`.
3. **Streaming**: Client sends binary `pcm_s16le` frames (16 kHz, mono, 16-bit signed little-endian). Each frame is checked against `MAX_FRAME_BYTES`. Whenever buffered audio reaches `window_size`, a window is sliced and the buffer advances by `step_size = window_size - overlap_size`.
4. **Inference (off event loop)**: Both `asr.transcribe_pcm16(...)` and `scam_detector.predict(...)` run inside `asyncio.to_thread(...)` so the FastAPI event loop stays responsive to WebSocket pings and other calls.
5. **Emit**: If `TranscriptAggregator.append(...)` returns a non-empty delta, the detector scores the rolling transcript and sends either `"type": "score"` or `"type": "alert"` JSON back to the client.
6. **End / Disconnect**: On `{ "type": "end" }`, any remaining buffered PCM is flushed through `process_chunk(...)`. In the `finally` block (including abrupt disconnects), `pcm_buffer.clear()` wipes the audio immediately and decrements `active_calls`.

## Why Sliding Window + Overlap?

- `faster-whisper` operates on audio segments rather than single samples.
- A **4.0 s window with 1.0 s overlap** (`step = 3.0 s`) balances end-to-end alert latency (~3–4 s) against word accuracy at chunk boundaries.
- `TranscriptAggregator` strips duplicated boundary words between consecutive chunks before scoring.
- `condition_on_previous_text=False` prevents Whisper repetition loops across noisy call audio.
