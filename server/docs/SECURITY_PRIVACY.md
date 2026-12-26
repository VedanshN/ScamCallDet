# Security, Privacy & Compliance

Call audio is highly sensitive data. Treat every layer of the server pipeline as privacy-critical.

> **Implementation status:** The active `server/main.py` keeps streamed `/stt` audio strictly in memory and wipes it on disconnect (`session.clear()`). However, bearer token auth (`SCAM_API_TOKEN`), `MAX_FRAME_BYTES`, `MAX_CALL_SECONDS`, and eviction of `agent_responses` on abrupt disconnect are **not** yet wired into `server/main.py` — enforce TLS, auth, and rate limiting at your reverse proxy before exposing the server beyond localhost.

## Transport & Authentication
- **TLS 1.2+ only**: Never expose `ws://` publicly. Android sets `android:usesCleartextTraffic="false"`.
- **Mandatory auth token**: Always set `SCAM_API_TOKEN` in staging/production (empty disables auth). Prefer **short-lived, per-user or per-session JWTs** issued by your auth backend rather than a single static token embedded in the APK.
- **Key rotation**: Support rotating signing keys/tokens without downtime, and never commit tokens or `.env` files to git.

## Data Handling (Zero Disk Retention)
- Audio frames live **only in a per-connection Python `bytearray`** in `server/main.py` and are wiped immediately in the `finally` block on call end or abrupt disconnect.
- **Do not log raw audio or full call transcripts** in production logs. If debug logging is needed for model evaluation, gate it behind explicit user opt-in and strip/redact PII (phone numbers, OTPs, card numbers, SSNs, names).
- Do not write temp WAV/PCM files to disk or container volumes.

## Abuse & Resource Protection
- **Frame size cap**: `MAX_FRAME_BYTES` (default `65536`) rejects oversized binary frames with code `1009`.
- **Call duration cap**: `MAX_CALL_SECONDS` (default `3600`) terminates runaway sessions with code `1000`.
- **Rate limiting**: Apply connection rate limits per IP/user at your API gateway or reverse proxy.
- **Restrict `/metrics`**: Expose `/metrics` only on internal/private networks or behind admin authentication.

## Legal & User Consent
- Many jurisdictions enforce **two-party (all-party) consent** laws for recording or analyzing phone calls.
- Ensure the Android app presents an **explicit opt-in disclosure** explaining that call audio is streamed to a remote server for live scam detection before enabling `live_scam_detection`.
- Publish a clear privacy policy detailing: what data is transmitted, ephemeral in-memory processing, any retained metadata (e.g., risk score / model version), and user deletion rights.
