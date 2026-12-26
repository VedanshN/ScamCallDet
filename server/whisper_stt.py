"""Local faster-whisper (CTranslate2) speech-to-text integration for the server."""

from __future__ import annotations

import logging
import os
import threading
from typing import Optional

import numpy as np

logger = logging.getLogger(__name__)

_MODEL_LOCK = threading.Lock()
_SHARED_MODEL = None


def _get_env(name: str, default: str) -> str:
    value = os.getenv(name)
    return value.strip() if value and value.strip() else default


def load_whisper_model(
    model_size: Optional[str] = None,
    device: Optional[str] = None,
    compute_type: Optional[str] = None,
):
    """Lazily loads and caches a single shared faster-whisper WhisperModel instance."""
    global _SHARED_MODEL
    if _SHARED_MODEL is not None:
        return _SHARED_MODEL

    with _MODEL_LOCK:
        if _SHARED_MODEL is not None:
            return _SHARED_MODEL

        from faster_whisper import WhisperModel

        resolved_model = model_size or _get_env("WHISPER_MODEL", "base.en")
        resolved_device = device or _get_env("WHISPER_DEVICE", "auto")
        resolved_compute = compute_type or _get_env("WHISPER_COMPUTE_TYPE", "int8")

        logger.info(
            "Loading faster-whisper model=%s device=%s compute_type=%s",
            resolved_model,
            resolved_device,
            resolved_compute,
        )
        _SHARED_MODEL = WhisperModel(
            resolved_model,
            device=resolved_device,
            compute_type=resolved_compute,
        )
        return _SHARED_MODEL


def transcribe_pcm16(
    pcm_s16le: bytes,
    sample_rate: int = 16000,
    language: Optional[str] = None,
    beam_size: Optional[int] = None,
    model=None,
) -> str:
    """Transcribes 16 kHz mono signed 16-bit LE PCM bytes with Silero VAD filtering."""
    if not pcm_s16le:
        return ""

    # Trim any trailing odd byte so int16 buffer alignment is always valid.
    aligned_len = (len(pcm_s16le) // 2) * 2
    if aligned_len == 0:
        return ""

    audio = np.frombuffer(pcm_s16le[:aligned_len], dtype=np.int16).astype(np.float32) / 32768.0
    if audio.size == 0:
        return ""

    whisper_model = model if model is not None else load_whisper_model()
    resolved_lang = language if language is not None else os.getenv("WHISPER_LANGUAGE", "en") or None
    resolved_beam = beam_size if beam_size is not None else int(os.getenv("WHISPER_BEAM_SIZE", "1"))

    segments, _info = whisper_model.transcribe(
        audio,
        language=resolved_lang,
        vad_filter=True,
        beam_size=max(1, resolved_beam),
        best_of=1,
        condition_on_previous_text=False,
    )
    return " ".join(seg.text.strip() for seg in segments if seg.text and seg.text.strip())


def _deduplicate_overlap(existing_text: str, new_text: str, max_overlap_words: int = 20) -> str:
    """Returns only the new non-overlapping words from new_text."""
    cleaned = " ".join(new_text.strip().split())
    if not cleaned:
        return ""
    if not existing_text:
        return cleaned

    existing_words = existing_text.split()
    new_words = cleaned.split()
    max_overlap = min(len(existing_words), len(new_words), max_overlap_words)

    overlap_len = 0
    for k in range(max_overlap, 0, -1):
        tail = [w.lower().strip(".,!?") for w in existing_words[-k:]]
        head = [w.lower().strip(".,!?") for w in new_words[:k]]
        if tail == head:
            overlap_len = k
            break

    delta_words = new_words[overlap_len:]
    return " ".join(delta_words)


class StreamingWhisperSession:
    """Per-call in-memory sliding-window buffer for live faster-whisper transcription."""

    def __init__(
        self,
        sample_rate: int = 16000,
        window_seconds: float = 4.0,
        overlap_seconds: float = 1.0,
        max_rolling_chars: int = 4000,
        model=None,
    ) -> None:
        if sample_rate <= 0:
            raise ValueError("sample_rate must be > 0")
        if window_seconds <= 0:
            raise ValueError("window_seconds must be > 0")
        if overlap_seconds < 0 or overlap_seconds >= window_seconds:
            raise ValueError("overlap_seconds must satisfy 0 <= overlap_seconds < window_seconds")

        self.sample_rate = sample_rate
        self.window_bytes = int(sample_rate * window_seconds) * 2
        self.overlap_bytes = int(sample_rate * overlap_seconds) * 2
        self.step_bytes = max(2, self.window_bytes - self.overlap_bytes)
        self.max_rolling_chars = max(100, max_rolling_chars)
        self._model = model
        self._pcm_buffer = bytearray()
        self.full_text = ""

    def push_pcm(self, chunk: bytes) -> list[str]:
        """Appends raw pcm_s16le bytes and returns any newly transcribed deltas."""
        if not chunk:
            return []
        self._pcm_buffer.extend(chunk)
        deltas: list[str] = []
        while len(self._pcm_buffer) >= self.window_bytes:
            window = bytes(self._pcm_buffer[: self.window_bytes])
            del self._pcm_buffer[: self.step_bytes]
            delta = self._process_window(window)
            if delta:
                deltas.append(delta)
        return deltas

    def flush(self) -> Optional[str]:
        """Transcribes any remaining buffered PCM audio at the end of a call."""
        if not self._pcm_buffer:
            return None
        remaining = bytes(self._pcm_buffer)
        self._pcm_buffer.clear()
        return self._process_window(remaining) or None

    def clear(self) -> None:
        """Immediately wipes buffered call audio from memory."""
        self._pcm_buffer.clear()

    def _process_window(self, pcm_bytes: bytes) -> str:
        raw_text = transcribe_pcm16(pcm_bytes, sample_rate=self.sample_rate, model=self._model)
        delta = _deduplicate_overlap(self.full_text, raw_text)
        if not delta:
            return ""
        self.full_text = f"{self.full_text} {delta}".strip() if self.full_text else delta
        if len(self.full_text) > self.max_rolling_chars:
            self.full_text = self.full_text[-self.max_rolling_chars :]
        return delta
