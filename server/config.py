"""Environment-driven configuration for the live scam detection backend."""

from __future__ import annotations

import os
from dataclasses import dataclass


@dataclass(frozen=True)
class ServerConfig:
    whisper_model: str = os.getenv("WHISPER_MODEL", "base.en")
    whisper_device: str = os.getenv("WHISPER_DEVICE", "auto")
    whisper_compute_type: str = os.getenv("WHISPER_COMPUTE_TYPE", "int8")
    whisper_language: str = os.getenv("WHISPER_LANGUAGE", "en")

    sample_rate: int = 16000
    window_seconds: float = float(os.getenv("WINDOW_SECONDS", "4.0"))
    overlap_seconds: float = float(os.getenv("OVERLAP_SECONDS", "1.0"))
    max_rolling_chars: int = int(os.getenv("MAX_ROLLING_CHARS", "2000"))

    alert_threshold: float = float(os.getenv("ALERT_THRESHOLD", "0.70"))
    alert_consecutive_windows: int = int(os.getenv("ALERT_CONSECUTIVE_WINDOWS", "2"))
    max_call_seconds: int = int(os.getenv("MAX_CALL_SECONDS", "3600"))
    max_frame_bytes: int = int(os.getenv("MAX_FRAME_BYTES", "65536"))

    auth_token: str = os.getenv("SCAM_API_TOKEN", "")
    model_version: str = os.getenv("SCAM_MODEL_VERSION", "baseline-0.1.0")
