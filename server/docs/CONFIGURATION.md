# Configuration Reference

All settings are loaded from environment variables by `ServerConfig` in `server/config.py`.

| Variable | Default | Description |
| --- | --- | --- |
| `WHISPER_MODEL` | `base.en` | `faster-whisper` model name or local path (e.g., `tiny.en`, `base.en`, `small`, `distil-large-v3`, `large-v3-turbo`). |
| `WHISPER_DEVICE` | `auto` | Execution device: `cuda`, `cpu`, or `auto`. |
| `WHISPER_COMPUTE_TYPE` | `int8` | CTranslate2 quantization: `int8` (CPU/low VRAM), `int8_float16` (balanced GPU), `float16` (GPU accuracy/speed). |
| `WHISPER_LANGUAGE` | `en` | ISO language code passed to `faster-whisper`. Set empty (`""`) for auto-detection. |
| `WINDOW_SECONDS` | `4.0` | Sliding-window audio duration sent to `faster-whisper` per inference pass. |
| `OVERLAP_SECONDS` | `1.0` | Audio overlap retained between consecutive windows (must be `< WINDOW_SECONDS`). |
| `MAX_ROLLING_CHARS` | `2000` | Maximum rolling transcript length kept per call and passed to `ScamDetector`. |
| `ALERT_THRESHOLD` | `0.70` | Minimum `risk_score` to count toward the alert hysteresis streak. |
| `ALERT_CONSECUTIVE_WINDOWS` | `2` | Consecutive high-risk windows required before emitting `"type": "alert"`. |
| `MAX_CALL_SECONDS` | `3600` | Hard maximum duration per WebSocket call session before server closes with code `1000`. |
| `MAX_FRAME_BYTES` | `65536` | Hard maximum size of a single incoming binary audio frame. |
| `SCAM_API_TOKEN` | `""` | Bearer token required for `WSS /v1/stream`. Empty disables auth (dev only). |
| `SCAM_MODEL_VERSION` | `baseline-0.1.0` | Version tag returned in `/healthz` and WebSocket events. |

## Tuning Recommendations

### GPU Production (NVIDIA T4 / L4 / A10G)
```bash
export WHISPER_MODEL="distil-large-v3" # or "small.en" for higher concurrency
export WHISPER_DEVICE="cuda"
export WHISPER_COMPUTE_TYPE="float16"  # or "int8_float16"
export WINDOW_SECONDS="4.0"
export OVERLAP_SECONDS="1.0"
```

### CPU-Only Staging / Low-Volume
```bash
export WHISPER_MODEL="tiny.en"         # or "base.en"
export WHISPER_DEVICE="cpu"
export WHISPER_COMPUTE_TYPE="int8"
export WINDOW_SECONDS="5.0"
export OVERLAP_SECONDS="1.0"
```

## Latency vs. False-Positive Trade-offs
- **Lower `WINDOW_SECONDS` (2.5–3.0 s)**: faster alerts, but more partial words and higher ASR overhead per minute of call.
- **Higher `ALERT_CONSECUTIVE_WINDOWS` (2–3)**: fewer false alarms, at the cost of 1–2 extra window steps before triggering a notification.
- **Keep `OVERLAP_SECONDS` at ~0.75–1.0 s**: enough context to avoid splitting words cleanly across chunks without excessive duplicate decoding.
