"""FastAPI WebSocket backend for live faster-whisper transcription + scam detection."""

from __future__ import annotations

import asyncio
import json
import logging
import time
from typing import Dict

from fastapi import FastAPI, WebSocket, WebSocketDisconnect

from .asr import FasterWhisperEngine, pcm_window_bytes
from .config import ServerConfig
from .pipeline import AlertHysteresis, KeywordBaselineDetector, ScamDetector, TranscriptAggregator

logger = logging.getLogger(__name__)


def create_app(
    config: ServerConfig | None = None,
    asr_engine: FasterWhisperEngine | None = None,
    detector: ScamDetector | None = None,
) -> FastAPI:
    cfg = config or ServerConfig()
    asr = asr_engine or FasterWhisperEngine(cfg)
    scam_detector = detector or KeywordBaselineDetector(model_version=cfg.model_version)

    app = FastAPI(title="ScamCallDet Live Backend", version="0.1.0")
    metrics: Dict[str, float] = {
        "active_calls": 0,
        "total_calls": 0,
        "total_windows": 0,
        "total_alerts": 0,
    }

    @app.get("/healthz")
    async def healthz():
        return {
            "status": "ok",
            "whisper_model": cfg.whisper_model,
            "model_version": cfg.model_version,
            "asr_loaded": asr.is_loaded,
        }

    @app.get("/metrics")
    async def get_metrics():
        return metrics

    @app.websocket("/v1/stream")
    async def stream_audio(ws: WebSocket):
        # Optional bearer token check (always enable in production).
        if cfg.auth_token:
            auth_header = ws.headers.get("authorization", "")
            if auth_header != f"Bearer {cfg.auth_token}":
                await ws.close(code=1008, reason="Unauthorized")
                return

        await ws.accept()
        metrics["active_calls"] += 1
        metrics["total_calls"] += 1

        call_id = "unknown"
        aggregator = TranscriptAggregator(max_chars=cfg.max_rolling_chars)
        hysteresis = AlertHysteresis(
            threshold=cfg.alert_threshold,
            required_windows=cfg.alert_consecutive_windows,
        )
        pcm_buffer = bytearray()
        window_size = pcm_window_bytes(cfg.sample_rate, cfg.window_seconds)
        overlap_size = pcm_window_bytes(cfg.sample_rate, cfg.overlap_seconds)
        step_size = max(2, window_size - overlap_size)
        started_at = time.monotonic()

        async def process_chunk(raw_pcm: bytes) -> None:
            metrics["total_windows"] += 1
            text = await asyncio.to_thread(asr.transcribe_pcm16, raw_pcm, cfg.sample_rate)
            delta = aggregator.append(text)
            if not delta:
                return

            result = await asyncio.to_thread(scam_detector.predict, aggregator.text)
            event_type = "alert" if hysteresis.should_alert(result.risk_score) else "score"
            if event_type == "alert":
                metrics["total_alerts"] += 1

            payload = {
                "type": event_type,
                "call_id": call_id,
                "risk_score": result.risk_score,
                "label": result.label,
                "indicators": result.indicators,
                "text": delta,
                "model_version": result.model_version,
                "ts_ms": int(time.time() * 1000),
            }
            await ws.send_text(json.dumps(payload))

        try:
            while True:
                if time.monotonic() - started_at > cfg.max_call_seconds:
                    await ws.close(code=1000, reason="Max call duration reached")
                    break

                message = await ws.receive()
                if message.get("type") == "websocket.disconnect":
                    break

                if "text" in message and message["text"] is not None:
                    try:
                        data = json.loads(message["text"])
                    except json.JSONDecodeError:
                        continue
                    msg_type = data.get("type")
                    if msg_type == "start":
                        call_id = str(data.get("call_id", "unknown"))
                    elif msg_type == "end":
                        if pcm_buffer:
                            await process_chunk(bytes(pcm_buffer))
                            pcm_buffer.clear()
                        break

                elif "bytes" in message and message["bytes"] is not None:
                    frame = message["bytes"]
                    if len(frame) > cfg.max_frame_bytes:
                        await ws.close(code=1009, reason="Frame too large")
                        break
                    pcm_buffer.extend(frame)
                    while len(pcm_buffer) >= window_size:
                        chunk = bytes(pcm_buffer[:window_size])
                        del pcm_buffer[:step_size]
                        await process_chunk(chunk)

        except WebSocketDisconnect:
            pass
        finally:
            # Wipe in-memory audio immediately on disconnect (zero disk retention).
            pcm_buffer.clear()
            metrics["active_calls"] = max(0, metrics["active_calls"] - 1)

    return app


app = create_app()
