# API & WebSocket Protocol

## HTTP Endpoints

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
