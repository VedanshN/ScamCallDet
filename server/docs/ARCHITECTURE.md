# Server Architecture

The backend (`server/main.py`) is a local Python/FastAPI service that combines live in-memory `faster-whisper` transcription, a local GPT-2 scam classifier, and an Ollama-hosted ScamGuard investigation agent.

## Active Architecture (`server/main.py`)

```mermaid
flowchart LR
    A["Client"] -->|"WS /stt<br/>16 kHz mono pcm_s16le"| B["FastAPI (server/main.py)"]
    B --> C["StreamingWhisperSession<br/>(server/whisper_stt.py)"]
    C -->|"4 s window / 1 s overlap<br/>Silero VAD + faster-whisper"| D["Word-overlap dedup<br/>(in-memory rolling text)"]
    D -->|"JSON transcript delta"| A
    A -->|"GET /decoder_classifier?text=..."| B
    B --> E["GPT-2 Classifier<br/>(server/model.py + scam_detection.pth)"]
    A -->|"POST /agent_response?text=...&call_id=..."| B
    B --> F["ScamGuard Agent<br/>(server/agent.py via Ollama gemma3:1b)"]
    A -->|"GET /endcall?call_id=..."| B
```

## Module Responsibilities

### Active modules (wired into `server/main.py`)
| File | Responsibility |
| --- | --- |
| `server/main.py` | FastAPI app exposing `GET /`, `WS /stt`, `GET /decoder_classifier`, `POST /agent_response`, `GET /endcall`, and stub `GET /tts`. Keeps per-call agent conversation history in an in-memory `agent_responses` dict. |
| `server/whisper_stt.py` | Thread-safe lazy loader for a single shared `faster-whisper` `WhisperModel`, `transcribe_pcm16(...)` (odd-byte PCM alignment, Silero VAD, `condition_on_previous_text=False`), `_deduplicate_overlap(...)`, and `StreamingWhisperSession` (4.0 s window, 1.0 s overlap, 4000-char rolling cap). |
| `server/model.py` | Loads `GPT2Tokenizer` (`gpt2-medium`), `GPT2ForSequenceClassification` (`openai-community/gpt2`, `num_labels=2`), and `scam_detection.pth` at import time; exposes `tokenization(text)` and `classification(enc)`. |
| `server/agent.py` | Defines the ScamGuard fraud-investigator system prompt and `agent_response(text)` backed by local Ollama (`gemma3:1b`). |

### Reference / unwired pipeline modules
These modules remain in `server/` with unit tests (`server/tests/test_pipeline.py`) from the initial streaming scaffold, but are **not** currently imported by `server/main.py`:

| File | Responsibility |
| --- | --- |
| `server/config.py` | Immutable `ServerConfig` dataclass loaded from environment variables. |
| `server/asr.py` | `FasterWhisperEngine` wrapper around `faster-whisper`. |
| `server/pipeline.py` | `TranscriptAggregator`, `ScamDetector` ABC, `KeywordBaselineDetector` placeholder, and `AlertHysteresis`. |

## `/stt` WebSocket Session Lifecycle

1. **Connect**: Server accepts the WebSocket and creates a fresh `StreamingWhisperSession(sample_rate=16000, window_seconds=4.0, overlap_seconds=1.0)`.
2. **Start (optional)**: Client sends `{ "type": "start", "call_id": "..." }`. Server records `call_id` (defaults to `"unknown"`).
3. **Streaming**: Client sends binary `pcm_s16le` frames (16 kHz, mono, 16-bit signed little-endian). `session.push_pcm(...)` runs inside `asyncio.to_thread(...)` so the FastAPI event loop stays responsive. Whenever buffered audio reaches `window_bytes`, a window is decoded and the buffer advances by `step_bytes = window_bytes - overlap_bytes`.
4. **Emit**: For each non-empty deduplicated delta, the server sends `{ "type": "transcript", "call_id": ..., "text": delta, "full_text": session.full_text }`.
5. **End / Disconnect**: On `{ "type": "end" }`, `session.flush()` transcribes any remaining buffered PCM and emits a final delta if non-empty. In the `finally` block (including abrupt disconnects), `session.clear()` wipes buffered audio from memory.

## Why Sliding Window + Overlap?

- `faster-whisper` operates on audio segments rather than single samples.
- A **4.0 s window with 1.0 s overlap** (`step = 3.0 s`) balances end-to-end latency against word accuracy at chunk boundaries.
- `_deduplicate_overlap(...)` strips duplicated boundary words (up to 20 words, case/punctuation-insensitive) between consecutive windows.
- `condition_on_previous_text=False` prevents Whisper repetition loops across noisy call audio.
