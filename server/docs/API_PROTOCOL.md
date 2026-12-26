# API & WebSocket Protocol

> **Active vs. reference spec:** The endpoints in **Active Endpoints (`server/main.py`)** reflect what the server currently runs. The `WSS /v1/stream`, `/healthz`, and `/metrics` spec at the bottom is the earlier reference protocol targeted by the Android `ScamStreamClient` and is **not** currently wired into `server/main.py`.

---

## Active Endpoints (`server/main.py`)

### `GET /`
Simple liveness endpoint.

**Response `200 OK`:**
```json
{
  "message": "this is home page"
}
```

### `WS /stt` (Live `faster-whisper` Transcription)
Streams 16 kHz mono signed 16-bit little-endian PCM (`pcm_s16le`) through `StreamingWhisperSession` (`server/whisper_stt.py`: 4.0 s window, 1.0 s overlap, Silero VAD, word-overlap deduplication).

#### Client → Server Messages
- **Session Start (optional JSON text frame):**
  ```json
  { "type": "start", "call_id": "550e8400-e29b-41d4-a716-446655440000" }
  ```
- **Audio Data (binary frame):** raw 16 kHz mono `pcm_s16le` bytes. Trailing odd bytes are trimmed safely before decoding.
- **Session End (JSON text frame):**
  ```json
  { "type": "end" }
  ```
  Flushes any remaining buffered PCM, sends a final transcript event if non-empty, and closes the loop.

#### Server → Client Messages
Emitted as JSON text frames whenever a window (or final flush) yields new non-overlapping words:
```json
{
  "type": "transcript",
  "call_id": "550e8400-e29b-41d4-a716-446655440000",
  "text": "please read me the one time code",
  "full_text": "hello sir please read me the one time code"
}
```

| Field | Type | Description |
| --- | --- | --- |
| `type` | `"transcript"` | Event type. |
| `call_id` | `string` | Call ID from `start` message, or `"unknown"` if omitted. |
| `text` | `string` | Deduplicated transcript **delta** from the latest window. |
| `full_text` | `string` | Rolling transcript (capped at `4000` characters). |

> Buffered PCM audio is cleared from memory in the `finally` block on close or abrupt disconnect. Auth (`SCAM_API_TOKEN`), `MAX_FRAME_BYTES`, and `MAX_CALL_SECONDS` are not yet enforced on `/stt`.

### `GET /decoder_classifier`
Classifies text using the local GPT-2 sequence classifier (`server/model.py` + `scam_detection.pth`).

- **Query param:** `text` (`string`)
- **Response `200 OK`:**
  ```json
  { "class": "scam" }
  ```
  or
  ```json
  { "class": "normal" }
  ```

### `POST /agent_response`
Appends `text` to the in-memory conversation history for `call_id`, calls the local ScamGuard agent (`server/agent.py` via Ollama `gemma3:1b`), appends the generated response to the history, and returns it.

- **Query params:** `text` (`string`), `call_id` (`int`)
- **Response `200 OK`:**
  ```json
  { "response": "## CALL ANALYSIS\n..." }
  ```

### `GET /endcall`
Clears the stored in-memory agent conversation history for `call_id`.

- **Query param:** `call_id`
- **Response `200 OK`:**
  ```json
  { "status": "ok" }
  ```

### `GET /tts` *(unimplemented stub)*
Currently contains `pass` and references an undefined `audio` variable. Do not call in production until implemented.

---

## Reference Protocol (Unwired / Target for `ScamStreamClient`)

The following endpoints belong to the earlier `pipeline.py` / `config.py` / `asr.py` scaffold and are kept as the target protocol spec for reunifying the Android `ScamStreamClient` with the backend.

### `GET /healthz`
Returns basic liveness and loaded model metadata.

**Response `200 OK`:**
```json
{
  "status": "ok",
  "whisper_model": "base.en",
  "model_version": "baseline-0.1.0",
  "asr_loaded": false
}
```
`asr_loaded` is `false` until the first audio window triggers lazy model loading.

### `GET /metrics`
Returns in-process counters.

**Response `200 OK`:**
```json
{
  "active_calls": 1,
  "total_calls": 42,
  "total_windows": 518,
  "total_alerts": 3
}
```

> Note: Metrics are currently process-local in memory. For multi-worker deployments, expose Prometheus counters or aggregate externally.

---

## WebSocket Endpoint: `WSS /v1/stream`

### Authentication
When `SCAM_API_TOKEN` is non-empty on the server, the client must include:
```http
Authorization: Bearer <token>
```
Missing or mismatched tokens are closed immediately with WebSocket code **`1008` (`Unauthorized`)**.

### Client → Server Messages

#### 1. Session Start (JSON text frame)
Sent once after connection open.
```json
{
  "type": "start",
  "call_id": "550e8400-e29b-41d4-a716-446655440000",
  "sample_rate": 16000,
  "encoding": "pcm_s16le",
  "channels": 1,
  "direction": "incoming"
}
```

#### 2. Audio Data (Binary frame)
- Format: **16 kHz, mono, signed 16-bit little-endian PCM (`pcm_s16le`)**.
- Recommended frame size: **100–250 ms** (3,200–8,000 bytes per frame).
- Hard limit: `MAX_FRAME_BYTES` (default `65536` bytes). Exceeding this closes the socket with code **`1009` (`Frame too large`)**.

#### 3. Session End (JSON text frame)
Sent when the call ends. Flushes any remaining buffered PCM and closes cleanly.
```json
{
  "type": "end",
  "call_id": "550e8400-e29b-41d4-a716-446655440000"
}
```

### Server → Client Messages

Emitted as JSON text frames whenever a processed window produces new transcript text.

#### Score / Alert Event
```json
{
  "type": "score",
  "call_id": "550e8400-e29b-41d4-a716-446655440000",
  "risk_score": 0.75,
  "label": "high_risk",
  "indicators": ["gift_card", "otp_request"],
  "text": "please read me the one time code",
  "model_version": "baseline-0.1.0",
  "ts_ms": 1735212000000
}
```

| Field | Type | Description |
| --- | --- | --- |
| `type` | `"score" \| "alert"` | `"alert"` when `AlertHysteresis` streak is satisfied; otherwise `"score"`. |
| `call_id` | `string` | Session ID supplied in the `start` message. |
| `risk_score` | `float` | Normalized score in `[0.0, 1.0]`. |
| `label` | `string` | Model classification label (e.g., `"benign"`, `"suspicious"`, `"high_risk"`). |
| `indicators` | `string[]` | Matched risk tags or model feature attributions. |
| `text` | `string` | Deduplicated transcript **delta** from the latest window. |
| `model_version` | `string` | Active scam detector version string. |
| `ts_ms` | `integer` | Server Unix timestamp in milliseconds. |

### WebSocket Close Codes

| Code | Reason | Cause |
| --- | --- | --- |
| `1000` | `Call ended` / `Max call duration reached` | Normal closure or session hit `MAX_CALL_SECONDS`. |
| `1008` | `Unauthorized` | Missing or invalid bearer token when `SCAM_API_TOKEN` is configured. |
| `1009` | `Frame too large` | Single binary frame exceeded `MAX_FRAME_BYTES`. |
