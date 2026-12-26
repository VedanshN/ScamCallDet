"""Shared faster-whisper engine wrapper (CTranslate2 backend)."""

from __future__ import annotations

import logging
from typing import Optional

import numpy as np

from .config import ServerConfig

logger = logging.getLogger(__name__)


class FasterWhisperEngine:
    """Lazily initializes a single shared WhisperModel instance per worker process."""

    def __init__(self, config: ServerConfig) -> None:
        self._config = config
        self._model = None

    def _ensure_loaded(self) -> None:
        if self._model is not None:
            return
        from faster_whisper import WhisperModel  # imported lazily for fast tests

        logger.info(
            "Loading faster-whisper model=%s device=%s compute_type=%s",
            self._config.whisper_model,
            self._config.whisper_device,
            self._config.whisper_compute_type,
        )
        self._model = WhisperModel(
            self._config.whisper_model,
            device=self._config.whisper_device,
            compute_type=self._config.whisper_compute_type,
        )

    def transcribe_pcm16(self, pcm_s16le: bytes, sample_rate: int = 16000) -> str:
        """Transcribes 16-bit signed LE mono PCM bytes into text using Silero VAD filtering."""
        if not pcm_s16le:
            return ""
        self._ensure_loaded()
        audio = np.frombuffer(pcm_s16le, dtype=np.int16).astype(np.float32) / 32768.0
        if audio.size == 0:
            return ""

        segments, _info = self._model.transcribe(
            audio,
            language=self._config.whisper_language or None,
            vad_filter=True,
            beam_size=1,
            best_of=1,
            condition_on_previous_text=False,
        )
        text = " ".join(seg.text.strip() for seg in segments if seg.text.strip())
        return text

    @property
    def is_loaded(self) -> bool:
        return self._model is not None


def pcm_window_bytes(sample_rate: int, seconds: float) -> int:
    """Returns the byte length for mono 16-bit PCM audio of the given duration."""
    return int(sample_rate * seconds) * 2
